// @vitest-environment happy-dom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Track } from '@/data/music/types';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mockPlayTracks = vi.fn();
const mockPlayNext = vi.fn();
const mockShuffleToggle = vi.fn();
const mockReveal = vi.fn().mockResolvedValue(true);
const mockRemove = vi.fn().mockResolvedValue(true);
const mockList = vi.fn().mockResolvedValue([]);
let mockSignedIn = true;

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    downloads: {
      save: vi.fn(),
      saveLyrics: vi.fn(),
      saveAnimatedArt: vi.fn(),
      exists: vi.fn().mockResolvedValue(true),
      list: (...args: unknown[]) => mockList(...args),
      remove: (...args: unknown[]) => mockRemove(...args),
      reveal: (...args: unknown[]) => mockReveal(...args),
    },
  },
}));

vi.mock('@/data/music/queries', () => ({
  useSignedIn: () => mockSignedIn,
  useLibraryPlaylists: () => ({ data: [] }),
  useLikeStatus: () => ({ data: undefined, isPending: false }),
  useSetLiked: () => ({ mutate: vi.fn(), isPending: false }),
  useSetDisliked: () => ({ mutate: vi.fn(), isPending: false }),
  useRemoveFromPlaylist: () => ({ mutate: vi.fn(), isPending: false }),
  useRemoveFromHistory: () => ({ mutate: vi.fn(), isPending: false }),
  usePlaylistOptions: () => ({ data: [], isPending: false, isError: false }),
  useAddToPlaylist: () => ({ mutate: vi.fn() }),
  albumQuery: vi.fn(),
  playlistQuery: vi.fn(),
}));

vi.mock('@/extension/useSpotifyAuth', () => ({
  useSpotifySignedIn: () => false,
  openSpotifySignIn: vi.fn(),
  useRefreshSpotifyAuth: () => vi.fn(),
  useSetSpotifyConnected: () => ({ mutate: vi.fn() }),
  useSpotifyAuth: () => ({ state: 'signed-out' }),
}));

vi.mock('@/data/spotify/queries', () => ({
  useSpotifyPlaylists: () => ({ data: [] }),
}));

vi.mock('@/extension/useExtensionUpdate', () => ({
  useExtensionUpdate: () => ({ state: 'none' }),
}));

let mockNowPlaying: { videoId: string; title: string; artist: string } | null = null;
let mockPlayerStatus: 'idle' | 'playing' = 'idle';

vi.mock('@/state/player', () => ({
  usePlayer: Object.assign(
    (selector: (s: unknown) => unknown) =>
      selector({
        nowPlaying: mockNowPlaying,
        queue: mockNowPlaying ? [{ track: sampleTracks[0], source: { title: 'Downloads', type: 'other' } }] : [],
        index: 0,
        status: mockPlayerStatus,
        shuffle: false,
        toggleShuffle: mockShuffleToggle,
        togglePlay: vi.fn(),
        playTracks: mockPlayTracks,
        playNext: mockPlayNext,
      }),
    {
      getState: () => ({
        nowPlaying: mockNowPlaying,
        shuffle: false,
        toggleShuffle: mockShuffleToggle,
        playTracks: mockPlayTracks,
        playNext: mockPlayNext,
        addToQueue: vi.fn(),
        startRadio: vi.fn(),
      }),
    },
  ),
  upgradeQuality: vi.fn(),
  revertToOriginal: vi.fn(),
  convertVersion: vi.fn(),
}));

import { Sidebar } from '@/shell/Sidebar';
import DownloadsPage from './DownloadsPage';
import { setDownloadSettings, useDownloads } from '@/playback/download';

let host: HTMLDivElement;
let root: Root;
let queryClient: QueryClient;

const sampleTracks: Track[] = [
  {
    videoId: 'vid-1',
    title: 'After Hours',
    artists: [{ id: 'UC_W', name: 'The Weeknd' }],
    album: { id: 'MPREb_1', name: 'After Hours' },
    durationSec: 361,
    explicit: false,
    thumbnail: 'https://example.com/1.jpg',
    index: 1,
    plays: null,
  },
  {
    videoId: 'vid-2',
    title: 'Midnight City',
    artists: [{ id: 'UC_M', name: 'M83' }],
    album: { id: 'MPREb_2', name: 'Hurry Up' },
    durationSec: 243,
    explicit: false,
    thumbnail: 'https://example.com/2.jpg',
    index: 2,
    plays: null,
  },
];

beforeEach(() => {
  localStorage.clear();
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  mockSignedIn = true;
  mockNowPlaying = null;
  mockPlayerStatus = 'idle';
  mockPlayTracks.mockClear();
  mockPlayNext.mockClear();
  mockReveal.mockClear();
  mockRemove.mockClear();
  mockList.mockResolvedValue([]);
  setDownloadSettings({ quality: 'auto', downloadLyrics: true, downloadAnimatedArt: false });
  useDownloads.setState({ active: {}, activeMeta: {}, downloaded: {}, meta: {}, failed: {}, collections: {} });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

describe('Sidebar Downloads placement', () => {
  it('places Downloads right below Made for You inside Library', () => {
    act(() => {
      root.render(
        <QueryClientProvider client={queryClient}>
          <MemoryRouter>
            <Sidebar />
          </MemoryRouter>
        </QueryClientProvider>,
      );
    });

    const links = Array.from(host.querySelectorAll('a')).map((a) => ({
      text: a.textContent?.trim(),
      href: a.getAttribute('href'),
    }));
    const madeIdx = links.findIndex((l) => l.text === 'Made for You');
    const dlIdx = links.findIndex((l) => l.text === 'Downloads');
    expect(madeIdx).toBeGreaterThan(-1);
    expect(dlIdx).toBe(madeIdx + 1);
    expect(links[dlIdx]!.href).toBe('/downloads');

    // Downloads stays reachable under Library even when signed out.
    mockSignedIn = false;
    act(() => {
      root.render(
        <QueryClientProvider client={queryClient}>
          <MemoryRouter>
            <Sidebar />
          </MemoryRouter>
        </QueryClientProvider>,
      );
    });
    expect(Array.from(host.querySelectorAll('a')).some((a) => a.textContent?.includes('Downloads'))).toBe(true);
  });
});

describe('DownloadsPage', () => {
  it('renders total duration, embedded media cover images/tags, Android tabs, active queue, and playback', async () => {
    const song1Path = 'C:\\Music\\BitChord\\songs\\The Weeknd - After Hours.flac';
    const song2Path = 'C:\\Music\\BitChord\\songs\\M83 - Midnight City.m4a';
    mockList.mockResolvedValue([
      {
        path: song1Path,
        fileName: 'The Weeknd - After Hours.flac',
        stem: 'The Weeknd - After Hours',
        ext: 'flac',
        sizeBytes: 30 * 1024 * 1024,
        mtimeMs: 2000,
        lyricsExt: 'ttml',
        animatedArtExt: 'mp4',
        title: 'After Hours',
        artist: 'The Weeknd',
        album: 'After Hours',
        durationSec: 361,
        hasCover: true,
        coverUrl: 'bitchord-cover://track/The%20Weeknd%20-%20After%20Hours.flac',
      },
      {
        path: song2Path,
        fileName: 'M83 - Midnight City.m4a',
        stem: 'M83 - Midnight City',
        ext: 'm4a',
        sizeBytes: 8 * 1024 * 1024,
        mtimeMs: 1000,
        lyricsExt: 'lrc',
        animatedArtExt: null,
        title: 'Midnight City',
        artist: 'M83',
        album: 'Hurry Up',
        durationSec: 243,
        hasCover: true,
        coverUrl: 'bitchord-cover://track/M83%20-%20Midnight%20City.m4a',
      },
    ]);

    useDownloads.setState({
      downloaded: { 'vid-1': song1Path, 'vid-2': song2Path },
      active: { 'vid-3': 0.6 },
      activeMeta: {
        'vid-3': { ...sampleTracks[0]!, videoId: 'vid-3', title: 'Starboy' },
      },
    });

    await act(async () => {
      root.render(
        <QueryClientProvider client={queryClient}>
          <MemoryRouter>
            <DownloadsPage />
          </MemoryRouter>
        </QueryClientProvider>,
      );
      await Promise.resolve();
      await Promise.resolve();
    });

    expect(host.textContent).toContain('Downloads');
    expect(host.textContent).toContain('2 songs · 2 albums · 38.0 MB · 10 min');
    expect(host.textContent).not.toContain('Total duration:');
    expect(host.textContent).toContain('Stored locally in Music/BitChord');
    expect(host.querySelector('button[title="Toggle Download Lyrics with Songs"]')).toBeNull();
    expect(host.textContent).toContain('Active Queue');
    expect(host.textContent).toContain('Starboy');
    expect(host.textContent).toContain('60%');
    expect(host.textContent).not.toContain('flac');
    expect(host.textContent).not.toContain('ttml');
    expect(host.querySelector('[aria-label="Lossless (FLAC)"]')).not.toBeNull();
    expect(host.querySelector('[aria-label="High quality (M4A)"]')).not.toBeNull();
    expect(host.textContent).toContain('Motion');

    // Embedded cover art URLs from the downloaded files are rendered directly on track artwork.
    const imgs = Array.from(host.querySelectorAll('img')).map((i) => i.getAttribute('src'));
    expect(imgs).toContain('bitchord-cover://track/The%20Weeknd%20-%20After%20Hours.flac');
    expect(imgs).toContain('bitchord-cover://track/M83%20-%20Midnight%20City.m4a');

    // Play queues downloaded songs.
    const playBtn = Array.from(host.querySelectorAll('button')).find((b) => b.textContent?.trim() === 'Play') as HTMLButtonElement;
    act(() => playBtn.click());
    expect(mockPlayTracks).toHaveBeenCalledTimes(1);

    // Switch to Albums and Artists tabs.
    const tabs = Array.from(host.querySelectorAll('[role="tab"]')) as HTMLButtonElement[];
    act(() => tabs[2]!.click());
    expect(host.textContent).toContain('After Hours');
    expect(host.textContent).toContain('Hurry Up');
    act(() => tabs[1]!.click());
    expect(host.textContent).toContain('The Weeknd');
    expect(host.textContent).toContain('M83');
  });

  it('shows playing indicator, three-dot menu, and quality symbols in Songs square grid mode without text badges', async () => {
    const song1Path = 'C:\\Music\\BitChord\\songs\\The Weeknd - After Hours.flac';
    mockNowPlaying = { videoId: 'vid-1', title: 'After Hours', artist: 'The Weeknd' };
    mockPlayerStatus = 'playing';
    mockList.mockResolvedValue([
      {
        path: song1Path,
        fileName: 'The Weeknd - After Hours.flac',
        stem: 'The Weeknd - After Hours',
        ext: 'flac',
        sizeBytes: 30 * 1024 * 1024,
        mtimeMs: 2000,
        lyricsExt: 'ttml',
        animatedArtExt: null,
        title: 'After Hours',
        artist: 'The Weeknd',
        album: 'After Hours',
        durationSec: 361,
        hasCover: true,
        coverUrl: 'bitchord-cover://track/The%20Weeknd%20-%20After%20Hours.flac',
      },
    ]);
    useDownloads.setState({ downloaded: { 'vid-1': song1Path } });

    await act(async () => {
      root.render(
        <QueryClientProvider client={queryClient}>
          <MemoryRouter>
            <DownloadsPage />
          </MemoryRouter>
        </QueryClientProvider>,
      );
      await Promise.resolve();
      await Promise.resolve();
    });

    const gridBtn = host.querySelector('button[aria-label="Grid view"]') as HTMLButtonElement;
    act(() => gridBtn.click());

    const grid = host.querySelector('[aria-label="Downloaded songs grid"]')!;
    expect(grid).not.toBeNull();
    expect(grid.textContent).not.toContain('flac');
    expect(grid.textContent).not.toContain('ttml');
    expect(grid.querySelector('[aria-label="Lossless (FLAC)"]')).not.toBeNull();
    expect(grid.querySelector('[role="img"][aria-label="Now playing"]')).not.toBeNull();

    const menuBtn = grid.querySelector('button[aria-label="More options for After Hours"]') as HTMLButtonElement;
    expect(menuBtn).not.toBeNull();
    act(() => menuBtn.click());
    expect(document.body.querySelector('[role="menu"]')?.textContent).toContain('Remove');
  });
});
