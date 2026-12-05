import { Check, Globe, Loader2, X } from 'lucide-react';
import { useEffect, useState } from 'react';
import { SiSpotify, SiYoutubemusic } from 'react-icons/si';
import { desktop, type BrowserChoice, type SignInStatus } from '@/lib/desktop';

/**
 * Desktop sign-in, step by step. Sign-in happens in the user's own browser
 * (web/desktop/src/browserSignIn.ts); this sheet shows where it is, lets
 * them cancel, switch browser, or fall back to a window inside BitChord.
 */

const STEPS = ['Open your browser', 'Sign in there', 'Bring the session into BitChord', 'Connected'];

function stepOf(s: SignInStatus): number {
  if (s.state === 'done') return 3;
  if (/^Signed in\./.test(s.message)) return 2;
  if (/^Sign in to/.test(s.message)) return 1;
  return 0;
}

export function SignInSheet() {
  const [status, setStatus] = useState<SignInStatus | null>(null);
  const [browsers, setBrowsers] = useState<BrowserChoice[]>([]);
  const [picking, setPicking] = useState(false);

  useEffect(() => {
    if (!desktop) return;
    void desktop.browsers().then(setBrowsers);
    let timer: ReturnType<typeof setTimeout> | undefined;
    const off = desktop.onSignIn((s) => {
      setStatus(s);
      setPicking(false);
      clearTimeout(timer);
      if (s.state === 'done') timer = setTimeout(() => setStatus(null), 2600);
    });
    return () => {
      off();
      clearTimeout(timer);
    };
  }, []);

  if (!desktop || !status) return null;
  const who = status.service === 'google' ? 'YouTube Music' : 'Spotify';
  const Icon = status.service === 'google' ? SiYoutubemusic : SiSpotify;
  const step = stepOf(status);
  const working = status.state === 'working';
  const failed = status.state === 'failed';

  const restart = async (browser?: string) => {
    if (working) await desktop?.cancelSignIn();
    void desktop?.signIn(status.service, browser);
  };

  const close = () => {
    if (working) void desktop?.cancelSignIn();
    setStatus(null);
  };
  const title = status.state === 'done' ? `${who} is connected` : failed ? 'Sign-in didn’t finish' : `Sign in to ${who}`;

  return (
    <div className="signin-scrim" onMouseDown={(e) => e.target === e.currentTarget && !working && close()}>
      <div role="dialog" aria-modal="true" aria-label={title} className="signin-sheet">
        <div className="flex flex-col items-center text-center">
          <span className="signin-icon" style={{ background: status.service === 'google' ? 'linear-gradient(160deg,#ff4d6a,#ff0033)' : 'linear-gradient(160deg,#4be38a,#1db954)' }}>
            <Icon size={30} />
          </span>
          <h2 className="mt-4 text-[17px] leading-[22px] font-bold tracking-[-0.01em]">{title}</h2>
          <p className="mt-1 text-[13px] leading-[18px] text-secondary">
            {status.browser ? `With ${status.browser}` : 'With your browser'} · your password never touches BitChord
          </p>
        </div>

        <ol className="signin-steps">
          {STEPS.map((label, i) => {
            const done = i < step || status.state === 'done';
            const active = i === step && working;
            const broken = i === step && failed;
            return (
              <li key={label} data-state={done ? 'done' : active ? 'active' : broken ? 'failed' : 'todo'}>
                <span className="signin-dot">
                  {done ? <Check size={12} strokeWidth={3.4} /> : broken ? <X size={12} strokeWidth={3.4} /> : active ? <span className="signin-spin" /> : null}
                </span>
                <div className="min-w-0">
                  <div className="signin-label">{label}</div>
                  {(active || broken) && <div className="signin-detail">{status.message}</div>}
                </div>
              </li>
            );
          })}
        </ol>

        {picking ? (
          <div className="signin-options">
            {browsers.map((b) => (
              <button key={b.id} onClick={() => void restart(b.id)}>
                <Globe size={15} />
                <span className="flex-1">{b.name}</span>
                {b.isDefault && <span className="text-[12px] text-secondary">Recommended</span>}
              </button>
            ))}
            <button onClick={() => void restart('in-app').then(() => setStatus(null))}>
              <Globe size={15} />
              <span className="flex-1">A window inside BitChord</span>
            </button>
          </div>
        ) : null}

        <div className="mt-5 flex items-center gap-2">
          {status.state !== 'done' && (
            <button className="signin-link" onClick={() => setPicking((v) => !v)}>
              {picking ? 'Hide Options' : 'Other Options…'}
            </button>
          )}
          <span className="flex-1" />
          {working && (
            <button className="mac-button" onClick={() => void desktop?.cancelSignIn()}>
              Cancel
            </button>
          )}
          {failed && (
            <>
              <button className="mac-button" onClick={close}>
                Close
              </button>
              <button className="mac-button mac-default" onClick={() => void restart()}>
                Try Again
              </button>
            </>
          )}
          {status.state === 'done' && (
            <button className="mac-button mac-default" onClick={() => setStatus(null)}>
              Done
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
