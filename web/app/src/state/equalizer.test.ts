import { describe, expect, it, beforeEach } from 'vitest';
import {
  EQ_BANDS_HZ,
  EQ_PRESETS,
  EQ_RANGE_DB,
  initEqFilters,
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

  it('clamps band gains within ±EQ_RANGE_DB and ignores invalid indices', () => {
    const store = useEqualizer.getState();
    store.setBand(0, 99);
    store.setBand(1, -99);
    store.setBand(-1, 5);
    store.setBand(99, 5);

    expect(useEqualizer.getState().bands[0]).toBe(EQ_RANGE_DB);
    expect(useEqualizer.getState().bands[1]).toBe(-EQ_RANGE_DB);
    expect(useEqualizer.getState().bands).toHaveLength(7);
  });

  it('splices 7 BiquadFilterNodes between master and destination and updates smoothly', () => {
    const created: Array<{
      type: BiquadFilterType;
      frequency: { value: number };
      Q: { value: number };
      gain: { value: number; setTargetAtTime: (v: number, t: number, tc: number) => void };
      connect: (dest: unknown) => void;
    }> = [];
    const calls: Array<{ idx: number; v: number }> = [];
    const mockCtx = {
      currentTime: 10,
      destination: { id: 'dest' },
      createBiquadFilter: () => {
        const idx = created.length;
        const node = {
          type: 'peaking' as BiquadFilterType,
          frequency: { value: 0 },
          Q: { value: 0 },
          gain: {
            value: 0,
            setTargetAtTime: (v: number) => calls.push({ idx, v }),
          },
          connect: () => {},
        };
        created.push(node);
        return node;
      },
    } as unknown as AudioContext;

    const disconnected: unknown[] = [];
    const connected: unknown[] = [];
    const mockMaster = {
      disconnect: (d: unknown) => disconnected.push(d),
      connect: (d: unknown) => connected.push(d),
    } as unknown as GainNode;

    useEqualizer.getState().setEnabled(true);
    useEqualizer.getState().setBand(0, 4.5);
    initEqFilters(mockCtx, mockMaster);

    expect(created).toHaveLength(7);
    expect(created[0]!.type).toBe('lowshelf');
    expect(created[3]!.type).toBe('peaking');
    expect(created[6]!.type).toBe('highshelf');
    expect(created[0]!.gain.value).toBe(4.5);
    expect(disconnected).toContain(mockCtx.destination);
    expect(connected[0]).toBe(created[0]);

    useEqualizer.getState().setBand(2, -3);
    expect(calls.some((c) => c.idx === 2 && c.v === -3)).toBe(true);
  });
});
