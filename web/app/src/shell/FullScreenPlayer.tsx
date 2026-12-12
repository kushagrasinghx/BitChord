import { ChevronDown, Maximize, Minimize, Music, Sparkles, Users, Video } from 'lucide-react';
import { lazy, Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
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
} from '@/components/icons/Transport';
import { ExplicitBadge } from '@/components/music/ExplicitBadge';
import { PillLoader } from '@/components/PillLoader';
import { FavoriteButton } from '@/components/music/FavoriteButton';
import { TrackMenu } from '@/components/music/TrackMenu';
import { albumHref } from '@/components/music/links';
import { MotionArtwork } from '@/components/music/MotionArtwork';
import { VideoSurface } from '@/components/music/VideoSurface';
import { useTrackMotion } from '@/data/apple/motionArt';
import { highestArtwork, sizedArtwork } from '@/lib/artwork';
import { useVersionSwitch } from '@/playback/versionSwitch';
import { convertVersion, getAudioAnalyser, usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { desktop } from '@/desktop';
import { useHasVideo } from '@/state/video';
import { useLyrics } from '@/lyrics/useLyrics';
import { Credits, PageLink, pageLink } from './Lcd';
import { LyricsPanel, preloadLyricFont } from './LyricsPanel';
import { MeshBackdrop } from './MeshBackdrop';
import { albumPageFor } from './nowPlayingLinks';
import { UpNext } from './UpNext';
import { MixWindowHighlight, NerdStats } from './NerdStats';
import { QualityBadge } from './QualityBadge';
import { useScrubber } from './useScrubber';
import { VolumeIcon } from '@/components/icons/Transport';
import { useFriends } from '@/friends/friendsStore';
import { nextVolumeFromWheel } from './wheelVolume';

const FriendsPanel = lazy(() => import('./FriendsPanel').then((m) => ({ default: m.FriendsPanel })));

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

/** Lightweight 32-bar live frequency spectrum visualizer powered by Web Audio AnalyserNode. */
function LiveSpectrumBar({ active }: { active: boolean }) {
  const canvasRef = useRef<HTMLCanvasElement>(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas || !active) return;
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const bars = 32;
    const bins = new Uint8Array(128);
    const smoothed = new Float32Array(bars);
    let raf = 0;

    const draw = () => {
      const analyser = getAudioAnalyser();
      const w = canvas.width;
      const h = canvas.height;
      ctx.clearRect(0, 0, w, h);

      if (analyser) {
        analyser.getByteFrequencyData(bins);
        const gap = 3;
        const barW = (w - gap * (bars - 1)) / bars;
        for (let i = 0; i < bars; i++) {
          const binIdx = Math.min(bins.length - 1, Math.floor(Math.pow(i / bars, 1.35) * 72));
          const target = (bins[binIdx] ?? 0) / 255;
          smoothed[i] = smoothed[i]! * 0.72 + target * 0.28;
          const barH = Math.max(2, smoothed[i]! * (h - 2));
          const x = i * (barW + gap);
          const y = h - barH;
          ctx.fillStyle = `rgba(255, 255, 255, ${(0.22 + smoothed[i]! * 0.55).toFixed(2)})`;
          ctx.beginPath();
          ctx.roundRect(x, y, barW, barH, 2);
          ctx.fill();
        }
      }
      raf = requestAnimationFrame(draw);
    };

    raf = requestAnimationFrame(draw);
    return () => {
      cancelAnimationFrame(raf);
      ctx.clearRect(0, 0, canvas.width, canvas.height);
    };
  }, [active]);

  if (!active) return null;
  return (
    <canvas
      ref={canvasRef}
      width={320}
      height={22}
      aria-hidden="true"
      className="mt-2 h-[22px] w-full opacity-80"
    />
  );
}

/** The seek line under the track's names: thicker on hover, with the times beneath its ends. */
function Scrubber({ paused = false }: { paused?: boolean }) {
  const { bar, elapsed, remaining, mixLabel, dragging, handlers } = useScrubber(paused);
  const mixReason = usePlayer((s) => (s.automix ? s.automixState?.window?.reason ?? null : null));
  return (
    <div className="group/scrub" data-dragging={dragging || undefined}>
      {/* A taller hit area than the line it carries. */}
      <div className="group/hit flex h-4 cursor-pointer touch-none items-center" title={mixReason ?? undefined} {...handlers}>
        <div
          className="relative h-1.5 flex-1 overflow-hidden rounded-pill bg-quaternary transition-[height] duration-120 ease-in group-hover/hit:h-2 group-data-dragging/scrub:h-2"
          aria-hidden="true"
        >
          <MixWindowHighlight />
          <div
            ref={bar}
            className="relative size-full origin-left [transform:scaleX(0)] bg-secondary transition-[background-color] duration-120 ease-in group-hover/hit:bg-primary group-data-dragging/scrub:bg-primary"
          />
        </div>
      </div>
      <div className="relative mt-0.5 flex justify-between type-[500_11px/14px] tabular-nums text-tertiary">
        <span ref={elapsed} />
        {/* The phone's badge between the timestamps: Lossless, Hi-Res Lossless, High quality, Upgrading quality. */}
        <span className="pointer-events-none absolute inset-x-0 flex justify-center">
          <QualityBadge />
        </span>
        <span ref={mixLabel} className="pointer-events-none absolute inset-x-0 text-center text-secondary opacity-0" aria-hidden="true">
          Mixing
        </span>
        <span ref={remaining} />
      </div>
    </div>
  );
}

const transportButton =
  'grid place-items-center rounded-full transition-[background-color,scale] duration-100 ease-in enabled:hover:bg-quinary enabled:active:scale-90 disabled:opacity-40';
// Shuffle and repeat, when on: full white on the mesh, where red would clash.
const toggle = `${transportButton} size-9 text-tertiary aria-pressed:text-primary`;
const skip = `${transportButton} size-12 text-primary`;

/** Shuffle, previous, play/pause, next, repeat. No volume: the pill keeps that. */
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
    <div className="flex h-13 w-full items-center justify-between">
      <button
        className={toggle}
        aria-label="Shuffle"
        aria-pressed={shuffle}
        onClick={() => (setShufflePulse((n) => n + 1), toggleShuffle())}
      >
        <ShuffleIcon size={30} pulse={shufflePulse} />
      </button>
      <button
        className={skip}
        disabled={!hasTrack}
        aria-label="Previous"
        onClick={previous}
      >
        <BackwardIcon size={40} pulse={prevPulse} />
      </button>
      <button
        className={`${transportButton} size-14 text-primary`}
        disabled={!hasTrack}
        aria-label={loading ? 'Loading' : playing ? 'Pause' : 'Play'}
        onClick={togglePlay}
      >
        {loading ? <PillLoader size={30} /> : <PlayPauseIcon playing={playing} size={48} />}
      </button>
      <button
        className={skip}
        disabled={!hasTrack || !hasNext}
        aria-label="Next"
        onClick={next}
      >
        <ForwardIcon size={40} pulse={nextPulse} />
      </button>
      <button
        className={toggle}
        aria-label={repeat === 'one' ? 'Repeat one' : repeat === 'all' ? 'Repeat all' : 'Repeat'}
        aria-pressed={repeat !== 'off'}
        onClick={() => (setRepeatPulse((n) => n + 1), cycleRepeat())}
      >
        {repeat === 'one' ? <RepeatOneIcon size={30} pulse={repeatPulse} /> : <RepeatIcon size={30} pulse={repeatPulse} />}
      </button>
    </div>
  );
}

// Close, browser full screen, the column toggles and the speaker, in the corners.
const chromeButton =
  "grid size-8 cursor-pointer relative place-items-center rounded-full text-secondary transition-[background-color,color] duration-100 ease-in before:absolute before:-inset-1.5 before:content-[''] hover:bg-quinary hover:text-primary";
const artworkLayer = 'absolute inset-0 size-full rounded-[inherit] object-cover opacity-0 transition-opacity duration-300 ease-in';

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

/** Computes the FLIP transform placing the cover directly over the pill thumbnail. */
function artFlipTransform(slot: HTMLElement | null, isPlaying: boolean): string | null {
  if (!slot) return null;
  const pillArt = document.querySelector<HTMLElement>('[data-pill-artwork]');
  if (!pillArt) return null;
  const from = pillArt.getBoundingClientRect();
  const to = slot.getBoundingClientRect();
  if (from.width === 0 || from.height === 0 || to.width === 0 || to.height === 0) return null;
  const scale = isPlaying ? 1 : 0.92;
  const dx = from.left + from.width / 2 - (to.left + to.width / 2);
  const dy = from.top + from.height / 2 - (to.top + to.height / 2);
  const sx = from.width / (to.width * scale);
  const sy = from.height / (to.height * scale);
  return `translate3d(${dx.toFixed(2)}px, ${dy.toFixed(2)}px, 0) scale(${sx.toFixed(4)}, ${sy.toFixed(4)})`;
}

const IDENTITY_TRANSFORM = 'translate3d(0px, 0px, 0px) scale(1, 1)';

const cachedEasings = new Map<string, string>();
function readEasing(varName: string, fallback: string): string {
  let value = cachedEasings.get(varName);
  if (value !== undefined) return value;
  value = getComputedStyle(document.documentElement).getPropertyValue(varName).trim() || fallback;
  cachedEasings.set(varName, value);
  return value;
}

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

function readMorphState(root: HTMLElement, artFly: HTMLElement | null, fallbackClip: string) {
  const csRoot = getComputedStyle(root);
  const clip =
    csRoot.clipPath && csRoot.clipPath !== 'none' && csRoot.clipPath !== 'inset(0px)' ? csRoot.clipPath : fallbackClip;
  const parsedOpacity = Number.parseFloat(csRoot.opacity);
  const opacity = Number.isFinite(parsedOpacity) ? parsedOpacity : 1;
  const transform = csRoot.transform && csRoot.transform !== 'none' ? csRoot.transform : IDENTITY_TRANSFORM;
  const borderRadius = csRoot.borderRadius && csRoot.borderRadius !== '0px' ? csRoot.borderRadius : '0px';
  const csArt = artFly ? getComputedStyle(artFly).transform : null;
  const art = csArt && csArt !== 'none' ? csArt : IDENTITY_TRANSFORM;
  return { clip, opacity, transform, borderRadius, art };
}

function LyricsPrewarmer() {
  useLyrics();
  useEffect(() => {
    void preloadLyricFont();
  }, []);
  return null;
}

function DeferredMotionArtwork({
  title,
  artist,
  album,
  playing,
}: {
  title: string | undefined;
  artist: string | undefined;
  album: string | undefined;
  playing: boolean;
}) {
  const motion = useTrackMotion(title, artist, album);
  if (!motion) return null;
  return (
    <MotionArtwork
      key={motion.url}
      motion={motion}
      className="absolute inset-0 size-full rounded-[inherit] object-cover opacity-0 transition-opacity duration-600 ease-in data-ready:opacity-100"
      playing={playing}
    />
  );
}

/**
 * The full-screen player (report §7): the artwork on the left with the
 * track's names, the seek line and the transport under it; the lyrics, the
 * same am-lyrics panel as the side panel's, on the right; all over a mesh
 * gradient of the artwork's colours. With the lyrics closed, the artwork
 * column sits in the middle on its own, as Apple's does.
 *
 * A music video plays as Apple's do: on its own, it fills the window with
 * the names and transport over its foot, fading out while the pointer rests;
 * beside the lyrics or Up Next, it takes the artwork's place at 16:9.
 */
/** Apple Music-style top-right persistent horizontal glass volume pill. */
function PersistentVolumePill({ className = '' }: { className?: string }) {
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const setVolume = usePlayer((s) => s.setVolume);
  const toggleMute = usePlayer((s) => s.toggleMute);
  const effective = muted ? 0 : volume;
  const pct = Math.round(effective * 100);
  const trackRef = useRef<HTMLDivElement>(null);

  const updateFromPointer = (clientX: number) => {
    const el = trackRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0) return;
    const next = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
    setVolume(next);
  };

  return (
    <div
      data-fs-corner
      className={`flex h-9 items-center gap-2 rounded-pill border border-white/14 bg-white/[0.08] pr-1.5 pl-3 [backdrop-filter:blur(20px)_saturate(1.6)] shadow-[inset_0_1px_0_rgba(255,255,255,0.2),0_8px_24px_rgba(0,0,0,0.3)] ${className}`}
      onWheel={(e) => {
        e.preventDefault();
        setVolume(nextVolumeFromWheel(effective, e.deltaY));
      }}
    >
      <div
        ref={trackRef}
        role="slider"
        tabIndex={0}
        aria-label="Volume"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={pct}
        className="group/vol relative flex h-6 w-24 cursor-pointer touch-none items-center"
        onPointerDown={(e) => {
          if (e.button !== 0) return;
          e.currentTarget.setPointerCapture(e.pointerId);
          updateFromPointer(e.clientX);
        }}
        onPointerMove={(e) => {
          if (e.buttons !== 1) return;
          updateFromPointer(e.clientX);
        }}
        onKeyDown={(e) => {
          if (e.key === 'ArrowRight' || e.key === 'ArrowUp') {
            e.preventDefault();
            setVolume(Math.min(1, effective + 0.05));
          } else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') {
            e.preventDefault();
            setVolume(Math.max(0, effective - 0.05));
          }
        }}
      >
        <div className="relative h-1 w-full overflow-hidden rounded-pill bg-white/25 transition-[height] duration-120 group-hover/vol:h-1.5">
          <div
            className="h-full rounded-pill bg-white/90"
            style={{ width: `${pct}%` }}
          />
        </div>
        <div
          className="pointer-events-none absolute top-1/2 size-3 -translate-x-1/2 -translate-y-1/2 rounded-full bg-white shadow-[0_1px_4px_rgba(0,0,0,0.45)] transition-transform duration-100 group-hover/vol:scale-110"
          style={{ left: `${pct}%` }}
        />
      </div>
      <button
        type="button"
        className="grid size-7 cursor-pointer place-items-center rounded-full text-secondary transition-colors duration-100 hover:bg-white/15 hover:text-primary"
        aria-label={muted || effective === 0 ? 'Unmute' : 'Mute'}
        onClick={toggleMute}
      >
        <VolumeIcon level={effective} size={16} />
      </button>
    </div>
  );
}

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
  const cleanFullScreen = useUi((s) => s.cleanFullScreen);
  const toggleCleanFullScreen = useUi((s) => s.toggleCleanFullScreen);
  const modalOpen = useUi((s) => s.modalDepth > 0);
  const panel = useUi((s) => s.fullScreenPanel);
  const setPanel = useUi((s) => s.setFullScreenPanel);
  const setFullScreen = useUi((s) => s.setFullScreen);
  const setFullScreenPhase = useUi((s) => s.setFullScreenPhase);
  const finishCloseFullScreen = useUi((s) => s.finishCloseFullScreen);
  const video = useHasVideo(nowPlaying?.videoId);
  const [settled, setSettled] = useState(false);
  const [blurReady, setBlurReady] = useState(false);
  const { maximized: windowMaximized, fullscreen: windowFullScreen, toggle: toggleWindowFullScreen } = useWindowFullScreen(
    fullScreenPhase === 'open',
  );
  const close = useRef<HTMLButtonElement>(null);

  const rootRef = useRef<HTMLDivElement>(null);
  const playerColRef = useRef<HTMLElement>(null);
  const prevPlayerLeftRef = useRef<number | null>(null);
  const settledPlayerLeftRef = useRef<number | null>(null);
  const artSlotRef = useRef<HTMLDivElement>(null);
  const artFlyRef = useRef<HTMLDivElement>(null);
  const animsRef = useRef<Animation[]>([]);
  const hasOpenedRef = useRef(false);
  const playingRef = useRef(playing);
  playingRef.current = playing;
  const prevPulse = usePlayer((s) => s.prevPulse);
  const nextPulse = usePlayer((s) => s.nextPulse);
  const prevTrackIdRef = useRef<string | null>(nowPlaying?.videoId ?? null);
  const prevPulsesRef = useRef({ prev: prevPulse, next: nextPulse });

  useLayoutEffect(() => {
    const currentId = nowPlaying?.videoId ?? null;
    const prevId = prevTrackIdRef.current;
    const wentPrev = prevPulse !== prevPulsesRef.current.prev;
    prevTrackIdRef.current = currentId;
    prevPulsesRef.current = { prev: prevPulse, next: nextPulse };
    if (!settled || !currentId || !prevId || currentId === prevId) return;
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const artFly = artFlyRef.current;
    if (!artFly) return;
    const dir = wentPrev ? -1 : 1;
    const anim = runAnim(
      artFly,
      [
        { transform: `translate3d(${dir * 28}px, 0px, 0px) scale(0.95)`, opacity: 0.55 },
        { transform: IDENTITY_TRANSFORM, opacity: 1 },
      ],
      {
        duration: 360,
        easing: readEasing('--spring-hero', 'cubic-bezier(0.22, 1, 0.36, 1)'),
      },
    );
    return () => anim?.cancel();
  }, [nowPlaying?.videoId, settled, prevPulse, nextPulse]);

  useLayoutEffect(() => {
    const root = rootRef.current;
    const artFly = artFlyRef.current;
    if (!root) return;

    const cancelAnims = () => {
      for (const a of animsRef.current) a.cancel();
      animsRef.current = [];
    };

    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    const launchOpen = (fromClip: string, fromArt: string | null, fromOpacity = 1) => {
      hasOpenedRef.current = true;
      cancelAnims();
      root.style.clipPath = '';
      root.style.opacity = '';
      root.style.transform = '';
      root.style.borderRadius = '';
      root.style.transition = '';
      if (artFly) artFly.style.transform = '';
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
        if (artFly && fromArt && fromArt !== IDENTITY_TRANSFORM) {
          artFly.style.willChange = 'transform';
          const artAnim = runAnim(artFly, [{ transform: fromArt }, { transform: IDENTITY_TRANSFORM }], {
            duration: 520,
            easing: readEasing('--spring-hero', 'cubic-bezier(0.22, 1, 0.36, 1)'),
          });
          if (artAnim) nextAnims.push(artAnim);
        }
        animsRef.current = nextAnims;
      }
      root.dataset.fsPhase = 'open';
      setFullScreenPhase('open');
    };

    if (fullScreenPhase === 'opening') {
      if (hasOpenedRef.current) {
        const cur = readMorphState(root, artFly, getPillClipPath());
        launchOpen(cur.clip, cur.art, cur.opacity);
        return;
      }

      const pillClip = getPillClipPath();
      const artFlip = reducedMotion ? null : artFlipTransform(artSlotRef.current, playingRef.current);

      root.dataset.fsPhase = 'entering';
      root.style.willChange = 'clip-path, opacity';
      root.style.clipPath = reducedMotion ? '' : pillClip;
      if (artFly && artFlip) {
        artFly.style.willChange = 'transform';
        artFly.style.transform = artFlip;
      }

      const raf = requestAnimationFrame(() => launchOpen(pillClip, artFlip));
      return () => cancelAnimationFrame(raf);
    }

    if (fullScreenPhase === 'open') {
      root.dataset.fsPhase = 'open';
      const settleTimer = setTimeout(() => {
        root.style.willChange = 'auto';
        if (artFly) artFly.style.willChange = 'auto';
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
      const cur = readMorphState(root, artFly, OPEN_CLIP);
      cancelAnims();
      root.style.clipPath = '';
      root.style.transform = '';
      root.style.borderRadius = '';
      root.style.transition = '';
      if (artFly) artFly.style.transform = '';

      const pillClip = getPillClipPath();
      const artFlip = reducedMotion ? null : artFlipTransform(artSlotRef.current, playingRef.current);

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
        if (artFly && artFlip) {
          artFly.style.willChange = 'transform';
          const artAnim = runAnim(artFly, [{ transform: cur.art }, { transform: artFlip }], {
            duration: 360,
            easing: readEasing('--spring-close', 'cubic-bezier(0.32, 0.72, 0, 1)'),
            fill: 'forwards',
          });
          if (artAnim) nextAnims.push(artAnim);
        }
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
  const showFriends = panel === 'friends';
  const friendsLive = useFriends((s) => s.friends.some((f) => f.isPlaying) || s.spotifyFriends.some((f) => f.isPlaying));
  const togglePanel = (p: 'lyrics' | 'queue' | 'friends') => {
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
  }, [showLyrics, showQueue, showFriends, video]);



  useEffect(() => {
    if (fullScreenPhase !== 'open' || modalOpen) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || e.shiftKey) return;
      const t = e.target as HTMLElement | null;
      if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.isContentEditable)) return;
      if (e.key === 'z' || e.key === 'Z') {
        e.preventDefault();
        toggleCleanFullScreen();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [fullScreenPhase, modalOpen, toggleCleanFullScreen]);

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
  // Videos play inside the square artwork container so Lyrics/Up Next/Friends always use the clean two-column layout.
  const column = showLyrics || showQueue || showFriends;
  const theater = false;
  const hidden = '';
  const deckIdleDim = false;
  const glassy = fullScreenTheme === 'glassy';
  const chromeStyle = glassy
    ? "grid size-8 cursor-pointer relative place-items-center rounded-full bg-white/10 text-secondary ring-1 ring-white/18 [backdrop-filter:blur(18px)_saturate(1.5)] shadow-[inset_0_1px_0_rgba(255,255,255,0.22)] transition-[background-color,color] duration-100 ease-in before:absolute before:-inset-1.5 before:content-[''] hover:bg-white/18 hover:text-primary"
    : chromeButton;
  const actionPillStyle = glassy
    ? 'grid size-8 flex-none place-items-center rounded-full bg-white/12 text-primary ring-1 ring-white/20 [backdrop-filter:blur(18px)_saturate(1.5)] shadow-[inset_0_1px_0_rgba(255,255,255,0.22)] hover:bg-white/20'
    : 'grid size-8 flex-none place-items-center rounded-full bg-quinary text-primary hover:bg-quaternary';
  const corner = `absolute z-3 ${chromeStyle} transition-[background-color,color,opacity,right] duration-300 ease-panel${hidden}`;
  const showWindowFullScreen =
    !(windowMaximized && !windowFullScreen) && (Boolean(desktop?.window) || document.fullscreenEnabled);

  const isClosing = fullScreenPhase === 'closing';
  const switchingVersion = useVersionSwitch((s) => s.switching === videoId);
  const missingVersion = useVersionSwitch((s) => s.missing.includes(videoId));
  const canSwitchVersion = !videoId.startsWith('src:') && !missingVersion;
  const ambientGlowRef = useRef<HTMLImageElement>(null);

  useEffect(() => {
    const el = ambientGlowRef.current;
    if (!el || !playing || !settled || isClosing || video) {
      if (el) {
        el.style.opacity = '';
        el.style.transform = '';
      }
      return;
    }
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const bins = new Uint8Array(128);
    let raf = 0;
    let smoothed = 0;
    const tick = () => {
      const analyser = getAudioAnalyser();
      if (analyser) {
        analyser.getByteFrequencyData(bins);
        let sum = 0;
        for (let i = 0; i < 12; i++) sum += bins[i] ?? 0;
        const raw = sum / (12 * 255);
        smoothed = smoothed * 0.78 + raw * 0.22;
        el.style.opacity = (0.36 + smoothed * 0.44).toFixed(3);
        el.style.transform = `translateY(8px) scale(${(0.96 + smoothed * 0.08).toFixed(3)})`;
      }
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => {
      cancelAnimationFrame(raf);
      el.style.opacity = '';
      el.style.transform = '';
    };
  }, [playing, settled, isClosing, video, videoId]);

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
        // --art, the artwork's side: Apple's 461px at 1440px wide, and never taller than the screen leaves room for.
        className={`fixed inset-0 z-[calc(var(--z-contextual-menus)-2)] isolate overflow-hidden text-primary [contain:strict] [transform:translate3d(0,0,0)] [--art:min(32vw,calc(100dvh-300px),720px)] max-md:[--art:min(84vw,calc(100dvh-300px),420px)]${isClosing ? ' pointer-events-none' : ''}`}
        role="dialog"
        aria-modal="true"
        aria-label="Now Playing"
        data-full-screen
        data-paused={!playing || undefined}
        onPointerDown={handleTopPullDown}
      >
      <MeshBackdrop
        artworkUrl={nowPlaying.artworkUrl}
        playing={playing && !theater}
        active={settled && !theater}
        paused={isClosing}
        variant={fullScreenTheme}
      />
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

      {/* Top-left Apple Music-style glass capsule: Close, Fullscreen, Studio stats (Z). */}
      <div
        data-fs-corner
        className={`absolute z-3 flex items-center gap-0.5 rounded-pill border border-white/14 bg-white/[0.08] p-1 [backdrop-filter:blur(20px)_saturate(1.6)] shadow-[inset_0_1px_0_rgba(255,255,255,0.2),0_8px_24px_rgba(0,0,0,0.3)] transition-[opacity,left] duration-300 ease-panel ${
          desktop?.platform === 'darwin' && !windowFullScreen ? 'top-3 left-24' : 'top-4 left-5'
        }`}
      >
        <button
          ref={close}
          className={chromeStyle}
          aria-label="Close"
          onClick={() => setFullScreen(false)}
        >
          <ChevronDown size={20} />
        </button>
        {showWindowFullScreen && (
          <button
            className={chromeStyle}
            aria-label={windowFullScreen ? 'Exit full screen' : 'Enter full screen'}
            onClick={toggleWindowFullScreen}
          >
            {windowFullScreen ? <Minimize size={16} /> : <Maximize size={16} />}
          </button>
        )}
        <button
          className={`${chromeStyle}${cleanFullScreen ? ' text-primary' : ''}`}
          aria-label={cleanFullScreen ? 'Clean fullscreen (Z) — switch to Studio stats' : 'Studio stats (Z) — switch to Clean fullscreen'}
          aria-pressed={cleanFullScreen}
          title={cleanFullScreen ? 'Clean fullscreen (Z)' : 'Studio stats (Z)'}
          onClick={toggleCleanFullScreen}
        >
          <Sparkles size={15} />
        </button>
      </div>

      <PersistentVolumePill className="absolute top-4 right-5 z-3" />

      {/* Apple's grid areas "controls lyrics": the artwork column, then the lyrics. */}
      <div
        className={`grid h-full items-center justify-center gap-x-[clamp(48px,7vw,144px)] px-[clamp(24px,9vw,144px)] pt-12 pb-14 max-md:px-6 max-md:pb-18 ${
          column
            ? 'grid-cols-[var(--art)_minmax(0,38vw)] max-md:grid-cols-[minmax(0,1fr)] max-md:grid-rows-[minmax(0,1fr)_auto] max-md:items-stretch max-md:gap-y-4'
            : 'grid-cols-[var(--art)]'
        }`}
        data-lyrics={column || undefined}
      >
        <section
          ref={playerColRef}
          className={
            theater
              ? 'group/deck flex w-[min(720px,100%)] min-w-0 flex-col'
              : `group/deck flex w-(--art) min-w-0 flex-col${column ? ' max-md:order-2 max-md:w-full' : ''}`
          }
          aria-label="Player"
        >
          <div ref={artSlotRef} className={`w-(--art)${column ? ' max-md:hidden' : ''}${theater ? ' hidden' : ''}`}>
            <div ref={artFlyRef} className="origin-center">
              {/* Shrinks a touch while paused, as Apple's does. All videos render inside the square artwork container. */}
              <div
                className={`relative aspect-square w-(--art) overflow-hidden rounded-[10px] shadow-[0_8px_32px_#00000040] transition-[scale] duration-450 ease-[cubic-bezier(0.34,1.3,0.64,1)] motion-reduce:transition-none${
                  video ? ' bg-black' : ''
                }${playing ? '' : ' scale-92'}`}
              >
                {nowPlaying.artworkUrl && (
                  <>
                    {blurReady && !isClosing && !video && (
                      <img
                        ref={ambientGlowRef}
                        key={`glow-${nowPlaying.artworkUrl}`}
                        className={`${artworkLayer} -z-1 translate-y-2 scale-96 blur-[20px] saturate-200 transition-[opacity,transform] duration-150 ease-out data-loaded:opacity-40`}
                        src={sizedArtwork(nowPlaying.artworkUrl, 60)}
                        alt=""
                        referrerPolicy="no-referrer"
                        decoding="async"
                        onLoad={(e) => e.currentTarget.setAttribute('data-loaded', '')}
                      />
                    )}
                    {/* Cached 34px thumbnail as base layer until the 600px cover decodes. */}
                    <img
                      src={sizedArtwork(nowPlaying.artworkUrl, 34)}
                      alt=""
                      referrerPolicy="no-referrer"
                      className="absolute inset-0 size-full rounded-[inherit] object-cover"
                    />
                    <img
                      key={nowPlaying.artworkUrl}
                      ref={(img) => {
                        if (img && img.complete && img.naturalWidth > 0) img.setAttribute('data-loaded', '');
                      }}
                      className={`${artworkLayer} data-loaded:opacity-100`}
                      src={highestArtwork(nowPlaying.artworkUrl)}
                      alt=""
                      referrerPolicy="no-referrer"
                      decoding="async"
                      onLoad={(e) => e.currentTarget.setAttribute('data-loaded', '')}
                    />
                  </>
                )}
                {blurReady && !isClosing && !video && (
                  <DeferredMotionArtwork
                    title={nowPlaying.title}
                    artist={nowPlaying.artist}
                    album={track?.album?.name}
                    playing={playing}
                  />
                )}
                {video && <VideoSurface fit="cover" className="absolute inset-0 size-full" />}
              </div>
            </div>
          </div>

          <div
            data-fs-controls
            className={`will-change-[transform,opacity] transition-opacity duration-500 group-hover/deck:opacity-100 focus-within:opacity-100${
              deckIdleDim ? ' opacity-40' : ' opacity-100'
            }`}
          >
            <div className={`flex items-center gap-3${theater ? '' : ' mt-[clamp(20px,3.2vh,32px)]'}${column ? ' max-md:mt-0' : ''}`}>
            {/* As the mini player's: the title opens the album, each credited name its artist. */}
            <div className="flex min-w-0 flex-1 flex-col gap-0.5">
              <div className="flex min-w-0 items-center">
                <PageLink
                  className={`min-w-0 max-w-full self-start truncate type-[600_17px/22px] ${pageLink}`}
                  href={albumHref(album?.id ?? null)}
                  resolve={() => albumPageFor(videoId, album, [title, artist].filter(Boolean).join(' '))}
                >
                  {title}
                </PageLink>
                {track?.explicit && <ExplicitBadge size={14} />}
              </div>
              <span
                className="truncate type-title-3 text-secondary"
                title={[artist, album?.name].filter(Boolean).join(' · ') || undefined}
              >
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
              {!cleanFullScreen && <NerdStats />}
            </div>
            <div className="flex items-center gap-2">
              {canSwitchVersion && (
                <button
                  type="button"
                  className={`${actionPillStyle} disabled:opacity-45`}
                  title={video ? 'Switch to Audio' : 'Switch to Video'}
                  aria-label={video ? 'Switch to Audio' : 'Switch to Video'}
                  disabled={switchingVersion}
                  onClick={() => void convertVersion()}
                >
                  {switchingVersion ? <PillLoader size={14} /> : video ? <Music size={16} /> : <Video size={16} />}
                </button>
              )}
              <FavoriteButton
                videoId={nowPlaying.videoId}
                className={actionPillStyle}
                size={18}
              />
              {track && (
                <TrackMenu
                  track={track}
                  className={actionPillStyle}
                  placement="above-end"
                  variant="now-playing"
                />
              )}
            </div>
          </div>

            {!cleanFullScreen && <LiveSpectrumBar active={playing && settled && !isClosing && !video} />}
            <div className="mt-3.5">
              <Scrubber paused={isClosing} />
            </div>
            <div className="mx-auto mt-[clamp(8px,1.6vh,16px)] w-[min(100%,315px)]">
              <Transport />
            </div>
          </div>
        </section>

        {showLyrics && (
          <section
            data-fs-column
            className="flex min-h-0 self-stretch [contain:layout_style] md:pl-6"
            aria-label="Lyrics"
          >
            {/* Mount unblurred lyrics right after the expand finishes, then enable line blur. */}
            {settled && <LyricsPanel variant="full" deferMs={0} paused={isClosing} noBlur={!blurReady || isClosing} />}
          </section>
        )}
        {showQueue && (
          // Up Next in the right-hand column: the side panel's list, laid out as a column.
          <section
            data-fs-column
            className={`flex min-h-0 flex-col self-stretch [contain:layout_style] [mask-image:linear-gradient(180deg,#000_calc(100%-80px),transparent)]${fullScreenPhase === 'open' ? ' animate-column-in' : ''}`}
            aria-label="Up Next"
          >
            <UpNext />
          </section>
        )}
        {showFriends && (
          <section
            data-fs-column
            className={`flex min-h-0 flex-col self-stretch overflow-hidden rounded-2xl border border-white/12 bg-white/[0.05] [backdrop-filter:blur(24px)_saturate(1.4)] [contain:layout_style]${fullScreenPhase === 'open' ? ' animate-column-in' : ''}`}
            aria-label="Friends Listening"
          >
            <Suspense fallback={null}>
              <FriendsPanel />
            </Suspense>
          </section>
        )}
      </div>

      {/* Lyrics, Up Next, and Friends grouped in a bottom-right Liquid Glass capsule. */}
      <div
        data-fs-corner
        className="absolute right-5 bottom-5 z-3 flex items-center gap-1 rounded-pill border border-white/14 bg-white/[0.08] p-1 [backdrop-filter:blur(20px)_saturate(1.6)] shadow-[inset_0_1px_0_rgba(255,255,255,0.2),0_8px_24px_rgba(0,0,0,0.3)]"
      >
        <button
          className={`${chromeStyle} cursor-pointer aria-pressed:text-primary`}
          aria-label="Lyrics"
          aria-pressed={showLyrics}
          onClick={() => togglePanel('lyrics')}
        >
          {showLyrics ? <LyricsActiveIcon size={18} /> : <LyricsIcon size={18} />}
        </button>
        <button
          className={`${chromeStyle} cursor-pointer aria-pressed:text-primary`}
          aria-label="Up Next"
          aria-pressed={showQueue}
          onClick={() => togglePanel('queue')}
        >
          <UpNextIcon size={18} />
        </button>
        <button
          className={`${chromeStyle} relative cursor-pointer aria-pressed:text-primary`}
          aria-label="Friends Listening"
          aria-pressed={showFriends}
          onClick={() => togglePanel('friends')}
        >
          <Users size={17} />
          {friendsLive && (
            <span className="absolute top-1.5 right-1.5 size-1.5 rounded-full bg-emerald-400 shadow-[0_0_6px_rgba(52,211,153,0.85)]" />
          )}
        </button>
      </div>
      </div>
    </>
  );
}
