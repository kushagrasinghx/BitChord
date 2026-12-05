/**
 * Every song played for at least 30 seconds, kept on this computer: what
 * Recently Played and the Smart Playlists are built from.
 */
import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { Track } from '@/data/music/types';
import { usePlayer } from '@/state/player';

export interface Play {
  videoId: string;
  /** When it started, ms since the epoch. */
  at: number;
}

interface HistoryState {
  plays: Play[];
  /** The latest copy of each played track, for drawing it. */
  tracks: Record<string, Track>;
  record: (track: Track) => void;
  clear: () => void;
}

const MAX_PLAYS = 8000;

export const useHistory = create<HistoryState>()(
  persist(
    (set) => ({
      plays: [],
      tracks: {},
      record: (track) =>
        set((s) => {
          const plays = [...s.plays, { videoId: track.videoId, at: Date.now() }].slice(-MAX_PLAYS);
          const keep = new Set(plays.map((p) => p.videoId));
          const tracks: Record<string, Track> = {};
          for (const [id, t] of Object.entries(s.tracks)) if (keep.has(id)) tracks[id] = t;
          tracks[track.videoId] = { ...track, index: null, plays: null };
          return { plays, tracks };
        }),
      clear: () => set({ plays: [], tracks: {} }),
    }),
    { name: 'bitchord:history', version: 1 },
  ),
);

const DAY = 86_400_000;

/** The distinct tracks played, newest first. */
export function recentlyPlayed(plays: Play[], tracks: Record<string, Track>, limit = 200): Track[] {
  const seen = new Set<string>();
  const out: Track[] = [];
  for (let i = plays.length - 1; i >= 0 && out.length < limit; i--) {
    const id = plays[i]!.videoId;
    if (seen.has(id) || !tracks[id]) continue;
    seen.add(id);
    out.push(tracks[id]!);
  }
  return out;
}

function counts(plays: Play[], keep: (p: Play) => boolean): Map<string, number> {
  const out = new Map<string, number>();
  for (const p of plays) if (keep(p)) out.set(p.videoId, (out.get(p.videoId) ?? 0) + 1);
  return out;
}

function ranked(map: Map<string, number>, tracks: Record<string, Track>, min = 1, limit = 100): Track[] {
  return [...map.entries()]
    .filter(([id, n]) => n >= min && tracks[id])
    .sort((a, b) => b[1] - a[1])
    .slice(0, limit)
    .map(([id]) => tracks[id]!);
}

export interface SmartPlaylist {
  id: string;
  title: string;
  detail: string;
  /** Two CSS colours for its cover. */
  colors: [string, string];
  build: (plays: Play[], tracks: Record<string, Track>) => Track[];
}

export const SMART_PLAYLISTS: SmartPlaylist[] = [
  {
    id: 'on-repeat',
    title: 'On Repeat',
    detail: 'Songs you’ve played three or more times this week.',
    colors: ['#ff375f', '#ff9f0a'],
    build: (plays, tracks) => ranked(counts(plays, (p) => p.at > Date.now() - 7 * DAY), tracks, 3),
  },
  {
    id: 'top-25',
    title: 'Top 25 Most Played',
    detail: 'Your most played songs of the last 30 days.',
    colors: ['#5e5ce6', '#bf5af2'],
    build: (plays, tracks) => ranked(counts(plays, (p) => p.at > Date.now() - 30 * DAY), tracks, 1, 25),
  },
  {
    id: 'all-time',
    title: 'All-Time Favorites',
    detail: 'The songs you come back to most, ever.',
    colors: ['#ff9f0a', '#ffd60a'],
    build: (plays, tracks) => ranked(counts(plays, () => true), tracks, 2, 100),
  },
  {
    id: 'forgotten',
    title: 'Forgotten Favorites',
    detail: 'Songs you loved, played three or more times, but not in the last month.',
    colors: ['#30d158', '#64d2ff'],
    build: (plays, tracks) => {
      const recent = new Set(plays.filter((p) => p.at > Date.now() - 30 * DAY).map((p) => p.videoId));
      return ranked(counts(plays, (p) => !recent.has(p.videoId)), tracks, 3);
    },
  },
  {
    id: 'late-night',
    title: 'Late Night',
    detail: 'What you play between 10 PM and 4 AM.',
    colors: ['#0a84ff', '#5e5ce6'],
    build: (plays, tracks) => ranked(counts(plays, (p) => { const h = new Date(p.at).getHours(); return h >= 22 || h < 4; }), tracks),
  },
  {
    id: 'mornings',
    title: 'Morning Mix',
    detail: 'What you play between 5 and 11 AM.',
    colors: ['#ffd60a', '#ff9f0a'],
    build: (plays, tracks) => ranked(counts(plays, (p) => { const h = new Date(p.at).getHours(); return h >= 5 && h < 11; }), tracks),
  },
  {
    id: 'one-hit',
    title: 'Heard Once',
    detail: 'Songs you’ve played only once: worth another listen.',
    colors: ['#64d2ff', '#30d158'],
    build: (plays, tracks) => {
      const all = counts(plays, () => true);
      return recentlyPlayed(plays, tracks, 400).filter((t) => all.get(t.videoId) === 1).slice(0, 100);
    },
  },
];

// ---- Recording ----------------------------------------------------------------------------

const LISTENED_MS = 30_000;
let timer: ReturnType<typeof setTimeout> | undefined;
let pending: string | null = null;

usePlayer.subscribe((s, prev) => {
  const id = s.nowPlaying?.videoId ?? null;
  if (id === (prev.nowPlaying?.videoId ?? null)) return;
  clearTimeout(timer);
  pending = id;
  if (!id) return;
  timer = setTimeout(function check() {
    const now = usePlayer.getState();
    if (now.nowPlaying?.videoId !== pending) return;
    if (now.status !== 'playing') {
      // Paused before 30 s: count it once playback has run long enough.
      timer = setTimeout(check, 5000);
      return;
    }
    const entry = now.queue[now.index]?.track;
    if (entry && entry.videoId === pending) useHistory.getState().record(entry);
    pending = null;
  }, LISTENED_MS);
});
