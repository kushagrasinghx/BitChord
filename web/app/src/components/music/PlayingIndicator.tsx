import { useEffect, useRef, useState } from 'react';
import { useReducedMotion } from '@/data/spotify/canvas';
import { useUi } from '@/state/ui';

/** Minimum resting height ratio for each of the 3 equalizer bars; matches Android `SearchPlayingBars`. */
export const PLAYING_BAR_MINIMUMS = [0.38, 0.78, 0.52] as const;

const MOTION_FRAME_GAP_MS = 25;

/**
 * Computes bar `index` height ratio in `[minimum, 1]` at elapsed time `ms`:
 * rises from `minimum` to full over `peak` ms and falls back over `duration - peak`,
 * with distinct periods per bar so they drift organically out of phase.
 */
export function playingBarHeight(index: number, minimum: number, ms: number): number {
  const duration = 520 + index * 130;
  const peak = 260 + index * 50;
  let t = Math.floor(ms) % (2 * duration);
  if (t < 0) t += 2 * duration;
  if (t > duration) t = 2 * duration - t;
  return t <= peak
    ? minimum + ((1 - minimum) * t) / peak
    : 1 - ((1 - minimum) * (t - peak)) / (duration - peak);
}

function useDocumentVisible(): boolean {
  const [visible, setVisible] = useState(() => (typeof document === 'undefined' ? true : !document.hidden));
  useEffect(() => {
    const onVisibility = () => setVisible(!document.hidden);
    document.addEventListener('visibilitychange', onVisibility);
    return () => document.removeEventListener('visibilitychange', onVisibility);
  }, []);
  return visible;
}

/**
 * Android's 3-bar now-playing waveform (`SearchPlayingBars`):
 * a 24x24 dark rounded plate (optional via `plate`) holding a 13x14 centered
 * stack of three 3px rounded bars that grow from the bottom edge.
 */
export function PlayingIndicator({
  playing = true,
  plate = true,
  className = '',
}: {
  playing?: boolean;
  plate?: boolean;
  className?: string;
}) {
  const reducedMotion = useReducedMotion();
  const fullScreen = useUi((s) => s.fullScreen);
  const visible = useDocumentVisible();
  const running = playing && !reducedMotion && !fullScreen && visible;
  const barRefs = useRef<(HTMLSpanElement | null)[]>([]);
  const elapsedMsRef = useRef(0);

  useEffect(() => {
    const apply = (ms: number) => {
      PLAYING_BAR_MINIMUMS.forEach((min, index) => {
        const el = barRefs.current[index];
        if (!el) return;
        const height = running || elapsedMsRef.current > 0 ? playingBarHeight(index, min, ms) : min;
        el.style.transform = `scaleY(${height.toFixed(3)})`;
      });
    };

    apply(elapsedMsRef.current);
    if (!running) return;

    let rafId = 0;
    let lastTimestamp: number | null = null;
    let lastPaintTimestamp = 0;

    const tick = (now: number) => {
      if (lastTimestamp !== null) {
        elapsedMsRef.current += Math.max(0, now - lastTimestamp);
      }
      lastTimestamp = now;
      if (now - lastPaintTimestamp >= MOTION_FRAME_GAP_MS) {
        lastPaintTimestamp = now;
        apply(elapsedMsRef.current);
      }
      rafId = requestAnimationFrame(tick);
    };

    rafId = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(rafId);
  }, [running]);

  const bars = (
    <span className="inline-flex h-[14px] w-[13px] items-end gap-[2px]" aria-hidden="true">
      {PLAYING_BAR_MINIMUMS.map((min, index) => (
        <span
          key={index}
          ref={(el) => {
            barRefs.current[index] = el;
          }}
          className="h-full w-[3px] origin-bottom rounded-[1.5px] bg-current will-change-transform"
          style={{ transform: `scaleY(${min})` }}
        />
      ))}
    </span>
  );

  if (!plate) {
    return (
      <span className={`inline-grid size-6 place-items-center ${className}`} role="img" aria-label="Now playing">
        {bars}
      </span>
    );
  }

  return (
    <span
      className={`inline-grid size-6 place-items-center rounded-[6px] bg-[rgb(0_0_0/0.52)] text-white ${className}`}
      role="img"
      aria-label="Now playing"
    >
      {bars}
    </span>
  );
}
