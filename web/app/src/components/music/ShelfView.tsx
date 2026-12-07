import { ChevronLeft, ChevronRight } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { PrefetchLink } from '@/components/PrefetchLink';
import { shelfHeader, shelfKinds, shelfList, shelfSection, type ShelfKind } from '@/components/shelf';
import type { MusicItem, Shelf, Track } from '@/data/music/types';
import type { QueueSource } from '@/playback/queue/timeline';
import { browseHref } from './links';
import { CircleLockup, SquareLockup, TrackLockup, VideoLockup } from './Lockups';
import { playList } from './play';

// Arrow buttons (report §2): 28×52 glass pills, only ≥1000px, shown on shelf hover.
const arrow =
  'absolute top-1/2 z-3 hidden h-13 w-7 -translate-y-1/2 place-items-center rounded-pill bg-thin-material text-secondary opacity-0 transition-[opacity,background-color,color] duration-(--duration-arrow) ease-linear hover:text-primary disabled:pointer-events-none lg:grid lg:enabled:group-hover/shelf:opacity-100 lg:enabled:group-hover/shelf:[backdrop-filter:saturate(180%)_blur(16px)]';

function renderItem(shelf: Shelf, item: MusicItem): ReactNode {
  switch (shelf.layout) {
    case 'tracks':
      return <TrackLockup item={item} />;
    case 'video':
      return <VideoLockup item={item} />;
    case 'circle':
      return <CircleLockup item={item} />;
    default:
      return <SquareLockup item={item} />;
  }
}

export function useShelfScroll<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  const rafRef = useRef<number>(0);
  const [edges, setEdges] = useState({ start: true, end: true });

  const measure = useCallback(() => {
    const el = ref.current;
    if (!el) return;
    const start = el.scrollLeft <= 2;
    const end = el.scrollLeft + el.clientWidth >= el.scrollWidth - 2;
    setEdges((prev) => (prev.start === start && prev.end === end ? prev : { start, end }));
  }, []);

  const onScroll = useCallback(() => {
    if (rafRef.current) return;
    rafRef.current = requestAnimationFrame(() => {
      rafRef.current = 0;
      measure();
    });
  }, [measure]);

  useEffect(() => {
    measure();
    const el = ref.current;
    if (!el) return;
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => {
      observer.disconnect();
      cancelAnimationFrame(rafRef.current);
      rafRef.current = 0;
    };
  }, [measure]);

  /** Pages by one viewport of columns, as Apple's arrows do. */
  const page = useCallback((direction: 1 | -1) => {
    const el = ref.current;
    if (!el) return;
    const gutter = Number.parseFloat(getComputedStyle(el).paddingInlineStart) || 0;
    el.scrollBy({ left: direction * (el.clientWidth - gutter * 2), behavior: 'smooth' });
  }, []);

  return { ref, edges, onScroll, page };
}

export function ShelfArrows({
  edges,
  page,
}: {
  edges: { start: boolean; end: boolean };
  page: (direction: 1 | -1) => void;
}) {
  return (
    <>
      <button
        className={`${arrow} left-1.5`}
        aria-label="Previous Page"
        disabled={edges.start}
        onClick={() => page(-1)}
      >
        <ChevronLeft size={20} strokeWidth={2.4} />
      </button>
      <button
        className={`${arrow} right-1.5`}
        aria-label="Next Page"
        disabled={edges.end}
        onClick={() => page(1)}
      >
        <ChevronRight size={20} strokeWidth={2.4} />
      </button>
    </>
  );
}

/**
 * A shelf's scrolling row with Apple's hover arrows (report §2), around any
 * list items: the shelves below, and the artist page's Top Songs.
 */
export function ShelfScroller({
  kind,
  className = '',
  children,
}: {
  kind: ShelfKind;
  className?: string;
  children: ReactNode;
}) {
  const { ref, edges, onScroll, page } = useShelfScroll<HTMLUListElement>();

  return (
    <div className="group/shelf relative">
      <ul ref={ref} className={`${shelfList} ${shelfKinds[kind]} ${className}`} onScroll={onScroll}>
        {children}
      </ul>
      <ShelfArrows edges={edges} page={page} />
    </div>
  );
}

/** A shelf's title, a link with a chevron when there's a page behind it. */
export function ShelfTitle({ title, to, className }: { title: string; to?: string | null; className?: string }) {
  return (
    <div className={className ?? shelfHeader}>
      <h2 className="type-title-2-emphasized">
        {to ? (
          <PrefetchLink to={to} className="group/title inline-flex items-center gap-0.5">
            {title}
            <ChevronRight size={18} strokeWidth={2.6} className="text-secondary group-hover/title:text-primary" />
          </PrefetchLink>
        ) : (
          title
        )}
      </h2>
    </div>
  );
}

export const trackItem = (track: Track): MusicItem => ({
  kind: 'song',
  id: track.videoId,
  title: track.title,
  subtitle: track.album?.name ?? '',
  artists: track.artists,
  album: track.album,
  thumbnail: track.thumbnail,
  wide: false,
  durationSec: track.durationSec,
  explicit: track.explicit,
});

/**
 * Songs in four rows, as the phone's Top Songs and Recently Played: any one
 * plays the whole shelf from there.
 */
export function TrackShelf({
  title,
  to,
  tracks,
  source,
}: {
  title: string;
  to?: string | null;
  tracks: Track[];
  source: QueueSource;
}) {
  return (
    <section className={shelfSection} aria-label={title}>
      <ShelfTitle title={title} to={to} />
      <ShelfScroller key={tracks.length} kind="tracks">
        {tracks.map((track, i) => (
          <li key={track.videoId}>
            <TrackLockup item={trackItem(track)} onPlay={() => playList(tracks, i, { source })} />
          </li>
        ))}
      </ShelfScroller>
    </section>
  );
}

/** A shelf of the app's own (the library, Spotify), titled with a link to its page. */
export function ItemShelf({ title, to, items }: { title: string; to: string; items: MusicItem[] }) {
  return (
    <section className={shelfSection} aria-label={title}>
      <ShelfTitle title={title} to={to} />
      <ShelfScroller key={items.length} kind="square">
        {items.map((item, i) => (
          <li key={`${item.id}-${i}`}>
            <SquareLockup item={item} />
          </li>
        ))}
      </ShelfScroller>
    </section>
  );
}

/** A titled horizontal shelf (report §2): grid columns per breakpoint, scroll-snap, hover arrows. */
export function ShelfView({ shelf }: { shelf: Shelf }) {
  return (
    <section className={shelfSection} aria-label={shelf.title}>
      <ShelfTitle title={shelf.title} to={shelf.seeAll ? browseHref(shelf.seeAll) : null} />
      <ShelfScroller key={shelf.items.length} kind={shelf.layout}>
        {shelf.items.map((item, i) => (
          <li key={`${item.id}-${i}`}>{renderItem(shelf, item)}</li>
        ))}
      </ShelfScroller>
    </section>
  );
}

/** Shelves in order, each its own section. */
export function Shelves({ shelves }: { shelves: Shelf[] }) {
  return (
    <>
      {shelves.map((shelf, i) => (
        <ShelfView key={`${shelf.title}-${i}`} shelf={shelf} />
      ))}
    </>
  );
}
