import { ChevronRight, MoreHorizontal, Search, X } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Menu, MenuItem, MenuSeparator } from '@/components/Menu';
import {
  AddToPlaylistIcon,
  DownloadIcon,
  PlayLastIcon,
  PlayNextIcon,
  ShareIcon,
} from '@/components/icons/MenuIcons';
import { detailButton } from '@/components/music/DetailHeader';
import { PlaylistChoices } from '@/components/music/TrackMenu';
import { prepareTracks, type ListContext } from '@/components/music/play';
import { useSignedIn } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { downloadTrack, useDownloads } from '@/playback/download';
import { usePlayer } from '@/state/player';
import { copyText, toast } from '@/state/toast';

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

/** Share, Search, and three-dot overflow actions aligned on the right side of the album header. */
export function AlbumActions({
  albumId,
  albumTitle,
  tracks,
  context,
  searchOpen,
  onToggleSearch,
}: {
  albumId: string;
  albumTitle: string;
  tracks: Track[];
  context: ListContext;
  searchOpen: boolean;
  onToggleSearch: () => void;
}) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const close = useCallback(() => setAnchor(null), []);

  return (
    <>
      <button
        type="button"
        className={detailButton.circle}
        aria-label="Share album"
        title="Share"
        onClick={() => void copyText(albumShareUrl(albumId), 'Link copied')}
      >
        <ShareIcon size={17} />
      </button>
      <button
        type="button"
        className={`${detailButton.circle} ${searchOpen ? 'bg-quaternary text-key ring-1 ring-key/40' : ''}`}
        aria-label="Search album"
        aria-pressed={searchOpen}
        title="Search"
        onClick={onToggleSearch}
      >
        <Search size={17} strokeWidth={2.1} />
      </button>
      <button
        type="button"
        className={detailButton.circle}
        aria-label={`More options for ${albumTitle}`}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        data-open={anchor !== null || undefined}
        title="More"
        onClick={(event) => {
          event.stopPropagation();
          setAnchor(anchor ? null : event.currentTarget);
        }}
      >
        <MoreHorizontal size={18} strokeWidth={2} />
      </button>
      {anchor && (
        <Menu
          anchor={anchor}
          placement="below-end"
          onClose={close}
          label={albumTitle}
          panelClassName="w-[240px]"
        >
          <AlbumMenuItems albumId={albumId} tracks={tracks} context={context} onClose={close} />
        </Menu>
      )}
    </>
  );
}

/** Inline track filter field toggled by the album header's Search button. */
export function AlbumSearchBar({
  query,
  matchCount,
  totalCount,
  onChange,
  onClose,
}: {
  query: string;
  matchCount: number;
  totalCount: number;
  onChange: (value: string) => void;
  onClose: () => void;
}) {
  const inputRef = useRef<HTMLInputElement>(null);
  useEffect(() => {
    inputRef.current?.focus();
  }, []);

  return (
    <div className="mx-(--body-gutter) mb-4 flex items-center gap-2.5 rounded-[12px] border-[0.75px] border-quaternary bg-quinary px-3.5 py-2 focus-within:border-key/60">
      <Search size={16} strokeWidth={2} className="shrink-0 text-secondary" aria-hidden="true" />
      <input
        ref={inputRef}
        type="search"
        value={query}
        onChange={(e) => onChange(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Escape') {
            e.preventDefault();
            onClose();
          }
        }}
        placeholder="Find in album"
        aria-label="Filter songs in album"
        className="min-w-0 flex-1 bg-transparent type-body text-primary placeholder:text-tertiary focus:outline-none [&::-webkit-search-cancel-button]:hidden"
      />
      {query && (
        <span className="shrink-0 type-caption-1 text-secondary tabular-nums">
          {matchCount} / {totalCount}
        </span>
      )}
      <button
        type="button"
        onClick={onClose}
        aria-label="Close album search"
        title="Close"
        className="grid size-6 shrink-0 place-items-center rounded-full text-secondary transition-colors hover:bg-quaternary hover:text-primary"
      >
        <X size={14} strokeWidth={2.2} />
      </button>
    </div>
  );
}
