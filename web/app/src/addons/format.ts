import type { AddonStream } from './models';

/**
 * What is on the end of a stream URL (StreamFormat.kt), and how two of them
 * compare (SourceResolver.isBetter). Unknown stays unknown: `isLossless`
 * answering null is information, and answering "no" when it doesn't know is not.
 */
export interface StreamFormat {
  codec: string | null;
  kbps: number | null;
  sampleRateHz: number | null;
  bitDepth: number | null;
}

const LOSSLESS_CODECS = new Set(['flac', 'alac', 'wav', 'aiff', 'ape', 'wv', 'dsf', 'dff']);
const ATMOS_CODECS = new Set(['eac3-joc', 'ec3-joc', 'dolby-atmos']);

export const isLossless = (f: StreamFormat): boolean | null => (f.codec ? LOSSLESS_CODECS.has(f.codec) : null);
export const isDolbyAtmos = (f: StreamFormat): boolean => !!f.codec && ATMOS_CODECS.has(f.codec);

/** "FLAC · 24-bit · 96 kHz", "MP3 · 320 kbps": whichever parts are known. */
export function summary(f: StreamFormat): string {
  if (isDolbyAtmos(f)) return 'Dolby Atmos';
  const parts = [
    f.codec?.toUpperCase(),
    f.bitDepth ? `${f.bitDepth}-bit` : null,
    f.sampleRateHz ? `${(f.sampleRateHz / 1000).toFixed(1).replace(/\.0$/, '')} kHz` : null,
    f.kbps && isLossless(f) !== true ? `${f.kbps} kbps` : null,
  ].filter(Boolean);
  return parts.length ? parts.join(' · ') : 'Unknown format';
}

export type QualityTier = 'LOSSLESS' | 'HIGH' | 'LOW' | 'DOLBY';

const LOSSLESS_HINTS = ['LOSSLESS', 'FLAC', 'ALAC', 'HI-RES', 'HI_RES', 'HIRES', '24-BIT', '16-BIT', 'WAV'];
const LOW_HINTS = ['LOW', '128', '96KBPS', '64'];
const HIGH_HINTS = ['HIGH', '320', 'MP3', 'AAC', 'M4A', 'OPUS', 'OGG'];

/** A row's quality label as a tier (ModuleSource.qualityTier). */
export function qualityTier(label: string): QualityTier | null {
  const text = label.toUpperCase();
  if (!text.trim()) return null;
  if (LOSSLESS_HINTS.some((h) => text.includes(h))) return 'LOSSLESS';
  if (LOW_HINTS.some((h) => text.includes(h))) return 'LOW';
  if (HIGH_HINTS.some((h) => text.includes(h))) return 'HIGH';
  return null;
}

/** Containers that name their own codec; an mp4 or ogg says nothing on its own. */
const SELF_DESCRIBING_CONTAINERS = new Set(['flac', 'wav', 'mp3', 'aiff']);
/** What may be believed as a codec, from a field or a URL's extension. */
const AUDIO_CODECS = new Set(['flac', 'alac', 'wav', 'aiff', 'mp3', 'aac', 'he-aac', 'm4a', 'mp4', 'ogg', 'opus', 'vorbis', 'webm', 'eac3-joc', 'ec3-joc']);

/** What the addon said about a URL, from the claim worth most to the one worth least (AddonSource.formatOf). */
export function formatOf(stream: AddonStream, url: string): StreamFormat {
  const fromMime = stream.mimeType?.split('/').pop()?.split(';')[0]?.trim().toLowerCase();
  const extension = url.split('?')[0]?.split('.').pop()?.toLowerCase();
  const codec =
    (stream.statedCodec && AUDIO_CODECS.has(stream.statedCodec) ? stream.statedCodec : null) ??
    (stream.statedContainer && SELF_DESCRIBING_CONTAINERS.has(stream.statedContainer) ? stream.statedContainer : null) ??
    (fromMime && AUDIO_CODECS.has(fromMime) ? fromMime : null) ??
    (stream.isDolbyAtmos
      ? 'eac3-joc'
      : qualityTier(stream.qualityText) === 'LOSSLESS'
        ? 'flac'
        : extension && AUDIO_CODECS.has(extension)
          ? extension
          : null);
  return { codec, kbps: stream.kbps, sampleRateHz: stream.sampleRateHz, bitDepth: stream.bits };
}

/** Whether [candidate] is the better rendition: immersive, then lossless, then depth and rate, then bitrate. */
export function isBetter(candidate: StreamFormat, current: StreamFormat | null): boolean {
  if (!current) return true;
  if (isDolbyAtmos(candidate) !== isDolbyAtmos(current)) return isDolbyAtmos(candidate);
  if (isLossless(candidate) !== isLossless(current)) return isLossless(candidate) === true;
  if (isLossless(candidate) === true) {
    const depth = (candidate.bitDepth ?? 0) - (current.bitDepth ?? 0);
    if (depth) return depth > 0;
    const rate = (candidate.sampleRateHz ?? 0) - (current.sampleRateHz ?? 0);
    if (rate) return rate > 0;
  }
  return (candidate.kbps ?? 0) > (current.kbps ?? 0);
}

/** A format that has said nothing ruling lossless out: no codec and no bitrate. */
export const statesNothingLossy = (f: StreamFormat) => isLossless(f) === null && f.kbps === null;

/**
 * Whether this app's audio element can play [f] at all. Chromium has no
 * E-AC-3 or ALAC decoder, so Dolby Atmos is refused; ALAC is only refused when
 * desktop FFmpeg transcoding is unavailable (ModuleSource.unplayable).
 */
export function unplayable(f: StreamFormat, allowDesktopTranscode = false): string | null {
  if (isDolbyAtmos(f)) return 'this computer can’t decode Dolby Atmos';
  if (f.codec === 'alac' && !allowDesktopTranscode) return 'this computer can’t decode ALAC';
  return null;
}
