import { ListMusic, Maximize, Minimize, PanelLeftClose, PanelLeftOpen, Radio, Settings, Sparkles } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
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
import { LIBRARY_SECTIONS, type LibrarySection } from '@/data/music/library';
import { useLibraryPlaylists, useSignedIn } from '@/data/music/queries';
import { useSpotifyPlaylists } from '@/data/spotify/queries';
import { useSpotifySignedIn } from '@/extension/useSpotifyAuth';
import { useUi } from '@/state/ui';
import { AccountButton } from './AccountButton';

interface NavItem {
  to: string;
  label: string;
  Icon: (props: NavIconProps) => React.ReactNode;
}

const PRIMARY: NavItem[] = [
  { to: '/search', label: 'Search', Icon: SearchIcon },
  { to: '/home', label: 'Home', Icon: HomeIcon },
  { to: '/new', label: 'New', Icon: NewIcon },
  { to: '/radio', label: 'Radio', Icon: ({ size, className }) => <Radio size={size ? size - 6 : 18} className={className} /> },
  { to: '/smart-playlists', label: 'Smart Lists', Icon: ({ size, className }) => <Sparkles size={size ? size - 6 : 18} className={className} /> },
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
  'group flex h-9 items-center gap-2 mb-0.5 p-1 rounded-nav type-body-reduced text-primary hover:bg-quinary aria-[current=page]:bg-nav-selected transition-colors';
const itemCollapsed =
  'group flex h-10 w-10 mx-auto items-center justify-center mb-1 rounded-nav text-primary hover:bg-quinary aria-[current=page]:bg-nav-selected transition-colors';
const icon = 'inline-grid size-6 flex-none place-items-center text-primary group-aria-[current=page]:text-key';
const navLabel = 'min-w-0 truncate';
// "Library", "Playlists" (report §1: 12px/15px 600, secondary, padding 4px 8px).
const sectionHeader = 'mt-4 px-2 py-1 type-callout-emphasized text-secondary';
const list = 'flex flex-col';

function NavList({ items, onNavigate, collapsed }: { items: NavItem[]; onNavigate: () => void; collapsed: boolean }) {
  return (
    <ul className={list}>
      {items.map(({ to, label, Icon }) => (
        <li key={to}>
          <PrefetchNavLink
            to={to}
            className={collapsed ? itemCollapsed : item}
            onClick={onNavigate}
            title={collapsed ? label : undefined}
          >
            <Icon size={24} className={icon} />
            {!collapsed && <span className={navLabel}>{label}</span>}
          </PrefetchNavLink>
        </li>
      ))}
    </ul>
  );
}

/** Library and Playlists (report §1), once YouTube requests are made as the user. */
function LibraryNav({ onNavigate, collapsed }: { onNavigate: () => void; collapsed: boolean }) {
  const playlists = useLibraryPlaylists();
  return (
    <>
      {collapsed ? (
        <div className="my-2 mx-auto w-6 border-t border-white/10" aria-hidden="true" />
      ) : (
        <h2 className={sectionHeader}>Library</h2>
      )}
      <NavList items={LIBRARY} onNavigate={onNavigate} collapsed={collapsed} />
      {collapsed ? (
        <div className="my-2 mx-auto w-6 border-t border-white/10" aria-hidden="true" />
      ) : (
        <h2 className={sectionHeader}>Playlists</h2>
      )}
      <ul className={list}>
        <li>
          <PrefetchNavLink
            to="/library/playlists"
            className={collapsed ? itemCollapsed : item}
            onClick={onNavigate}
            title={collapsed ? LIBRARY_SECTIONS.playlists.title : undefined}
          >
            <AllPlaylistsIcon size={24} className={icon} />
            {!collapsed && <span className={navLabel}>{LIBRARY_SECTIONS.playlists.title}</span>}
          </PrefetchNavLink>
        </li>
        {playlists.data?.map((playlist) => (
          <li key={playlist.id}>
            <PrefetchNavLink
              to={hrefFor(playlist) ?? '/library/playlists'}
              className={collapsed ? itemCollapsed : item}
              onClick={onNavigate}
              title={collapsed ? playlist.title : undefined}
            >
              <span className={icon}>
                <ListMusic size={17} strokeWidth={1.8} />
              </span>
              {!collapsed && <span className={navLabel}>{playlist.title}</span>}
            </PrefetchNavLink>
          </li>
        ))}
      </ul>
    </>
  );
}

/** Spotify's playlists, once the extension can read them as the user (prompt §7.1). */
function SpotifyNav({ onNavigate, collapsed }: { onNavigate: () => void; collapsed: boolean }) {
  const playlists = useSpotifyPlaylists();
  return (
    <>
      {collapsed ? (
        <div className="my-2 mx-auto w-6 border-t border-white/10" aria-hidden="true" />
      ) : (
        <h2 className={sectionHeader}>Spotify</h2>
      )}
      <ul className={list}>
        <li>
          <PrefetchNavLink
            to="/spotify"
            end
            className={collapsed ? itemCollapsed : item}
            onClick={onNavigate}
            title={collapsed ? 'All Spotify Playlists' : undefined}
          >
            <AllPlaylistsIcon size={24} className={icon} />
            {!collapsed && <span className={navLabel}>All Spotify Playlists</span>}
          </PrefetchNavLink>
        </li>
        {playlists.data?.map((playlist) => (
          <li key={playlist.id}>
            <PrefetchNavLink
              to={`/spotify/playlist/${encodeURIComponent(playlist.id)}`}
              className={collapsed ? itemCollapsed : item}
              onClick={onNavigate}
              title={collapsed ? playlist.name : undefined}
            >
              <span className={icon}>
                <ListMusic size={17} strokeWidth={1.8} />
              </span>
              {!collapsed && <span className={navLabel}>{playlist.name}</span>}
            </PrefetchNavLink>
          </li>
        ))}
      </ul>
    </>
  );
}

function useFullscreen() {
  const [isFullscreen, setIsFullscreen] = useState(Boolean(document.fullscreenElement));

  useEffect(() => {
    const handler = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', handler);
    return () => document.removeEventListener('fullscreenchange', handler);
  }, []);

  const toggle = useCallback(() => {
    if (!document.fullscreenElement) {
      document.documentElement.requestFullscreen().catch(() => {});
    } else {
      document.exitFullscreen().catch(() => {});
    }
  }, []);

  return { isFullscreen, toggle };
}

/** The left glass sidebar (report §1). */
export function Sidebar() {
  const drawerOpen = useUi((s) => s.drawerOpen);
  const setDrawerOpen = useUi((s) => s.setDrawerOpen);
  const sidebarCollapsed = useUi((s) => s.sidebarCollapsed);
  const toggleSidebar = useUi((s) => s.toggleSidebar);
  const signedIn = useSignedIn();
  const spotifySignedIn = useSpotifySignedIn();
  const { isFullscreen, toggle: toggleFullscreen } = useFullscreen();
  const close = () => setDrawerOpen(false);

  // On small mobile screens, the drawer is always displayed expanded when open
  const collapsed = sidebarCollapsed && !drawerOpen;

  return (
    <>
      {/* Below 484px the sidebar is a drawer opened from the top bar's menu button. */}
      <nav
        className="absolute inset-y-0 left-0 z-(--z-web-chrome) flex w-(--web-navigation-width) flex-col glass-material transition-[width,transform] duration-(--duration-panel) ease-panel max-sm:w-[min(300px,82vw)] max-sm:-translate-x-full max-sm:shadow-glass max-sm:data-[open=true]:translate-none"
        data-open={drawerOpen}
        aria-label="Main"
      >
        {/* Top Header: Logo at top left corner, Fullscreen and Sidebar Collapse controls */}
        {collapsed ? (
          <div className="flex flex-col items-center gap-2.5 pt-3 pb-2 px-2">
            <PrefetchLink
              to="/home"
              className="grid place-items-center rounded-[8px] p-1 hover:opacity-90 transition-opacity"
              aria-label="Hemu, Home"
              title="Hemu Home"
              onClick={close}
            >
              <LogoMark size={32} className="rounded-[8px] shadow-sm flex-none" />
            </PrefetchLink>
            <button
              className="grid size-8 place-items-center rounded-nav text-secondary hover:bg-quinary hover:text-primary transition-colors max-sm:hidden"
              aria-label="Expand sidebar"
              title="Expand sidebar"
              onClick={toggleSidebar}
            >
              <PanelLeftOpen size={17} strokeWidth={2} />
            </button>
          </div>
        ) : (
          <div className="flex h-16 items-center justify-between px-4 pt-2">
            <PrefetchLink
              to="/home"
              className="inline-flex items-center gap-2.5 rounded-[8px] p-1 hover:opacity-90 transition-opacity"
              aria-label="Hemu, Home"
              onClick={close}
            >
              <LogoMark size={28} className="rounded-[7px] shadow-sm flex-none" />
              <span className="type-[700_20px/24px] tracking-tight text-primary">Hemu</span>
            </PrefetchLink>
            <div className="flex items-center gap-1">
              <button
                className="grid size-8 place-items-center rounded-nav text-secondary hover:bg-quinary hover:text-primary transition-colors"
                aria-label={isFullscreen ? 'Exit Fullscreen' : 'Enter Fullscreen'}
                title={isFullscreen ? 'Exit Fullscreen' : 'Enter Fullscreen'}
                onClick={toggleFullscreen}
              >
                {isFullscreen ? <Minimize size={16} strokeWidth={2} /> : <Maximize size={16} strokeWidth={2} />}
              </button>
              <button
                className="grid size-8 place-items-center rounded-nav text-secondary hover:bg-quinary hover:text-primary transition-colors max-sm:hidden"
                aria-label="Collapse sidebar"
                title="Collapse sidebar"
                onClick={toggleSidebar}
              >
                <PanelLeftClose size={17} strokeWidth={2} />
              </button>
            </div>
          </div>
        )}

        {/* Scrollable Navigation */}
        <div className={`min-h-0 flex-1 overflow-y-auto [scrollbar-width:none] ${collapsed ? 'px-2' : 'pr-3 pl-5'}`}>
          <NavList items={PRIMARY} onNavigate={close} collapsed={collapsed} />
          {signedIn && <LibraryNav onNavigate={close} collapsed={collapsed} />}
          {spotifySignedIn && <SpotifyNav onNavigate={close} collapsed={collapsed} />}
        </div>

        {/* Bottom Pill: Account profile and Settings button */}
        {collapsed ? (
          <div className="flex flex-col items-center gap-2 pt-2 px-2 pb-4">
            <div className="flex flex-col items-center gap-1.5 rounded-pill bg-white/[0.06] border border-white/[0.08] backdrop-blur-md p-1.5 shadow-sm">
              <AccountButton collapsed />
              <PrefetchNavLink
                to="/settings"
                className="grid size-8 place-items-center rounded-full text-secondary hover:bg-white/10 hover:text-primary transition-colors aria-[current=page]:bg-white/15 aria-[current=page]:text-primary"
                aria-label="Settings"
                title="Settings"
                onClick={close}
              >
                <Settings size={16} strokeWidth={2} />
              </PrefetchNavLink>
              <button
                className="grid size-8 place-items-center rounded-full text-secondary hover:bg-white/10 hover:text-primary transition-colors"
                aria-label={isFullscreen ? 'Exit Fullscreen' : 'Enter Fullscreen'}
                title={isFullscreen ? 'Exit Fullscreen' : 'Enter Fullscreen'}
                onClick={toggleFullscreen}
              >
                {isFullscreen ? <Minimize size={15} strokeWidth={2} /> : <Maximize size={15} strokeWidth={2} />}
              </button>
            </div>
          </div>
        ) : (
          <div className="pt-2 px-3 pb-4">
            <div className="flex items-center justify-between gap-1 rounded-pill bg-white/[0.06] border border-white/[0.08] backdrop-blur-md p-1.5 shadow-sm transition-colors hover:bg-white/[0.09]">
              <div className="min-w-0 flex-1">
                <AccountButton />
              </div>
              <PrefetchNavLink
                to="/settings"
                className="grid size-8 flex-none place-items-center rounded-full text-secondary hover:bg-white/10 hover:text-primary transition-colors aria-[current=page]:bg-white/15 aria-[current=page]:text-primary"
                aria-label="Settings"
                title="Settings"
                onClick={close}
              >
                <Settings size={16} strokeWidth={2} />
              </PrefetchNavLink>
            </div>
          </div>
        )}
      </nav>
      {drawerOpen && <div className="absolute inset-0 z-[calc(var(--z-web-chrome)-1)] hidden bg-scrim max-sm:block" onClick={close} aria-hidden="true" />}
    </>
  );
}
