import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

let musicDir = '';

vi.mock('electron', () => ({
  app: {
    getPath: () => musicDir,
  },
}));

const { playbackFlush, playbackGet, playbackSaveNow, playbackSet } = await import('./playbackStore');

beforeEach(() => {
  musicDir = mkdtempSync(join(tmpdir(), 'bitchord-playback-'));
});

afterEach(() => {
  rmSync(musicDir, { recursive: true, force: true });
});

describe('playbackStore', () => {
  it('saves and flushes the last played track and timespan to config/playback.json', () => {
    playbackSet({
      accountId: 'anonymous',
      track: {
        videoId: 'dQw4w9WgXcQ',
        title: 'Never Gonna Give You Up',
        artists: [{ name: 'Rick Astley', id: 'UC123' }],
        album: { name: 'Whenever You Need Somebody', id: 'MPREb_1' },
        durationSec: 213,
        explicit: false,
        thumbnail: 'https://example.com/art.jpg',
        index: 1,
        plays: null,
      },
      positionSec: 74.5,
      durationSec: 213,
      source: { title: 'Test Album', type: 'album', id: 'MPREb_1' },
      lastYtVideoId: 'prevYt12345',
      savedAt: 1700000000000,
    });

    playbackFlush();

    const file = join(musicDir, 'BitChord', 'config', 'playback.json');
    const disk = JSON.parse(readFileSync(file, 'utf8'));
    expect(disk.track.videoId).toBe('dQw4w9WgXcQ');
    expect(disk.positionSec).toBe(74.5);
    expect(disk.lastYtVideoId).toBe('prevYt12345');
    expect(playbackGet()?.track.title).toBe('Never Gonna Give You Up');
    expect(playbackGet()?.lastYtVideoId).toBe('prevYt12345');
  });

  it('writes immediately on playbackSaveNow and ignores invalid payloads', () => {
    playbackSet({ invalid: true });
    playbackFlush();

    playbackSaveNow({
      accountId: '0:own',
      track: {
        videoId: 'abc12345678',
        title: 'Saved Now',
        artists: [],
        album: null,
        durationSec: 180,
        explicit: false,
        thumbnail: null,
        index: null,
        plays: null,
      },
      positionSec: 42,
      durationSec: 180,
      source: null,
      savedAt: 1700000001000,
    });

    const file = join(musicDir, 'BitChord', 'config', 'playback.json');
    const disk = JSON.parse(readFileSync(file, 'utf8'));
    expect(disk.accountId).toBe('0:own');
    expect(disk.positionSec).toBe(42);
  });
});
