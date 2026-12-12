import type { TrackAnalysis, VocalWindow } from './types';

export type OutroArchetype = 'climactic' | 'fade-out' | 'cold-ending' | 'dj-percussive';
export type AutomixOutroMode = 'smart' | 'full-outros' | 'club-mix';

export interface OutroProfile {
  archetype: OutroArchetype;
  preserveOutro: boolean;
  mixOutAnchorSec: number;
  maxBlendBars: number | null;
  reason: string;
}

const PREFS_KEY = 'bitchord:automix-outro-prefs';
const MAX_PREFS = 300;
const VOCAL_THRESHOLD = 0.35;

interface OutroPrefsStore {
  preserved: Record<string, number>;
}

function loadPrefs(): OutroPrefsStore {
  if (typeof localStorage === 'undefined') return { preserved: {} };
  try {
    const raw = JSON.parse(localStorage.getItem(PREFS_KEY) ?? '{}') as Partial<OutroPrefsStore>;
    return { preserved: raw.preserved && typeof raw.preserved === 'object' ? raw.preserved : {} };
  } catch {
    return { preserved: {} };
  }
}

function savePrefs(store: OutroPrefsStore): void {
  if (typeof localStorage === 'undefined') return;
  try {
    const entries = Object.entries(store.preserved);
    if (entries.length > MAX_PREFS) {
      entries.sort((a, b) => b[1] - a[1]);
      store.preserved = Object.fromEntries(entries.slice(0, MAX_PREFS));
    }
    localStorage.setItem(PREFS_KEY, JSON.stringify(store));
  } catch {
    // Ignore storage quota errors.
  }
}

export function markOutroPreserved(videoId: string): void {
  if (!videoId) return;
  const store = loadPrefs();
  store.preserved[videoId] = Date.now();
  savePrefs(store);
}

export function clearOutroPreserved(videoId: string): void {
  if (!videoId) return;
  const store = loadPrefs();
  if (videoId in store.preserved) {
    delete store.preserved[videoId];
    savePrefs(store);
  }
}

export function isOutroPreserved(videoId: string): boolean {
  if (!videoId) return false;
  const store = loadPrefs();
  return Boolean(store.preserved[videoId]);
}

function vocalLevelAt(vocals: readonly VocalWindow[] | undefined, timeSec: number): number {
  if (!vocals?.length) return 0;
  for (const w of vocals) {
    if (!w.curve.length || w.fps <= 0) continue;
    const end = w.startSec + w.curve.length / w.fps;
    if (timeSec >= w.startSec && timeSec <= end) {
      const idx = Math.min(w.curve.length - 1, Math.max(0, Math.floor((timeSec - w.startSec) * w.fps)));
      return w.curve[idx] ?? 0;
    }
  }
  return 0;
}

function tailVocalRatio(vocals: readonly VocalWindow[] | undefined, fromSec: number, toSec: number): number {
  if (!vocals?.length || toSec <= fromSec) return 0;
  let samples = 0;
  let active = 0;
  for (let t = fromSec; t <= toSec; t += 0.5) {
    samples++;
    if (vocalLevelAt(vocals, t) >= VOCAL_THRESHOLD) active++;
  }
  return samples > 0 ? active / samples : 0;
}

export function hasVocalOverlap(
  outVocals: readonly VocalWindow[] | undefined,
  outStartSec: number,
  inVocals: readonly VocalWindow[] | undefined,
  inStartSec: number,
  durationSec: number,
): boolean {
  if (!outVocals?.length || !inVocals?.length || durationSec <= 0) return false;
  for (let t = 0; t <= durationSec; t += 0.5) {
    if (vocalLevelAt(outVocals, outStartSec + t) >= VOCAL_THRESHOLD && vocalLevelAt(inVocals, inStartSec + t) >= VOCAL_THRESHOLD) {
      return true;
    }
  }
  return false;
}

export function classifyOutro(
  analysis: TrackAnalysis,
  effectiveEndSec: number = analysis.durationSec,
  mode: AutomixOutroMode = 'smart',
): OutroProfile {
  const endSec = Math.max(0, Math.min(analysis.durationSec, effectiveEndSec));
  const rescued = isOutroPreserved(analysis.fileKey);

  if (mode === 'full-outros' || rescued) {
    return {
      archetype: 'climactic',
      preserveOutro: true,
      mixOutAnchorSec: Math.max(0, endSec - 4),
      maxBlendBars: 4,
      reason: rescued ? 'Outro rescued by you' : 'Full outro preserved',
    };
  }

  if (mode === 'club-mix') {
    return {
      archetype: 'dj-percussive',
      preserveOutro: false,
      mixOutAnchorSec: Math.min(endSec, analysis.outroStartSec ?? endSec),
      maxBlendBars: null,
      reason: 'Club mix phrase blend',
    };
  }

  // Smart mode: Peak-End Rule + ITPRA closure-aware outro classification.
  const tailFrom = Math.max(0, endSec - 22);
  const vocalRatio = tailVocalRatio(analysis.vocals, tailFrom, Math.max(tailFrom, endSec - 2));

  const curve = analysis.energyCurve;
  let tailEnergy = analysis.energy;
  let bodyEnergy = analysis.energy;
  let energySlope = 0;
  if (curve.length >= 4) {
    const tailSlice = curve.slice(-3);
    const bodySlice = curve.slice(0, -3);
    tailEnergy = tailSlice.reduce((s, v) => s + v, 0) / tailSlice.length;
    bodyEnergy = bodySlice.reduce((s, v) => s + v, 0) / Math.max(1, bodySlice.length);
    energySlope = tailSlice[tailSlice.length - 1]! - tailSlice[0]!;
  }

  if (vocalRatio >= 0.28 || energySlope > 0.08 || (tailEnergy >= bodyEnergy * 0.95 && tailEnergy >= 0.52)) {
    return {
      archetype: 'climactic',
      preserveOutro: true,
      mixOutAnchorSec: Math.max(0, endSec - 5),
      maxBlendBars: 4,
      reason: vocalRatio >= 0.28 ? 'Outro protected (vocal coda)' : 'Outro protected (climactic ending)',
    };
  }

  if (curve.length >= 4 && energySlope < -0.25 && curve[curve.length - 1]! < 0.2) {
    return {
      archetype: 'cold-ending',
      preserveOutro: true,
      mixOutAnchorSec: Math.max(0, endSec - 2.5),
      maxBlendBars: 2,
      reason: 'Cold ending · clean handoff',
    };
  }

  if (curve.length >= 4 && energySlope < -0.14 && curve[curve.length - 1]! < 0.38) {
    return {
      archetype: 'fade-out',
      preserveOutro: true,
      mixOutAnchorSec: Math.max(0, endSec - 6),
      maxBlendBars: 4,
      reason: 'Fade-out decay preserved',
    };
  }

  return {
    archetype: 'dj-percussive',
    preserveOutro: false,
    mixOutAnchorSec: Math.min(endSec, analysis.outroStartSec ?? endSec),
    maxBlendBars: null,
    reason: 'Percussive outro · phrase blend',
  };
}
