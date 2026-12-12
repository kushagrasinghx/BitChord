import { describe, expect, it } from 'vitest';
import { analyzeSpectrumRolloff, computeRmsDbfs, isDeadAirSamples, StreamQualityMonitor } from './qualityCheck';

describe('analyzeSpectrumRolloff', () => {
  it('flags brick-wall 16 kHz roll-off when mid-highs are active', () => {
    const bins = new Uint8Array(128);
    // 48 kHz sample rate -> 24 kHz Nyquist -> 187.5 Hz/bin
    for (let i = 0; i < bins.length; i++) {
      const freq = (i + 0.5) * (24_000 / 128);
      if (freq >= 6_000 && freq <= 12_000) bins[i] = 110;
      else if (freq >= 16_500 && freq <= 20_000) bins[i] = 1;
    }
    expect(analyzeSpectrumRolloff(bins, 48_000)).toBe('upsampled');
  });

  it('marks full-bandwidth when upper treble is present', () => {
    const bins = new Uint8Array(128);
    for (let i = 0; i < bins.length; i++) {
      const freq = (i + 0.5) * (24_000 / 128);
      if (freq >= 6_000 && freq <= 12_000) bins[i] = 110;
      else if (freq >= 16_500 && freq <= 20_000) bins[i] = 28;
    }
    expect(analyzeSpectrumRolloff(bins, 48_000)).toBe('full-bandwidth');
  });

  it('returns quiet during soft passages', () => {
    const bins = new Uint8Array(128).fill(10);
    expect(analyzeSpectrumRolloff(bins, 48_000)).toBe('quiet');
  });
});

describe('dead-air RMS detection', () => {
  it('detects -85 dBFS silence and ignores normal audio', () => {
    const silent = new Float32Array(256).fill(0);
    expect(computeRmsDbfs(silent)).toBe(-120);
    expect(isDeadAirSamples(silent)).toBe(true);

    const active = new Float32Array(256).fill(0.05);
    expect(computeRmsDbfs(active)).toBeGreaterThan(-30);
    expect(isDeadAirSamples(active)).toBe(false);
  });
});

describe('StreamQualityMonitor', () => {
  it('triggers deadAirDetected after 4 consecutive silent samples while playing', () => {
    const monitor = new StreamQualityMonitor();
    monitor.reset(true);
    const fakeAnalyser = {
      frequencyBinCount: 128,
      fftSize: 256,
      getFloatTimeDomainData: (buf: Float32Array) => buf.fill(0),
      getByteFrequencyData: (buf: Uint8Array) => buf.fill(0),
    } as unknown as AnalyserNode;

    for (let i = 0; i < 3; i++) {
      expect(monitor.sample(fakeAnalyser, 48_000, true).deadAirDetected).toBe(false);
    }
    expect(monitor.sample(fakeAnalyser, 48_000, true).deadAirDetected).toBe(true);
  });
});
