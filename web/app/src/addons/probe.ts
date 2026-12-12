import { inspectFlacStreamInfo } from '@/playback/dsp/qualityCheck';
import { proxied } from './media';

export interface StreamProbeResult {
  ok: boolean;
  reason?: string;
  contentType?: string | null;
  contentLength?: number | null;
  sampleRateHz?: number | null;
  bitDepth?: number | null;
  channels?: number | null;
}

const MIN_AUDIO_BYTES = 150_000;
const PROBE_TIMEOUT_MS = 6_000;

export function parseTotalBytes(contentRange: string | null, contentLength: string | null, status: number): number | null {
  if (contentRange) {
    const m = /\/(\d+)\s*$/i.exec(contentRange.trim());
    if (m) {
      const n = Number(m[1]);
      if (Number.isFinite(n) && n >= 0) return n;
    }
  }
  if (status === 200 && contentLength) {
    const n = Number(contentLength.trim());
    if (Number.isFinite(n) && n >= 0) return n;
  }
  return null;
}

function startsWithAscii(bytes: Uint8Array, prefix: string, offset = 0): boolean {
  if (bytes.length < offset + prefix.length) return false;
  for (let i = 0; i < prefix.length; i++) {
    if (bytes[offset + i] !== prefix.charCodeAt(i)) return false;
  }
  return true;
}

export function inspectAudioHeaderBytes(bytes: Uint8Array): { valid: boolean; reason?: string } {
  if (bytes.length === 0) return { valid: false, reason: 'empty_body' };

  const headText = new TextDecoder('utf-8', { fatal: false }).decode(bytes.subarray(0, Math.min(bytes.length, 64))).trimStart().toLowerCase();
  if (
    headText.startsWith('<!doctype') ||
    headText.startsWith('<html') ||
    headText.startsWith('{') ||
    headText.startsWith('[') ||
    headText.startsWith('error')
  ) {
    return { valid: false, reason: 'html_or_json_payload' };
  }

  // Known audio container / frame magic signatures
  if (
    startsWithAscii(bytes, 'fLaC') ||
    startsWithAscii(bytes, 'ID3') ||
    startsWithAscii(bytes, 'OggS') ||
    startsWithAscii(bytes, 'RIFF') ||
    startsWithAscii(bytes, 'FORM') || // AIFF / AIFC
    startsWithAscii(bytes, 'DSD ') || // DSF (DSD)
    startsWithAscii(bytes, 'FRM8') || // DFF (DSDIFF)
    startsWithAscii(bytes, 'wvpk') || // WavPack
    startsWithAscii(bytes, 'MAC ') || // Monkey's Audio (APE)
    startsWithAscii(bytes, 'MPCK') || // Musepack
    startsWithAscii(bytes, 'ADIF') ||
    startsWithAscii(bytes, 'ftyp', 4) ||
    (bytes.length >= 4 && bytes[0] === 0x1a && bytes[1] === 0x45 && bytes[2] === 0xdf && bytes[3] === 0xa3) || // EBML/WebM
    (bytes.length >= 2 && bytes[0] === 0xff && (bytes[1]! & 0xe0) === 0xe0) // MP3 / ADTS sync
  ) {
    return { valid: true };
  }

  // If it's >= 8 bytes and looks like plain ASCII text, it's almost certainly an error page or playlist mismatch.
  if (bytes.length >= 8) {
    let asciiCount = 0;
    const sample = bytes.subarray(0, Math.min(bytes.length, 32));
    for (const b of sample) {
      if ((b >= 0x20 && b <= 0x7e) || b === 0x09 || b === 0x0a || b === 0x0d) asciiCount++;
    }
    if (asciiCount === sample.length) {
      return { valid: false, reason: 'unexpected_text_payload' };
    }
  }

  return { valid: true };
}

/**
 * Lightweight pre-flight probe on an addon stream URL before handing it to Shaka.
 * Rejects HTTP 4xx/5xx errors, HTML/JSON error pages, tiny stub files (< 150 KB),
 * and non-audio payloads, while degrading gracefully if CORS/network prevents probing.
 */
export async function probeStreamUrl(
  url: string,
  transport: 'hls' | 'dash' | null,
  fetchImpl: typeof fetch | undefined = globalThis.fetch,
  headers?: Record<string, string> | null,
): Promise<StreamProbeResult> {
  if (typeof fetchImpl !== 'function') return { ok: true };

  const target = proxied(url, headers);
  let response: Response;
  try {
    response = await fetchImpl(target, {
      method: 'GET',
      headers: transport ? undefined : { Range: 'bytes=0-4095' },
      signal: typeof AbortSignal !== 'undefined' && 'timeout' in AbortSignal ? AbortSignal.timeout(PROBE_TIMEOUT_MS) : undefined,
    });
    if (!transport && (response.status === 405 || response.status === 416)) {
      void response.body?.cancel().catch(() => {});
      response = await fetchImpl(target, {
        method: 'GET',
        signal: typeof AbortSignal !== 'undefined' && 'timeout' in AbortSignal ? AbortSignal.timeout(PROBE_TIMEOUT_MS) : undefined,
      });
    }
  } catch {
    // Network/CORS/timeout on probe: let Shaka attempt playback rather than falsely blocking valid streams.
    return { ok: true };
  }

  if (response.status >= 400) {
    void response.body?.cancel().catch(() => {});
    return { ok: false, reason: `http_${response.status}` };
  }

  const contentType = response.headers.get('content-type')?.toLowerCase() ?? null;
  if (contentType && (contentType.includes('text/html') || contentType.includes('application/json'))) {
    void response.body?.cancel().catch(() => {});
    return { ok: false, reason: `bad_content_type:${contentType}`, contentType };
  }

  const totalBytes = parseTotalBytes(
    response.headers.get('content-range'),
    response.headers.get('content-length'),
    response.status,
  );
  if (transport === null && totalBytes !== null && totalBytes < MIN_AUDIO_BYTES) {
    void response.body?.cancel().catch(() => {});
    return { ok: false, reason: `too_small:${totalBytes}`, contentType, contentLength: totalBytes };
  }

  try {
    const reader = response.body?.getReader();
    if (!reader) {
      return { ok: true, contentType, contentLength: totalBytes };
    }
    const { value } = await reader.read();
    void reader.cancel().catch(() => {});
    if (!value || value.length === 0) {
      return { ok: false, reason: 'empty_body', contentType, contentLength: totalBytes };
    }

    if (transport === 'hls' || transport === 'dash') {
      const text = new TextDecoder('utf-8', { fatal: false }).decode(value.subarray(0, Math.min(value.length, 512))).trimStart();
      const lower = text.toLowerCase();
      if (lower.startsWith('<!doctype') || lower.startsWith('<html') || lower.startsWith('{')) {
        return { ok: false, reason: 'html_or_json_manifest', contentType, contentLength: totalBytes };
      }
      if (transport === 'hls' && !text.includes('#EXTM3U')) {
        return { ok: false, reason: 'invalid_hls_manifest', contentType, contentLength: totalBytes };
      }
      if (transport === 'dash' && !lower.includes('<mpd')) {
        return { ok: false, reason: 'invalid_dash_manifest', contentType, contentLength: totalBytes };
      }
      return { ok: true, contentType, contentLength: totalBytes };
    }

    const headerCheck = inspectAudioHeaderBytes(value);
    if (!headerCheck.valid) {
      return { ok: false, reason: headerCheck.reason, contentType, contentLength: totalBytes };
    }
    const flacInfo = inspectFlacStreamInfo(value);
    if (flacInfo?.valid) {
      return {
        ok: true,
        contentType,
        contentLength: totalBytes,
        sampleRateHz: flacInfo.sampleRateHz,
        bitDepth: flacInfo.bitsPerSample,
        channels: flacInfo.channels,
      };
    }
    const pcmInfo = inspectPcmOrDsfHeader(value);
    if (pcmInfo) {
      return {
        ok: true,
        contentType,
        contentLength: totalBytes,
        sampleRateHz: pcmInfo.sampleRateHz,
        bitDepth: pcmInfo.bitDepth,
        channels: pcmInfo.channels,
      };
    }
  } catch {
    // Stream read aborted or unsupported in environment; allow through.
  }

  return { ok: true, contentType, contentLength: totalBytes };
}

function readU16LE(b: Uint8Array, o: number): number {
  return b[o]! | (b[o + 1]! << 8);
}

function readU32LE(b: Uint8Array, o: number): number {
  return (b[o]! | (b[o + 1]! << 8) | (b[o + 2]! << 16) | (b[o + 3]! << 24)) >>> 0;
}

function readU16BE(b: Uint8Array, o: number): number {
  return (b[o]! << 8) | b[o + 1]!;
}

function readU32BE(b: Uint8Array, o: number): number {
  return ((b[o]! << 24) | (b[o + 1]! << 16) | (b[o + 2]! << 8) | b[o + 3]!) >>> 0;
}

/** Parses sample rate, bit depth, and channels from WAV, AIFF, or DSF headers. */
export function inspectPcmOrDsfHeader(
  bytes: Uint8Array,
): { sampleRateHz: number; bitDepth: number; channels: number } | null {
  if (bytes.length >= 44 && startsWithAscii(bytes, 'RIFF') && startsWithAscii(bytes, 'WAVE', 8)) {
    let offset = 12;
    while (offset + 8 <= bytes.length) {
      const chunkSize = readU32LE(bytes, offset + 4);
      if (startsWithAscii(bytes, 'fmt ', offset) && offset + 24 <= bytes.length) {
        const channels = readU16LE(bytes, offset + 10);
        const sampleRateHz = readU32LE(bytes, offset + 12);
        const bitDepth = readU16LE(bytes, offset + 22);
        if (channels > 0 && sampleRateHz > 0 && bitDepth > 0) {
          return { sampleRateHz, bitDepth, channels };
        }
        return null;
      }
      offset += 8 + chunkSize + (chunkSize & 1);
    }
  }

  if (bytes.length >= 80 && startsWithAscii(bytes, 'DSD ') && startsWithAscii(bytes, 'fmt ', 28)) {
    const channels = readU32LE(bytes, 28 + 24);
    const sampleRateHz = readU32LE(bytes, 28 + 28);
    const bitDepth = readU32LE(bytes, 28 + 32) || 1;
    if (channels > 0 && sampleRateHz > 0) {
      return { sampleRateHz, bitDepth, channels };
    }
  }

  if (bytes.length >= 38 && startsWithAscii(bytes, 'FORM') && startsWithAscii(bytes, 'AIFF', 8)) {
    let offset = 12;
    while (offset + 8 <= bytes.length) {
      const chunkSize = readU32BE(bytes, offset + 4);
      if (startsWithAscii(bytes, 'COMM', offset) && offset + 26 <= bytes.length) {
        const channels = readU16BE(bytes, offset + 8);
        const bitDepth = readU16BE(bytes, offset + 14);
        const exp = ((bytes[offset + 16]! & 0x7f) << 8) | bytes[offset + 17]!;
        const mantissa = readU32BE(bytes, offset + 18);
        const sampleRateHz = exp > 0 ? Math.round(mantissa * Math.pow(2, exp - 16383 - 31)) : 0;
        if (channels > 0 && sampleRateHz > 0 && bitDepth > 0) {
          return { sampleRateHz, bitDepth, channels };
        }
        return null;
      }
      offset += 8 + chunkSize + (chunkSize & 1);
    }
  }

  return null;
}
