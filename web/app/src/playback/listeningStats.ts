import { openDB, type DBSchema, type IDBPDatabase } from 'idb';
import { create } from 'zustand';

export type StatsWindow = '7d' | '30d' | 'all';

export interface PlayEvent {
  id?: number;
  videoId: string;
  title: string;
  artist: string;
  album: string | null;
  artworkUrl: string | null;
  listenedSec: number;
  startedAt: number;
  hour: number;
}

export interface StatsSummary {
  totalPlays: number;
  totalMinutes: number;
  uniqueTracks: number;
  uniqueArtists: number;
  topArtists: { name: string; plays: number; minutes: number }[];
  topTracks: {
    videoId: string;
    title: string;
    artist: string;
    artworkUrl: string | null;
    plays: number;
    minutes: number;
  }[];
  hourlyMinutes: number[];
  peakHour: number | null;
  timePersona: string;
}

interface StatsDB extends DBSchema {
  events: { key: number; value: PlayEvent };
}

interface ListeningStatsState {
  initialized: boolean;
  events: PlayEvent[];
}

export const useListeningStats = create<ListeningStatsState>()(() => ({
  initialized: false,
  events: [],
}));

const MIN_LISTEN_SEC = 10;
let dbPromise: Promise<IDBPDatabase<StatsDB>> | null = null;

function getDb(): Promise<IDBPDatabase<StatsDB>> | null {
  if (typeof indexedDB === 'undefined') return null;
  dbPromise ??= openDB<StatsDB>('bitchord-stats', 1, {
    upgrade(db) {
      if (!db.objectStoreNames.contains('events')) {
        db.createObjectStore('events', { keyPath: 'id', autoIncrement: true });
      }
    },
  });
  return dbPromise;
}

let initPromise: Promise<void> | null = null;

export async function initListeningStats(): Promise<void> {
  if (useListeningStats.getState().initialized) return;
  if (initPromise) return initPromise;
  initPromise = (async () => {
    try {
      const db = getDb();
      if (!db) {
        useListeningStats.setState({ initialized: true });
        return;
      }
      const events = await (await db).getAll('events');
      useListeningStats.setState({ initialized: true, events });
    } catch {
      useListeningStats.setState({ initialized: true });
    } finally {
      initPromise = null;
    }
  })();
  return initPromise;
}

export async function recordPlayEvent(event: Omit<PlayEvent, 'id'>): Promise<void> {
  if (event.listenedSec < MIN_LISTEN_SEC || !event.videoId) return;
  const entry: PlayEvent = { ...event };
  try {
    const db = getDb();
    if (db) {
      const id = await (await db).add('events', entry);
      entry.id = id;
    }
  } catch {
    // Keep in-memory state even if IndexedDB write fails.
  }
  useListeningStats.setState((s) => ({
    initialized: true,
    events: [...s.events, entry],
  }));
}

export async function clearListeningStats(): Promise<void> {
  try {
    const db = getDb();
    if (db) await (await db).clear('events');
  } catch {
    // ignore
  }
  useListeningStats.setState({ events: [], initialized: true });
}

function personaForHour(hour: number | null): string {
  if (hour === null) return 'Just Getting Started';
  if (hour >= 5 && hour < 12) return 'Morning Listener';
  if (hour >= 12 && hour < 17) return 'Afternoon Cruiser';
  if (hour >= 17 && hour < 22) return 'Evening Groover';
  return 'Night Owl';
}

export function computeStatsSummary(
  events: PlayEvent[],
  window: StatsWindow,
  now = Date.now(),
): StatsSummary {
  const cutoff =
    window === '7d'
      ? now - 7 * 24 * 60 * 60 * 1000
      : window === '30d'
        ? now - 30 * 24 * 60 * 60 * 1000
        : 0;
  const filtered = cutoff > 0 ? events.filter((e) => e.startedAt >= cutoff) : events;

  let totalSec = 0;
  const trackMap = new Map<
    string,
    { videoId: string; title: string; artist: string; artworkUrl: string | null; plays: number; sec: number }
  >();
  const artistMap = new Map<string, { name: string; plays: number; sec: number }>();
  const hourlySec = new Array<number>(24).fill(0);

  for (const e of filtered) {
    totalSec += e.listenedSec;
    const h = Math.max(0, Math.min(23, Math.floor(e.hour)));
    hourlySec[h] = (hourlySec[h] ?? 0) + e.listenedSec;

    const prevTrack = trackMap.get(e.videoId);
    if (prevTrack) {
      prevTrack.plays += 1;
      prevTrack.sec += e.listenedSec;
      if (!prevTrack.artworkUrl && e.artworkUrl) prevTrack.artworkUrl = e.artworkUrl;
    } else {
      trackMap.set(e.videoId, {
        videoId: e.videoId,
        title: e.title,
        artist: e.artist,
        artworkUrl: e.artworkUrl,
        plays: 1,
        sec: e.listenedSec,
      });
    }

    const artistNames = e.artist
      .split(',')
      .map((a) => a.trim())
      .filter(Boolean);
    for (const name of artistNames.length ? artistNames : ['Unknown Artist']) {
      const prevArtist = artistMap.get(name);
      if (prevArtist) {
        prevArtist.plays += 1;
        prevArtist.sec += e.listenedSec;
      } else {
        artistMap.set(name, { name, plays: 1, sec: e.listenedSec });
      }
    }
  }

  const topArtists = [...artistMap.values()]
    .sort((a, b) => b.sec - a.sec || b.plays - a.plays)
    .slice(0, 10)
    .map((a) => ({ name: a.name, plays: a.plays, minutes: Math.round(a.sec / 60) }));

  const topTracks = [...trackMap.values()]
    .sort((a, b) => b.sec - a.sec || b.plays - a.plays)
    .slice(0, 10)
    .map((t) => ({
      videoId: t.videoId,
      title: t.title,
      artist: t.artist,
      artworkUrl: t.artworkUrl,
      plays: t.plays,
      minutes: Math.round(t.sec / 60),
    }));

  const hourlyMinutes = hourlySec.map((s) => Math.round(s / 60));
  let peakHour: number | null = null;
  let maxSec = 0;
  for (let h = 0; h < 24; h++) {
    if ((hourlySec[h] ?? 0) > maxSec) {
      maxSec = hourlySec[h] ?? 0;
      peakHour = h;
    }
  }

  return {
    totalPlays: filtered.length,
    totalMinutes: Math.round(totalSec / 60),
    uniqueTracks: trackMap.size,
    uniqueArtists: artistMap.size,
    topArtists,
    topTracks,
    hourlyMinutes,
    peakHour,
    timePersona: personaForHour(peakHour),
  };
}

interface ActiveSession {
  videoId: string;
  title: string;
  artist: string;
  album: string | null;
  artworkUrl: string | null;
  startedAt: number;
  hour: number;
  heardSec: number;
}

/** Tracks local listening history for StatsPage & Daily Mixes. */
export function startListeningStats(): () => void {
  void initListeningStats();
  let disposed = false;
  let cleanup: (() => void) | null = null;

  void import('@/state/player').then(({ getAudio, onTrackEnded, usePlayer }) => {
    if (disposed) return;
    let active: ActiveSession | null = null;

    const flushActive = () => {
      if (!active) return;
      const audio = getAudio();
      if (audio && Number.isFinite(audio.currentTime)) {
        active.heardSec = Math.max(active.heardSec, audio.currentTime);
      }
      const closing = active;
      active = null;
      if (closing.heardSec >= MIN_LISTEN_SEC) {
        void recordPlayEvent({
          videoId: closing.videoId,
          title: closing.title,
          artist: closing.artist,
          album: closing.album,
          artworkUrl: closing.artworkUrl,
          listenedSec: Math.round(closing.heardSec),
          startedAt: closing.startedAt,
          hour: closing.hour,
        });
      }
    };

    const sync = () => {
      const { nowPlaying, status } = usePlayer.getState();
      if (!nowPlaying) {
        flushActive();
        return;
      }
      if (active && active.videoId !== nowPlaying.videoId) {
        flushActive();
      }
      if (!active && status === 'playing') {
        const now = new Date();
        const { queue, index } = usePlayer.getState();
        const currentTrack = queue[index]?.track;
        active = {
          videoId: nowPlaying.videoId,
          title: nowPlaying.title,
          artist: nowPlaying.artist,
          album: currentTrack?.album?.name ?? null,
          artworkUrl: nowPlaying.artworkUrl ?? null,
          startedAt: now.getTime(),
          hour: now.getHours(),
          heardSec: getAudio()?.currentTime ?? 0,
        };
      } else if (active && (status === 'playing' || status === 'paused')) {
        const audio = getAudio();
        if (audio && Number.isFinite(audio.currentTime)) {
          active.heardSec = Math.max(active.heardSec, audio.currentTime);
        }
      }
    };

    const offPlayer = usePlayer.subscribe((state, prev) => {
      if (state.nowPlaying?.videoId !== prev.nowPlaying?.videoId || state.status !== prev.status) {
        sync();
      }
    });
    const offEnded = onTrackEnded(() => flushActive());
    const timer = setInterval(sync, 5_000);
    window.addEventListener('beforeunload', flushActive);

    cleanup = () => {
      offPlayer();
      offEnded();
      clearInterval(timer);
      window.removeEventListener('beforeunload', flushActive);
      flushActive();
    };
  });

  return () => {
    disposed = true;
    cleanup?.();
  };
}
