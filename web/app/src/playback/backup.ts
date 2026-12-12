import { openDB } from 'idb';
import type { PlayEvent } from './listeningStats';

export const BACKUP_VERSION = 1;

export interface BitChordBackup {
  version: 1;
  app: 'BitChord';
  exportedAt: string;
  settings: Record<string, string>;
  statsEvents: PlayEvent[];
}

export function collectLocalSettings(
  storage: Pick<Storage, 'length' | 'key' | 'getItem'> | undefined = typeof localStorage !== 'undefined'
    ? localStorage
    : undefined,
): Record<string, string> {
  const settings: Record<string, string> = {};
  if (!storage) return settings;
  for (let i = 0; i < storage.length; i++) {
    const k = storage.key(i);
    if (!k || !k.startsWith('bitchord:')) continue;
    const v = storage.getItem(k);
    if (typeof v === 'string') settings[k] = v;
  }
  return settings;
}

export function buildBackupPayload(
  settings: Record<string, string>,
  statsEvents: readonly PlayEvent[],
  now = new Date(),
): BitChordBackup {
  return {
    version: BACKUP_VERSION,
    app: 'BitChord',
    exportedAt: now.toISOString(),
    settings: { ...settings },
    statsEvents: statsEvents.map((e) => ({
      videoId: e.videoId,
      title: e.title,
      artist: e.artist,
      album: e.album ?? null,
      artworkUrl: e.artworkUrl ?? null,
      listenedSec: e.listenedSec,
      startedAt: e.startedAt,
      hour: e.hour,
    })),
  };
}

export function parseBackupPayload(raw: string): BitChordBackup {
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new Error('Invalid JSON backup file');
  }
  if (!parsed || typeof parsed !== 'object') {
    throw new Error('Backup file is not a valid object');
  }
  const obj = parsed as Record<string, unknown>;
  if (obj.version !== BACKUP_VERSION || obj.app !== 'BitChord') {
    throw new Error('Unsupported BitChord backup format');
  }
  const settings: Record<string, string> = {};
  if (obj.settings && typeof obj.settings === 'object' && !Array.isArray(obj.settings)) {
    for (const [k, v] of Object.entries(obj.settings as Record<string, unknown>)) {
      if (k.startsWith('bitchord:') && typeof v === 'string') {
        settings[k] = v;
      }
    }
  }
  const statsEvents: PlayEvent[] = [];
  if (Array.isArray(obj.statsEvents)) {
    for (const item of obj.statsEvents) {
      if (!item || typeof item !== 'object') continue;
      const ev = item as Record<string, unknown>;
      if (
        typeof ev.videoId === 'string' &&
        typeof ev.title === 'string' &&
        typeof ev.artist === 'string' &&
        typeof ev.listenedSec === 'number' &&
        typeof ev.startedAt === 'number' &&
        typeof ev.hour === 'number'
      ) {
        statsEvents.push({
          videoId: ev.videoId,
          title: ev.title,
          artist: ev.artist,
          album: typeof ev.album === 'string' ? ev.album : null,
          artworkUrl: typeof ev.artworkUrl === 'string' ? ev.artworkUrl : null,
          listenedSec: ev.listenedSec,
          startedAt: ev.startedAt,
          hour: ev.hour,
        });
      }
    }
  }
  return {
    version: 1,
    app: 'BitChord',
    exportedAt: typeof obj.exportedAt === 'string' ? obj.exportedAt : new Date().toISOString(),
    settings,
    statsEvents,
  };
}

async function readStatsEvents(): Promise<PlayEvent[]> {
  if (typeof indexedDB === 'undefined') return [];
  try {
    const db = await openDB('bitchord-stats', 1, {
      upgrade(u) {
        if (!u.objectStoreNames.contains('events')) {
          u.createObjectStore('events', { keyPath: 'id', autoIncrement: true });
        }
      },
    });
    return await db.getAll('events');
  } catch {
    return [];
  }
}

export async function exportBackupJson(): Promise<string> {
  const settings = collectLocalSettings();
  const events = await readStatsEvents();
  const payload = buildBackupPayload(settings, events);
  return JSON.stringify(payload, null, 2);
}

export async function downloadBackupFile(): Promise<{ settingsCount: number; eventsCount: number }> {
  const json = await exportBackupJson();
  const parsed = parseBackupPayload(json);
  const blob = new Blob([json], { type: 'application/json;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  const dateStr = new Date().toISOString().slice(0, 10);
  a.href = url;
  a.download = `bitchord-backup-${dateStr}.json`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 5000);
  return {
    settingsCount: Object.keys(parsed.settings).length,
    eventsCount: parsed.statsEvents.length,
  };
}

export async function importBackupJson(
  raw: string,
  mode: 'merge' | 'replace' = 'merge',
): Promise<{ settingsCount: number; eventsAdded: number }> {
  const backup = parseBackupPayload(raw);

  if (typeof localStorage !== 'undefined') {
    if (mode === 'replace') {
      const toDelete: string[] = [];
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (k && k.startsWith('bitchord:') && !(k in backup.settings)) {
          toDelete.push(k);
        }
      }
      for (const k of toDelete) localStorage.removeItem(k);
    }
    for (const [k, v] of Object.entries(backup.settings)) {
      localStorage.setItem(k, v);
    }
  }

  let eventsAdded = 0;
  if (typeof indexedDB !== 'undefined') {
    const db = await openDB('bitchord-stats', 1, {
      upgrade(u) {
        if (!u.objectStoreNames.contains('events')) {
          u.createObjectStore('events', { keyPath: 'id', autoIncrement: true });
        }
      },
    });
    const existing = mode === 'replace' ? [] : ((await db.getAll('events')) as PlayEvent[]);
    if (mode === 'replace') {
      await db.clear('events');
    }
    const seen = new Set(existing.map((e) => `${e.startedAt}:${e.videoId}`));
    const tx = db.transaction('events', 'readwrite');
    for (const ev of backup.statsEvents) {
      const key = `${ev.startedAt}:${ev.videoId}`;
      if (seen.has(key)) continue;
      seen.add(key);
      await tx.store.add(ev);
      eventsAdded++;
    }
    await tx.done;

    const { useListeningStats } = await import('./listeningStats');
    const refreshed = (await db.getAll('events')) as PlayEvent[];
    useListeningStats.setState({ initialized: true, events: refreshed });
  }

  return {
    settingsCount: Object.keys(backup.settings).length,
    eventsAdded,
  };
}
