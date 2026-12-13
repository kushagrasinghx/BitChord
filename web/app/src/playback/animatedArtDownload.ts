import { proxied } from '@/addons/media';
import { fetchTrackMotion } from '@/data/apple/motionArt';
import { fetchCanvas } from '@/data/spotify/api';
import type { Track } from '@/data/music/types';
import { parseHlsSegments } from './manifestFile';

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

/** Picks the highest-bandwidth stream URL from an HLS master playlist, or null if media-only. */
export function selectHlsVariantUrl(masterText: string, masterUrl: string): string | null {
  const lines = masterText.split(/\r?\n/).map((l) => l.trim());
  let bestUrl: string | null = null;
  let bestBandwidth = -1;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]!;
    if (!line.startsWith('#EXT-X-STREAM-INF:')) continue;
    const bwMatch = /BANDWIDTH=(\d+)/i.exec(line);
    const bandwidth = bwMatch ? Number(bwMatch[1]) : 0;
    for (let j = i + 1; j < lines.length; j++) {
      const next = lines[j]!;
      if (!next || next.startsWith('#')) continue;
      if (bandwidth >= bestBandwidth) {
        bestBandwidth = bandwidth;
        bestUrl = new URL(next, masterUrl).toString();
      }
      i = j;
      break;
    }
  }
  return bestUrl;
}

async function downloadHlsMotion(playlistUrl: string, signal?: AbortSignal): Promise<DownloadedAnimatedArt> {
  let mediaUrl = playlistUrl;
  let mediaText = decoder.decode(await fetchUrlBytes(playlistUrl, signal));
  const variant = selectHlsVariantUrl(mediaText, playlistUrl);
  if (variant) {
    mediaUrl = variant;
    mediaText = decoder.decode(await fetchUrlBytes(variant, signal));
  }

  if (/#EXT-X-MAP:/i.test(mediaText)) {
    const parsed = parseHlsSegments(mediaText);
    const initBytes = await fetchUrlBytes(new URL(parsed.initialization, mediaUrl).toString(), signal);
    const segments: Uint8Array[] = [];
    for (const seg of parsed.media) {
      if (signal?.aborted) throw new Error('Aborted');
      segments.push(await fetchUrlBytes(new URL(seg, mediaUrl).toString(), signal));
    }
    return { bytes: concatChunks([initBytes, ...segments]), ext: 'mp4' };
  }

  // Fallback for segment playlists without EXT-X-MAP (e.g. raw .mp4 or .ts chunks).
  const segmentUrls = mediaText
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l && !l.startsWith('#'))
    .map((u) => new URL(u, mediaUrl).toString());
  if (!segmentUrls.length) throw new Error('HLS playlist contains no media segments');
  const segments: Uint8Array[] = [];
  for (const segUrl of segmentUrls) {
    if (signal?.aborted) throw new Error('Aborted');
    segments.push(await fetchUrlBytes(segUrl, signal));
  }
  const firstClean = segmentUrls[0]!.split('?')[0]!.toLowerCase();
  const ext = firstClean.endsWith('.mp4') || firstClean.endsWith('.m4s') ? 'mp4' : 'ts';
  return { bytes: concatChunks(segments), ext };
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
    const motion = await fetchTrackMotion(track.title, artist, track.album?.name ?? null).catch(() => null);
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
