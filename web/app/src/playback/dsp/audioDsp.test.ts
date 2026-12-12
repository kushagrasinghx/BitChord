import { describe, expect, it } from 'vitest';
import {
  clampEqGainDb,
  DEFAULT_DSP_SETTINGS,
  EQ_BAND_FREQUENCIES,
  EQ_PRESETS,
  isDspActive,
  isDspBypassed,
  normalizeEqBands,
  presetBandsFor,
} from './audioDsp';

describe('audioDsp', () => {
  it('exposes 10 standard octave EQ bands and valid presets', () => {
    expect(EQ_BAND_FREQUENCIES).toHaveLength(10);
    for (const preset of EQ_PRESETS) {
      expect(preset.bands).toHaveLength(10);
      for (const db of preset.bands) {
        expect(db).toBeGreaterThanOrEqual(-12);
        expect(db).toBeLessThanOrEqual(12);
      }
    }
  });

  it('clamps and normalizes EQ gains to 0.5 dB steps within [-12, 12]', () => {
    expect(clampEqGainDb(25)).toBe(12);
    expect(clampEqGainDb(-20)).toBe(-12);
    expect(clampEqGainDb(1.3)).toBe(1.5);
    expect(clampEqGainDb(Number.NaN)).toBe(0);
    expect(normalizeEqBands([20, -20])).toEqual([12, -12, 0, 0, 0, 0, 0, 0, 0, 0]);
  });

  it('returns preset curves and detects active DSP state accurately', () => {
    expect(presetBandsFor('airpods-max')).toHaveLength(10);
    expect(isDspActive(DEFAULT_DSP_SETTINGS)).toBe(false);
    expect(isDspBypassed(DEFAULT_DSP_SETTINGS)).toBe(true);
    expect(isDspActive({ ...DEFAULT_DSP_SETTINGS, eqEnabled: true })).toBe(true);
    expect(isDspBypassed({ ...DEFAULT_DSP_SETTINGS, eqEnabled: true })).toBe(false);
    expect(isDspActive({ ...DEFAULT_DSP_SETTINGS, eqEnabled: true, bitPerfect: true })).toBe(false);
    expect(isDspBypassed({ ...DEFAULT_DSP_SETTINGS, eqEnabled: true, bitPerfect: true })).toBe(true);
    expect(isDspActive({ ...DEFAULT_DSP_SETTINGS, crossfeed: true })).toBe(true);
    expect(isDspActive({ ...DEFAULT_DSP_SETTINGS, spatialStage: true })).toBe(true);
    expect(isDspActive({ ...DEFAULT_DSP_SETTINGS, nightMode: true })).toBe(true);
    expect(isDspActive({ ...DEFAULT_DSP_SETTINGS, vocalReduction: 0.5 })).toBe(true);
  });
});
