// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ArtistPage as ArtistPageData, Track } from '@/data/music/types';
import type { AppleArtistArt } from '@/data/apple/artistArt';
import type { ArtworkColor } from '@/lib/artworkColor';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mockCopyText = vi.fn().mockResolvedValue(true);
const mockToast = vi.fn();
const mockPlayNext = vi.fn();
const mockAddToQueue = vi.fn();
const mockDownloadTrack = vi.fn().mockResolvedValue(undefined);
const mockAddMutate = vi.fn();
let mockSignedIn = true;
let mockArtistData: ArtistPageData | null = null;
let mockAppleArt: AppleArtistArt | null = null;
let mockHeroColor: ArtworkColor | null = null;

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
  useAppleArtistArt: () => mockAppleArt,
  useUngrantedAppleOrigins: () => [],
  requestAppleAccess: vi.fn(),
}));

vi.mock('@/data/apple/motionArt', () => ({
  useAppleSettings: () => ({ artwork: true, motion: false }),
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
  useArtworkColor: () => mockHeroColor,
}));

vi.mock('@/lib/usePageTint', () => ({
  useArtistIconColor: vi.fn(),
  useIsDarkTheme: () => true,
  usePageTint: () => undefined,
}));

import { AlbumActions, sortAlbumTracks } from './AlbumActions';
import { overlayGlassButtonClass } from '@/components/BackButton';
import { useArtistIconColor } from '@/lib/usePageTint';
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
    title: 'Aftermath',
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
  mockAppleArt = null;
  mockHeroColor = null;
  mockCopyText.mockClear();
  mockToast.mockClear();
  mockPlayNext.mockClear();
  mockAddToQueue.mockClear();
  mockDownloadTrack.mockClear();
  mockAddMutate.mockClear();
  vi.mocked(useArtistIconColor).mockClear();
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

describe('sortAlbumTracks', () => {
  it('reorders tracks for reverse, title-asc, and title-desc without mutating', () => {
    expect(sortAlbumTracks(tracks, 'default').map((t) => t.videoId)).toEqual(['v1', 'v2']);
    expect(sortAlbumTracks(tracks, 'reverse').map((t) => t.videoId)).toEqual(['v2', 'v1']);
    expect(sortAlbumTracks(tracks, 'title-asc').map((t) => t.videoId)).toEqual(['v2', 'v1']);
    expect(sortAlbumTracks(tracks, 'title-desc').map((t) => t.videoId)).toEqual(['v1', 'v2']);
  });
});

describe('AlbumActions', () => {
  it('renders Order (Sort), Search, and More buttons without a separate Share button', () => {
    const onChangeSort = vi.fn();
    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          sort="default"
          onChangeSort={onChangeSort}
          searchOpen={false}
          searchQuery=""
          matchCount={2}
          totalCount={2}
          onOpenSearch={() => {}}
          onSearchChange={() => {}}
          onCloseSearch={() => {}}
        />,
      );
    });
    expect(host.querySelector('button[aria-label="Share album"]')).toBeNull();
    const sortBtn = host.querySelector('button[aria-label="Sort album"]') as HTMLButtonElement;
    expect(sortBtn).not.toBeNull();
    act(() => sortBtn.click());
    const menu = document.body.querySelector('[role="menu"]');
    expect(menu).not.toBeNull();
    const sortLabels = Array.from(menu!.querySelectorAll('[role="menuitemradio"]')).map((el) => el.textContent?.trim());
    expect(sortLabels).toEqual(['Default order', 'Alphabetical (A to Z)', 'Alphabetical (Z to A)', 'Reverse order']);
    act(() => (menu!.querySelectorAll('[role="menuitemradio"]')[1] as HTMLButtonElement).click());
    expect(onChangeSort).toHaveBeenCalledWith('title-asc');
  });

  it('opens Android-parity menu and wires Add to playlist, Play next, Add to queue, Download all, and Share', async () => {
    const openMenu = () => {
      const moreBtn = host.querySelector('button[aria-label="More options for Test Album"]') as HTMLButtonElement;
      act(() => moreBtn.click());
    };

    const onOpenSearch = vi.fn();
    const onCloseSearch = vi.fn();
    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          sort="default"
          onChangeSort={() => {}}
          searchOpen={false}
          searchQuery=""
          matchCount={2}
          totalCount={2}
          onOpenSearch={onOpenSearch}
          onSearchChange={() => {}}
          onCloseSearch={onCloseSearch}
        />,
      );
    });

    act(() => (host.querySelector('button[aria-label="Search album"]') as HTMLButtonElement).click());
    expect(onOpenSearch).toHaveBeenCalledTimes(1);

    // Empty search collapses when clicking outside; non-empty search stays open
    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          sort="default"
          onChangeSort={() => {}}
          searchOpen={true}
          searchQuery=""
          matchCount={2}
          totalCount={2}
          onOpenSearch={onOpenSearch}
          onSearchChange={() => {}}
          onCloseSearch={onCloseSearch}
        />,
      );
    });
    act(() => {
      document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }));
    });
    expect(onCloseSearch).toHaveBeenCalledTimes(1);

    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          sort="default"
          onChangeSort={() => {}}
          searchOpen={true}
          searchQuery="open"
          matchCount={1}
          totalCount={2}
          onOpenSearch={onOpenSearch}
          onSearchChange={() => {}}
          onCloseSearch={onCloseSearch}
        />,
      );
    });
    expect(host.querySelector('input[aria-label="Filter songs in album"]')).not.toBeNull();
    expect(host.textContent).toContain('1/2');
    expect(host.querySelector('button[aria-label="Sort album"]')?.getAttribute('aria-hidden')).toBe('true');
    act(() => {
      document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }));
    });
    expect(onCloseSearch).toHaveBeenCalledTimes(1);
    act(() => (host.querySelector('button[aria-label="Close album search"]') as HTMLButtonElement).click());
    expect(onCloseSearch).toHaveBeenCalledTimes(2);

    act(() => {
      root.render(
        <AlbumActions
          albumId="MPREb_123"
          albumTitle="Test Album"
          tracks={tracks}
          context={context}
          sort="default"
          onChangeSort={() => {}}
          searchOpen={false}
          searchQuery=""
          matchCount={2}
          totalCount={2}
          onOpenSearch={onOpenSearch}
          onSearchChange={() => {}}
          onCloseSearch={onCloseSearch}
        />,
      );
    });

    openMenu();
    const menu = document.body.querySelector('[role="menu"]');
    expect(menu).not.toBeNull();

    const items = Array.from(menu!.querySelectorAll('[role="menuitem"]')).map((el) => el.textContent?.trim());
    expect(items).toEqual(['Add to playlist', 'Play next', 'Add to queue', 'Download all', 'Share']);

    act(() => (menu!.querySelectorAll('[role="menuitem"]')[1] as HTMLButtonElement).click());
    expect(mockPlayNext).toHaveBeenCalledTimes(1);
    expect(mockPlayNext.mock.calls[0]![0][0]).toMatchObject({
      videoId: 'v1',
      thumbnail: 'https://example.com/art.jpg',
      artists: [{ id: 'UC_MAIN', name: 'Main Artist' }],
    });
    expect(mockToast).toHaveBeenCalledWith('Playing next');

    openMenu();
    act(() => (document.body.querySelectorAll('[role="menuitem"]')[2] as HTMLButtonElement).click());
    expect(mockAddToQueue).toHaveBeenCalledTimes(1);
    expect(mockToast).toHaveBeenCalledWith('Added to queue');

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

    openMenu();
    await act(async () => {
      (document.body.querySelectorAll('[role="menuitem"]')[3] as HTMLButtonElement).click();
    });
    expect(mockDownloadTrack).toHaveBeenCalledTimes(2);

    openMenu();
    act(() => (document.body.querySelectorAll('[role="menuitem"]')[4] as HTMLButtonElement).click());
    expect(mockCopyText).toHaveBeenCalledWith('https://music.youtube.com/browse/MPREb_123', 'Link copied');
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
          sort="default"
          onChangeSort={() => {}}
          searchOpen={false}
          searchQuery=""
          matchCount={2}
          totalCount={2}
          onOpenSearch={() => {}}
          onSearchChange={() => {}}
          onCloseSearch={() => {}}
        />,
      );
    });
    act(() => (host.querySelector('button[aria-label="More options for Test Album"]') as HTMLButtonElement).click());
    const items = Array.from(document.body.querySelectorAll('[role="menuitem"]')).map((el) => el.textContent?.trim());
    expect(items).toEqual(['Play next', 'Add to queue', 'Download all', 'Share']);
  });
});

describe('ArtistPage Back & Share buttons', () => {
  const artistFixture: ArtistPageData = {
    id: 'UC_ARTIST_99',
    name: 'Test Artist',
    description: null,
    heroImage: 'https://lh3.googleusercontent.com/hero.jpg',
    audience: null,
    topSongs: [],
    topSongsSeeAll: null,
    shelves: [],
  };

  it('lifts dark artist accents into a luminous legible tint inside the smoked glass pill', () => {
    mockArtistData = artistFixture;
    mockHeroColor = { background: 'rgb(20, 40, 80)', dark: true, accent: '#ff5533' };

    act(() => {
      root.render(
        <MemoryRouter initialEntries={['/artist/UC_ARTIST_99']}>
          <Routes>
            <Route path="/artist/:id" element={<ArtistPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });

    const header = host.querySelector('header') as HTMLElement;
    const iconColor = header.style.getPropertyValue('--hero-artist-icon');
    // Rich dark red/orange is lifted toward luminous coral while sidebar gets the raw artist accent
    expect(iconColor).toMatch(/^#[0-9a-f]{6}$/i);
    expect(iconColor).not.toBe('#ff5533');
    expect(useArtistIconColor).toHaveBeenCalledWith('#ff5533');

    const shareBtn = host.querySelector('button[aria-label="Share artist"]') as HTMLButtonElement;
    expect(shareBtn).not.toBeNull();
    expect(shareBtn.className).toContain(overlayGlassButtonClass);
    expect(shareBtn.className).toContain('right-(--body-gutter)');
    expect(shareBtn.className).toContain('top-[52px]');
    act(() => shareBtn.click());
    expect(mockCopyText).toHaveBeenCalledWith('https://music.youtube.com/channel/UC_ARTIST_99', 'Link copied');
  });

  it('keeps crisp luminous overlay icons even when page background is static white', () => {
    mockArtistData = artistFixture;
    mockHeroColor = { background: 'rgb(255, 255, 255)', dark: false, accent: '#331100' };

    act(() => {
      root.render(
        <MemoryRouter initialEntries={['/artist/UC_ARTIST_99']}>
          <Routes>
            <Route path="/artist/:id" element={<ArtistPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });

    const header = host.querySelector('header') as HTMLElement;
    const iconColor = header.style.getPropertyValue('--hero-artist-icon');
    // Very dark #331100 is lifted so it stays crisp inside the smoked-glass pill over white
    expect(iconColor).not.toBe('#331100');
  });
});
