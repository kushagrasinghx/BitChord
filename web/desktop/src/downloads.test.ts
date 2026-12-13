import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const mockShowItemInFolder = vi.fn();
const mockOpenPath = vi.fn().mockResolvedValue('');
let musicRoot = '';

vi.mock('electron', () => ({
  app: {
    getPath: (name: string) => (name === 'music' ? musicRoot : tmpdir()),
  },
  shell: {
    showItemInFolder: (...args: unknown[]) => mockShowItemInFolder(...args),
    openPath: (...args: unknown[]) => mockOpenPath(...args),
  },
}));

import { APP_SUBFOLDERS, ensureAppFolders } from './appPaths';
import { cleanFileName, deleteDownload, downloadExists, revealDownload, saveAnimatedArt, saveDownload, saveLyrics } from './downloads';

beforeEach(() => {
  musicRoot = mkdtempSync(join(tmpdir(), 'bitchord-dl-test-'));
  mockShowItemInFolder.mockClear();
  mockOpenPath.mockClear();
});

afterEach(() => {
  if (musicRoot) rmSync(musicRoot, { recursive: true, force: true });
});

describe('desktop downloads storage', () => {
  it('uses songs and lyrics subfolders under BitChord', () => {
    expect(APP_SUBFOLDERS).toContain('songs');
    expect(APP_SUBFOLDERS).toContain('lyrics');
    expect(APP_SUBFOLDERS).not.toContain('downloads');
    const root = ensureAppFolders();
    expect(root).toBe(join(musicRoot, 'BitChord'));
  });

  it('saves songs into BitChord/songs and numbers duplicate names', async () => {
    const first = await saveDownload('Artist - Title?', 'm4a', new Uint8Array([1, 2, 3]));
    const second = await saveDownload('Artist - Title?', 'm4a', new Uint8Array([4, 5, 6]));
    expect(first).toBe(join(musicRoot, 'BitChord', 'songs', 'Artist - Title-.m4a'));
    expect(second).toBe(join(musicRoot, 'BitChord', 'songs', 'Artist - Title- (2).m4a'));
    expect(cleanFileName('COM1')).toBe('Track');
  });

  it('saves TTML and LRC lyrics into BitChord/lyrics and reveals both folders', async () => {
    const lrcPath = await saveLyrics('Artist - Song', 'lrc', '[00:01.00]Hello');
    const ttmlPath = await saveLyrics('Artist - Two', 'ttml', '<tt><body><div><p>Hi</p></div></body></tt>');
    expect(lrcPath).toBe(join(musicRoot, 'BitChord', 'lyrics', 'Artist - Song.lrc'));
    expect(ttmlPath).toBe(join(musicRoot, 'BitChord', 'lyrics', 'Artist - Two.ttml'));
    expect(readFileSync(lrcPath!, 'utf8')).toBe('[00:01.00]Hello');

    expect(revealDownload(ttmlPath)).toBe(true);
    expect(mockShowItemInFolder).toHaveBeenCalledWith(ttmlPath);

    expect(revealDownload(null)).toBe(false);
    expect(mockOpenPath).toHaveBeenCalledWith(join(musicRoot, 'BitChord', 'songs'));

    const songPath = await saveDownload('Track A', 'flac', new Uint8Array([0x66, 0x4c, 0x61, 0x43]));
    const sidecarPath = await saveLyrics('Track A', 'ttml', '<tt/>');
    const motionPath = await saveAnimatedArt('Track A', 'mp4', new Uint8Array([0x00, 0x00, 0x00, 0x18]));
    expect(motionPath).toBe(join(musicRoot, 'BitChord', 'thumbnails', 'Track A.mp4'));
    expect(revealDownload(motionPath)).toBe(true);
    expect(downloadExists(songPath)).toBe(true);
    expect(await deleteDownload(songPath)).toBe(true);
    expect(downloadExists(songPath)).toBe(false);
    expect(() => readFileSync(sidecarPath!, 'utf8')).toThrow();
    expect(() => readFileSync(motionPath!)).toThrow();
  });
});
