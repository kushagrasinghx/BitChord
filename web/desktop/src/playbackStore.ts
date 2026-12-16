import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { appRoot } from './appPaths';

export interface SavedPlaybackTrack {
  videoId: string;
  title: string;
  artists: { name: string; id: string | null }[];
  album: { name: string; id: string | null } | null;
  durationSec: number | null;
  explicit: boolean;
  thumbnail: string | null;
  index: number | null;
  plays: string | null;
}

export interface SavedPlaybackSource {
  title: string;
  type: string;
  id?: string;
}

export interface SavedPlayback {
  /** Signed-in channel id (e.g. "0:own"), 'anonymous', or null. */
  accountId: string | null;
  track: SavedPlaybackTrack;
  /** Equivalent video ids for the same song (e.g. original MV id when music-only resolved to audio). */
  aliasVideoIds?: string[];
  /** Video ids played locally earlier in the session in case YouTube history catches up late. */
  recentVideoIds?: string[];
  /** Playback position in seconds before close. */
  positionSec: number;
  /** Track duration in seconds, if known. */
  durationSec: number;
  source: SavedPlaybackSource | null;
  /** Most recent track observed at the top of YouTube history when this snapshot was saved. */
  lastYtVideoId?: string | null;
  savedAt: number;
}

let cache: SavedPlayback | null = null;
let loaded = false;
let dirty = false;
let writing: ReturnType<typeof setTimeout> | undefined;

function playbackFile(): string {
  return join(appRoot(), 'config', 'playback.json');
}

function normalize(raw: unknown): SavedPlayback | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Partial<SavedPlayback>;
  const t = obj.track as Partial<SavedPlaybackTrack> | undefined;
  if (!t || typeof t !== 'object' || typeof t.videoId !== 'string' || !t.videoId) return null;
  const pos = Number(obj.positionSec);
  const dur = Number(obj.durationSec);
  const aliasVideoIds = Array.isArray(obj.aliasVideoIds)
    ? obj.aliasVideoIds.filter((id): id is string => typeof id === 'string' && id.length > 0)
    : [];
  const recentVideoIds = Array.isArray(obj.recentVideoIds)
    ? obj.recentVideoIds.filter((id): id is string => typeof id === 'string' && id.length > 0)
    : [];
  return {
    accountId: typeof obj.accountId === 'string' ? obj.accountId : null,
    track: {
      videoId: t.videoId,
      title: typeof t.title === 'string' ? t.title : '',
      artists: Array.isArray(t.artists)
        ? t.artists
            .filter((a): a is SavedPlaybackTrack['artists'][number] => !!a && typeof a.name === 'string')
            .map((a) => ({ name: a.name, id: typeof a.id === 'string' ? a.id : null }))
        : [],
      album:
        t.album && typeof t.album === 'object' && typeof t.album.name === 'string'
          ? { name: t.album.name, id: typeof t.album.id === 'string' ? t.album.id : null }
          : null,
      durationSec: typeof t.durationSec === 'number' && Number.isFinite(t.durationSec) && t.durationSec > 0 ? t.durationSec : null,
      explicit: Boolean(t.explicit),
      thumbnail: typeof t.thumbnail === 'string' ? t.thumbnail : null,
      index: typeof t.index === 'number' && Number.isFinite(t.index) ? t.index : null,
      plays: typeof t.plays === 'string' ? t.plays : null,
    },
    ...(aliasVideoIds.length > 0 && { aliasVideoIds }),
    ...(recentVideoIds.length > 0 && { recentVideoIds }),
    positionSec: Number.isFinite(pos) && pos >= 0 ? pos : 0,
    durationSec: Number.isFinite(dur) && dur >= 0 ? dur : 0,
    source:
      obj.source && typeof obj.source === 'object' && typeof obj.source.title === 'string' && typeof obj.source.type === 'string'
        ? {
            title: obj.source.title,
            type: obj.source.type,
            ...(typeof obj.source.id === 'string' && { id: obj.source.id }),
          }
        : null,
    lastYtVideoId: typeof obj.lastYtVideoId === 'string' && obj.lastYtVideoId ? obj.lastYtVideoId : null,
    savedAt: Number(obj.savedAt) || Date.now(),
  };
}

function load(): void {
  if (loaded) return;
  loaded = true;
  try {
    cache = normalize(JSON.parse(readFileSync(playbackFile(), 'utf8')));
  } catch {
    cache = null;
  }
}

/** Returns the last saved playback state from config/playback.json, or null if none exists. */
export function playbackGet(): SavedPlayback | null {
  load();
  return cache ? structuredClone(cache) : null;
}

/** Updates the saved playback state and schedules a debounced write to config/playback.json. */
export function playbackSet(raw: unknown): SavedPlayback | null {
  load();
  const next = normalize(raw);
  if (!next) return cache ? structuredClone(cache) : null;
  cache = next;
  dirty = true;
  scheduleFlush();
  return structuredClone(cache);
}

/** Updates and immediately writes config/playback.json (for window close / unload). */
export function playbackSaveNow(raw: unknown): void {
  load();
  const next = normalize(raw);
  if (!next) return;
  cache = next;
  dirty = true;
  playbackFlush();
}

/** Writes immediately if there are pending changes, for quitting. */
export function playbackFlush(): void {
  if (writing) {
    clearTimeout(writing);
    writing = undefined;
  }
  if (!dirty || !cache) return;
  dirty = false;
  const file = playbackFile();
  mkdirSync(dirname(file), { recursive: true });
  const temp = `${file}.tmp`;
  writeFileSync(temp, JSON.stringify(cache, null, 2));
  renameSync(temp, file);
}

function scheduleFlush(): void {
  if (writing) clearTimeout(writing);
  writing = setTimeout(() => {
    writing = undefined;
    playbackFlush();
  }, 250);
}
