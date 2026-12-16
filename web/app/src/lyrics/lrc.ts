import { isGap, type LyricLine } from './model';

function stamp(ms: number): string {
  const safe = Math.max(0, Math.round(ms));
  const minutes = Math.floor(safe / 60_000);
  const seconds = Math.floor((safe % 60_000) / 1000);
  const centis = Math.floor((safe % 1000) / 10);
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}.${String(centis).padStart(2, '0')}`;
}

/** Serializes lyric lines into standard (or enhanced A2 word-timed) `.lrc` text. */
export function writeLrc(lines: LyricLine[]): string {
  const sung = lines.filter((l) => !isGap(l) && l.text.trim().length > 0);
  const timed = sung.some((l) => l.timeMs > 0 || l.words.length > 0);
  if (!timed) return sung.map((l) => l.text.trim()).join('\n');

  return sung
    .map((l) => {
      if (l.words.length > 0) {
        const body = l.words.map((w) => `<${stamp(w.startMs)}>${w.text}`).join(' ');
        const bg = l.background?.words.length
          ? ` (${l.background.words.map((w) => `<${stamp(w.startMs)}>${w.text}`).join(' ')})`
          : l.background?.text
            ? ` (${l.background.text})`
            : '';
        return `[${stamp(l.timeMs)}]${body}${bg}`;
      }
      const text = l.background ? `${l.text} (${l.background.text})` : l.text;
      return `[${stamp(l.timeMs)}]${text}`;
    })
    .join('\n');
}
