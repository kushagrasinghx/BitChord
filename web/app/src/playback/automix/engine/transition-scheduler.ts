// From AutoMix (https://github.com/heydavidf/automix), Copyright (C) 2026 David Finnegan.
// AGPL-3.0-only: see ./LICENSE and ./NOTICE.md in playback/automix.

import type { TrackAnalysis } from '../analysis/types';
import { camelotScore, formatCamelot } from '../analysis/camelot';
import { classifyOutro, hasVocalOverlap, type AutomixOutroMode } from '../analysis/outroClassifier';
import type { Deck } from './deck';
import { gridOf, phraseAtOrBefore, phraseAtOrAfter, downbeatAtOrAfter, BEATS_PER_BAR } from './grid';

export interface TransitionRequest {
  from: Deck;
  to: Deck;
  fromAnalysis: TrackAnalysis;
  toAnalysis: TrackAnalysis;
  /** Blend length in bars (of the outgoing track's tempo). */
  bars: number;
  /** Start at the outgoing track's next downbeat instead of its natural mix-out point. */
  forceNow?: boolean;
  /** Trimmed end of active audio on outgoing track (skips trailing silence < -40 dB). */
  outTrimEndSec?: number | null;
  /** Trimmed start of active audio on incoming track (skips leading silence < -40 dB). */
  inTrimStartSec?: number | null;
  /** Outro preservation style ('smart' | 'full-outros' | 'club-mix'). */
  outroMode?: AutomixOutroMode;
}

export interface TransitionPlan {
  /** AudioContext time the blend starts. */
  t0: number;
  /** Blend duration in seconds (output time). */
  durationSec: number;
  /** Incoming track position at t0. */
  mixInTrackTime: number;
  /** Outgoing track position at t0. */
  mixOutTrackTime: number;
  /** Rate the incoming deck plays at during the blend. */
  rate: number;
  /** True when grids were unusable and a plain crossfade was scheduled. */
  fallback: boolean;
  /**
   * BitChord: how the blend is played. 'blend' is AutoMix's beatmatch;
   * 'filter' the phone's DJ_FILTER for a pair that can't be beatmatched;
   * 'crossfade' AutoMix's fallback; 'gapless' for consecutive album tracks.
   */
  style: 'blend' | 'filter' | 'crossfade' | 'loop' | 'gapless';
  /** BitChord: why a pair wasn't beatmatched, for stats for nerds. */
  reason: string | null;
}

export const MIN_KEY_CONFIDENCE = 0.4;

/**
 * Harmonic compatibility gate using the Camelot wheel: when both tracks have
 * confident key detections, require Camelot distance <= 2 (score > 0).
 */
export function isHarmonicCompatible(
  from: Pick<TrackAnalysis, 'camelot' | 'keyConfidence'>,
  to: Pick<TrackAnalysis, 'camelot' | 'keyConfidence'>,
): { ok: boolean; reason: string | null } {
  if (!from.camelot || !to.camelot) return { ok: true, reason: null };
  if (from.keyConfidence < MIN_KEY_CONFIDENCE || to.keyConfidence < MIN_KEY_CONFIDENCE) {
    return { ok: true, reason: null };
  }
  if (camelotScore(from.camelot, to.camelot) > 0) return { ok: true, reason: null };
  return {
    ok: false,
    reason: `keys ${formatCamelot(from.camelot)} → ${formatCamelot(to.camelot)} clash`,
  };
}

// Below this, a beat-lock is more likely confidently WRONG than right (a
// 0.17 grid locked precisely off-beat) — a clean crossfade beats a bad
// beatmatch. 0.3 proved too aggressive on loose lofi (every mix fell back);
// 0.2-0.45 grids now beatmatch but only for the short 4-bar tier, so a
// wrong lock costs ~11s, not a 46s blend.
export const MIN_GRID_CONFIDENCE = 0.2;
// Bass swap depth: full on long blends with room for it; gentle on short
// blends so piano-led lows aren't gutted but the cross is still audible.
const KILL_DB = -12;
const SHORT_BLEND_KILL_DB = -6;
const FULL_SWAP_MIN_BARS = 8;

/**
 * Confidence-scaled blend length: the UI's bar count is a MAX, not a command.
 * Long overlaps are a house/techno assumption — two melodic tracks over a
 * shaky grid for 46s is mush, so weaker grids get shorter blends.
 */
export function effectiveBlendBars(
  requestedBars: number,
  fromConfidence: number,
  toConfidence: number,
): number {
  const conf = Math.min(fromConfidence, toConfidence);
  if (requestedBars <= 0) {
    if (conf >= 0.75) return 16;
    if (conf >= 0.45) return 8;
    return 4;
  }
  if (conf >= 0.6) return requestedBars;
  if (conf >= 0.45) return Math.min(requestedBars, 8);
  return Math.min(requestedBars, 4);
}

/**
 * Schedule a phrase-aligned DJ blend on the Web Audio clock:
 * - incoming starts at its pre-full-energy phrase boundary, stretched to the
 *   outgoing tempo
 * - equal-power gain cross over the window
 * - bass swap over 1 bar at the midpoint, gentle high-shelf cross over the window
 * - outgoing stops at the end; incoming glides back to rate 1
 */
export function scheduleTransition(req: TransitionRequest): TransitionPlan {
  const { from, to, fromAnalysis, toAnalysis, bars, forceNow } = req;
  const ctx = from.ctx;
  const now = ctx.currentTime;
  const earliest = now + Math.max(from.scheduleAhead, to.scheduleAhead) + 0.1;

  const fromGrid = gridOf(fromAnalysis);
  const toGrid = gridOf(toAnalysis);
  const gridsUsable =
    fromGrid !== null &&
    toGrid !== null &&
    fromAnalysis.gridConfidence >= MIN_GRID_CONFIDENCE &&
    toAnalysis.gridConfidence >= MIN_GRID_CONFIDENCE;

  // BitChord: only the outgoing side's grid decides between a beat-aware mix
  // and AutoMix's plain crossfade. An incoming track without one, or a tempo
  // too far off to stretch, gets the phone's filter mix (scheduleFilterMix):
  // a radio queue isn't picked for tempo the way AutoMix's library was, and
  // falling back on all of those left nearly every join a plain fade.
  if (fromGrid === null || fromAnalysis.gridConfidence < MIN_GRID_CONFIDENCE) {
    return scheduleFallback(req, earliest, 'this song has no beat grid at its end');
  }
  if (!gridsUsable) return scheduleFilterMix(req, earliest, fromGrid, null, 'next song has no beat grid');

  const harmonic = isHarmonicCompatible(fromAnalysis, toAnalysis);
  if (!harmonic.ok) {
    return scheduleFallback(req, earliest, harmonic.reason);
  }

  const outRate = from.timeline.rateAt(now) || 1;
  const effectiveFromBpm = fromGrid.bpm * outRate;
  // fold half/double-time so the stretch stays near 1 (64 vs 128 BPM still beat-locks)
  const rawRate = effectiveFromBpm / toGrid.bpm;
  const rate = [rawRate, rawRate / 2, rawRate * 2].reduce((best, r) =>
    Math.abs(r - 1) < Math.abs(best - 1) ? r : best,
  );
  // tempo gap too wide to beatmatch musically (±12% cap); past it, a filter mix.
  if (!stretchAllowed(rate)) {
    return scheduleFilterMix(req, earliest, fromGrid, toGrid, `tempos ${Math.round(Math.abs(rate - 1) * 100)}% apart`);
  }
  const effectiveOutEnd = Math.min(fromAnalysis.durationSec, req.outTrimEndSec ?? fromAnalysis.durationSec);
  const effectiveInStart = Math.max(0, req.inTrimStartSec ?? 0);
  const outroProfile = classifyOutro(fromAnalysis, effectiveOutEnd, req.outroMode ?? 'smart');

  // blend length measured in output seconds at the outgoing tempo
  let effBars = effectiveBlendBars(bars, fromAnalysis.gridConfidence, toAnalysis.gridConfidence);
  if (outroProfile.maxBlendBars !== null) effBars = Math.min(effBars, outroProfile.maxBlendBars);
  const durationSec = effBars * BEATS_PER_BAR * (60 / effectiveFromBpm);

  // --- incoming mix-in point (track time) ---
  const introEnd = Math.max(effectiveInStart, toAnalysis.introEndSec ?? 0);
  const fullEnergyPhrase = phraseAtOrAfter(toGrid, Math.max(introEnd, toGrid.downbeatSec));
  let mixInTrackTime = fullEnergyPhrase - durationSec * rate;
  const minInStart = Math.max(toGrid.downbeatSec, effectiveInStart);
  if (mixInTrackTime < minInStart) mixInTrackTime = minInStart;

  // --- outgoing mix-out point (track time) ---
  let mixOutTrackTime: number;
  const fromPos = from.expectedTrackTime ?? 0;
  const blendInputSec = durationSec * outRate;
  if (forceNow) {
    const earliestTrack = from.timeline.trackTimeAt(earliest) ?? fromPos;
    mixOutTrackTime = downbeatAtOrAfter(fromGrid, earliestTrack);
  } else {
    const outro = outroProfile.preserveOutro
      ? outroProfile.mixOutAnchorSec
      : Math.min(effectiveOutEnd, fromAnalysis.outroStartSec ?? effectiveOutEnd);
    mixOutTrackTime = phraseAtOrBefore(fromGrid, outro - blendInputSec);
    const latestBase = outroProfile.preserveOutro ? effectiveOutEnd : effectiveOutEnd - fromGrid.barSec;
    const latestStart = latestBase - blendInputSec;
    mixOutTrackTime = Math.min(mixOutTrackTime, phraseAtOrBefore(fromGrid, latestStart));
    if (mixOutTrackTime < fromPos) {
      // too late for the natural point — go at the next phrase instead
      mixOutTrackTime = phraseAtOrAfter(fromGrid, from.timeline.trackTimeAt(earliest) ?? fromPos);
    }
    // Avoid singing-over-singing clashes when shifting forward 1-2 bars stays inside the track.
    if (hasVocalOverlap(fromAnalysis.vocals, mixOutTrackTime, toAnalysis.vocals, mixInTrackTime, durationSec * rate)) {
      for (let shift = 1; shift <= 2; shift++) {
        const candidateOut = mixOutTrackTime + shift * fromGrid.barSec;
        if (candidateOut + blendInputSec <= effectiveOutEnd && !hasVocalOverlap(fromAnalysis.vocals, candidateOut, toAnalysis.vocals, mixInTrackTime, durationSec * rate)) {
          mixOutTrackTime = candidateOut;
          break;
        }
      }
    }
  }

  let t0 = from.timeline.ctxTimeAt(mixOutTrackTime, now);
  if (t0 === null || t0 < earliest) {
    mixOutTrackTime = downbeatAtOrAfter(fromGrid, from.timeline.trackTimeAt(earliest) ?? fromPos);
    t0 = from.timeline.ctxTimeAt(mixOutTrackTime, now);
    if (t0 === null) return scheduleFallback(req, earliest);
  }

  // --- schedule transport ---
  to.playAt({ ctxTime: t0, trackTime: mixInTrackTime, rate });
  from.pauseAt(t0 + durationSec + 0.05);

  // --- gains: equal-power cross ---
  applyEqualPowerCross(from.gain.gain, to.gain.gain, t0, durationSec);

  // --- EQ: bass swap at midpoint over 1 bar, highs cross the whole window ---
  const swapDb = effBars >= FULL_SWAP_MIN_BARS ? KILL_DB : SHORT_BLEND_KILL_DB;
  const mid = t0 + durationSec / 2;
  const barOutSec = fromGrid.barSec / outRate;
  to.eq.setGainAt('low', swapDb, t0 - 0.02);
  from.eq.rampGain('low', 0, swapDb, mid - barOutSec / 2, barOutSec);
  to.eq.rampGain('low', swapDb, 0, mid - barOutSec / 2, barOutSec);
  from.eq.rampGain('high', 0, -8, t0, durationSec);
  to.eq.setGainAt('high', -8, t0 - 0.02);
  to.eq.rampGain('high', -8, 0, t0, durationSec);

  // --- after the blend: outgoing cleanup + incoming rate glide to 1 ---
  const tEnd = t0 + durationSec;
  scheduleAfter(ctx, tEnd + 0.2, () => {
    from.eq.reset();
    from.setVolume(1);
  });
  glideRateToUnity(to, rate, tEnd);

  return { t0, durationSec, mixInTrackTime, mixOutTrackTime, rate, fallback: false, style: 'blend', reason: outroProfile.preserveOutro ? outroProfile.reason : null };
}

/**
 * BitChord: the bars the scheduler will use for this pair, so the mix loop
 * times the mix-out for the same length: a filter mix (no incoming grid, or
 * tempos too far apart) is up to FILTER_MAX_BARS, a beatmatch is AutoMix's
 * confidence-scaled length.
 */
export function plannedBars(
  requestedBars: number,
  fromAnalysis: TrackAnalysis,
  toAnalysis: TrackAnalysis | null,
  outRate: number,
  outroMode: AutomixOutroMode = 'smart',
): number {
  const outroProfile = classifyOutro(fromAnalysis, fromAnalysis.durationSec, outroMode);
  const cap = (bars: number) => (outroProfile.maxBlendBars !== null ? Math.min(bars, outroProfile.maxBlendBars) : bars);
  const fromGrid = gridOf(fromAnalysis);
  const toGrid = toAnalysis ? gridOf(toAnalysis) : null;
  const filterCap = requestedBars <= 0 ? (fromAnalysis.gridConfidence >= 0.6 ? FILTER_MAX_BARS : 4) : Math.min(requestedBars, FILTER_MAX_BARS);
  if (!toAnalysis) return cap(effectiveBlendBars(requestedBars, fromAnalysis.gridConfidence, 1));
  if (!fromGrid || !toGrid || toAnalysis.gridConfidence < MIN_GRID_CONFIDENCE) return cap(filterCap);
  if (!isHarmonicCompatible(fromAnalysis, toAnalysis).ok) return cap(effectiveBlendBars(requestedBars, fromAnalysis.gridConfidence, toAnalysis.gridConfidence));
  const raw = (fromGrid.bpm * outRate) / toGrid.bpm;
  const rate = [raw, raw / 2, raw * 2].reduce((best, r) => (Math.abs(r - 1) < Math.abs(best - 1) ? r : best));
  if (!stretchAllowed(rate)) return cap(filterCap);
  return cap(effectiveBlendBars(requestedBars, fromAnalysis.gridConfidence, toAnalysis.gridConfidence));
}

/**
 * Symmetric ±12% tempo stretch gate after 1x/2x/0.5x folding.
 */
export function stretchAllowed(rate: number): boolean {
  return rate >= 1 ? rate - 1 <= MAX_SPEED_UP + 1e-6 : 1 - rate <= MAX_SLOW_DOWN + 1e-6;
}
const MAX_SLOW_DOWN = 0.12;
const MAX_SPEED_UP = 0.12;
/** BitChord: a filter mix is at most this many outgoing bars (the phone's DJ_FILTER length). */
const FILTER_MAX_BARS = 8;

/**
 * BitChord, after the phone's DJ_FILTER (TransitionPlanner.kt): a pair that
 * can't be beatmatched still mixes on the outgoing track's phrase. The
 * incoming track starts on its own downbeat exactly on the outgoing one's, at
 * its own tempo, low-passed; the outgoing track drains away through a
 * rising high-pass; the bass hands over in one bar at the midpoint, so two
 * kick drums at two tempi never play at full weight together.
 */
function scheduleFilterMix(
  req: TransitionRequest,
  earliest: number,
  fromGrid: NonNullable<ReturnType<typeof gridOf>>,
  toGrid: ReturnType<typeof gridOf>,
  reason: string,
): TransitionPlan {
  const { from, to, fromAnalysis, toAnalysis, forceNow } = req;
  const ctx = from.ctx;
  const now = ctx.currentTime;
  const outRate = from.timeline.rateAt(now) || 1;
  const barOutSec = fromGrid.barSec / outRate;
  const outroProfile = classifyOutro(
    fromAnalysis,
    Math.min(fromAnalysis.durationSec, req.outTrimEndSec ?? fromAnalysis.durationSec),
    req.outroMode ?? 'smart',
  );
  const requested = req.bars <= 0 ? (fromAnalysis.gridConfidence >= 0.6 ? FILTER_MAX_BARS : 4) : req.bars;
  let bars = Math.min(requested, FILTER_MAX_BARS);
  if (outroProfile.maxBlendBars !== null) bars = Math.min(bars, outroProfile.maxBlendBars);
  let durationSec = bars * barOutSec;
  let blendInputSec = durationSec * outRate;

  const fromPos = from.expectedTrackTime ?? 0;
  let mixOutTrackTime: number;
  if (forceNow) {
    mixOutTrackTime = downbeatAtOrAfter(fromGrid, from.timeline.trackTimeAt(earliest) ?? fromPos);
  } else {
    const outro = outroProfile.preserveOutro
      ? outroProfile.mixOutAnchorSec
      : (fromAnalysis.outroStartSec ?? fromAnalysis.durationSec);
    mixOutTrackTime = phraseAtOrBefore(fromGrid, outro - blendInputSec);
    const latestBase = outroProfile.preserveOutro ? fromAnalysis.durationSec : fromAnalysis.durationSec - fromGrid.barSec;
    mixOutTrackTime = Math.min(mixOutTrackTime, phraseAtOrBefore(fromGrid, latestBase - blendInputSec));
    if (mixOutTrackTime < fromPos) mixOutTrackTime = phraseAtOrAfter(fromGrid, from.timeline.trackTimeAt(earliest) ?? fromPos);
    const inHint = mixInTrackTimeHint(toAnalysis, toGrid, req.inTrimStartSec);
    const effectiveOutEnd = Math.min(fromAnalysis.durationSec, req.outTrimEndSec ?? fromAnalysis.durationSec);
    if (hasVocalOverlap(fromAnalysis.vocals, mixOutTrackTime, toAnalysis.vocals, inHint, durationSec)) {
      for (let shift = 1; shift <= 2; shift++) {
        const candidateOut = mixOutTrackTime + shift * fromGrid.barSec;
        if (
          candidateOut + blendInputSec <= effectiveOutEnd &&
          !hasVocalOverlap(fromAnalysis.vocals, candidateOut, toAnalysis.vocals, inHint, durationSec)
        ) {
          mixOutTrackTime = candidateOut;
          break;
        }
      }
    }
  }
  let t0 = from.timeline.ctxTimeAt(mixOutTrackTime, now);
  if (t0 === null || t0 < earliest) {
    mixOutTrackTime = downbeatAtOrAfter(fromGrid, from.timeline.trackTimeAt(earliest) ?? fromPos);
    t0 = from.timeline.ctxTimeAt(mixOutTrackTime, now);
    if (t0 === null) return scheduleFallback(req, earliest, reason);
  }

  // never past the outgoing track's end: shorten to the bars that still fit
  const room = fromAnalysis.durationSec - 0.3 - mixOutTrackTime;
  if (blendInputSec > room) {
    bars = Math.max(1, Math.floor(room / fromGrid.barSec));
    durationSec = bars * barOutSec;
    blendInputSec = durationSec * outRate;
  }

  // the incoming track from its first downbeat (its intro is what a filter mix is for)
  const mixInTrackTime = mixInTrackTimeHint(toAnalysis, toGrid, req.inTrimStartSec);
  to.playAt({ ctxTime: t0, trackTime: mixInTrackTime, rate: 1 });
  from.pauseAt(t0 + durationSec + 0.05);
  applyEqualPowerCross(from.gain.gain, to.gain.gain, t0, durationSec);

  // filters: outgoing high-pass rises, incoming low-pass opens
  const hp = from.sweep.highpass.frequency;
  const lp = to.sweep.lowpass.frequency;
  hp.cancelScheduledValues(t0 - 0.03);
  lp.cancelScheduledValues(t0 - 0.03);
  hp.setValueAtTime(FILTER_OPEN_LOW_HZ, t0);
  hp.exponentialRampToValueAtTime(FILTER_HP_END_HZ, t0 + durationSec);
  lp.setValueAtTime(FILTER_LP_START_HZ, t0 - 0.02);
  lp.exponentialRampToValueAtTime(FILTER_OPEN_HIGH_HZ, t0 + durationSec);

  // bass hands over in one bar at the midpoint
  const mid = t0 + durationSec / 2;
  to.eq.setGainAt('low', KILL_DB, t0 - 0.02);
  from.eq.rampGain('low', 0, KILL_DB, mid - barOutSec / 2, barOutSec);
  to.eq.rampGain('low', KILL_DB, 0, mid - barOutSec / 2, barOutSec);

  const tEnd = t0 + durationSec;
  scheduleAfter(ctx, tEnd + 0.2, () => {
    from.eq.reset();
    from.resetSweep();
    to.resetSweep();
    from.setVolume(1);
  });
  return { t0, durationSec, mixInTrackTime, mixOutTrackTime, rate: 1, fallback: false, style: 'filter', reason };
}

/** A filter at these is as good as open. */
const FILTER_OPEN_LOW_HZ = 20;
const FILTER_OPEN_HIGH_HZ = 20000;
/** Where the outgoing high-pass ends: the body of the track gone, its top still trailing. */
const FILTER_HP_END_HZ = 1800;
/** Where the incoming low-pass starts: kick and bass only, the rest arriving as it opens. */
const FILTER_LP_START_HZ = 350;

function mixInTrackTimeHint(
  toAnalysis: TrackAnalysis,
  toGrid: ReturnType<typeof gridOf>,
  inTrimStartSec?: number | null,
): number {
  return toGrid ? toGrid.downbeatSec : Math.max(inTrimStartSec ?? 0, Math.min(toAnalysis.introEndSec ?? 0, 1));
}

/** No usable grid or incompatible keys: plain equal-power volume fade, no beatmatch, no EQ moves. */
function scheduleFallback(req: TransitionRequest, earliest: number, reason: string | null = null): TransitionPlan {
  const { from, to, fromAnalysis, toAnalysis } = req;
  const ctx = from.ctx;
  const effectiveOutEnd = Math.min(fromAnalysis.durationSec, req.outTrimEndSec ?? fromAnalysis.durationSec);
  const outroProfile = classifyOutro(fromAnalysis, effectiveOutEnd, req.outroMode ?? 'smart');
  const durationSec = outroProfile.preserveOutro
    ? outroProfile.archetype === 'cold-ending'
      ? 4
      : 6
    : 12;
  const t0 = earliest;
  const mixInTrackTime = Math.max(req.inTrimStartSec ?? 0, toAnalysis.introEndSec ?? 0);
  to.playAt({ ctxTime: t0, trackTime: mixInTrackTime, rate: 1 });
  from.pauseAt(t0 + durationSec + 0.05);
  applyEqualPowerCross(from.gain.gain, to.gain.gain, t0, durationSec);
  scheduleAfter(ctx, t0 + durationSec + 0.2, () => {
    from.eq.reset();
    from.setVolume(1);
  });
  return {
    t0,
    durationSec,
    mixInTrackTime,
    mixOutTrackTime: from.expectedTrackTime ?? 0,
    rate: 1,
    fallback: true,
    style: 'crossfade',
    reason: reason ?? (outroProfile.preserveOutro ? outroProfile.reason : null),
  };
}

/** Gapless transition for consecutive album tracks played in order. */
export function scheduleGaplessTransition(req: TransitionRequest): TransitionPlan {
  const { from, to, fromAnalysis } = req;
  const ctx = from.ctx;
  const now = ctx.currentTime;
  const earliest = now + Math.max(from.scheduleAhead, to.scheduleAhead) + 0.1;
  const outEnd = Math.min(fromAnalysis.durationSec, req.outTrimEndSec ?? fromAnalysis.durationSec);
  const mixOutTrackTime = Math.max(from.expectedTrackTime ?? 0, outEnd - 0.04);
  let t0 = from.timeline.ctxTimeAt(mixOutTrackTime, now);
  if (t0 === null || t0 < earliest) t0 = earliest;
  const mixInTrackTime = Math.max(0, req.inTrimStartSec ?? 0);
  const durationSec = 0.04;

  to.playAt({ ctxTime: t0, trackTime: mixInTrackTime, rate: 1 });
  from.pauseAt(t0 + durationSec + 0.02);
  applyEqualPowerCross(from.gain.gain, to.gain.gain, t0, durationSec);
  scheduleAfter(ctx, t0 + durationSec + 0.1, () => {
    from.eq.reset();
    from.setVolume(1);
  });
  return {
    t0,
    durationSec,
    mixInTrackTime,
    mixOutTrackTime,
    rate: 1,
    fallback: false,
    style: 'gapless',
    reason: 'consecutive album tracks',
  };
}

function applyEqualPowerCross(outParam: AudioParam, inParam: AudioParam, t0: number, durationSec: number): void {
  const N = 65;
  const fadeOut = new Float32Array(N);
  const fadeIn = new Float32Array(N);
  for (let i = 0; i < N; i++) {
    const x = i / (N - 1);
    fadeOut[i] = Math.cos((x * Math.PI) / 2);
    fadeIn[i] = Math.sin((x * Math.PI) / 2);
  }
  outParam.cancelScheduledValues(t0 - 0.03);
  inParam.cancelScheduledValues(t0 - 0.03);
  outParam.setValueAtTime(1, t0 - 0.02);
  inParam.setValueAtTime(0, t0 - 0.02);
  outParam.setValueCurveAtTime(fadeOut, t0, durationSec);
  inParam.setValueCurveAtTime(fadeIn, t0, durationSec);
}

/** Step the incoming deck's rate back to 1.0 in inaudible ~0.8% increments. */
function glideRateToUnity(deck: Deck, fromRate: number, startCtxTime: number): void {
  if (Math.abs(fromRate - 1) < 0.002) {
    deck.setRate(1, startCtxTime + 0.5);
    return;
  }
  const steps = 8;
  const stepSec = 3;
  for (let i = 1; i <= steps; i++) {
    const r = fromRate + (1 - fromRate) * (i / steps);
    deck.setRate(r, startCtxTime + i * stepSec);
  }
}

/** Fire a callback near an AudioContext time (cosmetic cleanup only). */
function scheduleAfter(ctx: AudioContext, ctxTime: number, fn: () => void): void {
  setTimeout(fn, Math.max(0, (ctxTime - ctx.currentTime) * 1000));
}
