import { create } from 'zustand';
import { proxied } from '@/addons/media';
import { addonStreamFor, isAddonKey, streamForKey, type ResolvedAddonStream } from '@/addons/resolve';
import { isLossless } from '@/addons/format';
import type { Track } from '@/data/music/types';
import { desktop } from '@/desktop';
import { writeLrc } from '@/lyrics/lrc';
import { lookupLyrics } from '@/lyrics/repository';
import { useLyricsUi } from '@/lyrics/useLyrics';
import { fetchTrackAudio } from '@/playback/automix/fetchAudio';
import { premiumRouteActive } from '@/playback/youtube/premium';
import { trackLog } from '@/playback/trackLog';
import { usePlayer } from '@/state/player';
import { toast } from '@/state/toast';

/**
 * Saving a song for offline (the phone's Download row). On the desktop app,
 * songs land in `Music/BitChord/songs` and matching active-provider lyrics
 * land in `Music/BitChord/lyrics` (`.ttml` or `.lrc`); in a browser, the file
 * goes to its downloads.
 *
 * Quality, as on the phone's Downloads settings:
 *  - Lossless: an addon's lossless FLAC copy, else YouTube's best M4A.
 *  - Auto: an addon's copy when a download-allowed addon answers, else YouTube M4A.
 *  - High: YouTube's best M4A audio.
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

/** Inspects container magic bytes so addon FLAC / M4A files never trust missing headers alone. */
export function probeAudioExtension(bytes: Uint8Array, fallback: string): string {
  if (bytes.byteLength >= 4) {
    // fLaC
    if (bytes[0] === 0x66 && bytes[1] === 0x4c && bytes[2] === 0x61 && bytes[3] === 0x43) return 'flac';
    // OggS
    if (bytes[0] === 0x4f && bytes[1] === 0x67 && bytes[2] === 0x67 && bytes[3] === 0x53) return 'opus';
    // ID3 or MPEG sync frame
    if (
      (bytes[0] === 0x49 && bytes[1] === 0x44 && bytes[2] === 0x33) ||
      (bytes[0] === 0xff && (bytes[1]! & 0xe0) === 0xe0)
    ) {
      return 'mp3';
    }
    // EBML / WebM
    if (bytes[0] === 0x1a && bytes[1] === 0x45 && bytes[2] === 0xdf && bytes[3] === 0xa3) return 'webm';
  }
  if (bytes.byteLength >= 8) {
    // ISO BMFF MP4 / M4A (`ftyp`)
    if (bytes[4] === 0x66 && bytes[5] === 0x74 && bytes[6] === 0x79 && bytes[7] === 0x70) return 'm4a';
  }
  if (bytes.byteLength >= 12) {
    // RIFF....WAVE
    if (
      bytes[0] === 0x52 &&
      bytes[1] === 0x49 &&
      bytes[2] === 0x46 &&
      bytes[3] === 0x46 &&
      bytes[8] === 0x57 &&
      bytes[9] === 0x41 &&
      bytes[10] === 0x56 &&
      bytes[11] === 0x45
    ) {
      return 'wav';
    }
  }
  return fallback;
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
  const ext = probeAudioExtension(bytes, extensionFor(response.headers.get('content-type'), stream.format.codec));
  return { bytes, ext };
}

async function addonCopy(track: Track, quality: DownloadQuality): Promise<ResolvedAddonStream | null> {
  if (isAddonKey(track.videoId)) return streamForKey(track.videoId, { fresh: true, forDownload: true });
  if (quality === 'high') return null;
  const stream = await addonStreamFor(
    {
      title: track.title,
      artist: track.artists.map((a) => a.name).join(', '),
      album: track.album?.name ?? null,
      durationSec: track.durationSec,
    },
    undefined,
    { forDownload: true, requireLossless: quality === 'lossless' },
  );
  if (!stream || stream.transport) return null;
  return quality === 'lossless' && isLossless(stream.format) !== true ? null : stream;
}

function baseNameOfPath(path: string, fallback: string): string {
  const file = path.split(/[/\\]/).pop() ?? '';
  const dot = file.lastIndexOf('.');
  return dot > 0 ? file.slice(0, dot) : fallback;
}

async function saveActiveLyrics(track: Track, savedPath: string, fallbackName: string): Promise<void> {
  const saveLyrics = desktop?.downloads?.saveLyrics;
  if (!saveLyrics) return;
  try {
    const np = usePlayer.getState().nowPlaying;
    const pickedMap = useLyricsUi.getState().picked;
    const only =
      pickedMap[track.videoId] ??
      (np && (np.videoId === track.videoId || np.aliasVideoIds?.includes(track.videoId)) ? pickedMap[np.videoId] : undefined);
    const artist = track.artists.map((a) => a.name).join(', ');
    const durationSec = track.durationSec || (np?.videoId === track.videoId ? np.durationSec : 0);
    const lyrics = await lookupLyrics(
      {
        videoId: track.videoId,
        title: track.title,
        artist,
        durationMs: Math.round((durationSec || 0) * 1000),
        album: track.album?.name ?? null,
      },
      only ? { only } : undefined,
    );
    if (!lyrics || !lyrics.lines.length) return;
    const useTtml = lyrics.rawFormat === 'ttml' || (!lyrics.lrc && Boolean(lyrics.ttml));
    const ext: 'ttml' | 'lrc' = useTtml ? 'ttml' : 'lrc';
    const content = useTtml ? lyrics.ttml : (lyrics.lrc ?? writeLrc(lyrics.lines));
    if (!content.trim()) return;
    const baseName = baseNameOfPath(savedPath, fallbackName);
    const lyricsPath = await saveLyrics(baseName, ext, content);
    if (lyricsPath) {
      trackLog.i(`download: saved lyrics (${lyrics.label}, .${ext})`, track.videoId);
    }
  } catch (error) {
    trackLog.w(`download: lyrics sidecar skipped: ${String(error)}`, track.videoId);
  }
}

async function save(name: string, ext: string, bytes: Uint8Array, track: Track): Promise<void> {
  if (desktop?.downloads) {
    const path = await desktop.downloads.save(name, ext, bytes);
    if (!path) throw new Error('the app refused the file');
    toast(`Downloaded “${name}”`, { label: 'Show', run: () => void desktop!.downloads!.reveal(path) }, 5000);
    await saveActiveLyrics(track, path, name);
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
  const { quality } = useDownloadSettings.getState();
  const artists = track.artists.map((a) => a.name).join(', ');
  const name = artists ? `${artists} - ${track.title}` : track.title;
  setProgress(id, 0);
  toast(`Downloading “${track.title}”…`);
  try {
    let file: { bytes: Uint8Array; ext: string } | null = null;
    const stream = await addonCopy(track, quality).catch((error: unknown) => {
      if (isAddonKey(id)) throw error;
      trackLog.w(`download: addon lookup failed: ${String(error)}`, id);
      return null;
    });
    if (stream) {
      trackLog.i(`download: from ${stream.sourceName}`, id);
      file = await fetchAddonFile(stream, (f) => setProgress(id, f));
    }
    if (!file) {
      if (isAddonKey(id)) throw new Error('this addon only streams the track');
      if (quality === 'lossless') trackLog.i('download: no lossless copy; saving YouTube M4A', id);
      const audio = await fetchTrackAudio(id, undefined, {
        maxBytes: Number.POSITIVE_INFINITY,
        premium: premiumRouteActive(),
        preferM4a: true,
        onProgress: (read, total) => total && setProgress(id, read / total),
      });
      const bytes = new Uint8Array(audio.bytes);
      file = { bytes, ext: probeAudioExtension(bytes, extensionFor(audio.mime, null)) };
    }
    await save(name, file.ext, file.bytes, track);
    trackLog.i(`download: saved ${(file.bytes.byteLength / 1048576).toFixed(1)} MB .${file.ext}`, id);
  } catch (error) {
    trackLog.e(`download failed: ${String(error)}`, id);
    toast(error instanceof Error && error.message.includes('does not allow downloads') ? error.message : 'Couldn’t download this song');
  } finally {
    setProgress(id, null);
  }
}
