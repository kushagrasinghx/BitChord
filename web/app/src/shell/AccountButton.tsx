import { ArrowUpRight, ChevronsUpDown, KeyRound } from 'lucide-react';
import { useCallback, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { desktop } from '@/desktop';
import { useRefreshYtAuth, useSelectChannel, useSetConnected, useYtAuth } from '@/extension/useYtAuth';

const SIGN_IN_URL = 'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/';

// Dark translucent glass capsule matching macOS vibrancy while keeping the Google "G" mark crisp.
const googlePill =
  'inline-flex h-9 w-full max-w-full items-center justify-center gap-2 rounded-pill border border-white/12 bg-white/[0.08] px-3.5 type-[600_12px/16px] text-primary shadow-[0_1px_4px_rgb(0_0_0/0.2)] backdrop-blur-md transition-[background-color,border-color,transform] duration-150 hover:border-white/20 hover:bg-white/[0.14] active:scale-[0.98]';
const pill =
  'self-start rounded-pill bg-key px-3.5 py-[5px] type-[600_13px/18px] text-white hover:brightness-[1.08] disabled:opacity-60';
const avatar = 'inline-grid flex-none place-items-center rounded-full bg-quinary object-cover type-[600_11px/1] text-secondary';

/** Four-colour Google "G" mark (matches Android sharedUi ic_google_g). */
function GoogleIcon({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 48 48" aria-hidden="true" className="flex-none">
      <path
        fill="#EA4335"
        d="M24,9.5c3.54,0 6.71,1.22 9.21,3.6l6.85,-6.85C35.9,2.38 30.47,0 24,0 14.62,0 6.51,5.38 2.56,13.22l7.98,6.19C12.43,13.72 17.74,9.5 24,9.5z"
      />
      <path
        fill="#4285F4"
        d="M46.98,24.55c0,-1.57 -0.15,-3.09 -0.38,-4.55H24v9.02h12.94c-0.58,2.96 -2.26,5.48 -4.78,7.18l7.73,6c4.51,-4.18 7.09,-10.36 7.09,-17.65z"
      />
      <path
        fill="#FBBC05"
        d="M10.53,28.59c-0.48,-1.45 -0.76,-2.99 -0.76,-4.59s0.27,-3.14 0.76,-4.59l-7.98,-6.19C0.92,16.46 0,20.12 0,24c0,3.88 0.92,7.54 2.56,10.78l7.97,-6.19z"
      />
      <path
        fill="#34A853"
        d="M24,48c6.48,0 11.93,-2.13 15.89,-5.81l-7.73,-6c-2.15,1.45 -4.92,2.3 -8.16,2.3 -6.26,0 -11.57,-4.22 -13.47,-9.91l-7.98,6.19C6.51,42.62 14.62,48 24,48z"
      />
    </svg>
  );
}

function Avatar({ src, name, size }: { src: string | null; name: string; size: number }) {
  return src ? (
    <img className={avatar} src={src} alt="" width={size} height={size} referrerPolicy="no-referrer" />
  ) : (
    <span className={avatar} style={{ width: size, height: size }} aria-hidden="true">
      {name.slice(0, 1).toUpperCase()}
    </span>
  );
}

function CookieImportBox({ onDone }: { onDone: () => void }) {
  const [open, setOpen] = useState(false);
  const [raw, setRaw] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (!desktop?.auth) return null;

  const submit = async () => {
    if (!desktop?.auth || busy) return;
    setBusy(true);
    setError(null);
    try {
      const res = await desktop.auth.importYtCookies(raw);
      if (!res.ok) {
        setError(res.error ?? 'Could not import cookies.');
        return;
      }
      setRaw('');
      setOpen(false);
      onDone();
    } catch (err) {
      setError(String(err));
    } finally {
      setBusy(false);
    }
  };

  if (!open) {
    return (
      <button
        type="button"
        onClick={() => setOpen(true)}
        className="mt-1.5 inline-flex w-full items-center justify-center gap-1 rounded-nav py-1 type-caption text-tertiary transition-colors hover:text-secondary"
      >
        <KeyRound size={11} />
        <span>Having trouble?</span>
      </button>
    );
  }

  const pasteFromClipboard = async () => {
    try {
      const text = await navigator.clipboard.readText();
      if (text) setRaw(text);
    } catch {
      // Clipboard read not permitted; user can paste manually.
    }
  };

  return (
    <div className="mt-2 flex flex-col gap-2 rounded-card border border-white/12 bg-white/[0.06] p-2.5 backdrop-blur-md">
      <div className="flex items-center justify-between gap-2">
        <span className="type-caption text-secondary">Paste Cookie from Safari/Chrome</span>
        <button
          type="button"
          onClick={pasteFromClipboard}
          className="rounded-pill border border-white/12 bg-white/[0.06] px-2 py-0.5 text-[11px] text-primary hover:bg-white/[0.12]"
        >
          Paste
        </button>
      </div>
      <textarea
        rows={3}
        value={raw}
        onChange={(e) => setRaw(e.target.value)}
        placeholder="SAPISID=...; __Secure-3PAPISID=...; SID=..."
        className="w-full resize-none rounded-nav border border-white/12 bg-black/30 px-2 py-1.5 font-mono text-[11px] leading-4 text-primary placeholder:text-tertiary focus:border-key focus:outline-none"
      />
      {error && <div className="type-caption text-red-400">{error}</div>}
      <div className="flex items-center justify-end gap-1.5">
        <button
          type="button"
          onClick={() => {
            setOpen(false);
            setError(null);
          }}
          className="rounded-pill px-2.5 py-1 type-caption text-secondary hover:text-primary"
        >
          Cancel
        </button>
        <button type="button" onClick={submit} disabled={busy || !raw.trim()} className={pill}>
          {busy ? 'Importing…' : 'Connect'}
        </button>
      </div>
    </div>
  );
}

/**
 * The sidebar's account control: avatar and name when signed in,
 * or a white "Continue with Google" capsule when signed out.
 *
 * There is no sign-in form (prompt §5.3): BitChord uses the YouTube session
 * this browser already has, through the extension. "Continue with Google" opens
 * Google's own sign-in; the extension notices the new session and this updates itself.
 */
export function AccountButton() {
  const status = useYtAuth();
  const select = useSelectChannel();
  const connect = useSetConnected();
  const refresh = useRefreshYtAuth();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const close = useCallback(() => setAnchor(null), []);

  if (status.state !== 'ready') return null;
  const { auth } = status;

  if (!auth.browserSignedIn) {
    return (
      <div className="w-full">
        <a className={googlePill} href={SIGN_IN_URL} target="_blank" rel="noreferrer">
          <GoogleIcon size={18} />
          <span>Continue with Google</span>
        </a>
        <CookieImportBox onDone={() => refresh.mutate()} />
      </div>
    );
  }
  if (!auth.connected) {
    return (
      <button className={pill} onClick={() => connect.mutate(true)} disabled={connect.isPending}>
        Connect YouTube Music
      </button>
    );
  }
  if (!auth.active) {
    // Signed in to the browser, but the account couldn't be read (the reason is on the Extension page).
    return (
      <div className="flex w-full flex-col">
        <button
          className={pill}
          title={auth.problem ?? undefined}
          onClick={() => refresh.mutate()}
          disabled={refresh.isPending}
        >
          {refresh.isPending ? 'Reading account…' : 'Retry YouTube Sign-In'}
        </button>
        <CookieImportBox onDone={() => refresh.mutate()} />
      </div>
    );
  }
  const active = auth.active;
  const multiple = auth.accounts.flatMap((a) => a.channels).length > 1;

  return (
    <>
      <button
        // Signed in: a 24px avatar and the name, opening the account menu.
        className="flex w-full min-w-0 items-center gap-2 rounded-nav px-1 py-1.5 text-start type-body-reduced text-primary hover:bg-quinary aria-expanded:bg-quinary"
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        onClick={(event) => setAnchor(anchor ? null : event.currentTarget)}
      >
        <Avatar src={active.avatarUrl} name={active.name} size={24} />
        <span className="min-w-0 flex-1 truncate">{active.name}</span>
        {multiple && <ChevronsUpDown size={14} strokeWidth={2} className="flex-none text-secondary" />}
      </button>
      {anchor && (
        <Menu anchor={anchor} placement="above-start" onClose={close} label="Account">
          {auth.accounts.map((account) => (
            <div key={account.authUser} role="group" aria-label={account.email ?? account.name}>
              <MenuHeader>{account.email ?? account.name}</MenuHeader>
              {account.channels.map((channel) => (
                <MenuItem
                  key={channel.id}
                  checked={channel.id === active.id}
                  icon={<Avatar src={channel.avatarUrl} name={channel.name} size={20} />}
                  trailing={channel.brand ? 'Brand' : undefined}
                  onSelect={() => {
                    close();
                    if (channel.id !== active.id) select.mutate(channel.id);
                  }}
                >
                  {channel.name}
                </MenuItem>
              ))}
            </div>
          ))}
          <MenuSeparator />
          <MenuItem
            onSelect={() => {
              close();
              window.open(SIGN_IN_URL.replace('ServiceLogin', 'AddSession'), '_blank', 'noreferrer');
            }}
            trailing={<ArrowUpRight size={13} />}
          >
            Add Account
          </MenuItem>
          <MenuItem
            destructive
            onSelect={() => {
              close();
              connect.mutate(false);
            }}
          >
            Disconnect from BitChord
          </MenuItem>
        </Menu>
      )}
    </>
  );
}
