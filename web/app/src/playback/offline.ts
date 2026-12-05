/**
 * Downloaded songs: the audio file kept in this computer's IndexedDB, so a
 * song plays with no connection. Saved in the app's own storage, not as
 * files; the engine plays a download in place of streaming it.
 */
import { create } from 'zustand';
import type { Track } from '@/data/music/types';

const DB = 'bitchord-offline';
const STORE = 'audio';

export interface Download {
  videoId: string;
  blob: Blob;
  track: Track;
  savedAt: number;
}

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB, 1);
    req.onupgradeneeded = () => req.result.createObjectStore(STORE, { keyPath: 'videoId' });
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function tx<T>(mode: IDBTransactionMode, run: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open();
  return new Promise<T>((resolve, reject) => {
    const req = run(db.transaction(STORE, mode).objectStore(STORE));
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

export const getDownload = (videoId: string) => tx<Download | undefined>('readonly', (s) => s.get(videoId) as IDBRequest<Download | undefined>);

interface OfflineState {
  /** Downloaded songs, newest first, without their audio. */
  items: { videoId: string; track: Track; size: number; savedAt: number }[];
  /** Songs downloading now, 0–1 (−1 failed). */
  active: Record<string, number>;
  loaded: boolean;
}

export const useOffline = create<OfflineState>()(() => ({ items: [], active: {}, loaded: false }));

async function refresh(): Promise<void> {
  const all = await tx<Download[]>('readonly', (s) => s.getAll() as IDBRequest<Download[]>).catch(() => [] as Download[]);
  useOffline.setState({
    loaded: true,
    items: all
      .map((d) => ({ videoId: d.videoId, track: d.track, size: d.blob.size, savedAt: d.savedAt }))
      .sort((a, b) => b.savedAt - a.savedAt),
  });
}
void refresh();

const setActive = (videoId: string, value: number | null) =>
  useOffline.setState((s) => {
    const active = { ...s.active };
    if (value === null) delete active[videoId];
    else active[videoId] = value;
    return { active };
  });

export const isDownloaded = (videoId: string) => useOffline.getState().items.some((i) => i.videoId === videoId);

/** Downloads one song. Resolves false when YouTube only streams it (no file to save). */
export async function download(track: Track): Promise<boolean> {
  if (isDownloaded(track.videoId) || track.videoId in useOffline.getState().active) return true;
  setActive(track.videoId, 0);
  try {
    const { fetchTrackAudio } = await import('@/playback/automix/fetchAudio');
    const { bytes } = await fetchTrackAudio(track.videoId);
    const head = new Uint8Array(bytes, 0, 4);
    const webm = head[0] === 0x1a && head[1] === 0x45 && head[2] === 0xdf && head[3] === 0xa3;
    const blob = new Blob([bytes], { type: webm ? 'audio/webm' : 'audio/mp4' });
    await tx('readwrite', (s) => s.put({ videoId: track.videoId, blob, track, savedAt: Date.now() } satisfies Download));
    setActive(track.videoId, null);
    await refresh();
    return true;
  } catch {
    setActive(track.videoId, -1);
    setTimeout(() => setActive(track.videoId, null), 4000);
    return false;
  }
}

/** Downloads a list, a few at a time. */
export async function downloadAll(tracks: Track[]): Promise<void> {
  const todo = tracks.filter((t) => !isDownloaded(t.videoId));
  let next = 0;
  const worker = async () => {
    while (next < todo.length) await download(todo[next++]!);
  };
  await Promise.all([worker(), worker(), worker()]);
}

export async function removeDownload(videoId: string): Promise<void> {
  await tx('readwrite', (s) => s.delete(videoId));
  await refresh();
}

export async function removeAllDownloads(): Promise<void> {
  await tx('readwrite', (s) => s.clear());
  await refresh();
}
