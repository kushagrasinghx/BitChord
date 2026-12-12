import { openDB, type DBSchema, type IDBPDatabase } from 'idb';
import type { Track } from '@/data/music/types';

interface MatchCacheEntry {
  track: Track | null;
  cachedAt: number;
}

interface MatchCacheDB extends DBSchema {
  matches: { key: string; value: MatchCacheEntry };
}

const HIT_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const MISS_TTL_MS = 12 * 60 * 60 * 1000;

let dbPromise: Promise<IDBPDatabase<MatchCacheDB>> | null = null;

function getDb(): Promise<IDBPDatabase<MatchCacheDB>> | null {
  if (typeof indexedDB === 'undefined') return null;
  dbPromise ??= openDB<MatchCacheDB>('bitchord-match-cache', 1, {
    upgrade(db) {
      db.createObjectStore('matches');
    },
  });
  return dbPromise;
}

export async function getCachedMatch(spotifyId: string): Promise<{ hit: boolean; track: Track | null }> {
  try {
    const db = getDb();
    if (!db) return { hit: false, track: null };
    const entry = await (await db).get('matches', spotifyId);
    if (!entry) return { hit: false, track: null };
    const ttl = entry.track ? HIT_TTL_MS : MISS_TTL_MS;
    if (Date.now() - entry.cachedAt > ttl) return { hit: false, track: null };
    return { hit: true, track: entry.track };
  } catch {
    return { hit: false, track: null };
  }
}

export async function putCachedMatch(spotifyId: string, track: Track | null): Promise<void> {
  try {
    const db = getDb();
    if (!db) return;
    await (await db).put('matches', { track, cachedAt: Date.now() }, spotifyId);
  } catch {
    // Ignore storage quota or private-mode IndexedDB failures.
  }
}

export async function clearMatchCache(): Promise<void> {
  try {
    const db = getDb();
    if (!db) return;
    await (await db).clear('matches');
  } catch {
    // ignore
  }
}
