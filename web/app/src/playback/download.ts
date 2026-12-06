import { create } from 'zustand';
import { proxied } from '@/addons/media';
import { addonStreamFor, streamForKey, type ResolvedAddonStream } from '@/addons/resolve';
import { isLossless } from '@/addons/format';
import { useAddons } from '@/addons/store';
import type { Track } from '@/data/music/types';
import { desktop } from '@/desktop';
import { fetchTrackAudio } from '@/playback/automix/fetchAudio';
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
  wifiOnly: boolean;
}

const PREFS_KEY = 'bitchord:downloads';

function loadSettings(): DownloadSettings {
  try {
    const saved = JSON.parse(localStorage.getItem(PREFS_KEY) ?? '{}') as Partial<DownloadSettings>;
    const quality = saved.quality === 'high' || saved.quality === 'lossless' ? saved.quality : 'auto';
    return { quality, wifiOnly: saved.wifiOnly ?? true };
  } catch {
    return { quality: 'auto', wifiOnly: true };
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

/** On a metered connection (where the browser says so) with Wi-Fi only on. */
function onMeteredNetwork(): boolean {
  const connection = (navigator as { connection?: { type?: string; saveData?: boolean } }).connection;
  return connection?.type === 'cellular';
}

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

export async function downloadTrack(track: Track): Promise<void> {
  const id = track.videoId;
  if (id in useDownloads.getState().active) {
    toast('Already downloading');
    return;
  }
  const { quality, wifiOnly } = useDownloadSettings.getState();
  if (wifiOnly && onMeteredNetwork()) {
    toast('Downloads are set to Wi-Fi only');
    return;
  }
  const artists = track.artists.map((a) => a.name).join(', ');
  const name = artists ? `${artists} - ${track.title}` : track.title;
  setProgress(id, 0);
  toast(`Downloading “${track.title}”…`);
  try {
    let file: { bytes: Uint8Array; ext: string } | null = null;
    const stream = await addonCopy(track, quality).catch((error: unknown) => {
      trackLog.w(`download: addon lookup failed: ${String(error)}`, id);
      return null;
    });
    if (stream) {
      trackLog.i(`download: from ${stream.sourceName}`, id);
      file = await fetchAddonFile(stream, (f) => setProgress(id, f));
    }
    if (!file) {
      if (id.startsWith('src:')) throw new Error('this addon only streams the track');
      if (quality === 'lossless') trackLog.i('download: no lossless copy; saving YouTube’s best audio', id);
      const audio = await fetchTrackAudio(id, undefined, {
        maxBytes: Number.POSITIVE_INFINITY,
        premium: premiumRouteActive(),
        onProgress: (read, total) => total && setProgress(id, read / total),
      });
      file = { bytes: new Uint8Array(audio.bytes), ext: extensionFor(audio.mime, null) };
    }
    await save(name, file.ext, file.bytes);
    trackLog.i(`download: saved ${(file.bytes.byteLength / 1048576).toFixed(1)} MB .${file.ext}`, id);
  } catch (error) {
    trackLog.e(`download failed: ${String(error)}`, id);
    toast('Couldn’t download this song');
  } finally {
    setProgress(id, null);
  }
}
