import { create } from 'zustand';
import type { MusicItem, Track } from '@/data/music/types';

export interface ContentFilterSettings {
  hideExplicit: boolean;
  hideAiGenerated: boolean;
}

interface ContentFilterState extends ContentFilterSettings {
  setHideExplicit: (on: boolean) => void;
  setHideAiGenerated: (on: boolean) => void;
}

const STORAGE_KEY = 'hemu:content-filter';

function load(): ContentFilterSettings {
  try {
    const parsed = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<ContentFilterSettings>;
    return {
      hideExplicit: Boolean(parsed.hideExplicit),
      hideAiGenerated: Boolean(parsed.hideAiGenerated),
    };
  } catch {
    return { hideExplicit: false, hideAiGenerated: false };
  }
}

function save(s: ContentFilterSettings) {
  localStorage.setItem(STORAGE_KEY, JSON.stringify({ hideExplicit: s.hideExplicit, hideAiGenerated: s.hideAiGenerated }));
}

export const useContentFilter = create<ContentFilterState>((set, get) => ({
  ...load(),
  setHideExplicit(hideExplicit) {
    set({ hideExplicit });
    save(get());
  },
  setHideAiGenerated(hideAiGenerated) {
    set({ hideAiGenerated });
    save(get());
  },
}));

const AI_PATTERNS = [
  /\b(ai\s*cover|ai\s*generated|ai\s*music|ai\s*song|ai\s*version)\b/i,
  /[\[(]\s*ai\s*[\])]/i,
  /\b(suno\s*ai|udio\s*ai|made\s+with\s+(suno|udio))\b/i,
];

export function looksAiGenerated(text: string): boolean {
  return AI_PATTERNS.some((re) => re.test(text));
}

export function isTrackAllowed(track: Pick<Track, 'title' | 'artists' | 'explicit'>, filter: ContentFilterSettings): boolean {
  if (filter.hideExplicit && track.explicit) return false;
  if (filter.hideAiGenerated) {
    const combined = `${track.title} ${track.artists.map((a) => a.name).join(' ')}`;
    if (looksAiGenerated(combined)) return false;
  }
  return true;
}

export function isItemAllowed(item: Pick<MusicItem, 'title' | 'subtitle' | 'explicit'>, filter: ContentFilterSettings): boolean {
  if (filter.hideExplicit && item.explicit) return false;
  if (filter.hideAiGenerated) {
    if (looksAiGenerated(`${item.title} ${item.subtitle}`)) return false;
  }
  return true;
}
