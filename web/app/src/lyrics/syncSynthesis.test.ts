import { describe, expect, it } from 'vitest';
import { line } from './model';
import { exportLrc } from './localOverrides';
import { alignPlainLyrics, applyOffsetToLines, splitWordIntoSyllables, synthesizeWordsForLines } from './syncSynthesis';

describe('splitWordIntoSyllables', () => {
  it('splits English multi-syllable words cleanly', () => {
    expect(splitWordIntoSyllables('another')).toEqual(['anot', 'her']);
    expect(splitWordIntoSyllables('dimension')).toEqual(['di', 'men', 'sion']);
  });

  it('never breaks inside Bengali Unicode grapheme clusters', () => {
    const syllables = splitWordIntoSyllables('অভিমানে');
    expect(syllables.join('')).toBe('অভিমানে');
    expect(syllables.length).toBeGreaterThanOrEqual(3);
  });
});

describe('synthesizeWordsForLines', () => {
  it('synthesizes word and syllable timings for line-synced lyrics', () => {
    const input = [
      line(10_000, 'সারাদিন রঙিন, মলিন—তবু পিছুটান।'),
      line(14_000, 'একা বিছানায় চোখে জল, কেন বল?'),
    ];
    const upgraded = synthesizeWordsForLines(input, 180_000);
    expect(upgraded[0]!.words.length).toBeGreaterThanOrEqual(4);
    expect(upgraded[0]!.words[0]!.startMs).toBe(10_000);
    expect(upgraded[0]!.words.at(-1)!.endMs).toBeLessThanOrEqual(14_000);
    expect(upgraded[0]!.words.some((w) => w.syllables.length >= 2)).toBe(true);
  });
});

describe('alignPlainLyrics', () => {
  it('turns unsynced plain lines into timed word-synced lines across vocal bounds', () => {
    const plain = [
      line(0, 'অভিনয়, পরিচয়, মনে ভয়—আর কী?'),
      line(0, 'সারাদিন রঙিন, মলিন—তবু পিছুটান।'),
      line(0, ''),
      line(0, 'তুমি গেলে, তুমি গেলে।'),
    ];
    const aligned = alignPlainLyrics(plain, 200_000, { firstVocalMs: 12_000, lastVocalMs: 172_000 });
    expect(aligned[0]!.timeMs).toBe(12_000);
    expect(aligned[0]!.words.length).toBeGreaterThan(0);
    expect(aligned[1]!.timeMs).toBeGreaterThan(aligned[0]!.timeMs);
    expect(aligned[3]!.timeMs).toBeGreaterThan(aligned[1]!.timeMs);
    expect(aligned[3]!.words.at(-1)!.endMs).toBeLessThanOrEqual(172_000);
  });

  it('maps stanzas onto voiced regions while skipping instrumental interludes', () => {
    const plain = [
      line(0, 'First verse line one'),
      line(0, 'First verse line two'),
      line(0, ''),
      line(0, 'Second verse after solo'),
      line(0, 'Second verse closing line'),
    ];
    const aligned = alignPlainLyrics(plain, 120_000, {
      firstVocalMs: 10_000,
      lastVocalMs: 110_000,
      voicedRegions: [
        { startMs: 10_000, endMs: 35_000 },
        { startMs: 70_000, endMs: 110_000 },
      ],
      vocalOnsetsMs: [10_200, 22_000, 70_300, 88_000],
    });
    expect(aligned[0]!.timeMs).toBe(10_000);
    const secondVerse = aligned.find((l) => l.text === 'Second verse after solo')!;
    expect(secondVerse.timeMs).toBeGreaterThanOrEqual(70_000);
  });

  it('caps short line word sweep before long instrumental gaps', () => {
    const input = [
      line(10_000, 'Short line'),
      line(30_000, 'After long solo'),
    ];
    const upgraded = synthesizeWordsForLines(input, 60_000);
    expect(upgraded[0]!.words.at(-1)!.endMs).toBeLessThan(15_000);
  });
});

describe('applyOffsetToLines & exportLrc', () => {
  it('shifts timestamps and clamps at 0ms', () => {
    const synced = synthesizeWordsForLines([line(500, 'Hello world')], 60_000);
    const shifted = applyOffsetToLines(synced, -800);
    expect(shifted[0]!.timeMs).toBe(0);
    expect(shifted[0]!.words[0]!.startMs).toBe(0);
  });

  it('exports enhanced LRC with word timestamps', () => {
    const synced = synthesizeWordsForLines([line(12_340, 'Hello world')], 60_000);
    const lrc = exportLrc(synced, { title: 'Test', artist: 'Artist' });
    expect(lrc).toContain('[ti:Test]');
    expect(lrc).toContain('[00:12.34]<00:12.34>Hello');
  });
});
