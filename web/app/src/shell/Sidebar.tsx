import { ArrowDownCircle, ArrowUpRight, Check, ChevronDown, ChevronRight, Folder, FolderOpen, FolderPlus, History, ListMusic, PanelLeft, PictureInPicture2, Search, Settings, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { MdOutlineExtension } from 'react-icons/md';
import { desktop } from '@/lib/desktop';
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
import { config } from '@/config';
import { LIBRARY_SECTIONS, type LibrarySection } from '@/data/music/library';
import { useAddToPlaylist, useLibraryPlaylists, useSignedIn } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { TRACK_DRAG } from '@/components/music/TrackList';
import { SmartCover } from '@/components/music/SmartCover';
import { SMART_PLAYLISTS } from '@/state/history';
import { useSpotifyPlaylists } from '@/data/spotify/queries';
import { useExtensionUpdate } from '@/extension/useExtensionUpdate';
import { useSpotifySignedIn } from '@/extension/useSpotifyAuth';
import { useOffline } from '@/playback/offline';
import { usePlayer } from '@/state/player';
import { useUi, type PlaylistFolder } from '@/state/ui';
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
  'sidebar-row group relative flex h-9 w-full items-center text-start gap-2.5 mb-px px-1.5 rounded-[10px] type-body-reduced text-primary';
// Apple's glyphs, drawn at 24px (their 24-unit box), which the user preferred to Apple's own 28px.
const icon = 'sidebar-icon inline-grid size-6 flex-none place-items-center text-primary group-aria-[current=page]:text-key';
const navLabel = 'sidebar-label min-w-0 flex-1 truncate';
const list = 'flex flex-col';

/** The source of what's playing, so its playlist row can show the playing bars. */
function usePlayingSource(): string | null {
  return usePlayer((s) => (s.status === 'playing' || s.status === 'buffering' ? (s.queue[s.index]?.source?.id ?? null) : null));
}

/** Three bouncing bars, as Music marks the playing playlist. */
function PlayingBars() {
  return (
    <span className="sidebar-bars ml-auto flex h-3 flex-none items-end gap-[2px] pe-1 text-key" aria-label="Playing">
      <i />
      <i />
      <i />
    </span>
  );
}

/** A playlist's cover, small and rounded; the list glyph when it has none. */
function Cover({ src }: { src: string | null | undefined }) {
  return src ? (
    <span className={icon}>
      <img src={src} alt="" className="size-6 rounded-[5px] object-cover shadow-[0_0_0_0.5px_rgb(0_0_0/0.25)]" loading="lazy" referrerPolicy="no-referrer" />
    </span>
  ) : (
    <span className={icon}>
      <ListMusic size={17} strokeWidth={1.8} />
    </span>
  );
}

/**
 * A section heading with Music's disclosure chevron: it shows on hover and
 * folds the section away. Playlist sections also get a filter.
 */
function Section({
  name,
  filter,
  onFilter,
  onNewFolder,
  onDropPlaylist,
  children,
}: {
  name: string;
  filter?: string;
  onFilter?: (value: string) => void;
  onNewFolder?: () => void;
  /** A playlist dragged onto the heading leaves its folder. */
  onDropPlaylist?: (key: string) => void;
  children: React.ReactNode;
}) {
  const folded = useUi((s) => !!s.foldedSections[name]);
  const toggleSection = useUi((s) => s.toggleSection);
  const [searching, setSearching] = useState(false);
  return (
    <section className="sidebar-section">
      <div
        className="sidebar-heading group/heading mt-4 flex h-6 items-center gap-1 rounded-[6px] px-2"
        onDragOver={(e) => {
          if (onDropPlaylist && e.dataTransfer.types.includes('application/x-bitchord-playlist')) e.preventDefault();
        }}
        onDrop={(e) => {
          const key = e.dataTransfer.getData('application/x-bitchord-playlist');
          if (key) onDropPlaylist?.(key);
        }}
      >
        <button
          className="flex min-w-0 flex-1 items-center gap-1 text-start type-callout-emphasized text-secondary"
          aria-expanded={!folded}
          onClick={() => toggleSection(name)}
        >
          <span className="truncate">{name}</span>
          <ChevronDown
            size={12}
            strokeWidth={2.6}
            className={`flex-none opacity-0 transition-[opacity,transform] duration-200 group-hover/heading:opacity-100 ${folded ? '-rotate-90' : ''}`}
          />
        </button>
        {onNewFolder && !folded && (
          <button
            className="grid size-5 place-items-center rounded-[5px] text-secondary opacity-0 transition-opacity duration-150 group-hover/heading:opacity-100 hover:bg-quinary hover:text-primary"
            aria-label="New Folder"
            title="New Folder"
            onClick={onNewFolder}
          >
            <FolderPlus size={13} strokeWidth={2.2} />
          </button>
        )}
        {onFilter && !folded && (
          <button
            className="grid size-5 place-items-center rounded-[5px] text-secondary opacity-0 transition-opacity duration-150 group-hover/heading:opacity-100 hover:bg-quinary hover:text-primary data-on:opacity-100"
            data-on={searching || !!filter || undefined}
            aria-label={`Filter ${name}`}
            title={`Filter ${name}`}
            onClick={() => {
              if (searching) onFilter('');
              setSearching(!searching);
            }}
          >
            {searching ? <X size={12} strokeWidth={2.6} /> : <Search size={12} strokeWidth={2.6} />}
          </button>
        )}
      </div>
      {onFilter && searching && !folded && (
        <input
          autoFocus
          value={filter}
          onChange={(e) => onFilter(e.currentTarget.value)}
          onKeyDown={(e) => {
            if (e.key === 'Escape') {
              onFilter('');
              setSearching(false);
            }
          }}
          placeholder="Filter"
          aria-label={`Filter ${name}`}
          className="sidebar-filter mx-1 mt-1 mb-1.5 h-7 rounded-[8px] px-2.5 type-callout text-primary placeholder:text-tertiary"
          spellCheck={false}
        />
      )}
      <div className="sidebar-fold grid transition-[grid-template-rows,opacity] duration-300 ease-[cubic-bezier(.32,.72,0,1)]" data-folded={folded || undefined}>
        <div className="min-h-0 overflow-hidden">{children}</div>
      </div>
    </section>
  );
}

const matches = (name: string, filter: string) => name.toLocaleLowerCase().includes(filter.trim().toLocaleLowerCase());

function NavList({ items, onNavigate }: { items: NavItem[]; onNavigate: () => void }) {
  return (
    <ul className={list}>
      {items.map(({ to, label, Icon }) => (
        <li key={to}>
          <PrefetchNavLink to={to} className={item} onClick={onNavigate} data-tip={label}>
            <Icon size={24} className={icon} />
            <span className={navLabel}>{label}</span>
          </PrefetchNavLink>
        </li>
      ))}
    </ul>
  );
}

interface PlaylistRow {
  key: string;
  title: string;
  to: string;
  cover: string | null | undefined;
  playing: boolean;
  /** A YouTube Music playlist of the user's: songs dropped on it are added. */
  dropTo?: string;
}

const PLAYLIST_DRAG = 'application/x-bitchord-playlist';

/** A playlist row: opens it, drags into folders, and takes dropped songs. */
function PlaylistLink({ row, onNavigate }: { row: PlaylistRow; onNavigate: () => void }) {
  const add = useAddToPlaylist();
  const [over, setOver] = useState(false);
  const [done, setDone] = useState(false);
  return (
    <PrefetchNavLink
      to={row.to}
      className={item}
      data-drop={over || undefined}
      onClick={onNavigate}
      data-tip={row.title}
      draggable
      onDragStart={(e) => {
        e.dataTransfer.effectAllowed = 'move';
        e.dataTransfer.setData(PLAYLIST_DRAG, row.key);
      }}
      onDragOver={(e) => {
        if (row.dropTo && e.dataTransfer.types.includes(TRACK_DRAG)) {
          e.preventDefault();
          e.dataTransfer.dropEffect = 'copy';
          setOver(true);
        }
      }}
      onDragLeave={() => setOver(false)}
      onDrop={(e) => {
        setOver(false);
        const raw = e.dataTransfer.getData(TRACK_DRAG);
        if (!raw || !row.dropTo) return;
        e.preventDefault();
        const track = JSON.parse(raw) as Track;
        add.mutate({ playlistId: row.dropTo, videoId: track.videoId });
        setDone(true);
        setTimeout(() => setDone(false), 1400);
      }}
    >
      <Cover src={row.cover} />
      <span className={navLabel}>{row.title}</span>
      {done ? <Check size={14} strokeWidth={2.6} className="sidebar-label flex-none text-key" /> : row.playing && <PlayingBars />}
    </PrefetchNavLink>
  );
}

/** A folder of playlists: folds open, renames in place, takes playlists dragged onto it. */
function FolderRow({ folder, rows, onNavigate, editing, onEdited }: { folder: PlaylistFolder; rows: PlaylistRow[]; onNavigate: () => void; editing: boolean; onEdited: () => void }) {
  const open = useUi((s) => !s.foldedSections[`folder:${folder.id}`]);
  const toggleSection = useUi((s) => s.toggleSection);
  const { renameFolder, removeFolder, fileInFolder } = useUi.getState();
  const [over, setOver] = useState(false);
  const [name, setName] = useState(folder.name);
  return (
    <li>
      <div
        className={`${item} cursor-default`}
        data-drop={over || undefined}
        data-tip={folder.name}
        onClick={() => !editing && toggleSection(`folder:${folder.id}`)}
        onDoubleClick={(e) => {
          e.preventDefault();
          onEdited();
        }}
        onContextMenu={(e) => {
          e.preventDefault();
          if (confirm(`Delete the folder “${folder.name}”? Its playlists stay in the sidebar.`)) removeFolder(folder.id);
        }}
        onDragOver={(e) => {
          if (e.dataTransfer.types.includes(PLAYLIST_DRAG)) {
            e.preventDefault();
            setOver(true);
          }
        }}
        onDragLeave={() => setOver(false)}
        onDrop={(e) => {
          setOver(false);
          const key = e.dataTransfer.getData(PLAYLIST_DRAG);
          if (key) fileInFolder(key, folder.id);
        }}
      >
        <span className={icon}>{open ? <FolderOpen size={17} strokeWidth={1.8} /> : <Folder size={17} strokeWidth={1.8} />}</span>
        {editing ? (
          <input
            autoFocus
            value={name}
            onChange={(e) => setName(e.currentTarget.value)}
            onFocus={(e) => e.currentTarget.select()}
            onBlur={() => {
              renameFolder(folder.id, name);
              onEdited();
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === 'Escape') e.currentTarget.blur();
            }}
            onClick={(e) => e.stopPropagation()}
            className="sidebar-filter sidebar-label m-0 h-6 min-w-0 flex-1 px-1.5 type-body-reduced"
          />
        ) : (
          <span className={navLabel}>{folder.name}</span>
        )}
        <ChevronRight size={13} strokeWidth={2.4} className={`sidebar-label flex-none text-tertiary transition-transform duration-200 ${open ? 'rotate-90' : ''}`} />
      </div>
      <div className="sidebar-fold grid transition-[grid-template-rows,opacity] duration-300" data-folded={!open || undefined}>
        <ul className={`${list} min-h-0 overflow-hidden ps-4 [nav[data-collapsed]_&]:ps-0`}>
          {rows.map((row) => (
            <li key={row.key}>
              <PlaylistLink row={row} onNavigate={onNavigate} />
            </li>
          ))}
          {rows.length === 0 && <li className="sidebar-label px-2 py-1 type-callout text-tertiary">Drag playlists here</li>}
        </ul>
      </div>
    </li>
  );
}

/** A section of playlists: its "All" row, its folders, then the loose playlists. */
function PlaylistSection({
  name,
  all,
  rows,
  onNavigate,
}: {
  name: string;
  all: { to: string; title: string; end?: boolean };
  rows: PlaylistRow[];
  onNavigate: () => void;
}) {
  const [filter, setFilter] = useState('');
  const folders = useUi((s) => s.folders).filter((f) => f.section === name);
  const [editing, setEditing] = useState<string | null>(null);
  const { addFolder, fileInFolder } = useUi.getState();
  const filed = new Set(folders.flatMap((f) => f.keys));
  const byKey = new Map(rows.map((r) => [r.key, r]));
  const shown = filter ? rows.filter((r) => matches(r.title, filter)) : rows.filter((r) => !filed.has(r.key));
  return (
    <Section
      name={name}
      filter={filter}
      onFilter={setFilter}
      onNewFolder={() => setEditing(addFolder(name))}
      onDropPlaylist={(key) => fileInFolder(key, null)}
    >
      <ul className={list}>
        {!filter && (
          <li>
            <PrefetchNavLink to={all.to} end={all.end} className={item} onClick={onNavigate} data-tip={all.title}>
              <AllPlaylistsIcon size={24} className={icon} />
              <span className={navLabel}>{all.title}</span>
            </PrefetchNavLink>
          </li>
        )}
        {!filter &&
          folders.map((folder) => (
            <FolderRow
              key={folder.id}
              folder={folder}
              rows={folder.keys.map((k) => byKey.get(k)).filter((r): r is PlaylistRow => !!r)}
              onNavigate={onNavigate}
              editing={editing === folder.id}
              onEdited={() => setEditing(editing === folder.id ? null : folder.id)}
            />
          ))}
        {shown.map((row) => (
          <li key={row.key}>
            <PlaylistLink row={row} onNavigate={onNavigate} />
          </li>
        ))}
        {filter && shown.length === 0 && <li className="px-2 py-1.5 type-callout text-tertiary">No Matches</li>}
      </ul>
    </Section>
  );
}

/** The user's YouTube Music playlists, once YouTube requests are made as the user. */
function PlaylistsNav({ onNavigate }: { onNavigate: () => void }) {
  const playlists = useLibraryPlaylists();
  const playing = usePlayingSource();
  const rows: PlaylistRow[] = (playlists.data ?? []).map((p) => ({
    key: `yt:${p.id}`,
    title: p.title,
    to: hrefFor(p) ?? '/library/playlists',
    cover: p.thumbnail,
    playing: !!playing && (playing === p.id || playing === `VL${p.id}` || `VL${playing}` === p.id),
    // Liked Music and auto playlists can't be added to; the server refuses quietly.
    dropTo: p.id.replace(/^VL/, ''),
  }));
  return <PlaylistSection name="Playlists" all={{ to: '/library/playlists', title: LIBRARY_SECTIONS.playlists.title }} rows={rows} onNavigate={onNavigate} />;
}

/** A row with a lucide glyph, for the app's own places (Downloaded, Recently Played…). */
function GlyphRow({ to, label, Glyph, end, trailing, onNavigate }: { to: string; label: string; Glyph: typeof History; end?: boolean; trailing?: React.ReactNode; onNavigate: () => void }) {
  return (
    <li>
      <PrefetchNavLink to={to} end={end} className={item} onClick={onNavigate} data-tip={label}>
        <span className={icon}>
          <Glyph size={19} strokeWidth={1.85} />
        </span>
        <span className={navLabel}>{label}</span>
        {trailing}
      </PrefetchNavLink>
    </li>
  );
}

/** Library: what's on this computer first, then the YouTube Music library once signed in. */
function LibraryNav({ signedIn, onNavigate }: { signedIn: boolean; onNavigate: () => void }) {
  const downloads = useOffline((s) => s.items.length);
  const downloading = useOffline((s) => Object.values(s.active).filter((v) => v >= 0).length);
  return (
    <Section name="Library">
      <ul className={list}>
        <GlyphRow to="/smart/history" label="Recently Played" Glyph={History} onNavigate={onNavigate} />
        <GlyphRow
          to="/downloads"
          label="Downloaded"
          Glyph={ArrowDownCircle}
          onNavigate={onNavigate}
          trailing={
            downloading > 0 ? (
              <span className="sidebar-count sidebar-count-busy" title={`Downloading ${downloading}`}>
                {downloading}
              </span>
            ) : downloads > 0 ? (
              <span className="sidebar-count">{downloads}</span>
            ) : null
          }
        />
      </ul>
      {signedIn && <NavList items={LIBRARY} onNavigate={onNavigate} />}
    </Section>
  );
}

/** Spotify's playlists, once the extension can read them as the user (prompt §7.1). */
function SpotifyNav({ onNavigate }: { onNavigate: () => void }) {
  const playlists = useSpotifyPlaylists();
  const playing = usePlayingSource();
  const rows: PlaylistRow[] = (playlists.data ?? []).map((p) => ({
    key: `sp:${p.id}`,
    title: p.name,
    to: `/spotify/playlist/${encodeURIComponent(p.id)}`,
    cover: p.imageUrl,
    playing: !!playing && playing.endsWith(p.id),
  }));
  return <PlaylistSection name="Spotify" all={{ to: '/spotify', title: 'All Spotify Playlists', end: true }} rows={rows} onNavigate={onNavigate} />;
}

/** The Smart Playlists, built from what you play on this computer. */
function SmartNav({ onNavigate }: { onNavigate: () => void }) {
  return (
    <Section name="Smart Playlists">
      <ul className={list}>
        {SMART_PLAYLISTS.slice(0, 4).map((p) => (
          <li key={p.id}>
            <PrefetchNavLink to={`/smart/${p.id}`} className={item} onClick={onNavigate} data-tip={p.title}>
              <span className={icon}>
                <SmartCover list={p} size={24} />
              </span>
              <span className={navLabel}>{p.title}</span>
            </PrefetchNavLink>
          </li>
        ))}
        <li>
          <PrefetchNavLink to="/smart" end className={item} onClick={onNavigate} data-tip="All Smart Playlists">
            <AllPlaylistsIcon size={24} className={icon} />
            <span className={navLabel}>All Smart Playlists</span>
          </PrefetchNavLink>
        </li>
      </ul>
    </Section>
  );
}

/**
 * The collapsed rail's labels: a small glass bubble beside the row under the
 * pointer. Rendered on <body>, as the sidebar's glass would clip it.
 */
function RailTooltip({ nav, enabled }: { nav: React.RefObject<HTMLElement | null>; enabled: boolean }) {
  const [tip, setTip] = useState<{ text: string; top: number; left: number } | null>(null);
  useEffect(() => {
    const el = nav.current;
    if (!el || !enabled) {
      setTip(null);
      return;
    }
    const over = (e: PointerEvent) => {
      const row = (e.target as HTMLElement).closest<HTMLElement>('[data-tip]');
      if (!row || !el.contains(row)) return setTip(null);
      const r = row.getBoundingClientRect();
      setTip({ text: row.dataset.tip ?? '', top: r.top + r.height / 2, left: el.getBoundingClientRect().right + 8 });
    };
    const hide = () => setTip(null);
    el.addEventListener('pointerover', over);
    el.addEventListener('pointerleave', hide);
    el.addEventListener('pointerdown', hide);
    el.addEventListener('scroll', hide, true);
    return () => {
      el.removeEventListener('pointerover', over);
      el.removeEventListener('pointerleave', hide);
      el.removeEventListener('pointerdown', hide);
      el.removeEventListener('scroll', hide, true);
    };
  }, [nav, enabled]);
  if (!tip || !tip.text) return null;
  return createPortal(
    <div className="rail-tip" style={{ top: tip.top, left: tip.left }} role="tooltip" key={tip.text + tip.top}>
      {tip.text}
    </div>,
    document.body,
  );
}

/** The macOS "sidebar.left" toggle; in the sidebar's head and the title bar. */
export function SidebarToggle({ className = '' }: { className?: string }) {
  const collapsed = useUi((s) => s.sidebarCollapsed);
  const toggleSidebar = useUi((s) => s.toggleSidebar);
  return (
    <button
      className={`grid size-7 place-items-center rounded-[7px] text-secondary transition-[background-color,color] duration-150 hover:bg-quinary hover:text-primary ${className}`}
      aria-label={collapsed ? 'Show Sidebar' : 'Hide Sidebar'}
      aria-pressed={!collapsed}
      title={`${collapsed ? 'Show' : 'Hide'} Sidebar (Ctrl+\\)`}
      onClick={toggleSidebar}
    >
      <PanelLeft size={17} strokeWidth={1.9} />
    </button>
  );
}

/** The left glass sidebar (report §1). */
export function Sidebar() {
  const drawerOpen = useUi((s) => s.drawerOpen);
  const setDrawerOpen = useUi((s) => s.setDrawerOpen);
  const update = useExtensionUpdate();
  const signedIn = useSignedIn();
  const spotifySignedIn = useSpotifySignedIn();
  const collapsed = useUi((s) => s.sidebarCollapsed);
  const toggleSidebar = useUi((s) => s.toggleSidebar);
  const close = () => setDrawerOpen(false);
  const navRef = useRef<HTMLElement>(null);

  // Ctrl+\ folds the sidebar, as ⌃⌘S does on the Mac.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key === '\\') {
        e.preventDefault();
        toggleSidebar();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [toggleSidebar]);

  return (
    <>
      {/* Below 484px the sidebar is a drawer opened from the top bar's menu button. */}
      <nav
        ref={navRef}
        className="absolute inset-y-0 left-0 z-(--z-web-chrome) flex w-(--web-navigation-width) flex-col glass-material max-sm:w-[min(300px,82vw)] max-sm:-translate-x-full max-sm:shadow-glass max-sm:transition-transform max-sm:duration-(--duration-panel) max-sm:ease-panel max-sm:data-[open=true]:translate-none"
        data-open={drawerOpen}
        data-collapsed={collapsed || undefined}
        data-gpu-glass="sidebar"
        aria-label="Main"
      >
        <div className="sidebar-head flex h-[72px] flex-none items-center justify-between ps-5 pe-3">
          <PrefetchLink to="/home" className="sidebar-brand inline-flex items-center gap-2.5 rounded-[10px]" aria-label="BitChord, Home" data-tip="BitChord" onClick={close}>
            <span className="sidebar-logo grid size-8 flex-none place-items-center rounded-[9px] text-white">
              <LogoMark size={18} />
            </span>
            <span className="sidebar-label type-[700_18px/22px] tracking-[-0.015em]">BitChord</span>
          </PrefetchLink>
          {!desktop && <SidebarToggle className="sidebar-head-toggle max-sm:hidden" />}
        </div>
        <div className="sidebar-scroll min-h-0 flex-1 overflow-y-auto px-3 pb-3 [scrollbar-width:none]">
          <NavList items={PRIMARY} onNavigate={close} />
          <LibraryNav signedIn={signedIn} onNavigate={close} />
          {signedIn && <PlaylistsNav onNavigate={close} />}
          <SmartNav onNavigate={close} />
          {spotifySignedIn && <SpotifyNav onNavigate={close} />}
        </div>
        <div className="sidebar-foot flex flex-none flex-col gap-1.5 px-3 pt-2 pb-3">
          {!desktop && (
            <PrefetchNavLink to="/extension" className={item} onClick={close} data-tip="BitChord Extension">
              {/* Chrome's own toolbar glyph for extensions (Material "extension"). */}
              <span className={icon}>
                <MdOutlineExtension size={18} />
              </span>
              <span className={navLabel}>BitChord Extension</span>
              {update.state === 'available' && (
                <span className="sidebar-label ml-auto flex-none rounded-[10px] bg-key px-[7px] py-0.5 type-subhead-emphasized text-white" title={`Version ${update.latest.version} is available`}>
                  Update
                </span>
              )}
            </PrefetchNavLink>
          )}
          <div className="sidebar-dock flex items-center gap-0.5 rounded-[14px] p-1">
            <div className="sidebar-account min-w-0 flex-1">
              <AccountButton />
            </div>
            {desktop && (
              <button className="sidebar-dock-button" onClick={() => desktop?.miniPlayer()} aria-label="Mini Player" data-tip="Mini Player  Ctrl Alt M">
                <PictureInPicture2 size={17} strokeWidth={1.9} />
              </button>
            )}
            <PrefetchNavLink to="/settings" className="sidebar-dock-button" aria-label="Settings" data-tip="Settings" onClick={close}>
              <Settings size={17} strokeWidth={1.9} />
            </PrefetchNavLink>
          </div>
          {!desktop && (
            <a className="sidebar-label inline-flex items-center gap-1 ps-2 type-callout text-secondary hover:text-primary" href={config.androidAppUrl} target="_blank" rel="noreferrer">
              <span>Get the Android app</span>
              <ArrowUpRight size={13} strokeWidth={2} />
            </a>
          )}
        </div>
      </nav>
      <RailTooltip nav={navRef} enabled={collapsed} />
      {drawerOpen && <div className="absolute inset-0 z-[calc(var(--z-web-chrome)-1)] hidden bg-scrim max-sm:block" onClick={close} aria-hidden="true" />}
    </>
  );
}
