import { isGap, isSectionHeader, line, wordsFromRuns, type LyricLine, type LyricWord, type TimedRun } from './model';

const MAX_UNBOUNDED_LINE_MS = 11_000;
const MIN_WORD_MS = 90;
const DEFAULT_LINE_MS = 3400;

const graphemeSegmenter =
  typeof Intl !== 'undefined' && typeof Intl.Segmenter === 'function'
    ? new Intl.Segmenter(undefined, { granularity: 'grapheme' })
    : null;

/** Splits a string into user-perceived Unicode grapheme clusters (safe for Bengali/Indic conjuncts & matras). */
export function splitGraphemes(text: string): string[] {
  if (!text) return [];
  if (graphemeSegmenter) {
    return Array.from(graphemeSegmenter.segment(text), (s) => s.segment);
  }
  return Array.from(text);
}

const CJK_OR_THAI = /[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af\u0e00-\u0e7f]/;
const INDIC_LETTER = /[\u0900-\u0d7f]/;
const LATIN_VOWEL = /[aeiouyAEIOUY]/;
const PUNCTUATION_PAUSE = /[,;—–\-:?!।…]/;

/**
 * Splits a single word into phonetic/orthographic syllable chunks without ever
 * breaking inside a Unicode grapheme cluster (critical for Bengali/Devanagari).
 */
export function splitWordIntoSyllables(word: string): string[] {
  const clusters = splitGraphemes(word);
  if (clusters.length <= 1) return clusters;

  // CJK / Thai: each grapheme is effectively a timed beat.
  if (CJK_OR_THAI.test(word)) {
    return clusters;
  }

  // Indic scripts (Bengali, Devanagari, etc.): each akshara/grapheme cluster
  // is already a CV/CCV syllable unit; merge trailing punctuation onto the previous unit.
  if (INDIC_LETTER.test(word)) {
    const out: string[] = [];
    for (const g of clusters) {
      if (out.length > 0 && /^[\p{P}\p{S}]$/u.test(g)) {
        out[out.length - 1] += g;
      } else {
        out.push(g);
      }
    }
    return out.length >= 2 ? out : [word];
  }

  // Latin / general alphabetic words: group consonant-onset + vowel-nucleus(+coda).
  const out: string[] = [];
  let current = '';
  let sawVowel = false;

  for (let i = 0; i < clusters.length; i++) {
    const ch = clusters[i]!;
    const isVowel = LATIN_VOWEL.test(ch);
    const nextIsVowel = i + 1 < clusters.length && LATIN_VOWEL.test(clusters[i + 1]!);

    if (sawVowel && !isVowel && nextIsVowel && current.length >= 2) {
      out.push(current);
      current = ch;
      sawVowel = false;
    } else {
      current += ch;
      if (isVowel) sawVowel = true;
    }
  }
  if (current) {
    if (out.length > 0 && !LATIN_VOWEL.test(current) && current.length <= 2) {
      out[out.length - 1] += current;
    } else {
      out.push(current);
    }
  }
  return out.length >= 2 ? out : [word];
}

function syllableWeight(syllable: string): number {
  const graphemes = splitGraphemes(syllable);
  let w = Math.max(1, graphemes.length * 0.45);
  if (PUNCTUATION_PAUSE.test(syllable)) w += 0.85;
  return w;
}

function nearestOnset(targetMs: number, onsets: readonly number[], minMs: number, maxMs: number): number | null {
  let best: number | null = null;
  let bestDist = 180;
  for (const onset of onsets) {
    if (onset < minMs || onset > maxMs) continue;
    const d = Math.abs(onset - targetMs);
    if (d < bestDist) {
      bestDist = d;
      best = onset;
    }
  }
  return best;
}

/**
 * Synthesizes word-by-word and syllable-by-syllable timings across [startMs, endMs]
 * for a line of text, optionally snapping word starts to detected vocal onsets.
 */
export function synthesizeWordsForLine(
  text: string,
  startMs: number,
  endMs: number,
  vocalOnsetsMs?: readonly number[],
): LyricWord[] {
  const trimmed = text.trim();
  if (!trimmed) return [];

  const totalMs = Math.max(MIN_WORD_MS, endMs - startMs);
  const rawTokens = trimmed.match(/\S+\s*/g) ?? [trimmed];
  const runs: TimedRun[] = [];

  // Expand each word into syllable runs so wordsFromRuns() produces both
  // LyricWord[] and normalized LyricSyllable[] segments.
  const expanded: { raw: string; weight: number; isWordStart: boolean }[] = [];
  for (const token of rawTokens) {
    const trailingSpace = token.match(/\s+$/)?.[0] ?? '';
    const word = token.slice(0, token.length - trailingSpace.length);
    const syllables = splitWordIntoSyllables(word);
    syllables.forEach((syl, idx) => {
      const isLast = idx === syllables.length - 1;
      expanded.push({
        raw: isLast ? `${syl}${trailingSpace}` : syl,
        weight: syllableWeight(syl),
        isWordStart: idx === 0,
      });
    });
  }

  const totalWeight = expanded.reduce((sum, item) => sum + item.weight, 0) || 1;
  const localOnsets = vocalOnsetsMs?.length
    ? vocalOnsetsMs.filter((ms) => ms > startMs + 40 && ms < endMs - 40)
    : [];

  let cursor = startMs;
  for (let i = 0; i < expanded.length; i++) {
    const item = expanded[i]!;
    const sliceMs =
      i === expanded.length - 1
        ? Math.max(1, endMs - cursor)
        : Math.max(1, Math.round((item.weight / totalWeight) * totalMs));
    let segEnd = i === expanded.length - 1 ? Math.max(cursor + 1, endMs) : Math.min(endMs, cursor + sliceMs);
    if (i < expanded.length - 1 && expanded[i + 1]!.isWordStart && localOnsets.length > 0) {
      const snapped = nearestOnset(segEnd, localOnsets, cursor + 60, endMs - 60);
      if (snapped !== null) segEnd = snapped;
    }
    runs.push({ startMs: Math.round(cursor), endMs: Math.round(segEnd), raw: item.raw });
    cursor = segEnd;
  }

  return wordsFromRuns(runs, true);
}

function nextSungStart(lines: readonly LyricLine[], fromIndex: number): number | null {
  for (let i = fromIndex + 1; i < lines.length; i++) {
    const candidate = lines[i]!;
    if (!isGap(candidate) && candidate.timeMs > lines[fromIndex]!.timeMs) {
      return candidate.timeMs;
    }
  }
  return null;
}

function estimatedMaxLineMs(text: string): number {
  const graphemes = splitGraphemes(text.trim()).length;
  const pause = PUNCTUATION_PAUSE.test(text) ? 450 : 0;
  return Math.min(MAX_UNBOUNDED_LINE_MS, Math.max(1800, graphemes * 175 + pause));
}

/**
 * Upgrades line-synced lyrics (where `timeMs > 0` but `words.length === 0`)
 * into word-by-word & syllable-by-syllable timed lines.
 */
export function synthesizeWordsForLines(
  lines: readonly LyricLine[],
  trackDurationMs = 0,
  vocalOnsetsMs?: readonly number[],
): LyricLine[] {
  return lines.map((l, idx) => {
    if (isGap(l) || !l.text.trim()) return l;

    const background = l.background
      ? {
          ...l.background,
          words:
            l.background.words.length > 0
              ? l.background.words
              : synthesizeWordsForLine(
                  l.background.text,
                  l.background.timeMs,
                  l.background.sungUntilMs ?? l.background.timeMs + 2200,
                  vocalOnsetsMs,
                ),
        }
      : null;

    if (l.words.length > 0) {
      return background !== l.background ? { ...l, background } : l;
    }

    const nextStart = nextSungStart(lines, idx);
    const maxSpan = estimatedMaxLineMs(l.text);
    const fallbackEnd =
      trackDurationMs > l.timeMs + 400
        ? Math.min(trackDurationMs - 200, l.timeMs + maxSpan)
        : l.timeMs + Math.min(DEFAULT_LINE_MS, maxSpan);
    const rawEnd =
      l.sungUntilMs !== null && l.sungUntilMs > l.timeMs
        ? l.sungUntilMs
        : nextStart !== null
          ? Math.min(nextStart - 60, l.timeMs + maxSpan)
          : fallbackEnd;
    const end = Math.max(l.timeMs + 250, rawEnd);

    return {
      ...l,
      sungUntilMs: l.sungUntilMs ?? end,
      words: synthesizeWordsForLine(l.text, l.timeMs, end, vocalOnsetsMs),
      background,
    };
  });
}

export interface VoicedRegion {
  startMs: number;
  endMs: number;
}

export interface VocalBounds {
  firstVocalMs?: number;
  lastVocalMs?: number;
  voicedRegions?: VoicedRegion[];
  vocalOnsetsMs?: number[];
}

function entryWeight(l: LyricLine): number {
  if (isGap(l)) return 2.2;
  if (isSectionHeader(l.text)) return 0.6;
  const graphemes = splitGraphemes(l.text.trim()).length;
  return Math.max(4, graphemes * 0.35 + (PUNCTUATION_PAUSE.test(l.text) ? 1.2 : 0));
}

function alignWithinWindow(
  entries: readonly LyricLine[],
  startMs: number,
  endMs: number,
): LyricLine[] {
  const spanMs = Math.max(entries.length * 400, endMs - startMs);
  const weights = entries.map(entryWeight);
  const totalWeight = weights.reduce((a, b) => a + b, 0) || 1;
  let cursor = startMs;
  const out: LyricLine[] = [];
  for (let i = 0; i < entries.length; i++) {
    const orig = entries[i]!;
    const sliceMs = Math.round((weights[i]! / totalWeight) * spanMs);
    const lineStart = Math.round(cursor);
    const lineEnd = Math.round(cursor + Math.max(350, sliceMs));
    cursor += sliceMs;
    if (isGap(orig)) {
      out.push(line(lineStart, ''));
    } else if (isSectionHeader(orig.text)) {
      out.push(line(lineStart, orig.text, { sungUntilMs: lineEnd }));
    } else {
      out.push(
        line(lineStart, orig.text, {
          sungUntilMs: Math.max(lineStart + 300, lineEnd - 80),
          background: orig.background,
          alignment: orig.alignment,
        }),
      );
    }
  }
  return out;
}

/**
 * Aligns unsynced plain-text lyrics (`!synced`) to detected voiced regions
 * (skipping instrumental solos/interludes) or vocal activity bounds, then
 * synthesizes onset-snapped word/syllable timings.
 */
export function alignPlainLyrics(
  lines: readonly LyricLine[],
  trackDurationMs: number,
  vocalBounds?: VocalBounds | null,
): LyricLine[] {
  const usable = lines.filter((l) => l.text.trim().length > 0 || isGap(l));
  if (!usable.length) return [];

  const sungLines = usable.filter((l) => l.text.trim().length > 0 && !isSectionHeader(l.text));
  if (!sungLines.length) return [...usable];

  const estDuration = trackDurationMs > 10_000 ? trackDurationMs : sungLines.length * DEFAULT_LINE_MS + 6000;
  const regions = vocalBounds?.voicedRegions?.filter((r) => r.endMs > r.startMs + 300) ?? [];

  if (regions.length >= 2) {
    // Split into stanzas on gap lines and map stanzas proportionally onto voiced regions,
    // automatically skipping instrumental interludes between regions.
    const stanzas: LyricLine[][] = [];
    let current: LyricLine[] = [];
    for (const entry of usable) {
      if (isGap(entry)) {
        if (current.length) stanzas.push(current);
        current = [];
      } else {
        current.push(entry);
      }
    }
    if (current.length) stanzas.push(current);

    if (stanzas.length >= 2) {
      const totalStanzaWeight = stanzas.reduce((s, st) => s + st.reduce((a, b) => a + entryWeight(b), 0), 0) || 1;
      const totalRegionMs = regions.reduce((s, r) => s + (r.endMs - r.startMs), 0) || 1;
      const timed: LyricLine[] = [];
      let regIdx = 0;
      let regCursor = regions[0]!.startMs;

      for (let s = 0; s < stanzas.length; s++) {
        const st = stanzas[s]!;
        const stWeight = st.reduce((a, b) => a + entryWeight(b), 0);
        let neededMs = Math.max(st.length * 600, Math.round((stWeight / totalStanzaWeight) * totalRegionMs));

        // Advance to next voiced region if remaining time in current region is too small.
        while (regIdx < regions.length - 1 && regions[regIdx]!.endMs - regCursor < Math.min(neededMs * 0.45, 900)) {
          regIdx++;
          regCursor = regions[regIdx]!.startMs;
        }
        const reg = regions[regIdx]!;
        const avail = Math.max(st.length * 400, reg.endMs - regCursor);
        const alloc = s === stanzas.length - 1 ? avail : Math.min(avail, neededMs);
        const stEnd = Math.min(reg.endMs, regCursor + alloc);
        timed.push(...alignWithinWindow(st, regCursor, stEnd));
        if (s < stanzas.length - 1) timed.push(line(Math.round(stEnd), ''));
        regCursor = stEnd + 80;
      }

      return synthesizeWordsForLines(timed, estDuration, vocalBounds?.vocalOnsetsMs);
    }
  }

  const startWindowMs =
    vocalBounds?.firstVocalMs !== undefined
      ? Math.max(0, Math.min(estDuration * 0.4, vocalBounds.firstVocalMs))
      : Math.round(estDuration * 0.045);
  const endWindowMs =
    vocalBounds?.lastVocalMs !== undefined
      ? Math.max(startWindowMs + 4000, Math.min(estDuration - 300, vocalBounds.lastVocalMs))
      : Math.round(estDuration * 0.94);

  const spanMs = Math.max(sungLines.length * 900, endWindowMs - startWindowMs);
  const timed = alignWithinWindow(usable, startWindowMs, startWindowMs + spanMs);

  return synthesizeWordsForLines(timed, estDuration, vocalBounds?.vocalOnsetsMs);
}

function shiftWord(w: LyricWord, offsetMs: number): LyricWord {
  const startMs = Math.max(0, w.startMs + offsetMs);
  const endMs = Math.max(startMs, w.endMs + offsetMs);
  return {
    ...w,
    startMs,
    endMs,
    syllables: w.syllables.map((s) => {
      const ss = Math.max(0, s.startMs + offsetMs);
      return { ...s, startMs: ss, endMs: Math.max(ss, s.endMs + offsetMs) };
    }),
  };
}

/** Shifts all line, word, syllable, and background timestamps by [offsetMs]. */
export function applyOffsetToLines(lines: readonly LyricLine[], offsetMs: number): LyricLine[] {
  if (!offsetMs) return [...lines];
  return lines.map((l) => {
    const timeMs = Math.max(0, l.timeMs + offsetMs);
    const sungUntilMs = l.sungUntilMs !== null ? Math.max(timeMs, l.sungUntilMs + offsetMs) : null;
    const words = l.words.map((w) => shiftWord(w, offsetMs));
    const background = l.background ? applyOffsetToLines([l.background], offsetMs)[0]! : null;
    return { ...l, timeMs, sungUntilMs, words, background };
  });
}
