import { create } from 'zustand';
import { proxied } from '@/addons/media';
import { addonStreamFor, streamForKey, type ResolvedAddonStream } from '@/addons/resolve';
import { isLossless } from '@/addons/format';
import { useAddons } from '@/addons/store';
import type { Track } from '@/data/music/types';
import { desktop } from '@/desktop';
import { fetchTrackAudio } from '@/playback/automix/fetchAudio';
import { inspectFlacStreamInfo } from '@/playback/dsp/qualityCheck';
import {
  isTrackOffline,
  saveOfflineCollection,
  saveOfflineTrack,
  setCollectionSyncProgress,
} from '@/playback/offlineCache';
import { premiumRouteActive } from '@/playback/youtube/premium';
import { trackLog } from '@/playback/trackLog';
import { toast } from '@/state/toast';

/**
 * Saving a song for offline (the phone's Download row). On the desktop app the
 * file goes to Music/BitChord/downloads; in a browser, to its own downloads.
 *
 * Quality, as on the phone's Downloads settings:
 *  - Lossless: an addon's lossless file, else YouTube's best.
 *  - Auto: an addon's file when one answers (whatever it serves), else YouTube.
 *  - High: YouTube's best audio (Opus ~160 kbps).
 */
export type DownloadQuality = 'auto' | 'high' | 'lossless';

interface DownloadSettings {
  quality: DownloadQuality;
}

const PREFS_KEY = 'bitchord:downloads';

function loadSettings(): DownloadSettings {
  try {
    const saved = JSON.parse(localStorage.getItem(PREFS_KEY) ?? '{}') as Partial<DownloadSettings>;
    const quality = saved.quality === 'high' || saved.quality === 'lossless' ? saved.quality : 'auto';
    return { quality };
  } catch {
    return { quality: 'auto' };
  }
}

export const useDownloadSettings = create<DownloadSettings>()(() => loadSettings());

export function setDownloadSettings(change: Partial<DownloadSettings>): void {
  useDownloadSettings.setState(change);
  localStorage.setItem(PREFS_KEY, JSON.stringify(useDownloadSettings.getState()));
}

/** Tracks being saved, so a second click doesn't start a second copy. */
interface DownloadsState {
  active: Record<string, number>;
}

export const useDownloads = create<DownloadsState>()(() => ({ active: {} }));

const setProgress = (videoId: string, fraction: number | null) =>
  useDownloads.setState((s) => {
    const active = { ...s.active };
    if (fraction === null) delete active[videoId];
    else active[videoId] = fraction;
    return { active };
  });

const ADDON_FILE_LIMIT = 1024 * 1024 * 1024;

function extensionFor(mime: string | null, codec: string | null): string {
  switch (codec) {
    case 'flac':
      return 'flac';
    case 'alac':
    case 'aac':
    case 'he-aac':
    case 'm4a':
    case 'mp4':
      return 'm4a';
    case 'mp3':
      return 'mp3';
    case 'opus':
      return mime?.includes('ogg') ? 'opus' : 'webm';
    case 'wav':
      return 'wav';
  }
  if (!mime) return 'm4a';
  if (mime.includes('flac')) return 'flac';
  if (mime.includes('mpeg')) return 'mp3';
  if (mime.includes('webm')) return 'webm';
  if (mime.includes('ogg')) return 'opus';
  if (mime.includes('wav')) return 'wav';
  return 'm4a';
}

/** An addon's plain file (not HLS/DASH, which has no one file to save), read with progress. */
async function fetchAddonFile(stream: ResolvedAddonStream, onProgress: (f: number) => void) {
  if (stream.transport) return null;
  const response = await fetch(proxied(stream.url), { credentials: 'omit' });
  if (!response.ok || !response.body) throw new Error(`addon file HTTP ${response.status}`);
  const total = Number(response.headers.get('content-length')) || 0;
  const reader = response.body.getReader();
  const parts: Uint8Array[] = [];
  let read = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    parts.push(value);
    read += value.byteLength;
    if (read > ADDON_FILE_LIMIT) throw new Error('the addon file is too large');
    if (total) onProgress(read / total);
  }
  const bytes = new Uint8Array(read);
  let at = 0;
  for (const part of parts) {
    bytes.set(part, at);
    at += part.byteLength;
  }
  return { bytes, ext: extensionFor(response.headers.get('content-type'), stream.format.codec) };
}

async function addonCopy(track: Track, quality: DownloadQuality): Promise<ResolvedAddonStream | null> {
  if (track.videoId.startsWith('src:')) return streamForKey(track.videoId, { fresh: true });
  if (quality === 'high' || !useAddons.getState().playFromAddons) return null;
  const stream = await addonStreamFor({
    title: track.title,
    artist: track.artists.map((a) => a.name).join(', '),
    album: track.album?.name ?? null,
    durationSec: track.durationSec,
  });
  if (!stream || stream.transport) return null;
  return quality === 'lossless' && isLossless(stream.format) !== true ? null : stream;
}

async function save(name: string, ext: string, bytes: Uint8Array): Promise<void> {
  if (desktop?.downloads) {
    const path = await desktop.downloads.save(name, ext, bytes);
    if (!path) throw new Error('the app refused the file');
    toast(`Downloaded “${name}”`, { label: 'Show', run: () => void desktop!.downloads!.reveal(path) }, 5000);
    return;
  }
  const url = URL.createObjectURL(new Blob([bytes as BlobPart]));
  const link = document.createElement('a');
  link.href = url;
  link.download = `${name}.${ext}`;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
  toast(`Downloaded “${name}”`);
}

const syncControllers = new Map<string, AbortController>();

export function cancelCollectionSync(collectionId: string): void {
  syncControllers.get(collectionId)?.abort();
  syncControllers.delete(collectionId);
  setCollectionSyncProgress(collectionId, null);
}

async function fetchTrackBytes(
  track: Track,
  quality: DownloadQuality,
  onProgress: (f: number) => void,
): Promise<{ bytes: Uint8Array; ext: string; mime: string }> {
  const id = track.videoId;
  let file: { bytes: Uint8Array; ext: string; mime: string } | null = null;
  const stream = await addonCopy(track, quality).catch((error: unknown) => {
    trackLog.w(`download: addon lookup failed: ${String(error)}`, id);
    return null;
  });
  if (stream) {
    trackLog.i(`download: from ${stream.sourceName}`, id);
    const fetched = await fetchAddonFile(stream, onProgress);
    if (fetched) {
      file = { ...fetched, mime: stream.format.codec ? `audio/${fetched.ext}` : 'audio/mp4' };
    }
  }
  if (!file) {
    if (id.startsWith('src:')) throw new Error('this addon only streams the track');
    if (quality === 'lossless') trackLog.i('download: no lossless copy; saving YouTube’s best audio', id);
    const audio = await fetchTrackAudio(id, undefined, {
      maxBytes: Number.POSITIVE_INFINITY,
      premium: premiumRouteActive(),
      onProgress: (read, total) => total && onProgress(read / total),
    });
    file = {
      bytes: new Uint8Array(audio.bytes),
      ext: extensionFor(audio.mime, null),
      mime: audio.mime || 'audio/mp4',
    };
  }
  return file;
}

function buildVorbisCommentBlock(tags: [string, string][]): Uint8Array {
  const enc = new TextEncoder();
  const vendor = enc.encode('BitChord');
  const entries = tags.filter(([, v]) => v.trim()).map(([k, v]) => enc.encode(`${k}=${v}`));
  let size = 4 + vendor.byteLength + 4;
  for (const e of entries) size += 4 + e.byteLength;
  const out = new Uint8Array(size);
  const view = new DataView(out.buffer);
  let at = 0;
  view.setUint32(at, vendor.byteLength, true);
  at += 4;
  out.set(vendor, at);
  at += vendor.byteLength;
  view.setUint32(at, entries.length, true);
  at += 4;
  for (const e of entries) {
    view.setUint32(at, e.byteLength, true);
    at += 4;
    out.set(e, at);
    at += e.byteLength;
  }
  return out;
}

function buildFlacPictureBlock(imageBytes: Uint8Array, mimeType: string): Uint8Array {
  const enc = new TextEncoder();
  const mime = enc.encode(mimeType || 'image/jpeg');
  const out = new Uint8Array(32 + mime.byteLength + imageBytes.byteLength);
  const view = new DataView(out.buffer);
  let at = 0;
  view.setUint32(at, 3, false);
  at += 4;
  view.setUint32(at, mime.byteLength, false);
  at += 4;
  out.set(mime, at);
  at += mime.byteLength;
  view.setUint32(at, 0, false);
  at += 4;
  view.setUint32(at, 0, false);
  view.setUint32(at + 4, 0, false);
  view.setUint32(at + 8, 0, false);
  view.setUint32(at + 12, 0, false);
  at += 16;
  view.setUint32(at, imageBytes.byteLength, false);
  at += 4;
  out.set(imageBytes, at);
  return out;
}

async function injectFlacMetadata(bytes: Uint8Array, track: Track): Promise<Uint8Array> {
  if (bytes.byteLength < 42 || bytes[0] !== 0x66 || bytes[1] !== 0x4c || bytes[2] !== 0x61 || bytes[3] !== 0x43) {
    return bytes;
  }
  try {
    const existingBlocks: { type: number; payload: Uint8Array }[] = [];
    let pos = 4;
    let isLast = false;
    while (!isLast && pos + 4 <= bytes.byteLength) {
      const header = bytes[pos]!;
      isLast = (header & 0x80) !== 0;
      const type = header & 0x7f;
      const len = (bytes[pos + 1]! << 16) | (bytes[pos + 2]! << 8) | bytes[pos + 3]!;
      pos += 4;
      if (pos + len > bytes.byteLength) return bytes;
      if (type !== 4 && type !== 6) {
        existingBlocks.push({ type, payload: bytes.subarray(pos, pos + len) });
      }
      pos += len;
    }
    const frames = bytes.subarray(pos);
    const tags: [string, string][] = [
      ['TITLE', track.title],
      ['ARTIST', track.artists.map((a) => a.name).join(', ')],
      ['ALBUM', track.album?.name ?? ''],
    ];
    existingBlocks.push({ type: 4, payload: buildVorbisCommentBlock(tags) });

    if (track.thumbnail) {
      const artRes = await fetch(proxied(track.thumbnail), { credentials: 'omit', signal: AbortSignal.timeout(8_000) }).catch(() => null);
      if (artRes?.ok) {
        const mime = artRes.headers.get('content-type')?.split(';')[0]?.trim() || 'image/jpeg';
        const artBytes = new Uint8Array(await artRes.arrayBuffer());
        if (artBytes.byteLength > 0 && artBytes.byteLength < 8 * 1024 * 1024) {
          existingBlocks.push({ type: 6, payload: buildFlacPictureBlock(artBytes, mime) });
        }
      }
    }

    let totalLen = 4 + frames.byteLength;
    for (const b of existingBlocks) totalLen += 4 + b.payload.byteLength;
    const out = new Uint8Array(totalLen);
    out.set([0x66, 0x4c, 0x61, 0x43], 0);
    let at = 4;
    for (let i = 0; i < existingBlocks.length; i++) {
      const b = existingBlocks[i]!;
      const last = i === existingBlocks.length - 1;
      out[at] = (last ? 0x80 : 0x00) | (b.type & 0x7f);
      out[at + 1] = (b.payload.byteLength >>> 16) & 0xff;
      out[at + 2] = (b.payload.byteLength >>> 8) & 0xff;
      out[at + 3] = b.payload.byteLength & 0xff;
      at += 4;
      out.set(b.payload, at);
      at += b.payload.byteLength;
    }
    out.set(frames, at);
    return out;
  } catch {
    return bytes;
  }
}

async function prepareFlacForSave(bytes: Uint8Array, ext: string, track: Track): Promise<Uint8Array> {
  if (ext !== 'flac') return bytes;
  const info = inspectFlacStreamInfo(bytes);
  if (info?.valid) {
    trackLog.i(`download: verified FLAC ${info.bitsPerSample}-bit / ${(info.sampleRateHz / 1000).toFixed(1)} kHz`, track.videoId);
  } else {
    trackLog.w('download: .flac file failed fLaC STREAMINFO header check', track.videoId);
  }
  return injectFlacMetadata(bytes, track);
}

export async function downloadTrack(track: Track): Promise<void> {
  const id = track.videoId;
  if (id in useDownloads.getState().active) {
    toast('Already downloading');
    return;
  }
  const { quality } = useDownloadSettings.getState();
  const artists = track.artists.map((a) => a.name).join(', ');
  const name = artists ? `${artists} - ${track.title}` : track.title;
  setProgress(id, 0);
  toast(`Downloading “${track.title}”…`);
  try {
    const file = await fetchTrackBytes(track, quality, (f) => setProgress(id, f));
    const outBytes = await prepareFlacForSave(file.bytes, file.ext, track);
    await save(name, file.ext, outBytes);
    trackLog.i(`download: saved ${(outBytes.byteLength / 1048576).toFixed(1)} MB .${file.ext}`, id);
  } catch (error) {
    trackLog.e(`download failed: ${String(error)}`, id);
    toast('Couldn’t download this song');
  } finally {
    setProgress(id, null);
  }
}

export async function downloadTrackOffline(track: Track): Promise<boolean> {
  if (isTrackOffline(track.videoId)) return true;
  const { quality } = useDownloadSettings.getState();
  setProgress(track.videoId, 0);
  try {
    const file = await fetchTrackBytes(track, quality, (f) => setProgress(track.videoId, f));
    await saveOfflineTrack(track, file.bytes, file.mime);
    return true;
  } catch (error) {
    trackLog.w(`offline cache failed for ${track.title}: ${String(error)}`, track.videoId);
    return false;
  } finally {
    setProgress(track.videoId, null);
  }
}

export async function downloadCollectionOffline(
  collectionId: string,
  kind: 'playlist' | 'album',
  title: string,
  artworkUrl: string | null,
  tracks: Track[],
): Promise<void> {
  const playable = tracks.filter((t) => !t.unavailable && t.videoId);
  if (playable.length === 0) {
    toast('No playable songs to save offline');
    return;
  }
  if (syncControllers.has(collectionId)) {
    toast('Already syncing offline');
    return;
  }
  const controller = new AbortController();
  syncControllers.set(collectionId, controller);
  let done = 0;
  let failed = 0;
  const savedIds: string[] = [];
  setCollectionSyncProgress(collectionId, { done: 0, total: playable.length, currentTitle: playable[0]?.title });
  toast(`Saving “${title}” for offline (${playable.length} songs)…`);

  try {
    for (const track of playable) {
      if (controller.signal.aborted) break;
      setCollectionSyncProgress(collectionId, { done, total: playable.length, currentTitle: track.title });
      const ok = await downloadTrackOffline(track);
      if (ok) savedIds.push(track.videoId);
      else failed++;
      done++;
      setCollectionSyncProgress(collectionId, { done, total: playable.length, currentTitle: track.title });
    }
    if (!controller.signal.aborted && savedIds.length > 0) {
      await saveOfflineCollection({
        id: collectionId,
        kind,
        title,
        artworkUrl,
        trackIds: savedIds,
        cachedAt: Date.now(),
      });
      toast(
        failed > 0
          ? `Saved ${savedIds.length} of ${playable.length} songs offline (${failed} failed)`
          : `Saved “${title}” offline (${savedIds.length} songs)`,
      );
    } else if (controller.signal.aborted) {
      toast(`Cancelled offline sync for “${title}”`);
    } else {
      toast(`Couldn’t save “${title}” offline`);
    }
  } finally {
    syncControllers.delete(collectionId);
    setCollectionSyncProgress(collectionId, null);
  }
}

export async function downloadTracksBatch(tracks: Track[], label: string): Promise<void> {
  const playable = tracks.filter((t) => !t.unavailable && t.videoId);
  if (playable.length === 0) {
    toast('No playable songs to download');
    return;
  }
  toast(`Downloading ${playable.length} tracks from “${label}” in best available quality…`);
  let done = 0;
  let failed = 0;
  for (const track of playable) {
    const id = track.videoId;
    if (id in useDownloads.getState().active) continue;
    const artists = track.artists.map((a) => a.name).join(', ');
    const name = artists ? `${artists} - ${track.title}` : track.title;
    setProgress(id, 0);
    try {
      const file = await fetchTrackBytes(track, 'lossless', (f) => setProgress(id, f));
      const outBytes = await prepareFlacForSave(file.bytes, file.ext, track);
      await save(name, file.ext, outBytes);
      done++;
    } catch (error) {
      failed++;
      trackLog.e(`batch download failed for ${track.title}: ${String(error)}`, id);
    } finally {
      setProgress(id, null);
    }
  }
  if (done > 0) {
    toast(failed > 0 ? `Downloaded ${done} of ${playable.length} tracks (${failed} failed)` : `Downloaded all ${done} tracks from “${label}”`);
  } else {
    toast(`Couldn’t download tracks from “${label}”`);
  }
}
