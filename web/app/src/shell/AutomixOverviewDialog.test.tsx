// @vitest-environment happy-dom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Track } from '@/data/music/types';
import type { TrackAnalysis } from '@/playback/automix/analysis/types';
import {
  buildMixTransitionView,
  buildMixWaveformBands,
  camelotBadge,
  wavePaletteFromPixels,
} from '@/playback/automix/mixOverview';
import { analyzer } from '@/playback/automix';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';

const { mockToast } = vi.hoisted(() => ({ mockToast: vi.fn() }));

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

vi.mock('@/addons/store', () => ({
  ensureAddonsLoaded: vi.fn().mockResolvedValue(undefined),
  useAddons: (selector: (s: { playFromAddons: boolean; sources: unknown[] }) => unknown) =>
    selector({ playFromAddons: false, sources: [] }),
}));

vi.mock('@/state/toast', () => ({
  toast: (...args: unknown[]) => mockToast(...args),
  copyText: vi.fn().mockResolvedValue(true),
}));

import { TrackMenu } from '@/components/music/TrackMenu';
import { AutomixOverviewDialog } from './AutomixOverviewDialog';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function makeTrack(id: string, title: string, artist: string, durationSec: number): Track {
  return {
    videoId: id,
    title,
    artists: [{ name: artist, id: `art-${id}` }],
    album: { name: 'Album', id: `alb-${id}` },
    durationSec,
    explicit: false,
    thumbnail: null,
    index: null,
    plays: null,
  };
}

function makeAnalysis(id: string, bpm: number, camelotNum: number, letter: 'A' | 'B', durationSec = 200): TrackAnalysis {
  return {
    fileKey: id,
    path: `youtube:${id}`,
    tags: { title: id, artist: 'Artist' },
    durationSec,
    bpm,
    beatIntervalSec: 60 / bpm,
    firstDownbeatSec: 0.5,
    gridConfidence: 0.9,
    camelot: { num: camelotNum, letter },
    keyName: null,
    keyConfidence: 0.9,
    energy: 0.7,
    energyCurve: [0.8, 0.8],
    introEndSec: 16,
    outroStartSec: durationSec - 24,
    analysisVersion: 8,
  };
}

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  mockToast.mockClear();
  useUi.setState({ automixOverviewOpen: false, audioPipelineOpen: false });
  usePlayer.setState({
    queue: [],
    index: -1,
    repeat: 'off',
    automix: false,
    automixBars: 16,
    automixState: null,
    nowPlaying: null,
  });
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

describe('AutomixOverviewDialog', () => {
  it('computes 3-band normalized waveforms, Camelot badges, grey-cover palette, and transition layout', () => {
    const sr = 8000;
    const pcm = new Float32Array(sr * 4);
    for (let i = 0; i < pcm.length; i++) {
      pcm[i] = Math.sin((2 * Math.PI * 80 * i) / sr) + 0.5 * Math.sin((2 * Math.PI * 1000 * i) / sr);
    }
    const bands = buildMixWaveformBands(pcm, sr, 0.5, 3.5, 120)!;
    expect(bands.low.length).toBe(120);
    expect(Math.max(...bands.low)).toBeCloseTo(1, 4);
    expect(Math.max(...bands.mid)).toBeCloseTo(0.82, 4);

    expect(camelotBadge({ num: 4, letter: 'A' })?.code).toBe('4A');
    expect(camelotBadge(null, 'C major')?.code).toBe('8B');

    const grey = wavePaletteFromPixels(new Uint8ClampedArray([120, 120, 120, 255, 40, 40, 40, 255]));
    expect(grey).toEqual({ low: '#7D7D86', mid: '#B9B9C2', high: '#F2F2F5' });

    const outTrack = makeTrack('t-out', 'Midnight City', 'M83', 240);
    const inTrack = makeTrack('t-in', 'After Hours', 'The Weeknd', 260);
    const view = buildMixTransitionView({
      outTrack,
      inTrack,
      outAnalysis: makeAnalysis('t-out', 105, 8, 'B', 240),
      inAnalysis: makeAnalysis('t-in', 108, 9, 'B', 260),
      automixState: null,
      automixBars: 16,
    })!;
    expect(view.beats).toBe(64);
    expect(view.outgoing.bpm).toBe(105);
    expect(view.outgoing.camelot?.code).toBe('8B');
    expect(view.incoming.camelot?.code).toBe('9B');
    expect(view.bassSwapAt).toBe(0.5);
    expect(view.fadeOut.length).toBe(64);
  });

  it('opens AutomixOverviewDialog (not AudioPipeline) from TrackMenu "Automix overview" and shows both decks', () => {
    const t1 = makeTrack('v-out-1', 'Starboy', 'The Weeknd', 230);
    const t2 = makeTrack('v-in-2', 'Blinding Lights', 'The Weeknd', 200);
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });

    vi.spyOn(analyzer, 'get').mockImplementation((id) => {
      if (id === t1.videoId) return makeAnalysis(t1.videoId, 186, 8, 'A', 230);
      if (id === t2.videoId) return makeAnalysis(t2.videoId, 171, 4, 'A', 200);
      return null;
    });
    vi.spyOn(analyzer, 'request').mockImplementation(() => {});
    vi.spyOn(analyzer, 'audioBytes').mockResolvedValue(new ArrayBuffer(0));

    usePlayer.setState({
      automix: true,
      automixBars: 16,
      queue: [
        { entryId: '1', track: t1, tier: 'context', source: null },
        { entryId: '2', track: t2, tier: 'context', source: null },
      ],
      index: 0,
      nowPlaying: {
        videoId: t1.videoId,
        title: t1.title,
        artist: 'The Weeknd',
        artworkUrl: null,
        durationSec: 230,
        streamInfo: null,
        stream: null,
      },
    });

    act(() => {
      root.render(
        <QueryClientProvider client={queryClient}>
          <MemoryRouter>
            <TrackMenu track={t1} variant="now-playing" />
            <AutomixOverviewDialog />
          </MemoryRouter>
        </QueryClientProvider>,
      );
    });

    const trigger = host.querySelector('button[aria-haspopup="menu"]') as HTMLButtonElement;
    act(() => trigger.click());

    const automixRow = Array.from(document.body.querySelectorAll('button')).find((b) =>
      b.textContent?.includes('Automix overview'),
    );
    expect(automixRow).toBeTruthy();
    act(() => automixRow!.click());

    expect(useUi.getState().automixOverviewOpen).toBe(true);
    expect(useUi.getState().audioPipelineOpen).toBe(false);

    const dialog = document.body.querySelector('[data-automix-overview]');
    expect(dialog).not.toBeNull();
    expect(dialog!.textContent).toContain('Starboy');
    expect(dialog!.textContent).toContain('Blinding Lights');
    expect(dialog!.textContent).toContain('186 bpm');
    expect(dialog!.textContent).toContain('171 bpm');
    expect(dialog!.textContent).toContain('8A');
    expect(dialog!.textContent).toContain('4A');
    expect(dialog!.textContent).toContain('16 Bars');
    expect(dialog!.querySelector('canvas')).not.toBeNull();

    // Pressing Escape dismisses cleanly.
    act(() => {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    });
    expect(useUi.getState().automixOverviewOpen).toBe(false);
    expect(document.body.querySelector('[data-automix-overview]')).toBeNull();
  });
});
