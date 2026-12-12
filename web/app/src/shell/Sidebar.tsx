import { ArrowUpRight, BarChart3, HardDrive, ListMusic, Settings, Users } from 'lucide-react';
import type { MouseEvent } from 'react';
import { MdOutlineExtension } from 'react-icons/md';
import { useLocation, useNavigate } from 'react-router';
import { PrefetchLink, PrefetchNavLink } from '@/components/PrefetchLink';
import { LogoMark } from '@/components/icons/LogoMark';
import {
  AlbumsIcon,
  AllPlaylistsIcon,
  ArtistsIcon,
  HomeIcon,
  MadeForYouIcon,
  NewIcon,
  RecentlyAddedIcon,
  SearchIcon,
  SongsIcon,
  type NavIconProps,
} from '@/components/icons/NavIcons';
import { hrefFor } from '@/components/music/links';
import { isQueueSourceCurrent } from '@/components/music/nowPlayingMatch';
import { PlayingIndicator } from '@/components/music/PlayingIndicator';
import { config } from '@/config';
import { LIBRARY_SECTIONS, type LibrarySection } from '@/data/music/library';
import { useLibraryPlaylists, useSignedIn } from '@/data/music/queries';
import { useSpotifyPlaylists } from '@/data/spotify/queries';
import { useExtensionUpdate } from '@/extension/useExtensionUpdate';
import { useSpotifySignedIn } from '@/extension/useSpotifyAuth';
import { useFriends } from '@/friends/friendsStore';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { AccountButton } from './AccountButton';
import {
  getLastNonSettingsHref,
  getLastSearchHref,
  isSettingsPath,
  scrollPageToTop,
} from './navigationMemory';

interface NavItem {
  to: string;
  label: string;
  Icon: (props: NavIconProps) => React.ReactNode;
}

const PRIMARY: NavItem[] = [
  { to: '/search', label: 'Search', Icon: SearchIcon },
  { to: '/home', label: 'Home', Icon: HomeIcon },
  { to: '/new', label: 'New', Icon: NewIcon },
];

const LIBRARY_ICONS: Record<Exclude<LibrarySection, 'playlists'>, NavItem['Icon']> = {
  recent: RecentlyAddedIcon,
  artists: ArtistsIcon,
  albums: AlbumsIcon,
  songs: SongsIcon,
  'made-for-you': MadeForYouIcon,
};

const LIBRARY: NavItem[] = (Object.keys(LIBRARY_ICONS) as (keyof typeof LIBRARY_ICONS)[]).map((section) => ({
  to: `/library/${section}`,
  label: LIBRARY_SECTIONS[section].title,
  Icon: LIBRARY_ICONS[section],
}));

// A sidebar row; NavLink sets aria-current on the page's own row.
const item =
  'group flex h-9 items-center gap-2.5 mb-0.5 px-2.5 py-1 rounded-[10px] type-body-reduced text-primary transition-[background-color,box-shadow] duration-150 hover:bg-white/[0.06] aria-[current=page]:bg-white/[0.11] aria-[current=page]:shadow-[inset_0_0.5px_0_rgba(255,255,255,0.16)]';
// Apple's glyphs, drawn at 24px (their 24-unit box), which the user preferred to Apple's own 28px.
const icon =
  'inline-grid size-6 flex-none place-items-center transition-colors duration-200 [color:var(--artist-icon,var(--systemPrimary))] group-aria-[current=page]:[color:var(--artist-icon,var(--keyColor))]';
const navLabel = 'min-w-0 truncate';
// "Library", "Playlists" (report §1: 12px/15px 600, secondary, padding 4px 8px).
const sectionHeader = 'mt-4 px-2 py-1 type-callout-emphasized text-secondary';
const list = 'flex flex-col';

function SectionNavLink({
  to,
  end,
  className,
  onNavigate,
  children,
}: {
  to: string;
  end?: boolean;
  className: string;
  onNavigate: () => void;
  children: React.ReactNode;
}) {
  const location = useLocation();
  const target = to === '/search' && location.pathname !== '/search' ? getLastSearchHref() : to;
  const targetPath = target.split(/[?#]/)[0] ?? target;
  const sameHref = `${location.pathname}${location.search}` === target;

  return (
    <PrefetchNavLink
      to={target}
      end={end}
      state={{ restoreScroll: true }}
      className={className}
      onClick={(e: MouseEvent<HTMLAnchorElement>) => {
        if (sameHref) {
          e.preventDefault();
          scrollPageToTop();
          if (targetPath === '/search') {
            document.querySelector<HTMLInputElement>('main input[type="search"]')?.focus();
          }
        }
        onNavigate();
      }}
    >
      {children}
    </PrefetchNavLink>
  );
}

function NavList({ items, onNavigate }: { items: NavItem[]; onNavigate: () => void }) {
  return (
    <ul className={list}>
      {items.map(({ to, label, Icon }) => (
        <li key={to}>
          <SectionNavLink to={to} className={item} onNavigate={onNavigate}>
            <Icon size={24} className={icon} />
            <span className={navLabel}>{label}</span>
          </SectionNavLink>
        </li>
      ))}
    </ul>
  );
}

/** Library and Playlists (report §1), once YouTube requests are made as the user. */
function LibraryNav({ onNavigate }: { onNavigate: () => void }) {
  const playlists = useLibraryPlaylists();
  const activeSource = usePlayer((s) => (s.nowPlaying ? (s.queue[s.index]?.source ?? null) : null));
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  return (
    <>
      <h2 className={sectionHeader}>Library</h2>
      <NavList items={LIBRARY} onNavigate={onNavigate} />
      <h2 className={sectionHeader}>Playlists</h2>
      <ul className={list}>
        <li>
          <SectionNavLink to="/library/playlists" className={item} onNavigate={onNavigate}>
            <AllPlaylistsIcon size={24} className={icon} />
            <span className={navLabel}>{LIBRARY_SECTIONS.playlists.title}</span>
          </SectionNavLink>
        </li>
        {playlists.data?.map((playlist) => {
          const isCurrent = isQueueSourceCurrent(activeSource, 'playlist', playlist.id);
          return (
            <li key={playlist.id}>
              <SectionNavLink to={hrefFor(playlist) ?? '/library/playlists'} className={item} onNavigate={onNavigate}>
                <span className={icon}>
                  <ListMusic size={17} strokeWidth={1.8} />
                </span>
                <span className={navLabel}>{playlist.title}</span>
                {isCurrent && (
                  <PlayingIndicator
                    playing={playing}
                    plate={false}
                    className="ml-auto shrink-0 [color:var(--artist-icon,var(--keyColor))]"
                  />
                )}
              </SectionNavLink>
            </li>
          );
        })}
      </ul>
    </>
  );
}

/** Spotify's playlists, once the extension can read them as the user (prompt §7.1). */
function SpotifyNav({ onNavigate }: { onNavigate: () => void }) {
  const playlists = useSpotifyPlaylists();
  const activeSource = usePlayer((s) => (s.nowPlaying ? (s.queue[s.index]?.source ?? null) : null));
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  return (
    <>
      <h2 className={sectionHeader}>Spotify</h2>
      <ul className={list}>
        <li>
          <SectionNavLink to="/spotify" end className={item} onNavigate={onNavigate}>
            <AllPlaylistsIcon size={24} className={icon} />
            <span className={navLabel}>All Spotify Playlists</span>
          </SectionNavLink>
        </li>
        {playlists.data?.map((playlist) => {
          const isCurrent = isQueueSourceCurrent(activeSource, 'spotify-playlist', playlist.id);
          return (
            <li key={playlist.id}>
              <SectionNavLink to={`/spotify/playlist/${encodeURIComponent(playlist.id)}`} className={item} onNavigate={onNavigate}>
                <span className={icon}>
                  <ListMusic size={17} strokeWidth={1.8} />
                </span>
                <span className={navLabel}>{playlist.name}</span>
                {isCurrent && (
                  <PlayingIndicator
                    playing={playing}
                    plate={false}
                    className="ml-auto shrink-0 [color:var(--artist-icon,var(--keyColor))]"
                  />
                )}
              </SectionNavLink>
            </li>
          );
        })}
      </ul>
    </>
  );
}

/** The left glass sidebar (report §1). */
export function Sidebar() {
  const location = useLocation();
  const navigate = useNavigate();
  const drawerOpen = useUi((s) => s.drawerOpen);
  const setDrawerOpen = useUi((s) => s.setDrawerOpen);
  const update = useExtensionUpdate();
  const signedIn = useSignedIn();
  const spotifySignedIn = useSpotifySignedIn();
  const sidePanel = useUi((s) => s.sidePanel);
  const toggleSidePanel = useUi((s) => s.toggleSidePanel);
  const friendsLive = useFriends((s) => s.friends.some((f) => f.isPlaying) || s.spotifyFriends.some((f) => f.isPlaying));
  const close = () => setDrawerOpen(false);
  const inSettings = isSettingsPath(location.pathname);

  return (
    <>
      {/* Below 484px the sidebar is a drawer opened from the top bar's menu button. */}
      <nav
        className="glass-pill absolute inset-y-0 left-0 z-(--z-web-chrome) flex w-(--web-navigation-width) flex-col overflow-hidden rounded-none [contain:layout_style] sm:inset-y-2.5 sm:left-2.5 sm:w-[calc(var(--web-navigation-width)-14px)] sm:rounded-[18px] sm:border sm:border-white/[0.08] max-sm:w-[min(280px,100vw)] max-sm:-translate-x-full max-sm:transition-transform max-sm:duration-(--duration-panel) max-sm:ease-panel max-sm:will-change-transform max-sm:data-[open=true]:translate-none"
        data-open={drawerOpen}
        aria-label="Main"
      >
        <div className={`relative z-1 flex items-center px-4 ${config.desktop ? 'mt-8 h-10' : 'mt-1 h-15'}`}>
          <PrefetchLink
            to="/home"
            state={{ restoreScroll: true }}
            className="inline-flex items-center gap-2 rounded-[6px]"
            aria-label="BitChord, Home"
            onClick={(e) => {
              if (location.pathname === '/home') {
                e.preventDefault();
                scrollPageToTop();
              }
              close();
            }}
          >
            {/* White on dark, as Apple's own wordmark; tints to the artist's colour on artist pages while leaving the text primary. */}
            <LogoMark size={22} className="transition-colors duration-200 [color:var(--artist-icon,var(--systemPrimary))]" />
            <span className="type-[700_19px/24px] tracking-[-0.01em]">BitChord</span>
          </PrefetchLink>
        </div>
        <div className="relative z-1 min-h-0 flex-1 overflow-y-auto overscroll-contain px-3 py-1 [mask-image:linear-gradient(180deg,transparent_0%,#000_10px,#000_calc(100%-12px),transparent_100%)] [scrollbar-width:none]">
          <NavList items={PRIMARY} onNavigate={close} />
          <SectionNavLink to="/stats" className={item} onNavigate={close}>
            <span className={icon}>
              <BarChart3 size={19} strokeWidth={1.9} />
            </span>
            <span className={navLabel}>Stats</span>
          </SectionNavLink>
          <SectionNavLink to="/local" className={item} onNavigate={close}>
            <span className={icon}>
              <HardDrive size={19} strokeWidth={1.9} />
            </span>
            <span className={navLabel}>Local Music</span>
          </SectionNavLink>
          <button
            type="button"
            className={`${item} w-full cursor-pointer aria-[pressed=true]:bg-white/[0.11] aria-[pressed=true]:shadow-[inset_0_0.5px_0_rgba(255,255,255,0.16)]`}
            aria-pressed={sidePanel === 'friends'}
            onClick={() => {
              toggleSidePanel('friends');
              close();
            }}
          >
            <span className={`${icon} ${sidePanel === 'friends' ? '[color:var(--artist-icon,var(--keyColor))]' : ''}`}>
              <Users size={19} strokeWidth={1.9} />
            </span>
            <span className={navLabel}>Friends</span>
            {friendsLive && (
              <span className="ml-auto size-2 rounded-full bg-emerald-400 shadow-[0_0_8px_rgba(52,211,153,0.75)]" />
            )}
          </button>
          {signedIn && <LibraryNav onNavigate={close} />}
          {spotifySignedIn && <SpotifyNav onNavigate={close} />}
        </div>
        <div className="relative z-1 flex flex-col gap-2 px-3 pt-2.5 pb-4">
          {!config.desktop && (
            <SectionNavLink to="/extension" className={item} onNavigate={close}>
              {/* Chrome's own toolbar glyph for extensions (Material "extension"). */}
              <span className={icon}>
                <MdOutlineExtension size={18} />
              </span>
              <span className={navLabel}>BitChord Extension</span>
              {update.state === 'available' && (
                <span className="ml-auto rounded-[10px] bg-key px-[7px] py-0.5 type-subhead-emphasized text-white" title={`Version ${update.latest.version} is available`}>
                  Update
                </span>
              )}
            </SectionNavLink>
          )}
          {!config.desktop && <AccountButton />}
          <div className="flex items-center justify-between gap-2">
            {config.desktop ? (
              <div className="min-w-0 flex-1">
                <AccountButton />
              </div>
            ) : (
              <a className="inline-flex items-center gap-1 ps-1 type-callout text-primary hover:underline" href={config.androidAppUrl} target="_blank" rel="noreferrer">
                <span>Get the Android app</span>
                <ArrowUpRight size={14} strokeWidth={2} className="transition-colors duration-200 [color:var(--artist-icon,currentColor)]" />
              </a>
            )}
            <PrefetchNavLink
              to="/settings"
              className="grid size-7 flex-none place-items-center rounded-nav text-secondary hover:bg-quinary hover:text-primary aria-[current=page]:bg-quinary aria-[current=page]:text-primary"
              aria-label={inSettings ? 'Close Settings' : 'Settings'}
              title={inSettings ? 'Back to previous page' : 'Settings'}
              onClick={(e) => {
                if (inSettings) {
                  e.preventDefault();
                  navigate(getLastNonSettingsHref(), { state: { restoreScroll: true } });
                }
                close();
              }}
            >
              <Settings size={17} strokeWidth={1.9} className="transition-colors duration-200 [color:var(--artist-icon,currentColor)]" />
            </PrefetchNavLink>
          </div>
        </div>
      </nav>
      {drawerOpen && <div className="absolute inset-0 z-[calc(var(--z-web-chrome)-1)] hidden bg-scrim max-sm:block" onClick={close} aria-hidden="true" />}
    </>
  );
}
