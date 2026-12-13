import { botguard } from '@/playback/youtube/botguard';
import { ytAuthSnapshot } from '@/extension/useYtAuth';
import { getInnertube, getSignedInnertube } from '@/playback/youtube/innertube';
import { resolvePlayer, UnplayableError, usesWebPo } from '@/playback/youtube/resolver';
import { config } from '@/config';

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
}

/** googlevideo serves a direct URL in ranges; Android (vivi/InnerTubeX) asks for 512 KiB–1 MiB at a time. */
const CHUNK_BYTES = 1024 * 1024;
const MAX_BYTES = 40 * 1024 * 1024;

/**
 * The whole audio file of [videoId], for analysis: the same direct URL Shaka
 * plays (VISIONOS), fetched in ranges. Opus in WebM when there is one (every
 * browser that runs the app decodes it in decodeAudioData), else AAC.
 * Throws when the track only streams over SABR, which has no file to fetch.
 */
export async function fetchTrackAudio(
  videoId: string,
  signal?: AbortSignal,
  { maxBytes = MAX_BYTES, onProgress, premium = false }: FetchAudioOptions = {},
): Promise<TrackAudio> {
  let source = await resolveAudioUrl(videoId, undefined, premium);
  const parts: Uint8Array[] = [];
  let at = 0;
  let refusals = 0;
  for (;;) {
    const { url, total } = source;
    const end = total ? Math.min(total, at + CHUNK_BYTES) - 1 : at + CHUNK_BYTES - 1;
    url.searchParams.set('range', `${at}-${end}`);
    // Native shell: googlevideo ranges go through the loopback proxy
    // (no Origin), like the media the player streams.
    const target =
      config.nativeProxyBase && url.hostname.endsWith('.googlevideo.com')
        ? `${config.nativeProxyBase}/yt/${url.hostname}${url.pathname}${url.search}`
        : url;
    const response = await fetch(target, { signal, credentials: 'omit' });
    if (response.status === 403 && refusals < MAX_REFUSALS) {
      // googlevideo sometimes refuses a URL part-way through; a fresh one
      // (another player response) carries on from the same byte.
      refusals++;
      source = await resolveAudioUrl(videoId, source.itag, premium);
      continue;
    }
    if (!response.ok) throw new Error(`audio fetch HTTP ${response.status} at byte ${at}`);
    const part = new Uint8Array(await response.arrayBuffer());
    parts.push(part);
    at += part.byteLength;
    onProgress?.(at, total);
    if (part.byteLength === 0 || (total ? at >= total : part.byteLength < CHUNK_BYTES) || at > maxBytes) break;
  }

  const out = new Uint8Array(at);
  let offset = 0;
  for (const part of parts) {
    out.set(part, offset);
    offset += part.byteLength;
  }
  return { bytes: out.buffer, musicVideo: source.musicVideo, mime: source.mime };
}

const MAX_REFUSALS = 2;

/** A deciphered direct URL for the track's best audio (or the same itag, when resuming). */
async function resolveAudioUrl(
  videoId: string,
  itag?: number,
  premium = false,
): Promise<{ url: URL; total: number; itag: number; musicVideo: boolean; mime: string }> {
  const { info, client, yt } = await resolveAsPlayerWould(videoId, premium);
  const audio = (info.streaming_data?.adaptive_formats ?? []).filter(
    (f) => f.has_audio && !f.has_video && (f.url || f.signature_cipher || f.cipher) && !f.is_drc,
  );
  const pick = (mime: string) =>
    audio.filter((f) => f.mime_type.startsWith(mime)).sort((a, b) => b.bitrate - a.bitrate)[0];
  const format = (itag !== undefined ? audio.find((f) => f.itag === itag) : undefined) ?? pick('audio/webm') ?? pick('audio/mp4');
  if (!format) throw new Error('no direct audio URL (SABR only)');
  if (itag !== undefined && format.itag !== itag) throw new Error('the format changed between requests');

  const url = new URL(await format.decipher(yt.session.player));
  if (usesWebPo(client)) {
    const pot = await botguard.mint(videoId);
    if (pot) url.searchParams.set('pot', pot);
  }
  const pictures = (info.streaming_data?.adaptive_formats ?? []).filter((f) => f.has_video && f.width && f.height);
  const widest = pictures.sort((a, b) => b.width! * b.height! - a.width! * a.height!)[0];
  const musicVideo = !!widest && widest.width! / widest.height! >= MIN_VIDEO_ASPECT;
  return { url, total: format.content_length ?? 0, itag: format.itag, musicVideo, mime: format.mime_type };
}

/**
 * The player's own walk (YouTubeEngine.load): anonymously first, and when
 * YouTube calls that an age gate (which is also how its "sign in to confirm
 * you're not a bot" reads), again as the signed-in user. Without the second
 * step a song that plays fine could never be analysed.
 */
async function resolveAsPlayerWould(videoId: string, premium = false) {
  if (premium && ytAuthSnapshot().signedIn) {
    try {
      return await resolvePlayer(await getSignedInnertube(), videoId, new Set(), true);
    } catch {
      // The anonymous route below still has the track.
    }
  }
  try {
    return await resolvePlayer(await getInnertube(), videoId);
  } catch (error) {
    if (!(error instanceof UnplayableError && error.ageGated) || !ytAuthSnapshot().signedIn) throw error;
    return resolvePlayer(await getSignedInnertube(), videoId, new Set(), true);
  }
}
