import { useEffect, useState, type ComponentType, type ReactNode } from 'react';
import { ChevronRight, Download, Laptop, Monitor, Palette, PlayCircle, Puzzle, Search, User, Users, Video, X } from 'lucide-react';
import { ensureAddonsLoaded, useAddons } from '@/addons/store';
import { config } from '@/config';
import { desktop } from '@/desktop';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { useParty } from '@/party/useParty';
import { useConnect } from '@/connect/session';
import { settingsUi } from './settingsStyles';

export function Glyph({ Icon, color, ink }: { Icon: ComponentType<{ size?: number }>; color: string; ink?: string }) {
  return (
    <span className={settingsUi.integrationIcon} style={{ backgroundColor: color, ...(ink && { color: ink }) }}>
      <Icon size={15} />
    </span>
  );
}

export function LinkRow({ to, icon, title, value }: { to: string; icon?: ReactNode; title: string; value?: string | null }) {
  return (
    <PrefetchLink to={to} className={`${icon ? settingsUi.integration : settingsUi.integrationPlain} ${settingsUi.linkRow}`}>
      {icon}
      <span className={settingsUi.integrationName}>{title}</span>
      <span className={settingsUi.value}>
        {value}
        <ChevronRight size={16} />
      </span>
    </PrefetchLink>
  );
}

/** A grouped card of navigation rows. */
function Card({ children, className = 'mb-4' }: { children: ReactNode; className?: string }) {
  return <section className={`${settingsUi.group} ${className}`.trim()}>{children}</section>;
}

/** Settings -> Addons, with how many are on. */
function AddonsLinkRow() {
  const sources = useAddons((s) => s.sources);
  const loaded = useAddons((s) => s.loaded);
  useEffect(() => void ensureAddonsLoaded(), []);
  const on = sources.filter((s) => s.enabled).length;
  const value = !loaded ? null : sources.length === 0 ? 'None' : on === 1 ? '1 on' : `${on} on`;
  return <LinkRow to="/settings/addons" icon={<Puzzle size={20} />} title="Addons" value={value} />;
}

/** Settings -> Connect to Phone, under Listen Together as on the phone. */
function ConnectLinkRow() {
  const snapshot = useConnect((s) => s.snapshot);
  const connected = snapshot?.devices.filter((d) => d.connected) ?? [];
  const value = !snapshot?.enabled
    ? 'Off'
    : connected.length
      ? `Connected to ${connected.map((d) => d.name).join(', ')}`
      : 'Play on your phone over Wi-Fi, hotspot or USB';
  return <LinkRow to="/settings/connect" icon={<Laptop size={20} />} title="Connect to Phone" value={value} />;
}

const DESKTOP_DETAIL = desktop?.platform === 'darwin' ? 'Menu bar' : 'System tray';
const DEVELOPER_HREF = 'https://github.com/kushagrasinghx';
const DESKTOP_DEVELOPER_HREF = 'https://github.com/kushagrasinghx/BitChord/graphs/contributors';
const COLOPHON_LINKS = [
  { label: 'GitHub', href: 'https://github.com/kushagrasinghx/BitChord' },
  { label: 'Developer', href: desktop || config.desktop ? DESKTOP_DEVELOPER_HREF : DEVELOPER_HREF },
  { label: 'Discord', href: 'https://discord.gg/pDdKfrdHY6' },
  { label: 'Website', href: 'https://bitchord.kushagrasingh.in/' },
] as const;

/** Main settings page, mirroring the Android SettingsSheet layout. */
export default function SettingsPage() {
  const party = useParty();
  const [query, setQuery] = useState('');
  const q = query.trim().toLowerCase();
  const match = (title: string) => !q || title.toLowerCase().includes(q);
  const accountMatch = match('Accounts') || match('Account & Integrations');
  const listenTogetherMatch = match('Listen Together');
  const addonsMatch = config.desktop && (match('Addons') || match('Sources'));
  const desktopMatch = config.desktop && (match('Desktop') || match('Tray') || match('Menu Bar'));
  const playbackMatch =
    match('Playback') || (config.desktop && (match('Bit-Perfect') || match('Bit Perfect') || match('DAC') || match('WASAPI')));
  const generalMatch =
    addonsMatch ||
    desktopMatch ||
    playbackMatch ||
    ['Downloads', 'Content Preference', 'Appearance'].some((title) => match(title));
  const connectMatch = config.desktop && match('Connect to Phone');
  const anyMatch = accountMatch || listenTogetherMatch || connectMatch || generalMatch;

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Settings" />
      <div className={settingsUi.body}>
        <div className="relative mb-3">
          <form className="relative flex items-center" role="search" onSubmit={(e) => e.preventDefault()}>
            <Search size={15} strokeWidth={2.4} className="pointer-events-none absolute left-2.5 text-secondary" aria-hidden="true" />
            <input
              className="h-[38px] w-full rounded-pill border border-search-border bg-page pt-1.5 pr-[30px] pb-[5px] pl-7 type-body text-primary placeholder:text-tertiary [&::-webkit-search-cancel-button]:hidden"
              type="search"
              value={query}
              placeholder="Search settings"
              aria-label="Search settings"
              autoComplete="off"
              spellCheck={false}
              onChange={(e) => setQuery(e.currentTarget.value)}
            />
            {query && (
              <button
                type="button"
                className="absolute right-[9px] grid size-4 place-items-center rounded-full bg-tertiary text-page"
                aria-label="Clear"
                onClick={() => setQuery('')}
              >
                <X size={12} strokeWidth={3} />
              </button>
            )}
          </form>
        </div>

        {/* Accounts */}
        {(accountMatch || listenTogetherMatch || connectMatch) && (
          <>
            <h2 className={settingsUi.sectionHeaderFirst}>Accounts</h2>
            <Card>
              {accountMatch && (
                <LinkRow to="/settings/account" icon={<User size={20} />} title="Account & Integrations" value="YouTube Music, Spotify, Discord and more" />
              )}
              {listenTogetherMatch && (
                <LinkRow to="/settings/listen-together" icon={<Users size={20} />} title="Listen Together" value={party.code ? `In party ${party.code}` : 'Listen in sync with friends'} />
              )}
              {connectMatch && <ConnectLinkRow />}
            </Card>
          </>
        )}

        {/* General settings */}
        {generalMatch && (
          <Card>
            {addonsMatch && <AddonsLinkRow />}
            {match('Downloads') && (
              <LinkRow to="/settings/downloads" icon={<Download size={20} />} title="Downloads" value="Offline playback" />
            )}
            {playbackMatch && (
              <LinkRow to="/settings/playback" icon={<PlayCircle size={20} />} title="Playback" value="Autoplay, crossfade, Automix" />
            )}
            {match('Content Preference') && (
              <LinkRow to="/settings/content" icon={<Video size={20} />} title="Content Preference" value="Music-only playback" />
            )}
            {match('Appearance') && (
              <LinkRow to="/settings/appearance" icon={<Palette size={20} />} title="Appearance" value="Theme and artwork" />
            )}
            {desktopMatch && (
              <LinkRow to="/settings/desktop" icon={<Monitor size={20} />} title="Desktop" value={DESKTOP_DETAIL} />
            )}
          </Card>
        )}

        {q && !anyMatch && (
          <p className="py-10 text-center type-body text-secondary">No settings match “{query.trim()}”</p>
        )}

        {!q && (
          <footer className="mt-6 mb-2 text-center type-caption-1 leading-[18px] text-secondary">
            <p className="flex flex-wrap items-center justify-center gap-x-2">
              <span>BitChord Desktop</span>
              {COLOPHON_LINKS.map((link) => (
                <a
                  key={link.label}
                  href={link.href}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="text-key underline"
                  onClick={(e) => {
                    if (desktop?.openExternal) {
                      e.preventDefault();
                      desktop.openExternal(link.href);
                    }
                  }}
                >
                  {link.label}
                </a>
              ))}
            </p>
            <p>~YouTube Music &amp; Listen Together Backend</p>
          </footer>
        )}
      </div>
    </div>
  );
}
