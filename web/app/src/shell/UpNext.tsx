import { party, useParty } from '@/party/listenTogether';
import { Infinity as InfinityIcon, MoreHorizontal, X } from 'lucide-react';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { desktop, useBitPerfectBypass } from '@/desktop';
import { Artwork } from '@/components/music/Artwork';
import { formatDuration } from '@/components/music/links';
import { autoplaySectionStart, upcomingUserQueueIndices, type QueueEntry } from '@/playback/queue/timeline';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { CROSSFADE_CHOICES, usePlayer } from '@/state/player';

// Circular buttons matching FullScreenPlayer's ╬ô├┐├Ñ and ╬ô├»┬╗ circles (key colour when AutoPlay is on).
const circleButton =
  'grid size-8 flex-none place-items-center rounded-full bg-quinary text-primary transition-colors duration-100 hover:bg-quaternary aria-pressed:text-key';
const list = 'flex flex-col';

/** A row: 55px, [art] 40px [title] 1fr [right] 40px, gap 12px, radius 6px; a key-colour line where a drag would drop. */
function Row({
  entry,
  at,
  onDragStart,
  onDropAt,
  dragging,
}: {
  entry: QueueEntry;
  at: number;
  onDragStart: (at: number) => void;
  onDropAt: (at: number) => void;
  dragging: boolean;
}) {
  const { jumpTo, removeAt, playNext } = usePlayer.getState();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [over, setOver] = useState(false);
  const close = useCallback(() => setAnchor(null), []);
  const { track } = entry;

  return (
    <li
      className="group/row relative grid h-[55px] grid-cols-[40px_minmax(0,1fr)_40px] items-center gap-x-3 rounded-row px-2.5 [contain:layout_style] [content-visibility:auto] [contain-intrinsic-size:auto_55px] hover:bg-quinary data-dragging:opacity-40 data-over:before:absolute data-over:before:inset-x-2.5 data-over:before:-top-px data-over:before:border-t-2 data-over:before:border-t-key"
      data-over={over || undefined}
      data-dragging={dragging || undefined}
      draggable
      onDragStart={(e) => {
        e.dataTransfer.effectAllowed = 'move';
        onDragStart(at);
      }}
      onDragOver={(e) => {
        e.preventDefault();
        setOver(true);
      }}
      onDragLeave={() => setOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setOver(false);
        onDropAt(at);
      }}
      onDoubleClick={() => jumpTo(at)}
    >
      <div className="relative size-10">
        <Artwork src={track.thumbnail} displayWidth={40} radius="var(--radius-artwork-small)" />
        {/* The Γ£ò over the artwork's top-left, on hover. */}
        <button
          className="absolute -top-1.5 -left-1.5 hidden size-[22px] place-items-center rounded-full bg-thick-material text-primary shadow-[0_1px_3px_#0004] [backdrop-filter:blur(10px)] group-hover/row:grid"
          aria-label={`Remove ${track.title}`}
          onClick={() => removeAt(at)}
        >
          <X size={12} strokeWidth={3} />
        </button>
      </div>
      <button className="flex min-w-0 flex-col text-start" onClick={() => jumpTo(at)} aria-label={`Play ${track.title}`}>
        <span className="truncate type-body text-primary">{track.title}</span>
        <span className="truncate type-body text-secondary">{track.artists.map((a) => a.name).join(', ')}</span>
      </button>
      <div className="relative grid items-center justify-items-end">
        <span className="type-body tabular-nums text-secondary group-hover/row:invisible group-has-[[data-open]]/row:invisible">{formatDuration(track.durationSec)}</span>
        <button
          className="absolute inset-y-0 right-0 my-auto hidden size-7 place-items-center rounded-full text-key group-hover/row:grid data-open:grid"
          aria-label={`More options for ${track.title}`}
          aria-haspopup="menu"
          data-open={anchor !== null || undefined}
          onClick={(e) => setAnchor(anchor ? null : e.currentTarget)}
        >
          <MoreHorizontal size={16} />
        </button>
      </div>
      {anchor && (
        <Menu anchor={anchor} onClose={close} label={track.title}>
          <MenuItem onSelect={() => (close(), jumpTo(at))}>Play Now</MenuItem>
          <MenuItem
            onSelect={() => {
              close();
              removeAt(at);
              playNext([track], entry.source);
            }}
          >
            Play Next
          </MenuItem>
          <MenuSeparator />
          <MenuItem destructive onSelect={() => (close(), removeAt(at))}>
            Remove from Up Next
          </MenuItem>
        </Menu>
      )}
    </li>
  );
}

const hasWindowControls = Boolean(desktop?.windowControls && desktop.platform !== 'darwin');

const SCROLL_PROXIMITY_PX = 48;
const MIN_THUMB_HEIGHT_PX = 28;

/**
 * Custom overlay pill scrollbar for the full-screen Up Next queue: hides the
 * native track bar and reveals only a vertical pill thumb when the pointer
 * moves near the right edge or while dragging.
 */
function PillScrollArea({ children }: { children: ReactNode }) {
  const scrollerRef = useRef<HTMLDivElement>(null);
  const contentRef = useRef<HTMLDivElement>(null);
  const trackRef = useRef<HTMLDivElement>(null);
  const thumbRef = useRef<HTMLDivElement>(null);
  const dragCleanupRef = useRef<(() => void) | null>(null);
  const [scrollable, setScrollable] = useState(false);
  const [nearScroll, setNearScroll] = useState(false);
  const [dragging, setDragging] = useState(false);

  const syncThumb = useCallback(() => {
    const scroller = scrollerRef.current;
    const track = trackRef.current;
    const thumb = thumbRef.current;
    if (!scroller || !track || !thumb) return;

    const maxScroll = scroller.scrollHeight - scroller.clientHeight;
    const trackHeight = track.clientHeight;
    if (maxScroll <= 1 || trackHeight <= 0) {
      setScrollable((prev) => (prev ? false : prev));
      return;
    }

    setScrollable((prev) => (prev ? prev : true));
    const rawHeight = (scroller.clientHeight / scroller.scrollHeight) * trackHeight;
    const thumbHeight = Math.max(MIN_THUMB_HEIGHT_PX, Math.min(trackHeight, rawHeight));
    const maxThumbTop = Math.max(0, trackHeight - thumbHeight);
    const progress = Math.max(0, Math.min(1, scroller.scrollTop / maxScroll));
    const thumbTop = progress * maxThumbTop;

    thumb.style.height = `${thumbHeight}px`;
    thumb.style.transform = `translate3d(0, ${thumbTop}px, 0)`;
  }, []);

  useLayoutEffect(() => {
    syncThumb();
    const scroller = scrollerRef.current;
    const content = contentRef.current;
    if (!scroller) return;

    scroller.addEventListener('scroll', syncThumb, { passive: true });
    const ro = new ResizeObserver(syncThumb);
    ro.observe(scroller);
    if (content) ro.observe(content);

    return () => {
      scroller.removeEventListener('scroll', syncThumb);
      ro.disconnect();
    };
  }, [syncThumb]);

  useEffect(() => () => dragCleanupRef.current?.(), []);

  const startDrag = useCallback((pointerId: number, startY: number, startScrollTop: number) => {
    const scroller = scrollerRef.current;
    const track = trackRef.current;
    const thumb = thumbRef.current;
    if (!scroller || !track || !thumb) return;

    const maxScroll = scroller.scrollHeight - scroller.clientHeight;
    const maxThumbTop = track.clientHeight - thumb.offsetHeight;
    if (maxScroll <= 0 || maxThumbTop <= 0) return;

    dragCleanupRef.current?.();
    setDragging(true);
    try {
      track.setPointerCapture?.(pointerId);
    } catch {
      // Ignore synthetic events without an active pointer.
    }

    const onMove = (ev: PointerEvent) => {
      if (ev.pointerId !== pointerId) return;
      const dy = ev.clientY - startY;
      scroller.scrollTop = startScrollTop + (dy / maxThumbTop) * maxScroll;
    };

    const cleanup = () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', onEnd);
      window.removeEventListener('pointercancel', onEnd);
      try {
        if (track.hasPointerCapture?.(pointerId)) track.releasePointerCapture(pointerId);
      } catch {
        // Ignore if already released.
      }
      dragCleanupRef.current = null;
      setDragging(false);
    };

    const onEnd = (ev: PointerEvent) => {
      if (ev.pointerId !== pointerId) return;
      cleanup();
    };

    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onEnd);
    window.addEventListener('pointercancel', onEnd);
    dragCleanupRef.current = cleanup;
  }, []);

  const handleThumbPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    const scroller = scrollerRef.current;
    if (!scroller) return;
    startDrag(e.pointerId, e.clientY, scroller.scrollTop);
  };

  const handleTrackPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0 || e.target !== trackRef.current) return;
    e.preventDefault();
    e.stopPropagation();
    const scroller = scrollerRef.current;
    const track = trackRef.current;
    const thumb = thumbRef.current;
    if (!scroller || !track || !thumb) return;

    const rect = track.getBoundingClientRect();
    const thumbHeight = thumb.offsetHeight;
    const maxThumbTop = Math.max(1, track.clientHeight - thumbHeight);
    const maxScroll = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
    const targetTop = Math.max(0, Math.min(maxThumbTop, e.clientY - rect.top - thumbHeight / 2));
    const nextScrollTop = (targetTop / maxThumbTop) * maxScroll;
    scroller.scrollTop = nextScrollTop;
    startDrag(e.pointerId, e.clientY, nextScrollTop);
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.pointerType === 'touch') return;
    const rect = e.currentTarget.getBoundingClientRect();
    const isNear = rect.right - e.clientX <= SCROLL_PROXIMITY_PX && e.clientY >= rect.top && e.clientY <= rect.bottom;
    setNearScroll((prev) => (prev === isNear ? prev : isNear));
  };

  const visible = scrollable && (nearScroll || dragging);

  return (
    <div
      className="relative min-h-0 flex-1"
      onPointerMove={handlePointerMove}
      onPointerLeave={() => setNearScroll(false)}
    >
      <div
        ref={scrollerRef}
        data-fs-queue-scroll
        className="h-full overflow-y-auto overscroll-contain px-2.5 pb-[120px] [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
      >
        <div ref={contentRef}>{children}</div>
      </div>
      <div
        ref={trackRef}
        data-fs-scrollbar-track
        data-visible={visible || undefined}
        data-dragging={dragging || undefined}
        aria-hidden="true"
        className={`group/sb absolute top-1 right-0.5 bottom-10 z-2 flex w-3.5 justify-end pr-0.5 transition-opacity duration-180 ease-out ${
          visible ? 'pointer-events-auto opacity-100' : 'pointer-events-none opacity-0'
        }`}
        onPointerDown={handleTrackPointerDown}
      >
        <div
          ref={thumbRef}
          data-fs-scrollbar-thumb
          className={`rounded-pill will-change-transform transition-[width,background-color] duration-150 ease-out ${
            dragging ? 'w-1.5 bg-white/65' : 'w-1 bg-white/30 group-hover/sb:w-1.5 group-hover/sb:bg-white/55'
          }`}
          onPointerDown={handleThumbPointerDown}
        />
      </div>
    </div>
  );
}

function QueueScrollContainer({ sidePanel, children }: { sidePanel: boolean; children: ReactNode }) {
  if (sidePanel) {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-2.5 pb-[120px] [scrollbar-width:thin]">
        {children}
      </div>
    );
  }
  return <PillScrollArea>{children}</PillScrollArea>;
}

/** Apple's Up Next (report §7), over the three-tier queue: what's next, then AutoPlay's section. */
export function UpNext({ sidePanel = false }: { sidePanel?: boolean }) {
  const queue = usePlayer((s) => s.queue);
  const index = usePlayer((s) => s.index);
  const localAutoplay = usePlayer((s) => s.autoplay);
  // In a party AutoPlay is the party's setting (Autoplay.autoplayEnabledFor).
  const inParty = useParty((s) => !!s.code);
  const partyAutoplay = useParty((s) => s.playback.autoplayEnabled);
  const autoplay = inParty ? partyAutoplay : localAutoplay;
  const repeat = usePlayer((s) => s.repeat);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const exclusiveActive = usePlayer((s) => Boolean(s.exclusiveState?.active));
  const mixerBypassed = useBitPerfectBypass(exclusiveActive);
  const { clearUpNext, setAutoplay, setCrossfade, move } = usePlayer.getState();
  const automixWarning = useTurnOnAutomix();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [dragFrom, setDragFrom] = useState<number | null>(null);
  const close = useCallback(() => setAnchor(null), []);

  const tiers = queue.map((e) => e.tier);
  const autoplayAt = autoplaySectionStart(tiers, index);
  const canClear = upcomingUserQueueIndices(tiers, index).length > 0;
  const upcoming = queue.map((entry, at) => ({ entry, at })).filter(({ at }) => at > index);
  const beforeAutoplay = upcoming.filter(({ at }) => at < autoplayAt);
  const afterAutoplay = upcoming.filter(({ at }) => at >= autoplayAt);
  const playingFrom = queue[index]?.source?.title;

  const rows = (items: typeof upcoming) =>
    items.map(({ entry, at }) => (
      <Row
        key={entry.entryId}
        entry={entry}
        at={at}
        dragging={dragFrom === at}
        onDragStart={setDragFrom}
        onDropAt={(to) => {
          if (dragFrom !== null) move(dragFrom, to);
          setDragFrom(null);
        }}
      />
    ));

  return (
    <>
      <div className={`flex items-center gap-2 px-5 pb-3 ${sidePanel && hasWindowControls ? 'pt-[52px]' : 'pt-[23px]'}`}>
        <div className="flex min-w-0 flex-1 flex-col gap-0.5">
          <h3 className="type-title-2-emphasized">Up Next</h3>
          {playingFrom && <p className="truncate type-callout text-secondary">Playing from {playingFrom}</p>}
        </div>
        {canClear && (
          <button className="mr-1 type-title-3 text-key" onClick={clearUpNext}>
            Clear
          </button>
        )}
        <button
          className={circleButton}
          aria-label="AutoPlay"
          title="AutoPlay: keep playing similar music when the queue ends"
          aria-pressed={autoplay}
          onClick={() => (inParty ? party.setAutoplay(!autoplay) : setAutoplay(!autoplay))}
        >
          <InfinityIcon size={18} strokeWidth={2.2} />
        </button>
        <button className={circleButton} aria-label="Playback options" aria-haspopup="menu" onClick={(e) => setAnchor(e.currentTarget)}>
          <MoreHorizontal size={18} />
        </button>
        {anchor && (
          <Menu anchor={anchor} onClose={close} label="Playback options">
            <MenuHeader>{mixerBypassed ? 'Crossfade · Unavailable on Bit-Perfect' : 'Crossfade'}</MenuHeader>
            {CROSSFADE_CHOICES.map((seconds) => (
              <MenuItem
                key={seconds}
                disabled={mixerBypassed}
                checked={!automix && crossfadeSec === seconds}
                onSelect={() => (close(), setCrossfade(seconds))}
              >
                {seconds === 0 ? 'Off' : `${seconds} seconds`}
              </MenuItem>
            ))}
            <MenuItem disabled={mixerBypassed} checked={automix} onSelect={() => (close(), automixWarning.turnOn())}>
              Automix
            </MenuItem>
          </Menu>
        )}
        {automixWarning.dialog}
      </div>

      {upcoming.length === 0 ? (
        <div className="flex flex-1 flex-col items-center justify-center gap-3 px-6 pb-20 text-center type-callout text-secondary">
          <p className="type-callout-emphasized">Nothing in Up Next</p>
          <p>
            {autoplay && repeat === 'off' && index >= 0
              ? 'AutoPlay is finding similar music.'
              : 'Songs you play next appear here.'}
          </p>
        </div>
      ) : (
        <QueueScrollContainer sidePanel={sidePanel}>
          <ol className={list}>{rows(beforeAutoplay)}</ol>
          {afterAutoplay.length > 0 && (
            <>
              <h4 className="mx-2.5 mt-[18px] mb-0.5 flex items-center gap-1.5 type-callout-emphasized">
                <InfinityIcon size={14} strokeWidth={2.4} /> AutoPlay
              </h4>
              <p className="mx-2.5 mb-2 type-callout text-secondary">Similar music, from YouTube MusicΓÇÖs radio.</p>
              <ol className={list}>{rows(afterAutoplay)}</ol>
            </>
          )}
        </QueueScrollContainer>
      )}
    </>
  );
}
