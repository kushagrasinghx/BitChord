import { AudioLines, Check, Command, Download, FolderClosed, MicVocal, PanelLeft, Sparkles } from 'lucide-react';
import { useState } from 'react';
import { SiSpotify, SiYoutubemusic } from 'react-icons/si';
import { LogoMark } from '@/components/icons/LogoMark';
import { useSignedIn } from '@/data/music/queries';
import { useSpotifySignedIn } from '@/extension/useSpotifyAuth';
import { desktop } from '@/lib/desktop';
import { ACCENTS, useAppearance } from '@/state/appearance';

const KEY = 'bitchord:welcomed';
const VERSION = '0.4';

const FEATURES = [
  { Icon: AudioLines, color: '#ff375f', title: 'Equalizer & Spatial Audio', text: '10 bands, presets, Sound Check and a headphone virtualizer.' },
  { Icon: Download, color: '#30d158', title: 'Downloads', text: 'Keep songs, albums and playlists for listening offline.' },
  { Icon: Sparkles, color: '#bf5af2', title: 'Smart Playlists', text: 'On Repeat, Forgotten Favorites and more, from what you play.' },
  { Icon: MicVocal, color: '#0a84ff', title: 'Desktop Lyrics', text: 'The line being sung, floating over everything. Ctrl Alt L.' },
  { Icon: Command, color: '#ff9f0a', title: 'Command Palette', text: 'Ctrl P: any action, page or playlist in a few keys.' },
  { Icon: FolderClosed, color: '#64d2ff', title: 'Folders & Drag and Drop', text: 'Group playlists; drag songs onto playlists to add them.' },
];

/** First launch (and after a big update): what's new, accounts, and a look. */
export function Welcome() {
  const [open, setOpen] = useState(() => !!desktop && localStorage.getItem(KEY) !== VERSION);
  const [step, setStep] = useState(0);
  const yt = useSignedIn();
  const spotify = useSpotifySignedIn();
  const appearance = useAppearance();
  if (!open) return null;
  const finish = () => {
    localStorage.setItem(KEY, VERSION);
    setOpen(false);
  };
  const steps = 3;

  return (
    <div className="signin-scrim fixed inset-0 z-(--z-modal) grid place-items-center p-6">
      <div className="signin-sheet welcome-sheet flex w-[min(560px,100%)] flex-col" role="dialog" aria-label="Welcome to BitChord">
        <div className="welcome-body" key={step}>
          {step === 0 && (
            <>
              <div className="mx-auto mb-4 grid size-16 place-items-center rounded-[18px] bg-[linear-gradient(145deg,#ff4f6a,#c8102e)] text-white shadow-[0_8px_24px_rgb(214_0_23/0.35)]">
                <LogoMark size={34} />
              </div>
              <h1 className="text-center type-[700_24px/30px] tracking-[-0.02em]">What’s New in BitChord</h1>
              <ul className="mt-6 grid grid-cols-2 gap-x-5 gap-y-4 max-sm:grid-cols-1">
                {FEATURES.map(({ Icon, color, title, text }) => (
                  <li key={title} className="flex gap-3">
                    <span className="grid size-9 flex-none place-items-center rounded-[10px] text-white" style={{ background: color }}>
                      <Icon size={18} strokeWidth={2} />
                    </span>
                    <span className="flex flex-col">
                      <span className="type-body-emphasized">{title}</span>
                      <span className="type-callout text-secondary">{text}</span>
                    </span>
                  </li>
                ))}
              </ul>
            </>
          )}
          {step === 1 && (
            <>
              <h1 className="text-center type-[700_22px/28px] tracking-[-0.02em]">Bring Your Music</h1>
              <p className="mt-1.5 text-center type-body text-secondary">Sign in once in your own browser. You can do this later in Settings.</p>
              <div className="mt-6 flex flex-col gap-2.5">
                <AccountRow
                  Icon={SiYoutubemusic}
                  color="#ff0033"
                  title="YouTube Music"
                  detail="Your library, likes and playlists, and playback as you."
                  done={yt}
                  onClick={() => void desktop?.signIn('google')}
                />
                <AccountRow
                  Icon={SiSpotify}
                  color="#1ed760"
                  title="Spotify"
                  detail="Your playlists in the sidebar, imported and kept in sync."
                  done={spotify}
                  onClick={() => void desktop?.signIn('spotify')}
                />
              </div>
            </>
          )}
          {step === 2 && (
            <>
              <h1 className="text-center type-[700_22px/28px] tracking-[-0.02em]">Make It Yours</h1>
              <div className="mt-6 grid grid-cols-2 gap-3">
                {(['liquid', 'classic'] as const).map((style) => (
                  <button
                    key={style}
                    className="welcome-choice flex flex-col items-center gap-2 rounded-[14px] p-3"
                    aria-pressed={appearance.style === style}
                    onClick={() => appearance.set({ style })}
                  >
                    <span className={`welcome-preview welcome-preview-${style}`}>
                      <PanelLeft size={22} />
                    </span>
                    <span className="type-body-emphasized">{style === 'liquid' ? 'Liquid Glass' : 'Classic'}</span>
                  </button>
                ))}
              </div>
              <p className="mt-5 mb-2.5 text-center type-callout-emphasized text-secondary">Accent Colour</p>
              <div className="flex flex-wrap justify-center gap-2.5">
                {ACCENTS.map((a) => (
                  <button
                    key={a.name}
                    title={a.name}
                    aria-label={a.name}
                    aria-pressed={appearance.accent === a.value}
                    className="welcome-swatch size-6 rounded-full"
                    style={{ background: a.value ?? '#d60017' }}
                    onClick={() => appearance.set({ accent: a.value })}
                  />
                ))}
              </div>
            </>
          )}
        </div>

        <div className="mt-7 flex items-center justify-between">
          <div className="flex gap-1.5" aria-hidden>
            {Array.from({ length: steps }, (_, i) => (
              <span key={i} className={`size-1.5 rounded-full transition-colors ${i === step ? 'bg-primary' : 'bg-quaternary'}`} />
            ))}
          </div>
          <div className="flex gap-2.5">
            {step > 0 ? (
              <button className="mac-button" onClick={() => setStep(step - 1)}>
                Back
              </button>
            ) : (
              <button className="mac-button" onClick={finish}>
                Skip
              </button>
            )}
            <button className="mac-button mac-default" onClick={() => (step < steps - 1 ? setStep(step + 1) : finish())}>
              {step < steps - 1 ? 'Continue' : 'Start Listening'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

function AccountRow({
  Icon,
  color,
  title,
  detail,
  done,
  onClick,
}: {
  Icon: React.ComponentType<{ size?: number }>;
  color: string;
  title: string;
  detail: string;
  done: boolean;
  onClick: () => void;
}) {
  return (
    <div className="welcome-choice flex items-center gap-3 rounded-[14px] px-3.5 py-3">
      <span className="grid size-9 flex-none place-items-center rounded-[10px] bg-white" style={{ color }}>
        <Icon size={20} />
      </span>
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="type-body-emphasized">{title}</span>
        <span className="type-callout text-secondary">{detail}</span>
      </span>
      {done ? (
        <span className="inline-flex items-center gap-1 type-callout-emphasized text-green">
          <Check size={15} strokeWidth={2.6} /> Connected
        </span>
      ) : (
        <button className="mac-button" onClick={onClick}>
          Sign In
        </button>
      )}
    </div>
  );
}
