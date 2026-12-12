import { create } from 'zustand';

const STORAGE_KEY = 'bitchord:content-prefs';

export interface ContentPrefs {
  showDailyMixes: boolean;
  showRecentlyPlayed: boolean;
  hideQuickPicks: boolean;
  hideCharts: boolean;
  hidePodcasts: boolean;
  hiddenShelfKeywords: string[];
}

const DEFAULT_PREFS: ContentPrefs = {
  showDailyMixes: true,
  showRecentlyPlayed: true,
  hideQuickPicks: false,
  hideCharts: false,
  hidePodcasts: false,
  hiddenShelfKeywords: [],
};

function loadPrefs(): ContentPrefs {
  if (typeof localStorage === 'undefined') return DEFAULT_PREFS;
  try {
    const parsed = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}') as Partial<ContentPrefs>;
    return {
      ...DEFAULT_PREFS,
      ...parsed,
      hiddenShelfKeywords: Array.isArray(parsed.hiddenShelfKeywords)
        ? parsed.hiddenShelfKeywords.filter((x): x is string => typeof x === 'string' && x.trim().length > 0)
        : [],
    };
  } catch {
    return DEFAULT_PREFS;
  }
}

function savePrefs(prefs: ContentPrefs): void {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(prefs));
  } catch {
    // Ignore storage quota errors.
  }
}

export function shouldShowHomeShelf(title: string, prefs: ContentPrefs): boolean {
  const normalized = title.trim().toLowerCase();
  if (!normalized) return true;
  if (prefs.hideQuickPicks && normalized.includes('quick picks')) return false;
  if (prefs.hideCharts && (normalized.includes('chart') || normalized.includes('top 100'))) return false;
  if (prefs.hidePodcasts && (normalized.includes('podcast') || normalized.includes('episode'))) return false;
  for (const kw of prefs.hiddenShelfKeywords) {
    const clean = kw.trim().toLowerCase();
    if (clean && normalized.includes(clean)) return false;
  }
  return true;
}

interface ContentPrefsState extends ContentPrefs {
  setShowDailyMixes: (on: boolean) => void;
  setShowRecentlyPlayed: (on: boolean) => void;
  setHideQuickPicks: (on: boolean) => void;
  setHideCharts: (on: boolean) => void;
  setHidePodcasts: (on: boolean) => void;
  setHiddenShelfKeywords: (keywords: string[]) => void;
}

export const useContentPrefs = create<ContentPrefsState>()((set, get) => {
  const update = (patch: Partial<ContentPrefs>) => {
    set(patch);
    const s = get();
    savePrefs({
      showDailyMixes: s.showDailyMixes,
      showRecentlyPlayed: s.showRecentlyPlayed,
      hideQuickPicks: s.hideQuickPicks,
      hideCharts: s.hideCharts,
      hidePodcasts: s.hidePodcasts,
      hiddenShelfKeywords: s.hiddenShelfKeywords,
    });
  };
  return {
    ...loadPrefs(),
    setShowDailyMixes: (showDailyMixes) => update({ showDailyMixes }),
    setShowRecentlyPlayed: (showRecentlyPlayed) => update({ showRecentlyPlayed }),
    setHideQuickPicks: (hideQuickPicks) => update({ hideQuickPicks }),
    setHideCharts: (hideCharts) => update({ hideCharts }),
    setHidePodcasts: (hidePodcasts) => update({ hidePodcasts }),
    setHiddenShelfKeywords: (hiddenShelfKeywords) =>
      update({
        hiddenShelfKeywords: hiddenShelfKeywords.map((k) => k.trim()).filter(Boolean),
      }),
  };
});
