// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ResolvedAddonStream } from '@/addons/resolve';
import type { Track } from '@/data/music/types';
import type { LyricsResult } from '@/lyrics/repository';
import { writeLrc } from '@/lyrics/lrc';

const mockDesktopSave = vi.fn();
const mockDesktopSaveLyrics = vi.fn();
const mockDesktopReveal = vi.fn();
const mockFetchTrackAudio = vi.fn();
const mockAddonStreamFor = vi.fn();
const mockStreamForKey = vi.fn();
const mockLookupLyrics = vi.fn<() => Promise<LyricsResult | null>>();
const mockToast = vi.fn();
let mockPickedLyrics: Record<string, string> = {};

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    downloads: {
      save: (...args: unknown[]) => mockDesktopSave(...args),
      saveLyrics: (...args: unknown[]) => mockDesktopSaveLyrics(...args),
      reveal: (...args: unknown[]) => mockDesktopReveal(...args),
    },
  },
}));

vi.mock('@/playback/automix/fetchAudio', () => ({
  fetchTrackAudio: (...args: unknown[]) => mockFetchTrackAudio(...args),
}));

vi.mock('@/addons/resolve', async () => {
  const actual = await vi.importActual<typeof import('@/addons/resolve')>('@/addons/resolve');
  return {
    ...actual,
    addonStreamFor: (...args: unknown[]) => mockAddonStreamFor(...args),
    streamForKey: (...args: unknown[]) => mockStreamForKey(...args),
  };
});

vi.mock('@/lyrics/repository', () => ({
  lookupLyrics: (...args: unknown[]) => mockLookupLyrics(...(args as [])),
}));

vi.mock('@/lyrics/useLyrics', () => ({
  useLyricsUi: {
    getState: () => ({ picked: mockPickedLyrics }),
  },
}));

vi.mock('@/playback/youtube/premium', () => ({
  premiumRouteActive: () => false,
}));

vi.mock('@/state/player', () => ({
  usePlayer: {
    getState: () => ({ nowPlaying: null }),
  },
}));

vi.mock('@/state/toast', () => ({
  toast: (...args: unknown[]) => mockToast(...args),
}));

import { downloadTrack, probeAudioExtension, setDownloadSettings } from './download';

const track: Track = {
  videoId: 'dQw4w9WgXcQ',
  title: 'Never Gonna Give You Up',
  artists: [{ id: 'UC_RICK', name: 'Rick Astley' }],
  album: { id: 'MPREb_1', name: 'Whenever You Need Somebody' },
  durationSec: 213,
  explicit: false,
  thumbnail: null,
  index: 1,
  plays: null,
};

function mockFetchBytes(bytes: Uint8Array, contentType = 'application/octet-stream') {
  const reader = {
    done: false,
    read: vi.fn(async () => {
      if (reader.done) return { done: true, value: undefined };
      reader.done = true;
      return { done: false, value: bytes };
    }),
  };
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue({
      ok: true,
      headers: new Headers({ 'content-type': contentType, 'content-length': String(bytes.byteLength) }),
      body: { getReader: () => reader },
    }),
  );
}

beforeEach(() => {
  setDownloadSettings({ quality: 'auto' });
  mockPickedLyrics = {};
  mockDesktopSave.mockReset();
  mockDesktopSaveLyrics.mockReset();
  mockDesktopReveal.mockReset();
  mockFetchTrackAudio.mockReset();
  mockAddonStreamFor.mockReset();
  mockStreamForKey.mockReset();
  mockLookupLyrics.mockReset();
  mockToast.mockClear();
  mockDesktopSave.mockImplementation(async (name: string, ext: string) => `C:\\Music\\BitChord\\songs\\${name}.${ext}`);
  mockDesktopSaveLyrics.mockImplementation(async (name: string, ext: string) => `C:\\Music\\BitChord\\lyrics\\${name}.${ext}`);
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('probeAudioExtension & writeLrc', () => {
  it('identifies FLAC, M4A, Opus, MP3, WAV, and WebM containers from magic bytes', () => {
    expect(probeAudioExtension(new Uint8Array([0x66, 0x4c, 0x61, 0x43]), 'm4a')).toBe('flac');
    expect(probeAudioExtension(new Uint8Array([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70]), 'webm')).toBe('m4a');
    expect(probeAudioExtension(new Uint8Array([0x4f, 0x67, 0x67, 0x53]), 'm4a')).toBe('opus');
    expect(probeAudioExtension(new Uint8Array([0x49, 0x44, 0x33, 0x04]), 'm4a')).toBe('mp3');
    expect(probeAudioExtension(new Uint8Array([0x1a, 0x45, 0xdf, 0xa3]), 'm4a')).toBe('webm');
    expect(
      probeAudioExtension(new Uint8Array([0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x41, 0x56, 0x45]), 'm4a'),
    ).toBe('wav');
  });

  it('serializes timed lines into LRC format', () => {
    const text = writeLrc([
      { timeMs: 12500, text: 'Line one', words: [], alignment: 'start', background: null, sungUntilMs: null },
      { timeMs: 65000, text: 'Line two', words: [], alignment: 'start', background: null, sungUntilMs: null },
    ]);
    expect(text).toBe('[00:12.50]Line one\n[01:05.00]Line two');
  });
});

describe('downloadTrack', () => {
  it('downloads normal YouTube tracks as M4A and saves active TTML lyrics alongside it', async () => {
    mockAddonStreamFor.mockResolvedValue(null);
    const mp4Bytes = new Uint8Array([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70, 0x4d, 0x34, 0x41]);
    mockFetchTrackAudio.mockResolvedValue({
      bytes: mp4Bytes.buffer,
      musicVideo: false,
      mime: 'audio/mp4; codecs="mp4a.40.2"',
    });
    mockPickedLyrics = { dQw4w9WgXcQ: 'lrc-red' };
    mockLookupLyrics.mockResolvedValue({
      source: 'lrc-red',
      label: 'lrc.red',
      lines: [{ timeMs: 1000, text: 'We are no strangers to love', words: [], alignment: 'start', background: null, sungUntilMs: null }],
      ttml: '<tt><body><div><p begin="1.000">We are no strangers to love</p></div></body></tt>',
      rawFormat: 'ttml',
      wordSynced: true,
      synced: true,
    });

    await downloadTrack(track);

    expect(mockAddonStreamFor).toHaveBeenCalledWith(
      expect.objectContaining({ title: 'Never Gonna Give You Up', artist: 'Rick Astley' }),
      undefined,
      { forDownload: true, requireLossless: false },
    );
    expect(mockFetchTrackAudio).toHaveBeenCalledWith(
      'dQw4w9WgXcQ',
      undefined,
      expect.objectContaining({ preferM4a: true }),
    );
    expect(mockDesktopSave).toHaveBeenCalledWith('Rick Astley - Never Gonna Give You Up', 'm4a', expect.any(Uint8Array));
    expect(mockLookupLyrics).toHaveBeenCalledWith(
      expect.objectContaining({ videoId: 'dQw4w9WgXcQ', title: 'Never Gonna Give You Up' }),
      { only: 'lrc-red' },
    );
    expect(mockDesktopSaveLyrics).toHaveBeenCalledWith(
      'Rick Astley - Never Gonna Give You Up',
      'ttml',
      '<tt><body><div><p begin="1.000">We are no strangers to love</p></div></body></tt>',
    );
  });

  it('downloads FLAC from download-capable addons and saves LRC from active LRC provider', async () => {
    const stream: ResolvedAddonStream = {
      url: 'https://cdn.example.com/track',
      transport: null,
      format: {
        codec: 'flac',
        kbps: 1411,
        sampleRateHz: 44100,
        bitDepth: 16,
      },
      durationSec: 213,
      configId: 'addon-1',
      sourceName: 'HiRes Addon',
      trackId: 't-1',
      belowRequest: false,
    };
    mockAddonStreamFor.mockResolvedValue(stream);
    const flacBytes = new Uint8Array([0x66, 0x4c, 0x61, 0x43, 0, 0, 0, 34]);
    mockFetchBytes(flacBytes, 'application/octet-stream');
    mockLookupLyrics.mockResolvedValue({
      source: 'lrclib',
      label: 'LRCLIB',
      lines: [{ timeMs: 1000, text: 'Never gonna give you up', words: [], alignment: 'start', background: null, sungUntilMs: null }],
      ttml: '<tt/>',
      lrc: '[00:01.00]Never gonna give you up',
      rawFormat: 'lrc',
      wordSynced: false,
      synced: true,
    });

    await downloadTrack(track);

    expect(mockFetchTrackAudio).not.toHaveBeenCalled();
    expect(mockDesktopSave).toHaveBeenCalledWith('Rick Astley - Never Gonna Give You Up', 'flac', flacBytes);
    expect(mockDesktopSaveLyrics).toHaveBeenCalledWith(
      'Rick Astley - Never Gonna Give You Up',
      'lrc',
      '[00:01.00]Never gonna give you up',
    );
  });

  it('refuses src: addon tracks cleanly when addon forbids downloads', async () => {
    mockStreamForKey.mockRejectedValue(new Error('NoDl Addon does not allow downloads'));
    await downloadTrack({ ...track, videoId: 'src:addon-2::track-9' });
    expect(mockFetchTrackAudio).not.toHaveBeenCalled();
    expect(mockDesktopSave).not.toHaveBeenCalled();
    expect(mockToast).toHaveBeenCalledWith('NoDl Addon does not allow downloads');
  });
});
