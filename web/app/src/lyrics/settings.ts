import { create } from 'zustand';
import { LYRICS_SOURCES, orderedSources, type LyricsSourceId } from './sources';

/**
 * Which lyric providers are asked, and in what order (the desktop's lyric
 * settings). Kept in localStorage; a source added in a later build lands
 * where a fresh install would put it (sources.orderedSources).
 */
interface LyricsSettings {
  order: LyricsSourceId[];
  disabled: LyricsSourceId[];
  /** Keep looking past a line-timed answer for a word-timed one (LyricsRepository.prioritizeSyllableSync). */
  preferSyllables: boolean;
  /** Synthesize word/syllable and vocal-aligned timing when a provider only has line-synced or plain lyrics. */
  autoSyncTiming: boolean;
  /** Automatically re-rank lyric providers by hit rate, word-sync quality, and speed per region. */
  autoRerank: boolean;
  /** Target language code for lyrics translation (e.g. 'en', 'hi', 'es'). */
  translationLang: string;
  /** Automatically translate lyrics when a song loads. */
  autoTranslate: boolean;
  setEnabled: (id: LyricsSourceId, on: boolean) => void;
  move: (id: LyricsSourceId, by: -1 | 1) => void;
  setPreferSyllables: (on: boolean) => void;
  setAutoSyncTiming: (on: boolean) => void;
  setAutoRerank: (on: boolean) => void;
  setTranslationLang: (lang: string) => void;
  setAutoTranslate: (on: boolean) => void;
  reset: () => void;
}

const KEY = 'bitchord:lyrics';
type Saved = Pick<
  LyricsSettings,
  'order' | 'disabled' | 'preferSyllables' | 'autoSyncTiming' | 'autoRerank' | 'translationLang' | 'autoTranslate'
>;
const OFFERED = new Set<string>(LYRICS_SOURCES.map((s) => s.id));

const DEFAULTS: Saved = {
  order: LYRICS_SOURCES.map((s) => s.id),
  disabled: [],
  preferSyllables: true,
  autoSyncTiming: true,
  autoRerank: true,
  translationLang: 'en',
  autoTranslate: false,
};

function load(): Saved {
  try {
    if (typeof localStorage === 'undefined') return DEFAULTS;
    const saved = JSON.parse(localStorage.getItem(KEY) ?? '{}') as Partial<Saved>;
    return {
      ...DEFAULTS,
      ...saved,
      order: orderedSources(saved.order ?? DEFAULTS.order),
      disabled: (saved.disabled ?? DEFAULTS.disabled).filter((id): id is LyricsSourceId => OFFERED.has(id)),
    };
  } catch {
    return DEFAULTS;
  }
}

export const useLyricsSettings = create<LyricsSettings>()((set, get) => {
  const save = (change: Partial<Saved>) => {
    set(change);
    if (typeof localStorage !== 'undefined') {
      const { order, disabled, preferSyllables, autoSyncTiming, autoRerank, translationLang, autoTranslate } = get();
      localStorage.setItem(
        KEY,
        JSON.stringify({ order, disabled, preferSyllables, autoSyncTiming, autoRerank, translationLang, autoTranslate }),
      );
    }
  };
  return {
    ...load(),
    setEnabled: (id, on) => save({ disabled: on ? get().disabled.filter((d) => d !== id) : [...new Set([...get().disabled, id])] }),
    move: (id, by) => {
      const order = [...get().order];
      const at = order.indexOf(id);
      const to = at + by;
      if (at < 0 || to < 0 || to >= order.length) return;
      [order[at], order[to]] = [order[to]!, order[at]!];
      save({ order });
    },
    setPreferSyllables: (preferSyllables) => save({ preferSyllables }),
    setAutoSyncTiming: (autoSyncTiming) => save({ autoSyncTiming }),
    setAutoRerank: (autoRerank) => save({ autoRerank }),
    setTranslationLang: (translationLang) => save({ translationLang }),
    setAutoTranslate: (autoTranslate) => save({ autoTranslate }),
    reset: () => save(DEFAULTS),
  };
});

/** The sources that will be asked, in the order they're asked. */
export function enabledSources(): LyricsSourceId[] {
  const { order, disabled } = useLyricsSettings.getState();
  return order.filter((id) => !disabled.includes(id));
}
