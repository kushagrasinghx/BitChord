import { describe, expect, it } from 'vitest';
import { buildBackupPayload, collectLocalSettings, parseBackupPayload } from './backup';

describe('JSON backup & restore', () => {
  it('collects only bitchord:* keys from storage', () => {
    const map = new Map<string, string>([
      ['bitchord:player', '{"volume":0.8}'],
      ['bitchord:lyrics', '{"translationLang":"hi"}'],
      ['other:key', 'ignore-me'],
    ]);
    const keys = [...map.keys()];
    const mockStorage = {
      length: keys.length,
      key: (i: number) => keys[i] ?? null,
      getItem: (k: string) => map.get(k) ?? null,
    };
    expect(collectLocalSettings(mockStorage)).toEqual({
      'bitchord:player': '{"volume":0.8}',
      'bitchord:lyrics': '{"translationLang":"hi"}',
    });
  });

  it('builds and parses a versioned backup payload', () => {
    const payload = buildBackupPayload(
      { 'bitchord:player': '{"volume":0.5}' },
      [
        {
          videoId: 'abc123',
          title: 'Song A',
          artist: 'Artist A',
          album: null,
          artworkUrl: null,
          listenedSec: 120,
          startedAt: 1700000000000,
          hour: 14,
        },
      ],
      new Date('2026-12-11T10:00:00.000Z'),
    );
    const parsed = parseBackupPayload(JSON.stringify(payload));
    expect(parsed.version).toBe(1);
    expect(parsed.app).toBe('BitChord');
    expect(parsed.settings['bitchord:player']).toBe('{"volume":0.5}');
    expect(parsed.statsEvents).toHaveLength(1);
    expect(parsed.statsEvents[0]?.videoId).toBe('abc123');
  });

  it('rejects invalid or foreign JSON payloads', () => {
    expect(() => parseBackupPayload('not-json')).toThrow();
    expect(() => parseBackupPayload(JSON.stringify({ version: 2, app: 'Other' }))).toThrow();
  });
});
