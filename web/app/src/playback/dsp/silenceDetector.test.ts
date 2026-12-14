import { describe, expect, it } from 'vitest';
import { computeRmsDbfs, SilenceDetector } from './silenceDetector';

describe('SilenceDetector', () => {
  it('computes -120 dBFS for zero samples and ~0 dBFS for full-scale', () => {
    expect(computeRmsDbfs(new Float32Array(256))).toBe(-120);
    const full = new Float32Array(256).fill(1);
    expect(computeRmsDbfs(full)).toBeCloseTo(0, 2);
  });

  it('enters skip mode after sustained silence and exits immediately on signal', () => {
    const detector = new SilenceDetector();
    const silence = new Float32Array(128).fill(0);
    const signal = new Float32Array(128).fill(0.1);

    expect(detector.update(silence, 0)).toBe(false);
    expect(detector.update(silence, 200)).toBe(false);
    expect(detector.update(silence, 400)).toBe(true);
    expect(detector.isSkipping).toBe(true);

    // Audio returns -> immediately exits skip mode
    expect(detector.update(signal, 450)).toBe(false);
    expect(detector.isSkipping).toBe(false);
  });

  it('resets hold timer on brief audio', () => {
    const detector = new SilenceDetector();
    const silence = new Float32Array(128).fill(0);
    const signal = new Float32Array(128).fill(0.05);

    expect(detector.update(silence, 0)).toBe(false);
    expect(detector.update(signal, 250)).toBe(false);
    expect(detector.update(silence, 300)).toBe(false);
    expect(detector.update(silence, 550)).toBe(false);
    expect(detector.update(silence, 700)).toBe(true);
  });
});
