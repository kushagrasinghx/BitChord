import type { Track } from '@/data/music/types';
import { artistLine, artistSet, isSameRecording, type Candidate } from '@/playback/queue/builder';

export type MoodMode = 'auto' | 'chill' | 'focus' | 'late-night' | 'sad' | 'upbeat' | 'workout';

export type EnergyArc = 'steady' | 'build' | 'wind-down';

export type TimeOfDayBucket = 'morning' | 'workday' | 'evening' | 'late-night';

export type FeedbackOutcome = 'skip' | 'partial' | 'complete' | 'repeat' | 'favorite' | 'unfavorite';

export interface RankedAutoplayTrack {
  track: Track;
  reason: string;
}

export interface MoodOption {
  id: MoodMode;
  label: string;
  description: string;
}

export const MOOD_OPTIONS: readonly MoodOption[] = [
  { id: 'auto', label: 'Auto', description: 'Adapts to your session & time of day' },
  { id: 'chill', label: 'Chill', description: 'Warm, relaxed grooves' },
  { id: 'focus', label: 'Focus', description: 'Steady, low-distraction flow' },
  { id: 'late-night', label: 'Late Night', description: 'Mellow, atmospheric & slow' },
  { id: 'sad', label: 'Sad', description: 'Minor-key, reflective & tender' },
  { id: 'upbeat', label: 'Upbeat', description: 'Bright, feel-good energy' },
  { id: 'workout', label: 'Workout', description: 'High-BPM driving momentum' },
] as const;

export interface AcousticMoodVector {
  videoId: string;
  bpm: number | null;
  camelotKey: string | null;
  /** 0-1 perceived energy / intensity. */
  energy: number;
  /** 0-1 musical positivity (0 = melancholic/minor, 1 = bright/major). */
  valence: number;
  /** Whether values came from real audio analysis vs. metadata prior. */
  analyzed: boolean;
  updatedAt: number;
}

export interface TrackRewardRecord {
  videoId: string;
  alpha: number;
  beta: number;
  plays: number;
  skips: number;
  lastPlayedAt: number;
  lastTimeBucket: TimeOfDayBucket;
  track?: Track;
}

export interface SessionVector {
  energy: number;
  valence: number;
  bpm: number;
  sampleCount: number;
  updatedAt: number;
}

export interface MoodProfileState {
  version: 1;
  fingerprints: Record<string, AcousticMoodVector>;
  rewards: Record<string, TrackRewardRecord>;
  artistAffinity: Record<string, number>;
  artistUpdatedAt?: Record<string, number>;
  session: SessionVector | null;
}

interface MoodTarget {
  energy: number;
  valence: number;
  bpm: number;
  bpmSpread: number;
}

const STORAGE_KEY = 'bitchord:mood-profile';
const MAX_FINGERPRINTS = 400;
const MAX_REWARDS = 250;
const MAX_ARTISTS = 250;
const SKIP_THRESHOLD_SEC = 30;
const COMPLETE_RATIO = 0.8;
const EMA_ALPHA = 0.42;

const TIME_PRIORS: Record<TimeOfDayBucket, MoodTarget> = {
  morning: { energy: 0.62, valence: 0.66, bpm: 112, bpmSpread: 28 },
  workday: { energy: 0.52, valence: 0.54, bpm: 104, bpmSpread: 26 },
  evening: { energy: 0.58, valence: 0.55, bpm: 108, bpmSpread: 30 },
  'late-night': { energy: 0.35, valence: 0.38, bpm: 90, bpmSpread: 24 },
};

const MOOD_TARGETS: Record<Exclude<MoodMode, 'auto'>, MoodTarget> = {
  chill: { energy: 0.38, valence: 0.54, bpm: 92, bpmSpread: 22 },
  focus: { energy: 0.45, valence: 0.48, bpm: 102, bpmSpread: 20 },
  'late-night': { energy: 0.3, valence: 0.34, bpm: 86, bpmSpread: 22 },
  sad: { energy: 0.32, valence: 0.2, bpm: 82, bpmSpread: 22 },
  upbeat: { energy: 0.76, valence: 0.8, bpm: 120, bpmSpread: 24 },
  workout: { energy: 0.88, valence: 0.72, bpm: 132, bpmSpread: 24 },
};

// Session-only cooldowns so <30s skips immediately steer the current session away.
const sessionSkippedTracks = new Set<string>();
const sessionSkippedArtists = new Map<string, number>();
let sessionConsecutiveSkips = 0;

function clamp01(value: number): number {
  return Math.max(0, Math.min(1, value));
}

function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

export function getTimeOfDayBucket(date: Date = new Date()): TimeOfDayBucket {
  const hour = date.getHours();
  if (hour >= 5 && hour < 11) return 'morning';
  if (hour >= 11 && hour < 17) return 'workday';
  if (hour >= 17 && hour < 22) return 'evening';
  return 'late-night';
}

function defaultState(): MoodProfileState {
  return {
    version: 1,
    fingerprints: {},
    rewards: {},
    artistAffinity: {},
    artistUpdatedAt: {},
    session: null,
  };
}

function safeStorage(): Storage | null {
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null;
  } catch {
    return null;
  }
}

export function loadMoodProfile(): MoodProfileState {
  const storage = safeStorage();
  if (!storage) return defaultState();
  try {
    const raw = storage.getItem(STORAGE_KEY);
    if (!raw) return defaultState();
    const parsed = JSON.parse(raw) as Partial<MoodProfileState>;
    return {
      version: 1,
      fingerprints: parsed.fingerprints ?? {},
      rewards: parsed.rewards ?? {},
      artistAffinity: parsed.artistAffinity ?? {},
      artistUpdatedAt: parsed.artistUpdatedAt ?? {},
      session: parsed.session ?? null,
    };
  } catch {
    return defaultState();
  }
}

function pruneRecord<T extends { updatedAt?: number; lastPlayedAt?: number }>(
  map: Record<string, T>,
  maxEntries: number,
): Record<string, T> {
  const entries = Object.entries(map);
  if (entries.length <= maxEntries) return map;
  entries.sort((a, b) => (b[1].updatedAt ?? b[1].lastPlayedAt ?? 0) - (a[1].updatedAt ?? a[1].lastPlayedAt ?? 0));
  return Object.fromEntries(entries.slice(0, maxEntries));
}

function pruneArtists(map: Record<string, number>, maxEntries: number): Record<string, number> {
  const entries = Object.entries(map);
  if (entries.length <= maxEntries) return map;
  entries.sort((a, b) => Math.abs(b[1]) - Math.abs(a[1]));
  return Object.fromEntries(entries.slice(0, maxEntries));
}

export function saveMoodProfile(state: MoodProfileState): void {
  const storage = safeStorage();
  if (!storage) return;
  try {
    const compacted: MoodProfileState = {
      version: 1,
      fingerprints: pruneRecord(state.fingerprints, MAX_FINGERPRINTS),
      rewards: pruneRecord(state.rewards, MAX_REWARDS),
      artistAffinity: pruneArtists(state.artistAffinity, MAX_ARTISTS),
      artistUpdatedAt: state.artistUpdatedAt ?? {},
      session: state.session,
    };
    storage.setItem(STORAGE_KEY, JSON.stringify(compacted));
  } catch {
    // Ignore storage quota errors in restricted environments.
  }
}

export function resetMoodSessionForTests(): void {
  sessionSkippedTracks.clear();
  sessionSkippedArtists.clear();
  sessionConsecutiveSkips = 0;
}

/**
 * Estimates a lightweight acoustic mood prior from track title, artist, and duration
 * when full AutoMix audio analysis is not yet cached for that track.
 */
export function estimateMetadataMood(track: Track): AcousticMoodVector {
  const text = `${track.title} ${artistLine(track)}`.toLowerCase();
  let energy = 0.54;
  let valence = 0.52;
  let bpm: number | null = null;

  if (/\b(workout|gym|beast|pump|hardstyle|phonk|edm|club|party|banger|hype|dance)\b/.test(text)) {
    energy += 0.28;
    valence += 0.16;
    bpm = 130;
  }
  if (/\b(remix|mix|dj|upbeat|groove|disco|funk|pop)\b/.test(text)) {
    energy += 0.14;
    valence += 0.14;
    bpm ??= 118;
  }
  if (/\b(sad|heartbreak|cry|tears|lonely|broken|pain|dard|bewafa|judai|tadap|tanhai|reprise)\b/.test(text)) {
    energy -= 0.2;
    valence -= 0.28;
    bpm ??= 82;
  }
  if (/\b(lofi|lo-fi|chill|slowed|reverb|acoustic|unplugged|ambient|sleep|piano|soft|mellow|night|moon|rain)\b/.test(text)) {
    energy -= 0.22;
    valence -= 0.06;
    bpm ??= 86;
  }
  if (/\b(focus|study|instrumental|classical|meditation|zen)\b/.test(text)) {
    energy -= 0.16;
    valence = 0.48;
    bpm ??= 98;
  }

  // Longer tracks (> 5 min) tend slightly more atmospheric/ballad; short cuts slightly punchier.
  if (track.durationSec && track.durationSec > 310) energy -= 0.06;
  else if (track.durationSec && track.durationSec < 170) energy += 0.05;

  return {
    videoId: track.videoId,
    bpm,
    camelotKey: null,
    energy: clamp01(energy),
    valence: clamp01(valence),
    analyzed: false,
    updatedAt: Date.now(),
  };
}

/**
 * Derives valence & energy from real AutoMix audio analysis (BPM, Camelot major/minor, RMS energy).
 */
export function fingerprintFromAnalysis(
  videoId: string,
  analysis: {
    bpm: number | null;
    camelot: { num: number; letter: 'A' | 'B' } | null;
    energy: number;
  },
): AcousticMoodVector {
  const camelotKey = analysis.camelot ? `${analysis.camelot.num}${analysis.camelot.letter}` : null;
  const energy = clamp01(analysis.energy);
  const modeValence = analysis.camelot?.letter === 'B' ? 0.68 : analysis.camelot?.letter === 'A' ? 0.34 : 0.5;
  const tempoFactor = analysis.bpm ? clamp((analysis.bpm - 70) / 80, 0, 1) : 0.5;
  const valence = clamp01(modeValence * 0.62 + energy * 0.23 + tempoFactor * 0.15);
  return {
    videoId,
    bpm: analysis.bpm ? Math.round(analysis.bpm) : null,
    camelotKey,
    energy,
    valence,
    analyzed: true,
    updatedAt: Date.now(),
  };
}

export function getMoodFingerprint(track: Track, state: MoodProfileState = loadMoodProfile()): AcousticMoodVector {
  return state.fingerprints[track.videoId] ?? estimateMetadataMood(track);
}

export function recordTrackFingerprint(fingerprint: AcousticMoodVector): void {
  const state = loadMoodProfile();
  state.fingerprints[fingerprint.videoId] = fingerprint;
  saveMoodProfile(state);
}

/**
 * Reads cached AutoMix analysis from IndexedDB (if present) and persists its
 * acoustic mood fingerprint for fast synchronous ranking in AutoPlay.
 */
export async function syncAcousticFingerprintFromAutomix(videoId: string): Promise<AcousticMoodVector | null> {
  try {
    const { getAnalysis } = await import('@/playback/automix/db');
    const analysis = await getAnalysis(videoId);
    if (!analysis) return null;
    const fp = fingerprintFromAnalysis(videoId, analysis);
    recordTrackFingerprint(fp);
    return fp;
  } catch {
    return null;
  }
}

export function classifyListenOutcome(elapsedSec: number, durationSec: number | null | undefined): FeedbackOutcome {
  const safeDuration = durationSec && durationSec > 0 ? durationSec : 180;
  const ratio = elapsedSec / safeDuration;
  if (elapsedSec < SKIP_THRESHOLD_SEC && ratio < 0.5) return 'skip';
  if (ratio >= COMPLETE_RATIO) return 'complete';
  return 'partial';
}

/**
 * BaRT-style reward loop + CoSeRNN rolling session vector update.
 */
export function recordMoodFeedback(
  track: Track,
  outcome: FeedbackOutcome,
  now: Date = new Date(),
): MoodProfileState {
  const state = loadMoodProfile();
  const fp = getMoodFingerprint(track, state);
  if (!state.fingerprints[track.videoId]) {
    state.fingerprints[track.videoId] = fp;
  }

  const bucket = getTimeOfDayBucket(now);
  const existing = state.rewards[track.videoId] ?? {
    videoId: track.videoId,
    alpha: 1.5,
    beta: 1.5,
    plays: 0,
    skips: 0,
    lastPlayedAt: now.getTime(),
    lastTimeBucket: bucket,
    track,
  };

  let alphaDelta = 0;
  let betaDelta = 0;
  let artistDelta = 0;

  switch (outcome) {
    case 'skip':
      betaDelta = 1.1;
      artistDelta = -0.45;
      existing.skips += 1;
      sessionConsecutiveSkips += 1;
      sessionSkippedTracks.add(track.videoId);
      for (const artist of artistSet(artistLine(track))) {
        sessionSkippedArtists.set(artist, (sessionSkippedArtists.get(artist) ?? 0) + 1);
      }
      break;
    case 'partial':
      alphaDelta = 0.35;
      artistDelta = 0.1;
      existing.plays += 1;
      sessionConsecutiveSkips = 0;
      break;
    case 'complete':
      alphaDelta = 0.9;
      artistDelta = 0.3;
      existing.plays += 1;
      sessionConsecutiveSkips = 0;
      break;
    case 'repeat':
      alphaDelta = 1.1;
      artistDelta = 0.4;
      existing.plays += 1;
      sessionConsecutiveSkips = 0;
      break;
    case 'favorite':
      alphaDelta = 1.4;
      artistDelta = 0.55;
      sessionConsecutiveSkips = 0;
      break;
    case 'unfavorite':
      betaDelta = 0.6;
      artistDelta = -0.25;
      break;
  }

  state.rewards[track.videoId] = {
    ...existing,
    alpha: clamp(existing.alpha + alphaDelta, 0.5, 40),
    beta: clamp(existing.beta + betaDelta, 0.5, 40),
    lastPlayedAt: now.getTime(),
    lastTimeBucket: bucket,
    track,
  };

  state.artistUpdatedAt ??= {};
  for (const artist of artistSet(artistLine(track))) {
    const prev = state.artistAffinity[artist] ?? 0;
    const decayedPrev = prev * decayFactor(state.artistUpdatedAt[artist], now.getTime());
    state.artistAffinity[artist] = clamp(decayedPrev * 0.96 + artistDelta, -3, 3);
    state.artistUpdatedAt[artist] = now.getTime();
  }

  // Rolling CoSeRNN-style session vector (adapts within 1-2 songs on mood pivots).
  const base = state.session ?? {
    ...TIME_PRIORS[bucket],
    sampleCount: 0,
    updatedAt: now.getTime(),
  };

  const trackBpm = fp.bpm ?? base.bpm;
  if (outcome === 'skip') {
    // Nudge away from the skipped track's energy & valence; pivot faster on 2+ consecutive skips.
    const pivotRate = sessionConsecutiveSkips >= 2 ? 0.34 : 0.18;
    state.session = {
      energy: clamp01(base.energy + (base.energy - fp.energy) * pivotRate),
      valence: clamp01(base.valence + (base.valence - fp.valence) * pivotRate),
      bpm: clamp(base.bpm + (base.bpm - trackBpm) * (pivotRate * 0.7), 65, 165),
      sampleCount: base.sampleCount + 1,
      updatedAt: now.getTime(),
    };
  } else {
    const weight = outcome === 'favorite' ? 0.5 : outcome === 'complete' || outcome === 'repeat' ? EMA_ALPHA : 0.25;
    state.session = {
      energy: clamp01(base.energy * (1 - weight) + fp.energy * weight),
      valence: clamp01(base.valence * (1 - weight) + fp.valence * weight),
      bpm: clamp(base.bpm * (1 - weight) + trackBpm * weight, 65, 165),
      sampleCount: base.sampleCount + 1,
      updatedAt: now.getTime(),
    };
  }

  saveMoodProfile(state);
  return state;
}

/** Normal gamma sampler (Marsaglia & Tsang) for Thompson Sampling from Beta(alpha, beta). */
function sampleGamma(shape: number, rng: () => number): number {
  if (shape < 1) {
    return sampleGamma(shape + 1, rng) * Math.pow(Math.max(1e-9, rng()), 1 / shape);
  }
  const d = shape - 1 / 3;
  const c = 1 / Math.sqrt(9 * d);
  while (true) {
    const u1 = Math.max(1e-9, rng());
    const u2 = rng();
    const z = Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
    const v = Math.pow(1 + c * z, 3);
    if (v <= 0) continue;
    const u = rng();
    if (u < 1 - 0.0331 * Math.pow(z, 4)) return d * v;
    if (Math.log(u) < 0.5 * z * z + d * (1 - v + Math.log(v))) return d * v;
  }
}

export function sampleBeta(alpha: number, beta: number, rng: () => number = Math.random): number {
  const x = sampleGamma(Math.max(0.2, alpha), rng);
  const y = sampleGamma(Math.max(0.2, beta), rng);
  return x + y > 0 ? x / (x + y) : 0.5;
}

function activeTarget(mood: MoodMode, state: MoodProfileState, bucket: TimeOfDayBucket, nowMs: number): MoodTarget {
  if (mood !== 'auto') return MOOD_TARGETS[mood];
  const prior = TIME_PRIORS[bucket];
  const session = state.session;
  if (!session || nowMs - session.updatedAt > 4 * 60 * 60 * 1000) {
    return prior;
  }
  // Blend live session EMA (72%) with time-of-day prior (28%).
  return {
    energy: clamp01(session.energy * 0.72 + prior.energy * 0.28),
    valence: clamp01(session.valence * 0.72 + prior.valence * 0.28),
    bpm: session.bpm * 0.72 + prior.bpm * 0.28,
    bpmSpread: 26,
  };
}

function moodMatchScore(fp: AcousticMoodVector, target: MoodTarget): number {
  const energyDist = Math.abs(fp.energy - target.energy);
  const valenceDist = Math.abs(fp.valence - target.valence);
  const bpmScore = fp.bpm ? Math.max(0, 1 - Math.abs(fp.bpm - target.bpm) / (target.bpmSpread * 1.8)) : 0.55;
  return clamp01(1 - energyDist * 0.75 - valenceDist * 0.65) * 0.75 + bpmScore * 0.25;
}

function parseCamelot(key: string | null | undefined): { num: number; letter: 'A' | 'B' } | null {
  if (!key) return null;
  const match = /^(\d{1,2})([AB])$/i.exec(key.trim());
  if (!match) return null;
  const num = Number(match[1]);
  if (num < 1 || num > 12) return null;
  return { num, letter: match[2]!.toUpperCase() as 'A' | 'B' };
}

/**
 * Harmonic compatibility on the Camelot Wheel (1A-12B):
 * - Same key (e.g. 8A -> 8A): 1.0
 * - Adjacent +/-1 or relative major/minor (8A <-> 7A, 9A, 8B): 0.86
 * - Energy-boost +2 / +7 semitones: 0.58
 * - Clashing key: 0.22
 */
export function camelotCompatibility(aKey: string | null | undefined, bKey: string | null | undefined): number | null {
  const a = parseCamelot(aKey);
  const b = parseCamelot(bKey);
  if (!a || !b) return null;
  if (a.num === b.num && a.letter === b.letter) return 1;
  if (a.num === b.num && a.letter !== b.letter) return 0.86;
  const dist = Math.min((a.num - b.num + 12) % 12, (b.num - a.num + 12) % 12);
  if (a.letter === b.letter && dist === 1) return 0.86;
  if (a.letter === b.letter && (dist === 2 || dist === 5)) return 0.58;
  return 0.22;
}

function transitionSmoothness(candidate: AcousticMoodVector, prev: AcousticMoodVector | null): {
  score: number;
  harmonic: boolean;
} {
  if (!prev) return { score: 0.7, harmonic: false };
  const energyGap = Math.abs(candidate.energy - prev.energy);
  const valenceGap = Math.abs(candidate.valence - prev.valence);
  let bpmContinuity = 0.7;
  if (candidate.bpm && prev.bpm) {
    const direct = Math.abs(candidate.bpm - prev.bpm);
    const half = Math.abs(candidate.bpm * 2 - prev.bpm);
    const double = Math.abs(candidate.bpm - prev.bpm * 2);
    const minGap = Math.min(direct, half, double);
    bpmContinuity = clamp01(1 - minGap / 38);
  }
  const harmonicScore = camelotCompatibility(candidate.camelotKey, prev.camelotKey);
  const harmonic = harmonicScore !== null && harmonicScore >= 0.8;
  const base = clamp01(1 - energyGap * 0.85 - valenceGap * 0.45) * 0.55 + bpmContinuity * 0.3;
  const score = harmonicScore !== null ? base + harmonicScore * 0.15 : base / 0.85;
  return { score: clamp01(score), harmonic };
}

const SAD_LYRIC_CUES =
  /\b(tears|cry|crying|broken|lonely|alone|pain|hurt|goodbye|miss you|empty|dard|tanhai|judai|bewafa|aansu|gham|khamosh|udaas|toota|bichhad|rooth|yaad|saza)\b|आँसू|दर्द|तन्हाई|जुदाई|ग़म|उदास|टूटा|याद|কষ্ট|ব্যথা|অশ্রু|একা|ভুলে|বিরহ/giu;
const UPBEAT_LYRIC_CUES =
  /\b(dance|dancing|party|celebrate|smile|laugh|sunshine|fire|tonight|hands up|nach|jhoom|khushi|mast|masti|ishq|pyaar|zindagi|jashn|pataka|dhol)\b|नाच|झूम|खुशी|मस्ती|जश्न|प्यार|ज़िंदगी|নাচ|খুশি|আনন্দ|ভালোবাসা|উৎসব/giu;

/**
 * Multilingual lyric-theme valence refinement (English, Hindi/Urdu, Punjabi, Bengali).
 * Adjusts stored valence/energy gently from lyric sentiment when lines are fetched.
 */
export function refineMoodFromLyrics(videoId: string, lines: ReadonlyArray<{ text: string }>): AcousticMoodVector | null {
  if (!videoId || !lines.length) return null;
  const corpus = lines.map((l) => l.text).join(' ');
  if (corpus.trim().length < 20) return null;
  const sadHits = corpus.match(SAD_LYRIC_CUES)?.length ?? 0;
  const upbeatHits = corpus.match(UPBEAT_LYRIC_CUES)?.length ?? 0;
  if (sadHits === 0 && upbeatHits === 0) return null;

  const net = clamp((upbeatHits - sadHits) / Math.max(4, upbeatHits + sadHits), -1, 1);
  const state = loadMoodProfile();
  const prev = state.fingerprints[videoId] ?? {
    videoId,
    bpm: null,
    camelotKey: null,
    energy: 0.52,
    valence: 0.5,
    analyzed: false,
    updatedAt: Date.now(),
  };

  // Blend lyric sentiment more strongly when full audio analysis isn't cached yet.
  const blend = prev.analyzed ? 0.18 : 0.35;
  const targetValence = clamp01(0.5 + net * 0.38);
  const targetEnergy = clamp01(prev.energy + net * 0.14);
  const updated: AcousticMoodVector = {
    ...prev,
    valence: clamp01(prev.valence * (1 - blend) + targetValence * blend),
    energy: clamp01(prev.energy * (1 - blend * 0.6) + targetEnergy * (blend * 0.6)),
    updatedAt: Date.now(),
  };
  state.fingerprints[videoId] = updated;
  saveMoodProfile(state);
  return updated;
}

const HALF_LIFE_MS = 21 * 24 * 60 * 60 * 1000;

function decayFactor(updatedAt: number | undefined, nowMs: number): number {
  if (!updatedAt || updatedAt >= nowMs) return 1;
  return Math.pow(0.5, (nowMs - updatedAt) / HALF_LIFE_MS);
}

/**
 * Parses YouTube Music play-count strings ("19M plays", "14K views", "950 plays", "1.2B plays").
 */
export function parsePlayCount(plays: string | null | undefined): number | null {
  if (!plays) return null;
  const match = /(\d+(?:\.\d+)?)\s*([KMB])?/i.exec(plays.replace(/,/g, ''));
  if (!match) return null;
  const base = Number(match[1]);
  if (!Number.isFinite(base)) return null;
  const suffix = match[2]?.toUpperCase();
  const mult = suffix === 'B' ? 1_000_000_000 : suffix === 'M' ? 1_000_000 : suffix === 'K' ? 1_000 : 1;
  return Math.round(base * mult);
}

export function formatCompactPlays(count: number): string {
  if (count >= 1_000_000_000) return `${(count / 1_000_000_000).toFixed(1).replace(/\.0$/, '')}B`;
  if (count >= 1_000_000) return `${(count / 1_000_000).toFixed(1).replace(/\.0$/, '')}M`;
  if (count >= 1_000) return `${Math.round(count / 1_000)}K`;
  return String(count);
}

export interface RankAutoplayOptions {
  existing: readonly Track[];
  radioCandidates: readonly Candidate[];
  limit: number;
  preferVideo?: boolean;
  mood?: MoodMode;
  energyArc?: EnergyArc;
  /** 0 (familiar) to 0.6 (heavy exploration), default 0.2. */
  discoveryRatio?: number;
  /** Surface underrated (<250K plays) & unplayed-artist gems before they hit mainstream. */
  gemHunter?: boolean;
  now?: Date;
  rng?: () => number;
}

const BUCKET_LABELS: Record<TimeOfDayBucket, string> = {
  morning: 'Morning',
  workday: 'Workday',
  evening: 'Evening',
  'late-night': 'Late Night',
};

const MOOD_LABELS: Record<MoodMode, string> = {
  auto: 'your vibe',
  chill: 'Chill mood',
  focus: 'Focus mood',
  'late-night': 'Late Night mood',
  sad: 'Sad mood',
  upbeat: 'Upbeat mood',
  workout: 'Workout mood',
};

function arcAdjustedTarget(base: MoodTarget, arc: EnergyArc, step: number): MoodTarget {
  if (arc === 'steady') return base;
  if (arc === 'build') {
    return {
      ...base,
      energy: clamp01(base.energy + step * 0.03),
      bpm: clamp(base.bpm + step * 2.5, 70, 160),
    };
  }
  return {
    ...base,
    energy: clamp01(base.energy - step * 0.032),
    bpm: clamp(base.bpm - step * 2.5, 68, 150),
  };
}

type ScriptFamily = 'bengali' | 'devanagari' | 'gurmukhi' | 'tamil' | 'telugu' | 'malayalam' | 'kannada' | 'latin';

function detectScriptFamily(text: string): ScriptFamily {
  if (/[\u0980-\u09FF]/.test(text)) return 'bengali';
  if (/[\u0900-\u097F]/.test(text)) return 'devanagari';
  if (/[\u0A00-\u0A7F]/.test(text)) return 'gurmukhi';
  if (/[\u0B80-\u0BFF]/.test(text)) return 'tamil';
  if (/[\u0C00-\u0C7F]/.test(text)) return 'telugu';
  if (/[\u0D00-\u0D7F]/.test(text)) return 'malayalam';
  if (/[\u0C80-\u0CFF]/.test(text)) return 'kannada';
  return 'latin';
}

function sessionScriptFamily(existing: readonly Track[]): ScriptFamily | null {
  const tail = existing.slice(-3);
  if (!tail.length) return null;
  const counts = new Map<ScriptFamily, number>();
  for (const t of tail) {
    const s = detectScriptFamily(`${t.title} ${artistLine(t)}`);
    counts.set(s, (counts.get(s) ?? 0) + 1);
  }
  const top = [...counts.entries()].sort((a, b) => b[1] - a[1])[0];
  if (!top || top[0] === 'latin') return null;
  return top[1] >= Math.ceil(tail.length / 2) ? top[0] : null;
}

function recentlyPlayedPenalty(lastPlayedAt: number | undefined, nowMs: number, isMemoryPool: boolean): number {
  if (!lastPlayedAt || isMemoryPool) return 0;
  const ageHours = Math.max(0, (nowMs - lastPlayedAt) / 3_600_000);
  if (ageHours < 6) return 1.2;
  if (ageHours < 24) return 0.55;
  if (ageHours < 24 * 7) return 0.22;
  return 0;
}

/**
 * Spotify-beating 3-stage AutoPlay ranker returning tracks + explainable reason badges:
 * 1. Multi-pool retrieval (radio candidates + high-reward time-of-day memory tracks).
 * 2. Tunable BaRT Thompson Sampling + 21-day half-life taste decay + 7-day cooldown + script continuity + Gem Hunter.
 * 3. Greedy sequential re-ranker for artist spacing, Camelot harmonic matching, and energy arcs.
 */
export function buildMoodRankedAutoplayDetailed({
  existing,
  radioCandidates,
  limit,
  preferVideo = false,
  mood = 'auto',
  energyArc = 'steady',
  discoveryRatio = 0.2,
  gemHunter = false,
  now = new Date(),
  rng = Math.random,
}: RankAutoplayOptions): RankedAutoplayTrack[] {
  if (limit <= 0) return [];
  const state = loadMoodProfile();
  const nowMs = now.getTime();
  const bucket = getTimeOfDayBucket(now);
  const baseTarget = activeTarget(mood, state, bucket, nowMs);
  const coldStartBoost =
    mood === 'auto' && energyArc === 'steady' && !gemHunter && (!state.session || state.session.sampleCount < 3) ? 0.06 : 0;
  const skipPivotBoost = sessionConsecutiveSkips >= 2 ? 0.18 : 0;
  const baseExplore = gemHunter ? Math.max(discoveryRatio, 0.45) : discoveryRatio + coldStartBoost + skipPivotBoost;
  const exploreWeight = clamp(baseExplore, 0, 0.65);
  const exploitWeight = 1 - exploreWeight;

  // Pool 1: YouTube Music radio candidates filtered by audio/video preference.
  const wanted = radioCandidates.filter((c) => c.isVideo === preferVideo);
  const primaryTracks = (wanted.length ? wanted : radioCandidates).map((c) => c.track);

  const taken = [...existing];
  const pool: Array<{ track: Track; poolSource: 'radio' | 'memory' }> = [];
  const pushUnique = (track: Track, poolSource: 'radio' | 'memory') => {
    if (taken.some((t) => isSameRecording(t, track))) return;
    if (pool.some((p) => isSameRecording(p.track, track))) return;
    pool.push({ track, poolSource });
  };

  for (const t of primaryTracks) pushUnique(t, 'radio');

  // Pool 2: High-reward historical tracks from the same time-of-day bucket (up to ~20% of slots).
  const memoryCandidates = gemHunter
    ? []
    : Object.values(state.rewards)
        .filter((r) => {
          if (!r.track || sessionSkippedTracks.has(r.videoId)) return false;
          const d = decayFactor(r.lastPlayedAt, nowMs);
          const alpha = 1.5 + (r.alpha - 1.5) * d;
          const beta = 1.5 + (r.beta - 1.5) * d;
          return alpha > beta + 0.3 && (r.lastTimeBucket === bucket || mood !== 'auto');
        })
        .sort((a, b) => b.alpha / (b.alpha + b.beta) - a.alpha / (a.alpha + a.beta))
        .slice(0, 6);

  for (const r of memoryCandidates) {
    if (r.track) pushUnique(r.track, 'memory');
  }

  if (!pool.length) return [];

  // Stage 2: Score each candidate with Mood Match + Decayed Artist Affinity + Thompson Sampling + Gem Score.
  const scored = pool.map(({ track, poolSource }) => {
    const fp = getMoodFingerprint(track, state);
    const reward = state.rewards[track.videoId];
    const rDecay = decayFactor(reward?.lastPlayedAt, nowMs);
    const alpha = reward ? 1.5 + (reward.alpha - 1.5) * rDecay : 1.5;
    const beta = reward ? 1.5 + (reward.beta - 1.5) * rDecay : 1.5;
    const thompson = sampleBeta(alpha, beta, rng);
    const uncertaintyBonus = clamp01(1 / (alpha + beta));

    const artists = [...artistSet(artistLine(track))];
    const affinity =
      artists.length > 0
        ? artists.reduce((sum, a) => {
            const raw = state.artistAffinity[a] ?? 0;
            const d = decayFactor(state.artistUpdatedAt?.[a], nowMs);
            return sum + raw * d;
          }, 0) / artists.length
        : 0;
    const sessionSkipPenalty =
      (sessionSkippedTracks.has(track.videoId) ? 0.85 : 0) +
      artists.reduce((max, a) => Math.max(max, (sessionSkippedArtists.get(a) ?? 0) * 0.32), 0);
    const cooldownPenalty = recentlyPlayedPenalty(reward?.lastPlayedAt, nowMs, poolSource === 'memory');
    const dominantScript = sessionScriptFamily(existing);
    const trackScript = detectScriptFamily(`${track.title} ${artistLine(track)}`);
    const scriptBoost = dominantScript ? (trackScript === dominantScript ? 0.24 : -0.16) : 0;

    const playCount = parsePlayCount(track.plays);
    let gemBoost = 0;
    let isGem = false;
    if (playCount !== null) {
      if (playCount < 100_000) {
        gemBoost = gemHunter ? 0.38 : exploreWeight >= 0.35 ? 0.14 : 0.04;
        isGem = true;
      } else if (playCount < 350_000) {
        gemBoost = gemHunter ? 0.24 : exploreWeight >= 0.35 ? 0.08 : 0.02;
        isGem = true;
      } else if (playCount > 5_000_000 && gemHunter) {
        gemBoost = -0.28;
      }
    } else if (gemHunter && !reward && Math.abs(affinity) < 0.05) {
      gemBoost = 0.14;
      isGem = true;
    }

    const exploreScore = thompson * 0.5 + uncertaintyBonus * 0.5;
    return {
      track,
      poolSource,
      fp,
      artists,
      affinity,
      thompson,
      uncertaintyBonus,
      exploreScore,
      sessionSkipPenalty,
      cooldownPenalty,
      scriptBoost,
      playCount,
      gemBoost,
      isGem,
    };
  });

  // Stage 3: Greedy sequential re-ranking for artist spacing, harmonic compatibility, & energy arc.
  const out: RankedAutoplayTrack[] = [];
  const remaining = [...scored];
  const recentArtistHistory: string[][] = [];
  const lastExisting = existing.at(-1);
  if (lastExisting) {
    recentArtistHistory.push([...artistSet(artistLine(lastExisting))]);
  }
  let prevFp: AcousticMoodVector | null = lastExisting ? getMoodFingerprint(lastExisting, state) : null;
  let memoryUsed = 0;
  const maxMemorySlots = Math.max(1, Math.floor(limit * 0.2));
  const smoothnessWeight = mood === 'auto' ? 0.28 : 0.14;

  while (out.length < limit && remaining.length > 0) {
    const stepTarget = arcAdjustedTarget(baseTarget, energyArc, out.length);
    let bestIdx = 0;
    let bestTotal = -Infinity;
    let bestSmooth = { score: 0.7, harmonic: false };
    let bestMoodScore = 0.5;

    for (let i = 0; i < remaining.length; i++) {
      const item = remaining[i]!;
      const moodScore = moodMatchScore(item.fp, stepTarget);
      const moodWeight = mood === 'auto' ? 0.62 : 0.74;
      const thompsonWeight = mood === 'auto' ? 0.2 : 0.1;
      const exploitScore = moodScore * moodWeight + clamp01((item.affinity + 3) / 6) * 0.16 + item.thompson * thompsonWeight;
      const baseScore =
        exploitScore * exploitWeight +
        item.exploreScore * exploreWeight +
        item.gemBoost +
        item.scriptBoost +
        (item.poolSource === 'radio' ? 0.06 : 0) -
        item.sessionSkipPenalty -
        item.cooldownPenalty;

      const lastArtists = recentArtistHistory.at(-1) ?? [];
      const backToBack = item.artists.some((a) => lastArtists.includes(a));
      const windowCount = recentArtistHistory
        .slice(-10)
        .filter((group) => item.artists.some((a) => group.includes(a))).length;

      let diversityPenalty = 0;
      if (backToBack) diversityPenalty += 0.65;
      if (windowCount >= 2) diversityPenalty += 0.55 * (windowCount - 1);

      const smooth = transitionSmoothness(item.fp, prevFp);
      const total = baseScore + smooth.score * smoothnessWeight - diversityPenalty;
      if (total > bestTotal) {
        bestTotal = total;
        bestIdx = i;
        bestSmooth = smooth;
        bestMoodScore = moodScore;
      }
    }

    const chosen = remaining.splice(bestIdx, 1)[0]!;
    if (taken.some((t) => isSameRecording(t, chosen.track))) continue;
    const isMemoryOnly = !primaryTracks.some((t) => isSameRecording(t, chosen.track));
    if (isMemoryOnly && memoryUsed >= maxMemorySlots && remaining.some((r) => primaryTracks.some((t) => isSameRecording(t, r.track)))) {
      continue;
    }
    if (isMemoryOnly) memoryUsed++;

    let reason: string;
    if (chosen.poolSource === 'memory') {
      reason = `${BUCKET_LABELS[bucket]} favorite`;
    } else if (chosen.isGem && (gemHunter || chosen.gemBoost >= 0.1)) {
      reason =
        chosen.playCount !== null
          ? `Hidden gem · ${formatCompactPlays(chosen.playCount)} plays`
          : 'Hidden gem';
    } else if (bestSmooth.harmonic && chosen.fp.camelotKey) {
      reason = chosen.fp.bpm ? `${chosen.fp.camelotKey} harmonic · ${chosen.fp.bpm} BPM` : `${chosen.fp.camelotKey} harmonic match`;
    } else if (exploreWeight >= 0.35 && chosen.uncertaintyBonus >= 0.32 && bestMoodScore < 0.72) {
      reason = 'Discovery pick';
    } else if (energyArc === 'build') {
      reason = chosen.fp.bpm ? `Building energy · ${chosen.fp.bpm} BPM` : 'Building energy';
    } else if (energyArc === 'wind-down') {
      reason = chosen.fp.bpm ? `Winding down · ${chosen.fp.bpm} BPM` : 'Winding down';
    } else {
      reason = `Matched ${MOOD_LABELS[mood]}`;
    }

    out.push({ track: chosen.track, reason });
    taken.push(chosen.track);
    recentArtistHistory.push(chosen.artists);
    prevFp = chosen.fp;
  }

  return out;
}

export function buildMoodRankedAutoplay(options: RankAutoplayOptions): Track[] {
  return buildMoodRankedAutoplayDetailed(options).map((item) => item.track);
}

/**
 * Live-reranks already-queued AutoPlay tracks after a skip or vibe-steering action
 * so the next upcoming tracks immediately reflect updated session feedback.
 */
export function rerankQueuedAutoplay(
  anchorTracks: readonly Track[],
  queuedAutoplay: readonly Track[],
  options: Omit<RankAutoplayOptions, 'existing' | 'radioCandidates' | 'limit'> = {},
): RankedAutoplayTrack[] {
  if (queuedAutoplay.length <= 1) {
    return queuedAutoplay.map((track) => ({ track, reason: 'Matched your vibe' }));
  }
  return buildMoodRankedAutoplayDetailed({
    ...options,
    existing: anchorTracks,
    radioCandidates: queuedAutoplay.map((track) => ({ track, isVideo: false })),
    limit: queuedAutoplay.length,
    preferVideo: false,
  });
}

