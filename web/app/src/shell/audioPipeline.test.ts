import { describe, expect, it } from 'vitest';
import { buildAudioPipeline, calculateStageActivation, formatChannels, formatSampleRate, type AudioPipelineInput } from './audioPipeline';

const baseRuntime = {
  webAudioActive: true,
  audioContextState: 'running' as const,
  outputSampleRateHz: 48000,
  baseLatencyMs: 10,
  outputLatencyMs: 22,
  sinkId: 'default',
  bufferedAheadSec: 18.4,
  playbackRate: 1,
  deckGain: 1,
  spectralStatus: 'unknown' as const,
  hardwareSampleRateHz: null,
  hardwareDeviceName: null,
  exclusiveModeActive: false,
  dspBypassed: true,
  bitPerfectMode: false,
};

function makeInput(overrides: Partial<AudioPipelineInput> = {}): AudioPipelineInput {
  return {
    nowPlaying: {
      title: 'Test Track',
      stream: {
        codec: 'Opus',
        itag: '251',
        bitrateKbps: 140,
        sampleRateHz: 48000,
        channels: 2,
        bitDepth: null,
        mode: 'SABR',
        client: 'WEB_REMIX',
      },
      format: '251 opus 140kbps',
      loudnessDb: -7.2,
    },
    upgrading: false,
    runtime: baseRuntime,
    volume: 1,
    muted: false,
    crossfadeSec: 0,
    automix: false,
    automixBars: 8,
    mixing: false,
    outputDeviceLabel: 'Speakers (Realtek Audio)',
    platform: 'win32',
    isDesktop: true,
    ...overrides,
  };
}

describe('format helpers', () => {
  it('formats sample rates and channel counts accurately', () => {
    expect(formatSampleRate(44100)).toBe('44.1 kHz');
    expect(formatSampleRate(48000)).toBe('48.0 kHz');
    expect(formatSampleRate(96000)).toBe('96.0 kHz');
    expect(formatSampleRate(null)).toBe('—');
    expect(formatChannels(1)).toBe('Mono');
    expect(formatChannels(2)).toBe('Stereo');
    expect(formatChannels(6)).toBe('6 (Surround)');
  });
});

describe('buildAudioPipeline', () => {
  it('reports lossy YouTube playback honestly', () => {
    const model = buildAudioPipeline(makeInput());
    expect(model.subtitle).toBe('Opus · 48.0 kHz');
    expect(model.stages).toHaveLength(5);

    const track = model.stages[0]!.rows;
    expect(track.find((r) => r.label === 'Source')?.value).toBe('YouTube (WEB_REMIX)');
    expect(track.find((r) => r.label === 'Format')?.value).toBe('Opus (itag 251)');
    expect(track.find((r) => r.label === 'Bit depth')?.value).toBe('—');
    expect(track.find((r) => r.label === 'PCM rate')?.value).toBe('—');

    const resampler = model.stages[2]!.rows;
    expect(resampler.find((r) => r.label === 'I / O rate')?.value).toBe('48.0 kHz → 48.0 kHz');
    expect(resampler.find((r) => r.label === 'Quality')?.value).toBe('Passthrough');

    const dsp = model.stages[3]!.rows;
    expect(dsp.find((r) => r.label === 'Bit-exact')?.value).toBe('No — lossy compressed source');
    expect(dsp.find((r) => r.label === 'Latency')?.value).toBe('32 ms');
  });

  it('computes Hi-Res Lossless PCM rate and flags sample-rate mismatch', () => {
    const model = buildAudioPipeline(
      makeInput({
        nowPlaying: {
          title: 'Hi-Res Track',
          stream: {
            codec: 'FLAC',
            itag: null,
            bitrateKbps: 3120,
            sampleRateHz: 96000,
            channels: 2,
            bitDepth: 24,
            mode: 'addon',
            client: 'Tidal',
          },
          format: 'FLAC 24-bit 96 kHz',
          loudnessDb: null,
        },
      }),
    );

    expect(model.subtitle).toBe('Hi-Res Lossless · 24-bit · 96.0 kHz');
    const track = model.stages[0]!.rows;
    expect(track.find((r) => r.label === 'Bit depth')?.value).toBe('24-bit');
    expect(track.find((r) => r.label === 'PCM rate')?.value).toBe('4608 kbps');

    const resampler = model.stages[2]!.rows;
    expect(resampler.find((r) => r.label === 'Quality')?.value).toBe('Resampled');

    const dsp = model.stages[3]!.rows;
    expect(dsp.find((r) => r.label === 'Bit-exact')?.value).toBe('No — resampled (96.0 kHz → 48.0 kHz)');
  });

  it('reports digital volume reduction before shared-mixer caveat on matched lossless', () => {
    const model = buildAudioPipeline(
      makeInput({
        volume: 0.72,
        nowPlaying: {
          title: 'Matched Lossless',
          stream: {
            codec: 'FLAC',
            itag: null,
            bitrateKbps: 1411,
            sampleRateHz: 48000,
            channels: 2,
            bitDepth: 16,
            mode: 'addon',
            client: 'Qobuz',
          },
          format: null,
          loudnessDb: null,
        },
      }),
    );
    const dsp = model.stages[3]!.rows;
    expect(dsp.find((r) => r.label === 'Bit-exact')?.value).toBe('No — digital volume (72%)');
  });

  it('peaks node activation when the pulse passes the node center and stays 0 when paused', () => {
    expect(calculateStageActivation(100, 20, 300, 0.5, 0)).toBe(0);
    const midProgress = ((100 - 20) / (300 - 20)) * 0.85;
    const atNode = calculateStageActivation(100, 20, 300, midProgress, 1);
    const farFromNode = calculateStageActivation(260, 20, 300, midProgress, 1);
    expect(atNode).toBeGreaterThan(0.95);
    expect(farFromNode).toBe(0);
  });

  it('reports CoreAudio Exclusive Direct when bit-perfect and exclusive mode are active at matched rate', () => {
    const model = buildAudioPipeline(
      makeInput({
        runtime: {
          ...baseRuntime,
          outputSampleRateHz: 96000,
          hardwareSampleRateHz: 96000,
          hardwareDeviceName: 'FiiO K7 DAC',
          exclusiveModeActive: true,
          dspBypassed: true,
          bitPerfectMode: true,
        },
        dsp: {
          eqEnabled: true,
          eqPreset: 'harman',
          crossfeed: false,
          nightMode: false,
          vocalReduction: 0,
          bitPerfectMode: true,
        },
        platform: 'darwin',
        nowPlaying: {
          title: 'Master FLAC',
          stream: {
            codec: 'FLAC',
            itag: null,
            bitrateKbps: 3120,
            sampleRateHz: 96000,
            channels: 2,
            bitDepth: 24,
            mode: 'addon',
            client: 'Qobuz',
          },
          format: 'FLAC 24-bit / 96kHz',
          loudnessDb: null,
        },
      }),
    );

    const dsp = model.stages[3]!.rows;
    expect(dsp.find((r) => r.label === 'Bit-exact')?.value).toBe('Yes — CoreAudio Exclusive Direct');
    expect(dsp.find((r) => r.label === 'DSP')?.value).toBe('Bit-Perfect Bypass (Unity)');

    const output = model.stages[4]!.rows;
    expect(output.find((r) => r.label === 'Hardware DAC')?.value).toBe('FiiO K7 DAC · 96.0 kHz · Exclusive');
  });

  it('flags Web Audio SRC mismatch when AudioContext rate differs from hardware DAC rate', () => {
    const model = buildAudioPipeline(
      makeInput({
        runtime: {
          ...baseRuntime,
          webAudioActive: true,
          outputSampleRateHz: 48000,
          hardwareSampleRateHz: 96000,
          hardwareDeviceName: 'External DAC',
          dspBypassed: true,
          bitPerfectMode: false,
        },
        nowPlaying: {
          title: 'Hi-Res Track',
          stream: {
            codec: 'FLAC',
            itag: null,
            bitrateKbps: 3120,
            sampleRateHz: 96000,
            channels: 2,
            bitDepth: 24,
            mode: 'addon',
            client: 'Qobuz',
          },
          format: 'FLAC 24-bit / 96kHz',
          loudnessDb: null,
        },
      }),
    );

    const resampler = model.stages[2]!.rows;
    expect(resampler.find((r) => r.label === 'Type')?.value).toBe('Web Audio SRC');
    expect(resampler.find((r) => r.label === 'Quality')?.value).toBe('Resampled');

    const dsp = model.stages[3]!.rows;
    expect(dsp.find((r) => r.label === 'Bit-exact')?.value).toBe('No — Web Audio SRC (48.0 kHz → 96.0 kHz)');
  });
});
