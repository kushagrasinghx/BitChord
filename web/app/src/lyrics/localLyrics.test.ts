// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const mockReadLyrics = vi.fn();
const mockLrclib = vi.fn();

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    downloads: {
      readLyrics: (...args: unknown[]) => mockReadLyrics(...args),
    },
  },
}));

vi.mock('./providers', () => ({
  biniIdentify: vi.fn().mockResolvedValue(null),
  lrcRed: vi.fn().mockResolvedValue(null),
  bini: vi.fn().mockResolvedValue(null),
  betterLyrics: vi.fn().mockResolvedValue(null),
  betterLyricsPortato: vi.fn().mockResolvedValue(null),
  lyricsPlus: vi.fn().mockResolvedValue(null),
  unison: vi.fn().mockResolvedValue(null),
  youtubeCaptions: vi.fn().mockResolvedValue(null),
  youtubeMusicLyrics: vi.fn().mockResolvedValue(null),
  kugou: vi.fn().mockResolvedValue(null),
  lrclib: (...args: unknown[]) => mockLrclib(...args),
  genius: vi.fn().mockResolvedValue(null),
}));

import { useDownloads } from '@/playback/downloadedStore';
import { forgetLyrics, lookupLyrics } from './repository';
import { useLyricsSettings } from './settings';

beforeEach(() => {
  forgetLyrics();
  mockReadLyrics.mockReset();
  mockLrclib.mockReset();
  useDownloads.setState({ active: {}, activeMeta: {}, downloaded: {}, meta: {}, failed: {}, collections: {} });
  useLyricsSettings.setState({
    order: ['lrclib'],
    disabled: [],
    preferSyllables: true,
  });
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe('offline saved lyrics loading', () => {
  const track = {
    videoId: 'dl-vid-1',
    title: 'Offline Song',
    artist: 'Offline Artist',
    durationMs: 180_000,
    album: 'Offline Album',
  };

  it('loads saved .lrc sidecar from Local Storage when playing a downloaded track offline', async () => {
    useDownloads.setState({
      downloaded: { 'dl-vid-1': 'C:\\Music\\BitChord\\songs\\Offline Artist - Offline Song.m4a' },
    });
    mockReadLyrics.mockResolvedValue({
      ext: 'lrc',
      content: '[00:01.50]First saved line\n[00:05.00]Second saved line',
    });

    const result = await lookupLyrics(track);
    expect(mockReadLyrics).toHaveBeenCalledWith('C:\\Music\\BitChord\\songs\\Offline Artist - Offline Song.m4a');
    expect(mockLrclib).not.toHaveBeenCalled();
    expect(result).not.toBeNull();
    expect(result!.source).toBe('local');
    expect(result!.label).toBe('Local Storage');
    expect(result!.synced).toBe(true);
    expect(result!.lines.map((l) => l.text)).toEqual(['First saved line', 'Second saved line']);
  });

  it('preserves word-synced .ttml sidecar timing when saved offline', async () => {
    useDownloads.setState({
      downloaded: { 'dl-vid-1': 'C:\\Music\\BitChord\\songs\\Offline Artist - Offline Song.flac' },
    });
    const ttml =
      '<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Hello</span> <span begin="00:02.000" end="00:03.000">world</span></p></div></body></tt>';
    mockReadLyrics.mockResolvedValue({ ext: 'ttml', content: ttml });

    const result = await lookupLyrics(track);
    expect(mockLrclib).not.toHaveBeenCalled();
    expect(result?.source).toBe('local');
    expect(result?.label).toBe('Local Storage');
    expect(result?.rawFormat).toBe('ttml');
    expect(result?.wordSynced).toBe(true);
    expect(result?.lines[0]?.words.map((w) => w.text)).toEqual(['Hello', 'world']);
  });

  it('bypasses local sidecar when ignoreLocal is set (e.g. fetching online lyrics for download)', async () => {
    useDownloads.setState({
      downloaded: { 'dl-vid-1': 'C:\\Music\\BitChord\\songs\\Offline Artist - Offline Song.m4a' },
    });
    mockReadLyrics.mockResolvedValue({ ext: 'lrc', content: '[00:01.00]Old local' });
    mockLrclib.mockResolvedValue({
      ttml: null,
      lrc: '[00:02.00]Fresh online',
      lines: [{ timeMs: 2000, text: 'Fresh online', words: [], alignment: 'start', background: null, sungUntilMs: null }],
    });

    const result = await lookupLyrics(track, { ignoreLocal: true });
    expect(mockReadLyrics).not.toHaveBeenCalled();
    expect(mockLrclib).toHaveBeenCalledTimes(1);
    expect(result?.source).toBe('lrclib');
    expect(result?.lines[0]?.text).toBe('Fresh online');
  });
});
