import { ChevronRight, MoreHorizontal, Search, X } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import {
  AddToPlaylistIcon,
  DownloadIcon,
  DownloadedIcon,
  DownloadProgressRing,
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
import {
  cancelAlbumDownload,
  collectionDownloadProgress,
  downloadAlbum,
  removeAlbumDownloads,
  useDownloads,
  verifyDownloadedTrack,
} from '@/playback/download';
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

/** Apple-style batch download row inside Album ⋯ menu: live progress + tap-to-cancel, or Downloaded + Remove. */
function AlbumDownloadMenuRow({
  albumId,
  albumTitle,
  playableTracks,
  onClose,
}: {
  albumId: string;
  albumTitle: string;
  playableTracks: Track[];
  onClose: () => void;
}) {
  const batch = useDownloads((s) => s.collections[albumId]);
  const active = useDownloads((s) => s.active);
  const downloaded = useDownloads((s) => s.downloaded);
  const wasDownloading = useRef(false);

  const uniqueTracks = useMemo(() => {
    const seen = new Set<string>();
    return playableTracks.filter((t) => {
      if (!t.videoId || seen.has(t.videoId)) return false;
      seen.add(t.videoId);
      return true;
    });
  }, [playableTracks]);

  const downloadedCount = uniqueTracks.filter((t) => t.videoId in downloaded).length;
  const allDownloaded = uniqueTracks.length > 0 && downloadedCount === uniqueTracks.length;
  const remainingCount = uniqueTracks.length - downloadedCount;

  useEffect(() => {
    const existingIds = uniqueTracks.filter((t) => t.videoId in downloaded).map((t) => t.videoId);
    if (!existingIds.length) return;
    void Promise.all(existingIds.map((id) => verifyDownloadedTrack(id)));
  }, [uniqueTracks, downloaded]);

  useEffect(() => {
    if (batch) {
      wasDownloading.current = true;
      return;
    }
    if (wasDownloading.current && allDownloaded) {
      wasDownloading.current = false;
      const timer = setTimeout(onClose, 850);
      return () => clearTimeout(timer);
    }
    wasDownloading.current = false;
  }, [batch, allDownloaded, onClose]);

  if (batch) {
    const fraction = collectionDownloadProgress(batch, active);
    const pct = Math.round(fraction * 100);
    return (
      <MenuItem
        icon={
          <span className="text-primary">
            <DownloadProgressRing fraction={fraction} size={17} stopSquare />
          </span>
        }
        description={`${batch.completed} of ${batch.total} song${batch.total === 1 ? '' : 's'}`}
        trailing={
          <span className="type-caption-1 font-semibold text-primary tabular-nums">
            {pct > 0 ? `${pct}% · Cancel` : 'Cancel'}
          </span>
        }
        onSelect={() => cancelAlbumDownload(albumId)}
      >
        Downloading
      </MenuItem>
    );
  }

  if (allDownloaded) {
    return (
      <MenuItem
        icon={
          <span className="text-primary">
            <DownloadedIcon size={17} />
          </span>
        }
        trailing={<span className="type-caption-1 font-medium text-primary">Remove</span>}
        onSelect={() => {
          onClose();
          void removeAlbumDownloads(albumTitle, uniqueTracks);
        }}
      >
        Downloaded
      </MenuItem>
    );
  }

  return (
    <MenuItem
      icon={<DownloadIcon size={17} />}
      description={downloadedCount > 0 ? `${remainingCount} of ${uniqueTracks.length} remaining` : null}
      disabled={uniqueTracks.length === 0}
      onSelect={() => void downloadAlbum(albumId, albumTitle, uniqueTracks)}
    >
      Download all
    </MenuItem>
  );
}

function AlbumMenuItems({
  albumId,
  albumTitle,
  playableTracks,
  context,
  onClose,
}: {
  albumId: string;
  albumTitle: string;
  playableTracks: Track[];
  context: ListContext;
  onClose: () => void;
}) {
  const [view, setView] = useState<'main' | 'playlists'>('main');
  const signedIn = useSignedIn();

  const addableIds = useMemo(
    () => playableTracks.map((t) => t.videoId).filter((id) => id && !id.startsWith('src:')),
    [playableTracks],
  );

  if (view === 'playlists') {
    return <PlaylistChoices videoId={addableIds} onDone={onClose} onBack={() => setView('main')} />;
  }

  const { playNext, addToQueue } = usePlayer.getState();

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
      <AlbumDownloadMenuRow
        albumId={albumId}
        albumTitle={albumTitle}
        playableTracks={playableTracks}
        onClose={onClose}
      />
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
  const batch = useDownloads((s) => s.collections[albumId]);
  const activeDownloads = useDownloads((s) => s.active);
  const playableTracks = useMemo(
    () => prepareTracks(tracks.filter((t) => !t.unavailable), context),
    [tracks, context],
  );
  const batchFraction = collectionDownloadProgress(batch, activeDownloads);
  const batchPct = Math.round(batchFraction * 100);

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
            searchOpen ? 'pointer-events-none scale-75 opacity-0' : 'scale-100 opacity-100'
          }`}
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
      {batch && (
        <button
          type="button"
          className={`${detailButton.circle} animate-fade`}
          aria-label={`Cancel download for ${albumTitle}`}
          title={batchPct > 0 ? `Cancel download (${batchPct}%)` : 'Cancel download'}
          onClick={(event) => {
            event.stopPropagation();
            cancelAlbumDownload(albumId);
          }}
        >
          <DownloadProgressRing fraction={batchFraction} size={20} stopSquare />
        </button>
      )}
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
          <AlbumMenuItems
            albumId={albumId}
            albumTitle={albumTitle}
            playableTracks={playableTracks}
            context={context}
            onClose={closeMore}
          />
        </Menu>
      )}
    </>
  );
}
