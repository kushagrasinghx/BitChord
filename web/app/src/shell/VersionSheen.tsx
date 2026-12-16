import { useEffect, useRef, useState } from 'react';
import { useVersionSwitch } from '@/playback/versionSwitch';
import { usePlayer } from '@/state/player';

/** Shortest time the scrubber sheen stays up, matching Android ThinSlider.LOADING_MIN_MS. */
const LOADING_MIN_MS = 600;
/** Morph duration for sheen entry, fill retraction, and exit, matching Android ThinSlider.MORPH_MS. */
const MORPH_MS = 450;

/**
 * Tracks active "Convert to Audio / Convert to Video" conversion on the playing
 * song, plus Android ThinSlider's latched 600ms minimum hold so fast cached
 * switches still play one continuous scrubber morph.
 */
export function useVersionSwitching(): { switching: boolean; sheenVisible: boolean } {
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? null);
  const switchingId = useVersionSwitch((s) => s.switching);
  const switching = switchingId !== null && switchingId === videoId;

  const [sheenVisible, setSheenVisible] = useState(switching);
  const startRef = useRef<number>(switching ? performance.now() : 0);

  useEffect(() => {
    if (switching) {
      startRef.current = performance.now();
      setSheenVisible(true);
      return;
    }
    const remaining = LOADING_MIN_MS - (performance.now() - startRef.current);
    if (remaining <= 0) {
      setSheenVisible(false);
      return;
    }
    const timer = window.setTimeout(() => setSheenVisible(false), remaining);
    return () => window.clearTimeout(timer);
  }, [switching]);

  return { switching, sheenVisible };
}

/**
 * Android ThinSlider's travelling scrubber sheen (`MixSheen`): sweeps across
 * the full bar thickness while converting between song and music video, and
 * unmounts once its exit fade completes so idle playback costs zero frames.
 */
export function VersionLoadingSheen({ visible }: { visible: boolean }) {
  const [mounted, setMounted] = useState(visible);

  useEffect(() => {
    if (visible) {
      setMounted(true);
      return;
    }
    const timer = window.setTimeout(() => setMounted(false), MORPH_MS);
    return () => window.clearTimeout(timer);
  }, [visible]);

  if (!mounted) return null;

  return (
    <div
      data-version-sheen
      className={`pointer-events-none absolute inset-0 overflow-hidden rounded-[inherit] text-primary transition-opacity duration-[450ms] ease-[cubic-bezier(0.4,0,0.2,1)] ${
        visible ? 'opacity-100' : 'opacity-0'
      }`}
      aria-hidden="true"
    >
      <div className="size-full origin-left animate-scrubber-sheen-in motion-reduce:animate-none">
        <div
          className="h-full w-[34%] animate-scrubber-sheen motion-reduce:w-full motion-reduce:opacity-60 motion-reduce:animate-none"
          style={{
            background: 'linear-gradient(to right, transparent, currentColor 50%, transparent)',
          }}
        />
      </div>
    </div>
  );
}
