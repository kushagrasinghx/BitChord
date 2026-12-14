import { openDB, type DBSchema, type IDBPDatabase } from 'idb';
import { create } from 'zustand';
import type { Track } from '@/data/music/types';

export interface OfflineTrackMeta {
  videoId: string;
  title: string;
  artist: string;
  album: string | null;
  durationSec: number | null;
  artworkUrl: string | null;
  mime: string;
  sizeBytes: number;
  cachedAt: number;
}

export interface OfflineTrackRecord extends OfflineTrackMeta {
  bytes: ArrayBuffer;
}

export interface OfflineCollection {
  id: string;
  kind: 'playlist' | 'album';
  title: string;
  artworkUrl: string | null;
  trackIds: string[];
  cachedAt: number;
}

export interface OfflineSyncProgress {
  done: number;
  total: number;
  currentTitle?: string;
}

interface OfflineDB extends DBSchema {
  tracks: { key: string; value: OfflineTrackRecord };
  collections: { key: string; value: OfflineCollection };
}

export const CACHE_LIMIT_CHOICES = [0, 500, 1024, 2048, 5120] as const;

const LIMIT_KEY = 'bitchord:offline-limit';

function loadLimitMb(): number {
  try {
    if (typeof localStorage === 'undefined') return 0;
    const raw = Number(localStorage.getItem(LIMIT_KEY) ?? '0');
    return Number.isFinite(raw) && raw >= 0 ? raw : 0;
  } catch {
    return 0;
  }
}

interface OfflineCacheState {
  initialized: boolean;
  tracks: Record<string, OfflineTrackMeta>;
  collections: Record<string, OfflineCollection>;
  syncing: Record<string, OfflineSyncProgress>;
  cacheLimitMb: number;
}

export const useOfflineCache = create<OfflineCacheState>()(() => ({
  initialized: false,
  tracks: {},
  collections: {},
  syncing: {},
  cacheLimitMb: loadLimitMb(),
}));

export function selectTracksToEvict(
  tracks: readonly OfflineTrackMeta[],
  limitBytes: number,
  incomingBytes = 0,
): string[] {
  if (limitBytes <= 0) return [];
  let total = tracks.reduce((sum, t) => sum + t.sizeBytes, 0) + incomingBytes;
  if (total <= limitBytes) return [];
  const sorted = [...tracks].sort((a, b) => a.cachedAt - b.cachedAt);
  const evict: string[] = [];
  for (const t of sorted) {
    if (total <= limitBytes) break;
    evict.push(t.videoId);
    total -= t.sizeBytes;
  }
  return evict;
}

export async function enforceCacheLimit(incomingBytes = 0): Promise<number> {
  const { cacheLimitMb, tracks } = useOfflineCache.getState();
  if (cacheLimitMb <= 0) return 0;
  const limitBytes = cacheLimitMb * 1024 * 1024;
  const toEvict = selectTracksToEvict(Object.values(tracks), limitBytes, incomingBytes);
  for (const id of toEvict) {
    await removeOfflineTrack(id);
  }
  return toEvict.length;
}

export async function setCacheLimitMb(mb: number): Promise<void> {
  const next = Math.max(0, Math.round(mb));
  if (typeof localStorage !== 'undefined') {
    localStorage.setItem(LIMIT_KEY, String(next));
  }
  useOfflineCache.setState({ cacheLimitMb: next });
  await enforceCacheLimit(0);
}

let dbPromise: Promise<IDBPDatabase<OfflineDB>> | null = null;

function getDb(): Promise<IDBPDatabase<OfflineDB>> | null {
  if (typeof indexedDB === 'undefined') return null;
  dbPromise ??= openDB<OfflineDB>('bitchord-offline', 1, {
    upgrade(db) {
      if (!db.objectStoreNames.contains('tracks')) {
        db.createObjectStore('tracks', { keyPath: 'videoId' });
      }
      if (!db.objectStoreNames.contains('collections')) {
        db.createObjectStore('collections', { keyPath: 'id' });
      }
    },
  });
  return dbPromise;
}

function toMeta(rec: OfflineTrackRecord): OfflineTrackMeta {
  return {
    videoId: rec.videoId,
    title: rec.title,
    artist: rec.artist,
    album: rec.album,
    durationSec: rec.durationSec,
    artworkUrl: rec.artworkUrl,
    mime: rec.mime,
    sizeBytes: rec.sizeBytes,
    cachedAt: rec.cachedAt,
  };
}

let initPromise: Promise<void> | null = null;

export async function initOfflineCache(): Promise<void> {
  if (useOfflineCache.getState().initialized) return;
  if (initPromise) return initPromise;
  initPromise = (async () => {
    try {
      const db = getDb();
      if (!db) {
        useOfflineCache.setState({ initialized: true });
        return;
      }
      const conn = await db;
      const [allTracks, allCollections] = await Promise.all([conn.getAll('tracks'), conn.getAll('collections')]);
      const tracks: Record<string, OfflineTrackMeta> = {};
      for (const t of allTracks) tracks[t.videoId] = toMeta(t);
      const collections: Record<string, OfflineCollection> = {};
      for (const c of allCollections) collections[c.id] = c;
      useOfflineCache.setState({ initialized: true, tracks, collections });
    } catch {
      useOfflineCache.setState({ initialized: true });
    } finally {
      initPromise = null;
    }
  })();
  return initPromise;
}

export function isTrackOffline(videoId: string): boolean {
  return videoId in useOfflineCache.getState().tracks;
}

export function isCollectionOffline(collectionId: string): boolean {
  const col = useOfflineCache.getState().collections[collectionId];
  if (!col || col.trackIds.length === 0) return false;
  const tracks = useOfflineCache.getState().tracks;
  return col.trackIds.every((id) => id in tracks);
}

export function setCollectionSyncProgress(collectionId: string, progress: OfflineSyncProgress | null): void {
  useOfflineCache.setState((s) => {
    const syncing = { ...s.syncing };
    if (progress === null) delete syncing[collectionId];
    else syncing[collectionId] = progress;
    return { syncing };
  });
}

export async function saveOfflineTrack(track: Track, bytes: Uint8Array, mime: string): Promise<OfflineTrackMeta> {
  const buffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
  await enforceCacheLimit(buffer.byteLength);
  const record: OfflineTrackRecord = {
    videoId: track.videoId,
    title: track.title,
    artist: track.artists.map((a) => a.name).join(', '),
    album: track.album?.name ?? null,
    durationSec: track.durationSec ?? null,
    artworkUrl: track.thumbnail ?? null,
    mime: mime || 'audio/mp4',
    sizeBytes: buffer.byteLength,
    cachedAt: Date.now(),
    bytes: buffer,
  };
  const db = getDb();
  if (db) {
    await (await db).put('tracks', record);
  }
  const meta = toMeta(record);
  useOfflineCache.setState((s) => ({
    initialized: true,
    tracks: { ...s.tracks, [track.videoId]: meta },
  }));
  return meta;
}

export async function saveOfflineCollection(collection: OfflineCollection): Promise<void> {
  const db = getDb();
  if (db) {
    await (await db).put('collections', collection);
  }
  useOfflineCache.setState((s) => ({
    initialized: true,
    collections: { ...s.collections, [collection.id]: collection },
  }));
}

export async function removeOfflineTrack(videoId: string): Promise<void> {
  const db = getDb();
  if (db) {
    await (await db).delete('tracks', videoId);
  }
  useOfflineCache.setState((s) => {
    const tracks = { ...s.tracks };
    delete tracks[videoId];
    return { tracks };
  });
}

export async function removeOfflineCollection(collectionId: string): Promise<void> {
  const state = useOfflineCache.getState();
  const target = state.collections[collectionId];
  const db = getDb();
  if (db) {
    await (await db).delete('collections', collectionId);
  }
  const remainingCollections = { ...state.collections };
  delete remainingCollections[collectionId];

  // Remove tracks that are no longer referenced by any remaining offline collection.
  const stillReferenced = new Set<string>();
  for (const col of Object.values(remainingCollections)) {
    for (const id of col.trackIds) stillReferenced.add(id);
  }
  const nextTracks = { ...state.tracks };
  if (target) {
    for (const id of target.trackIds) {
      if (!stillReferenced.has(id)) {
        delete nextTracks[id];
        if (db) await (await db).delete('tracks', id);
      }
    }
  }
  useOfflineCache.setState({ collections: remainingCollections, tracks: nextTracks });
}

export async function clearOfflineCache(): Promise<void> {
  const db = getDb();
  if (db) {
    const conn = await db;
    await Promise.all([conn.clear('tracks'), conn.clear('collections')]);
  }
  useOfflineCache.setState({ tracks: {}, collections: {}, syncing: {} });
}

const activeBlobUrls = new Map<string, string>();

export async function getOfflineTrackBlobUrl(videoId: string): Promise<{ url: string; meta: OfflineTrackMeta } | null> {
  try {
    const db = getDb();
    if (!db) return null;
    const rec = await (await db).get('tracks', videoId);
    if (!rec) return null;
    const prev = activeBlobUrls.get(videoId);
    if (prev) return { url: prev, meta: toMeta(rec) };
    const url = URL.createObjectURL(new Blob([rec.bytes], { type: rec.mime || 'audio/mp4' }));
    activeBlobUrls.set(videoId, url);
    return { url, meta: toMeta(rec) };
  } catch {
    return null;
  }
}

export function offlineStorageBytes(): number {
  return Object.values(useOfflineCache.getState().tracks).reduce((sum, t) => sum + t.sizeBytes, 0);
}
