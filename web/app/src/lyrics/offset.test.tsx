// @vitest-environment happy-dom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const { mockConfigGet, mockConfigSet } = vi.hoisted(() => ({
  mockConfigGet: vi.fn(),
  mockConfigSet: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('@/desktop', () => ({
  desktop: {
    config: {
      get: (...args: unknown[]) => mockConfigGet(...args),
      set: (...args: unknown[]) => mockConfigSet(...args),
    },
  },
}));

vi.mock('@/addons/store', () => ({
  ensureAddonsLoaded: vi.fn().mockResolvedValue(undefined),
  useAddons: (selector: (s: { playFromAddons: boolean; sources: unknown[] }) => unknown) =>
    selector({ playFromAddons: false, sources: [] }),
}));

vi.mock('@/data/music/queries', () => ({
  useSignedIn: () => false,
  useLikeStatus: () => ({ data: undefined, isPending: false }),
  useSetLiked: () => ({ mutate: vi.fn(), isPending: false }),
  useSetDisliked: () => ({ mutate: vi.fn(), isPending: false }),
  useRemoveFromPlaylist: () => ({ mutate: vi.fn(), isPending: false }),
  useRemoveFromHistory: () => ({ mutate: vi.fn(), isPending: false }),
  usePlaylistOptions: () => ({ data: [], isPending: false, isError: false }),
  useAddToPlaylist: () => ({ mutate: vi.fn(), isPending: false }),
}));

import { startConfigSync } from '@/desktopConfigSync';
import { TrackMenu } from '@/components/music/TrackMenu';
import {
  adjustedLyricsPositionMs,
  adjustedLyricsSeekTargetSec,
  formatLyricsOffset,
  MAX_LYRICS_OFFSET_MS,
  MIN_LYRICS_OFFSET_MS,
  useLyricsSettings,
} from './settings';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  localStorage.clear();
  mockConfigGet.mockReset();
  mockConfigGet.mockResolvedValue({});
  mockConfigSet.mockClear();
  useLyricsSettings.setState({ offsetMs: 0 });
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  document.body.innerHTML = '';
  vi.restoreAllMocks();
});

describe('lyrics offset', () => {
  it('shifts lyric timestamps and seeks in the opposite direction while clamping to Android bounds', () => {
    expect(adjustedLyricsPositionMs(10_000, 1_500)).toBe(8_500);
    expect(adjustedLyricsPositionMs(10_000, -1_500)).toBe(11_500);
    expect(adjustedLyricsPositionMs(500, 2_000)).toBe(0);

    expect(adjustedLyricsSeekTargetSec(10_000, 1_500)).toBe(11.5);
    expect(adjustedLyricsSeekTargetSec(10_000, -1_500)).toBe(8.5);
    expect(adjustedLyricsSeekTargetSec(1_000, -3_000)).toBe(0);

    useLyricsSettings.getState().setOffsetMs(9_999);
    expect(useLyricsSettings.getState().offsetMs).toBe(MAX_LYRICS_OFFSET_MS);
    useLyricsSettings.getState().setOffsetMs(-9_999);
    expect(useLyricsSettings.getState().offsetMs).toBe(MIN_LYRICS_OFFSET_MS);

    expect(formatLyricsOffset(0)).toBe('+0.0 s');
    expect(formatLyricsOffset(1_500)).toBe('+1.5 s');
    expect(formatLyricsOffset(-700)).toBe('-0.7 s');
  });

  it('hydrates and persists lyrics.offsetMs into desktop config/settings.json', async () => {
    mockConfigGet.mockResolvedValue({ lyrics: { offsetMs: 1_200, preferSyllables: true } });
    const stop = startConfigSync();

    await vi.waitFor(() => {
      expect(useLyricsSettings.getState().offsetMs).toBe(1_200);
      expect(useLyricsSettings.getState().preferSyllables).toBe(true);
    });

    mockConfigSet.mockClear();
    useLyricsSettings.getState().setOffsetMs(-600);
    expect(mockConfigSet).toHaveBeenCalledWith({
      lyrics: expect.objectContaining({ offsetMs: -600 }),
    });
    stop?.();
  });

  it('opens Lyrics offset inside the now-playing three-dot menu and adjusts, persists, and resets offset', async () => {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const track = {
      videoId: 'song-offset-1',
      title: 'Timing Test',
      artists: [{ name: 'Artist', id: null }],
      album: null,
      durationSec: 180,
      explicit: false,
      thumbnail: null,
      index: null,
      plays: null,
    };

    act(() => {
      root.render(
        <QueryClientProvider client={queryClient}>
          <MemoryRouter>
            <TrackMenu track={track} variant="now-playing" />
          </MemoryRouter>
        </QueryClientProvider>,
      );
    });

    const trigger = host.querySelector('button[aria-haspopup="menu"]') as HTMLButtonElement;
    act(() => trigger.click());

    const row = Array.from(document.body.querySelectorAll('button')).find((b) => b.textContent?.includes('Lyrics offset'));
    expect(row).toBeTruthy();
    act(() => row!.click());

    const readout = () => document.body.querySelector('[data-testid="lyrics-offset-readout"]')?.textContent;
    expect(readout()).toBe('+0.0 s');

    const plusBtn = document.body.querySelector('button[aria-label="Increase lyrics offset"]') as HTMLButtonElement;
    const minusBtn = document.body.querySelector('button[aria-label="Decrease lyrics offset"]') as HTMLButtonElement;
    const resetBtn = Array.from(document.body.querySelectorAll('button')).find((b) => b.textContent === 'Reset') as HTMLButtonElement;

    expect(resetBtn.disabled).toBe(true);
    act(() => plusBtn.click());
    act(() => plusBtn.click());
    expect(readout()).toBe('+0.2 s');
    expect(useLyricsSettings.getState().offsetMs).toBe(200);
    expect(resetBtn.disabled).toBe(false);

    act(() => minusBtn.click());
    expect(readout()).toBe('+0.1 s');
    expect(useLyricsSettings.getState().offsetMs).toBe(100);

    act(() => resetBtn.click());
    expect(readout()).toBe('+0.0 s');
    expect(useLyricsSettings.getState().offsetMs).toBe(0);
    expect(resetBtn.disabled).toBe(true);
  });
});
