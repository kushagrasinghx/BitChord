import { create } from 'zustand';
import { isGap, withBackgroundVocals, type LyricLine } from './model';
import { parseEnhancedLrc, parseLrc, plainLines } from './parse';
import { alignPlainLyrics, synthesizeWordsForLines } from './syncSynthesis';

export interface TappedLine {
  timeMs: number;
  text: string;
}

export interface CustomLyricsEntry {
  at: number;
  lines: LyricLine[];
  synced: boolean;
  wordSynced: boolean;
}

interface SavedOverrides {
  offsets: Record<string, number>;
  tapped: Record<string, { at: number; lines: TappedLine[] }>;
  custom: Record<string, CustomLyricsEntry>;
}

interface LyricsOverridesState extends SavedOverrides {
  nudgeOffset: (videoId: string, deltaMs: number) => void;
  setOffset: (videoId: string, offsetMs: number) => void;
  saveTappedLines: (videoId: string, lines: TappedLine[]) => void;
  saveCustomLyrics: (videoId: string, rawText: string, durationMs: number) => boolean;
  clearCustomLyrics: (videoId: string) => void;
  clearOverride: (videoId: string) => void;
}

const KEY = 'bitchord:lyrics-overrides';
const MAX_TAPPED = 80;
const MAX_OFFSET_MS = 5000;

function load(): SavedOverrides {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? '{}') as Partial<SavedOverrides>;
    return {
      offsets: raw.offsets && typeof raw.offsets === 'object' ? raw.offsets : {},
      tapped: raw.tapped && typeof raw.tapped === 'object' ? raw.tapped : {},
      custom: raw.custom && typeof raw.custom === 'object' ? raw.custom : {},
    };
  } catch {
    return { offsets: {}, tapped: {}, custom: {} };
  }
}

function persist(state: SavedOverrides) {
  try {
    localStorage.setItem(KEY, JSON.stringify({ offsets: state.offsets, tapped: state.tapped, custom: state.custom }));
  } catch {
    // Ignore storage quota errors in private browsing.
  }
}

export const useLyricsOverrides = create<LyricsOverridesState>()((set, get) => ({
  ...load(),

  nudgeOffset: (videoId, deltaMs) => {
    if (!videoId) return;
    const cur = get().offsets[videoId] ?? 0;
    const nextVal = Math.max(-MAX_OFFSET_MS, Math.min(MAX_OFFSET_MS, cur + deltaMs));
    const offsets = { ...get().offsets };
    if (nextVal === 0) delete offsets[videoId];
    else offsets[videoId] = nextVal;
    const next = { offsets, tapped: get().tapped, custom: get().custom };
    set(next);
    persist(next);
  },

  setOffset: (videoId, offsetMs) => {
    if (!videoId) return;
    const clamped = Math.max(-MAX_OFFSET_MS, Math.min(MAX_OFFSET_MS, Math.round(offsetMs)));
    const offsets = { ...get().offsets };
    if (clamped === 0) delete offsets[videoId];
    else offsets[videoId] = clamped;
    const next = { offsets, tapped: get().tapped, custom: get().custom };
    set(next);
    persist(next);
  },

  saveTappedLines: (videoId, lines) => {
    if (!videoId || !lines.length) return;
    const tapped = { ...get().tapped, [videoId]: { at: Date.now(), lines } };
    const keys = Object.keys(tapped);
    if (keys.length > MAX_TAPPED) {
      keys
        .sort((a, b) => tapped[a]!.at - tapped[b]!.at)
        .slice(0, keys.length - MAX_TAPPED)
        .forEach((k) => delete tapped[k]);
    }
    const next = { offsets: get().offsets, tapped, custom: get().custom };
    set(next);
    persist(next);
  },

  saveCustomLyrics: (videoId, rawText, durationMs) => {
    if (!videoId || !rawText.trim()) return false;
    let parsed = parseEnhancedLrc(rawText);
    if (!parsed.length) parsed = parseLrc(rawText);
    if (!parsed.length) parsed = plainLines(rawText);
    if (!parsed.length) return false;

    let lines = withBackgroundVocals(parsed);
    const hasTiming = lines.some((l) => l.timeMs > 0 || l.words.length > 0);
    if (hasTiming) {
      if (!lines.some((l) => l.words.length > 0)) {
        lines = synthesizeWordsForLines(lines, durationMs);
      }
    } else {
      lines = alignPlainLyrics(lines, durationMs);
    }

    const synced = lines.some((l) => l.timeMs > 0 || l.words.length > 0);
    const wordSynced = lines.some((l) => l.words.length > 0);
    const custom = { ...get().custom, [videoId]: { at: Date.now(), lines, synced, wordSynced } };
    const keys = Object.keys(custom);
    if (keys.length > MAX_TAPPED) {
      keys
        .sort((a, b) => custom[a]!.at - custom[b]!.at)
        .slice(0, keys.length - MAX_TAPPED)
        .forEach((k) => delete custom[k]);
    }
    const next = { offsets: get().offsets, tapped: get().tapped, custom };
    set(next);
    persist(next);
    return true;
  },

  clearCustomLyrics: (videoId) => {
    if (!videoId) return;
    const custom = { ...get().custom };
    delete custom[videoId];
    const next = { offsets: get().offsets, tapped: get().tapped, custom };
    set(next);
    persist(next);
  },

  clearOverride: (videoId) => {
    if (!videoId) return;
    const offsets = { ...get().offsets };
    const tapped = { ...get().tapped };
    const custom = { ...get().custom };
    delete offsets[videoId];
    delete tapped[videoId];
    delete custom[videoId];
    const next = { offsets, tapped, custom };
    set(next);
    persist(next);
  },
}));

function fmtLrcStamp(ms: number): string {
  const clamped = Math.max(0, Math.round(ms));
  const min = Math.floor(clamped / 60_000);
  const sec = Math.floor((clamped % 60_000) / 1000);
  const cs = Math.floor((clamped % 1000) / 10);
  return `${String(min).padStart(2, '0')}:${String(sec).padStart(2, '0')}.${String(cs).padStart(2, '0')}`;
}

/** Exports synced (or enhanced word-timed) lines as an LRC string. */
export function exportLrc(lines: readonly LyricLine[], meta?: { title?: string; artist?: string }): string {
  const out: string[] = [];
  if (meta?.title) out.push(`[ti:${meta.title}]`);
  if (meta?.artist) out.push(`[ar:${meta.artist}]`);
  for (const l of lines) {
    if (isGap(l) || !l.text.trim()) continue;
    const stamp = `[${fmtLrcStamp(l.timeMs)}]`;
    if (l.words.length > 0) {
      const body = l.words.map((w) => `<${fmtLrcStamp(w.startMs)}>${w.text}`).join(' ');
      out.push(`${stamp}${body}`);
    } else {
      out.push(`${stamp}${l.text}`);
    }
  }
  return out.join('\n');
}
