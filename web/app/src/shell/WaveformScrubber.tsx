import { useEffect, useRef, useState, useCallback } from 'react';
import { getAudio, getMixBeat, getPlayhead, usePlayer } from '@/state/player';
import { clock, stepPulse } from './useScrubber';

/**
 * Deterministic hash based on track videoId or title,
 * matching ThinSlider.kt's trackSeed algorithm.
 */
function trackSeedOf(id: string | null | undefined): number {
  if (!id) return 1042;
  let hash = 0;
  for (let i = 0; i < id.length; i++) {
    hash = (hash * 31 + id.charCodeAt(i)) | 0;
  }
  return hash === 0 ? 1042 : Math.abs(hash);
}

/**
 * Namida / SoundCloud vertical audio waveform spectrum bars scrubber,
 * matching ThinSlider.kt from the Hemu mobile app.
 */
export function WaveformScrubber({ className = '' }: { className?: string }) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const containerRef = useRef<HTMLDivElement | null>(null);
  const elapsedRef = useRef<HTMLSpanElement | null>(null);
  const remainingRef = useRef<HTMLSpanElement | null>(null);
  const mixLabelRef = useRef<HTMLSpanElement | null>(null);

  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const status = usePlayer((s) => s.status);
  const deck = usePlayer((s) => s.deck);
  const mixing = usePlayer((s) => s.mixing);
  const seek = usePlayer((s) => s.seek);

  const [dragging, setDragging] = useState<number | null>(null);
  const [hoverFraction, setHoverFraction] = useState<number | null>(null);
  const pulseRef = useRef({ cover: 0, depth: 0, phase: 0, locked: false, last: performance.now() });

  const seed = trackSeedOf(nowPlaying?.videoId ?? nowPlaying?.title);

  // Compute progress fraction from pointer event
  const fractionFromEvent = useCallback((event: React.PointerEvent<HTMLElement>) => {
    const rect = event.currentTarget.getBoundingClientRect();
    if (rect.width <= 0) return 0;
    return Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width));
  }, []);

  const handlers = {
    onPointerDown: (e: React.PointerEvent<HTMLElement>) => {
      if (!getAudio()) return;
      e.currentTarget.setPointerCapture(e.pointerId);
      setDragging(fractionFromEvent(e));
    },
    onPointerMove: (e: React.PointerEvent<HTMLElement>) => {
      const frac = fractionFromEvent(e);
      setHoverFraction(frac);
      if (dragging !== null) setDragging(frac);
    },
    onPointerLeave: () => setHoverFraction(null),
    onPointerUp: (e: React.PointerEvent<HTMLElement>) => {
      if (dragging === null) return;
      const audio = getAudio();
      const frac = fractionFromEvent(e);
      if (audio && Number.isFinite(audio.duration)) {
        seek(frac * audio.duration);
      }
      setDragging(null);
    },
    onPointerCancel: () => {
      setDragging(null);
      setHoverFraction(null);
    },
  };

  useEffect(() => {
    const canvas = canvasRef.current;
    const container = containerRef.current;
    if (!canvas || !container) return;

    let frame = 0;
    const dpr = window.devicePixelRatio || 1;

    const resize = () => {
      const rect = container.getBoundingClientRect();
      const w = Math.floor(rect.width);
      const h = Math.floor(rect.height || 42);
      if (canvas.width !== w * dpr || canvas.height !== h * dpr) {
        canvas.width = w * dpr;
        canvas.height = h * dpr;
      }
    };
    resize();
    const ro = new ResizeObserver(resize);
    ro.observe(container);

    const draw = () => {
      const audio = getAudio();
      const ctx = canvas.getContext('2d');
      if (!ctx) return;

      const rect = container.getBoundingClientRect();
      const width = rect.width;
      const height = rect.height || 42;

      ctx.save();
      ctx.scale(dpr, dpr);
      ctx.clearRect(0, 0, width, height);

      const duration = audio?.duration ?? 0;
      const head = getPlayhead();
      const paused = head?.paused ?? audio?.paused ?? true;
      const time =
        dragging !== null && Number.isFinite(duration)
          ? dragging * duration
          : (head?.sec ?? audio?.currentTime ?? 0);

      const baseProgress = Math.min(1, Math.max(0, duration > 0 ? time / duration : 0));
      const beat = dragging === null ? getMixBeat() : null;
      const mix = stepPulse(pulseRef.current, performance.now(), beat, paused);
      const currentProgress = baseProgress + (1 - baseProgress) * mix.cover;

      // Update text timestamps
      if (elapsedRef.current) elapsedRef.current.textContent = clock(time);
      if (remainingRef.current) remainingRef.current.textContent = `-${clock(Math.max(0, (duration || 0) - time))}`;
      if (mixLabelRef.current) {
        mixLabelRef.current.style.opacity = mix.active ? String(mix.cover * (0.35 + 0.65 * mix.alpha)) : '0';
      }

      // Discrete spectrum bars matching ThinSlider.kt
      const barWidth = 3;
      const barGap = 2;
      const stride = barWidth + barGap;
      const count = Math.max(1, Math.floor(width / stride));
      const startX = (width - (count * stride - barGap)) / 2;
      const maxWaveHeight = Math.max(28, height - 6);
      const minWaveHeight = 6;
      const s = seed;

      const filledX = currentProgress * width;

      for (let i = 0; i < count; i++) {
        const bx = startX + i * stride + barWidth / 2;

        // LCG hash for discrete bar amplitude
        const hVal = ((i * 2654435761) ^ (s * 3432918353)) | 0;
        const pseudoRand = (hVal & 0xffff) / 65535;
        let amp = 0.28 + 0.3 * pseudoRand;

        if (i % 6 === 0 || i % 8 === 2) {
          amp = Math.min(1.0, amp + 0.36 + 0.12 * (((hVal >>> 16) & 0xff) / 255));
        } else if (i % 7 === 3) {
          amp = Math.max(0.18, amp - 0.18);
        }

        const c1 = Math.floor(count * 0.35);
        const c2 = Math.floor(count * 0.7);
        if (i >= c1 - 8 && i <= c1 + 10) {
          amp = Math.min(1.0, amp * 1.3);
        } else if (i >= c2 - 8 && i <= c2 + 12) {
          amp = Math.min(1.0, amp * 1.35);
        }

        const rawAmp = Math.max(0.18, Math.min(1.0, amp));
        const isDraggingThis = dragging !== null;
        const dragBoost = isDraggingThis ? 1.08 : 1.0;
        const barH = Math.min(height, minWaveHeight + (maxWaveHeight - minWaveHeight) * rawAmp * dragBoost);
        const barY = (height - barH) / 2;

        const isPlayed = bx <= filledX;

        if (isPlayed) {
          const alpha = mix.active ? 0.85 * mix.alpha : 0.95;
          ctx.fillStyle = `rgba(255, 255, 255, ${alpha})`;
        } else {
          ctx.fillStyle = 'rgba(255, 255, 255, 0.22)';
        }

        // Draw rounded discrete bar
        if (typeof ctx.roundRect === 'function') {
          ctx.beginPath();
          ctx.roundRect(startX + i * stride, barY, barWidth, barH, 2);
          ctx.fill();
        } else {
          ctx.fillRect(startX + i * stride, barY, barWidth, barH);
        }
      }

      ctx.restore();

      if (!paused || dragging !== null || mix.active || beat) {
        frame = requestAnimationFrame(draw);
      }
    };

    draw();

    const audio = getAudio();
    const onSeeked = () => draw();
    audio?.addEventListener('seeked', onSeeked);

    return () => {
      cancelAnimationFrame(frame);
      ro.disconnect();
      audio?.removeEventListener('seeked', onSeeked);
    };
  }, [status, deck, dragging, mixing, seed]);

  return (
    <div className={`mt-3.5 select-none ${className}`}>
      <div
        ref={containerRef}
        className="relative h-11 w-full cursor-pointer touch-none flex items-center justify-center group"
        {...handlers}
      >
        <canvas
          ref={canvasRef}
          className="w-full h-full block"
          style={{ width: '100%', height: '100%' }}
        />
      </div>
      <div className="relative mt-1 flex justify-between type-[500_11px/14px] tabular-nums text-tertiary">
        <span ref={elapsedRef}>0:00</span>
        <span
          ref={mixLabelRef}
          className="pointer-events-none absolute inset-x-0 text-center text-secondary opacity-0 transition-opacity"
          aria-hidden="true"
        >
          Mixing
        </span>
        <span ref={remainingRef}>-0:00</span>
      </div>
    </div>
  );
}
