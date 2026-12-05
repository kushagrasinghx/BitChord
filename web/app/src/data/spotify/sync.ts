/**
 * Keeps imported Spotify playlists in step with Spotify: songs added there
 * since the import (or the last sync) are matched and added to the YouTube
 * Music copy. Removals aren't mirrored: a sync never deletes anything.
 */
import { addToPlaylist } from '@/data/music/api';
import { fetchSpotifyTracks, matchToYouTube } from './api';

const IMPORTED_KEY = 'bitchord:spotify-imported';
const SEEN_KEY = 'bitchord:spotify-synced';
const LAST_KEY = 'bitchord:spotify-last-sync';
export const AUTO_SYNC_KEY = 'bitchord:spotify-autosync';
const AUTO_EVERY_MS = 6 * 3600_000;

const read = <T,>(key: string, fallback: T): T => {
  try {
    return (JSON.parse(localStorage.getItem(key) ?? 'null') as T) ?? fallback;
  } catch {
    return fallback;
  }
};

/** Records which Spotify songs a playlist's copy already reflects (called after an import). */
export function markSynced(spotifyId: string, trackIds: string[]): void {
  const seen = read<Record<string, string[]>>(SEEN_KEY, {});
  seen[spotifyId] = [...new Set([...(seen[spotifyId] ?? []), ...trackIds])];
  localStorage.setItem(SEEN_KEY, JSON.stringify(seen));
}

export const importedCount = () => Object.keys(read<Record<string, string>>(IMPORTED_KEY, {})).length;
export const lastSync = () => read<number>(LAST_KEY, 0);
export const autoSync = () => localStorage.getItem(AUTO_SYNC_KEY) !== 'off';

export interface SyncResult {
  playlists: number;
  added: number;
  missing: number;
}

let running: Promise<SyncResult> | null = null;

export function syncImported(onProgress?: (text: string) => void): Promise<SyncResult> {
  running ??= (async () => {
    const imported = read<Record<string, string>>(IMPORTED_KEY, {});
    const seen = read<Record<string, string[]>>(SEEN_KEY, {});
    const result: SyncResult = { playlists: 0, added: 0, missing: 0 };
    const entries = Object.entries(imported);
    for (const [n, [spotifyId, ytId]] of entries.entries()) {
      onProgress?.(`Checking playlist ${n + 1} of ${entries.length}…`);
      try {
        const tracks = await fetchSpotifyTracks(spotifyId, () => {});
        const known = new Set(seen[spotifyId] ?? []);
        const fresh = tracks.filter((t) => !known.has(t.id));
        for (const track of fresh) {
          const match = await matchToYouTube(track).catch(() => null);
          if (match) {
            await addToPlaylist(ytId, match.videoId);
            result.added++;
          } else result.missing++;
        }
        seen[spotifyId] = tracks.map((t) => t.id);
        result.playlists++;
      } catch {
        // A playlist deleted on either side: skip it this time.
      }
    }
    localStorage.setItem(SEEN_KEY, JSON.stringify(seen));
    localStorage.setItem(LAST_KEY, JSON.stringify(Date.now()));
    return result;
  })().finally(() => (running = null));
  return running;
}

/** Runs a sync in the background when one is due (every six hours while BitChord is open). */
export function maybeAutoSync(): void {
  if (!autoSync() || !importedCount() || Date.now() - lastSync() < AUTO_EVERY_MS) return;
  void syncImported().catch(() => {});
}
