// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ArtistPage as ArtistPageData, Track } from '@/data/music/types';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mockCopyText = vi.fn().mockResolvedValue(true);
const mockToast = vi.fn();
const mockPlayNext = vi.fn();
const mockAddToQueue = vi.fn();
const mockDownloadTrack = vi.fn().mockResolvedValue(undefined);
const mockAddMutate = vi.fn();
let mockSignedIn = true;
let mockArtistData: ArtistPageData | null = null;

vi.mock('@/state/toast', () => ({
  copyText: (...args: unknown[]) => mockCopyText(...args),
  toast: (...args: unknown[]) => mockToast(...args),
}));

vi.mock('@/state/player', () => ({
  usePlayer: Object.assign(() => undefined, {
    getState: () => ({
      playNext: mockPlayNext,
      addToQueue: mockAddToQueue,
    }),
  }),
  upgradeQuality: vi.fn(),
  revertToOriginal: vi.fn(),
  convertVersion: vi.fn(),
}));

vi.mock('@/playback/download', () => ({
  downloadTrack: (...args: unknown[]) => mockDownloadTrack(...args),
  useDownloads: Object.assign(
    (selector: (s: { active: Record<string, number> }) => unknown) => selector({ active: {} }),
    { getState: () => ({ active: {} }) },
  ),
}));

vi.mock('@/data/music/queries', () => ({
  useSignedIn: () => mockSignedIn,
  usePlaylistOptions: () => ({
    isPending: false,
    isError: false,
    data: [{ playlistId: 'PL_FAV', title: 'Favorites' }],
  }),
  useAddToPlaylist: () => ({ mutate: mockAddMutate }),
  useLikeStatus: () => ({ data: undefined, isPending: false }),
  useSetLiked: () => ({ mutate: vi.fn(), isPending: false }),
  useSetDisliked: () => ({ mutate: vi.fn(), isPending: false }),
  useRemoveFromPlaylist: () => ({ mutate: vi.fn(), isPending: false }),
  useRemoveFromHistory: () => ({ mutate: vi.fn(), isPending: false }),
  useSetListSaved: () => ({ mutate: vi.fn(), isPending: false }),
  useArtist: () => ({
    data: mockArtistData,
    isError: false,
    refetch: vi.fn(),
  }),
  useYouTubeReady: () => ({ missing: false }),
  albumQuery: vi.fn(),
  playlistQuery: vi.fn(),
}));

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    windowControls: { minimize: vi.fn(), maximize: vi.fn(), close: vi.fn() },
  },
}));

vi.mock('@/data/apple/artistArt', () => ({
  useAppleArtistArt: () => null,
  useUngrantedAppleOrigins: () => [],
  requestAppleAccess: vi.fn(),
}));

vi.mock('@/data/apple/motionArt', () => ({
  useAppleSettings: () => ({ artwork: false, motion: false }),
}));

vi.mock('@/data/artistSignature', () => ({
  useArtistSignature: () => null,
  usePreparedSignatureSrc: () => null,
}));

vi.mock('@/data/spotify/canvas', () => ({
  metered: () => false,
  useReducedMotion: () => true,
}));

vi.mock('@/lib/artworkColor', () => ({
  useArtworkColor: () => null,
}));

vi.mock('@/lib/usePageTint', () => ({
  useArtistIconColor: () => undefined,
  useIsDarkTheme: () => true,
  usePageTint: () => undefined,
}));

import { AlbumActions, AlbumSearchBar } from './AlbumActions';
import { overlayGlassButtonClass } from '@/components/BackButton';
import ArtistPage from '@/pages/ArtistPage';

let host: HTMLDivElement;
let root: Root;

const tracks: Track[] = [
  {
    videoId: 'v1',
    title: 'Opening Track',
    artists: [],
    album: null,
    durationSec: 180,
    explicit: false,
    thumbnail: null,
    index: 1,
    plays: null,
  },
  {
    videoId: 'v2',
    title: 'Closing Track',
    artists: [{ id: 'UC_FEAT', name: 'Guest Artist' }],
    album: null,
    durationSec: 210,
    explicit: true,
    thumbnail: null,
    index: 2,
    plays: null,
  },
];

const context = {
  source: { title: 'Test Album', type: 'album' as const, id: 'MPREb_123' },
  fallbackArtwork: 'https://example.com/art.jpg',
  fallbackArtists: [{ id: 'UC_MAIN', name: 'Main Artist' }],
};

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  mockSignedIn = true;
  mockCopyText.mockClear();
  mockToast.mockClear();
  mockPlayNext.mockClear();
  mockAddToQueue.mockClear();
  mockDownloadTrack.mockClear();
  mockAddMutate.mockClear();
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

describe('AlbumActions', () => {
  it('copies album share URL when clicking Share', () => {
    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          searchOpen={false}
          onToggleSearch={() => {}}
        />,
      );
    });
    const shareBtn = host.querySelector('button[aria-label="Share album"]') as HTMLButtonElement;
    expect(shareBtn).not.toBeNull();
    act(() => shareBtn.click());
    expect(mockCopyText).toHaveBeenCalledWith('https://music.youtube.com/browse/MPREb_123', 'Link copied');
  });

  it('opens Android-parity menu and wires Add to playlist, Play next, Add to queue, Download all, and Share', async () => {
    const openMenu = () => {
      const moreBtn = host.querySelector('button[aria-label="More options for Test Album"]') as HTMLButtonElement;
      act(() => moreBtn.click());
    };

    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          searchOpen={false}
          onToggleSearch={() => {}}
        />,
      );
    });

    openMenu();
    const menu = document.body.querySelector('[role="menu"]');
    expect(menu).not.toBeNull();

    const items = Array.from(menu!.querySelectorAll('[role="menuitem"]')).map((el) => el.textContent?.trim());
    expect(items).toEqual(['Add to playlist', 'Play next', 'Add to queue', 'Download all', 'Share']);

    // Play next enriches missing artwork/artists from album context
    act(() => (menu!.querySelectorAll('[role="menuitem"]')[1] as HTMLButtonElement).click());
    expect(mockPlayNext).toHaveBeenCalledTimes(1);
    expect(mockPlayNext.mock.calls[0]![0][0]).toMatchObject({
      videoId: 'v1',
      thumbnail: 'https://example.com/art.jpg',
      artists: [{ id: 'UC_MAIN', name: 'Main Artist' }],
    });
    expect(mockToast).toHaveBeenCalledWith('Playing next');

    // Add to queue
    openMenu();
    act(() => (document.body.querySelectorAll('[role="menuitem"]')[2] as HTMLButtonElement).click());
    expect(mockAddToQueue).toHaveBeenCalledTimes(1);
    expect(mockToast).toHaveBeenCalledWith('Added to queue');

    // Add to playlist submenu passes all album videoIds
    openMenu();
    act(() => (document.body.querySelectorAll('[role="menuitem"]')[0] as HTMLButtonElement).click());
    const favItem = Array.from(document.body.querySelectorAll('[role="menuitem"]')).find((el) =>
      el.textContent?.includes('Favorites'),
    ) as HTMLButtonElement;
    expect(favItem).toBeDefined();
    act(() => favItem.click());
    expect(mockAddMutate).toHaveBeenCalledWith(
      { playlistId: 'PL_FAV', videoId: ['v1', 'v2'] },
      expect.any(Object),
    );

    // Download all runs through album tracks
    openMenu();
    await act(async () => {
      (document.body.querySelectorAll('[role="menuitem"]')[3] as HTMLButtonElement).click();
    });
    expect(mockDownloadTrack).toHaveBeenCalledTimes(2);
    expect(mockDownloadTrack.mock.calls[0]![0].videoId).toBe('v1');
    expect(mockDownloadTrack.mock.calls[1]![0].videoId).toBe('v2');
  });

  it('hides Add to playlist when signed out', () => {
    mockSignedIn = false;
    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          searchOpen={false}
          onToggleSearch={() => {}}
        />,
      );
    });
    act(() => (host.querySelector('button[aria-label="More options for Test Album"]') as HTMLButtonElement).click());
    const items = Array.from(document.body.querySelectorAll('[role="menuitem"]')).map((el) => el.textContent?.trim());
    expect(items).toEqual(['Play next', 'Add to queue', 'Download all', 'Share']);
  });
});

describe('AlbumSearchBar', () => {
  it('updates query, displays match count, and closes cleanly', () => {
    const onChange = vi.fn();
    const onClose = vi.fn();
    act(() => {
      root.render(
        <AlbumSearchBar query="open" matchCount={1} totalCount={2} onChange={onChange} onClose={onClose} />,
      );
    });
    expect(host.textContent).toContain('1 / 2');
    const closeBtn = host.querySelector('button[aria-label="Close album search"]') as HTMLButtonElement;
    act(() => closeBtn.click());
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});

describe('ArtistPage Share button', () => {
  it('renders pure-glass Share button on the right and copies channel URL', () => {
    mockArtistData = {
      id: 'UC_ARTIST_99',
      name: 'Test Artist',
      description: null,
      heroImage: null,
      audience: null,
      topSongs: [],
      topSongsSeeAll: null,
      shelves: [],
    };

    act(() => {
      root.render(
        <MemoryRouter initialEntries={['/artist/UC_ARTIST_99']}>
          <Routes>
            <Route path="/artist/:id" element={<ArtistPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });

    const shareBtn = host.querySelector('button[aria-label="Share artist"]') as HTMLButtonElement;
    expect(shareBtn).not.toBeNull();
    expect(shareBtn.className).toContain(overlayGlassButtonClass);
    expect(shareBtn.className).toContain('right-(--body-gutter)');
    expect(shareBtn.className).toContain('top-[52px]');
    act(() => shareBtn.click());
    expect(mockCopyText).toHaveBeenCalledWith('https://music.youtube.com/channel/UC_ARTIST_99', 'Link copied');
  });
});
