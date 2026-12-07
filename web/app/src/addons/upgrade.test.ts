import { describe, expect, it } from 'vitest';
import { sameRecording, targetDuration, worthSwapping } from './upgrade';

const flac = { codec: 'flac', kbps: null, sampleRateHz: 44_100, bitDepth: 16 };
const mp3 = (kbps: number) => ({ codec: 'mp3', kbps, sampleRateHz: null, bitDepth: null });

describe('worthSwapping (SourceResolver.worthSwapping)', () => {
  it('always swaps to lossless', () => {
    expect(worthSwapping(flac, 141)).toBe(true);
    expect(worthSwapping(flac, null)).toBe(true);
  });
  it('needs 96 kbps over a lossy stream', () => {
    expect(worthSwapping(mp3(320), 141)).toBe(true);
    expect(worthSwapping(mp3(192), 141)).toBe(false);
  });
  it('an unknown bitrate on either side is a no', () => {
    expect(worthSwapping({ codec: null, kbps: null, sampleRateHz: null, bitDepth: null }, 141)).toBe(false);
    expect(worthSwapping(mp3(320), null)).toBe(false);
  });
});

describe('sameRecording', () => {
  it('holds runtimes to the tolerance, and unknown is a no', () => {
    expect(sameRecording(228, 225, 5)).toBe(true);
    expect(sameRecording(228, 225, 2)).toBe(false);
    expect(sameRecording(null, 225, 5)).toBe(false);
  });
});

describe('targetDuration (effectiveTargetDuration)', () => {
  it('follows what is playing unless it is a different edit entirely', () => {
    expect(targetDuration(302, 300)).toBe(300);
    expect(targetDuration(302, 209)).toBe(302);
    expect(targetDuration(null, 209)).toBe(209);
    expect(targetDuration(302, null)).toBe(302);
  });
});
