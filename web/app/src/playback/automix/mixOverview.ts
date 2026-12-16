import type { Track } from '@/data/music/types';
import { artworkAtPixels } from '@/lib/artwork';
import { analyzer } from './analysis/analyzer';
import type { CamelotKey, TrackAnalysis } from './analysis/types';
import type { AutoDJSnapshot } from './engine/autodj';
import { asOutgoing, downbeatAtOrAfter, gridOf, phraseAtOrAfter, phraseAtOrBefore } from './engine/grid';
import { MIN_GRID_CONFIDENCE, plannedBars, stretchAllowed } from './engine/transition-scheduler';

/** Matches CrossfadeController.MIX_VIEW_CONTEXT & MixViewPopup.ContextFraction. */
export const MIX_VIEW_CONTEXT = 0.24;
export const MIX_BOX_START = MIX_VIEW_CONTEXT / (1 + 2 * MIX_VIEW_CONTEXT);
export const MIX_BOX_END = 1 - MIX_BOX_START;
export const MIX_VIEW_FADER_POINTS = 64;

const MIX_WAVE_BINS_PER_SECOND = 40;
const MIX_WAVE_MAX_BINS = 3_000;
const LOW_HZ = 200;
const HIGH_HZ = 2_500;
const WARM_UP_SECONDS = 0.05;

export interface WaveBands {
  low: Float32Array;
  mid: Float32Array;
  high: Float32Array;
}

export interface WavePalette {
  low: string;
  mid: string;
  high: string;
}

export const DEFAULT_WAVE_PALETTE: WavePalette = {
  low: '#2E45E6',
  mid: '#E08B35',
  high: '#F1DDC4',
};

export interface CamelotBadge {
  code: string;
  color: string;
}

export interface MixDeckView {
  videoId: string;
  title: string;
  artist: string;
  artworkUrl: string | null;
  bpm: number;
  camelot: CamelotBadge | null;
  durationSec: number;
  waveStart: number;
  waveEnd: number;
  analysing: boolean;
  decoding: boolean;
  low: Float32Array;
  mid: Float32Array;
  high: Float32Array;
}

export interface MixTransitionView {
  outgoing: MixDeckView;
  incoming: MixDeckView;
  outStart: number;
  outEnd: number;
  inStart: number;
  inEnd: number;
  beats: number;
  beatMarks: number[];
  fadeOut: number[];
  fadeIn: number[];
  bassSwapAt: number;
  style: 'blend' | 'filter' | 'crossfade' | 'loop';
  live: boolean;
}

const CAMELOT_HUES = [165, 135, 100, 55, 30, 10, 345, 310, 280, 245, 215, 190] as const;

const PITCH_CLASSES: Record<string, number> = {
  C: 0, 'C♯': 1, 'C#': 1, 'D♭': 1, Db: 1, D: 2, 'D♯': 3, 'D#': 3, 'E♭': 3, Eb: 3,
  E: 4, F: 5, 'F♯': 6, 'F#': 6, 'G♭': 6, Gb: 6, G: 7, 'G♯': 8, 'G#': 8, 'A♭': 8, Ab: 8,
  A: 9, 'A♯': 10, 'A#': 10, 'B♭': 10, Bb: 10, B: 11,
};
const MAJOR_CAMELOT = [8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1] as const;
const MINOR_CAMELOT = [5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10] as const;

function hsvCss(h: number, s: number, v: number): string {
  const c = v * s;
  const x = c * (1 - Math.abs(((h / 60) % 2) - 1));
  const m = v - c;
  let r = 0;
  let g = 0;
  let b = 0;
  if (h < 60) [r, g, b] = [c, x, 0];
  else if (h < 120) [r, g, b] = [x, c, 0];
  else if (h < 180) [r, g, b] = [0, c, x];
  else if (h < 240) [r, g, b] = [0, x, c];
  else if (h < 300) [r, g, b] = [x, 0, c];
  else [r, g, b] = [c, 0, x];
  return `rgb(${Math.round((r + m) * 255)}, ${Math.round((g + m) * 255)}, ${Math.round((b + m) * 255)})`;
}

/** Colors a Camelot wheel badge matching Android MixViewPopup.camelotOf. */
export function camelotBadge(camelot: CamelotKey | null, keyName: string | null = null): CamelotBadge | null {
  let num = camelot?.num;
  let minor = camelot ? camelot.letter === 'A' : false;
  if (!num && keyName) {
    const parts = keyName.trim().split(/\s+/);
    if (parts.length === 2) {
      const pc = PITCH_CLASSES[parts[0]!.charAt(0).toUpperCase() + parts[0]!.slice(1)];
      const mode = parts[1]!.toLowerCase();
      if (pc !== undefined && (mode === 'minor' || mode === 'major')) {
        minor = mode === 'minor';
        num = minor ? MINOR_CAMELOT[pc] : MAJOR_CAMELOT[pc];
      }
    }
  }
  if (!num || num < 1 || num > 12) return null;
  const hue = CAMELOT_HUES[num - 1]!;
  return {
    code: `${num}${minor ? 'A' : 'B'}`,
    color: minor ? hsvCss(hue, 0.32, 0.93) : hsvCss(hue, 0.62, 0.9),
  };
}

function rgbToHsv(r: number, g: number, b: number): [number, number, number] {
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const delta = max - min;
  let hue = 0;
  if (delta > 0) {
    if (max === r) hue = 60 * (((g - b) / delta) % 6);
    else if (max === g) hue = 60 * ((b - r) / delta + 2);
    else hue = 60 * ((r - g) / delta + 4);
    if (hue < 0) hue += 360;
  }
  return [hue, max === 0 ? 0 : delta / max, max];
}

function hueDistance(a: number, b: number): number {
  const d = Math.abs(a - b) % 360;
  return d > 180 ? 360 - d : d;
}

const GREY_SATURATION = 0.14;
const MIN_HUE_GAP = 35;

/** Picks low/mid/high waveform colours from artwork pixels (exact port of Android waveColorsOf). */
export function wavePaletteFromPixels(data: ArrayLike<number>): WavePalette {
  const hsvList: [number, number, number][] = [];
  for (let i = 0; i + 2 < data.length; i += 4) {
    hsvList.push(rgbToHsv(data[i]! / 255, data[i + 1]! / 255, data[i + 2]! / 255));
  }
  if (hsvList.length === 0) return DEFAULT_WAVE_PALETTE;
  let vivid = hsvList[0]!;
  let vividScore = -1;
  for (const hsv of hsvList) {
    const score = hsv[1] * (0.4 + hsv[2]);
    if (score > vividScore) {
      vividScore = score;
      vivid = hsv;
    }
  }
  if (vivid[1] < GREY_SATURATION) {
    return { low: '#7D7D86', mid: '#B9B9C2', high: '#F2F2F5' };
  }
  let contrastHue: number | null = null;
  let bestContrast = -1;
  for (const hsv of hsvList) {
    if (hsv[1] < GREY_SATURATION) continue;
    const dist = hueDistance(hsv[0], vivid[0]);
    if (dist < MIN_HUE_GAP) continue;
    const score = dist * hsv[1];
    if (score > bestContrast) {
      bestContrast = score;
      contrastHue = hsv[0];
    }
  }
  const midHue = contrastHue ?? (vivid[0] + 40) % 360;
  return {
    low: hsvCss(vivid[0], Math.max(0.55, Math.min(0.9, vivid[1])), 0.88),
    mid: hsvCss(midHue, 0.62, 0.95),
    high: hsvCss(vivid[0], 0.16, 1),
  };
}

const wavePaletteCache = new Map<string, WavePalette>();

export function cachedWavePalette(artworkUrl: string | null): WavePalette {
  return (artworkUrl && wavePaletteCache.get(artworkUrl)) || DEFAULT_WAVE_PALETTE;
}

export async function loadWavePalette(artworkUrl: string): Promise<WavePalette> {
  const hit = wavePaletteCache.get(artworkUrl);
  if (hit) return hit;
  try {
    const img = new Image();
    img.crossOrigin = 'anonymous';
    img.referrerPolicy = 'no-referrer';
    img.decoding = 'async';
    img.src = artworkAtPixels(artworkUrl, 60);
    await img.decode();
    const side = 16;
    const canvas = document.createElement('canvas');
    canvas.width = side;
    canvas.height = side;
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    if (!ctx) return DEFAULT_WAVE_PALETTE;
    ctx.drawImage(img, 0, 0, side, side);
    const palette = wavePaletteFromPixels(ctx.getImageData(0, 0, side, side).data);
    if (wavePaletteCache.size >= 48) {
      const oldest = wavePaletteCache.keys().next().value;
      if (oldest) wavePaletteCache.delete(oldest);
    }
    wavePaletteCache.set(artworkUrl, palette);
    return palette;
  } catch {
    return DEFAULT_WAVE_PALETTE;
  }
}

function normalizeBand(band: Float32Array, scale: number): void {
  let peak = 0;
  for (let i = 0; i < band.length; i++) {
    if (band[i]! > peak) peak = band[i]!;
  }
  if (peak <= 1e-6) return;
  const k = scale / peak;
  for (let i = 0; i < band.length; i++) band[i] = band[i]! * k;
}

/** Builds normalized 3-band DJ waveform peak envelopes (exact port of Android MixWaveform.build). */
export function buildMixWaveformBands(
  samples: Float32Array,
  sampleRate: number,
  fromSec: number,
  toSec: number,
  bins: number,
): WaveBands | null {
  if (bins <= 0 || toSec <= fromSec || sampleRate <= 0 || samples.length === 0) return null;
  const low = new Float32Array(bins);
  const mid = new Float32Array(bins);
  const high = new Float32Array(bins);
  const span = toSec - fromSec;
  const binsPerSec = bins / span;
  const lowA = 1 - Math.exp((-2 * Math.PI * LOW_HZ) / sampleRate);
  const highA = 1 - Math.exp((-2 * Math.PI * HIGH_HZ) / sampleRate);
  const warmFrom = Math.max(0, fromSec - WARM_UP_SECONDS);
  const startIdx = Math.max(0, Math.floor(warmFrom * sampleRate));
  const endIdx = Math.min(samples.length, Math.ceil(toSec * sampleRate));
  let l1 = 0;
  let l2 = 0;
  let h1 = 0;
  let h2 = 0;
  for (let i = startIdx; i < endIdx; i++) {
    const x = samples[i]!;
    l1 += lowA * (x - l1);
    l2 += lowA * (l1 - l2);
    h1 += highA * (x - h1);
    h2 += highA * (h1 - h2);
    const bin = Math.floor((i / sampleRate - fromSec) * binsPerSec);
    if (bin < 0) continue;
    if (bin >= bins) break;
    const lo = Math.abs(l2);
    const mi = Math.abs(h2 - l2);
    const hi = Math.abs(x - h2);
    if (lo > low[bin]!) low[bin] = lo;
    if (mi > mid[bin]!) mid[bin] = mi;
    if (hi > high[bin]!) high[bin] = hi;
  }
  normalizeBand(low, 1);
  normalizeBand(mid, 0.82);
  normalizeBand(high, 0.5);
  return { low, mid, high };
}

function monoDownmix(buffer: AudioBuffer): Float32Array {
  const ch = buffer.numberOfChannels;
  if (ch <= 1) return buffer.getChannelData(0);
  const left = buffer.getChannelData(0);
  const right = buffer.getChannelData(1);
  const out = new Float32Array(left.length);
  for (let i = 0; i < left.length; i++) out[i] = 0.5 * (left[i]! + right[i]!);
  return out;
}

const waveCache = new Map<string, WaveBands>();
const waveInFlight = new Map<string, Promise<WaveBands | null>>();

function waveKey(videoId: string, fromSec: number, toSec: number): string {
  return `${videoId}|${fromSec.toFixed(1)}|${toSec.toFixed(1)}`;
}

export function getCachedMixWaveform(videoId: string, fromSec: number, toSec: number): WaveBands | null {
  return waveCache.get(waveKey(videoId, fromSec, toSec)) ?? null;
}

export function loadMixWaveform(videoId: string, fromSec: number, toSec: number): Promise<WaveBands | null> {
  const key = waveKey(videoId, fromSec, toSec);
  const cached = waveCache.get(key);
  if (cached) return Promise.resolve(cached);
  const pending = waveInFlight.get(key);
  if (pending) return pending;

  const task = (async (): Promise<WaveBands | null> => {
    try {
      const span = toSec - fromSec;
      const bins = Math.min(MIX_WAVE_MAX_BINS, Math.max(64, Math.round(span * MIX_WAVE_BINS_PER_SECOND)));
      const bytes = await analyzer.audioBytes(videoId);
      const OfflineCtx = window.OfflineAudioContext;
      const ctx = OfflineCtx ? new OfflineCtx(1, 1, 44100) : new AudioContext();
      try {
        const buffer = await ctx.decodeAudioData(bytes.slice(0));
        const bands = buildMixWaveformBands(monoDownmix(buffer), buffer.sampleRate, fromSec, toSec, bins);
        if (bands) {
          if (waveCache.size >= 16) {
            const oldest = waveCache.keys().next().value;
            if (oldest) waveCache.delete(oldest);
          }
          waveCache.set(key, bands);
        }
        return bands;
      } finally {
        if ('close' in ctx && typeof ctx.close === 'function') void ctx.close().catch(() => {});
      }
    } catch {
      return null;
    } finally {
      waveInFlight.delete(key);
    }
  })();

  waveInFlight.set(key, task);
  return task;
}

/** Normalized [0..1] beat line offsets inside [outStart, outEnd] matching Android CrossfadeController.beatMarks. */
export function computeBeatMarks(analysis: TrackAnalysis | null, outStart: number, outEnd: number, beatSec: number): number[] {
  if (beatSec <= 0 || outEnd <= outStart) return [];
  const span = outEnd - outStart;
  const grid = analysis ? gridOf(asOutgoing(analysis)) : null;
  const anchor = grid?.downbeatSec ?? outStart;
  const first = anchor + Math.ceil((outStart - anchor) / beatSec) * beatSec;
  const marks: number[] = [];
  for (let t = first; t <= outEnd + 1e-6 && marks.length < 256; t += beatSec) {
    marks.push((t - outStart) / span);
  }
  return marks;
}

function sampleEqualPowerCurves(samples = MIX_VIEW_FADER_POINTS): { fadeOut: number[]; fadeIn: number[] } {
  const fadeOut: number[] = [];
  const fadeIn: number[] = [];
  for (let i = 0; i < samples; i++) {
    const t = i / Math.max(1, samples - 1);
    fadeOut.push(Math.cos((t * Math.PI) / 2));
    fadeIn.push(Math.sin((t * Math.PI) / 2));
  }
  return { fadeOut, fadeIn };
}

const EMPTY_BAND = new Float32Array(0);

export interface PlanOverviewInput {
  outTrack: Track;
  inTrack: Track | null;
  outAnalysis: TrackAnalysis | null;
  inAnalysis: TrackAnalysis | null;
  automixState: AutoDJSnapshot | null;
  automixBars: number;
  outDurationFallbackSec?: number;
}

/**
 * Builds the 1-to-1 Android MixTransitionView from a scheduled/active blend or
 * the upcoming planned transition for the two tracks at the front of the queue.
 */
export function buildMixTransitionView(input: PlanOverviewInput): MixTransitionView | null {
  const { outTrack, inTrack, outAnalysis, inAnalysis, automixState, automixBars, outDurationFallbackSec = 0 } = input;
  if (!inTrack) return null;

  const outDur = (outAnalysis?.durationSec && outAnalysis.durationSec > 0 ? outAnalysis.durationSec : null) ?? outTrack.durationSec ?? outDurationFallbackSec;
  const inDur = (inAnalysis?.durationSec && inAnalysis.durationSec > 0 ? inAnalysis.durationSec : null) ?? inTrack.durationSec ?? 0;
  const outAnalysing = outAnalysis === null;
  const inAnalysing = inAnalysis === null;

  const plan = automixState?.plan ?? null;
  const loop = automixState?.loop ?? null;
  const scheduled = automixState?.state === 'scheduled' && plan !== null;

  let outStart = 0;
  let outEnd = 12;
  let inStart = 0;
  let inEnd = 12;
  let beatSec = 0;
  let style: MixTransitionView['style'] = 'blend';

  if (scheduled && plan) {
    style = plan.style;
    outStart = plan.mixOutTrackTime;
    outEnd = Math.max(outStart + 0.5, outStart + plan.durationSec);
    inStart = plan.mixInTrackTime;
    inEnd = Math.max(inStart + 0.5, inStart + plan.durationSec * (plan.rate || 1));
    const outGrid = outAnalysis ? gridOf(asOutgoing(outAnalysis)) : null;
    beatSec = automixState?.beatSec ?? (plan.style === 'crossfade' ? 0 : (outGrid?.beatSec ?? 0));
  } else if (loop && loop.out.key === outTrack.videoId && loop.in.key === inTrack.videoId) {
    style = 'loop';
    [outStart, outEnd] = loop.out.loop;
    [inStart, inEnd] = loop.in.loop;
    beatSec = loop.out.beatSec;
  } else if (outAnalysis && inAnalysis) {
    const outCur = asOutgoing(outAnalysis);
    const outGrid = gridOf(outCur);
    const inGrid = gridOf(inAnalysis);
    const gridsUsable =
      outGrid !== null &&
      inGrid !== null &&
      outCur.gridConfidence >= MIN_GRID_CONFIDENCE &&
      inAnalysis.gridConfidence >= MIN_GRID_CONFIDENCE;

    if (!outGrid || outCur.gridConfidence < MIN_GRID_CONFIDENCE) {
      style = 'crossfade';
      const target = Math.max(0, (outCur.outroStartSec ?? outDur) - 12);
      outStart = target;
      outEnd = target + 12;
      inStart = inAnalysis.introEndSec ?? 0;
      inEnd = inStart + 12;
    } else if (!gridsUsable) {
      style = 'filter';
      const bars = Math.min(automixBars, 8);
      const span = bars * outGrid.barSec;
      outStart = Math.max(0, phraseAtOrBefore(outGrid, (outCur.outroStartSec ?? outDur) - span));
      outEnd = outStart + span;
      inStart = inGrid ? inGrid.downbeatSec : Math.min(inAnalysis.introEndSec ?? 0, 1);
      inEnd = inStart + span;
      beatSec = outGrid.beatSec;
    } else {
      const rawRate = outGrid.bpm / inGrid.bpm;
      const rate = [rawRate, rawRate / 2, rawRate * 2].reduce((best, r) =>
        Math.abs(r - 1) < Math.abs(best - 1) ? r : best,
      );
      if (!stretchAllowed(rate)) {
        style = 'filter';
        const bars = Math.min(automixBars, 8);
        const span = bars * outGrid.barSec;
        outStart = Math.max(0, phraseAtOrBefore(outGrid, (outCur.outroStartSec ?? outDur) - span));
        outEnd = outStart + span;
        inStart = inGrid.downbeatSec;
        inEnd = inStart + span;
        beatSec = outGrid.beatSec;
      } else {
        style = 'blend';
        const bars = plannedBars(automixBars, outCur, inAnalysis, 1);
        const span = bars * 4 * (60 / outGrid.bpm);
        outStart = Math.max(
          0,
          Math.min(
            phraseAtOrBefore(outGrid, (outCur.outroStartSec ?? outDur) - span),
            phraseAtOrBefore(outGrid, outDur - span - outGrid.barSec),
          ),
        );
        outEnd = outStart + span;
        const fullPhrase = phraseAtOrAfter(inGrid, Math.max(inAnalysis.introEndSec ?? 0, inGrid.downbeatSec));
        inStart = Math.max(inGrid.downbeatSec, fullPhrase - span * rate);
        inEnd = inStart + span * rate;
        beatSec = outGrid.beatSec;
      }
    }
  } else {
    // Still analyzing one or both sides: give sensible placeholder spans until measurement finishes.
    const fallbackOutEnd = outDur > 0 ? outDur : 180;
    outStart = Math.max(0, fallbackOutEnd - 16);
    outEnd = outStart + 16;
    inStart = 0;
    inEnd = 16;
  }

  const outSpan = Math.max(0.5, outEnd - outStart);
  const inSpan = Math.max(0.5, inEnd - inStart);
  const outWaveStart = Math.max(0, outStart - outSpan * MIX_VIEW_CONTEXT);
  const outWaveEnd = outDur > 0 ? Math.min(outDur, outEnd + outSpan * MIX_VIEW_CONTEXT) : outEnd + outSpan * MIX_VIEW_CONTEXT;
  const inWaveStart = Math.max(0, inStart - inSpan * MIX_VIEW_CONTEXT);
  const inWaveEnd = inDur > 0 ? Math.min(inDur, inEnd + inSpan * MIX_VIEW_CONTEXT) : inEnd + inSpan * MIX_VIEW_CONTEXT;

  const outBands = !outAnalysing ? getCachedMixWaveform(outTrack.videoId, outWaveStart, outWaveEnd) : null;
  const inBands = !inAnalysing ? getCachedMixWaveform(inTrack.videoId, inWaveStart, inWaveEnd) : null;

  const outGrid = outAnalysis ? gridOf(asOutgoing(outAnalysis)) : null;
  const inGrid = inAnalysis ? gridOf(inAnalysis) : null;
  const beats =
    style === 'loop' && loop
      ? Math.round(loop.totalBars * 4)
      : beatSec > 0
        ? Math.round(outSpan / beatSec)
        : 0;
  const beatMarks = style === 'crossfade' ? [] : computeBeatMarks(outAnalysis, outStart, outEnd, beatSec);
  const { fadeOut, fadeIn } = sampleEqualPowerCurves();

  return {
    outgoing: {
      videoId: outTrack.videoId,
      title: outTrack.title,
      artist: outTrack.artists.map((a) => a.name).filter(Boolean).join(', '),
      artworkUrl: outTrack.thumbnail,
      bpm: !outAnalysing ? (outGrid?.bpm ?? outAnalysis.bpm ?? 0) : 0,
      camelot: !outAnalysing ? camelotBadge(outAnalysis.camelot, outAnalysis.keyName) : null,
      durationSec: outDur,
      waveStart: outWaveStart,
      waveEnd: outWaveEnd,
      analysing: outAnalysing,
      decoding: !outAnalysing && outBands === null,
      low: outBands?.low ?? EMPTY_BAND,
      mid: outBands?.mid ?? EMPTY_BAND,
      high: outBands?.high ?? EMPTY_BAND,
    },
    incoming: {
      videoId: inTrack.videoId,
      title: inTrack.title,
      artist: inTrack.artists.map((a) => a.name).filter(Boolean).join(', '),
      artworkUrl: inTrack.thumbnail,
      bpm: !inAnalysing ? (inGrid?.bpm ?? inAnalysis.bpm ?? 0) : 0,
      camelot: !inAnalysing ? camelotBadge(inAnalysis.camelot, inAnalysis.keyName) : null,
      durationSec: inDur,
      waveStart: inWaveStart,
      waveEnd: inWaveEnd,
      analysing: inAnalysing,
      decoding: !inAnalysing && inBands === null,
      low: inBands?.low ?? EMPTY_BAND,
      mid: inBands?.mid ?? EMPTY_BAND,
      high: inBands?.high ?? EMPTY_BAND,
    },
    outStart,
    outEnd,
    inStart,
    inEnd,
    beats,
    beatMarks,
    fadeOut,
    fadeIn,
    bassSwapAt: style === 'crossfade' ? -1 : 0.5,
    style,
    live: scheduled,
  };
}
