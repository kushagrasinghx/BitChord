import { describe, expect, it, beforeEach } from 'vitest';
import {
  EQ_BANDS_HZ,
  EQ_PRESETS,
  EQ_RANGE_DB,
  matchPreset,
  useEqualizer,
  type EqBands,
} from './equalizer';

describe('equalizer state and presets', () => {
  beforeEach(() => {
    useEqualizer.getState().reset();
    useEqualizer.getState().setEnabled(false);
  });

  it('defines 7 frequency bands matching Android EqLayout', () => {
    expect(EQ_BANDS_HZ).toHaveLength(7);
    expect(EQ_BANDS_HZ).toEqual([60, 150, 400, 1000, 2500, 6000, 14000]);
    expect(EQ_RANGE_DB).toBe(12);
  });

  it('provides 16 presets with 7 bands each within range', () => {
    expect(EQ_PRESETS).toHaveLength(16);
    for (const preset of EQ_PRESETS) {
      expect(preset.bands).toHaveLength(7);
      for (const band of preset.bands) {
        expect(band).toBeGreaterThanOrEqual(-EQ_RANGE_DB);
        expect(band).toBeLessThanOrEqual(EQ_RANGE_DB);
      }
    }
  });

  it('matches presets accurately by frequency gains', () => {
    const flat: EqBands = [0, 0, 0, 0, 0, 0, 0];
    expect(matchPreset(flat)).toBe('Flat');

    const bassBoost: EqBands = [6, 4, 1.5, 0, 0, 0, 0];
    expect(matchPreset(bassBoost)).toBe('Bass Boost');

    const custom: EqBands = [3.5, 1.2, -0.5, 2.0, 0, 0, 0];
    expect(matchPreset(custom)).toBe('Custom');
  });

  it('updates individual band gains and detects custom preset', () => {
    const store = useEqualizer.getState();
    store.setEnabled(true);
    expect(useEqualizer.getState().enabled).toBe(true);

    store.setBand(0, 5.0);
    expect(useEqualizer.getState().bands[0]).toBe(5.0);
    expect(useEqualizer.getState().presetLabel).toBe('Custom');
  });

  it('applies a preset and updates presetLabel and bands', () => {
    const store = useEqualizer.getState();
    const rock = EQ_PRESETS.find((p) => p.label === 'Rock')!;
    expect(rock).toBeDefined();

    store.applyPreset(rock);
    expect(useEqualizer.getState().presetLabel).toBe('Rock');
    expect(useEqualizer.getState().bands).toEqual(rock.bands);
  });

  it('resets to Flat', () => {
    const store = useEqualizer.getState();
    store.setBand(2, 4.0);
    expect(useEqualizer.getState().bands[2]).toBe(4.0);

    store.reset();
    expect(useEqualizer.getState().bands).toEqual([0, 0, 0, 0, 0, 0, 0]);
    expect(useEqualizer.getState().presetLabel).toBe('Flat');
  });
});
