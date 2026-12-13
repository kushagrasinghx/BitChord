import { ArrowUpRight, ChevronDown, ChevronsUpDown } from 'lucide-react';
import { useCallback, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { useRefreshYtAuth, useSelectChannel, useSetConnected, useYtAuth } from '@/extension/useYtAuth';

const SIGN_IN_URL = 'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/';

// The signed-out capsule matches Android's onboarding primary button (white bg, black text, Google G mark).
const googlePill =
  'inline-flex h-10 w-full max-w-full items-center justify-center gap-2.5 rounded-pill border border-black/10 bg-white px-4 type-[600_12px/16px] text-black shadow-[0_1px_4px_rgb(0_0_0/0.16)] transition-[filter,transform] duration-150 hover:brightness-95 active:scale-[0.98]';
const pill =
  'self-start rounded-pill bg-key px-3.5 py-[5px] type-[600_13px/18px] text-on-key hover:brightness-[1.08] disabled:opacity-60';
const pillCompact =
  'h-10 flex-none rounded-full bg-key px-3.5 type-[600_13px/18px] text-on-key transition-[filter] duration-150 hover:brightness-[1.08] disabled:opacity-60';
const googlePillCompact =
  'inline-grid size-11 flex-none place-items-center rounded-full border border-divider/70 transition-[filter,transform,border-color] duration-150 hover:brightness-110 hover:border-divider active:scale-[0.98]';
const avatar = 'inline-grid flex-none place-items-center overflow-hidden rounded-full bg-quinary object-cover type-[600_11px/1] text-secondary ring-1 ring-divider/60';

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

/**
 * The sidebar's account control: avatar and name when signed in,
 * or a white "Continue with Google" capsule when signed out.
 *
 * There is no sign-in form (prompt §5.3): BitChord uses the YouTube session
 * this browser already has, through the extension. "Continue with Google" opens
 * Google's own sign-in; the extension notices the new session and this updates itself.
 */
export function AccountButton({ compact = false }: { compact?: boolean } = {}) {
  const status = useYtAuth();
  const select = useSelectChannel();
  const connect = useSetConnected();
  const refresh = useRefreshYtAuth();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const close = useCallback(() => setAnchor(null), []);

  if (status.state !== 'ready') return null;
  const { auth } = status;

  if (!auth.browserSignedIn) {
    if (compact) {
      return (
        <a className={googlePillCompact} href={SIGN_IN_URL} target="_blank" rel="noreferrer" aria-label="Continue with Google" title="Continue with Google">
          <GoogleIcon size={18} />
        </a>
      );
    }
    return (
      <a className={googlePill} href={SIGN_IN_URL} target="_blank" rel="noreferrer">
        <GoogleIcon size={18} />
        <span>Continue with Google</span>
      </a>
    );
  }
  if (!auth.connected) {
    return (
      <button className={compact ? pillCompact : pill} onClick={() => connect.mutate(true)} disabled={connect.isPending}>
        Connect YouTube Music
      </button>
    );
  }
  if (!auth.active) {
    // Signed in to the browser, but the account couldn't be read (the reason is on the Extension page).
    return (
      <button
        className={compact ? pillCompact : pill}
        title={auth.problem ?? undefined}
        onClick={() => refresh.mutate()}
        disabled={refresh.isPending}
      >
        {refresh.isPending ? 'Reading account…' : 'Retry YouTube Sign-In'}
      </button>
    );
  }
  const active = auth.active;
  const multiple = auth.accounts.flatMap((a) => a.channels).length > 1;

  return (
    <>
      <button
        // Signed in: a 24px avatar and the name, opening the account menu.
        className={
          compact
            ? 'flex h-11 flex-none items-center gap-2.5 rounded-full border border-divider/70 py-1 pr-3.5 pl-1.5 text-primary transition-[border-color] duration-150 hover:border-divider aria-expanded:border-divider'
            : 'flex w-full min-w-0 items-center gap-3 rounded-nav border border-divider bg-[linear-gradient(145deg,color-mix(in_srgb,var(--opaqueShelfBG)_92%,transparent)_0%,color-mix(in_srgb,var(--pageBG)_96%,transparent)_100%)] px-3 py-2.5 text-start text-primary transition-[border-color,transform,box-shadow] duration-150 hover:-translate-y-px hover:border-[color-mix(in_srgb,var(--keyColor)_35%,var(--labelDivider))] hover:shadow-[0_8px_18px_rgba(0,0,0,0.16)] aria-expanded:border-[color-mix(in_srgb,var(--keyColor)_35%,var(--labelDivider))]'
        }
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        onClick={(event) => setAnchor(anchor ? null : event.currentTarget)}
      >
        <Avatar src={active.avatarUrl} name={active.name} size={compact ? 32 : 32} />
        {compact ? (
          <span className="hidden max-w-[130px] min-w-0 truncate type-body-emphasized lg:block">{active.name}</span>
        ) : (
          <span className="min-w-0 flex-1 truncate type-body-emphasized">{active.name}</span>
        )}
        {compact ? (
          <ChevronDown size={16} strokeWidth={2.8} className="flex-none text-secondary" />
        ) : (
          multiple && <ChevronsUpDown size={14} strokeWidth={2} className="flex-none text-secondary" />
        )}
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
