import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import type { Track } from '@/data/music/types';
import { artworkAtPixels } from '@/lib/artwork';
import { useParty } from '@/party/listenTogether';
import {
  analyzer,
  buildMixTransitionView,
  cachedWavePalette,
  DEFAULT_WAVE_PALETTE,
  loadMixWaveform,
  loadWavePalette,
  MIX_BOX_END,
  MIX_BOX_START,
  type MixDeckView,
  type MixTransitionView,
  type WavePalette,
} from '@/playback/automix';
import { getMixProgress, usePlayer } from '@/state/player';
import { toast } from '@/state/toast';
import { useUi } from '@/state/ui';

const DECK_AREA_HEIGHT = 288;
const DECK_HEIGHT = 110;
const DECK_TOP = 16;
const DECK_BOTTOM_INSET = 34;
const FRAME_COLOR = '#3A9BDC';
const FADER_COLOR = '#F2C230';
const SILENT_ALPHA = 0.32;
const SKELETON_SWEEP_MS = 1400;
const PREVIEW_WAIT_MS = 2500;

function formatDeckDuration(durationSec: number): string {
  if (!Number.isFinite(durationSec) || durationSec <= 0) return '';
  const total = Math.floor(durationSec);
  const min = Math.floor(total / 60);
  const sec = total % 60;
  return `${String(min).padStart(2, '0')}:${String(sec).padStart(2, '0')}`;
}

function sampleCurve(curve: readonly number[], at: number): number {
  if (curve.length === 0) return 1;
  const pos = at * (curve.length - 1);
  const idx = Math.max(0, Math.min(curve.length - 1, Math.floor(pos)));
  const next = Math.min(curve.length - 1, idx + 1);
  return curve[idx]! + (curve[next]! - curve[idx]!) * (pos - idx);
}

function withAlpha(color: string, alpha: number): string {
  if (color.startsWith('rgb(')) {
    return color.replace('rgb(', 'rgba(').replace(')', `, ${alpha.toFixed(3)})`);
  }
  if (color.startsWith('#') && color.length === 7) {
    const r = parseInt(color.slice(1, 3), 16);
    const g = parseInt(color.slice(3, 5), 16);
    const b = parseInt(color.slice(5, 7), 16);
    return `rgba(${r}, ${g}, ${b}, ${alpha.toFixed(3)})`;
  }
  return color;
}

function skeletonGradient(ctx: CanvasRenderingContext2D, width: number, sweep: number): CanvasGradient {
  const band = width * 0.5;
  const startX = -band + sweep * (width + band * 2);
  const grad = ctx.createLinearGradient(startX, 0, startX + band, 0);
  grad.addColorStop(0, 'rgba(255, 255, 255, 0.08)');
  grad.addColorStop(0.5, 'rgba(255, 255, 255, 0.18)');
  grad.addColorStop(1, 'rgba(255, 255, 255, 0.08)');
  return grad;
}

function drawRoundedRect(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number, r: number) {
  const rad = Math.min(r, w / 2, h / 2);
  ctx.beginPath();
  ctx.moveTo(x + rad, y);
  ctx.lineTo(x + w - rad, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + rad);
  ctx.lineTo(x + w, y + h - rad);
  ctx.quadraticCurveTo(x + w, y + h, x + w - rad, y + h);
  ctx.lineTo(x + rad, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - rad);
  ctx.lineTo(x, y + rad);
  ctx.quadraticCurveTo(x, y, x + rad, y);
  ctx.closePath();
  ctx.fill();
}

function drawDeck(
  ctx: CanvasRenderingContext2D,
  width: number,
  view: MixTransitionView,
  outgoing: boolean,
  top: number,
  height: number,
  palette: WavePalette,
  sweep: number,
) {
  const deck = outgoing ? view.outgoing : view.incoming;
  const boxLeft = width * MIX_BOX_START;
  const boxRight = width * MIX_BOX_END;
  const boxWidth = boxRight - boxLeft;
  const centre = top + height / 2;
  const floor = top + height;
  const half = (height / 2) * 0.86;
  const fader = outgoing ? view.fadeOut : view.fadeIn;

  // Beat grid lines clipped inside the transition frame.
  ctx.save();
  ctx.beginPath();
  ctx.rect(boxLeft, top, boxWidth, height);
  ctx.clip();
  ctx.lineWidth = 1;
  view.beatMarks.forEach((mark, idx) => {
    const x = boxLeft + boxWidth * mark;
    ctx.strokeStyle = idx % 4 === 0 ? 'rgba(255, 255, 255, 0.14)' : 'rgba(255, 255, 255, 0.06)';
    ctx.beginPath();
    ctx.moveTo(x, top);
    ctx.lineTo(x, floor);
    ctx.stroke();
  });
  ctx.restore();

  const bins = deck.low.length;
  const [blendStart, blendEnd] = outgoing ? [view.outStart, view.outEnd] : [view.inStart, view.inEnd];
  const blendSpan = Math.max(0.5, blendEnd - blendStart);
  const context = blendSpan * 0.24;
  const shownStart = blendStart - context;
  const pxPerSecond = width / (blendSpan + 2 * context);

  if (bins > 0 && deck.waveEnd > deck.waveStart) {
    const secondsPerBin = (deck.waveEnd - deck.waveStart) / bins;
    const column = secondsPerBin * pxPerSecond;
    const colWidth = column + 0.6;
    const swap = view.bassSwapAt;
    for (let bin = 0; bin < bins; bin++) {
      const x = (deck.waveStart + bin * secondsPerBin - shownStart) * pxPerSecond;
      if (x + column < 0 || x > width) continue;
      const mid = x + column / 2;
      const inBlend = mid >= boxLeft && mid <= boxRight;
      const blend = Math.max(0, Math.min(1, (mid - boxLeft) / boxWidth));
      const silent = outgoing ? mid > boxRight : mid < boxLeft;
      const alpha = silent ? SILENT_ALPHA : inBlend ? 0.55 + 0.45 * sampleCurve(fader, blend) : 1;
      const lowsOn = swap < 0 || !inBlend ? true : outgoing ? blend < swap : blend >= swap;

      const lowExt = deck.low[bin]! * half;
      const midExt = deck.mid[bin]! * half;
      const highExt = deck.high[bin]! * half;
      if (lowsOn && lowExt > 0.3) {
        ctx.fillStyle = withAlpha(palette.low, alpha);
        ctx.fillRect(x, centre - lowExt, colWidth, lowExt * 2);
      }
      if (midExt > 0.3) {
        ctx.fillStyle = withAlpha(palette.mid, alpha);
        ctx.fillRect(x, centre - midExt, colWidth, midExt * 2);
      }
      if (highExt > 0.3) {
        ctx.fillStyle = withAlpha(palette.high, alpha);
        ctx.fillRect(x, centre - highExt, colWidth, highExt * 2);
      }
    }
  } else if (deck.analysing || deck.decoding) {
    ctx.fillStyle = skeletonGradient(ctx, width, sweep);
    const col = 2;
    const step = 4;
    let idx = 0;
    for (let x = 0; x < width; x += step, idx++) {
      const shape = 0.22 + 0.5 * Math.abs(Math.sin(idx * 0.37) * Math.cos(idx * 0.113));
      const extent = half * shape;
      drawRoundedRect(ctx, x, centre - extent, col, extent * 2, col / 2);
    }
  } else {
    ctx.strokeStyle = withAlpha(palette.mid, 0.35);
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(0, centre);
    ctx.lineTo(width, centre);
    ctx.stroke();
  }

  // Blue DJ deck frame around the blend region.
  ctx.strokeStyle = FRAME_COLOR;
  ctx.lineWidth = 2.5;
  ctx.lineJoin = 'round';
  ctx.beginPath();
  if (outgoing) {
    ctx.moveTo(boxLeft, top);
    ctx.lineTo(boxRight, top);
    ctx.lineTo(boxRight, floor);
  } else {
    ctx.moveTo(boxLeft, floor);
    ctx.lineTo(boxLeft, top);
    ctx.lineTo(boxRight, top);
  }
  ctx.stroke();

  // Golden fader curve along the frame.
  if (fader.length > 0) {
    ctx.strokeStyle = FADER_COLOR;
    ctx.lineWidth = 2.5;
    ctx.lineJoin = 'round';
    ctx.beginPath();
    fader.forEach((level, idx) => {
      const x = boxLeft + (boxWidth * idx) / Math.max(1, fader.length - 1);
      const y = floor - (floor - centre) * level;
      if (idx === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    });
    ctx.stroke();
  }
}

function DeckHeader({ deck }: { deck: MixDeckView }) {
  const unknown = !deck.title && deck.analysing;
  const art = deck.artworkUrl ? artworkAtPixels(deck.artworkUrl, 128) : null;
  const duration = formatDeckDuration(deck.durationSec);

  return (
    <div className="flex w-full items-center gap-3 px-3.5">
      {unknown ? (
        <div className="size-[46px] flex-none animate-pulse rounded-[6px] bg-white/10" />
      ) : art ? (
        <img
          src={art}
          alt=""
          referrerPolicy="no-referrer"
          className="size-[46px] flex-none rounded-[6px] bg-white/8 object-cover"
        />
      ) : (
        <div className="size-[46px] flex-none rounded-[6px] bg-white/8" />
      )}

      <div className="min-w-0 flex-1">
        {unknown ? (
          <>
            <div className="h-[15px] w-[62%] animate-pulse rounded-[4px] bg-white/12" />
            <div className="mt-1.5 h-3 w-[38%] animate-pulse rounded-[4px] bg-white/10" />
          </>
        ) : (
          <>
            <div className="truncate text-[16px] leading-[20px] font-semibold text-white">{deck.title}</div>
            <div className="mt-0.5 truncate text-[13px] leading-[17px] text-white/55">{deck.artist}</div>
          </>
        )}
      </div>

      {deck.analysing ? (
        <div className="flex flex-none flex-col items-end">
          <div className="h-[13px] w-12 animate-pulse rounded-[4px] bg-white/12" />
          <div className="mt-1.5 flex items-center gap-2">
            <div className="h-[15px] w-6 animate-pulse rounded-[4px] bg-white/10" />
            {duration && <span className="text-[13px] tabular-nums text-white/55">{duration}</span>}
          </div>
        </div>
      ) : (
        <div className="flex flex-none flex-col items-end">
          {deck.bpm > 0 && (
            <div className="text-[13px] leading-[17px] font-medium tabular-nums text-white">
              {Math.round(deck.bpm)} bpm
            </div>
          )}
          <div className="mt-1 flex items-center gap-2">
            {deck.camelot && (
              <span
                className="rounded-[4px] px-[5px] py-px text-[11px] leading-[14px] font-bold text-[#151515]"
                style={{ backgroundColor: deck.camelot.color }}
              >
                {deck.camelot.code}
              </span>
            )}
            {duration && <span className="text-[13px] leading-[17px] tabular-nums text-white/55">{duration}</span>}
          </div>
        </div>
      )}
    </div>
  );
}

function MixDecks({
  view,
  outPalette,
  inPalette,
}: {
  view: MixTransitionView;
  outPalette: WavePalette;
  inPalette: WavePalette;
}) {
  const hostRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const pending = view.outgoing.analysing || view.incoming.analysing;
  const animating =
    view.live ||
    view.outgoing.analysing ||
    view.incoming.analysing ||
    view.outgoing.decoding ||
    view.incoming.decoding;

  useEffect(() => {
    const host = hostRef.current;
    const canvas = canvasRef.current;
    if (!host || !canvas) return;
    let raf = 0;

    const paint = () => {
      const width = host.clientWidth;
      const height = DECK_AREA_HEIGHT;
      if (width <= 0) return;
      const dpr = Math.max(1, Math.min(window.devicePixelRatio || 1, 2));
      const targetW = Math.round(width * dpr);
      const targetH = Math.round(height * dpr);
      if (canvas.width !== targetW || canvas.height !== targetH) {
        canvas.width = targetW;
        canvas.height = targetH;
      }
      const ctx = canvas.getContext('2d');
      if (!ctx) return;

      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);

      const sweep = (performance.now() % SKELETON_SWEEP_MS) / SKELETON_SWEEP_MS;
      drawDeck(ctx, width, view, true, DECK_TOP, DECK_HEIGHT, outPalette, sweep);
      const bottomDeck = height - DECK_BOTTOM_INSET - DECK_HEIGHT;
      drawDeck(ctx, width, view, false, bottomDeck, DECK_HEIGHT, inPalette, sweep);

      if (view.live) {
        const p = getMixProgress();
        if (p !== null) {
          const x = width * (MIX_BOX_START + (MIX_BOX_END - MIX_BOX_START) * p);
          ctx.strokeStyle = 'rgba(255, 255, 255, 0.9)';
          ctx.lineWidth = 1.5;
          ctx.beginPath();
          ctx.moveTo(x, DECK_TOP - 6);
          ctx.lineTo(x, bottomDeck + DECK_HEIGHT + 6);
          ctx.stroke();
        }
      }
    };

    const tick = () => {
      paint();
      if (animating) raf = requestAnimationFrame(tick);
    };

    paint();
    if (animating) raf = requestAnimationFrame(tick);
    const observer = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(paint) : null;
    observer?.observe(host);
    return () => {
      cancelAnimationFrame(raf);
      observer?.disconnect();
    };
  }, [view, outPalette, inPalette, animating]);

  const bars = Math.max(1, Math.round(view.beats / 4));
  const chipLabel =
    view.beats <= 0
      ? `${Math.max(1, Math.round(view.outEnd - view.outStart))} sec`
      : bars === 1
        ? '1 Bar'
        : `${bars} Bars`;

  return (
    <div ref={hostRef} className="relative w-full" style={{ height: DECK_AREA_HEIGHT }}>
      <div
        className="pointer-events-none absolute top-0 rounded-[14px] bg-[#1E1E1E]/85"
        style={{
          left: `${MIX_BOX_START * 100}%`,
          width: `${(MIX_BOX_END - MIX_BOX_START) * 100}%`,
          height: DECK_AREA_HEIGHT - 20,
        }}
        aria-hidden="true"
      />
      <canvas ref={canvasRef} className="block size-full" />
      <div
        className="absolute bottom-0 -translate-x-1/2 rounded-[14px] bg-[#2A2A2A] px-3 py-1.5 text-[13px] leading-[17px] font-medium text-white"
        style={{ left: `${((MIX_BOX_START + MIX_BOX_END) / 2) * 100}%` }}
      >
        {pending ? <div className="h-[13px] w-11 animate-pulse rounded-[4px] bg-white/15" /> : chipLabel}
      </div>
    </div>
  );
}

function findNextTrack(queue: readonly { track: Track }[], index: number, repeat: 'off' | 'all' | 'one', nextKey: string | null): Track | null {
  if (nextKey) {
    const found = queue.find((e) => e.track.videoId === nextKey)?.track;
    if (found) return found;
  }
  if (index >= 0 && index + 1 < queue.length) return queue[index + 1]?.track ?? null;
  if (repeat === 'all' && queue.length > 1) return queue[0]?.track ?? null;
  return null;
}

function AutomixOverviewModal() {
  const close = () => useUi.getState().setAutomixOverviewOpen(false);
  const pushModalDepth = useUi((s) => s.pushModalDepth);
  const popModalDepth = useUi((s) => s.popModalDepth);

  const inParty = useParty((s) => !!s.code);
  const automix = usePlayer((s) => s.automix);
  const automixBars = usePlayer((s) => s.automixBars);
  const automixState = usePlayer((s) => s.automixState);
  const queue = usePlayer((s) => s.queue);
  const index = usePlayer((s) => s.index);
  const repeat = usePlayer((s) => s.repeat);
  const nowPlaying = usePlayer((s) => s.nowPlaying);

  const [, setAnalysisTick] = useState(0);
  const [, setWaveTick] = useState(0);
  const [heldBlend, setHeldBlend] = useState<MixTransitionView | null>(null);

  useEffect(() => {
    pushModalDepth();
    return () => popModalDepth();
  }, [pushModalDepth, popModalDepth]);

  useEffect(() => analyzer.subscribe(() => setAnalysisTick((n) => n + 1)), []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.preventDefault();
      e.stopPropagation();
      close();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, []);

  const scheduledOutTrack =
    automixState?.state === 'scheduled' && automixState.currentKey
      ? (queue.find((e) => e.track.videoId === automixState.currentKey)?.track ?? queue[index]?.track ?? null)
      : (queue[index]?.track ?? null);

  const nextTrack = findNextTrack(queue, index, repeat, automixState?.nextKey ?? null);

  // Kick off urgent analysis for the displayed pair when opened between blends.
  useEffect(() => {
    if (inParty || !automix || !scheduledOutTrack || !nextTrack) return;
    analyzer.request(scheduledOutTrack.videoId, { title: scheduledOutTrack.title, artist: scheduledOutTrack.artists.map((a) => a.name).join(', ') }, true);
    analyzer.request(nextTrack.videoId, { title: nextTrack.title, artist: nextTrack.artists.map((a) => a.name).join(', ') }, true);
  }, [inParty, automix, scheduledOutTrack?.videoId, nextTrack?.videoId]);

  const liveView = useMemo(() => {
    if (inParty || !automix || !scheduledOutTrack) return null;
    return buildMixTransitionView({
      outTrack: scheduledOutTrack,
      inTrack: nextTrack,
      outAnalysis: analyzer.get(scheduledOutTrack.videoId),
      inAnalysis: nextTrack ? analyzer.get(nextTrack.videoId) : null,
      automixState,
      automixBars,
      outDurationFallbackSec: nowPlaying?.durationSec ?? 0,
    });
  }, [inParty, automix, scheduledOutTrack, nextTrack, automixState, automixBars, nowPlaying?.durationSec]);

  useEffect(() => {
    if (liveView?.live) setHeldBlend(liveView);
  }, [liveView]);

  const view = liveView?.live ? liveView : (heldBlend ?? liveView);

  // Decode the 3-band DJ waveforms on demand while the popup is up (Android CrossfadeController.prefetchMixWaves).
  useEffect(() => {
    if (!view) return;
    let alive = true;
    const need: Promise<unknown>[] = [];
    if (!view.outgoing.analysing && view.outgoing.decoding) {
      need.push(loadMixWaveform(view.outgoing.videoId, view.outgoing.waveStart, view.outgoing.waveEnd));
    }
    if (!view.incoming.analysing && view.incoming.decoding) {
      need.push(loadMixWaveform(view.incoming.videoId, view.incoming.waveStart, view.incoming.waveEnd));
    }
    if (need.length > 0) {
      void Promise.all(need).then(() => {
        if (alive) setWaveTick((n) => n + 1);
      });
    }
    return () => {
      alive = false;
    };
  }, [
    view?.outgoing.videoId,
    view?.outgoing.waveStart,
    view?.outgoing.waveEnd,
    view?.outgoing.analysing,
    view?.outgoing.decoding,
    view?.incoming.videoId,
    view?.incoming.waveStart,
    view?.incoming.waveEnd,
    view?.incoming.analysing,
    view?.incoming.decoding,
  ]);

  const [outPalette, setOutPalette] = useState<WavePalette>(() =>
    view?.outgoing.artworkUrl ? cachedWavePalette(view.outgoing.artworkUrl) : DEFAULT_WAVE_PALETTE,
  );
  const [inPalette, setInPalette] = useState<WavePalette>(() =>
    view?.incoming.artworkUrl ? cachedWavePalette(view.incoming.artworkUrl) : DEFAULT_WAVE_PALETTE,
  );

  useEffect(() => {
    const url = view?.outgoing.artworkUrl;
    if (!url) {
      setOutPalette(DEFAULT_WAVE_PALETTE);
      return;
    }
    setOutPalette(cachedWavePalette(url));
    let alive = true;
    void loadWavePalette(url).then((p) => {
      if (alive) setOutPalette(p);
    });
    return () => {
      alive = false;
    };
  }, [view?.outgoing.artworkUrl]);

  useEffect(() => {
    const url = view?.incoming.artworkUrl;
    if (!url) {
      setInPalette(DEFAULT_WAVE_PALETTE);
      return;
    }
    setInPalette(cachedWavePalette(url));
    let alive = true;
    void loadWavePalette(url).then((p) => {
      if (alive) setInPalette(p);
    });
    return () => {
      alive = false;
    };
  }, [view?.incoming.artworkUrl]);

  // Auto-dismiss cleanly if nothing is queued ahead or after Android's 2.5s preview grace window.
  useEffect(() => {
    if (inParty || !automix) {
      close();
      toast('No Automix transition coming up');
      return;
    }
    if (view !== null) return;
    const timer = window.setTimeout(() => {
      close();
      toast('No Automix transition coming up');
    }, PREVIEW_WAIT_MS);
    return () => window.clearTimeout(timer);
  }, [inParty, automix, view]);

  if (!view) {
    if (inParty || !automix) return null;
    return createPortal(
      <div className="fixed inset-0 z-(--z-modal) grid place-items-center p-4">
        <div
          className="absolute inset-0 animate-fade bg-black/60 backdrop-blur-[10px]"
          onPointerDown={close}
          aria-hidden="true"
        />
        <div
          role="dialog"
          aria-modal="true"
          aria-label="Automix overview"
          className="relative flex w-[min(480px,calc(100vw-32px))] animate-zoom flex-col items-center gap-3 rounded-[24px] bg-[#0D0D0D]/94 py-3.5 text-white shadow-[0_24px_64px_rgba(0,0,0,0.65)] ring-1 ring-white/10 backdrop-blur-2xl"
        >
          <DeckHeader
            deck={{
              videoId: scheduledOutTrack?.videoId ?? '',
              title: scheduledOutTrack?.title ?? '',
              artist: scheduledOutTrack?.artists.map((a) => a.name).join(', ') ?? '',
              artworkUrl: scheduledOutTrack?.thumbnail ?? null,
              bpm: 0,
              camelot: null,
              durationSec: scheduledOutTrack?.durationSec ?? 0,
              waveStart: 0,
              waveEnd: 1,
              analysing: true,
              decoding: false,
              low: new Float32Array(0),
              mid: new Float32Array(0),
              high: new Float32Array(0),
            }}
          />
          <div className="w-full" style={{ height: DECK_AREA_HEIGHT }}>
            <div
              className="mx-auto h-[268px] animate-pulse rounded-[14px] bg-[#1E1E1E]/85"
              style={{ width: `${(MIX_BOX_END - MIX_BOX_START) * 100}%` }}
            />
          </div>
          <DeckHeader
            deck={{
              videoId: '',
              title: '',
              artist: '',
              artworkUrl: null,
              bpm: 0,
              camelot: null,
              durationSec: 0,
              waveStart: 0,
              waveEnd: 1,
              analysing: true,
              decoding: false,
              low: new Float32Array(0),
              mid: new Float32Array(0),
              high: new Float32Array(0),
            }}
          />
        </div>
      </div>,
      document.body,
    );
  }

  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid place-items-center p-4">
      <div
        className="absolute inset-0 animate-fade bg-black/60 backdrop-blur-[10px]"
        onPointerDown={close}
        aria-hidden="true"
      />
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Automix overview"
        data-automix-overview
        className="relative flex w-[min(480px,calc(100vw-32px))] animate-zoom flex-col items-center gap-3 rounded-[24px] bg-[#0D0D0D]/94 py-3.5 text-white shadow-[0_24px_64px_rgba(0,0,0,0.65)] ring-1 ring-white/10 backdrop-blur-2xl"
      >
        <DeckHeader deck={view.outgoing} />
        <MixDecks view={view} outPalette={outPalette} inPalette={inPalette} />
        <DeckHeader deck={view.incoming} />
      </div>
    </div>,
    document.body,
  );
}

/** Mounted once in AppShell; opens Android's MixViewPopup when triggered from player menu or Mixing label. */
export function AutomixOverviewDialog() {
  const open = useUi((s) => s.automixOverviewOpen);
  if (!open) return null;
  return <AutomixOverviewModal />;
}
