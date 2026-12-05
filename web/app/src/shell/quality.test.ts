import { describe, expect, it } from 'vitest';
import { qualityOf } from './quality';

const stream = (codec: string, extra: Partial<{ bitDepth: number; sampleRateHz: number; bitrateKbps: number }> = {}) => ({
  codec,
  itag: null,
  bitrateKbps: extra.bitrateKbps ?? null,
  sampleRateHz: extra.sampleRateHz ?? null,
  channels: 2,
  bitDepth: extra.bitDepth,
  mode: 'addon' as const,
  client: 'Unified',
});

describe('qualityOf (the phone badge)', () => {
  it('names CD-quality FLAC Lossless and past it Hi-Res Lossless', () => {
    expect(qualityOf(stream('FLAC', { bitDepth: 16, sampleRateHz: 44_100 }), false)).toBe('lossless');
    expect(qualityOf(stream('FLAC', { bitDepth: 24, sampleRateHz: 48_000 }), false)).toBe('hi-res');
    expect(qualityOf(stream('FLAC', { bitDepth: 16, sampleRateHz: 96_000 }), false)).toBe('hi-res');
  });
  it('calls 256 kbps+ lossy High quality, and says nothing for YouTube Opus', () => {
    expect(qualityOf(stream('MP3', { bitrateKbps: 320 }), false)).toBe('high');
    expect(qualityOf(stream('Opus', { bitrateKbps: 175 }), false)).toBe(null);
  });
  it('shows Upgrading quality over a lossy stream while a look runs, never over lossless', () => {
    expect(qualityOf(stream('Opus', { bitrateKbps: 175 }), true)).toBe('upgrading');
    expect(qualityOf(stream('FLAC', { bitDepth: 16 }), true)).toBe('lossless');
  });
  it('detects Dolby Atmos codecs directly', () => {
    expect(qualityOf(stream('eac3-joc', { bitrateKbps: 768 }), false)).toBe('dolby');
    expect(qualityOf(stream('Dolby Atmos'), false)).toBe('dolby');
  });
});
