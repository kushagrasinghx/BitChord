import { Headphones } from 'lucide-react';
import { useEffect, useId, useRef, useState, type CSSProperties } from 'react';
import { useUpgrades } from '@/addons/upgrade';
import { getCachedExclusiveCapabilities, useDesktopSettings, useExclusiveCapabilities } from '@/desktop';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { isLosslessCodec, narrowsBits } from './audioPipeline';
import { qualityOf } from './quality';

/** The phone's lossless wave (ic_lossless.xml, traced from Apple Music's glyph), at its own 15×8 size. */
const WAVE =
  'M34.91,0.02 L35.64,0.00 L36.64,0.08 L37.74,0.28 L39.04,0.69 L40.34,1.30 L41.75,2.18 L42.90,3.12 L44.25,4.46 L45.37,5.82 L47.37,8.92 L48.16,10.32 L49.47,13.02 L50.67,15.82 L51.97,19.22 L53.27,22.93 L56.51,32.83 L58.03,37.23 L59.63,41.33 L60.93,44.03 L62.02,45.83 L62.63,46.63 L63.05,47.10 L63.55,47.57 L64.05,47.95 L64.65,48.27 L65.25,48.47 L65.85,48.53 L66.45,48.48 L67.35,48.18 L68.35,47.56 L69.15,46.86 L69.86,46.10 L69.96,46.15 L71.22,48.13 L72.32,49.63 L72.29,49.73 L71.36,50.68 L70.26,51.57 L69.45,52.07 L68.25,52.66 L67.35,52.96 L66.45,53.18 L65.05,53.34 L64.15,53.35 L63.05,53.26 L61.75,52.98 L60.85,52.67 L59.75,52.16 L58.75,51.56 L57.55,50.65 L56.66,49.83 L55.71,48.83 L54.81,47.73 L54.01,46.63 L52.62,44.43 L51.54,42.43 L50.42,40.13 L49.22,37.33 L48.02,34.23 L46.92,31.13 L43.07,19.32 L41.58,15.02 L40.08,11.32 L39.37,9.82 L38.47,8.22 L37.46,6.82 L36.54,5.89 L35.64,5.29 L34.74,4.98 L34.24,4.94 L33.64,4.98 L33.14,5.09 L32.64,5.28 L31.64,5.88 L31.04,6.37 L30.14,7.28 L30.04,7.25 L28.98,5.52 L27.71,3.82 L27.67,3.72 L27.83,3.52 L28.44,2.89 L29.14,2.29 L29.94,1.70 L30.94,1.11 L31.84,0.69 L32.74,0.38 L34.04,0.10 Z M54.04,0.02 L54.85,0.00 L55.85,0.08 L57.05,0.31 L58.45,0.78 L59.15,1.10 L60.05,1.60 L61.55,2.69 L62.76,3.82 L64.17,5.42 L65.48,7.22 L66.59,9.02 L67.89,11.42 L68.88,13.52 L70.19,16.62 L71.18,19.22 L72.48,22.93 L75.56,32.47 L75.69,32.23 L76.27,29.53 L76.77,26.73 L77.32,23.13 L77.64,22.03 L77.93,21.62 L78.26,21.41 L78.66,21.31 L79.16,21.29 L79.66,21.38 L79.96,21.50 L80.39,21.82 L80.68,22.23 L80.84,22.83 L80.80,23.53 L80.09,27.93 L78.89,33.93 L78.18,36.93 L77.71,38.63 L78.33,40.23 L79.12,42.03 L79.93,43.63 L80.63,44.83 L81.44,46.03 L82.26,46.99 L82.96,47.65 L83.86,48.25 L84.76,48.56 L85.46,48.60 L86.26,48.47 L86.96,48.15 L87.66,47.67 L88.46,46.89 L89.09,46.13 L89.89,44.93 L90.87,43.13 L91.90,40.83 L92.90,38.13 L93.79,35.33 L94.59,32.43 L95.40,29.03 L96.01,26.03 L96.52,22.73 L96.63,22.33 L96.86,21.92 L97.17,21.62 L97.56,21.40 L98.07,21.29 L98.47,21.30 L99.07,21.47 L99.45,21.72 L99.79,22.13 L99.99,22.63 L100.00,23.33 L99.11,28.73 L98.50,32.03 L97.80,35.23 L97.29,37.23 L96.69,39.33 L96.00,41.43 L95.39,43.03 L94.59,44.83 L93.98,46.03 L93.10,47.53 L92.18,48.83 L91.42,49.73 L90.26,50.87 L89.36,51.57 L88.26,52.24 L87.36,52.66 L86.46,52.97 L85.16,53.25 L84.06,53.35 L83.16,53.35 L82.06,53.25 L80.66,52.95 L79.76,52.66 L78.86,52.26 L77.96,51.76 L76.96,51.06 L75.89,50.13 L75.01,49.23 L74.33,48.43 L73.44,47.23 L72.23,45.33 L71.03,43.13 L69.72,40.43 L68.52,37.63 L67.43,34.83 L66.22,31.43 L62.49,20.02 L60.98,15.62 L59.98,13.02 L59.29,11.42 L58.47,9.72 L57.67,8.32 L56.67,6.92 L55.65,5.88 L54.75,5.29 L54.25,5.09 L53.75,4.98 L52.85,4.98 L52.35,5.09 L51.65,5.37 L50.65,6.00 L49.35,7.26 L49.25,7.27 L48.08,5.42 L46.84,3.72 L47.65,2.87 L48.45,2.18 L49.25,1.61 L50.15,1.09 L51.25,0.60 L52.25,0.29 L53.25,0.09 Z M15.00,0.12 L16.64,0.03 L17.54,0.09 L18.24,0.20 L19.04,0.38 L19.94,0.68 L21.44,1.40 L22.64,2.19 L24.14,3.48 L25.47,4.92 L26.76,6.62 L27.98,8.52 L29.19,10.72 L30.26,12.92 L31.67,16.22 L32.67,18.82 L33.78,21.92 L37.41,33.13 L39.01,37.83 L40.21,40.93 L40.92,42.53 L41.63,43.93 L42.72,45.73 L43.70,46.93 L44.25,47.45 L44.95,47.96 L45.35,48.16 L45.95,48.37 L46.45,48.46 L47.05,48.46 L47.65,48.35 L48.15,48.16 L48.85,47.78 L49.45,47.33 L50.75,46.10 L51.91,47.93 L53.17,49.63 L52.45,50.44 L51.25,51.45 L50.65,51.86 L49.55,52.46 L48.55,52.85 L47.75,53.08 L46.75,53.26 L45.55,53.36 L44.75,53.34 L43.45,53.18 L42.55,52.97 L41.65,52.66 L40.74,52.26 L39.84,51.75 L39.14,51.27 L38.24,50.56 L37.36,49.73 L36.42,48.73 L35.01,46.93 L33.41,44.43 L32.12,42.03 L30.82,39.23 L29.71,36.53 L28.41,33.03 L26.92,28.63 L24.44,20.90 L24.34,21.07 L24.20,21.62 L23.62,24.43 L23.01,27.93 L22.67,30.53 L22.45,31.23 L22.15,31.63 L21.84,31.87 L21.34,32.06 L21.04,32.09 L20.54,32.06 L20.04,31.88 L19.74,31.68 L19.41,31.33 L19.20,30.83 L19.15,30.33 L19.80,26.03 L20.41,22.73 L21.10,19.42 L22.29,14.72 L20.87,11.22 L20.15,9.72 L19.37,8.32 L18.46,7.02 L17.84,6.32 L17.14,5.70 L16.24,5.19 L15.54,4.98 L14.44,4.98 L13.64,5.18 L12.93,5.50 L11.93,6.20 L11.29,6.82 L10.52,7.72 L9.70,8.92 L8.70,10.72 L7.72,12.92 L6.90,15.12 L6.02,17.92 L5.30,20.62 L4.60,23.73 L3.99,27.03 L3.48,30.63 L3.37,31.03 L3.16,31.43 L2.83,31.76 L2.53,31.94 L2.13,32.07 L1.53,32.08 L1.03,31.96 L0.63,31.73 L0.32,31.43 L0.09,31.03 L0.00,30.73 L0.00,30.03 L0.89,24.33 L1.70,20.12 L2.41,17.12 L3.32,13.92 L4.11,11.62 L5.19,9.02 L6.10,7.22 L7.22,5.42 L8.20,4.12 L9.56,2.72 L10.83,1.71 L12.03,1.01 L13.34,0.48 L14.04,0.29 Z';

/** Centerline paths of the 3 interlocking Apple lossless arches, clipped to WAVE while upgrading. */
const LOSSLESS_ARCHES = [
  {
    key: 'left',
    d: 'M1.7,30.5 C4.5,13.5 9.5,2.5 15.5,2.5 C22.5,2.5 28.5,20.0 33.5,34.5 C37.8,46.0 41.8,50.9 46.0,50.9 C48.8,50.9 50.5,49.4 51.8,48.2',
    delay: '0ms',
    resolveDelay: '0ms',
  },
  {
    key: 'mid',
    d: 'M28.9,5.5 C31.2,3.4 33.0,2.5 35.0,2.5 C41.8,2.5 47.2,21.0 52.0,35.5 C56.2,46.5 60.5,50.9 65.3,50.9 C68.0,50.9 69.8,49.5 71.0,48.2',
    delay: '-1360ms',
    resolveDelay: '75ms',
  },
  {
    key: 'right',
    d: 'M48.1,5.5 C50.4,3.4 52.2,2.5 54.2,2.5 C61.2,2.5 66.8,21.5 71.8,36.0 C76.0,46.8 80.2,50.9 84.9,50.9 C92.0,50.9 95.8,38.0 98.3,23.0',
    delay: '-1120ms',
    resolveDelay: '150ms',
  },
] as const;

const SETTLE_DURATION_MS = 800;

type WavePhase = 'idle' | 'upgrading' | 'settling';

export function LosslessWave({
  className = '',
  animated = false,
  trackKey,
}: {
  className?: string;
  animated?: boolean;
  trackKey?: string | null;
}) {
  const clipId = useId();
  const [phase, setPhase] = useState<WavePhase>(() => (animated ? 'upgrading' : 'idle'));
  const prevRef = useRef<{ animated: boolean; trackKey: string | null | undefined }>({ animated, trackKey });

  useEffect(() => {
    const prev = prevRef.current;
    prevRef.current = { animated, trackKey };

    if (animated) {
      setPhase('upgrading');
      return;
    }

    // Only play the resolve-and-lock finale when the same track finishes upgrading.
    if (prev.animated && prev.trackKey === trackKey) {
      setPhase('settling');
      const timer = window.setTimeout(() => setPhase('idle'), SETTLE_DURATION_MS);
      return () => window.clearTimeout(timer);
    }

    setPhase('idle');
  }, [animated, trackKey]);

  return (
    <svg viewBox="0 0 100 53.36" width={15} height={8} aria-hidden="true" className={`overflow-visible ${className}`}>
      {phase === 'upgrading' && (
        <>
          <defs>
            <clipPath id={clipId}>
              <path d={WAVE} />
            </clipPath>
          </defs>
          <g clipPath={`url(#${clipId})`}>
            {LOSSLESS_ARCHES.map((arch) => (
              <path
                key={arch.key}
                d={arch.d}
                fill="none"
                stroke="currentColor"
                strokeWidth={8.5}
                strokeLinecap="round"
                pathLength={1}
                strokeDasharray="0.96 1.04"
                className="animate-lossless-wave motion-reduce:animate-none"
                style={{ animationDelay: arch.delay }}
              />
            ))}
          </g>
        </>
      )}
      {phase === 'settling' && (
        <>
          <defs>
            <clipPath id={clipId}>
              <path d={WAVE} />
            </clipPath>
          </defs>
          <g
            className="animate-lossless-bloom motion-reduce:animate-none"
            style={{ transformBox: 'fill-box', transformOrigin: 'center' }}
          >
            <g clipPath={`url(#${clipId})`}>
              {LOSSLESS_ARCHES.map((arch) => (
                <path
                  key={arch.key}
                  d={arch.d}
                  fill="none"
                  stroke="currentColor"
                  strokeWidth={8.5}
                  strokeLinecap="round"
                  pathLength={1}
                  strokeDasharray={1}
                  className="animate-lossless-resolve motion-reduce:animate-none"
                  style={{ animationDelay: arch.resolveDelay }}
                />
              ))}
            </g>
            <path fill="currentColor" d={WAVE} data-seal="true" className="animate-lossless-seal motion-reduce:animate-none" />
          </g>
        </>
      )}
      {phase === 'idle' && <path fill="currentColor" d={WAVE} data-solid="true" />}
    </svg>
  );
}

/** The phone's Dolby Atmos double-D glyph (ic_dolby_atmos.xml), at its own 13x9 size. */
const DOLBY_D =
  'M12.882,9.987 L25.264,9.987 C38.156,9.987 48.932,22.857 48.932,38.151 C48.935,53.883 38.156,66.612 25.264,66.612 L12.882,66.612 L12.882,9.987 z M83.688,9.987 L96.17,9.987 L96.17,66.612 L83.688,66.612 C70.79,66.612 60.017,53.883 60.017,38.151 C60.017,22.857 70.79,9.987 83.688,9.987 z';

export function DolbyMark({ className }: { className?: string }) {
  return (
    <svg viewBox="12.882 9.987 83.288 56.625" width={13} height={9} aria-hidden="true" className={className}>
      <path fill="currentColor" d={DOLBY_D} />
    </svg>
  );
}

const BITPERFECT_PATH = 'M1.5 6H4.2L6.3 1.7L9.5 10.3L12.7 1.7L14.8 6H18.5';
const BITPERFECT_SETTLE_MS = 1700;

/** Track the last videoId that already played the Bit-Perfect entry draw so miniplayer <-> fullscreen swaps stay steady. */
let animatedBitPerfectKey: string | null = null;

type BitPerfectPhase = 'idle' | 'upgrading' | 'settling';

/** Monochrome direct bit-exact waveform glyph for active or upgrading Bit-Perfect output. */
export function BitPerfectMark({
  className = '',
  animated = false,
  animateOnEnter = false,
  trackKey,
}: {
  className?: string;
  animated?: boolean;
  animateOnEnter?: boolean;
  trackKey?: string | null;
}) {
  const [phase, setPhase] = useState<BitPerfectPhase>(() => {
    if (animated) return 'upgrading';
    if (animateOnEnter) return 'settling';
    return 'idle';
  });
  const prevRef = useRef<{ animated: boolean; animateOnEnter: boolean; trackKey: string | null | undefined }>({
    animated,
    animateOnEnter,
    trackKey,
  });

  useEffect(() => {
    const prev = prevRef.current;
    prevRef.current = { animated, animateOnEnter, trackKey };

    if (animated) {
      setPhase('upgrading');
      return;
    }

    if (animateOnEnter || (prev.animated && prev.trackKey === trackKey)) {
      setPhase('settling');
      const timer = window.setTimeout(() => setPhase('idle'), BITPERFECT_SETTLE_MS);
      return () => window.clearTimeout(timer);
    }

    if (prev.trackKey !== trackKey) {
      setPhase('idle');
    }
  }, [animated, animateOnEnter, trackKey]);

  return (
    <svg viewBox="0 0 20 12" width={17} height={11} fill="none" aria-hidden="true" className={`overflow-visible ${className}`}>
      {phase === 'upgrading' && (
        <path
          d={BITPERFECT_PATH}
          stroke="currentColor"
          strokeWidth={1.75}
          strokeLinecap="round"
          strokeLinejoin="round"
          pathLength={1}
          strokeDasharray="0.72 1.28"
          className="animate-bitperfect-wave motion-reduce:animate-none"
        />
      )}
      {phase === 'settling' && (
        <g
          className="animate-bitperfect-bloom motion-reduce:animate-none"
          style={{ transformBox: 'fill-box', transformOrigin: 'center' }}
        >
          <path
            d={BITPERFECT_PATH}
            stroke="currentColor"
            strokeWidth={1.75}
            strokeLinecap="round"
            strokeLinejoin="round"
            pathLength={1}
            strokeDasharray={1}
            className="animate-bitperfect-resolve motion-reduce:animate-none"
          />
        </g>
      )}
      {phase === 'idle' && (
        <path
          d={BITPERFECT_PATH}
          data-solid="true"
          stroke="currentColor"
          strokeWidth={1.75}
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      )}
    </svg>
  );
}

/** The white band crossing a confirmed badge's word (the phone's ShimmerText). */
const shine: CSSProperties = {
  backgroundImage:
    'linear-gradient(90deg, rgb(255 255 255 / 0.55) 0%, rgb(255 255 255 / 0.55) 40%, rgb(255 255 255) 50%, rgb(255 255 255 / 0.55) 60%, rgb(255 255 255 / 0.55) 100%)',
  backgroundSize: '200% 100%',
  backgroundClip: 'text',
  WebkitBackgroundClip: 'text',
  color: 'transparent',
};

const LABELS = {
  upgrading: 'Upgrading quality',
  dolby: 'Dolby Atmos',
  'hi-res': 'Hi-Res Lossless',
  lossless: 'Lossless',
  high: 'High quality',
} as const;

/**
 * The quality badge: full label under the full-screen seek bar, or a compact
 * icon indicator inside the miniplayer (`compact`).
 */
export function QualityBadge({ className = '', compact = false }: { className?: string; compact?: boolean }) {
  const stream = usePlayer((s) => s.nowPlaying?.stream ?? null);
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? null);
  const mixing = usePlayer((s) => s.mixing);
  const exclusive = usePlayer((s) => s.exclusiveState);
  // A lossy stream through exclusive output is pass-through, not bit-perfect (the pipeline dialog says so too).
  const bitPerfect =
    !mixing && !!exclusive?.active && isLosslessCodec(stream?.codec, stream?.bitDepth) && !narrowsBits(exclusive);
  const desktopSettings = useDesktopSettings();
  const exclusiveCaps = useExclusiveCapabilities();
  const bitPerfectPreferred = Boolean(desktopSettings.data?.bitPerfectAudio) && (exclusiveCaps.data?.supported ?? true);
  const upgrading = useUpgrades((s) => !!videoId && s.upgrading.includes(videoId));
  const quality = mixing ? null : qualityOf(stream, upgrading);
  const upgradingToBitPerfect = !bitPerfect && quality === 'upgrading' && bitPerfectPreferred;

  const [animateBitPerfectEntry, setAnimateBitPerfectEntry] = useState(() => {
    if (!bitPerfect || !videoId) return false;
    if (animatedBitPerfectKey === videoId) return false;
    animatedBitPerfectKey = videoId;
    return true;
  });
  const prevBitPerfectRef = useRef(bitPerfect);

  useEffect(() => {
    const prevBp = prevBitPerfectRef.current;
    prevBitPerfectRef.current = bitPerfect;
    if (!bitPerfect) {
      if (animatedBitPerfectKey === videoId) animatedBitPerfectKey = null;
      setAnimateBitPerfectEntry(false);
      return;
    }
    if ((!prevBp || animatedBitPerfectKey !== videoId) && videoId) {
      animatedBitPerfectKey = videoId;
      setAnimateBitPerfectEntry(true);
    }
  }, [bitPerfect, videoId]);

  if (!quality && !bitPerfect) return null;
  const confirmed = bitPerfect || quality === 'dolby' || quality === 'hi-res' || quality === 'lossless';
  const upgradingWave = !bitPerfect && quality === 'upgrading';
  const label = bitPerfect ? 'Bit-Perfect' : upgradingToBitPerfect ? 'Upgrading To Bit-Perfect' : LABELS[quality!];

  const iconClass = compact
    ? confirmed || upgradingWave
      ? 'text-primary/75'
      : 'text-secondary'
    : confirmed || upgradingWave
      ? 'text-white/75'
      : 'text-white/45';

  const glyph =
    bitPerfect || upgradingToBitPerfect ? (
      <BitPerfectMark
        className={iconClass}
        animated={upgradingToBitPerfect}
        animateOnEnter={bitPerfect && animateBitPerfectEntry}
        trackKey={videoId}
      />
    ) : quality === 'dolby' ? (
      <DolbyMark className={`animate-enter motion-reduce:animate-none ${iconClass}`} />
    ) : quality === 'high' ? (
      <Headphones size={12} strokeWidth={2.4} className={`animate-enter motion-reduce:animate-none ${iconClass}`} aria-hidden="true" />
    ) : (
      <LosslessWave className={iconClass} animated={upgradingWave} trackKey={videoId} />
    );

  const openPipeline = (e: React.MouseEvent<HTMLButtonElement>) => {
    e.stopPropagation();
    useUi.getState().setAudioPipelineOpen(true);
  };

  const pipelineTitle = bitPerfect
    ? `Bit-Perfect · ${getCachedExclusiveCapabilities().backendLabel}${exclusive?.deviceName ? ` (${exclusive.deviceName})` : ''} — Audio Pipeline`
    : `${label} — Audio Pipeline`;

  if (compact) {
    return (
      <button
        type="button"
        onClick={openPipeline}
        className={`pointer-events-auto inline-flex shrink-0 animate-enter motion-reduce:animate-none cursor-pointer items-center rounded-xs transition-opacity hover:opacity-80 focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-white/40 active:scale-95 ${className}`}
        title={pipelineTitle}
        aria-label={pipelineTitle}
        aria-haspopup="dialog"
      >
        {glyph}
      </button>
    );
  }

  return (
    <button
      type="button"
      onClick={openPipeline}
      className={`pointer-events-auto inline-flex animate-enter motion-reduce:animate-none cursor-pointer items-center gap-1 rounded-xs whitespace-nowrap transition-opacity hover:opacity-80 focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-white/40 active:scale-[0.98] ${className}`}
      title={pipelineTitle}
      aria-label={pipelineTitle}
      aria-haspopup="dialog"
    >
      {glyph}
      <span key={bitPerfect ? 'bit-perfect' : upgradingToBitPerfect ? 'upgrading-bit-perfect' : quality} className="inline-block animate-morph motion-reduce:animate-none">
        {confirmed ? (
          <span className="animate-badge-shine" style={shine}>
            {label}
          </span>
        ) : (
          <span className={upgradingWave ? 'text-white/55 animate-badge-pulse' : 'text-white/45'}>{label}</span>
        )}
      </span>
    </button>
  );
}
