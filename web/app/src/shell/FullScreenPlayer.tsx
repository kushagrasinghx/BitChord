import { ChevronDown, Maximize, Minimize } from 'lucide-react';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useLocation } from 'react-router';
import {
  BackwardIcon,
  ForwardIcon,
  LyricsActiveIcon,
  LyricsIcon,
  PlayPauseIcon,
  RepeatIcon,
  RepeatOneIcon,
  ShuffleIcon,
  UpNextIcon,
  VolumeIcon,
} from '@/components/icons/Transport';
import { ExplicitBadge } from '@/components/music/ExplicitBadge';
import { PillLoader } from '@/components/PillLoader';
import { FavoriteButton } from '@/components/music/FavoriteButton';
import { MotionArtwork } from '@/components/music/MotionArtwork';
import { useTrackMotion } from '@/data/apple/motionArt';
import { TrackMenu } from '@/components/music/TrackMenu';
import { albumHref } from '@/components/music/links';
import { VideoSurface } from '@/components/music/VideoSurface';
import { sizedArtwork } from '@/lib/artwork';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { desktop } from '@/desktop';
import { useHasVideo } from '@/state/video';
import { useLyrics } from '@/lyrics/useLyrics';
import { Credits, PageLink, pageLink } from './Lcd';
import { LyricsPanel, preloadLyricFont } from './LyricsPanel';
import { LyricsResizeHandle } from './LyricsResizeHandle';
import { MeshBackdrop } from './MeshBackdrop';
import { albumPageFor } from './nowPlayingLinks';
import { UpNext } from './UpNext';
import { MixWindowHighlight, NerdStats } from './NerdStats';
import { QualityBadge } from './QualityBadge';
import { useScrubber } from './useScrubber';
import { VideoQuality } from './VideoQuality';
import { nextVolumeFromWheel } from './wheelVolume';

/**
 * Full screen, backed by the OS window when running in the desktop app (so it
 * remembers and restores the exact windowed bounds) and by the browser
 * otherwise. Returns the current state and a toggle.
 */
function useWindowFullScreen(open: boolean): { maximized: boolean; fullscreen: boolean; toggle: () => void } {
  const [maximized, setMaximized] = useState(false);
  const [fullscreen, setFullscreen] = useState(() =>
    desktop?.window ? false : document.fullscreenElement !== null,
  );
  const entered = useRef(false);
  useEffect(() => {
    if (!desktop?.window) return;
    let cancelled = false;
    void desktop.window.state().then((s) => {
      if (cancelled) return;
      setMaximized(s.maximized);
      setFullscreen(s.fullscreen);
    });
    const off = desktop.window.onStateChange?.((s) => {
      setMaximized(s.maximized);
      setFullscreen(s.fullscreen);
    });
    return () => {
      cancelled = true;
      off?.();
    };
  }, []);
  useEffect(() => {
    if (desktop?.window) return;
    const onChange = () => setFullscreen(document.fullscreenElement !== null);
    document.addEventListener('fullscreenchange', onChange);
    return () => document.removeEventListener('fullscreenchange', onChange);
  }, []);
  const toggle = useCallback(() => {
    if (desktop?.window) {
      if (!fullscreen) entered.current = true;
      void desktop.window.setFullScreen(!fullscreen);
    } else if (fullscreen) {
      void document.exitFullscreen();
    } else {
      void document.documentElement.requestFullscreen().then(() => (entered.current = true), () => undefined);
    }
  }, [fullscreen]);
  // Exit OS full screen when the now-playing view closes or unmounts.
  useEffect(() => {
    if (open) return;
    if (desktop?.window && entered.current) void desktop.window.setFullScreen(false);
    else if (!desktop?.window && document.fullscreenElement) void document.exitFullscreen();
  }, [open]);
  useEffect(() => {
    return () => {
      if (desktop?.window && entered.current) void desktop.window.setFullScreen(false);
      else if (!desktop?.window && document.fullscreenElement) void document.exitFullscreen();
    };
  }, []);
  // Escape reverts to the windowed position in the desktop app.
  useEffect(() => {
    if (!desktop?.window) return;
    const win = desktop.window;
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || !entered.current) return;
      void win.setFullScreen(false);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);
  return { maximized, fullscreen, toggle };
}

/** The seek line, wesper-style: the times flank a hairline that thickens and brightens on hover. */
function Scrubber({ paused = false }: { paused?: boolean }) {
  const { bar, elapsed, remaining, mixLabel, dragging, handlers } = useScrubber(paused);
  return (
    <div className="group/scrub relative" data-dragging={dragging || undefined}>
      <div className="flex items-center gap-3 type-[500_12px/16px] tabular-nums text-tertiary">
        <span ref={elapsed} />
        {/* A taller hit area than the line it carries. */}
        <div className="group/hit flex h-5 flex-1 cursor-pointer touch-none items-center" {...handlers}>
          <div
            className="wfs-progress relative h-[6px] flex-1 rounded-pill bg-white/20 transition-[height] duration-150 ease-in group-hover/hit:h-2 group-data-dragging/scrub:h-2"
            data-dragging={dragging || undefined}
            aria-hidden="true"
          >
            <MixWindowHighlight />
            <div
              ref={bar}
              className="wfs-progress-fill relative size-full origin-left bg-white/85 [transform:scaleX(0)]"
            />
          </div>
        </div>
        <span ref={remaining} />
      </div>
      <span ref={mixLabel} className="pointer-events-none absolute inset-x-0 -bottom-4 text-center text-secondary opacity-0 type-[500_11px/14px]" aria-hidden="true">
        Mixing
      </span>
    </div>
  );
}

const transportButton =
  'grid place-items-center rounded-full transition-[color,scale] duration-100 ease-in enabled:active:scale-90 disabled:opacity-40';
// Small toggles: dim until on.
const toggle = `${transportButton} size-9 text-tertiary enabled:hover:text-primary aria-pressed:text-primary`;
const skip = `${transportButton} size-11 text-primary enabled:hover:scale-105`;

/** Shuffle, previous, play/pause, next, repeat: wesper's filled play button in a wide-spaced row. */
function Transport() {
  const hasTrack = usePlayer((s) => s.nowPlaying !== null);
  const playing = usePlayer((s) => s.status === 'playing');
  const loading = usePlayer((s) => s.status === 'loading' || s.status === 'buffering');
  const hasNext = usePlayer((s) => s.index + 1 < s.queue.length || s.repeat !== 'off' || (s.autoplay && s.index >= 0));
  const shuffle = usePlayer((s) => s.shuffle);
  const repeat = usePlayer((s) => s.repeat);
  const prevPulse = usePlayer((s) => s.prevPulse);
  const nextPulse = usePlayer((s) => s.nextPulse);
  const [shufflePulse, setShufflePulse] = useState(0);
  const [repeatPulse, setRepeatPulse] = useState(0);
  const { togglePlay, next, previous, toggleShuffle, cycleRepeat } = usePlayer.getState();

  return (
    <div className="flex h-14 w-full items-center justify-center gap-5 max-md:gap-3">
      <button
        className={toggle}
        aria-label="Shuffle"
        aria-pressed={shuffle}
        onClick={() => (setShufflePulse((n) => n + 1), toggleShuffle())}
      >
        <ShuffleIcon size={26} pulse={shufflePulse} />
      </button>
      <button
        className={skip}
        disabled={!hasTrack}
        aria-label="Previous"
        onClick={previous}
      >
        <BackwardIcon size={36} pulse={prevPulse} />
      </button>
      <button
        className="grid size-14 flex-none place-items-center text-white transition-transform duration-100 ease-in enabled:hover:scale-105 enabled:active:scale-95 disabled:opacity-40"
        disabled={!hasTrack}
        aria-label={loading ? 'Loading' : playing ? 'Pause' : 'Play'}
        onClick={togglePlay}
      >
        {loading ? <PillLoader size={28} /> : <PlayPauseIcon playing={playing} size={40} />}
      </button>
      <button
        className={skip}
        disabled={!hasTrack || !hasNext}
        aria-label="Next"
        onClick={next}
      >
        <ForwardIcon size={36} pulse={nextPulse} />
      </button>
      <button
        className={toggle}
        aria-label={repeat === 'one' ? 'Repeat one' : repeat === 'all' ? 'Repeat all' : 'Repeat'}
        aria-pressed={repeat !== 'off'}
        onClick={() => (setRepeatPulse((n) => n + 1), cycleRepeat())}
      >
        {repeat === 'one' ? <RepeatOneIcon size={26} pulse={repeatPulse} /> : <RepeatIcon size={26} pulse={repeatPulse} />}
      </button>
    </div>
  );
}

/** The ring's arc: a full circle at r=15.5 in a 36-unit view box. */
const RING_CIRCUMFERENCE = 2 * Math.PI * 15.5;

/**
 * Wesper's circular volume: the level rides a ring around the speaker —
 * dragging around the ring (or wheeling, or the arrow keys) sets it, and the
 * icon mutes. A keyboard shortcut briefly flashes the ring so the level shows.
 */
function CircularVolume({ flash }: { flash: boolean }) {
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const setVolume = usePlayer((s) => s.setVolume);
  const toggleMute = usePlayer((s) => s.toggleMute);
  const level = muted ? 0 : volume;
  const ringRef = useRef<HTMLDivElement>(null);
  const draggingRef = useRef(false);

  const volumeFromPoint = (clientX: number, clientY: number): number | null => {
    const el = ringRef.current;
    if (!el) return null;
    const rect = el.getBoundingClientRect();
    if (!rect.width || !rect.height) return null;
    const cx = rect.left + rect.width / 2;
    const cy = rect.top + rect.height / 2;
    let angle = Math.atan2(clientX - cx, -(clientY - cy));
    if (angle < 0) angle += Math.PI * 2;
    return Math.max(0, Math.min(1, angle / (Math.PI * 2)));
  };
  const applyAt = (clientX: number, clientY: number) => {
    const v = volumeFromPoint(clientX, clientY);
    if (v !== null) setVolume(Math.round(v * 100) / 100);
  };

  useEffect(
    () => () => {
      draggingRef.current = false;
    },
    [],
  );

  return (
    <div
      ref={ringRef}
      role="slider"
      tabIndex={0}
      aria-label="Volume"
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={Math.round(level * 100)}
      title="Volume"
      className={`relative size-10 flex-none cursor-pointer ${flash ? 'wfs-ring-flash' : ''}`}
      onPointerDown={(e) => {
        if ((e.target as HTMLElement).closest('button')) return;
        draggingRef.current = true;
        (e.currentTarget as HTMLElement).setPointerCapture?.(e.pointerId);
        applyAt(e.clientX, e.clientY);
      }}
      onPointerMove={(e) => {
        if (draggingRef.current) applyAt(e.clientX, e.clientY);
      }}
      onPointerUp={() => {
        draggingRef.current = false;
      }}
      onPointerCancel={() => {
        draggingRef.current = false;
      }}
      onWheel={(e) => {
        const { volume: v, setVolume: set } = usePlayer.getState();
        const next = nextVolumeFromWheel(v, e.deltaY);
        if (next !== v) set(next);
      }}
      onKeyDown={(e) => {
        if (e.key === 'ArrowUp' || e.key === 'ArrowRight') {
          e.preventDefault();
          setVolume(Math.min(1, Math.round((level + 0.05) * 100) / 100));
        } else if (e.key === 'ArrowDown' || e.key === 'ArrowLeft') {
          e.preventDefault();
          setVolume(Math.max(0, Math.round((level - 0.05) * 100) / 100));
        } else if (e.key === 'm' || e.key === 'M') {
          e.preventDefault();
          toggleMute();
        }
      }}
    >
      <svg viewBox="0 0 36 36" className="absolute inset-0 size-full" aria-hidden="true">
        <circle cx="18" cy="18" r="15.5" className="wfs-ring-track" />
        <circle
          cx="18"
          cy="18"
          r="15.5"
          className="wfs-ring-progress"
          transform="rotate(-90 18 18)"
          strokeDasharray={RING_CIRCUMFERENCE}
          strokeDashoffset={RING_CIRCUMFERENCE - RING_CIRCUMFERENCE * level}
        />
      </svg>
      <button
        type="button"
        aria-label={muted ? 'Unmute' : 'Mute'}
        aria-pressed={muted}
        onClick={toggleMute}
        className="absolute inset-0 m-auto grid size-6 place-items-center rounded-full text-primary transition-transform duration-100 ease-in hover:scale-110 active:scale-95"
      >
        <VolumeIcon level={level} size={18} />
      </button>
    </div>
  );
}

// Close, browser full screen, the column toggles and the speaker, in the corners: bare icons.
const chromeButton =
  'grid size-8 place-items-center rounded-full text-secondary transition-[color,scale] duration-100 ease-in hover:text-primary enabled:active:scale-90';
const chrome = `absolute z-1 ${chromeButton}`;
/** How long the pointer can rest before a playing music video hides its controls. */
const IDLE_MS = 3000;

/** Measures the floating player pill so the lightweight backdrop bubble matches its exact stadium-pill corners. */
function getPillClipPath(): string {
  const pill = document.querySelector<HTMLElement>('[data-player-pill]');
  if (!pill) return 'inset(calc(100% - 76px) 20px 20px 20px round 28px)';
  const r = pill.getBoundingClientRect();
  if (r.width === 0 || r.height === 0) return 'inset(calc(100% - 76px) 20px 20px 20px round 28px)';
  const top = Math.max(0, r.top);
  const right = Math.max(0, window.innerWidth - r.right);
  const bottom = Math.max(0, window.innerHeight - r.bottom);
  const left = Math.max(0, r.left);
  return `inset(${top}px ${right}px ${bottom}px ${left}px round ${Math.round(r.height / 2)}px)`;
}

const OPEN_CLIP = 'inset(0px 0px 0px 0px round 0px)';

const IDENTITY_TRANSFORM = 'translate3d(0px, 0px, 0px) scale(1, 1)';

function runAnim(
  el: HTMLElement,
  keyframes: Keyframe[],
  options: KeyframeAnimationOptions,
  fallbackEasing = 'cubic-bezier(0.22, 1, 0.36, 1)',
): Animation | null {
  if (typeof el.animate !== 'function') return null;
  try {
    return el.animate(keyframes, options);
  } catch {
    return el.animate(keyframes, { ...options, easing: fallbackEasing });
  }
}

function readMorphState(root: HTMLElement, fallbackClip: string) {
  const csRoot = getComputedStyle(root);
  const clip =
    csRoot.clipPath && csRoot.clipPath !== 'none' && csRoot.clipPath !== 'inset(0px)' ? csRoot.clipPath : fallbackClip;
  const parsedOpacity = Number.parseFloat(csRoot.opacity);
  const opacity = Number.isFinite(parsedOpacity) ? parsedOpacity : 1;
  const transform = csRoot.transform && csRoot.transform !== 'none' ? csRoot.transform : IDENTITY_TRANSFORM;
  const borderRadius = csRoot.borderRadius && csRoot.borderRadius !== '0px' ? csRoot.borderRadius : '0px';
  return { clip, opacity, transform, borderRadius };
}

function LyricsPrewarmer() {
  useLyrics();
  useEffect(() => {
    void preloadLyricFont();
  }, []);
  return null;
}

/**
 * The full-screen player (report ┬º7): the artwork on the left with the
 * track's names, the seek line and the transport under it; the lyrics, the
 * same am-lyrics panel as the side panel's, on the right; all over a mesh
 * gradient of the artwork's colours. With the lyrics closed, the artwork
 * column sits in the middle on its own, as Apple's does.
 *
 * A music video plays as Apple's do: on its own, it fills the window with
 * the names and transport over its foot, fading out while the pointer rests;
 * beside the lyrics or Up Next, it takes the artwork's place at 16:9.
 */
export function FullScreenPlayer() {
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  // The queue's row for what's playing: it carries the album and each artist's channel.
  const track = usePlayer((s) => {
    const entry = s.queue[s.index]?.track;
    return entry && entry.videoId === s.nowPlaying?.videoId ? entry : null;
  });
  const { pathname } = useLocation();
  const openedAt = useRef(pathname);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const fullScreenPhase = useUi((s) => s.fullScreenPhase);
  const fullScreenTheme = useUi((s) => s.fullScreenTheme);
  const modalOpen = useUi((s) => s.modalDepth > 0);
  const panel = useUi((s) => s.fullScreenPanel);
  const setPanel = useUi((s) => s.setFullScreenPanel);
  const volumeRevealToken = useUi((s) => s.volumeRevealToken);
  const setFullScreen = useUi((s) => s.setFullScreen);
  const setFullScreenPhase = useUi((s) => s.setFullScreenPhase);
  const finishCloseFullScreen = useUi((s) => s.finishCloseFullScreen);
  const video = useHasVideo(nowPlaying?.videoId);
  const motion = useTrackMotion(nowPlaying?.title, nowPlaying?.artist, track?.album?.name);
  const [idle, setIdle] = useState(false);
  const [volumeOpen, setVolumeOpen] = useState(false);
  const [settled, setSettled] = useState(false);
  const [blurReady, setBlurReady] = useState(false);
  const idleTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const volumeHideTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const { maximized: windowMaximized, fullscreen: windowFullScreen, toggle: toggleWindowFullScreen } = useWindowFullScreen(
    fullScreenPhase === 'open',
  );
  const close = useRef<HTMLButtonElement>(null);

  const rootRef = useRef<HTMLDivElement>(null);
  const playerColRef = useRef<HTMLElement>(null);
  const prevPlayerLeftRef = useRef<number | null>(null);
  const settledPlayerLeftRef = useRef<number | null>(null);
  const animsRef = useRef<Animation[]>([]);
  const hasOpenedRef = useRef(false);

  useLayoutEffect(() => {
    const root = rootRef.current;
    if (!root) return;

    const cancelAnims = () => {
      for (const a of animsRef.current) a.cancel();
      animsRef.current = [];
    };

    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    const launchOpen = (fromClip: string, fromOpacity = 1) => {
      hasOpenedRef.current = true;
      cancelAnims();
      root.style.clipPath = '';
      root.style.opacity = '';
      root.style.transform = '';
      root.style.borderRadius = '';
      root.style.transition = '';
      if (!reducedMotion) {
        root.style.willChange = 'clip-path, opacity';
        const nextAnims: Animation[] = [];
        const clipAnim = runAnim(root, [{ clipPath: fromClip }, { clipPath: OPEN_CLIP }], {
          duration: 420,
          easing: 'cubic-bezier(0.22, 1, 0.36, 1)',
        });
        if (clipAnim) nextAnims.push(clipAnim);
        if (fromOpacity < 0.99) {
          const opacityAnim = runAnim(root, [{ opacity: fromOpacity }, { opacity: 1 }], {
            duration: 120,
            easing: 'ease-out',
          });
          if (opacityAnim) nextAnims.push(opacityAnim);
        }
        animsRef.current = nextAnims;
      }
      root.dataset.fsPhase = 'open';
      setFullScreenPhase('open');
    };

    if (fullScreenPhase === 'opening') {
      if (hasOpenedRef.current) {
        const cur = readMorphState(root, getPillClipPath());
        launchOpen(cur.clip, cur.opacity);
        return;
      }

      const pillClip = getPillClipPath();

      root.dataset.fsPhase = 'entering';
      root.style.willChange = 'clip-path, opacity';
      root.style.clipPath = reducedMotion ? '' : pillClip;

      const raf = requestAnimationFrame(() => launchOpen(pillClip));
      return () => cancelAnimationFrame(raf);
    }

    if (fullScreenPhase === 'open') {
      root.dataset.fsPhase = 'open';
      const settleTimer = setTimeout(() => {
        root.style.willChange = 'auto';
        setSettled(true);
      }, reducedMotion ? 16 : 430);
      const blurTimer = setTimeout(() => {
        setBlurReady(true);
      }, reducedMotion ? 16 : 630);
      return () => {
        clearTimeout(settleTimer);
        clearTimeout(blurTimer);
      };
    }

    if (fullScreenPhase === 'closing') {
      const cur = readMorphState(root, OPEN_CLIP);
      cancelAnims();
      root.style.clipPath = '';
      root.style.transform = '';
      root.style.borderRadius = '';
      root.style.transition = '';

      const pillClip = getPillClipPath();

      root.dataset.fsPhase = 'closing';
      if (!reducedMotion) {
        root.style.willChange = 'clip-path, transform, border-radius, opacity';
        const nextAnims: Animation[] = [];
        const clipAnim = runAnim(
          root,
          [
            { clipPath: cur.clip, transform: cur.transform, borderRadius: cur.borderRadius },
            { clipPath: pillClip, transform: IDENTITY_TRANSFORM, borderRadius: '0px' },
          ],
          {
            duration: 360,
            easing: 'cubic-bezier(0.32, 0.72, 0, 1)',
            fill: 'forwards',
          },
        );
        const opacityAnim = runAnim(root, [{ opacity: cur.opacity }, { opacity: 0 }], {
          duration: 140,
          delay: 280,
          easing: 'ease-out',
          fill: 'forwards',
        });
        if (clipAnim) nextAnims.push(clipAnim);
        if (opacityAnim) nextAnims.push(opacityAnim);
        animsRef.current = nextAnims;
      }

      const timer = setTimeout(() => finishCloseFullScreen(), reducedMotion ? 16 : 430);
      return () => clearTimeout(timer);
    }
  }, [fullScreenPhase, setFullScreenPhase, finishCloseFullScreen]);

  // Scale the player back when a modal opens above it.
  const wasModalOpenRef = useRef(false);
  useEffect(() => {
    if (modalOpen === wasModalOpenRef.current) return;
    wasModalOpenRef.current = modalOpen;
    const root = rootRef.current;
    if (!root || fullScreenPhase !== 'open') return;
    const transition = modalOpen
      ? 'transform 0.48s var(--spring-envelope), opacity 0.32s ease-out'
      : 'transform 0.42s var(--spring-soft), opacity 0.32s ease-out';
    const transform = modalOpen ? 'translate3d(0, 0, 0) scale(0.92)' : 'translate3d(0, 0, 0) scale(1)';
    const opacity = modalOpen ? '0.72' : '1';
    const radius = modalOpen ? '22px' : '0px';
    root.style.transition = transition;
    root.style.transform = transform;
    root.style.opacity = opacity;
    root.style.borderRadius = radius;
  }, [modalOpen, fullScreenPhase]);
  const showLyrics = panel === 'lyrics';
  const showQueue = panel === 'queue';
  const togglePanel = (p: 'lyrics' | 'queue') => {
    prevPlayerLeftRef.current = !video ? (playerColRef.current?.getBoundingClientRect().left ?? null) : null;
    setPanel(panel === p ? null : p);
  };

  // Glide the artwork column horizontally when toggling Lyrics or Up Next (via click OR L shortcut).
  useEffect(() => {
    const el = playerColRef.current;
    if (!el) return;
    const syncSettled = () => {
      settledPlayerLeftRef.current = !video ? el.getBoundingClientRect().left : null;
    };
    const ro = new ResizeObserver(syncSettled);
    ro.observe(el);
    return () => ro.disconnect();
  }, [video]);

  useLayoutEffect(() => {
    const el = playerColRef.current;
    const prevLeft = prevPlayerLeftRef.current ?? settledPlayerLeftRef.current;
    prevPlayerLeftRef.current = null;
    if (!el || prevLeft === null || video) {
      settledPlayerLeftRef.current = !video && el ? el.getBoundingClientRect().left : null;
      return;
    }
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      settledPlayerLeftRef.current = el.getBoundingClientRect().left;
      return;
    }

    const nextLeft = el.getBoundingClientRect().left;
    settledPlayerLeftRef.current = nextLeft;
    const dx = prevLeft - nextLeft;
    if (Math.abs(dx) < 1) return;

    el.style.willChange = 'transform';
    el.style.transition = 'none';
    el.style.transform = `translate3d(${dx.toFixed(2)}px, 0, 0)`;
    void el.offsetWidth;

    let settleTimer: ReturnType<typeof setTimeout> | null = null;
    const raf = requestAnimationFrame(() => {
      el.style.transition = 'transform 0.62s var(--spring-hero)';
      el.style.transform = 'translate3d(0px, 0px, 0px)';
      settleTimer = setTimeout(() => {
        el.style.willChange = 'auto';
        el.style.transition = '';
        el.style.transform = '';
        settledPlayerLeftRef.current = el.getBoundingClientRect().left;
      }, 660);
    });
    return () => {
      cancelAnimationFrame(raf);
      if (settleTimer) clearTimeout(settleTimer);
    };
  }, [showLyrics, showQueue, video]);

  useEffect(() => {
    if (!volumeRevealToken) return;
    wake();
    setVolumeOpen(true);
    if (volumeHideTimer.current) clearTimeout(volumeHideTimer.current);
    volumeHideTimer.current = setTimeout(() => {
      volumeHideTimer.current = null;
      setVolumeOpen(false);
    }, 1400);
  }, [volumeRevealToken]);

  useEffect(() => () => {
    if (volumeHideTimer.current) clearTimeout(volumeHideTimer.current);
  }, []);

  const wake = () => {
    setIdle(false);
    if (idleTimer.current) clearTimeout(idleTimer.current);
    idleTimer.current = setTimeout(() => setIdle(true), IDLE_MS);
  };
  useEffect(() => {
    wake();
    return () => {
      if (idleTimer.current) clearTimeout(idleTimer.current);
    };
  }, []);

  const openerRef = useRef<HTMLElement | null>(null);
  useEffect(() => {
    openerRef.current = document.activeElement as HTMLElement | null;
    return () => {
      openerRef.current?.focus({ preventScroll: true });
    };
  }, []);
  // Focus after the open spring settles so Frame 0 skips focus/accessibility style recalc.
  useEffect(() => {
    if (settled) close.current?.focus({ preventScroll: true });
  }, [settled]);

  // A title, artist or album link went somewhere: get out of the way so the page shows.
  useEffect(() => {
    if (pathname !== openedAt.current) setFullScreen(false);
  }, [pathname, setFullScreen]);

  const pullCleanupRef = useRef<(() => void) | null>(null);
  const pullSettleRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  useEffect(
    () => () => {
      pullCleanupRef.current?.();
      if (pullSettleRef.current) clearTimeout(pullSettleRef.current);
    },
    [],
  );

  const handleTopPullDown = (e: React.PointerEvent<HTMLDivElement>) => {
    wake();
    const root = rootRef.current;
    if (!root || fullScreenPhase !== 'open' || modalOpen || e.button !== 0) return;

    const target = e.target as HTMLElement;
    const fromGrabber = Boolean(target.closest('[data-fs-grabber]'));
    if (!fromGrabber && (e.clientY > 128 || target.closest('button, a, input, [role="slider"]'))) return;

    pullCleanupRef.current?.();
    if (pullSettleRef.current) {
      clearTimeout(pullSettleRef.current);
      pullSettleRef.current = null;
    }
    const pointerId = e.pointerId;
    const startX = e.clientX;
    const startY = e.clientY;
    let lastY = startY;
    let lastTime = performance.now();
    let velocityY = 0;
    let dragging = false;

    const resetPullStyles = () => {
      root.style.transition = 'transform 0.32s var(--spring-soft), border-radius 0.32s ease-out';
      root.style.transform = 'translate3d(0px, 0px, 0px)';
      root.style.borderRadius = '0px';
      pullSettleRef.current = setTimeout(() => {
        pullSettleRef.current = null;
        if (rootRef.current) {
          rootRef.current.style.willChange = 'auto';
          rootRef.current.style.transition = '';
        }
      }, 340);
    };

    const onMove = (ev: PointerEvent) => {
      if (ev.pointerId !== pointerId) return;
      const dy = ev.clientY - startY;
      const dx = Math.abs(ev.clientX - startX);
      if (!dragging) {
        if (dy <= 6 || (!fromGrabber && dx > dy)) return;
        dragging = true;
        root.style.transition = 'none';
        root.style.willChange = 'transform, border-radius';
      }
      const now = performance.now();
      const dt = Math.max(1, now - lastTime);
      velocityY = (ev.clientY - lastY) / dt;
      lastY = ev.clientY;
      lastTime = now;

      const clamped = Math.max(0, dy);
      const progress = Math.min(1, clamped / 240);
      const offset = clamped * 0.55;
      const scale = 1 - progress * 0.035;
      const radius = progress * 24;
      root.style.transform = `translate3d(0px, ${offset.toFixed(1)}px, 0px) scale(${scale.toFixed(4)})`;
      root.style.borderRadius = `${radius.toFixed(1)}px`;
    };

    const cleanupListeners = () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', onEnd);
      window.removeEventListener('pointercancel', onCancel);
      pullCleanupRef.current = null;
    };

    const onCancel = (ev: PointerEvent) => {
      if (ev.pointerId !== pointerId) return;
      cleanupListeners();
      if (dragging) resetPullStyles();
    };

    const onEnd = (ev: PointerEvent) => {
      if (ev.pointerId !== pointerId) return;
      cleanupListeners();
      const dy = ev.clientY - startY;
      const dx = Math.abs(ev.clientX - startX);
      if (dragging) {
        if (dy >= 64 || (dy >= 28 && velocityY >= 0.35)) {
          setFullScreen(false);
        } else {
          resetPullStyles();
        }
        return;
      }
      if (fromGrabber && Math.abs(dy) < 6 && dx < 6) {
        setFullScreen(false);
      }
    };

    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onEnd);
    window.addEventListener('pointercancel', onCancel);
    pullCleanupRef.current = cleanupListeners;
  };

  // Nothing left to show once the queue ends.
  useEffect(() => {
    if (!nowPlaying) finishCloseFullScreen();
  }, [nowPlaying, finishCloseFullScreen]);

  if (!nowPlaying) return null;
  const { videoId, title, artist } = nowPlaying;
  const album = track?.album ?? null;
  // When a video plays, clicking Lyrics keeps the video full-screen (theater mode)
  // and slides a floating frosted-glass Lyrics panel over the right side. Songs keep the two-column layout.
  const videoLyricsOpen = video && showLyrics;
  const column = (!video && showLyrics) || showQueue;
  // A music video on its own (or with the overlay Lyrics drawer) fills the window.
  const theater = video && !showQueue;
  // ...and hides the controls and the pointer while it plays undisturbed.
  const hidden = theater && playing && idle ? ' pointer-events-none opacity-0' : '';
  const chromeStyle = chromeButton;
  const actionPillStyle =
    'grid size-8 flex-none place-items-center rounded-full text-primary transition-[color,scale] duration-100 ease-in enabled:active:scale-90';
  const corner = `absolute z-3 ${chromeStyle} transition-[background-color,color,opacity,right] duration-300 ease-panel${hidden}`;
  const showWindowFullScreen =
    !(windowMaximized && !windowFullScreen) && (Boolean(desktop?.window) || document.fullscreenEnabled);

  const isClosing = fullScreenPhase === 'closing';

  return (
    <>
      {settled && <LyricsPrewarmer />}
      <div
        aria-hidden="true"
        className={`pointer-events-none fixed inset-0 z-[calc(var(--z-contextual-menus)-3)] bg-black transition-opacity ${
          modalOpen ? 'opacity-100 duration-150' : 'opacity-0 delay-350 duration-150'
        }`}
      />
      <div
        ref={rootRef}
        // Over everything but menus and dialogs, which portal above it. The on-dark colours come from tokens.css (data-full-screen).
        className={`fixed inset-0 z-[calc(var(--z-contextual-menus)-2)] isolate overflow-hidden text-primary [contain:strict] [transform:translate3d(0,0,0)]${isClosing ? ' pointer-events-none' : ''}${theater && playing && idle ? ' cursor-none' : ''}`}
        role="dialog"
        aria-modal="true"
        aria-label="Now Playing"
        data-full-screen
        data-paused={!playing || undefined}
        onPointerMove={wake}
        onPointerDown={handleTopPullDown}
        onKeyDown={wake}
      >
      <MeshBackdrop
        artworkUrl={nowPlaying.artworkUrl}
        playing={playing && !theater}
        active={settled && !theater}
        paused={isClosing}
        variant={fullScreenTheme}
      />
      {/* Wesper's art bleed: the cover fades in from the left under a vignette. */}
      {!theater && nowPlaying.artworkUrl && (
        <div aria-hidden="true" className="wfs-art-side">
          {settled && motion ? (
            <MotionArtwork
              motion={motion}
              playing={playing}
              className="absolute inset-0 size-full opacity-0 transition-opacity duration-700 ease-in data-ready:opacity-100"
            />
          ) : (
            <div
              className="absolute inset-0"
              style={{
                backgroundImage: `url("${sizedArtwork(nowPlaying.artworkUrl, 320)}")`,
                backgroundSize: 'cover',
                backgroundPosition: 'center',
                backgroundRepeat: 'no-repeat',
              }}
            />
          )}
        </div>
      )}
      <div aria-hidden="true" className="wfs-vignette" />
      {theater && (
        <div className="pointer-events-none absolute inset-0 animate-fade-in bg-black">
          <VideoSurface fit="contain" className="size-full" />
        </div>
      )}

      <button
        type="button"
        data-fs-grabber
        className={`group/grabber absolute top-0 left-1/2 z-2 flex h-9 w-28 -translate-x-1/2 touch-none cursor-grab items-start justify-center pt-2.5 transition-opacity duration-300 focus-visible:outline-none active:cursor-grabbing${hidden}`}
        aria-label="Minimize player"
        title="Slide down or click to minimize"
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            setFullScreen(false);
          }
        }}
      >
        <span className="h-1 w-9 rounded-pill bg-white/30 transition-[width,background-color] duration-150 group-hover/grabber:w-11 group-hover/grabber:bg-white/55 group-focus-visible/grabber:bg-white/65" />
      </button>

      <button ref={close} data-fs-corner className={`${corner} top-4 left-5`} aria-label="Close" onClick={() => setFullScreen(false)}>
        <ChevronDown size={22} />
      </button>
      {/* The music video's quality, just inside the full-screen button. */}
      {video && (
        <div
          data-fs-corner
          className={`absolute top-[18px] z-3 transition-[opacity,right] duration-300 ease-panel${hidden}${
            showWindowFullScreen
              ? videoLyricsOpen
                ? ' right-15 sm:right-[calc(var(--side-panel-width)+60px)]'
                : ' right-15'
              : videoLyricsOpen
                ? ' right-5 sm:right-[calc(var(--side-panel-width)+20px)]'
                : ' right-5'
          }`}
        >
          <VideoQuality />
        </div>
      )}
      {/* Shown except when the window is already maximized (the player already fills the
          screen there). In OS full screen it becomes an exit toggle, so the user can
          leave full screen from the app. */}
      {showWindowFullScreen && (
        <button
          data-fs-corner
          className={`${corner} top-4 ${videoLyricsOpen ? 'right-5 sm:right-[calc(var(--side-panel-width)+20px)]' : 'right-5'}`}
          aria-label={windowFullScreen ? 'Exit full screen' : 'Enter full screen'}
          onClick={toggleWindowFullScreen}
        >
          {windowFullScreen ? <Minimize size={18} /> : <Maximize size={18} />}
        </button>
      )}

      {/* Apple's grid areas "controls lyrics": the artwork column, then the lyrics. */}
      <div
        className={
          theater
            ? `absolute inset-x-0 bottom-0 flex justify-center bg-[linear-gradient(to_top,rgb(0_0_0/0.72),rgb(0_0_0/0.35)_55%,transparent)] px-6 pt-32 pb-16 transition-[opacity,padding] duration-300 ease-panel${hidden}${videoLyricsOpen ? ' sm:pe-[calc(var(--side-panel-width)+24px)]' : ''}`
            : `relative grid h-full min-h-0 items-end justify-center gap-x-[clamp(48px,7vw,144px)] grid-rows-[minmax(0,1fr)] px-[clamp(24px,9vw,144px)] pt-16 pb-24 max-md:px-6 max-md:pb-18 ${
                showQueue
                  ? 'grid-cols-[minmax(0,1fr)_minmax(0,44vw)] max-lg:grid-cols-[minmax(0,1fr)] max-lg:grid-rows-[minmax(0,1fr)_auto] max-lg:items-stretch max-lg:gap-y-4'
                  : column
                    ? 'grid-cols-[minmax(0,28rem)_minmax(0,var(--side-panel-width))] max-md:grid-cols-[minmax(0,1fr)] max-md:grid-rows-[minmax(0,1fr)_auto] max-md:items-stretch max-md:gap-y-4'
                    : 'grid-cols-[minmax(0,600px)]'
              }`
        }
        data-lyrics={column || undefined}
      >
        <section
          ref={playerColRef}
          className={
            theater
              ? 'flex w-[min(720px,100%)] min-w-0 flex-col'
              : showQueue
                ? 'flex max-h-full min-h-0 w-full min-w-0 max-w-[500px] flex-col justify-self-center max-lg:order-2 max-lg:max-w-full'
                : 'flex max-h-full min-h-0 w-full min-w-0 flex-col max-md:order-2'
          }
          aria-label="Player"
        >
          {/* No artwork card: beside a column, a music video plays here at 16:9. */}
          {video && !theater && (
            <div className="relative aspect-video w-full overflow-hidden rounded-[10px] bg-black">
              <VideoSurface className="absolute inset-0" />
            </div>
          )}

          <div data-fs-controls className="will-change-[transform,opacity]">
            <div className="flex flex-col items-center text-center">
            {/* As the mini player's: the title opens the album, each credited name its artist. */}
              <div className="flex min-w-0 max-w-full items-center justify-center">
                <PageLink
                  className={`min-w-0 truncate text-[clamp(1.35rem,4.8vw,2rem)] leading-[1.16] font-bold ${pageLink}`}
                  href={albumHref(album?.id ?? null)}
                  resolve={() => albumPageFor(videoId, album, [title, artist].filter(Boolean).join(' '))}
                >
                  {title}
                </PageLink>
                {track?.explicit && <ExplicitBadge size={14} />}
              </div>
              <span className="mt-1 max-w-full truncate text-[clamp(1rem,3.4vw,1.25rem)] font-medium text-secondary">
                {artist && <Credits videoId={videoId} line={artist} artists={track?.artists ?? []} className={pageLink} />}
                {artist && album?.name && (
                  <span aria-hidden="true" className="mx-1 inline-block align-[-0.06em] text-[1.45em] font-semibold leading-none">
                    ·
                  </span>
                )}
                {album?.name && (
                  <PageLink
                    className={pageLink}
                    href={albumHref(album.id ?? null)}
                    resolve={() => albumPageFor(videoId, album, [title, artist].filter(Boolean).join(' '))}
                  >
                    {album.name}
                  </PageLink>
                )}
              </span>
              {/* The phone's quality line under the artist: Lossless, Hi-Res Lossless, High quality, Upgrading quality. */}
              <div className="mt-1 flex justify-center">
                <QualityBadge />
              </div>
              <NerdStats />
              <div className="mt-2 flex items-center justify-center gap-2">
                <FavoriteButton
                  videoId={nowPlaying.videoId}
                  className={actionPillStyle}
                  size={18}
                />
              </div>
            </div>

            <div className="mt-3.5">
              <Scrubber paused={isClosing} />
            </div>
            <div className="mx-auto mt-[clamp(8px,1.6vh,16px)] flex items-center justify-center gap-5 max-md:gap-3">
              <button
                className={toggle}
                aria-label="Lyrics"
                aria-pressed={showLyrics}
                onClick={() => togglePanel('lyrics')}
              >
                {showLyrics ? <LyricsActiveIcon size={26} /> : <LyricsIcon size={26} />}
              </button>
              <Transport />
              {track && (
                <TrackMenu
                  track={track}
                  className={`${transportButton} size-9 text-tertiary enabled:hover:text-primary`}
                  placement="above-end"
                  variant="now-playing"
                />
              )}
            </div>
          </div>
        </section>

        {!video && showLyrics && (
          <section
            data-fs-column
            className="relative flex min-h-0 self-stretch [contain:layout_style]"
            aria-label="Lyrics"
          >
            <LyricsResizeHandle className="max-md:hidden" factor={2} />
            {/* Mount unblurred lyrics right after the expand finishes, then enable line blur. */}
            {settled && <LyricsPanel variant="full" deferMs={0} paused={isClosing} noBlur={!blurReady || isClosing} />}
          </section>
        )}
        {showQueue && (
          // Up Next in the right-hand column: roomy rows for the big screen.
          <section
            data-fs-column
            className={`flex min-h-0 flex-col self-stretch [contain:layout_style] [mask-image:linear-gradient(180deg,#000_calc(100%-80px),transparent)]${fullScreenPhase === 'open' ? ' animate-column-in' : ''}`}
            aria-label="Up Next"
          >
            <UpNext roomy />
          </section>
        )}
      </div>

      {/* Floating frosted-glass Lyrics panel over the right side of full-screen video playback. */}
      {videoLyricsOpen && settled && (
        <aside
          data-fs-column
          className="absolute inset-y-0 right-0 z-2 flex w-(--side-panel-width) animate-slide-in flex-col border-l border-white/14 bg-[#121216]/60 shadow-[-12px_0_40px_rgba(0,0,0,0.45)] [backdrop-filter:saturate(2)_blur(28px)] will-change-transform [contain:layout_style] max-sm:w-full"
          aria-label="Lyrics"
        >
          <LyricsResizeHandle className="max-sm:hidden" />
          <LyricsPanel variant="panel" darkSurface deferMs={0} paused={isClosing} noBlur={!blurReady || isClosing} />
        </aside>
      )}

      {/* Wesper's circular volume, then Up Next, bottom-right. */}
      <div
        data-fs-corner
        className={`absolute bottom-5 z-3 flex items-center gap-1 transition-[opacity,right] duration-300 ease-panel${hidden}${
          videoLyricsOpen ? ' right-5 sm:right-[calc(var(--side-panel-width)+20px)]' : ' right-5'
        }`}
      >
        <CircularVolume flash={volumeOpen} />
        <button
          className={`${chromeStyle} aria-pressed:text-primary`}
          aria-label="Up Next"
          aria-pressed={showQueue}
          onClick={() => togglePanel('queue')}
        >
          <UpNextIcon size={18} />
        </button>
      </div>
      </div>
    </>
  );
}
