import { useQuery } from '@tanstack/react-query';
import { Info, Loader2 } from 'lucide-react';
import { useEffect, useRef, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { create } from 'zustand';
import { MenuItem } from '@/components/Menu';
import { fetchCredits } from '@/data/music/credits';
import { albumQuery, useYouTubeReady } from '@/data/music/queries';
import { fetchSongStats } from '@/data/music/songInfo';
import type { Track } from '@/data/music/types';
import { queryClient } from '@/lib/queryClient';

/** The song whose info is up, if any: opened from any song menu, drawn once by SongInfoHost. */
const useSongInfo = create<{ track: Track | null }>()(() => ({ track: null }));

const showSongInfo = (track: Track) => useSongInfo.setState({ track });
const closeSongInfo = () => useSongInfo.setState({ track: null });

const stop = (event: React.SyntheticEvent) => event.stopPropagation();
const rule = 'h-px bg-divider';

/** A label on the left and its value on the right; a small spinner while it loads (SongInfoRow). */
function Row({ label, value }: { label: string; value: ReactNode }) {
  return (
    <div className="flex min-h-11 items-center gap-3 px-4 py-2.5 type-body">
      <span className="text-secondary">{label}</span>
      <span className="flex min-w-0 flex-1 justify-end text-end">{value}</span>
    </div>
  );
}

/**
 * Song info (SongInfoDialog.kt): the album, release date, views, likes and
 * comments, then who made the song. Rows YouTube gives no figure for are left
 * out once everything has loaded. Closes on Done, Escape or a click outside.
 */
function SongInfo({ track, onClose }: { track: Track; onClose: () => void }) {
  const { ready } = useYouTubeReady();
  const card = useRef<HTMLDivElement>(null);
  useEffect(() => card.current?.focus(), []);
  const stats = useQuery({
    queryKey: ['music', 'song-stats', track.videoId],
    queryFn: () => fetchSongStats(track.videoId),
    enabled: ready,
    staleTime: 60 * 60_000,
  });
  const credits = useQuery({
    queryKey: ['music', 'credits', track.videoId],
    queryFn: () => fetchCredits(track.videoId),
    enabled: ready,
    staleTime: 60 * 60_000,
  });
  // No "Released on" line: the album's year, as the phone falls back to its header's.
  const albumId = track.album?.id ?? null;
  const year = useQuery({
    queryKey: ['music', 'album-year', albumId],
    queryFn: async () => (await queryClient.fetchQuery(albumQuery(albumId!))).subtitle.match(/\b(?:19|20)\d{2}\b/)?.[0] ?? null,
    enabled: ready && !!albumId && stats.isSuccess && !stats.data.releaseDate,
    staleTime: Infinity,
  });
  const loading = stats.isPending || year.fetchStatus === 'fetching';
  const failed = stats.isError || credits.isError;
  const spinner = <Loader2 size={14} className="animate-spin text-tertiary" aria-label="Loading" />;
  const rows: [string, string | null | undefined][] = [
    ['Album', track.album?.name],
    ['Release date', stats.data?.releaseDate ?? year.data],
    ['Views', stats.data?.views],
    ['Likes', stats.data?.likes],
    ['Comments', stats.data?.comments],
  ];
  const shown = rows.filter(([label, value]) => value || (loading && label !== 'Album'));
  const artist = track.artists.map((a) => a.name).join(', ');

  return createPortal(
    <div
      className="fixed inset-0 z-(--z-modal) grid animate-fade place-items-center bg-scrim"
      onPointerDown={(e) => {
        e.stopPropagation();
        if (e.target === e.currentTarget) onClose();
      }}
      onMouseDown={stop}
      onClick={stop}
      onDoubleClick={stop}
      onContextMenu={stop}
      onKeyDown={(e) => {
        if (e.key !== 'Escape') return;
        // Only this: not the selection or panel behind it.
        e.stopPropagation();
        e.nativeEvent.stopImmediatePropagation();
        onClose();
      }}
    >
      <div
        ref={card}
        tabIndex={-1}
        className="flex max-h-[calc(100vh-48px)] w-[min(320px,calc(100vw-32px))] animate-zoom flex-col overflow-hidden rounded-[14px] bg-page shadow-glass outline-none"
        role="dialog"
        aria-modal="true"
        aria-label="Song info"
      >
        <header className="flex flex-col items-center px-4 py-4 text-center">
          <h2 className="type-title-3-emphasized">Song Info</h2>
          <p className="mt-1 line-clamp-2 type-callout">{track.title}</p>
          {artist && <p className="max-w-full truncate type-callout text-secondary">{artist}</p>}
        </header>
        <div className={rule} />
        {/* The figures, then the credits, scrolling when they run long. */}
        <div className="min-h-0 overflow-y-auto [scrollbar-width:thin]">
          {shown.map(([label, value], i) => (
            <div key={label}>
              {i > 0 && <div className={`${rule} ms-4`} />}
              <Row label={label} value={value ?? spinner} />
            </div>
          ))}
          {credits.data?.map((credit, i) => (
            <section key={`${credit.role}-${i}`} aria-label={credit.role}>
              <div className={`${rule} ms-4`} />
              <div className="px-4 py-2.5">
                <h3 className="type-callout text-secondary">{credit.role}</h3>
                <p className="mt-0.5 type-body">{credit.names.join(', ')}</p>
              </div>
            </section>
          ))}
          {credits.isPending && ready && (
            <div className="grid place-items-center py-2.5">{spinner}</div>
          )}
          {failed && <p className="px-4 py-2.5 type-callout text-red">Couldn’t load everything YouTube has on this song.</p>}
        </div>
        <div className={rule} />
        {failed && (
          <>
            <button className="h-11 type-body text-key hover:bg-quinary" onClick={() => void Promise.all([stats.refetch(), credits.refetch()])}>
              Try Again
            </button>
            <div className={rule} />
          </>
        )}
        <button className="h-11 type-body-emphasized text-key hover:bg-quinary" onClick={onClose}>
          Done
        </button>
      </div>
    </div>,
    document.body,
  );
}

/** A song menu's Song Info row: only for a YouTube id, not an addon's row (src:…) or a file on this computer. */
export function SongInfoItem({ track, onClose }: { track: Track; onClose: () => void }) {
  if (!/^[A-Za-z0-9_-]{11}$/.test(track.videoId)) return null;
  return (
    <MenuItem icon={<Info size={15} />} onSelect={() => (onClose(), showSongInfo(track))}>
      Song Info
    </MenuItem>
  );
}

/** Song info for whichever song a menu asked about; mounted once in the shell. */
export function SongInfoHost() {
  const track = useSongInfo((s) => s.track);
  return track ? <SongInfo key={track.videoId} track={track} onClose={closeSongInfo} /> : null;
}
