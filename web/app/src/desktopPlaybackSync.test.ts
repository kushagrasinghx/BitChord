// @vitest-environment happy-dom
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
import { StrictMode, act, createElement } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Track } from './data/music/types';

const song: Track = {
  videoId: 'video123456',
  title: 'Test Song',
  artists: [{ name: 'Test Artist', id: null }],
  album: null,
  durationSec: 200,
  explicit: false,
  thumbnail: null,
  index: null,
  plays: null,
};

const phoneSong: Track = {
  ...song,
  videoId: 'phoneSong99',
  title: 'Played On Phone',
};

let authStatusMock: { state: 'checking' } | { state: 'ready'; auth: { signedIn: boolean; active: { id: string } | null } } = {
  state: 'checking',
};
let ytHistoryMock: () => Promise<{ track: Track; positionSec: number } | null> = async () => null;
let localPlaybackMock: () => Promise<unknown> = async () => null;

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    settings: { get: async () => ({ closeToTray: true }), set: async () => ({ closeToTray: true }) },
    playback: {
      get: () => localPlaybackMock(),
      set: async () => null,
      saveNow: () => {},
    },
  },
}));

vi.mock('@/extension/useYtAuth', () => ({
  useYtAuth: () => authStatusMock,
  ytAuthSnapshot: () =>
    authStatusMock.state === 'ready'
      ? authStatusMock.auth
      : { browserSignedIn: false, connected: true, signedIn: false, accounts: [], active: null, problem: null },
}));

vi.mock('@/data/music/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/data/music/api')>();
  return {
    ...actual,
    fetchLastPlayedFromYouTube: () => ytHistoryMock(),
  };
});

const { extractResumeSeconds } = await import('./data/music/api');
const { chooseSignedInResume, rewindResumePosition, useDesktopPlaybackSync } = await import('./desktopPlaybackSync');
const { getPlayhead, usePlayer } = await import('./state/player');

function Harness({ tick: _tick }: { tick: number }) {
  useDesktopPlaybackSync();
  return null;
}

describe('extractResumeSeconds', () => {
  it('prefers explicit watchEndpoint.startTimeSeconds on the matching item', () => {
    const raw = {
      contents: [
        {
          videoRenderer: {
            videoId: 'otherVideo1',
            navigationEndpoint: { watchEndpoint: { videoId: 'otherVideo1', startTimeSeconds: 99 } },
          },
        },
        {
          videoRenderer: {
            videoId: 'video123456',
            navigationEndpoint: { watchEndpoint: { videoId: 'video123456', startTimeSeconds: 65 } },
            thumbnailOverlays: [{ thumbnailOverlayResumePlaybackRenderer: { percentDurationWatched: 20 } }],
          },
        },
      ],
    };

    expect(extractResumeSeconds(raw, 'video123456', 200)).toBe(65);
  });

  it('computes seconds from percentDurationWatched or startPercent using lockup badge duration fallback', () => {
    const raw = {
      items: [
        {
          lockupViewModel: {
            contentId: 'video123456',
            contentImage: {
              thumbnailViewModel: {
                overlays: [
                  { thumbnailOverlayBadgeViewModel: { thumbnailBadges: [{ thumbnailBadgeViewModel: { text: '3:20' } }] } },
                  { thumbnailBottomOverlayViewModel: { progressBar: { thumbnailOverlayProgressBarViewModel: { startPercent: 50 } } } },
                ],
              },
            },
          },
        },
      ],
    };

    expect(extractResumeSeconds(raw, 'video123456', null)).toBe(100);
  });

  it('ignores finished (>= 99%) items so they start from 0', () => {
    const raw = {
      videoRenderer: {
        videoId: 'video123456',
        thumbnailOverlays: [{ thumbnailOverlayResumePlaybackRenderer: { percentDurationWatched: 100 } }],
      },
    };
    expect(extractResumeSeconds(raw, 'video123456', 200)).toBe(0);
  });
});

describe('chooseSignedInResume', () => {
  it('uses YouTube track and YouTube timespan when signed in and playing a different song than local', () => {
    const localSaved = {
      accountId: '0:own',
      track: { ...song, videoId: 'olderLocal1' },
      positionSec: 45,
      durationSec: 200,
      source: null,
      savedAt: 1000,
    };

    const chosen = chooseSignedInResume({ track: song, positionSec: 88 }, localSaved, '0:own');
    expect(chosen?.track.videoId).toBe('video123456');
    expect(chosen?.positionSec).toBe(88);
  });

  it('uses local exact timestamp when YouTube returns 0s for the same track on the same account', () => {
    const localSaved = {
      accountId: '0:own',
      track: song,
      positionSec: 112.4,
      durationSec: 200,
      source: null,
      savedAt: 1000,
    };

    const chosen = chooseSignedInResume({ track: song, positionSec: 0 }, localSaved, '0:own');
    expect(chosen?.track.videoId).toBe('video123456');
    expect(chosen?.positionSec).toBe(112.4);
  });

  it('falls back to local playback when YouTube history has no track', () => {
    const localSaved = {
      accountId: '0:own',
      track: song,
      positionSec: 55,
      durationSec: 200,
      source: null,
      savedAt: 1000,
    };

    const chosen = chooseSignedInResume(null, localSaved, '0:own');
    expect(chosen?.track.videoId).toBe('video123456');
    expect(chosen?.positionSec).toBe(55);
  });
});

describe('useDesktopPlaybackSync', () => {
  let container: HTMLDivElement;
  let root: ReturnType<typeof createRoot>;

  beforeEach(() => {
    usePlayer.setState({ queue: [], index: -1, nowPlaying: null, status: 'idle', error: null });
    authStatusMock = { state: 'ready', auth: { signedIn: true, active: { id: '0:own' } } };
    localPlaybackMock = async () => null;
    ytHistoryMock = async () => ({ track: phoneSong, positionSec: 42 });
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
  });

  it('survives StrictMode and parent re-renders while syncing phone playback from YouTube', async () => {
    let resolveYt!: (value: { track: Track; positionSec: number }) => void;
    ytHistoryMock = () =>
      new Promise((resolve) => {
        resolveYt = resolve;
      });

    await act(async () => {
      root.render(createElement(StrictMode, null, createElement(Harness, { tick: 1 })));
    });

    // Trigger a parent re-render while fetchLastPlayedFromYouTube is still in-flight (authStatus gets a fresh object).
    authStatusMock = { state: 'ready', auth: { signedIn: true, active: { id: '0:own' } } };
    await act(async () => {
      root.render(createElement(StrictMode, null, createElement(Harness, { tick: 2 })));
    });

    await act(async () => {
      resolveYt({ track: phoneSong, positionSec: 42 });
    });

    await vi.waitFor(() => {
      expect(usePlayer.getState().nowPlaying?.videoId).toBe('phoneSong99');
    });
    expect(usePlayer.getState().status).toBe('paused');
    // 42s - 4s rewind = 38s
    expect(getPlayhead()?.sec).toBe(38);
    expect(rewindResumePosition(130)).toBe(126);
    expect(rewindResumePosition(2)).toBe(0);
  });
});
