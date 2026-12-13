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
import { cleanFileName, deleteDownload, downloadExists, listDownloads, readDownloadCover, revealDownload, saveAnimatedArt, saveDownload, saveLyrics } from './downloads';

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

    const listed = await listDownloads();
    expect(listed.some((f) => f.stem === 'Track A' && f.ext === 'flac' && f.lyricsExt === 'ttml' && f.animatedArtExt === 'mp4')).toBe(true);

    expect(downloadExists(songPath)).toBe(true);
    expect(await deleteDownload(songPath)).toBe(true);
    expect(downloadExists(songPath)).toBe(false);
    expect(() => readFileSync(sidecarPath!, 'utf8')).toThrow();
    expect(() => readFileSync(motionPath!)).toThrow();
  });

  it('extracts embedded tags, duration, and cover artwork from downloaded FLAC files', async () => {
    const streamInfo = Buffer.alloc(34, 0);
    // 44100 Hz sample rate at bits 80..99, 8820000 total samples (200s) at bits 108..143
    streamInfo[10] = (44100 >> 12) & 0xff;
    streamInfo[11] = (44100 >> 4) & 0xff;
    streamInfo[12] = (44100 & 0x0f) << 4;
    streamInfo.writeUInt32BE(8820000, 14);

    const fields = ['TITLE=Starlight', 'ARTIST=Muse', 'ALBUM=Black Holes'].map((entry) => {
      const text = Buffer.from(entry, 'utf8');
      const item = Buffer.alloc(4 + text.byteLength);
      item.writeUInt32LE(text.byteLength, 0);
      text.copy(item, 4);
      return item;
    });
    const vendor = Buffer.from('BitChord', 'utf8');
    const vcHead = Buffer.alloc(8 + vendor.byteLength);
    vcHead.writeUInt32LE(vendor.byteLength, 0);
    vendor.copy(vcHead, 4);
    vcHead.writeUInt32LE(fields.length, 4 + vendor.byteLength);
    const vcPayload = Buffer.concat([vcHead, ...fields]);

    const mime = Buffer.from('image/jpeg', 'ascii');
    const coverBytes = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x01, 0x02]);
    const picPayload = Buffer.alloc(4 + 4 + mime.byteLength + 20 + 4 + coverBytes.byteLength);
    let p = 0;
    picPayload.writeUInt32BE(3, p); p += 4;
    picPayload.writeUInt32BE(mime.byteLength, p); p += 4;
    mime.copy(picPayload, p); p += mime.byteLength;
    p += 20;
    picPayload.writeUInt32BE(coverBytes.byteLength, p); p += 4;
    coverBytes.copy(picPayload, p);

    const blockHeader = (type: number, len: number, last: boolean) =>
      Buffer.from([(last ? 0x80 : 0) | type, (len >> 16) & 0xff, (len >> 8) & 0xff, len & 0xff]);
    const flacBytes = Buffer.concat([
      Buffer.from('fLaC', 'ascii'),
      blockHeader(0, streamInfo.byteLength, false),
      streamInfo,
      blockHeader(4, vcPayload.byteLength, false),
      vcPayload,
      blockHeader(6, picPayload.byteLength, true),
      picPayload,
      Buffer.from([0xff, 0xf8]),
    ]);

    await saveDownload('Muse - Starlight', 'flac', new Uint8Array(flacBytes));
    const listed = await listDownloads();
    const item = listed.find((f) => f.fileName === 'Muse - Starlight.flac')!;
    expect(item).toMatchObject({
      title: 'Starlight',
      artist: 'Muse',
      album: 'Black Holes',
      durationSec: 200,
      hasCover: true,
      coverUrl: 'bitchord-cover://track/Muse%20-%20Starlight.flac',
    });

    const cover = await readDownloadCover('Muse - Starlight.flac');
    expect(cover?.mime).toBe('image/jpeg');
    expect(Buffer.from(cover!.bytes)).toEqual(coverBytes);
    expect(await readDownloadCover('../outside.flac')).toBeNull();
  });
});
