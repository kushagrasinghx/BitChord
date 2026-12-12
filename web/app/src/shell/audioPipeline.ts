import type { AddonLookupReport } from '@/addons/resolve';
import { qualityOf } from '@/shell/quality';
import type { AudioPipelineRuntime, NowPlaying } from '@/state/player';

export interface PipelineRow {
  label: string;
  value: string;
  accent?: 'good' | 'muted';
}

export type PipelineStageId = 'track' | 'addons' | 'decoder' | 'resampler' | 'dsp' | 'output';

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
  addonLookup?: AddonLookupReport | null;
  volume: number;
  muted: boolean;
  crossfadeSec: number;
  automix: boolean;
  automixBars: number;
  mixing: boolean;
  dsp?: {
    eqEnabled: boolean;
    eqPreset: string;
    crossfeed: boolean;
    spatialStage?: boolean;
    nightMode: boolean;
    vocalReduction: number;
    bitPerfectMode?: boolean;
  };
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

function isLosslessCodec(codec: string | null | undefined, bitDepth: number | null | undefined): boolean {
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

function bitExactVerdict(input: AudioPipelineInput): string {
  const { nowPlaying, runtime, volume, muted, mixing, dsp } = input;
  const stream = nowPlaying?.stream ?? null;
  if (!stream) return '—';
  if (!isLosslessCodec(stream.codec, stream.bitDepth)) {
    return 'No — lossy compressed source';
  }
  if (muted) return 'No — output muted';
  const volumePct = Math.round(Math.min(1, Math.max(0, volume)) * 100);
  if (!runtime.bitPerfectMode && volumePct < 100) return `No — digital volume (${volumePct}%)`;
  if (mixing || runtime.deckGain < 0.999) return 'No — active mix gain';
  if (runtime.playbackRate != null && Math.abs(runtime.playbackRate - 1) > 0.001) {
    return 'No — phase-lock rate nudge';
  }
  const hasActiveDsp = Boolean(
    !runtime.dspBypassed &&
      (dsp?.eqEnabled || dsp?.crossfeed || dsp?.spatialStage || dsp?.nightMode || (dsp?.vocalReduction ?? 0) > 0.01),
  );
  if (hasActiveDsp) return 'No — active DSP processing';
  const effectiveOutRate = runtime.hardwareSampleRateHz ?? runtime.outputSampleRateHz;
  if (
    effectiveOutRate != null &&
    stream.sampleRateHz != null &&
    effectiveOutRate !== stream.sampleRateHz
  ) {
    return `No — resampled (${formatSampleRate(stream.sampleRateHz)} → ${formatSampleRate(effectiveOutRate)})`;
  }
  if (
    runtime.webAudioActive &&
    runtime.outputSampleRateHz != null &&
    runtime.hardwareSampleRateHz != null &&
    runtime.outputSampleRateHz !== runtime.hardwareSampleRateHz
  ) {
    return `No — Web Audio SRC (${formatSampleRate(runtime.outputSampleRateHz)} → ${formatSampleRate(runtime.hardwareSampleRateHz)})`;
  }
  if (runtime.exclusiveModeActive && runtime.bitPerfectMode && runtime.dspBypassed) {
    return 'Yes — CoreAudio Exclusive Direct';
  }
  if (runtime.exclusiveModeActive) {
    return 'Yes — CoreAudio Exclusive (Hog Mode)';
  }
  if (runtime.bitPerfectMode && runtime.dspBypassed && runtime.hardwareSampleRateHz === stream.sampleRateHz) {
    return 'Yes (Matched Rate) — shared CoreAudio mixer';
  }
  return runtime.webAudioActive ? 'No — Chromium Float32 OS mixer' : 'No — shared OS audio mixer';
}

export function buildAudioPipeline(input: AudioPipelineInput): AudioPipelineModel {
  const { nowPlaying, runtime, volume, muted, crossfadeSec, automix, automixBars, mixing } = input;
  const stream = nowPlaying?.stream ?? null;
  const lossless = isLosslessCodec(stream?.codec, stream?.bitDepth);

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
    : stream.mode === 'SABR'
      ? 'Shaka SABR / Chromium'
      : stream.mode === 'direct'
        ? 'Shaka DASH / Chromium'
        : 'Chromium Media Engine';
  const decoderOutValue = !stream ? '—' : runtime.webAudioActive ? 'Float32 PCM' : 'System PCM';

  const effectiveOutRateHz = runtime.hardwareSampleRateHz ?? runtime.outputSampleRateHz;
  const inRate = formatSampleRate(stream?.sampleRateHz);
  const outRate = effectiveOutRateHz
    ? formatSampleRate(effectiveOutRateHz)
    : stream
      ? 'System'
      : '—';
  const ioRateValue = !stream ? '—' : `${inRate} → ${outRate}`;
  const webAudioMismatch = Boolean(
    runtime.webAudioActive &&
      runtime.outputSampleRateHz != null &&
      runtime.hardwareSampleRateHz != null &&
      runtime.outputSampleRateHz !== runtime.hardwareSampleRateHz,
  );
  const bothRatesKnown = Boolean(stream?.sampleRateHz && effectiveOutRateHz);
  const ratesMatch = bothRatesKnown && stream!.sampleRateHz === effectiveOutRateHz && !webAudioMismatch;
  const resamplerType = !stream
    ? '—'
    : !runtime.webAudioActive
      ? runtime.hardwareSampleRateHz && ratesMatch
        ? 'Hardware Rate-Matched'
        : 'OS Audio Mixer'
      : ratesMatch
        ? 'None (Passthrough)'
        : 'Web Audio SRC';
  const resamplerQuality = !stream || !bothRatesKnown ? '—' : ratesMatch ? 'Passthrough' : 'Resampled';

  const dspFormat = !stream ? '—' : runtime.webAudioActive ? 'Float32 PCM' : 'System Mixer';
  const loudnessValue =
    input.dsp?.bitPerfectMode || runtime.bitPerfectMode
      ? 'Bypassed (Bit-Perfect)'
      : nowPlaying?.loudnessDb != null
        ? `${nowPlaying.loudnessDb >= 0 ? '+' : ''}${nowPlaying.loudnessDb.toFixed(1)} dB (source)`
        : 'Flat';
  const blendValue =
    input.dsp?.bitPerfectMode || runtime.bitPerfectMode
      ? 'Bypassed'
      : mixing
        ? 'AutoMix Loop Mix'
        : runtime.deckGain < 0.999
          ? 'Crossfade Active'
          : automix
            ? automixBars === 0
              ? 'AutoMix (Smart)'
              : `AutoMix (${automixBars} bars)`
            : crossfadeSec > 0
              ? `Crossfade (${crossfadeSec}s)`
              : 'Bypassed';
  const gainValue = muted ? 'Muted (0%)' : input.dsp?.bitPerfectMode || runtime.bitPerfectMode ? '100% (Unity)' : `${Math.round(Math.min(1, Math.max(0, volume)) * 100)}%`;
  const latencyTotalMs =
    runtime.outputLatencyMs != null || runtime.baseLatencyMs != null
      ? (runtime.outputLatencyMs ?? 0) + (runtime.baseLatencyMs ?? 0)
      : null;
  const latencyValue =
    latencyTotalMs != null
      ? `${latencyTotalMs} ms`
      : runtime.bufferedAheadSec != null
        ? `${runtime.bufferedAheadSec.toFixed(1)}s buffered`
        : '—';
  const outputApi = runtime.exclusiveModeActive
    ? 'CoreAudio Exclusive'
    : runtime.webAudioActive
      ? 'Web Audio API'
      : 'HTMLAudioElement';

  const dspParts: string[] = [];
  if (input.dsp?.eqEnabled) dspParts.push(`EQ (${input.dsp.eqPreset})`);
  if (input.dsp?.crossfeed) dspParts.push('Crossfeed');
  if (input.dsp?.spatialStage) dspParts.push('Spatial Stage');
  if (input.dsp?.nightMode) dspParts.push('Night Mode');
  if ((input.dsp?.vocalReduction ?? 0) > 0.01) dspParts.push(`Sing ${Math.round((input.dsp?.vocalReduction ?? 0) * 100)}%`);
  const dspFxValue =
    input.dsp?.bitPerfectMode || runtime.bitPerfectMode
      ? 'Bit-Perfect Bypass (Unity)'
      : dspParts.length > 0
        ? dspParts.join(' · ')
        : 'Flat (Bypassed)';
  const bitExact = bitExactVerdict(input);

  const outputRateParts = [
    runtime.outputSampleRateHz ? formatSampleRate(runtime.outputSampleRateHz) : null,
    stream?.channels ? formatChannels(stream.channels) : null,
  ].filter(Boolean);

  const addonRows: PipelineRow[] = [];
  if (input.addonLookup && input.addonLookup.attempts.length > 0) {
    const attempts = input.addonLookup.attempts;
    const hit = attempts.find((a) => a.status === 'hit');
    const hits = attempts.filter((a) => a.status === 'hit').length;
    const misses = attempts.filter((a) => a.status === 'miss' || a.status === 'duration_mismatch').length;
    const errors = attempts.filter((a) => a.status === 'error' || a.status === 'probe_failed').length;
    if (hit) {
      addonRows.push({
        label: 'Matched',
        value: `${hit.sourceName} (${hit.detail}, ${hit.latencyMs}ms)`,
        accent: 'good',
      });
    }
    addonRows.push({
      label: 'Race summary',
      value: `${hits} hit · ${misses} miss · ${errors} err`,
      accent: hits > 0 ? 'good' : 'muted',
    });
    const notable = attempts
      .filter((a) => a.status !== 'hit' && a.detail !== 'Skipped (faster match won)')
      .sort((a, b) => {
        const weight = (s: string) => (s === 'error' || s === 'probe_failed' ? 0 : s === 'duration_mismatch' ? 1 : 2);
        return weight(a.status) - weight(b.status);
      })
      .slice(0, 3);
    for (const item of notable) {
      addonRows.push({
        label: item.sourceName,
        value: item.detail,
        accent: item.status === 'error' || item.status === 'probe_failed' ? 'muted' : undefined,
      });
    }
  }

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
          ...(lossless && runtime.spectralStatus !== 'unknown'
            ? [
                {
                  label: 'Spectral check',
                  value: runtime.spectralStatus === 'upsampled' ? 'Roll-off >16 kHz (Upsampled?)' : 'Verified full-bandwidth',
                  accent: (runtime.spectralStatus === 'full-bandwidth' ? 'good' : 'muted') as 'good' | 'muted',
                },
              ]
            : []),
        ],
      },
      ...(addonRows.length > 0
        ? [
            {
              id: 'addons' as const,
              title: 'Addon Lookup',
              rows: addonRows,
            },
          ]
        : []),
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
          { label: 'DSP', value: dspFxValue, accent: dspParts.length > 0 || runtime.bitPerfectMode ? 'good' : undefined },
          { label: 'Output gain', value: gainValue },
          { label: 'Latency', value: latencyValue },
          { label: 'Output API', value: outputApi },
          { label: 'Bit-exact', value: bitExact, accent: bitExact.startsWith('Yes') ? 'good' : 'muted' },
        ],
      },
      {
        id: 'output',
        title: 'Output Device',
        rows: [
          { label: 'Device', value: input.outputDeviceLabel || 'System Default' },
          ...(runtime.hardwareDeviceName || runtime.hardwareSampleRateHz
            ? [
                {
                  label: 'Hardware DAC',
                  value: [
                    runtime.hardwareDeviceName,
                    runtime.hardwareSampleRateHz ? formatSampleRate(runtime.hardwareSampleRateHz) : null,
                    runtime.exclusiveModeActive ? 'Exclusive' : null,
                  ]
                    .filter(Boolean)
                    .join(' · '),
                  accent: runtime.exclusiveModeActive ? ('good' as const) : undefined,
                },
              ]
            : []),
          { label: 'Transport', value: transportLabel(input.isDesktop, input.platform) },
          { label: 'Mixer out', value: outputRateParts.length > 0 ? outputRateParts.join(' · ') : 'System Default' },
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
