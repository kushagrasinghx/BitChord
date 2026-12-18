// @vitest-environment happy-dom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Track } from '@/data/music/types';
import {
  compactCount,
  parseReleaseDateFromDescription,
  parseSongCreditsPage,
  parseWatchNextInfo,
  parseWatchPlayerInfo,
  type SongInfoData,
} from '@/data/music/songInfo';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mockFetchSongInfo = vi.fn<() => Promise<SongInfoData>>();
const mockCopyText = vi.fn().mockResolvedValue(true);

vi.mock('@/data/music/songInfo', async () => {
  const actual = await vi.importActual<typeof import('@/data/music/songInfo')>('@/data/music/songInfo');
  return {
    ...actual,
    fetchSongInfo: () => mockFetchSongInfo(),
  };
});

vi.mock('@/state/toast', () => ({
  copyText: (...args: unknown[]) => mockCopyText(...args),
}));

vi.mock('@/state/player', () => ({
  usePlayer: (selector: (s: { nowPlaying: unknown }) => unknown) =>
    selector({
      nowPlaying: {
        videoId: 'dQw4w9WgXcQ',
        format: 'FLAC 24-bit / 48 kHz',
        loudnessDb: -8.4,
        streamInfo: 'Addon',
      },
    }),
}));

vi.mock('./NerdStats', () => ({
  describeStream: () => 'Direct lossless',
}));

import { openSongInfo, SongInfoDialog } from './SongInfoDialog';

let host: HTMLDivElement;
let root: Root;
let client: QueryClient;

const sampleTrack: Track = {
  videoId: 'dQw4w9WgXcQ',
  title: 'Never Gonna Give You Up',
  artists: [{ id: 'UC_RICK', name: 'Rick Astley' }],
  album: { id: 'MPREb_1', name: 'Whenever You Need Somebody' },
  durationSec: 213,
  explicit: false,
  thumbnail: null,
  index: 1,
  plays: '1.5B',
};

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mockFetchSongInfo.mockReset();
  mockCopyText.mockClear();
});

afterEach(() => {
  act(() => {
    openSongInfo(null as unknown as Track);
    root.unmount();
  });
  host.remove();
  vi.restoreAllMocks();
});

describe('songInfo parsers', () => {
  it('formats counts with Android YouTube-style truncation', () => {
    expect(compactCount('950')).toBe('950');
    expect(compactCount('1234')).toBe('1.2K');
    expect(compactCount('100000')).toBe('100K');
    expect(compactCount('999999')).toBe('999K');
    expect(compactCount('2345678')).toBe('2.3M');
    expect(compactCount('1500000000')).toBe('1.5B');
    expect(compactCount('18M')).toBe('18M');
  });

  it('extracts release date from catalogue descriptions', () => {
    expect(parseReleaseDateFromDescription('Provided to YouTube\nReleased on: 1987-07-27\nAuto-generated')).toBe(
      '1987-07-27',
    );
    expect(parseReleaseDateFromDescription('Published in 2020')).toBeNull();
  });

  it('parses player view counts and next likes/comments/credits', () => {
    const player = parseWatchPlayerInfo(
      {
        videoDetails: {
          videoId: 'dQw4w9WgXcQ',
          viewCount: '1523400123',
          shortDescription: 'Released on: 1987-07-27',
        },
      },
      'dQw4w9WgXcQ',
    );
    expect(player).toEqual({ releaseDate: '1987-07-27', views: '1523400123' });

    const next = parseWatchNextInfo({
      videoPrimaryInfoRenderer: {
        likeButtonViewModel: { buttonViewModel: { title: '18M' } },
      },
      commentsEntryPointHeaderRenderer: { commentCount: { simpleText: '2.4M' } },
      videoDescriptionMusicSectionRenderer: {
        infoRowRenderer: {
          title: { simpleText: 'Writer' },
          defaultMetadata: { runs: [{ text: 'Stock Aitken Waterman' }] },
        },
      },
    });
    expect(next.likes).toBe('18M');
    expect(next.comments).toBe('2.4M');
    expect(next.credits).toEqual([{ role: 'Writer', names: ['Stock Aitken Waterman'], text: 'Stock Aitken Waterman' }]);
  });

  it('parses MPTC song credits dialog sections cleanly', () => {
    const credits = parseSongCreditsPage({
      a: {
        dismissableDialogContentSectionRenderer: {
          title: { runs: [{ text: 'Performed by' }] },
          subtitle: { runs: [{ text: 'Rick Astley' }] },
        },
      },
      b: {
        dismissableDialogContentSectionRenderer: {
          title: { runs: [{ text: 'Written by' }] },
          subtitle: { runs: [{ text: 'Mike Stock\nMatt Aitken\nPete Waterman' }] },
        },
      },
    });
    expect(credits).toEqual([
      { role: 'Performed by', names: ['Rick Astley'], text: 'Rick Astley' },
      { role: 'Written by', names: ['Mike Stock', 'Matt Aitken', 'Pete Waterman'], text: 'Mike Stock, Matt Aitken, Pete Waterman' },
    ]);
  });
});

describe('SongInfoDialog', () => {
  it('renders Android-parity rows, credits, stream details, and copyable Video ID', async () => {
    mockFetchSongInfo.mockResolvedValue({
      album: 'Whenever You Need Somebody',
      releaseYear: '1987',
      releaseDate: '1987-07-27',
      views: '1523400123',
      likes: '18M',
      comments: '2.4M',
      credits: [
        { role: 'Performed by', names: ['Rick Astley'], text: 'Rick Astley' },
        { role: 'Produced by', names: ['Stock Aitken Waterman'], text: 'Stock Aitken Waterman' },
      ],
      failed: false,
    });

    await act(async () => {
      root.render(
        <QueryClientProvider client={client}>
          <SongInfoDialog />
        </QueryClientProvider>,
      );
      openSongInfo(sampleTrack);
    });
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });

    const dialog = document.body.querySelector('[role="dialog"]') as HTMLElement;
    expect(dialog).not.toBeNull();
    expect(dialog.textContent).toContain('Never Gonna Give You Up');
    expect(dialog.textContent).toContain('Rick Astley');
    expect(dialog.textContent).toContain('Whenever You Need Somebody');
    expect(dialog.textContent).toContain('1987-07-27');
    expect(dialog.textContent).toContain('1.5B');
    expect(dialog.textContent).toContain('18M');
    expect(dialog.textContent).toContain('2.4M');
    expect(dialog.textContent).toContain('Performed by');
    expect(dialog.textContent).toContain('Produced by');
    expect(dialog.textContent).toContain('Direct lossless');
    expect(dialog.textContent).toContain('-8.4 dB');

    const copyBtn = dialog.querySelector('button[aria-label="Copy Video ID"]') as HTMLButtonElement;
    act(() => copyBtn.click());
    expect(mockCopyText).toHaveBeenCalledWith('dQw4w9WgXcQ', 'Video ID copied');
  });

  it('shows Retry when full metadata fetch fails and allows re-fetching', async () => {
    mockFetchSongInfo.mockResolvedValueOnce({
      album: 'Whenever You Need Somebody',
      releaseYear: null,
      releaseDate: null,
      views: null,
      likes: null,
      comments: null,
      credits: [],
      failed: true,
    });

    await act(async () => {
      root.render(
        <QueryClientProvider client={client}>
          <SongInfoDialog />
        </QueryClientProvider>,
      );
      openSongInfo({ ...sampleTrack, videoId: 'abcdefghijk' });
    });
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });

    const dialog = document.body.querySelector('[role="dialog"]') as HTMLElement;
    expect(dialog.textContent).toContain('Unavailable');
    expect(dialog.textContent).toContain('Retry');

    const retryBtn = Array.from(dialog.querySelectorAll('button')).find((b) => b.textContent === 'Retry')!;
    mockFetchSongInfo.mockResolvedValueOnce({
      album: 'Whenever You Need Somebody',
      releaseYear: '1987',
      releaseDate: null,
      views: '500',
      likes: '10',
      comments: '1',
      credits: [],
      failed: false,
    });
    await act(async () => {
      retryBtn.click();
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(mockFetchSongInfo).toHaveBeenCalledTimes(2);
  });
});
