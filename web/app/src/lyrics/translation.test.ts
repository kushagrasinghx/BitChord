import { describe, expect, it } from 'vitest';
import { line } from './model';
import { mergeTranslatedLines, parseGoogleTranslateResponse } from './translation';

describe('lyrics translation', () => {
  it('parses Google Translate gtx response segments', () => {
    const payload = [
      [
        ['Hello world\n', 'Hola mundo\n', null, null, 1],
        ['How are you', 'Como estas', null, null, 1],
      ],
      null,
      'es',
    ];
    expect(parseGoogleTranslateResponse(payload)).toBe('Hello world\nHow are you');
    expect(parseGoogleTranslateResponse(null)).toBe('');
  });

  it('merges translations in bilingual mode while preserving word timing', () => {
    const original = [
      line(1000, 'Hola mundo', {
        sungUntilMs: 3000,
        words: [{ startMs: 1000, endMs: 1800, text: 'Hola', syllables: [] }],
      }),
      line(3500, ''),
      line(5000, 'Same text'),
    ];
    const merged = mergeTranslatedLines(original, ['Hello world', '', 'same text'], 'bilingual');
    expect(merged[0]?.text).toBe('Hola mundo');
    expect(merged[0]?.words).toHaveLength(1);
    expect(merged[0]?.background?.text).toBe('Hello world');
    expect(merged[1]?.text).toBe('');
    expect(merged[2]?.background).toBeNull();
  });

  it('replaces text when mode is replace', () => {
    const original = [line(1000, 'Bonjour')];
    const merged = mergeTranslatedLines(original, ['Hello'], 'replace');
    expect(merged[0]?.text).toBe('Hello');
    expect(merged[0]?.words).toEqual([]);
  });
});
