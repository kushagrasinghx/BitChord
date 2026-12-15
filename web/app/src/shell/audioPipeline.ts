import { fallbackExclusiveCapabilities } from '@/desktop';
import { qualityOf } from '@/shell/quality';
import type { AudioPipelineRuntime, NowPlaying } from '@/state/player';

export interface PipelineRow {
  label: string;
  value: string;
  accent?: 'good' | 'muted';
}

export type PipelineStageId = 'track' | 'decoder' | 'resampler' | 'dsp' | 'output';

export interface PipelineStage {
  id: PipelineStageId;
  title: string;
  rows: PipelineRow[];
}

export interface AudioPipelineModel {
  subtitle: string;
  stages: PipelineStage[];
}

export interface AudioPipelineInput {
  nowPlaying: Pick<NowPlaying, 'title' | 'stream' | 'format' | 'loudnessDb'> | null;
  upgrading: boolean;
  runtime: AudioPipelineRuntime;
  volume: number;
  muted: boolean;
  crossfadeSec: number;
  automix: boolean;
  automixBars: number;
  mixing: boolean;
  outputDeviceLabel: string | null;
  platform: string | null;
  isDesktop: boolean;
}

const LOSSLESS_CODECS = new Set(['FLAC', 'ALAC', 'WAV', 'PCM', 'AIFF', 'DSD', 'MLP', 'TRUEHD']);

export function formatSampleRate(hz: number | null | undefined): string {
  if (!hz || !Number.isFinite(hz) || hz <= 0) return '—';
  const khz = hz / 1000;
  return Number.isInteger(khz) ? `${khz}.0 kHz` : `${khz.toFixed(1)} kHz`;
}

export function formatChannels(channels: number | null | undefined): string {
  if (!channels || !Number.isFinite(channels) || channels <= 0) return '—';
  if (channels === 1) return 'Mono';
  if (channels === 2) return 'Stereo';
  return `${channels} (Surround)`;
}

export function isLosslessCodec(codec: string | null | undefined, bitDepth: number | null | undefined): boolean {
  if (typeof bitDepth === 'number' && bitDepth > 0) return true;
  if (!codec) return false;
  return LOSSLESS_CODECS.has(codec.trim().toUpperCase());
}

function transportLabel(isDesktop: boolean, platform: string | null): string {
  if (!isDesktop) return 'Browser Audio';
  switch (platform) {
    case 'win32':
      return 'Electron · Windows';
    case 'darwin':
      return 'Electron · macOS';
    case 'linux':
      return 'Electron · Linux';
    default:
      return platform ? `Electron · ${platform}` : 'Electron Desktop';
  }
}

function qualitySubtitle(input: AudioPipelineInput): string {
  const { nowPlaying, upgrading } = input;
  const stream = nowPlaying?.stream ?? null;
  if (upgrading && !stream) return 'Upgrading quality…';
  if (!stream) return 'Playback signal path';

  const tier = qualityOf(stream, upgrading);
  const tierName =
    tier === 'upgrading'
      ? 'Upgrading quality'
      : tier === 'dolby'
        ? 'Dolby Atmos'
        : tier === 'hi-res'
          ? 'Hi-Res Lossless'
          : tier === 'lossless'
            ? 'Lossless'
            : tier === 'high'
              ? 'High quality'
              : (stream.codec ?? 'Audio');

  const details: string[] = [];
  if (stream.bitDepth) details.push(`${stream.bitDepth}-bit`);
  else if (stream.codec && tierName !== stream.codec) details.push(stream.codec);
  if (stream.sampleRateHz) details.push(formatSampleRate(stream.sampleRateHz));

  return details.length > 0 ? `${tierName} · ${details.join(' · ')}` : tierName;
}

/** Exclusive output narrower than its source (the DAC refused the depth): exclusive, not bit-exact. */
export const narrowsBits = (ext: { sourceBitDepth: number; outputBitDepth: number }) =>
  ext.sourceBitDepth > 0 && ext.outputBitDepth < ext.sourceBitDepth;

function bitExactVerdict(input: AudioPipelineInput): string {
  const { nowPlaying, runtime, volume, muted, mixing, platform } = input;
  const stream = nowPlaying?.stream ?? null;
  if (!stream) return '—';
  const ext = runtime.exclusive;
  if (ext?.active) {
    const caps = fallbackExclusiveCapabilities(platform);
    if (!isLosslessCodec(stream.codec, stream.bitDepth)) {
      return `Pass-through (lossy ${stream.codec ?? 'source'} via ${caps.backendLabel})`;
    }
    if (narrowsBits(ext)) {
      return `No — ${ext.sourceBitDepth}-bit source sent as ${ext.outputBitDepth}-bit via ${caps.backendLabel}`;
    }
    return `Yes — ${caps.backendLabel} (${ext.outputBitDepth}-bit · ${formatSampleRate(ext.outputSampleRateHz)})`;
  }
  if (!isLosslessCodec(stream.codec, stream.bitDepth)) {
    return 'No — lossy compressed source';
  }
  if (muted) return 'No — output muted';
  const volumePct = Math.round(Math.min(1, Math.max(0, volume)) * 100);
  if (volumePct < 100) return `No — digital volume (${volumePct}%)`;
  if (mixing || runtime.deckGain < 0.999) return 'No — active mix gain';
  if (runtime.playbackRate != null && Math.abs(runtime.playbackRate - 1) > 0.001) {
    return 'No — phase-lock rate nudge';
  }
  if (runtime.exclusiveFallbackReason) {
    return `No — ${runtime.exclusiveFallbackReason}`;
  }
  if (
    runtime.outputSampleRateHz != null &&
    stream.sampleRateHz != null &&
    runtime.outputSampleRateHz !== stream.sampleRateHz
  ) {
    return `No — resampled (${formatSampleRate(stream.sampleRateHz)} → ${formatSampleRate(runtime.outputSampleRateHz)})`;
  }
  return runtime.webAudioActive ? 'No — Chromium Float32 OS mixer' : 'No — shared OS audio mixer';
}

export function buildAudioPipeline(input: AudioPipelineInput): AudioPipelineModel {
  const { nowPlaying, runtime, volume, muted, crossfadeSec, automix, automixBars, mixing } = input;
  const stream = nowPlaying?.stream ?? null;
  const lossless = isLosslessCodec(stream?.codec, stream?.bitDepth);
  const ext = runtime.exclusive?.active ? runtime.exclusive : null;
  const caps = fallbackExclusiveCapabilities(input.platform);

  const sourceValue = !stream
    ? '—'
    : stream.mode === 'addon'
      ? stream.client
      : `YouTube (${stream.client})`;

  const formatValue = !stream
    ? '—'
    : stream.codec && stream.itag
      ? `${stream.codec} (itag ${stream.itag})`
      : (stream.codec ?? nowPlaying?.format ?? '—');

  const bitDepthValue = lossless && stream?.bitDepth ? `${stream.bitDepth}-bit` : '—';
  const sampleRateValue = formatSampleRate(stream?.sampleRateHz);
  const bitrateValue = stream?.bitrateKbps ? `${stream.bitrateKbps} kbps` : '—';
  const pcmRateValue =
    stream?.sampleRateHz && stream?.bitDepth && stream?.channels
      ? `${Math.round((stream.sampleRateHz * stream.bitDepth * stream.channels) / 1000)} kbps`
      : '—';
  const channelsValue = formatChannels(stream?.channels);

  const decoderValue = !stream
    ? '—'
    : ext
      ? caps.decoderLabel
      : stream.mode === 'SABR'
        ? 'Shaka SABR / Chromium'
        : stream.mode === 'direct'
          ? 'Shaka DASH / Chromium'
          : 'Chromium Media Engine';
  const decoderOutValue = !stream
    ? '—'
    : ext
      ? `${ext.outputBitDepth}-bit Integer PCM`
      : runtime.webAudioActive
        ? 'Float32 PCM'
        : 'System PCM';

  const inRate = formatSampleRate(ext ? ext.sourceSampleRateHz : stream?.sampleRateHz);
  const outRate = ext
    ? formatSampleRate(ext.outputSampleRateHz)
    : runtime.outputSampleRateHz
      ? formatSampleRate(runtime.outputSampleRateHz)
      : stream
        ? 'System'
        : '—';
  const ioRateValue = !stream ? '—' : `${inRate} → ${outRate}`;
  const bothRatesKnown = Boolean((ext ? ext.sourceSampleRateHz : stream?.sampleRateHz) && runtime.outputSampleRateHz);
  const ratesMatch = ext
    ? ext.sourceSampleRateHz === ext.outputSampleRateHz
    : bothRatesKnown && stream!.sampleRateHz === runtime.outputSampleRateHz;
  const resamplerType = !stream
    ? '—'
    : ext
      ? 'None (Hardware Pass-through)'
      : !runtime.webAudioActive
        ? 'OS Audio Mixer'
        : ratesMatch
          ? 'None (Passthrough)'
          : 'Web Audio SRC';
  const resamplerQuality = !stream || !bothRatesKnown
    ? '—'
    : ext
      ? 'Bit-Exact Pass-through'
      : ratesMatch
        ? 'Passthrough'
        : 'Resampled';

  const dspFormat = !stream
    ? '—'
    : ext
      ? `${ext.outputBitDepth}-bit in ${ext.outputContainerBits}-bit Integer`
      : runtime.webAudioActive
        ? 'Float32 PCM'
        : 'System Mixer';
  const loudnessValue = ext
    ? 'Bypassed (Unity)'
    : nowPlaying?.loudnessDb != null
      ? `${nowPlaying.loudnessDb >= 0 ? '+' : ''}${nowPlaying.loudnessDb.toFixed(1)} dB (source)`
      : 'Flat';
  const blendValue = ext
    ? 'Bypassed (Exclusive Mode)'
    : mixing
      ? 'AutoMix Loop Mix'
      : runtime.deckGain < 0.999
        ? 'Crossfade Active'
        : automix
          ? `AutoMix (${automixBars} bars)`
          : crossfadeSec > 0
            ? `Crossfade (${crossfadeSec}s)`
            : 'Bypassed';
  const gainValue = ext
    ? muted
      ? 'Muted (Hardware Silence)'
      : 'Bypassed (Unity 100%)'
    : muted
      ? 'Muted (0%)'
      : `${Math.round(Math.min(1, Math.max(0, volume)) * 100)}%`;
  const latencyTotalMs = ext
    ? Math.round(ext.latencyMs)
    : runtime.outputLatencyMs != null || runtime.baseLatencyMs != null
      ? (runtime.outputLatencyMs ?? 0) + (runtime.baseLatencyMs ?? 0)
      : null;
  const latencyValue = ext
    ? `${ext.latencyMs.toFixed(1)} ms (${ext.bufferFrames} frames)`
    : latencyTotalMs != null
      ? `${latencyTotalMs} ms`
      : runtime.bufferedAheadSec != null
        ? `${runtime.bufferedAheadSec.toFixed(1)}s buffered`
        : '—';
  const outputApi = ext ? caps.backendLabel : runtime.webAudioActive ? 'Web Audio API' : 'HTMLAudioElement';
  const bitExactGood = Boolean(ext && isLosslessCodec(stream?.codec, stream?.bitDepth) && !narrowsBits(ext));

  const outputRateParts = [
    runtime.outputSampleRateHz ? formatSampleRate(runtime.outputSampleRateHz) : null,
    stream?.channels ? formatChannels(stream.channels) : null,
  ].filter(Boolean);

  return {
    subtitle: qualitySubtitle(input),
    stages: [
      {
        id: 'track',
        title: 'Track Info',
        rows: [
          { label: 'Source', value: sourceValue },
          { label: 'Format', value: formatValue },
          { label: 'Bit depth', value: bitDepthValue },
          { label: 'Sample rate', value: sampleRateValue },
          { label: 'Bitrate', value: bitrateValue },
          { label: 'PCM rate', value: pcmRateValue },
          { label: 'Channels', value: channelsValue },
        ],
      },
      {
        id: 'decoder',
        title: 'Decoder',
        rows: [
          { label: 'Decoder', value: decoderValue },
          { label: 'Output', value: decoderOutValue },
        ],
      },
      {
        id: 'resampler',
        title: 'Resampler',
        rows: [
          { label: 'I / O rate', value: ioRateValue },
          { label: 'Type', value: resamplerType },
          { label: 'Quality', value: resamplerQuality, accent: ratesMatch ? 'good' : undefined },
        ],
      },
      {
        id: 'dsp',
        title: 'DSP & Mixer',
        rows: [
          { label: 'Format', value: dspFormat },
          { label: 'Sample rate', value: runtime.outputSampleRateHz ? formatSampleRate(runtime.outputSampleRateHz) : '—' },
          { label: 'Loudness', value: loudnessValue },
          { label: 'Blend / FX', value: blendValue },
          { label: 'Output gain', value: gainValue },
          { label: 'Latency', value: latencyValue },
          { label: 'Output API', value: outputApi },
          { label: 'Bit-exact', value: bitExactVerdict(input), accent: bitExactGood ? 'good' : 'muted' },
        ],
      },
      {
        id: 'output',
        title: 'Output Device',
        rows: [
          { label: 'Device', value: ext?.deviceName || input.outputDeviceLabel || 'System Default' },
          {
            label: 'Transport',
            value: ext ? `${caps.osName} ${caps.backendLabel} · Direct Hardware` : transportLabel(input.isDesktop, input.platform),
          },
          {
            label: 'Mixer out',
            value: ext
              ? `Bypassed (${ext.outputBitDepth}-bit · ${formatSampleRate(ext.outputSampleRateHz)})`
              : outputRateParts.length > 0
                ? outputRateParts.join(' · ')
                : 'System Default',
            accent: ext ? 'good' : undefined,
          },
        ],
      },
    ],
  };
}

/** Smooth cosine stage glow matching Android's AudioPipelineDialog pulse activation. */
export function calculateStageActivation(
  nodeCenterY: number,
  firstCenterY: number,
  lastCenterY: number,
  progress: number,
  pulseAlpha: number,
): number {
  if (pulseAlpha <= 0 || lastCenterY <= firstCenterY) return 0;
  let headY = -1;
  let strength = 0;
  if (progress <= 0.85) {
    const s = progress / 0.85;
    headY = firstCenterY + (lastCenterY - firstCenterY) * s;
    strength = 1;
  } else if (progress <= 0.95) {
    headY = lastCenterY;
    strength = 1 - (progress - 0.85) / 0.1;
  }
  if (headY < 0 || strength <= 0) return 0;

  const interactionRadius = 24;
  const dist = Math.abs(nodeCenterY - headY);
  const p = Math.max(0, Math.min(1, 1 - dist / interactionRadius));
  const bell = 0.5 - 0.5 * Math.cos(p * Math.PI);
  return bell * pulseAlpha * strength;
}
