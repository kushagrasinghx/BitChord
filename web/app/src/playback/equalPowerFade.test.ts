import { describe, expect, it } from 'vitest';
import { equalPowerCrossfade } from './equalPowerFade';

describe('equalPowerCrossfade', () => {
  it('clamps u(t) to [0, 1] and hits exact endpoint gains', () => {
    expect(equalPowerCrossfade(9.5, 10, 0.75)).toEqual({ u: 0, gainA: 1, gainB: 0 });
    expect(equalPowerCrossfade(10, 10, 0.75)).toEqual({ u: 0, gainA: 1, gainB: 0 });
    expect(equalPowerCrossfade(10.75, 10, 0.75)).toEqual({ u: 1, gainA: 0, gainB: 1 });
    expect(equalPowerCrossfade(12, 10, 0.75)).toEqual({ u: 1, gainA: 0, gainB: 1 });
  });

  it('preserves constant total signal power G_A^2 + G_B^2 = 1 across the transition', () => {
    const t0 = 25;
    const duration = 0.8;
    for (const frac of [0.1, 0.25, 0.5, 0.75, 0.9]) {
      const { u, gainA, gainB } = equalPowerCrossfade(t0 + duration * frac, t0, duration);
      expect(u).toBeCloseTo(frac, 6);
      expect(gainA * gainA + gainB * gainB).toBeCloseTo(1, 6);
    }

    const mid = equalPowerCrossfade(t0 + duration * 0.5, t0, duration);
    expect(mid.gainA).toBeCloseTo(Math.SQRT1_2, 6);
    expect(mid.gainB).toBeCloseTo(Math.SQRT1_2, 6);
  });

  it('completes immediately when transition duration is non-positive', () => {
    expect(equalPowerCrossfade(5, 5, 0)).toEqual({ u: 1, gainA: 0, gainB: 1 });
    expect(equalPowerCrossfade(5, 5, -1)).toEqual({ u: 1, gainA: 0, gainB: 1 });
  });
});
