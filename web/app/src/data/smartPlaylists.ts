import { create } from 'zustand';
import type { Track } from '@/data/music/types';

export type SmartRuleField = 'title' | 'artist' | 'durationSec' | 'playCount' | 'explicit';
export type SmartRuleOp = 'contains' | 'equals' | 'gt' | 'lt';

export interface SmartRule {
  field: SmartRuleField;
  op: SmartRuleOp;
  value: string;
}

export interface SmartPlaylist {
  id: string;
  name: string;
  match: 'all' | 'any';
  rules: SmartRule[];
  sortBy: 'playCount' | 'lastPlayed' | 'title' | 'duration';
  limit: number;
}

export interface PlayStatEntry {
  track: Track;
  playCount: number;
  lastPlayed: number;
}

export interface LibrarySnapshot {
  version: 1;
  exportedAt: string;
  smartPlaylists: SmartPlaylist[];
  playStats: Record<string, PlayStatEntry>;
  playerSettings?: string | null;
  contentFilter?: string | null;
}

const SMART_KEY = 'hemu:smart-playlists';
const STATS_KEY = 'hemu:play-stats';

export const DEFAULT_SMART_PLAYLISTS: SmartPlaylist[] = [
  {
    id: 'most-played',
    name: 'Most Played',
    match: 'all',
    rules: [{ field: 'playCount', op: 'gt', value: '0' }],
    sortBy: 'playCount',
    limit: 50,
  },
  {
    id: 'recently-played',
    name: 'Recently Played',
    match: 'all',
    rules: [{ field: 'playCount', op: 'gt', value: '0' }],
    sortBy: 'lastPlayed',
    limit: 30,
  },
  {
    id: 'short-punchy',
    name: 'Short & Punchy (< 3 min)',
    match: 'all',
    rules: [{ field: 'durationSec', op: 'lt', value: '180' }],
    sortBy: 'playCount',
    limit: 40,
  },
];

function loadPlaylists(): SmartPlaylist[] {
  try {
    const raw = localStorage.getItem(SMART_KEY);
    if (!raw) return DEFAULT_SMART_PLAYLISTS;
    const parsed = JSON.parse(raw) as SmartPlaylist[];
    return Array.isArray(parsed) && parsed.length > 0 ? parsed : DEFAULT_SMART_PLAYLISTS;
  } catch {
    return DEFAULT_SMART_PLAYLISTS;
  }
}

function loadStats(): Record<string, PlayStatEntry> {
  try {
    return JSON.parse(localStorage.getItem(STATS_KEY) ?? '{}') as Record<string, PlayStatEntry>;
  } catch {
    return {};
  }
}

function matchesRule(entry: PlayStatEntry, rule: SmartRule): boolean {
  const needle = rule.value.trim().toLowerCase();
  switch (rule.field) {
    case 'title': {
      const hay = entry.track.title.toLowerCase();
      return rule.op === 'equals' ? hay === needle : hay.includes(needle);
    }
    case 'artist': {
      const hay = entry.track.artists.map((a) => a.name).join(', ').toLowerCase();
      return rule.op === 'equals' ? hay === needle : hay.includes(needle);
    }
    case 'durationSec': {
      const val = entry.track.durationSec ?? 0;
      const target = Number(rule.value);
      if (!Number.isFinite(target)) return false;
      if (rule.op === 'gt') return val > target;
      if (rule.op === 'lt') return val > 0 && val < target;
      return val === target;
    }
    case 'playCount': {
      const val = entry.playCount;
      const target = Number(rule.value);
      if (!Number.isFinite(target)) return false;
      if (rule.op === 'gt') return val > target;
      if (rule.op === 'lt') return val < target;
      return val === target;
    }
    case 'explicit': {
      const flag = Boolean(entry.track.explicit);
      return needle === 'true' || needle === 'yes' ? flag : !flag;
    }
  }
}

export function evaluateSmartPlaylist(playlist: SmartPlaylist, stats: Record<string, PlayStatEntry>): PlayStatEntry[] {
  const entries = Object.values(stats);
  const filtered = entries.filter((entry) => {
    if (playlist.rules.length === 0) return true;
    return playlist.match === 'all'
      ? playlist.rules.every((r) => matchesRule(entry, r))
      : playlist.rules.some((r) => matchesRule(entry, r));
  });

  filtered.sort((a, b) => {
    switch (playlist.sortBy) {
      case 'playCount':
        return b.playCount - a.playCount || b.lastPlayed - a.lastPlayed;
      case 'lastPlayed':
        return b.lastPlayed - a.lastPlayed;
      case 'title':
        return a.track.title.localeCompare(b.track.title);
      case 'duration':
        return (a.track.durationSec ?? 0) - (b.track.durationSec ?? 0);
    }
  });

  return filtered.slice(0, Math.max(1, playlist.limit));
}

interface SmartLibraryState {
  playlists: SmartPlaylist[];
  stats: Record<string, PlayStatEntry>;
  recordPlay: (track: Track) => void;
  savePlaylist: (playlist: SmartPlaylist) => void;
  deletePlaylist: (id: string) => void;
  exportSnapshot: () => LibrarySnapshot;
  importSnapshot: (jsonText: string) => { ok: boolean; error?: string };
}

export const useSmartLibrary = create<SmartLibraryState>((set, get) => ({
  playlists: loadPlaylists(),
  stats: loadStats(),

  recordPlay(track) {
    if (!track.videoId) return;
    const prev = get().stats[track.videoId];
    const nextStats: Record<string, PlayStatEntry> = {
      ...get().stats,
      [track.videoId]: {
        track,
        playCount: (prev?.playCount ?? 0) + 1,
        lastPlayed: Date.now(),
      },
    };
    localStorage.setItem(STATS_KEY, JSON.stringify(nextStats));
    set({ stats: nextStats });
  },

  savePlaylist(playlist) {
    const existing = get().playlists.some((p) => p.id === playlist.id);
    const next = existing
      ? get().playlists.map((p) => (p.id === playlist.id ? playlist : p))
      : [...get().playlists, playlist];
    localStorage.setItem(SMART_KEY, JSON.stringify(next));
    set({ playlists: next });
  },

  deletePlaylist(id) {
    const next = get().playlists.filter((p) => p.id !== id);
    localStorage.setItem(SMART_KEY, JSON.stringify(next));
    set({ playlists: next });
  },

  exportSnapshot() {
    return {
      version: 1,
      exportedAt: new Date().toISOString(),
      smartPlaylists: get().playlists,
      playStats: get().stats,
      playerSettings: localStorage.getItem('bitchord:player'),
      contentFilter: localStorage.getItem('hemu:content-filter'),
    };
  },

  importSnapshot(jsonText) {
    try {
      const parsed = JSON.parse(jsonText) as Partial<LibrarySnapshot>;
      if (parsed.version !== 1 || !Array.isArray(parsed.smartPlaylists) || typeof parsed.playStats !== 'object') {
        return { ok: false, error: 'Invalid Hemu library snapshot format.' };
      }
      localStorage.setItem(SMART_KEY, JSON.stringify(parsed.smartPlaylists));
      localStorage.setItem(STATS_KEY, JSON.stringify(parsed.playStats));
      if (typeof parsed.playerSettings === 'string') localStorage.setItem('bitchord:player', parsed.playerSettings);
      if (typeof parsed.contentFilter === 'string') localStorage.setItem('hemu:content-filter', parsed.contentFilter);
      set({ playlists: parsed.smartPlaylists, stats: parsed.playStats });
      return { ok: true };
    } catch {
      return { ok: false, error: 'Could not parse JSON snapshot.' };
    }
  },
}));
