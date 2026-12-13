import { ChevronRight, MoreHorizontal, Search, X } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import {
  AddToPlaylistIcon,
  DownloadIcon,
  PlayLastIcon,
  PlayNextIcon,
  ShareIcon,
  SortIcon,
} from '@/components/icons/MenuIcons';
import { detailButton } from '@/components/music/DetailHeader';
import { PlaylistChoices } from '@/components/music/TrackMenu';
import { prepareTracks, type ListContext } from '@/components/music/play';
import { useSignedIn } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { downloadTrack, useDownloads } from '@/playback/download';
import { usePlayer } from '@/state/player';
import { copyText, toast } from '@/state/toast';

export type AlbumSortOrder = 'default' | 'title-asc' | 'title-desc' | 'reverse';

const SORT_OPTIONS: { value: AlbumSortOrder; label: string }[] = [
  { value: 'default', label: 'Default order' },
  { value: 'title-asc', label: 'Alphabetical (A to Z)' },
  { value: 'title-desc', label: 'Alphabetical (Z to A)' },
  { value: 'reverse', label: 'Reverse order' },
];

export function sortAlbumTracks(tracks: Track[], sort: AlbumSortOrder): Track[] {
  if (sort === 'default') return tracks;
  if (sort === 'reverse') return [...tracks].reverse();
  const dir = sort === 'title-asc' ? 1 : -1;
  return tracks
    .map((track, position) => ({ track, position }))
    .sort((a, b) => {
      const cmp = a.track.title.localeCompare(b.track.title, undefined, { sensitivity: 'base' });
      return cmp !== 0 ? cmp * dir : a.position - b.position;
    })
    .map((entry) => entry.track);
}

export const albumShareUrl = (albumId: string) => `https://music.youtube.com/browse/${albumId}`;

function AlbumMenuItems({
  albumId,
  tracks,
  context,
  onClose,
}: {
  albumId: string;
  tracks: Track[];
  context: ListContext;
  onClose: () => void;
}) {
  const [view, setView] = useState<'main' | 'playlists'>('main');
  const signedIn = useSignedIn();
  const activeDownloads = useDownloads((s) => s.active);

  const playableTracks = useMemo(
    () => prepareTracks(tracks.filter((t) => !t.unavailable), context),
    [tracks, context],
  );
  const addableIds = useMemo(
    () => playableTracks.map((t) => t.videoId).filter((id) => id && !id.startsWith('src:')),
    [playableTracks],
  );
  const downloading = playableTracks.some((t) => t.videoId in activeDownloads);

  if (view === 'playlists') {
    return <PlaylistChoices videoId={addableIds} onDone={onClose} onBack={() => setView('main')} />;
  }

  const { playNext, addToQueue } = usePlayer.getState();

  const downloadAll = async () => {
    onClose();
    if (!playableTracks.length) return;
    toast(`Downloading ${playableTracks.length} song${playableTracks.length === 1 ? '' : 's'}…`);
    for (const track of playableTracks) {
      if (track.videoId in useDownloads.getState().active) continue;
      await downloadTrack(track);
    }
  };

  return (
    <>
      {signedIn && addableIds.length > 0 && (
        <>
          <MenuItem
            icon={<AddToPlaylistIcon size={17} />}
            trailing={<ChevronRight size={14} />}
            onSelect={() => setView('playlists')}
          >
            Add to playlist
          </MenuItem>
          <MenuSeparator />
        </>
      )}
      <MenuItem
        icon={<PlayNextIcon size={17} />}
        disabled={playableTracks.length === 0}
        onSelect={() => {
          onClose();
          playNext(playableTracks, context.source);
          toast('Playing next');
        }}
      >
        Play next
      </MenuItem>
      <MenuItem
        icon={<PlayLastIcon size={17} />}
        disabled={playableTracks.length === 0}
        onSelect={() => {
          onClose();
          addToQueue(playableTracks, context.source);
          toast('Added to queue');
        }}
      >
        Add to queue
      </MenuItem>
      <MenuSeparator />
      <MenuItem
        icon={<DownloadIcon size={17} />}
        description={downloading ? 'Downloading…' : null}
        disabled={playableTracks.length === 0 || downloading}
        onSelect={() => void downloadAll()}
      >
        {downloading ? 'Downloading…' : 'Download all'}
      </MenuItem>
      <MenuSeparator />
      <MenuItem
        icon={<ShareIcon size={17} />}
        onSelect={() => {
          onClose();
          void copyText(albumShareUrl(albumId), 'Link copied');
        }}
      >
        Share
      </MenuItem>
    </>
  );
}

/**
 * Order (Sort), Search, and three-dot overflow actions on the right side of the album header.
 * Clicking Search smoothly merges Order + Search leftward into an expanded Apple-style search pill.
 */
export function AlbumActions({
  albumId,
  albumTitle,
  tracks,
  context,
  sort,
  onChangeSort,
  searchOpen,
  searchQuery,
  matchCount,
  totalCount,
  onOpenSearch,
  onSearchChange,
  onCloseSearch,
}: {
  albumId: string;
  albumTitle: string;
  tracks: Track[];
  context: ListContext;
  sort: AlbumSortOrder;
  onChangeSort: (sort: AlbumSortOrder) => void;
  searchOpen: boolean;
  searchQuery: string;
  matchCount: number;
  totalCount: number;
  onOpenSearch: () => void;
  onSearchChange: (value: string) => void;
  onCloseSearch: () => void;
}) {
  const [sortAnchor, setSortAnchor] = useState<HTMLElement | null>(null);
  const [moreAnchor, setMoreAnchor] = useState<HTMLElement | null>(null);
  const pillRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const closeSort = useCallback(() => setSortAnchor(null), []);
  const closeMore = useCallback(() => setMoreAnchor(null), []);

  useEffect(() => {
    if (searchOpen) {
      setSortAnchor(null);
      inputRef.current?.focus({ preventScroll: true });
    }
  }, [searchOpen]);

  useEffect(() => {
    if (!searchOpen) return;
    const onPointerDown = (event: PointerEvent) => {
      if (pillRef.current?.contains(event.target as Node)) return;
      if (!searchQuery.trim()) onCloseSearch();
    };
    document.addEventListener('pointerdown', onPointerDown, true);
    return () => document.removeEventListener('pointerdown', onPointerDown, true);
  }, [searchOpen, searchQuery, onCloseSearch]);

  return (
    <>
      <div
        ref={pillRef}
        className={`relative flex h-9 items-center justify-end overflow-hidden rounded-pill [transition:width_320ms_var(--spring-soft,cubic-bezier(0.22,1,0.36,1)),background-color_220ms_ease,box-shadow_220ms_ease] ${
          searchOpen
            ? 'w-[min(240px,calc(100vw-110px))] bg-quinary shadow-[inset_0_0_0_0.75px_var(--systemQuaternary)] [backdrop-filter:blur(16px)] sm:w-[270px]'
            : 'w-[82px] bg-transparent shadow-none'
        }`}
      >
        <button
          type="button"
          tabIndex={searchOpen ? -1 : 0}
          aria-hidden={searchOpen}
          className={`${detailButton.circle} shrink-0 transition-[opacity,transform] duration-200 ${
            sort !== 'default' ? 'bg-quaternary text-key ring-1 ring-key/40' : ''
          } ${searchOpen ? 'pointer-events-none scale-75 opacity-0' : 'scale-100 opacity-100'}`}
          aria-label="Sort album"
          aria-haspopup="menu"
          aria-expanded={sortAnchor !== null}
          data-open={sortAnchor !== null || undefined}
          title="Order"
          onClick={(event) => {
            event.stopPropagation();
            setMoreAnchor(null);
            setSortAnchor(sortAnchor ? null : event.currentTarget);
          }}
        >
          <SortIcon size={17} />
        </button>
        <button
          type="button"
          tabIndex={searchOpen ? -1 : 0}
          aria-hidden={searchOpen}
          className={`${detailButton.circle} ml-2.5 shrink-0 transition-[opacity,transform] duration-200 ${
            searchOpen ? 'pointer-events-none scale-75 opacity-0' : 'scale-100 opacity-100'
          }`}
          aria-label="Search album"
          aria-expanded={searchOpen}
          title="Search"
          onClick={onOpenSearch}
        >
          <Search size={17} strokeWidth={2.1} />
        </button>
        {searchOpen && (
          <div className="animate-fade absolute inset-0 flex items-center gap-1.5 rounded-pill pr-1.5 pl-3">
            <Search size={15} strokeWidth={2.3} className="shrink-0 text-secondary" aria-hidden="true" />
            <input
              ref={inputRef}
              type="text"
              inputMode="search"
              value={searchQuery}
              onChange={(e) => onSearchChange(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Escape') {
                  e.preventDefault();
                  onCloseSearch();
                }
              }}
              placeholder="Find in album"
              aria-label="Filter songs in album"
              autoComplete="off"
              spellCheck={false}
              className="m-0 min-w-0 flex-1 appearance-none border-0 bg-transparent p-0 type-body text-primary shadow-none outline-none placeholder:text-tertiary focus:outline-none"
            />
            {searchQuery && (
              <span className="shrink-0 type-caption-1 text-secondary tabular-nums">
                {matchCount}/{totalCount}
              </span>
            )}
            <button
              type="button"
              onClick={onCloseSearch}
              aria-label="Close album search"
              title="Close"
              className="grid size-6 shrink-0 place-items-center rounded-full text-secondary transition-colors hover:bg-quaternary hover:text-primary"
            >
              <X size={14} strokeWidth={2.2} />
            </button>
          </div>
        )}
      </div>
      <button
        type="button"
        className={detailButton.circle}
        aria-label={`More options for ${albumTitle}`}
        aria-haspopup="menu"
        aria-expanded={moreAnchor !== null}
        data-open={moreAnchor !== null || undefined}
        title="More"
        onClick={(event) => {
          event.stopPropagation();
          setSortAnchor(null);
          setMoreAnchor(moreAnchor ? null : event.currentTarget);
        }}
      >
        <MoreHorizontal size={18} strokeWidth={2} />
      </button>
      {sortAnchor && (
        <Menu
          anchor={sortAnchor}
          placement="below-end"
          onClose={closeSort}
          label={`Order ${albumTitle}`}
          panelClassName="w-[228px]"
        >
          <MenuHeader>Order</MenuHeader>
          {SORT_OPTIONS.map((option) => (
            <MenuItem
              key={option.value}
              checked={sort === option.value}
              onSelect={() => {
                onChangeSort(option.value);
                closeSort();
              }}
            >
              {option.label}
            </MenuItem>
          ))}
        </Menu>
      )}
      {moreAnchor && (
        <Menu
          anchor={moreAnchor}
          placement="below-end"
          onClose={closeMore}
          label={albumTitle}
          panelClassName="w-[240px]"
        >
          <AlbumMenuItems albumId={albumId} tracks={tracks} context={context} onClose={closeMore} />
        </Menu>
      )}
    </>
  );
}
