import { proxied } from '@/addons/media';
import { fetchAlbumMotion, fetchTrackMotion } from '@/data/apple/motionArt';
import { fetchCanvas } from '@/data/spotify/api';
import type { Track } from '@/data/music/types';

export interface DownloadedAnimatedArt {
  bytes: Uint8Array;
  ext: string;
}

const MAX_ANIMATED_BYTES = 128 * 1024 * 1024;
const REQUEST_TIMEOUT_MS = 10_000;
const decoder = new TextDecoder();

function concatChunks(chunks: Uint8Array[]): Uint8Array {
  let total = 0;
  for (const c of chunks) total += c.byteLength;
  if (total > MAX_ANIMATED_BYTES) throw new Error('Animated artwork exceeds size limit');
  const out = new Uint8Array(total);
  let pos = 0;
  for (const c of chunks) {
    out.set(c, pos);
    pos += c.byteLength;
  }
  return out;
}

async function fetchUrlBytes(url: string, signal?: AbortSignal): Promise<Uint8Array> {
  const attempt = async (target: string): Promise<Uint8Array | null> => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
    const onOuterAbort = () => controller.abort();
    signal?.addEventListener('abort', onOuterAbort, { once: true });
    try {
      const res = await fetch(target, { mode: 'cors', credentials: 'omit', signal: controller.signal });
      if (!res.ok) return null;
      return new Uint8Array(await res.arrayBuffer());
    } catch {
      return null;
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener('abort', onOuterAbort);
    }
  };

  const direct = await attempt(url);
  if (direct) return direct;
  if (signal?.aborted) throw new Error('Aborted');
  if (url.startsWith('http://') || url.startsWith('https://')) {
    const viaProxy = await attempt(proxied(url));
    if (viaProxy) return viaProxy;
  }
  throw new Error(`Failed fetching animated art from ${url}`);
}

/** Picks the best universally playable (H.264/AVC preferred) variant URL from an HLS master playlist. */
export function selectHlsVariantUrl(masterText: string, masterUrl: string): string | null {
  const lines = masterText.split(/\r?\n/).map((l) => l.trim());
  const candidates: { url: string; bandwidth: number; isAvc: boolean }[] = [];
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]!;
    if (!line.startsWith('#EXT-X-STREAM-INF:')) continue;
    const bwMatch = /(?:^|,)BANDWIDTH=(\d+)/i.exec(line);
    const bandwidth = bwMatch ? Number(bwMatch[1]) : 0;
    const codecMatch = /CODECS="([^"]+)"/i.exec(line);
    const codecs = codecMatch?.[1]?.toLowerCase() ?? '';
    const isAvc = !codecs || codecs.includes('avc1') || codecs.includes('mp4a');
    for (let j = i + 1; j < lines.length; j++) {
      const next = lines[j]!;
      if (!next || next.startsWith('#')) continue;
      candidates.push({ url: new URL(next, masterUrl).toString(), bandwidth, isAvc });
      i = j;
      break;
    }
  }
  if (!candidates.length) return null;
  // Prefer H.264 (avc1) over HEVC (hvc1) so downloaded MP4 artwork stays compact and plays everywhere.
  const pool = candidates.some((c) => c.isAvc) ? candidates.filter((c) => c.isAvc) : candidates;
  pool.sort((a, b) => b.bandwidth - a.bandwidth);
  return pool[0]!.url;
}

interface HlsSlice {
  url: string;
  range: { start: number; end: number } | null;
}

function parseByteRangeSpec(spec: string, prevEnd: number): { start: number; end: number } | null {
  const match = /^(\d+)(?:@(\d+))?$/.exec(spec.trim());
  if (!match) return null;
  const len = Number(match[1]);
  const start = match[2] !== undefined ? Number(match[2]) : prevEnd;
  if (!Number.isFinite(len) || len <= 0 || !Number.isFinite(start) || start < 0) return null;
  return { start, end: start + len };
}

function parseVariantSlices(mediaText: string, mediaUrl: string): HlsSlice[] {
  const keyMatch = /#EXT-X-KEY:[^\r\n]*METHOD=([^,\s]+)/i.exec(mediaText);
  if (keyMatch && keyMatch[1]?.toUpperCase() !== 'NONE') {
    throw new Error('Encrypted HLS cannot be saved');
  }

  const slices: HlsSlice[] = [];
  const lines = mediaText.split(/\r?\n/).map((l) => l.trim());
  let pendingRange: { start: number; end: number } | null = null;
  let lastEndByUrl = new Map<string, number>();

  for (const line of lines) {
    if (!line) continue;
    if (line.startsWith('#EXT-X-MAP:')) {
      const uriMatch = /URI="([^"]+)"/i.exec(line);
      if (uriMatch?.[1]) {
        const initUrl = new URL(uriMatch[1], mediaUrl).toString();
        const rangeMatch = /BYTERANGE="([^"]+)"/i.exec(line);
        const initRange = rangeMatch?.[1] ? parseByteRangeSpec(rangeMatch[1], 0) : null;
        if (initRange) lastEndByUrl.set(initUrl, initRange.end);
        slices.push({ url: initUrl, range: initRange });
      }
      continue;
    }
    if (line.startsWith('#EXT-X-BYTERANGE:')) {
      const spec = line.slice('#EXT-X-BYTERANGE:'.length).trim();
      const parsed = parseByteRangeSpec(spec, 0);
      // Store offset hint; if offset omitted, resolved once URI line is seen.
      pendingRange = parsed ? { start: parsed.start, end: parsed.end } : null;
      if (parsed && !spec.includes('@')) {
        pendingRange = { start: -1, end: parsed.end - parsed.start };
      }
      continue;
    }
    if (line.startsWith('#')) continue;

    const segUrl = new URL(line, mediaUrl).toString();
    let segRange = pendingRange;
    pendingRange = null;
    if (segRange && segRange.start === -1) {
      const start = lastEndByUrl.get(segUrl) ?? 0;
      segRange = { start, end: start + segRange.end };
    }
    if (segRange) lastEndByUrl.set(segUrl, segRange.end);
    slices.push({ url: segUrl, range: segRange });
  }

  return slices;
}

const SEGMENT_CONCURRENCY = 4;

async function fetchSlices(slices: HlsSlice[], signal?: AbortSignal): Promise<Uint8Array> {
  const uniqueUrls = Array.from(new Set(slices.map((s) => s.url)));

  // Fast path: Apple Music CMAF playlists reference one .mp4 file via BYTERANGE slices.
  if (uniqueUrls.length === 1) {
    const fileBytes = await fetchUrlBytes(uniqueUrls[0]!, signal);
    const hasRanges = slices.some((s) => s.range !== null);
    if (!hasRanges) return fileBytes;
    const chunks = slices.map((s) =>
      s.range ? fileBytes.subarray(s.range.start, Math.min(s.range.end, fileBytes.byteLength)) : fileBytes,
    );
    return concatChunks(chunks);
  }

  const fetched = new Map<string, Uint8Array>();
  for (let i = 0; i < uniqueUrls.length; i += SEGMENT_CONCURRENCY) {
    if (signal?.aborted) throw new Error('Aborted');
    const batch = uniqueUrls.slice(i, i + SEGMENT_CONCURRENCY);
    const buffers = await Promise.all(batch.map((u) => fetchUrlBytes(u, signal)));
    batch.forEach((u, idx) => fetched.set(u, buffers[idx]!));
  }

  const chunks = slices.map((s) => {
    const buf = fetched.get(s.url)!;
    return s.range ? buf.subarray(s.range.start, Math.min(s.range.end, buf.byteLength)) : buf;
  });
  return concatChunks(chunks);
}

async function downloadHlsMotion(playlistUrl: string, signal?: AbortSignal): Promise<DownloadedAnimatedArt> {
  let mediaUrl = playlistUrl;
  let mediaText = decoder.decode(await fetchUrlBytes(playlistUrl, signal));
  const variant = selectHlsVariantUrl(mediaText, playlistUrl);
  if (variant) {
    mediaUrl = variant;
    mediaText = decoder.decode(await fetchUrlBytes(variant, signal));
  }

  const slices = parseVariantSlices(mediaText, mediaUrl);
  if (!slices.length) throw new Error('HLS playlist contains no media segments');

  const bytes = await fetchSlices(slices, signal);
  const firstClean = slices[0]!.url.split('?')[0]!.toLowerCase();
  const hasMp4Init = /#EXT-X-MAP:/i.test(mediaText) || firstClean.endsWith('.mp4') || firstClean.endsWith('.m4s');
  return { bytes, ext: hasMp4Init ? 'mp4' : 'ts' };
}

/**
 * Fetches animated motion artwork (Apple Music HLS loop or Spotify Canvas MP4)
 * for a downloaded track, returning null cleanly when none is available.
 */
export async function downloadAnimatedSongArt(
  track: Track,
  signal?: AbortSignal,
): Promise<DownloadedAnimatedArt | null> {
  if (signal?.aborted) return null;
  const artist = track.artists.map((a) => a.name).join(', ');
  if (track.title.trim() && artist.trim()) {
    const motion =
      (await fetchTrackMotion(track.title, artist, track.album?.name ?? null).catch(() => null)) ??
      (track.album?.name ? await fetchAlbumMotion(track.album.name, artist).catch(() => null) : null);
    if (motion && !signal?.aborted) {
      for (const candidate of [motion.url, motion.fallbackUrl]) {
        if (!candidate) continue;
        try {
          return await downloadHlsMotion(candidate, signal);
        } catch {
          if (signal?.aborted) return null;
        }
      }
    }
  }

  if (!signal?.aborted && track.title.trim()) {
    const canvasUrl = await fetchCanvas({
      videoId: track.videoId,
      title: track.title,
      artist,
      durationSec: track.durationSec ?? 0,
    }).catch(() => null);
    if (canvasUrl && !signal?.aborted) {
      try {
        const bytes = await fetchUrlBytes(canvasUrl, signal);
        if (bytes.byteLength > 0) return { bytes, ext: 'mp4' };
      } catch {
        return null;
      }
    }
  }
  return null;
}
