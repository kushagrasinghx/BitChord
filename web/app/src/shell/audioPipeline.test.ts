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

  it('reports Bit-Exact WASAPI Exclusive hardware pass-through when exclusive mode drives a lossless stream', () => {
    const model = buildAudioPipeline(
      makeInput({
        nowPlaying: {
          title: 'Hi-Res Track',
          stream: {
            codec: 'FLAC',
            itag: null,
            bitrateKbps: 2800,
            sampleRateHz: 96000,
            channels: 2,
            bitDepth: 24,
            mode: 'addon',
            client: 'Lossless Addon',
          },
          format: 'FLAC 24-bit / 96kHz',
          loudnessDb: null,
        },
        volume: 0.4,
        crossfadeSec: 6,
        runtime: {
          ...baseRuntime,
          webAudioActive: false,
          outputSampleRateHz: 96000,
          exclusive: {
            active: true,
            paused: false,
            ended: false,
            deviceLost: false,
            deviceId: 'usb-dac',
            deviceName: 'Speakers (Topping DX3 Pro+)',
            currentTimeSec: 12,
            durationSec: 210,
            sourceSampleRateHz: 96000,
            sourceBitDepth: 24,
            sourceChannels: 2,
            outputSampleRateHz: 96000,
            outputBitDepth: 24,
            outputContainerBits: 32,
            bufferFrames: 960,
            latencyMs: 10,
            error: '',
          },
        },
      }),
    );

    const decoder = model.stages.find((s) => s.id === 'decoder')!;
    const resampler = model.stages.find((s) => s.id === 'resampler')!;
    const dsp = model.stages.find((s) => s.id === 'dsp')!;
    const output = model.stages.find((s) => s.id === 'output')!;

    expect(decoder.rows.find((r) => r.label === 'Decoder')?.value).toBe('Windows Media Foundation (Native)');
    expect(resampler.rows.find((r) => r.label === 'Quality')).toEqual({
      label: 'Quality',
      value: 'Bit-Exact Pass-through',
      accent: 'good',
    });
    expect(dsp.rows.find((r) => r.label === 'Output gain')?.value).toBe('Bypassed (Unity 100%)');
    expect(dsp.rows.find((r) => r.label === 'Output API')?.value).toBe('WASAPI Exclusive');
    expect(dsp.rows.find((r) => r.label === 'Bit-exact')).toEqual({
      label: 'Bit-exact',
      value: 'Yes — WASAPI Exclusive (24-bit · 96.0 kHz)',
      accent: 'good',
    });
    expect(output.rows.find((r) => r.label === 'Device')?.value).toBe('Speakers (Topping DX3 Pro+)');
    expect(output.rows.find((r) => r.label === 'Transport')?.value).toBe('Windows WASAPI Exclusive · Direct Hardware');
  });

  it('reports Core Audio Hog Mode on macOS and ALSA Direct PCM on Linux', () => {
    const exclusiveBase = {
      active: true,
      paused: false,
      ended: false,
      deviceLost: false,
      deviceId: 'hw:1,0',
      deviceName: 'Topping DX3 Pro+',
      currentTimeSec: 12,
      durationSec: 210,
      sourceSampleRateHz: 192000,
      sourceBitDepth: 24,
      sourceChannels: 2,
      outputSampleRateHz: 192000,
      outputBitDepth: 24,
      outputContainerBits: 32,
      bufferFrames: 1024,
      latencyMs: 8,
      error: '',
    };
    const stream = {
      codec: 'FLAC',
      itag: null,
      bitrateKbps: 5200,
      sampleRateHz: 192000,
      channels: 2,
      bitDepth: 24,
      mode: 'addon' as const,
      client: 'Lossless Addon',
    };

    const mac = buildAudioPipeline(
      makeInput({
        platform: 'darwin',
        nowPlaying: { title: 'Hi-Res Track', stream, format: 'FLAC', loudnessDb: null },
        runtime: { ...baseRuntime, webAudioActive: false, outputSampleRateHz: 192000, exclusive: exclusiveBase },
      }),
    );
    expect(mac.stages.find((s) => s.id === 'decoder')!.rows.find((r) => r.label === 'Decoder')?.value).toBe(
      'Core Audio / AudioToolbox (Native)',
    );
    expect(mac.stages.find((s) => s.id === 'dsp')!.rows.find((r) => r.label === 'Output API')?.value).toBe('Core Audio Hog Mode');
    expect(mac.stages.find((s) => s.id === 'output')!.rows.find((r) => r.label === 'Transport')?.value).toBe(
      'macOS Core Audio Hog Mode · Direct Hardware',
    );

    const linux = buildAudioPipeline(
      makeInput({
        platform: 'linux',
        nowPlaying: { title: 'Hi-Res Track', stream, format: 'FLAC', loudnessDb: null },
        runtime: { ...baseRuntime, webAudioActive: false, outputSampleRateHz: 192000, exclusive: exclusiveBase },
      }),
    );
    expect(linux.stages.find((s) => s.id === 'decoder')!.rows.find((r) => r.label === 'Decoder')?.value).toBe(
      'ALSA Hardware PCM / FFmpeg',
    );
    expect(linux.stages.find((s) => s.id === 'dsp')!.rows.find((r) => r.label === 'Output API')?.value).toBe('ALSA Direct PCM');
    expect(linux.stages.find((s) => s.id === 'output')!.rows.find((r) => r.label === 'Transport')?.value).toBe(
      'Linux ALSA Direct PCM · Direct Hardware',
    );
  });
});
