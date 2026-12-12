import { describe, expect, it, vi } from 'vitest';
vi.mock('signalsmith-stretch', () => ({ default: vi.fn() }));
import type { TrackAnalysis } from '../analysis/types';
import { classifyOutro, clearOutroPreserved, isOutroPreserved, markOutroPreserved } from '../analysis/outroClassifier';
import { AutoDJ, shouldGaplessAlbumTransition } from './autodj';
import { findActiveAudioBounds, planLoopMix, type PcmRegion } from './loopMix';
import { isHarmonicCompatible, plannedBars, scheduleTransition, stretchAllowed } from './transition-scheduler';
import type { Deck } from './deck';

const CLEAR = { out: [] as [number, number][], in: [] as [number, number][] };
const SR = 1000;

function buffer(durationSec: number, quiet: [number, number][] = []): PcmRegion {
  const data = new Float32Array(Math.round(durationSec * SR)).map((_, i) => {
    const t = i / SR;
    return quiet.some(([a, b]) => t >= a && t < b) ? 0.001 : 0.3;
  });
  return { duration: durationSec, sampleRate: SR, startSec: 0, channels: [data] };
}

function analysis(
  key: string,
  bpm: number,
  durationSec: number,
  camelot: TrackAnalysis['camelot'] = null,
  keyConfidence = 0,
): TrackAnalysis {
  return {
    fileKey: key,
    path: '',
    tags: { title: key, artist: '' },
    durationSec,
    bpm,
    beatIntervalSec: 60 / bpm,
    firstDownbeatSec: 0.5,
    gridConfidence: 0.8,
    camelot,
    keyName: null,
    keyConfidence,
    energy: 0.5,
    energyCurve: [],
    introEndSec: 0,
    outroStartSec: durationSec,
    analysisVersion: 8,
    vocals: [],
  };
}

describe('shouldGaplessAlbumTransition', () => {
  it('returns true for consecutive tracks from the same album played in order', () => {
    expect(
      shouldGaplessAlbumTransition(
        { videoId: 'a', title: 'Track 1', artist: 'Artist', albumId: 'alb1', trackIndex: 0, sourceType: 'album', shuffled: false },
        { videoId: 'b', title: 'Track 2', artist: 'Artist', albumId: 'alb1', trackIndex: 1, sourceType: 'album', shuffled: false },
      ),
    ).toBe(true);
  });

  it('returns false when shuffled or non-consecutive or different albums', () => {
    expect(
      shouldGaplessAlbumTransition(
        { videoId: 'a', title: 'Track 1', artist: 'Artist', albumId: 'alb1', trackIndex: 0, sourceType: 'album', shuffled: true },
        { videoId: 'b', title: 'Track 2', artist: 'Artist', albumId: 'alb1', trackIndex: 1, sourceType: 'album', shuffled: true },
      ),
    ).toBe(false);
    expect(
      shouldGaplessAlbumTransition(
        { videoId: 'a', title: 'Track 1', artist: 'Artist', albumId: 'alb1', trackIndex: 0, sourceType: 'album' },
        { videoId: 'c', title: 'Track 3', artist: 'Artist', albumId: 'alb1', trackIndex: 2, sourceType: 'album' },
      ),
    ).toBe(false);
    expect(
      shouldGaplessAlbumTransition(
        { videoId: 'a', title: 'Track 1', artist: 'Artist', albumId: 'alb1', trackIndex: 0, sourceType: 'album' },
        { videoId: 'b', title: 'Track 2', artist: 'Artist', albumId: 'alb2', trackIndex: 1, sourceType: 'album' },
      ),
    ).toBe(false);
  });
});

describe('tempo and harmonic gates', () => {
  it('caps tempo stretch at ±12%', () => {
    expect(stretchAllowed(1.12)).toBe(true);
    expect(stretchAllowed(0.88)).toBe(true);
    expect(stretchAllowed(1.15)).toBe(false);
    expect(stretchAllowed(0.85)).toBe(false);
  });

  it('enforces Camelot compatibility when keyConfidence >= 0.4', () => {
    expect(isHarmonicCompatible({ camelot: { num: 8, letter: 'A' }, keyConfidence: 0.7 }, { camelot: { num: 9, letter: 'A' }, keyConfidence: 0.7 }).ok).toBe(true);
    expect(isHarmonicCompatible({ camelot: { num: 8, letter: 'A' }, keyConfidence: 0.7 }, { camelot: { num: 8, letter: 'B' }, keyConfidence: 0.7 }).ok).toBe(true);
    expect(isHarmonicCompatible({ camelot: { num: 8, letter: 'A' }, keyConfidence: 0.7 }, { camelot: { num: 2, letter: 'B' }, keyConfidence: 0.7 }).ok).toBe(false);
    // Low confidence bypasses the harmonic gate
    expect(isHarmonicCompatible({ camelot: { num: 8, letter: 'A' }, keyConfidence: 0.2 }, { camelot: { num: 2, letter: 'B' }, keyConfidence: 0.7 }).ok).toBe(true);
  });

  it('rejects loop mixes when tempo gap > 12% or keys clash', () => {
    expect(planLoopMix(analysis('out', 100, 200), buffer(200), analysis('in', 130, 180), buffer(180), 0, CLEAR, 0.12)).toBeNull();
    expect(
      planLoopMix(
        analysis('out', 120, 200, { num: 8, letter: 'A' }, 0.8),
        buffer(200),
        analysis('in', 120, 180, { num: 2, letter: 'B' }, 0.8),
        buffer(180),
        0,
        CLEAR,
      ),
    ).toBeNull();
  });
});

describe('findActiveAudioBounds', () => {
  it('trims leading and trailing dead silence (< -40 dB)', () => {
    const region = buffer(20, [[0, 3], [17, 20]]);
    const bounds = findActiveAudioBounds(region);
    expect(bounds.startSec).toBeCloseTo(3, 1);
    expect(bounds.endSec).toBeCloseTo(17, 1);
  });
});

describe('outro classification & vocal overlap protection', () => {
  it('protects vocal codas and climactic endings in smart mode', () => {
    const vocalCoda = analysis('vocal-coda', 120, 200);
    vocalCoda.vocals = [{ startSec: 180, fps: 2, curve: new Array(36).fill(0.8) }];
    const profile = classifyOutro(vocalCoda, 200, 'smart');
    expect(profile.archetype).toBe('climactic');
    expect(profile.preserveOutro).toBe(true);
    expect(profile.maxBlendBars).toBe(4);
    expect(plannedBars(16, vocalCoda, analysis('next', 120, 180), 1, 'smart')).toBe(4);
  });

  it('allows full 16-bar blends for percussive outros and club-mix mode', () => {
    const percussive = analysis('club', 124, 210);
    percussive.energyCurve = [0.6, 0.7, 0.75, 0.5, 0.45, 0.42];
    const smart = classifyOutro(percussive, 210, 'smart');
    expect(smart.archetype).toBe('dj-percussive');
    expect(smart.preserveOutro).toBe(false);
    expect(plannedBars(16, percussive, analysis('next', 124, 180), 1, 'smart')).toBe(16);

    const club = classifyOutro(percussive, 210, 'club-mix');
    expect(club.preserveOutro).toBe(false);
    expect(club.maxBlendBars).toBeNull();
  });

  it('detects fade-outs and cold endings', () => {
    const fadeOut = analysis('fade', 110, 200);
    fadeOut.energyCurve = [0.6, 0.6, 0.6, 0.5, 0.35, 0.25];
    const fadeProfile = classifyOutro(fadeOut, 200, 'smart');
    expect(fadeProfile.archetype).toBe('fade-out');
    expect(fadeProfile.preserveOutro).toBe(true);

    const cold = analysis('cold', 110, 200);
    cold.energyCurve = [0.6, 0.6, 0.6, 0.5, 0.25, 0.1];
    const coldProfile = classifyOutro(cold, 200, 'smart');
    expect(coldProfile.archetype).toBe('cold-ending');
    expect(coldProfile.maxBlendBars).toBe(2);
  });

  it('persists outro rescue preferences via localStorage', () => {
    const store = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => store.set(k, v),
      removeItem: (k: string) => store.delete(k),
    });
    try {
      clearOutroPreserved('vid-rescue');
      expect(isOutroPreserved('vid-rescue')).toBe(false);
      markOutroPreserved('vid-rescue');
      expect(isOutroPreserved('vid-rescue')).toBe(true);
      const track = analysis('vid-rescue', 124, 210);
      track.energyCurve = [0.6, 0.6, 0.5, 0.45, 0.44, 0.42];
      expect(classifyOutro(track, 210, 'smart').preserveOutro).toBe(true);
      expect(classifyOutro(track, 210, 'smart').reason).toBe('Outro rescued by you');
      clearOutroPreserved('vid-rescue');
      expect(isOutroPreserved('vid-rescue')).toBe(false);
    } finally {
      vi.unstubAllGlobals();
    }
  });
});

function stubDeck(ctxTime = 10): Deck {
  const param = () => ({
    cancelScheduledValues: vi.fn(),
    setValueAtTime: vi.fn(),
    linearRampToValueAtTime: vi.fn(),
    exponentialRampToValueAtTime: vi.fn(),
    setValueCurveAtTime: vi.fn(),
  });
  return {
    ctx: { currentTime: ctxTime } as unknown as AudioContext,
    scheduleAhead: 0.2,
    expectedTrackTime: 180,
    timeline: { rateAt: () => 1, ctxTimeAt: () => ctxTime + 1, trackTimeAt: () => 180 },
    gain: { gain: param() },
    eq: { setGainAt: vi.fn(), rampGain: vi.fn(), reset: vi.fn() },
    sweep: { highpass: { frequency: param() }, lowpass: { frequency: param() } },
    playAt: vi.fn(),
    pauseAt: vi.fn(),
    setVolume: vi.fn(),
    setRate: vi.fn(),
    resetSweep: vi.fn(),
  } as unknown as Deck;
}

describe('fallback outro durations & AutoDJ outroMode invalidation', () => {
  it('shortens fallback crossfade for cold endings and full-outros mode', () => {
    const cold = analysis('cold-fb', 120, 200);
    cold.gridConfidence = 0;
    cold.energyCurve = [0.6, 0.6, 0.6, 0.5, 0.25, 0.1];
    const next = analysis('next-fb', 120, 180);

    const coldPlan = scheduleTransition({
      from: stubDeck(),
      to: stubDeck(),
      fromAnalysis: cold,
      toAnalysis: next,
      bars: 16,
      outroMode: 'smart',
    });
    expect(coldPlan.style).toBe('crossfade');
    expect(coldPlan.durationSec).toBe(4);

    const percussive = analysis('club-fb', 120, 200);
    percussive.gridConfidence = 0;
    percussive.energyCurve = [0.6, 0.6, 0.5, 0.45, 0.44, 0.42];
    const fullPlan = scheduleTransition({
      from: stubDeck(),
      to: stubDeck(),
      fromAnalysis: percussive,
      toAnalysis: next,
      bars: 16,
      outroMode: 'full-outros',
    });
    expect(fullPlan.durationSec).toBe(6);
  });

  it('clears cached window when AutoDJ outroMode changes mid-track', () => {
    const updates: Array<unknown> = [];
    const dj = new AutoDJ(
      {
        ctx: { currentTime: 0 } as unknown as AudioContext,
        front: () => stubDeck(),
        back: () => stubDeck(),
        current: () => null,
        next: () => null,
        loadBack: async () => false,
        handoff: () => {},
        finished: () => {},
        loopDecks: async () => {
          throw new Error('unused');
        },
        sungSpans: async () => null,
        hold: () => {},
      },
      (snap) => updates.push(snap),
    );
    dj.outroMode = 'club-mix';
    expect(dj.outroMode).toBe('club-mix');
    expect(updates.length).toBe(1);
    dj.outroMode = 'club-mix';
    expect(updates.length).toBe(1);
  });
});
