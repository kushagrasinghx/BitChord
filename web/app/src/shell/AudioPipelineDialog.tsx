import { AudioLines, Check, Copy, Cpu, FileText, Puzzle, SlidersHorizontal, Volume2 } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { getLastAddonLookupReport } from '@/addons/resolve';
import { useUpgrades } from '@/addons/upgrade';
import { config } from '@/config';
import { desktop } from '@/desktop';
import { formatDiagnosticsReport } from '@/playback/trackLog';
import { getAudioPipelineRuntime, usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { buildAudioPipeline, calculateStageActivation, type PipelineStageId } from './audioPipeline';

const CYCLE_MS = 2400;
const NODE_RADIUS = 11.5;
const ICON_CENTER_X = 28; // 16px left padding + 12px half of 24px icon slot

const STAGE_ICONS: Record<PipelineStageId, typeof FileText> = {
  track: FileText,
  addons: Puzzle,
  decoder: Cpu,
  resampler: SlidersHorizontal,
  dsp: AudioLines,
  output: Volume2,
};

function cleanDeviceLabel(raw: string): string {
  // Chromium prefixes OS default device names with "Default - " or "Communications - ".
  return raw.replace(/^Default\s*-\s*/i, '').trim() || 'System Default';
}

function useOutputDeviceLabel(open: boolean, sinkId: string | null): string | null {
  const [label, setLabel] = useState<string | null>(null);

  useEffect(() => {
    if (!open || typeof navigator === 'undefined' || !navigator.mediaDevices?.enumerateDevices) return;
    let cancelled = false;

    const refresh = async () => {
      try {
        const devices = await navigator.mediaDevices.enumerateDevices();
        if (cancelled) return;
        const outputs = devices.filter((d) => d.kind === 'audiooutput');
        const targetId = sinkId || 'default';
        const matched =
          outputs.find((d) => d.deviceId === targetId) ??
          outputs.find((d) => d.deviceId === 'default') ??
          outputs[0];
        const rawLabel = matched?.label?.trim();
        setLabel(rawLabel ? cleanDeviceLabel(rawLabel) : null);
      } catch {
        if (!cancelled) setLabel(null);
      }
    };

    void refresh();
    navigator.mediaDevices.addEventListener?.('devicechange', refresh);
    return () => {
      cancelled = true;
      navigator.mediaDevices.removeEventListener?.('devicechange', refresh);
    };
  }, [open, sinkId]);

  return label;
}

function drawSignalCanvas(
  canvas: HTMLCanvasElement,
  width: number,
  height: number,
  centersY: number[],
  phase: number,
  pulseAlpha: number,
) {
  const dpr = window.devicePixelRatio || 1;
  const targetW = Math.max(1, Math.round(width * dpr));
  const targetH = Math.max(1, Math.round(height * dpr));
  if (canvas.width !== targetW || canvas.height !== targetH) {
    canvas.width = targetW;
    canvas.height = targetH;
  }

  const ctx = canvas.getContext('2d');
  if (!ctx) return;

  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, width, height);

  if (centersY.length === 0) return;
  const firstY = centersY[0]!;
  const lastY = centersY[centersY.length - 1]!;

  // 1. Static bus lines between adjacent stage circles.
  const segments: Array<{ start: number; end: number }> = [];
  for (let i = 0; i < centersY.length - 1; i++) {
    const start = centersY[i]! + NODE_RADIUS + 1.2;
    const end = centersY[i + 1]! - NODE_RADIUS - 1.2;
    if (end <= start) continue;
    segments.push({ start, end });

    ctx.lineCap = 'round';
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.08)';
    ctx.lineWidth = 4.5;
    ctx.beginPath();
    ctx.moveTo(ICON_CENTER_X, start);
    ctx.lineTo(ICON_CENTER_X, end);
    ctx.stroke();

    ctx.strokeStyle = 'rgba(255, 255, 255, 0.28)';
    ctx.lineWidth = 2;
    ctx.beginPath();
    ctx.moveTo(ICON_CENTER_X, start);
    ctx.lineTo(ICON_CENTER_X, end);
    ctx.stroke();
  }

  // 2. Traveling pulse + photon pip between nodes (matches Android's drawSignalFlow).
  if (pulseAlpha > 0.005 && lastY > firstY) {
    const travel = lastY - firstY;
    const s = Math.max(0, Math.min(1, phase / 0.85));
    const headY = phase <= 0.85 ? firstY + travel * s : lastY;
    const fade = phase <= 0.85 ? 1 : phase <= 0.95 ? Math.max(0, 1 - (phase - 0.85) / 0.1) : 0;

    const strength = pulseAlpha * fade;
    if (strength > 0.005) {
      const tailLen = 38;
      const leadLen = 8;
      const gradStart = headY - tailLen;
      const gradEnd = headY + leadLen;

      const coreBrush = ctx.createLinearGradient(ICON_CENTER_X, gradStart, ICON_CENTER_X, gradEnd);
      coreBrush.addColorStop(0, 'rgba(255, 255, 255, 0)');
      coreBrush.addColorStop(0.5, `rgba(255, 255, 255, ${(0.45 * strength).toFixed(3)})`);
      coreBrush.addColorStop(0.86, `rgba(255, 255, 255, ${(0.98 * strength).toFixed(3)})`);
      coreBrush.addColorStop(1, 'rgba(255, 255, 255, 0)');

      const haloBrush = ctx.createLinearGradient(ICON_CENTER_X, gradStart, ICON_CENTER_X, gradEnd);
      haloBrush.addColorStop(0, 'rgba(255, 255, 255, 0)');
      haloBrush.addColorStop(0.6, `rgba(255, 255, 255, ${(0.16 * strength).toFixed(3)})`);
      haloBrush.addColorStop(0.88, `rgba(255, 255, 255, ${(0.32 * strength).toFixed(3)})`);
      haloBrush.addColorStop(1, 'rgba(255, 255, 255, 0)');

      ctx.save();
      ctx.lineCap = 'butt';
      for (const seg of segments) {
        const pStart = Math.max(seg.start, gradStart);
        const pEnd = Math.min(seg.end, gradEnd);
        if (pEnd <= pStart) continue;

        ctx.strokeStyle = haloBrush;
        ctx.lineWidth = 6;
        ctx.beginPath();
        ctx.moveTo(ICON_CENTER_X, pStart);
        ctx.lineTo(ICON_CENTER_X, pEnd);
        ctx.stroke();

        ctx.strokeStyle = coreBrush;
        ctx.lineWidth = 2.25;
        ctx.beginPath();
        ctx.moveTo(ICON_CENTER_X, pStart);
        ctx.lineTo(ICON_CENTER_X, pEnd);
        ctx.stroke();

        if (headY >= seg.start && headY <= seg.end) {
          const pipGlow = ctx.createRadialGradient(ICON_CENTER_X, headY, 0, ICON_CENTER_X, headY, 7);
          pipGlow.addColorStop(0, `rgba(255, 255, 255, ${(0.38 * strength).toFixed(3)})`);
          pipGlow.addColorStop(1, 'rgba(255, 255, 255, 0)');
          ctx.fillStyle = pipGlow;
          ctx.beginPath();
          ctx.arc(ICON_CENTER_X, headY, 7, 0, Math.PI * 2);
          ctx.fill();

          ctx.fillStyle = `rgba(255, 255, 255, ${(0.98 * strength).toFixed(3)})`;
          ctx.beginPath();
          ctx.arc(ICON_CENTER_X, headY, 1.75, 0, Math.PI * 2);
          ctx.fill();
        }
      }
      ctx.restore();
    }
  }

  // 3. Stage node circles + cosmic activation rings.
  for (const centerY of centersY) {
    const act = calculateStageActivation(centerY, firstY, lastY, phase, pulseAlpha);
    const haloRadius = NODE_RADIUS + 10 + 4 * act;
    const halo = ctx.createRadialGradient(ICON_CENTER_X, centerY, 0, ICON_CENTER_X, centerY, haloRadius);
    halo.addColorStop(0, `rgba(255, 255, 255, ${(0.1 + 0.24 * act).toFixed(3)})`);
    halo.addColorStop(0.55, `rgba(255, 255, 255, ${(0.03 + 0.1 * act).toFixed(3)})`);
    halo.addColorStop(1, 'rgba(255, 255, 255, 0)');
    ctx.fillStyle = halo;
    ctx.beginPath();
    ctx.arc(ICON_CENTER_X, centerY, haloRadius, 0, Math.PI * 2);
    ctx.fill();

    if (act > 0.01) {
      ctx.strokeStyle = `rgba(255, 255, 255, ${(0.78 * act).toFixed(3)})`;
      ctx.lineWidth = 1.25;
      ctx.beginPath();
      ctx.arc(ICON_CENTER_X, centerY, NODE_RADIUS + 1.2, 0, Math.PI * 2);
      ctx.stroke();
    }

    ctx.fillStyle = '#131315';
    ctx.beginPath();
    ctx.arc(ICON_CENTER_X, centerY, NODE_RADIUS, 0, Math.PI * 2);
    ctx.fill();

    ctx.strokeStyle = `rgba(255, 255, 255, ${(0.35 + 0.55 * act).toFixed(3)})`;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.arc(ICON_CENTER_X, centerY, NODE_RADIUS, 0, Math.PI * 2);
    ctx.stroke();
  }
}

function AudioPipelineModal() {
  const close = () => useUi.getState().setAudioPipelineOpen(false);
  const pushModalDepth = useUi((s) => s.pushModalDepth);
  const popModalDepth = useUi((s) => s.popModalDepth);

  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const status = usePlayer((s) => s.status);
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const automixBars = usePlayer((s) => s.automixBars);
  const mixing = usePlayer((s) => s.mixing);
  const eqEnabled = usePlayer((s) => s.eqEnabled);
  const eqPreset = usePlayer((s) => s.eqPreset);
  const crossfeed = usePlayer((s) => s.crossfeed);
  const spatialStage = usePlayer((s) => s.spatialStage);
  const nightMode = usePlayer((s) => s.nightMode);
  const vocalReduction = usePlayer((s) => s.vocalReduction);
  const bitPerfectMode = usePlayer((s) => s.bitPerfectMode);
  const upgrading = useUpgrades((s) => !!nowPlaying && s.upgrading.includes(nowPlaying.videoId));

  const [runtime, setRuntime] = useState(() => getAudioPipelineRuntime());
  const [copied, setCopied] = useState(false);

  const copyDiagnostics = () => {
    const report = formatDiagnosticsReport({
      title: nowPlaying?.title,
      artist: nowPlaying?.artist,
      streamInfo: nowPlaying?.streamInfo,
      spectralStatus: runtime.spectralStatus,
      platform: desktop?.platform ?? 'web',
    });
    void navigator.clipboard?.writeText(report).then(() => {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1800);
    }).catch(() => {});
  };

  useEffect(() => {
    pushModalDepth();
    return () => popModalDepth();
  }, [pushModalDepth, popModalDepth]);

  useEffect(() => {
    setRuntime(getAudioPipelineRuntime());
    const id = window.setInterval(() => setRuntime(getAudioPipelineRuntime()), 500);
    return () => window.clearInterval(id);
  }, [nowPlaying?.videoId, status, mixing]);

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

  const outputDeviceLabel = useOutputDeviceLabel(true, runtime.sinkId);

  const addonLookup = useMemo(() => getLastAddonLookupReport(), [nowPlaying?.videoId, runtime]);

  const model = useMemo(
    () =>
      buildAudioPipeline({
        nowPlaying,
        upgrading,
        runtime,
        addonLookup,
        volume,
        muted,
        crossfadeSec,
        automix,
        automixBars,
        mixing,
        dsp: { eqEnabled, eqPreset, crossfeed, spatialStage, nightMode, vocalReduction, bitPerfectMode },
        outputDeviceLabel,
        platform: desktop?.platform ?? null,
        isDesktop: config.desktop,
      }),
    [nowPlaying, upgrading, runtime, addonLookup, volume, muted, crossfadeSec, automix, automixBars, mixing, eqEnabled, eqPreset, crossfeed, spatialStage, nightMode, vocalReduction, bitPerfectMode, outputDeviceLabel],
  );

  // Refs for measuring the 5 stage icon centers and driving canvas + label activation without React re-renders.
  const hostRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const iconSlotRefs = useRef<Array<HTMLDivElement | null>>([]);
  const titleRefs = useRef<Array<HTMLSpanElement | null>>([]);
  const isPlaying = status === 'playing';
  const isPlayingRef = useRef(isPlaying);
  const stagesCountRef = useRef(model.stages.length);
  const measureRef = useRef<(() => void) | null>(null);
  const kickAnimRef = useRef<(() => void) | null>(null);
  isPlayingRef.current = isPlaying;
  stagesCountRef.current = model.stages.length;

  useEffect(() => {
    kickAnimRef.current?.();
  }, [isPlaying]);

  useEffect(() => {
    measureRef.current?.();
    if (!isPlayingRef.current) kickAnimRef.current?.();
  }, [model]);

  useEffect(() => {
    const host = hostRef.current;
    const canvas = canvasRef.current;
    if (!host || !canvas) return;

    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    let centersY: number[] = [];
    let hostW = 0;
    let hostH = 0;
    let phase = 0;
    let pulseAlpha = isPlayingRef.current && !reducedMotion ? 1 : 0;
    let lastTs = performance.now();
    let rafId = 0;

    const measure = () => {
      // Use CSS layout dimensions (offsetWidth/Height) and walk offsetParent up to host
      // so entrance zoom transforms and nested relative wrappers never shift coordinates.
      hostW = host.offsetWidth;
      hostH = host.offsetHeight;
      canvas.style.width = `${hostW}px`;
      canvas.style.height = `${hostH}px`;
      const count = stagesCountRef.current;
      const nextCenters: number[] = [];
      for (let i = 0; i < count; i++) {
        const el = iconSlotRefs.current[i];
        if (!el) continue;
        let top = 0;
        let cur: HTMLElement | null = el;
        while (cur && cur !== host) {
          top += cur.offsetTop;
          cur = cur.offsetParent as HTMLElement | null;
        }
        nextCenters.push(top + el.offsetHeight / 2);
      }
      centersY = nextCenters;
    };

    const renderFrame = (now: number) => {
      rafId = 0;
      const dt = Math.max(0, Math.min(100, now - lastTs));
      lastTs = now;

      const activeAnim = isPlayingRef.current && !reducedMotion;
      if (activeAnim) {
        phase = (phase + dt / CYCLE_MS) % 1;
        pulseAlpha = Math.min(1, pulseAlpha + dt / 450);
      } else {
        pulseAlpha = Math.max(0, pulseAlpha - dt / 320);
      }

      drawSignalCanvas(canvas, hostW, hostH, centersY, phase, pulseAlpha);

      const firstY = centersY[0] ?? 0;
      const lastY = centersY[centersY.length - 1] ?? 0;
      for (let i = 0; i < stagesCountRef.current; i++) {
        const act = calculateStageActivation(centersY[i] ?? 0, firstY, lastY, phase, pulseAlpha);
        const iconEl = iconSlotRefs.current[i];
        const titleEl = titleRefs.current[i];
        if (iconEl) iconEl.style.opacity = String(0.8 + 0.2 * act);
        if (titleEl) titleEl.style.color = `rgba(255, 255, 255, ${(0.65 + 0.32 * act).toFixed(3)})`;
      }

      if (activeAnim || pulseAlpha > 0.005) {
        rafId = requestAnimationFrame(renderFrame);
      }
    };

    const startIfNeeded = () => {
      if (rafId) return;
      lastTs = performance.now();
      rafId = requestAnimationFrame(renderFrame);
    };

    measureRef.current = measure;
    kickAnimRef.current = startIfNeeded;
    measure();
    const ro = new ResizeObserver(() => {
      measure();
      if (!rafId) startIfNeeded();
    });
    ro.observe(host);
    startIfNeeded();

    return () => {
      measureRef.current = null;
      kickAnimRef.current = null;
      if (rafId) cancelAnimationFrame(rafId);
      ro.disconnect();
    };
  }, []);

  // Custom overlay pill-shaped vertical scroll thumb: hidden when idle/away, fades in near the right edge or while scrolling.
  const scrollWrapRef = useRef<HTMLDivElement>(null);
  const scrollRef = useRef<HTMLDivElement>(null);
  const dragRef = useRef<{ startY: number; startTop: number } | null>(null);
  const scrollTimerRef = useRef<number | null>(null);
  const [edgeActive, setEdgeActive] = useState(false);
  const [scrollingActive, setScrollingActive] = useState(false);
  const [draggingScroll, setDraggingScroll] = useState(false);
  const [scrollBox, setScrollBox] = useState({ top: 0, height: 0, content: 0 });

  useEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    const sync = () => {
      setScrollBox({ top: el.scrollTop, height: el.clientHeight, content: el.scrollHeight });
    };
    const onScroll = () => {
      sync();
      setScrollingActive(true);
      if (scrollTimerRef.current !== null) window.clearTimeout(scrollTimerRef.current);
      scrollTimerRef.current = window.setTimeout(() => {
        scrollTimerRef.current = null;
        setScrollingActive(false);
      }, 900);
    };
    sync();
    const ro = new ResizeObserver(sync);
    ro.observe(el);
    if (hostRef.current) ro.observe(hostRef.current);
    el.addEventListener('scroll', onScroll, { passive: true });
    return () => {
      if (scrollTimerRef.current !== null) window.clearTimeout(scrollTimerRef.current);
      el.removeEventListener('scroll', onScroll);
      ro.disconnect();
    };
  }, [model]);

  const maxScroll = Math.max(0, scrollBox.content - scrollBox.height);
  const trackPad = 16; // inset-y-2 = 8px top + 8px bottom
  const trackHeight = Math.max(0, scrollBox.height - trackPad);
  const thumbHeight =
    maxScroll > 0 && trackHeight > 0
      ? Math.min(52, Math.max(28, Math.round((scrollBox.height / scrollBox.content) * trackHeight)))
      : 0;
  const thumbTop = maxScroll > 0 && trackHeight > thumbHeight ? Math.round((scrollBox.top / maxScroll) * (trackHeight - thumbHeight)) : 0;
  const showPill = edgeActive || scrollingActive || draggingScroll;

  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid place-items-center p-4">
      {/* The screen's dim and blur sit beside the card, not around it: an ancestor with a
          backdrop-filter would become the card's backdrop root, leaving the card nothing to blur. */}
      <div
        className="absolute inset-0 animate-fade bg-black/32 backdrop-blur-[10px] backdrop-saturate-[120%]"
        onPointerDown={close}
        aria-hidden="true"
      />
      <div
        className="relative flex w-[min(350px,calc(100vw-32px))] animate-zoom flex-col overflow-hidden rounded-[26px] border border-white/22 bg-[rgba(24,24,28,0.58)] bg-[linear-gradient(180deg,rgba(255,255,255,0.10)_0%,rgba(255,255,255,0.02)_38%,rgba(0,0,0,0.06)_100%)] text-white shadow-[inset_0_0.5px_0_rgba(255,255,255,0.35),0_24px_64px_rgba(0,0,0,0.52)] [backdrop-filter:blur(28px)_saturate(180%)]"
        role="dialog"
        aria-modal="true"
        aria-labelledby="audio-pipeline-title"
        aria-describedby="audio-pipeline-subtitle"
      >
        <div className="px-5 pt-4 pb-3 text-center">
          <h2 id="audio-pipeline-title" className="text-[17px] leading-[22px] font-bold tracking-[-0.01em] text-white">
            Audio Pipeline
          </h2>
          <p id="audio-pipeline-subtitle" className="mt-1 truncate text-[13px] leading-[18px] text-white/75">
            {model.subtitle}
          </p>
        </div>

        <div
          ref={scrollWrapRef}
          className="relative"
          onPointerMove={(e) => {
            const rect = e.currentTarget.getBoundingClientRect();
            setEdgeActive(rect.right - e.clientX <= 64);
          }}
          onPointerLeave={() => {
            if (!dragRef.current) setEdgeActive(false);
          }}
        >
          <div
            ref={scrollRef}
            className="max-h-[min(430px,calc(100vh-190px))] overflow-x-hidden overflow-y-auto overscroll-contain pt-2 pb-3 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
          >
            <div ref={hostRef} className="relative overflow-hidden">
              <canvas ref={canvasRef} aria-hidden="true" className="pointer-events-none absolute top-0 left-0 z-0" />

              {model.stages.map((stage, idx) => {
                const Icon = STAGE_ICONS[stage.id];
                return (
                  <div key={stage.id} className="relative z-10">
                    <div className="relative flex items-start pr-4 pl-[54px]">
                      <div
                        ref={(el) => {
                          iconSlotRefs.current[idx] = el;
                        }}
                        className="pointer-events-none absolute top-0 left-4 flex size-6 items-center justify-center text-white"
                        style={{ opacity: 0.8 }}
                      >
                        <Icon className="size-[13px] stroke-[2]" aria-hidden="true" />
                      </div>

                      <div className="min-w-0 flex-1">
                        <div className="flex h-6 items-center">
                          <span
                            ref={(el) => {
                              titleRefs.current[idx] = el;
                            }}
                            className="text-[11px] font-semibold tracking-[0.06em] uppercase"
                            style={{ color: 'rgba(255, 255, 255, 0.65)' }}
                          >
                            {stage.title}
                          </span>
                        </div>

                        <div className="mt-1.5 flex flex-col gap-0.5">
                          {stage.rows.map((row) => (
                            <div key={row.label} className="flex items-baseline justify-between gap-3 py-[2px] text-[12px] leading-[17px]">
                              <span className="shrink-0 text-white/58">{row.label}</span>
                              <span
                                className={`min-w-0 text-right font-medium tabular-nums [overflow-wrap:anywhere] ${
                                  row.accent === 'good'
                                    ? 'text-emerald-300/95'
                                    : row.accent === 'muted'
                                      ? 'text-white/75'
                                      : 'text-white/95'
                                }`}
                              >
                                {row.value}
                              </span>
                            </div>
                          ))}
                        </div>
                      </div>
                    </div>

                    {idx < model.stages.length - 1 && <div className="my-3 mr-4 ml-[54px] h-px bg-white/12" />}
                  </div>
                );
              })}
            </div>
          </div>

          {maxScroll > 0 && thumbHeight > 0 && (
            <div
              aria-hidden="true"
              className={`absolute inset-y-2 right-1.5 z-20 flex w-2.5 justify-end transition-opacity duration-200 ${
                showPill ? 'pointer-events-auto opacity-100' : 'pointer-events-none opacity-0'
              }`}
              onPointerDown={(e) => {
                const el = scrollRef.current;
                if (!el) return;
                e.preventDefault();
                const trackRect = e.currentTarget.getBoundingClientRect();
                const localY = e.clientY - trackRect.top;
                if ((localY < thumbTop || localY > thumbTop + thumbHeight) && trackHeight > thumbHeight) {
                  const targetRatio = Math.max(0, Math.min(1, (localY - thumbHeight / 2) / (trackHeight - thumbHeight)));
                  el.scrollTop = targetRatio * maxScroll;
                }
                e.currentTarget.setPointerCapture(e.pointerId);
                dragRef.current = { startY: e.clientY, startTop: el.scrollTop };
                setDraggingScroll(true);
              }}
              onPointerMove={(e) => {
                const drag = dragRef.current;
                const el = scrollRef.current;
                if (!drag || !el || trackHeight <= thumbHeight) return;
                const deltaY = e.clientY - drag.startY;
                el.scrollTop = drag.startTop + (deltaY / (trackHeight - thumbHeight)) * maxScroll;
              }}
              onPointerUp={(e) => {
                dragRef.current = null;
                setDraggingScroll(false);
                if (e.currentTarget.hasPointerCapture(e.pointerId)) {
                  e.currentTarget.releasePointerCapture(e.pointerId);
                }
                const wrap = scrollWrapRef.current;
                if (wrap) {
                  const rect = wrap.getBoundingClientRect();
                  setEdgeActive(e.clientX >= rect.left && e.clientX <= rect.right && rect.right - e.clientX <= 64);
                }
              }}
              onPointerCancel={() => {
                dragRef.current = null;
                setDraggingScroll(false);
                setEdgeActive(false);
              }}
            >
              <div
                className={`self-start shrink-0 rounded-full shadow-[0_1px_4px_rgba(0,0,0,0.28)] transition-[width,background-color] duration-150 ${
                  draggingScroll ? 'w-1.5 bg-white/55' : 'w-1.5 bg-white/32 hover:bg-white/48'
                }`}
                style={{ height: `${thumbHeight}px`, transform: `translateY(${thumbTop}px)` }}
              />
            </div>
          )}
        </div>

        <div className="h-px bg-white/16" />
        <div className="grid grid-cols-2 divide-x divide-white/16">
          <button
            type="button"
            onClick={copyDiagnostics}
            className="flex cursor-pointer items-center justify-center gap-1.5 py-3.5 text-[14px] leading-[22px] font-medium text-white/82 transition-colors hover:bg-white/8 focus-visible:bg-white/10 focus-visible:outline-none active:bg-white/12"
          >
            {copied ? <Check className="size-3.5 text-emerald-300" /> : <Copy className="size-3.5" />}
            <span>{copied ? 'Copied' : 'Copy Diagnostics'}</span>
          </button>
          <button
            type="button"
            onClick={close}
            autoFocus
            className="cursor-pointer py-3.5 text-[16px] leading-[22px] font-semibold text-white transition-colors hover:bg-white/8 focus-visible:bg-white/10 focus-visible:outline-none active:bg-white/12"
          >
            Done
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

/** Mounted once in AppShell; renders only while open from miniplayer or FullScreenPlayer. */
export function AudioPipelineDialog() {
  const open = useUi((s) => s.audioPipelineOpen);
  if (!open) return null;
  return <AudioPipelineModal />;
}
