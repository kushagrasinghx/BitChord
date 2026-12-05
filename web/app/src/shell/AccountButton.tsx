import { ArrowUpRight, ChevronsUpDown, UserRound } from 'lucide-react';
import { useCallback, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { useRefreshYtAuth, useSelectChannel, useSetConnected, useYtAuth } from '@/extension/useYtAuth';

const SIGN_IN_URL = 'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/';

// The signed-out row: a quiet sidebar row with a person glyph, not a shouting pill.
const pill =
  'sidebar-row group flex h-10 w-full min-w-0 items-center gap-2.5 rounded-[10px] px-1.5 text-start type-body-reduced text-primary transition-colors hover:bg-quinary disabled:opacity-60';

function SignInGlyph() {
  return (
    <span className="grid size-7 flex-none place-items-center rounded-full bg-key text-white shadow-[inset_0_0.5px_0_rgb(255_255_255/0.35)]" aria-hidden>
      <UserRound size={15} strokeWidth={2.2} />
    </span>
  );
}

function PillLabel({ title, detail }: { title: string; detail: string }) {
  return (
    <span className="sidebar-label flex min-w-0 flex-1 flex-col leading-tight">
      <span className="truncate type-[600_13px/17px]">{title}</span>
      <span className="truncate type-[400_11px/14px] text-secondary">{detail}</span>
    </span>
  );
}

const avatar = 'inline-grid flex-none place-items-center rounded-full bg-quinary object-cover type-[600_11px/1] text-secondary';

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
 * The sidebar's account control (report §1: avatar and name at the bottom,
 * opening the account menu; a red "Sign In" pill when signed out).
 *
 * There is no sign-in form (prompt §5.3): BitChord uses the YouTube session
 * this browser already has, through the extension. "Sign In" opens Google's
 * own sign-in; the extension notices the new session and this updates itself.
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
      <a className={pill} href={SIGN_IN_URL} target="_blank" rel="noreferrer" data-tip="Sign In">
        <SignInGlyph />
        <PillLabel title="Sign In" detail="YouTube Music" />
      </a>
    );
  }
  if (!auth.connected) {
    return (
      <button className={pill} onClick={() => connect.mutate(true)} disabled={connect.isPending} data-tip="Connect YouTube Music">
        <SignInGlyph />
        <PillLabel title="Connect" detail="YouTube Music" />
      </button>
    );
  }
  if (!auth.active) {
    // Signed in to the browser, but the account couldn't be read (the reason is on the Extension page).
    return (
      <button
        className={pill}
        title={auth.problem ?? undefined}
        data-tip="Retry YouTube Sign-In"
        onClick={() => refresh.mutate()}
        disabled={refresh.isPending}
      >
        <SignInGlyph />
        <PillLabel title={refresh.isPending ? 'Reading Account…' : 'Retry Sign-In'} detail="YouTube Music" />
      </button>
    );
  }
  const active = auth.active;
  const multiple = auth.accounts.flatMap((a) => a.channels).length > 1;

  return (
    <>
      <button
        // Signed in: a 24px avatar and the name, opening the account menu.
        className="sidebar-row flex h-10 w-full min-w-0 items-center gap-2.5 rounded-[10px] px-1.5 text-start type-body-reduced text-primary transition-colors hover:bg-quinary aria-expanded:bg-quinary"
        data-tip={active.name}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        onClick={(event) => setAnchor(anchor ? null : event.currentTarget)}
      >
        <Avatar src={active.avatarUrl} name={active.name} size={28} />
        <PillLabel title={active.name} detail={multiple ? 'Switch Account' : 'YouTube Music'} />
        {multiple && <ChevronsUpDown size={14} strokeWidth={2} className="sidebar-label flex-none text-secondary" />}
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
