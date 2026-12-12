import { endMs, isGap, line, type LyricLine } from './model';

export interface TranslationLanguage {
  code: string;
  label: string;
}

export const TRANSLATION_LANGUAGES: readonly TranslationLanguage[] = [
  { code: 'en', label: 'English' },
  { code: 'hi', label: 'Hindi' },
  { code: 'bn', label: 'Bengali' },
  { code: 'es', label: 'Spanish' },
  { code: 'fr', label: 'French' },
  { code: 'de', label: 'German' },
  { code: 'ja', label: 'Japanese' },
  { code: 'ko', label: 'Korean' },
  { code: 'zh-CN', label: 'Chinese (Simplified)' },
  { code: 'pt', label: 'Portuguese' },
  { code: 'ar', label: 'Arabic' },
  { code: 'ru', label: 'Russian' },
];

const MAX_CACHE_ENTRIES = 60;
const cache = new Map<string, string[]>();

function cacheKey(targetLang: string, texts: readonly string[]): string {
  return `${targetLang}\u0000${texts.join('\u0001')}`;
}

function setCached(key: string, value: string[]) {
  if (cache.size >= MAX_CACHE_ENTRIES) {
    const oldest = cache.keys().next().value;
    if (oldest !== undefined) cache.delete(oldest);
  }
  cache.set(key, value);
}

/**
 * Extracts translated text from Google Translate's `client=gtx` JSON payload:
 * `[[[translatedSegment, originalSegment, ...], ...], ...]`
 */
export function parseGoogleTranslateResponse(payload: unknown): string {
  if (!Array.isArray(payload) || !Array.isArray(payload[0])) return '';
  let out = '';
  for (const seg of payload[0]) {
    if (Array.isArray(seg) && typeof seg[0] === 'string') {
      out += seg[0];
    }
  }
  return out;
}

async function translateBatch(texts: readonly string[], targetLang: string, signal?: AbortSignal): Promise<string[]> {
  if (texts.length === 0) return [];
  const joined = texts.join('\n');
  const url = `https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${encodeURIComponent(
    targetLang,
  )}&dt=t&q=${encodeURIComponent(joined)}`;
  const res = await fetch(url, { signal });
  if (!res.ok) {
    throw new Error(`Translation request failed (${res.status})`);
  }
  const data: unknown = await res.json();
  const translatedJoined = parseGoogleTranslateResponse(data);
  const split = translatedJoined.split('\n');
  return texts.map((orig, i) => (split[i] ?? orig).trim());
}

/**
 * Translates all non-gap lyric lines into `targetLang` using batched requests and an in-memory LRU cache.
 * Returns an array aligned 1:1 with `lines` (empty string for gaps).
 */
export async function translateLines(
  lines: readonly LyricLine[],
  targetLang: string,
  signal?: AbortSignal,
): Promise<string[]> {
  const nonEmptyIndices: number[] = [];
  const texts: string[] = [];
  for (let i = 0; i < lines.length; i++) {
    const l = lines[i]!;
    if (!isGap(l) && l.text.trim()) {
      nonEmptyIndices.push(i);
      texts.push(l.text.replace(/\s*\n\s*/g, ' ').trim());
    }
  }
  const result = new Array<string>(lines.length).fill('');
  if (texts.length === 0) return result;

  const key = cacheKey(targetLang, texts);
  const hit = cache.get(key);
  if (hit) {
    cache.delete(key);
    cache.set(key, hit);
    nonEmptyIndices.forEach((idx, i) => {
      result[idx] = hit[i] ?? '';
    });
    return result;
  }

  // Chunk by ~1200 chars so GET URLs stay well within limits.
  const translatedAll: string[] = [];
  let batch: string[] = [];
  let charCount = 0;
  for (const t of texts) {
    if (batch.length > 0 && (charCount + t.length > 1200 || batch.length >= 25)) {
      const part = await translateBatch(batch, targetLang, signal);
      translatedAll.push(...part);
      batch = [];
      charCount = 0;
    }
    batch.push(t);
    charCount += t.length + 1;
  }
  if (batch.length > 0) {
    const part = await translateBatch(batch, targetLang, signal);
    translatedAll.push(...part);
  }

  setCached(key, translatedAll);
  nonEmptyIndices.forEach((idx, i) => {
    result[idx] = translatedAll[i] ?? '';
  });
  return result;
}

/**
 * Merges translated strings into lyric lines.
 * In `bilingual` mode, preserves original lead text + word sync and places translation in `background`
 * so `am-lyrics` renders it directly below the active line.
 */
export function mergeTranslatedLines(
  lines: readonly LyricLine[],
  translations: readonly string[],
  mode: 'bilingual' | 'replace' = 'bilingual',
): LyricLine[] {
  return lines.map((l, i) => {
    const tr = translations[i]?.trim();
    if (!tr || isGap(l)) return l;
    if (tr.toLowerCase() === l.text.trim().toLowerCase()) return l;
    if (mode === 'replace') {
      return {
        ...l,
        text: tr,
        words: [],
      };
    }
    const lineEnd = l.sungUntilMs ?? endMs(l);
    if (!l.background) {
      return {
        ...l,
        background: line(l.timeMs, tr, { sungUntilMs: lineEnd > l.timeMs ? lineEnd : null }),
      };
    }
    return {
      ...l,
      background: {
        ...l.background,
        text: `${l.background.text} · ${tr}`,
        words: [],
      },
    };
  });
}
