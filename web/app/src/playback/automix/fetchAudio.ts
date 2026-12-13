import { Constants } from 'youtubei.js/web';
import { SabrStream } from 'googlevideo/sabr-stream';
import { buildSabrFormat, EnabledTrackTypes } from 'googlevideo/utils';
import { ytAuthSnapshot } from '@/extension/useYtAuth';
import { botguard } from '@/playback/youtube/botguard';
import { getInnertube, getSignedInnertube } from '@/playback/youtube/innertube';
import { resolvePlayer, UnplayableError, usesWebPo, type PlayerClientName, type ResolvedPlayer } from '@/playback/youtube/resolver';

/**
 * A picture wider than this is a music video; a square one is YouTube's art
 * track for a song (the player's own rule, YouTubeEngine.MIN_VIDEO_ASPECT).
 */
const MIN_VIDEO_ASPECT = 1.2;

/** The track's audio, and whether YouTube serves it as a music video rather than a song. */
export interface TrackAudio {
  bytes: ArrayBuffer;
  musicVideo: boolean;
  /** "audio/webm; codecs=\"opus\"", for naming a saved copy. */
  mime: string;
}

export interface FetchAudioOptions {
  /** Stops reading past this many bytes (analysis needs 40 MB at most; a download wants it all). */
  maxBytes?: number;
  /** Bytes read so far, and the file's size when YouTube states it. */
  onProgress?: (read: number, total: number) => void;
  /** Ask as the signed-in user first, for YouTube Premium's ~256 kbps Opus (downloads; analysis doesn't need it). */
  premium?: boolean;
  /** Prefer AAC in MP4 (`.m4a`) over WebM/Opus (used by audio downloads). */
  preferM4a?: boolean;
  /** Target upper bitrate ceiling in bps (used by Standard quality downloads). */
  maxBitrate?: number;
  /** Read from a locally downloaded copy when available (used by Automix analysis; disabled by downloads). */
  allowLocal?: boolean;
}

/** googlevideo serves a direct URL in ranges; Android (vivi/InnerTubeX) asks for 512 KiB–1 MiB at a time. */
const CHUNK_BYTES = 1024 * 1024;
const MAX_BYTES = 40 * 1024 * 1024;
const MAX_REFUSALS = 2;

function totalFromContentRange(header: string | null): number {
  if (!header) return 0;
  const match = /\/(\d+)$/.exec(header.trim());
  return match ? Number(match[1]) || 0 : 0;
}

function concatParts(parts: Uint8Array[], totalBytes: number): ArrayBuffer {
  const out = new Uint8Array(totalBytes);
  let offset = 0;
  for (const part of parts) {
    out.set(part, offset);
    offset += part.byteLength;
  }
  return out.buffer;
}

function isMusicVideo(info: ResolvedPlayer['info']): boolean {
  const pictures = (info.streaming_data?.adaptive_formats ?? []).filter((f) => f.has_video && f.width && f.height);
  const widest = pictures.sort((a, b) => b.width! * b.height! - a.width! * a.height!)[0];
  return !!widest && widest.width! / widest.height! >= MIN_VIDEO_ASPECT;
}

function chooseFormatByBitrate<T>(items: T[], getBitrate: (item: T) => number, maxBitrate?: number): T | undefined {
  if (!items.length) return undefined;
  const descending = [...items].sort((a, b) => getBitrate(b) - getBitrate(a));
  if (!maxBitrate || !Number.isFinite(maxBitrate)) return descending[0];
  const capped = descending.filter((item) => getBitrate(item) <= maxBitrate);
  return capped[0] ?? descending[descending.length - 1];
}

function pickDirectFormat(
  info: ResolvedPlayer['info'],
  itag: number | undefined,
  preferM4a: boolean,
  maxBitrate?: number,
) {
  const audio = (info.streaming_data?.adaptive_formats ?? []).filter(
    (f) => f.has_audio && !f.has_video && (f.url || f.signature_cipher || f.cipher) && !f.is_drc,
  );
  const pick = (mime: string) =>
    chooseFormatByBitrate(
      audio.filter((f) => f.mime_type.startsWith(mime)),
      (f) => f.bitrate,
      maxBitrate,
    );
  return (
    (itag !== undefined ? audio.find((f) => f.itag === itag) : undefined) ??
    (preferM4a ? pick('audio/mp4') ?? pick('audio/webm') : pick('audio/webm') ?? pick('audio/mp4'))
  );
}

/**
 * Resolves a direct downloadable audio URL (skipping clients like YTMUSIC/WEB
 * that answer with SABR-only so VISIONOS can be tried), and keeps any SABR
 * player response as a fallback when no client gives direct URLs.
 */
async function resolveDirectOrSabr(
  videoId: string,
  itag?: number,
  premium = false,
  preferM4a = false,
  maxBitrate?: number,
): Promise<
  | { kind: 'direct'; url: URL; total: number; itag: number; musicVideo: boolean; mime: string }
  | { kind: 'sabr'; resolved: ResolvedPlayer }
> {
  let sabrFallback: ResolvedPlayer | null = null;
  const attempts: { signed: boolean; skip: Set<PlayerClientName> }[] =
    premium && ytAuthSnapshot().signedIn
      ? [
          { signed: true, skip: new Set() },
          { signed: false, skip: new Set() },
        ]
      : [
          { signed: false, skip: new Set() },
          ...(ytAuthSnapshot().signedIn ? [{ signed: true, skip: new Set<PlayerClientName>() }] : []),
        ];

  for (const attempt of attempts) {
    for (let walk = 0; walk < 4; walk++) {
      let resolved: ResolvedPlayer;
      try {
        const yt = attempt.signed ? await getSignedInnertube() : await getInnertube();
        resolved = await resolvePlayer(yt, videoId, attempt.skip, attempt.signed);
      } catch (error) {
        if (error instanceof UnplayableError && error.ageGated && !attempt.signed) break;
        break;
      }

      const format = pickDirectFormat(resolved.info, itag, preferM4a, maxBitrate);
      if (format) {
        const url = new URL(await format.decipher(resolved.yt.session.player));
        if (usesWebPo(resolved.client)) {
          const pot = await botguard.mint(videoId);
          if (pot) url.searchParams.set('pot', pot);
        }
        return {
          kind: 'direct',
          url,
          total: Number(format.content_length) || 0,
          itag: format.itag,
          musicVideo: isMusicVideo(resolved.info),
          mime: format.mime_type,
        };
      }

      if (!sabrFallback && resolved.info.streaming_data?.server_abr_streaming_url) {
        sabrFallback = resolved;
      }
      if (itag !== undefined) break;
      attempt.skip.add(resolved.client);
    }
  }

  if (sabrFallback) return { kind: 'sabr', resolved: sabrFallback };
  throw new Error('no downloadable YouTube audio found');
}

async function fetchSabrAudio(
  resolved: ResolvedPlayer,
  signal: AbortSignal | undefined,
  maxBytes: number,
  onProgress: ((read: number, total: number) => void) | undefined,
  preferM4a: boolean,
  maxBitrate?: number,
): Promise<TrackAudio> {
  const { videoId, info, yt } = resolved;
  const streaming = info.streaming_data!;
  const sessionClient = yt.session.context.client;
  const poToken = usesWebPo(resolved.client) ? await botguard.mint(videoId) : undefined;
  const sabrFormats = streaming.adaptive_formats
    .filter((f) => !f.is_drc)
    .map(buildSabrFormat);
  const durationMs = Number(info.basic_info.duration ?? 0) * 1000;

  const sabr = new SabrStream({
    formats: sabrFormats,
    serverAbrStreamingUrl: await yt.session.player!.decipher(streaming.server_abr_streaming_url!),
    videoPlaybackUstreamerConfig:
      info.player_config?.media_common_config.media_ustreamer_request_config?.video_playback_ustreamer_config,
    poToken,
    durationMs,
    clientInfo: {
      osName: sessionClient.osName,
      osVersion: sessionClient.osVersion,
      clientName: parseInt(Constants.CLIENT_NAME_IDS[sessionClient.clientName as keyof typeof Constants.CLIENT_NAME_IDS]),
      clientVersion: sessionClient.clientVersion,
    },
    fetch: (input, init) => fetch(input, { ...init, ...(signal ? { signal } : {}) }),
  });

  const onAbort = () => sabr.abort();
  signal?.addEventListener('abort', onAbort, { once: true });

  try {
    const { audioStream, selectedFormats } = await sabr.start({
      audioFormat: (formats) => {
        const mime = preferM4a ? 'audio/mp4' : 'audio/webm';
        return (
          chooseFormatByBitrate(
            formats.filter((f) => f.mimeType?.includes(mime)),
            (f) => f.bitrate ?? 0,
            maxBitrate,
          ) ?? formats[0]
        );
      },
      preferOpus: !preferM4a,
      preferMP4: preferM4a,
      enabledTrackTypes: EnabledTrackTypes.AUDIO_ONLY,
    });

    const expectedTotal = Number(selectedFormats.audioFormat.contentLength ?? 0) || 0;
    const reader = audioStream.getReader();
    const parts: Uint8Array[] = [];
    let read = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value?.byteLength) {
        parts.push(value);
        read += value.byteLength;
        onProgress?.(read, expectedTotal);
        if (read > maxBytes) {
          sabr.abort();
          break;
        }
      }
    }
    return {
      bytes: concatParts(parts, read),
      musicVideo: isMusicVideo(info),
      mime: selectedFormats.audioFormat.mimeType ?? (preferM4a ? 'audio/mp4' : 'audio/webm'),
    };
  } finally {
    signal?.removeEventListener('abort', onAbort);
  }
}

/**
 * The whole audio file of [videoId], for analysis and downloads: walks YouTube
 * clients for a direct audio URL first (VISIONOS serves direct ranges without
 * SABR), and falls back to `SabrStream` when only SABR is offered.
 */
export async function fetchTrackAudio(
  videoId: string,
  signal?: AbortSignal,
  { maxBytes = MAX_BYTES, onProgress, premium = false, preferM4a = false, maxBitrate, allowLocal = true }: FetchAudioOptions = {},
): Promise<TrackAudio> {
  if (allowLocal) {
    const { resolveLocalDownload } = await import('@/playback/downloadedStore');
    const local = await resolveLocalDownload(videoId).catch(() => null);
    if (local) {
      const res = await fetch(local.url, { signal, credentials: 'omit' });
      if (res.ok) {
        const bytes = await res.arrayBuffer();
        onProgress?.(bytes.byteLength, bytes.byteLength);
        return {
          bytes,
          musicVideo: false,
          mime: res.headers.get('content-type') || (local.ext === 'flac' ? 'audio/flac' : 'audio/mp4'),
        };
      }
    }
  }
  const resolved = await resolveDirectOrSabr(videoId, undefined, premium, preferM4a, maxBitrate);
  if (resolved.kind === 'sabr') {
    return fetchSabrAudio(resolved.resolved, signal, maxBytes, onProgress, preferM4a, maxBitrate);
  }

  let source = resolved;
  const parts: Uint8Array[] = [];
  let at = 0;
  let total = source.total;
  let refusals = 0;

  for (;;) {
    const { url } = source;
    const end = total ? Math.min(total, at + CHUNK_BYTES) - 1 : at + CHUNK_BYTES - 1;
    url.searchParams.set('range', `${at}-${end}`);
    const response = await fetch(url, { signal, credentials: 'omit' });
    if (response.status === 403 && refusals < MAX_REFUSALS) {
      refusals++;
      const retried = await resolveDirectOrSabr(videoId, source.itag, premium, preferM4a, maxBitrate);
      if (retried.kind !== 'direct') throw new Error('the format changed to SABR mid-download');
      source = retried;
      if (!total) total = source.total;
      continue;
    }
    if (!response.ok) throw new Error(`audio fetch HTTP ${response.status} at byte ${at}`);
    if (!total) total = totalFromContentRange(response.headers.get('content-range'));
    const part = new Uint8Array(await response.arrayBuffer());
    parts.push(part);
    at += part.byteLength;
    onProgress?.(at, total);
    if (part.byteLength === 0 || (total ? at >= total : part.byteLength < CHUNK_BYTES) || at > maxBytes) break;
  }

  return { bytes: concatParts(parts, at), musicVideo: source.musicVideo, mime: source.mime };
}
