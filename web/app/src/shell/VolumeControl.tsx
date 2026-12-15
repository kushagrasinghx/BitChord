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
const slider = [
  // h-8: the bar is 4px, but the area that takes the pointer is generous.
  'group/volhit absolute top-1/2 right-[var(--volume-gap,33px)] -mt-4 flex h-8 w-24 items-center',
  'pointer-events-none translate-x-2 opacity-0 transition-[opacity,translate]',
  'data-open:pointer-events-auto data-open:translate-none data-open:opacity-100',
].join(' ');

/** The level's track and thumb, filled to `--fill`; Karaoke's vocal slider wears it too. */
export const rangeLook = [
  '[&::-webkit-slider-runnable-track]:h-1 [&::-webkit-slider-runnable-track]:rounded-[2px] [&::-webkit-slider-runnable-track]:bg-[linear-gradient(to_right,var(--systemPrimary)_var(--fill),var(--systemQuaternary)_var(--fill))]',
  '[&::-moz-range-track]:h-1 [&::-moz-range-track]:rounded-[2px] [&::-moz-range-track]:bg-[linear-gradient(to_right,var(--systemPrimary)_var(--fill),var(--systemQuaternary)_var(--fill))]',
  '[&::-webkit-slider-thumb]:-mt-1 [&::-webkit-slider-thumb]:size-3 [&::-webkit-slider-thumb]:appearance-none [&::-webkit-slider-thumb]:rounded-full [&::-webkit-slider-thumb]:bg-white [&::-webkit-slider-thumb]:shadow-[0_0_2px_#0006]',
  '[&::-moz-range-thumb]:size-3 [&::-moz-range-thumb]:rounded-full [&::-moz-range-thumb]:border-0 [&::-moz-range-thumb]:bg-white [&::-moz-range-thumb]:shadow-[0_0_2px_#0006]',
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

export function VolumeControl({ open, onOpen, className, iconSize = 20 }: VolumeControlProps) {
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const exclusiveActive = usePlayer((s) => Boolean(s.exclusiveState?.active));
  const setVolume = usePlayer((s) => s.setVolume);
  const toggleMute = usePlayer((s) => s.toggleMute);
  const level = muted ? 0 : exclusiveActive ? 1 : volume;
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
      <div className={slider} data-open={open || undefined} data-dragging={dragging || undefined}>
        <div
          className="relative h-1 w-full overflow-hidden rounded-pill bg-quaternary transition-[height] duration-120 ease-in group-hover/volhit:h-2 group-data-dragging/volhit:h-2 group-has-[:focus-visible]/volhit:outline-2 group-has-[:focus-visible]/volhit:outline-offset-2 group-has-[:focus-visible]/volhit:outline-key"
          aria-hidden="true"
        >
          <div
            className="size-full origin-left bg-secondary transition-[background-color] duration-120 ease-in group-hover/volhit:bg-primary group-data-dragging/volhit:bg-primary"
            style={{ transform: `scaleX(${level})` }}
          />
        </div>
        <input
          className={`absolute inset-0 size-full opacity-0 ${exclusiveActive ? 'cursor-not-allowed' : 'cursor-pointer'}`}
          type="range"
          min={0}
          max={1}
          step={0.01}
          value={level}
          disabled={exclusiveActive}
          title={exclusiveActive ? 'WASAPI Exclusive pass-through: adjust volume on your external DAC or speaker' : undefined}
          aria-label="Volume"
          tabIndex={open ? 0 : -1}
          onPointerDown={() => {
            if (!exclusiveActive) setDragging(true);
          }}
          onChange={(e) => {
            if (!exclusiveActive) setVolume(Number(e.currentTarget.value));
          }}
        />
      </div>
      <button
        className={className}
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
