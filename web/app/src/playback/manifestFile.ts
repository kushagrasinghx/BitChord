import { proxied } from '@/addons/media';

const decoder = new TextDecoder();
const encoder = new TextEncoder();

interface Mp4Box {
  type: string;
  offset: number;
  size: number;
  content: number;
  end: number;
}

function readU32(bytes: Uint8Array, at: number): number {
  return ((bytes[at]! << 24) | (bytes[at + 1]! << 16) | (bytes[at + 2]! << 8) | bytes[at + 3]!) >>> 0;
}

function readI32(bytes: Uint8Array, at: number): number {
  return (bytes[at]! << 24) | (bytes[at + 1]! << 16) | (bytes[at + 2]! << 8) | bytes[at + 3]!;
}

function boxType(bytes: Uint8Array, at: number): string {
  return String.fromCharCode(bytes[at]!, bytes[at + 1]!, bytes[at + 2]!, bytes[at + 3]!);
}

function boxes(bytes: Uint8Array, start = 0, limit = bytes.byteLength): Mp4Box[] {
  const out: Mp4Box[] = [];
  let p = start;
  while (p + 8 <= limit) {
    let size = readU32(bytes, p);
    const type = boxType(bytes, p + 4);
    let header = 8;
    if (size === 1) {
      if (p + 16 > limit) break;
      const hi = readU32(bytes, p + 8);
      const lo = readU32(bytes, p + 12);
      size = hi * 0x1_0000_0000 + lo;
      header = 16;
    } else if (size === 0) {
      size = limit - p;
    }
    if (size < header || p + size > limit) break;
    out.push({ type, offset: p, size, content: p + header, end: p + size });
    p += size;
  }
  return out;
}

function child(bytes: Uint8Array, parent: Mp4Box, type: string): Mp4Box | null {
  return boxes(bytes, parent.content, parent.end).find((b) => b.type === type) ?? null;
}

function findBox(bytes: Uint8Array, ...path: string[]): Mp4Box | null {
  let current: Mp4Box | null = null;
  for (const type of path) {
    current = current ? child(bytes, current, type) : boxes(bytes).find((b) => b.type === type) ?? null;
    if (!current) return null;
  }
  return current;
}

interface SampleSlice {
  offset: number;
  size: number;
  duration: number;
}

function extractMoofSamples(
  segment: Uint8Array,
  moof: Mp4Box,
  expectedTrackId: number,
  defaultDuration: number,
  defaultSize: number,
): SampleSlice[] | null {
  const traf = child(segment, moof, 'traf');
  if (!traf) return null;
  const tfhd = child(segment, traf, 'tfhd');
  if (!tfhd || tfhd.content + 8 > tfhd.end) return null;
  const tfhdFlags = readU32(segment, tfhd.content) & 0xffffff;
  const trackId = readU32(segment, tfhd.content + 4);
  if (trackId !== expectedTrackId) return null;

  let cursor = tfhd.content + 8;
  let baseDataOffset = moof.offset;
  if (tfhdFlags & 0x000001) {
    const hi = readU32(segment, cursor);
    const lo = readU32(segment, cursor + 4);
    baseDataOffset = hi * 0x1_0000_0000 + lo;
    cursor += 8;
  }
  if (tfhdFlags & 0x000002) cursor += 4;
  let segDefaultDuration = defaultDuration;
  if (tfhdFlags & 0x000008) {
    segDefaultDuration = readU32(segment, cursor);
    cursor += 4;
  }
  let segDefaultSize = defaultSize;
  if (tfhdFlags & 0x000010) {
    segDefaultSize = readU32(segment, cursor);
    cursor += 4;
  }

  const trun = child(segment, traf, 'trun');
  if (!trun || trun.content + 8 > trun.end) return null;
  const trunFlags = readU32(segment, trun.content) & 0xffffff;
  const count = readU32(segment, trun.content + 4);
  cursor = trun.content + 8;

  let dataOffset = baseDataOffset;
  if (trunFlags & 0x000001) {
    dataOffset = baseDataOffset + readI32(segment, cursor);
    cursor += 4;
  }
  if (trunFlags & 0x000004) cursor += 4;

  const out: SampleSlice[] = [];
  let pos = dataOffset;
  for (let i = 0; i < count; i++) {
    let duration = segDefaultDuration;
    let size = segDefaultSize;
    if (trunFlags & 0x000100) {
      duration = readU32(segment, cursor);
      cursor += 4;
    }
    if (trunFlags & 0x000200) {
      size = readU32(segment, cursor);
      cursor += 4;
    }
    if (trunFlags & 0x000400) cursor += 4;
    if (trunFlags & 0x000800) cursor += 4;
    if (size <= 0 || pos < 0 || pos + size > segment.byteLength) return null;
    out.push({ offset: pos, size, duration });
    pos += size;
  }
  return out;
}

function parseDflaBlocks(payload: Uint8Array): { type: number; body: Uint8Array }[] {
  const out: { type: number; body: Uint8Array }[] = [];
  let p = 0;
  while (p + 4 <= payload.byteLength) {
    const type = payload[p]! & 0x7f;
    const len = ((payload[p + 1]! & 0xff) << 16) | ((payload[p + 2]! & 0xff) << 8) | (payload[p + 3]! & 0xff);
    if (p + 4 + len > payload.byteLength) break;
    out.push({ type, body: payload.slice(p + 4, p + 4 + len) });
    const last = (payload[p]! & 0x80) !== 0;
    p += 4 + len;
    if (last) break;
  }
  if (!out.length || out[0]!.type !== 0 || out[0]!.body.byteLength !== 34) {
    throw new Error('FLAC stream has no STREAMINFO');
  }
  return out;
}

function encodeFlacSeekTable(points: { sampleNumber: number; offset: number; samples: number }[]): Uint8Array {
  const buf = new Uint8Array(points.length * 18);
  const view = new DataView(buf.buffer);
  for (let i = 0; i < points.length; i++) {
    const p = points[i]!;
    const base = i * 18;
    const sampleHi = Math.floor(p.sampleNumber / 0x1_0000_0000) >>> 0;
    const sampleLo = p.sampleNumber >>> 0;
    const offsetHi = Math.floor(p.offset / 0x1_0000_0000) >>> 0;
    const offsetLo = p.offset >>> 0;
    view.setUint32(base, sampleHi, false);
    view.setUint32(base + 4, sampleLo, false);
    view.setUint32(base + 8, offsetHi, false);
    view.setUint32(base + 12, offsetLo, false);
    view.setUint16(base + 16, p.samples & 0xffff, false);
  }
  return buf;
}

/** Assembles CMAF FLAC-in-MP4 (`fLaC`/`dfLa`) init + fragments into a seekable native `.flac` file with a SEEKTABLE. */
export function assembleFlacFromCmaf(init: Uint8Array, segments: Uint8Array[]): Uint8Array {
  const trak = findBox(init, 'moov', 'trak');
  if (!trak) throw new Error('Not an MP4 initialisation segment');
  const tkhd = child(init, trak, 'tkhd');
  if (!tkhd) throw new Error('No track header');
  const trackId = readU32(init, tkhd.content + (init[tkhd.content] === 1 ? 20 : 12));
  const mdhd = findBox(init, 'moov', 'trak', 'mdia', 'mdhd');
  if (!mdhd) throw new Error('No media header');
  const timescale = readU32(init, mdhd.content + (init[mdhd.content] === 1 ? 20 : 12));
  const stsd = findBox(init, 'moov', 'trak', 'mdia', 'minf', 'stbl', 'stsd');
  if (!stsd) throw new Error('No sample description');
  const entry = boxes(init, stsd.content + 8, stsd.end)[0];
  if (entry?.type !== 'fLaC') throw new Error(`Stream is ${entry?.type ?? 'unknown'}, not FLAC`);
  const dfla = boxes(init, entry.content + 28, entry.end).find((b) => b.type === 'dfLa');
  if (!dfla) throw new Error('FLAC stream has no dfLa');
  const blocks = parseDflaBlocks(init.slice(dfla.content + 4, dfla.end)).filter((b) => b.type !== 3);

  const info = blocks[0]!.body;
  const rate = ((info[10]! & 0xff) << 12) | ((info[11]! & 0xff) << 4) | ((info[12]! & 0xff) >> 4);
  const seekStepSamples = Math.max(1, Math.round((rate || 44100) * 0.5));

  const trex = findBox(init, 'moov', 'mvex', 'trex');
  const trexDuration = trex ? readU32(init, trex.content + 12) : 0;
  const trexSize = trex ? readU32(init, trex.content + 16) : 0;

  const frameChunks: Uint8Array[] = [];
  const seekPoints: { sampleNumber: number; offset: number; samples: number }[] = [];
  let nextSeekSample = 0;
  let frameBytes = 0;
  let ticks = 0;
  for (const seg of segments) {
    for (const moof of boxes(seg).filter((b) => b.type === 'moof')) {
      const samples = extractMoofSamples(seg, moof, trackId, trexDuration, trexSize);
      if (!samples) throw new Error('Unreadable FLAC fragment');
      for (const sample of samples) {
        const sampleOffset = timescale > 0 && rate > 0 && timescale !== rate ? Math.round((ticks * rate) / timescale) : ticks;
        const frameSamples =
          timescale > 0 && rate > 0 && timescale !== rate ? Math.round((sample.duration * rate) / timescale) : sample.duration;
        if (sampleOffset >= nextSeekSample && frameSamples > 0 && frameSamples <= 0xffff) {
          seekPoints.push({ sampleNumber: sampleOffset, offset: frameBytes, samples: frameSamples });
          nextSeekSample = sampleOffset + seekStepSamples;
        }
        frameChunks.push(seg.subarray(sample.offset, sample.offset + sample.size));
        frameBytes += sample.size;
        ticks += sample.duration;
      }
    }
  }
  if (ticks <= 0) throw new Error('Manifest held no audio');

  const totalSamples = timescale > 0 && rate > 0 ? Math.round((ticks * rate) / timescale) : ticks;
  const hiSamples = Math.floor(totalSamples / 0x1_0000_0000);
  const loSamples = totalSamples >>> 0;
  info[13] = (info[13]! & 0xf0) | (hiSamples & 0x0f);
  info[14] = (loSamples >>> 24) & 0xff;
  info[15] = (loSamples >>> 16) & 0xff;
  info[16] = (loSamples >>> 8) & 0xff;
  info[17] = loSamples & 0xff;

  if (seekPoints.length > 0) {
    blocks.push({ type: 3, body: encodeFlacSeekTable(seekPoints) });
  }

  const headerSize = 4 + blocks.reduce((sum, b) => sum + 4 + b.body.byteLength, 0);
  const out = new Uint8Array(headerSize + frameBytes);
  out.set(encoder.encode('fLaC'), 0);
  let at = 4;
  blocks.forEach((block, i) => {
    const last = i === blocks.length - 1 ? 0x80 : 0;
    const len = block.body.byteLength;
    out[at++] = last | block.type;
    out[at++] = (len >>> 16) & 0xff;
    out[at++] = (len >>> 8) & 0xff;
    out[at++] = len & 0xff;
    out.set(block.body, at);
    at += len;
  });
  for (const chunk of frameChunks) {
    out.set(chunk, at);
    at += chunk.byteLength;
  }
  return out;
}

/** Assembles fragmented MP4 init + segments into a clean `.m4a` file (dropping per-segment `styp`/`sidx`). */
export function assembleM4aFromCmaf(init: Uint8Array, segments: Uint8Array[]): Uint8Array {
  const parts: Uint8Array[] = [init];
  let total = init.byteLength;
  for (const seg of segments) {
    for (const box of boxes(seg)) {
      if (box.type === 'styp' || box.type === 'sidx') continue;
      parts.push(seg.subarray(box.offset, box.offset + box.size));
      total += box.size;
    }
  }
  const out = new Uint8Array(total);
  let at = 0;
  for (const part of parts) {
    out.set(part, at);
    at += part.byteLength;
  }
  return out;
}

export function parseHlsSegments(playlist: string): { initialization: string; media: string[] } {
  const trimmed = playlist.trimStart();
  if (!trimmed.startsWith('#EXTM3U')) throw new Error('Invalid HLS playlist');
  if (trimmed.includes('#EXT-X-KEY:') && !trimmed.includes('METHOD=NONE')) {
    throw new Error('Encrypted HLS cannot be saved');
  }
  const mapMatch = /#EXT-X-MAP:[^\r\n]*URI="([^"]+)"/.exec(trimmed);
  const initialization = mapMatch?.[1];
  if (!initialization) throw new Error('HLS playlist has no initialisation segment');
  const media = trimmed
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line && !line.startsWith('#'));
  if (!media.length) throw new Error('HLS playlist has no fragments');
  return { initialization, media };
}

function expandDashTemplate(
  template: string,
  vars: { id?: string; bandwidth?: string; number?: number; time?: number },
): string {
  return template.replace(/\$(RepresentationID|Bandwidth|Number|Time)(?:%0(\d+)d)?\$/g, (_full, key: string, width?: string) => {
    const raw =
      key === 'RepresentationID'
        ? (vars.id ?? '')
        : key === 'Bandwidth'
          ? (vars.bandwidth ?? '')
          : key === 'Number'
            ? String(vars.number ?? 0)
            : String(vars.time ?? 0);
    return width ? raw.padStart(Number(width), '0') : raw;
  });
}

function resolveRelativeUrl(ref: string, base: string | null): string {
  if (/^(?:https?|data):/i.test(ref)) return ref;
  if (!base || base.startsWith('data:')) {
    throw new Error('Relative manifest segment without a base URL');
  }
  return new URL(ref, base).toString();
}

export type ParsedDashPlan =
  | { initialization: string; media: string[] }
  | { directUrl: string };

export function parseDashSegments(mpd: string, manifestUrl: string | null): ParsedDashPlan {
  const doc = new DOMParser().parseFromString(mpd, 'application/xml');
  if (doc.querySelector('parsererror')) throw new Error('Invalid DASH manifest');
  if (doc.querySelector('ContentProtection')) throw new Error('Encrypted DASH cannot be saved');

  const reps = Array.from(doc.querySelectorAll('Representation'));
  if (!reps.length) throw new Error('DASH manifest has no representations');
  reps.sort((a, b) => Number(b.getAttribute('bandwidth') ?? 0) - Number(a.getAttribute('bandwidth') ?? 0));
  const rep = reps[0]!;
  const adaptation = rep.closest('AdaptationSet');
  const period = rep.closest('Period');

  const baseParts = [
    doc.querySelector('MPD > BaseURL')?.textContent?.trim(),
    period?.querySelector(':scope > BaseURL')?.textContent?.trim(),
    adaptation?.querySelector(':scope > BaseURL')?.textContent?.trim(),
    rep.querySelector(':scope > BaseURL')?.textContent?.trim(),
  ].filter((x): x is string => Boolean(x));

  let base = manifestUrl;
  for (const part of baseParts) {
    base = resolveRelativeUrl(part, base);
  }

  const segTemplate =
    rep.querySelector(':scope > SegmentTemplate') ??
    adaptation?.querySelector(':scope > SegmentTemplate') ??
    period?.querySelector(':scope > SegmentTemplate');

  if (segTemplate) {
    const initTmpl = segTemplate.getAttribute('initialization');
    const mediaTmpl = segTemplate.getAttribute('media');
    if (!initTmpl || !mediaTmpl) throw new Error('DASH SegmentTemplate incomplete');
    const repId = rep.getAttribute('id') ?? '';
    const bandwidth = rep.getAttribute('bandwidth') ?? '';
    const startNumber = Number(segTemplate.getAttribute('startNumber') ?? 1);
    const initialization = resolveRelativeUrl(
      expandDashTemplate(initTmpl, { id: repId, bandwidth }),
      base,
    );

    const media: string[] = [];
    const timeline = segTemplate.querySelector('SegmentTimeline');
    if (timeline) {
      let time = 0;
      let num = startNumber;
      for (const s of Array.from(timeline.querySelectorAll('S'))) {
        const tAttr = s.getAttribute('t');
        if (tAttr !== null) time = Number(tAttr);
        const d = Number(s.getAttribute('d') ?? 0);
        const r = Number(s.getAttribute('r') ?? 0);
        for (let i = 0; i <= r; i++) {
          media.push(
            resolveRelativeUrl(expandDashTemplate(mediaTmpl, { id: repId, bandwidth, number: num, time }), base),
          );
          time += d;
          num++;
        }
      }
    } else {
      const timescale = Number(segTemplate.getAttribute('timescale') ?? 1);
      const duration = Number(segTemplate.getAttribute('duration') ?? 0);
      const totalDurationAttr = doc.documentElement.getAttribute('mediaPresentationDuration') ?? '';
      const isoMatch = /PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?/i.exec(totalDurationAttr);
      const totalSec = isoMatch
        ? Number(isoMatch[1] ?? 0) * 3600 + Number(isoMatch[2] ?? 0) * 60 + Number(isoMatch[3] ?? 0)
        : 0;
      const count = duration > 0 && totalSec > 0 ? Math.ceil((totalSec * timescale) / duration) : 0;
      if (count <= 0) throw new Error('DASH manifest has no segment timeline');
      for (let i = 0; i < count; i++) {
        media.push(
          resolveRelativeUrl(expandDashTemplate(mediaTmpl, { id: repId, bandwidth, number: startNumber + i }), base),
        );
      }
    }
    if (!media.length) throw new Error('DASH manifest has no fragments');
    return { initialization, media };
  }

  const segList = rep.querySelector(':scope > SegmentList') ?? adaptation?.querySelector(':scope > SegmentList');
  if (segList) {
    const initUrl = segList.querySelector('Initialization')?.getAttribute('sourceURL');
    const segUrls = Array.from(segList.querySelectorAll('SegmentURL'))
      .map((s) => s.getAttribute('media'))
      .filter((x): x is string => Boolean(x));
    if (!initUrl || !segUrls.length) throw new Error('DASH SegmentList incomplete');
    return {
      initialization: resolveRelativeUrl(initUrl, base),
      media: segUrls.map((u) => resolveRelativeUrl(u, base)),
    };
  }

  if (base && base !== manifestUrl) {
    return { directUrl: base };
  }
  throw new Error('Unsupported DASH manifest layout');
}

async function fetchBytes(url: string, signal?: AbortSignal): Promise<Uint8Array> {
  const target = url.startsWith('data:') ? url : proxied(url);
  const res = await fetch(target, { credentials: 'omit', signal });
  if (!res.ok) throw new Error(`Segment failed (HTTP ${res.status})`);
  return new Uint8Array(await res.arrayBuffer());
}

/** Downloads and assembles an addon's DASH or HLS manifest into `.flac` or `.m4a` bytes. */
export async function fetchManifestAudio(
  manifestUrl: string,
  transport: 'hls' | 'dash',
  codec: string | null,
  onProgress: (f: number) => void,
  signal?: AbortSignal,
): Promise<{ bytes: Uint8Array; ext: string }> {
  const manifestBytes = await fetchBytes(manifestUrl, signal);
  const manifestText = decoder.decode(manifestBytes);
  const plan: ParsedDashPlan =
    transport === 'dash'
      ? parseDashSegments(manifestText, manifestUrl.startsWith('data:') ? null : manifestUrl)
      : (() => {
          const parsed = parseHlsSegments(manifestText);
          const base = manifestUrl.startsWith('data:') ? null : manifestUrl;
          return {
            initialization: resolveRelativeUrl(parsed.initialization, base),
            media: parsed.media.map((ref) => resolveRelativeUrl(ref, base)),
          };
        })();

  if ('directUrl' in plan) {
    const bytes = await fetchBytes(plan.directUrl, signal);
    onProgress(1);
    return { bytes, ext: codec === 'flac' ? 'flac' : 'm4a' };
  }

  const total = plan.media.length + 1;
  const init = await fetchBytes(plan.initialization, signal);
  onProgress(1 / total);

  const segments: Uint8Array[] = new Array(plan.media.length);
  let nextIdx = 0;
  let completed = 0;
  const workers = Math.min(8, plan.media.length);
  await Promise.all(
    Array.from({ length: workers }, async () => {
      for (;;) {
        const i = nextIdx++;
        if (i >= plan.media.length) return;
        segments[i] = await fetchBytes(plan.media[i]!, signal);
        completed++;
        onProgress((completed + 1) / total);
      }
    }),
  );

  const hasFlacInit = Boolean(findBox(init, 'moov', 'trak', 'mdia', 'minf', 'stbl', 'stsd') && codec === 'flac');
  if (hasFlacInit || codec === 'flac') {
    try {
      return { bytes: assembleFlacFromCmaf(init, segments), ext: 'flac' };
    } catch (error) {
      if (codec === 'flac') throw error;
    }
  }
  return { bytes: assembleM4aFromCmaf(init, segments), ext: 'm4a' };
}
