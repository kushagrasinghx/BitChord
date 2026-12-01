/**
 * Web Equalizer – state store.
 *
 * Ports the Android app's 7-band manual equalizer from EqualizerPreset.kt and
 * EqualizerCurve.kt (bands at 60, 150, 400, 1000, 2500, 6000, 14000 Hz).
 * The first and last bands are low/high shelves; the rest are bells (Q = 1.0).
 *
 * The EQ nodes are inserted between the Web Audio graph's master GainNode and
 * ctx.destination, so they apply to the entire mix output at once.
 */

import { create } from 'zustand';

/** Band centre frequencies, in Hz.  Matches Android's EqLayout.MANUAL_BANDS_HZ. */
export const EQ_BANDS_HZ = [60, 150, 400, 1_000, 2_500, 6_000, 14_000] as const;
export const EQ_RANGE_DB = 12; // ±12 dB, same as Android
const EQ_Q = 1.0;

export type EqBands = [number, number, number, number, number, number, number];

export interface EqPreset {
  label: string;
  bands: EqBands;
}

/** Matches Android's EqualizerPreset enum, same values. */
export const EQ_PRESETS: EqPreset[] = [
  { label: 'Flat',          bands: [0,    0,    0,    0,    0,    0,    0   ] },
  { label: 'Acoustic',      bands: [3,    1.5,  0,    1.5,  2.5,  2,    1   ] },
  { label: 'Bass Boost',    bands: [6,    4,    1.5,  0,    0,    0,    0   ] },
  { label: 'Bass Cut',      bands: [-6,  -4,   -1.5,  0,    0,    0,    0   ] },
  { label: 'Vocal',         bands: [-3,  -1.5,  1,    3.5,  3,    1,   -1   ] },
  { label: 'Treble Boost',  bands: [0,    0,    0,    0,    1.5,  3.5,  5   ] },
  { label: 'Treble Cut',    bands: [0,    0,    0,    0,   -1.5, -3.5, -5   ] },
  { label: 'Loudness',      bands: [6,    3.5,  0,   -1.5, -1,   2,    5   ] },
  { label: 'Spoken Word',   bands: [-5,  -2.5,  1.5,  4,   3.5,  1.5, -2   ] },
  { label: 'Electronic',    bands: [5,    3,   -1,    0,    1,   3,    4   ] },
  { label: 'Rock',          bands: [4,    2.5, -1,   -1.5,  1,   3,    3.5  ] },
  { label: 'Hip-Hop',       bands: [6,    4,    0.5, -1,    0.5, 2,    2.5  ] },
  { label: 'Jazz',          bands: [3,    1.5,  0,    1,    1.5, 2,    2.5  ] },
  { label: 'Classical',     bands: [3,    2,    0,    0,    1,   2.5,  3   ] },
  { label: 'Small Speakers',bands: [5,    4,    2,    0.5,  0,  -1,   -2   ] },
  { label: 'Late Night',    bands: [3,    1,    0,    1.5,  1,  -1,   -3   ] },
];

export function matchPreset(bands: EqBands): string {
  const match = EQ_PRESETS.find((p) =>
    p.bands.every((v, i) => Math.abs(v - (bands[i] ?? 0)) < 0.05),
  );
  return match?.label ?? 'Custom';
}

// ---- Web Audio integration --------------------------------------------------

/** BiquadFilterNodes wired into the graph, one per band. Created once. */
let eqFilters: BiquadFilterNode[] | null = null;
/** AudioContext owning the EQ filter nodes, used for smooth gain automation. */
let eqCtx: AudioContext | null = null;

function clampGain(db: number): number {
  if (!Number.isFinite(db)) return 0;
  return Math.max(-EQ_RANGE_DB, Math.min(EQ_RANGE_DB, db));
}

function applyBands(bands: EqBands) {
  if (!eqFilters) return;
  const now = eqCtx?.currentTime;
  bands.forEach((db, i) => {
    const filter = eqFilters![i];
    if (!filter) return;
    if (now !== undefined) {
      filter.gain.setTargetAtTime(db, now, 0.015);
    } else {
      filter.gain.value = db;
    }
  });
}

// ---- Zustand store ----------------------------------------------------------

const STORAGE_KEY = 'bitchord:equalizer';

interface EqState {
  enabled: boolean;
  bands: EqBands;
  /** Name of the matching preset, or 'Custom'. */
  presetLabel: string;

  setEnabled: (on: boolean) => void;
  setBand: (index: number, db: number) => void;
  applyPreset: (preset: EqPreset) => void;
  reset: () => void;
}

function loadEq(): { enabled: boolean; bands: EqBands } {
  try {
    if (typeof localStorage === 'undefined') return { enabled: false, bands: [0, 0, 0, 0, 0, 0, 0] };
    const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<{ enabled: boolean; bands: unknown }>;
    const validBands =
      Array.isArray(raw.bands) && raw.bands.length === EQ_BANDS_HZ.length
        ? (raw.bands.map((v) => clampGain(Number(v))) as EqBands)
        : ([0, 0, 0, 0, 0, 0, 0] as EqBands);
    return {
      enabled: raw.enabled === true,
      bands: validBands,
    };
  } catch {
    return { enabled: false, bands: [0, 0, 0, 0, 0, 0, 0] };
  }
}

function saveEq(enabled: boolean, bands: EqBands) {
  try {
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({ enabled, bands }));
    }
  } catch {}
}

const loaded = loadEq();

export const useEqualizer = create<EqState>()((set, get) => ({
  enabled: loaded.enabled,
  bands: loaded.bands,
  presetLabel: matchPreset(loaded.bands),

  setEnabled(enabled) {
    set({ enabled });
    saveEq(enabled, get().bands);
    if (enabled) {
      applyBands(get().bands);
    } else {
      applyBands([0, 0, 0, 0, 0, 0, 0]);
    }
  },

  setBand(index, db) {
    if (index < 0 || index >= EQ_BANDS_HZ.length) return;
    const bands = [...get().bands] as EqBands;
    bands[index] = clampGain(db);
    const presetLabel = matchPreset(bands);
    set({ bands, presetLabel });
    saveEq(get().enabled, bands);
    if (get().enabled) applyBands(bands);
  },

  applyPreset(preset) {
    const bands = [...preset.bands] as EqBands;
    set({ bands, presetLabel: preset.label });
    saveEq(get().enabled, bands);
    if (get().enabled) applyBands(bands);
  },

  reset() {
    const bands: EqBands = [0, 0, 0, 0, 0, 0, 0];
    set({ bands, presetLabel: 'Flat' });
    saveEq(get().enabled, bands);
    if (get().enabled) applyBands(bands);
  },
}));

/**
 * Called by the audio engine after the Web Audio graph is created.
 * Inserts a 7-band EQ filter chain between master GainNode and ctx.destination.
 *
 * @param ctx   - The AudioContext from the automix graph
 * @param master - The master GainNode (already connected to ctx.destination)
 */
export function initEqFilters(ctx: AudioContext, master: GainNode): void {
  if (eqFilters) return; // already wired (should not happen, but guard)

  const filters: BiquadFilterNode[] = EQ_BANDS_HZ.map((hz, i) => {
    const f = ctx.createBiquadFilter();
    f.type =
      i === 0 ? 'lowshelf' : i === EQ_BANDS_HZ.length - 1 ? 'highshelf' : 'peaking';
    f.frequency.value = hz;
    f.Q.value = EQ_Q;
    f.gain.value = 0;
    return f;
  });

  // Chain the filter nodes: filter[0] → filter[1] → … → filter[6]
  for (let i = 0; i < filters.length - 1; i++) {
    filters[i]!.connect(filters[i + 1]!);
  }

  // Splice into the graph: master → eqChain[0] → … → eqChain[6] → destination
  master.disconnect(ctx.destination);
  master.connect(filters[0]!);
  filters[filters.length - 1]!.connect(ctx.destination);

  eqFilters = filters;
  eqCtx = ctx;

  // Apply saved state immediately without a click on graph startup.
  const { enabled, bands } = useEqualizer.getState();
  const target = enabled ? bands : ([0, 0, 0, 0, 0, 0, 0] as EqBands);
  target.forEach((db, i) => {
    if (filters[i]) filters[i]!.gain.value = db;
  });
}
