import { useEffect, useRef, useState, type CSSProperties } from 'react';
import { resolveMotionLevelPlan, resolveMotionPlacement, type MotionLayout } from '@/data/apple/motion';
import { useAppleSettings, useConnectionTier, type AppleMotion, type ConnectionTier, type MotionQuality } from '@/data/apple/motionArt';

const nativeHls = () => document.createElement('video').canPlayType('application/vnd.apple.mpegurl') !== '';
const isDirectVideoUrl = (value: string) =>
  value.startsWith('bitchord-thumb://') || /\.(?:mp4|m4v|mov|webm)(?:[?#]|$)/i.test(value);

const capToElementSize = (quality: MotionQuality, tier: ConnectionTier) =>
  quality === 'low' || (quality === 'auto' && tier === 'low');

function applyQualityPlan(
  hls: import('hls.js').default,
  quality: MotionQuality,
  tier: ConnectionTier,
  fallbackOrderedIndex: { current: number },
) {
  hls.capLevelToPlayerSize = capToElementSize(quality, tier);
  const plan = resolveMotionLevelPlan(hls.levels, quality, tier);
  fallbackOrderedIndex.current = plan.ordered.length - 1;
  hls.autoLevelCapping = plan.autoLevelCapping;
  if (plan.startLevel >= 0) hls.startLevel = plan.startLevel;
  if (plan.lockedLevel >= 0) {
    hls.currentLevel = plan.lockedLevel;
    hls.loadLevel = plan.lockedLevel;
  } else {
    hls.currentLevel = -1;
    hls.loadLevel = -1;
  }
}

/**
 * Apple Music's motion artwork over a static cover (CanvasArtworkPlayer on
 * the phone): a muted, looping HLS clip straight from Apple's CDN, which
 * allows any origin, played by hls.js (loaded the first time a clip is
 * shown), or by the browser itself where there's no MediaSource (iOS). It fades in once it's actually playing, so
 * the cover under it is all that shows until then, or if it never plays; the
 * second rendition is tried once when the first won't. [playing] false holds
 * it on its frame, as the music is paused; so does being scrolled out of view.
 */
export function MotionArtwork({
  motion,
  className,
  playing = true,
  layout = 'cover',
  focalPoint,
  onNaturalAspect,
}: {
  motion: AppleMotion;
  className?: string;
  playing?: boolean;
  layout?: MotionLayout;
  focalPoint?: string;
  onNaturalAspect?: (aspect: number | null) => void;
}) {
  const video = useRef<HTMLVideoElement>(null);
  const hlsRef = useRef<import('hls.js').default | null>(null);
  const quality = useAppleSettings((s) => s.motionQuality);
  const tier = useConnectionTier();
  const qualityRef = useRef({ quality, tier });
  qualityRef.current = { quality, tier };
  const fallbackRank = useRef(-1);
  const [url, setUrl] = useState(motion.url);
  const [ready, setReady] = useState(false);
  const [inView, setInView] = useState(true);
  const [visible, setVisible] = useState(() => (typeof document === 'undefined' ? true : !document.hidden));
  const [naturalSize, setNaturalSize] = useState<{ width: number; height: number } | null>(null);
  const [containerSize, setContainerSize] = useState<{ width: number; height: number }>({ width: 0, height: 0 });

  useEffect(() => {
    setUrl(motion.url);
    setReady(false);
    setNaturalSize(null);
    onNaturalAspect?.(null);
  }, [motion.url, onNaturalAspect]);

  useEffect(() => {
    const el = video.current;
    if (!el) return;
    const retry = () => {
      if (motion.fallbackUrl && url !== motion.fallbackUrl) setUrl(motion.fallbackUrl);
    };
    let destroyed = false;
    let hls: import('hls.js').default | null = null;
    if (isDirectVideoUrl(url)) {
      el.src = url;
      el.addEventListener('error', retry, { once: true });
      if (playing && inView && visible) void el.play().catch(() => undefined);
      return () => {
        destroyed = true;
        el.removeEventListener('error', retry);
        if (el.getAttribute('src')) {
          el.removeAttribute('src');
          el.load();
        }
      };
    }
    // hls.js wherever MediaSource works; the browser's own HLS only where it doesn't (iOS Safari).
    // Desktop Chromium now claims native HLS too, and its player failed on these clips.
    void import('hls.js').then(({ default: Hls }) => {
      if (destroyed) return;
      if (!Hls.isSupported()) {
        if (!nativeHls()) return;
        el.src = url;
        el.addEventListener('error', retry, { once: true });
        return;
      }
      const { quality: q, tier: t } = qualityRef.current;
      hls = new Hls({
        capLevelToPlayerSize: capToElementSize(q, t),
        maxBufferLength: 8,
        maxMaxBufferLength: 12,
        backBufferLength: 2,
        enableWorker: true,
        abrEwmaDefaultEstimate: q === 'high' || (q === 'auto' && t === 'high') ? 20_000_000 : 1_000_000,
      });
      hlsRef.current = hls;
      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        if (!hls || destroyed) return;
        applyQualityPlan(hls, qualityRef.current.quality, qualityRef.current.tier, fallbackRank);
      });
      hls.on(Hls.Events.ERROR, (_, data) => {
        if (!hls || destroyed) return;
        // In High mode, step down toward lower quality levels if the top rendition fails to load.
        const isLevelError =
          data.details === Hls.ErrorDetails.LEVEL_LOAD_ERROR ||
          data.details === Hls.ErrorDetails.LEVEL_LOAD_TIMEOUT ||
          data.details === Hls.ErrorDetails.FRAG_LOAD_ERROR ||
          data.details === Hls.ErrorDetails.FRAG_LOAD_TIMEOUT;
        if (qualityRef.current.quality === 'high' && (isLevelError || data.fatal) && hls.levels.length > 1) {
          const ordered = resolveMotionLevelPlan(hls.levels, 'high', qualityRef.current.tier).ordered;
          const nextRank = fallbackRank.current - 1;
          if (nextRank >= 0) {
            fallbackRank.current = nextRank;
            const nextLevel = ordered[nextRank]!;
            hls.currentLevel = nextLevel;
            hls.loadLevel = nextLevel;
            hls.startLoad();
            return;
          }
        }
        if (data.fatal) retry();
      });
      hls.loadSource(url);
      hls.attachMedia(el);
    });
    return () => {
      destroyed = true;
      hlsRef.current = null;
      hls?.destroy();
      el.removeEventListener('error', retry);
      if (el.getAttribute('src')) {
        el.removeAttribute('src');
        el.load();
      }
    };
  }, [url, motion.fallbackUrl]);

  useEffect(() => {
    const hls = hlsRef.current;
    if (!hls || !hls.levels.length) return;
    applyQualityPlan(hls, quality, tier, fallbackRank);
  }, [quality, tier]);

  useEffect(() => {
    const el = video.current;
    if (!el) return;
    // One call can carry several changes for the element: the last is the current one.
    const seen = new IntersectionObserver((entries) => setInView(entries[entries.length - 1]!.isIntersecting));
    seen.observe(el);
    return () => seen.disconnect();
  }, []);

  useEffect(() => {
    const parent = video.current?.parentElement;
    if (!parent || typeof ResizeObserver === 'undefined') return;
    const update = () => {
      const rect = parent.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        setContainerSize({ width: rect.width, height: rect.height });
      }
    };
    update();
    const observer = new ResizeObserver(update);
    observer.observe(parent);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    if (typeof document === 'undefined') return;
    const onVisibility = () => setVisible(!document.hidden);
    document.addEventListener('visibilitychange', onVisibility);
    return () => document.removeEventListener('visibilitychange', onVisibility);
  }, []);

  useEffect(() => {
    const el = video.current;
    if (!el) return;
    if (playing && inView && visible) void el.play().catch(() => undefined);
    else el.pause();
  }, [playing, inView, visible, url]);

  const placement = naturalSize
    ? resolveMotionPlacement({
        videoWidth: naturalSize.width,
        videoHeight: naturalSize.height,
        containerWidth: containerSize.width,
        containerHeight: containerSize.height,
        layout,
        focalPoint,
      })
    : null;

  const videoStyle: CSSProperties = placement?.preserveCenteredBox
    ? {
        width: 'auto',
        height: '100%',
        maxWidth: 'none',
        aspectRatio: String(placement.naturalAspect),
        left: '50%',
        right: 'auto',
        transform: 'translateX(-50%)',
        objectFit: placement.objectFit,
        objectPosition: placement.objectPosition,
        maskImage: 'linear-gradient(90deg, transparent 0%, #000 18%, #000 82%, transparent 100%)',
        WebkitMaskImage: 'linear-gradient(90deg, transparent 0%, #000 18%, #000 82%, transparent 100%)',
      }
    : {
        objectFit: placement?.objectFit ?? 'cover',
        objectPosition: placement?.objectPosition ?? focalPoint ?? (layout === 'apple-hero' ? '50% 22%' : '50% 50%'),
      };

  const syncNaturalSize = (el: HTMLVideoElement) => {
    if (el.videoWidth > 0 && el.videoHeight > 0) {
      setNaturalSize((prev) =>
        prev && prev.width === el.videoWidth && prev.height === el.videoHeight
          ? prev
          : { width: el.videoWidth, height: el.videoHeight },
      );
      onNaturalAspect?.(el.videoWidth / el.videoHeight);
    }
  };

  return (
    <video
      ref={video}
      className={className}
      style={videoStyle}
      data-ready={ready || undefined}
      muted
      loop
      playsInline
      // Not just play(): setting a source (hls.attachMedia, after this) restarts the load, and
      // autoplay would start the clip again even after it was paused out of view.
      autoPlay={playing && inView}
      disablePictureInPicture
      aria-hidden="true"
      onLoadedMetadata={(e) => syncNaturalSize(e.currentTarget)}
      onResize={(e) => syncNaturalSize(e.currentTarget)}
      onPlaying={(e) => {
        syncNaturalSize(e.currentTarget);
        setReady(true);
      }}
    />
  );
}
