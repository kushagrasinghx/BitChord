import { useEffect, useRef, useState } from 'react';
import { VolumeIcon } from '@/components/icons/Transport';
import { usePlayer } from '@/state/player';
import { nextVolumeFromWheel } from './wheelVolume';

/**
 * Apple's volume control (report §1): the speaker mutes, and hovering it
 * slides the level in where the actions beside it were. Those actions fade
 * out while it's open, which is what [fadeForVolume] is for; both the player
 * pill and the full-screen player hold it in a `group/actions` row that
 * carries `data-volume-open`.
 *
 * The level slides in from the row's right edge, clearing the speaker: set
 * `--volume-gap` on the row where the speaker is a different size.
 */
const sliderBase = [
  // h-8: the bar is 6px, but the area that takes the pointer is generous.
  'group/volhit absolute top-1/2 right-[var(--volume-gap,33px)] -mt-4 flex h-8 w-24 items-center',
  'pointer-events-none translate-x-2 opacity-0 transition-[opacity,translate] duration-200 ease-out',
  'data-open:pointer-events-auto data-open:translate-none data-open:opacity-100',
].join(' ');

const sliderGlass = [
  'group/volhit absolute top-1/2 right-[var(--volume-gap,46px)] -mt-5 flex h-10 w-34 items-center px-3.5 rounded-pill',
  'border border-white/14 bg-white/[0.08] [backdrop-filter:blur(20px)_saturate(1.6)]',
  'shadow-[inset_0_1px_0_rgba(255,255,255,0.2),0_8px_24px_rgba(0,0,0,0.3)]',
  'pointer-events-none translate-x-2 scale-95 opacity-0 transition-[opacity,translate,scale] duration-200 ease-out',
  'data-open:pointer-events-auto data-open:translate-none data-open:scale-100 data-open:opacity-100',
].join(' ');

/** How long the level stays after the pointer leaves the row, in case it's on its way to the bar. */
export const VOLUME_LEAVE_GRACE_MS = 450;

/** What the level slides in over: the actions sharing the row get out of its way. */
export const fadeForVolume =
  'transition-opacity group-data-volume-open/actions:pointer-events-none group-data-volume-open/actions:opacity-0';

interface VolumeControlProps {
  open: boolean;
  onOpen: () => void;
  /** The speaker button's own styling, so it sits with the buttons around it. */
  className: string;
  iconSize?: number;
  /** Renders the slider inside a matching Apple Liquid Glass capsule (for full-screen). */
  glass?: boolean;
}

/**
 * Mouse-wheel volume over the control: React registers onWheel as a passive
 * listener, so preventDefault there would be ignored and the page would
 * scroll behind the pill — this native listener opts out with
 * { passive: false }. The page only stops scrolling while the wheel actually
 * changes the volume; at the limits it does nothing, because the player pill
 * sits outside the page's scroll area and wheeling over any part of it never
 * scrolls the page. Each step calls onOpen (it opens the slider, so the level
 * shows while it moves), and reading the store via getState keeps the handler
 * free of stale volume/mute values — setVolume also clears mute, so scrolling
 * up while muted unmutes.
 */
function useVolumeWheel(onStep: () => void) {
  const ref = useRef<HTMLSpanElement | null>(null);
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const onWheel = (e: WheelEvent) => {
      const { volume, setVolume } = usePlayer.getState();
      const next = nextVolumeFromWheel(volume, e.deltaY);
      if (next === volume) return;
      e.preventDefault();
      onStep();
      setVolume(next);
    };
    el.addEventListener('wheel', onWheel, { passive: false });
    return () => el.removeEventListener('wheel', onWheel);
  }, [onStep]);
  return ref;
}

export function VolumeControl({ open, onOpen, className, iconSize = 20, glass = false }: VolumeControlProps) {
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const setVolume = usePlayer((s) => s.setVolume);
  const toggleMute = usePlayer((s) => s.toggleMute);
  const level = muted ? 0 : volume;
  const wheelRef = useVolumeWheel(onOpen);
  const [dragging, setDragging] = useState(false);

  useEffect(() => {
    if (!dragging) return;
    const stop = () => setDragging(false);
    window.addEventListener('pointerup', stop);
    window.addEventListener('pointercancel', stop);
    return () => {
      window.removeEventListener('pointerup', stop);
      window.removeEventListener('pointercancel', stop);
    };
  }, [dragging]);

  return (
    <span ref={wheelRef}>
      <div className={glass ? sliderGlass : sliderBase} data-open={open || undefined} data-dragging={dragging || undefined}>
        <div className="relative flex w-full items-center">
          <div
            className="relative h-1.5 w-full overflow-hidden rounded-pill bg-white/18 shadow-[inset_0_1px_1px_rgba(0,0,0,0.22)] transition-[height,background-color] duration-150 ease-out group-hover/volhit:h-2 group-data-dragging/volhit:h-2 group-has-[:focus-visible]/volhit:outline-2 group-has-[:focus-visible]/volhit:outline-offset-2 group-has-[:focus-visible]/volhit:outline-key"
            aria-hidden="true"
          >
            <div
              className="h-full rounded-pill bg-white/85 transition-[background-color] duration-150 ease-out group-hover/volhit:bg-white group-data-dragging/volhit:bg-white"
              style={{ width: `${level * 100}%` }}
            />
          </div>
          <span
            aria-hidden="true"
            className="pointer-events-none absolute top-1/2 size-3 -translate-x-1/2 -translate-y-1/2 rounded-full bg-white shadow-[0_1px_4px_rgba(0,0,0,0.35)] opacity-0 scale-75 transition-[opacity,scale] duration-150 ease-out group-hover/volhit:opacity-100 group-hover/volhit:scale-100 group-data-dragging/volhit:opacity-100 group-data-dragging/volhit:scale-100"
            style={{ left: `${level * 100}%` }}
          />
        </div>
        <input
          className="absolute inset-0 size-full cursor-pointer opacity-0"
          type="range"
          min={0}
          max={1}
          step={0.01}
          value={level}
          aria-label="Volume"
          tabIndex={open ? 0 : -1}
          onPointerDown={() => setDragging(true)}
          onChange={(e) => setVolume(Number(e.currentTarget.value))}
        />
      </div>
      <button
        type="button"
        className={`${className} cursor-pointer`}
        aria-label={muted ? 'Unmute' : 'Mute'}
        aria-pressed={muted}
        onClick={toggleMute}
        onPointerEnter={onOpen}
        onFocus={onOpen}
      >
        <VolumeIcon level={level} size={iconSize} />
      </button>
    </span>
  );
}
