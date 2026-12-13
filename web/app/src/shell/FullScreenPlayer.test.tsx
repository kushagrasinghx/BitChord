// @vitest-environment happy-dom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { QueueEntry } from '@/playback/queue/timeline';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { FullScreenPlayer } from './FullScreenPlayer';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

// The backdrop's canvas work belongs to MeshBackdrop.test.tsx; here it stays out of the way.
vi.mock('./MeshBackdrop', () => ({ MeshBackdrop: () => null }));

let host: HTMLDivElement;
let root: Root;

const track = {
  videoId: 'wesper-port-smoke',
  title: 'Midnight City',
  artist: 'M83',
  artworkUrl: 'https://example.com/art.jpg',
  durationSec: 243,
  streamInfo: null,
  stream: null,
};

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  act(() => {
    usePlayer.setState({ nowPlaying: track, status: 'playing', queue: [], index: 0 });
    useUi.setState({ fullScreen: true, fullScreenPhase: 'open', fullScreenPanel: null });
  });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  act(() => {
    usePlayer.setState({ nowPlaying: null, status: 'idle', queue: [], index: -1 });
    useUi.setState({ fullScreen: false, fullScreenPhase: 'closed', fullScreenPanel: null });
  });
  vi.restoreAllMocks();
});

const renderPlayer = () => {
  const client = new QueryClient();
  act(() => {
    root.render(
      <QueryClientProvider client={client}>
        <MemoryRouter>
          <FullScreenPlayer />
        </MemoryRouter>
      </QueryClientProvider>,
    );
  });
};

describe('FullScreenPlayer wesper look', () => {
  it('bleeds the cover in from the left under a vignette', () => {
    renderPlayer();
    const side = host.querySelector('.wfs-art-side') as HTMLElement | null;
    expect(side).not.toBeNull();
    expect(side?.querySelector('div')?.style.backgroundImage).toContain('https://example.com/art.jpg');
    expect(host.querySelector('.wfs-vignette')).not.toBeNull();
  });

  it('renders no artwork card, keeping only the background bleed', () => {
    renderPlayer();
    expect(host.querySelector('[data-wfs-artbox]')).toBeNull();
    expect(host.querySelector('.wfs-tilt')).toBeNull();
    expect(host.querySelector('.wfs-shine')).toBeNull();
    expect(host.querySelector('.wfs-art-side')).not.toBeNull();
  });

  it('pins the player stack to the bottom', () => {
    act(() => {
      useUi.setState({ fullScreenPanel: 'queue' });
    });
    renderPlayer();
    const grid = host.querySelector('[data-lyrics]') as HTMLElement | null;
    expect(grid?.className).toContain('items-end');
    // A tall side panel must not stretch the row past the viewport.
    expect(grid?.className).toContain('grid-rows-[minmax(0,1fr)]');
    expect(grid?.className).toContain('pb-24');
  });

  it('keeps the transport row compact', () => {
    renderPlayer();
    const play = host.querySelector('button[aria-label="Pause"]') as HTMLElement | null;
    expect(play?.className).toContain('size-14');
    const lyrics = host.querySelector('button[aria-label="Lyrics"]') as HTMLElement | null;
    expect(lyrics?.className).toContain('size-9');
    const row = play?.closest('div')?.parentElement as HTMLElement | null;
    expect(row?.className).toContain('gap-5');
  });

  it('centers the track names at the wesper type scale', () => {
    renderPlayer();
    expect(host.textContent).toContain('Midnight City');
    expect(host.textContent).toContain('M83');
    const matches = Array.from(host.querySelectorAll('[data-fs-controls] *')).filter(
      (el) => el.textContent === 'Midnight City',
    ) as HTMLElement[];
    const title = matches[matches.length - 1];
    expect(title?.className).toContain('font-bold');
  });

  it('flanks the seek line with its times and fills the play button', () => {
    renderPlayer();
    expect(host.querySelector('.wfs-progress')).not.toBeNull();
    const play = host.querySelector('button[aria-label="Pause"]') as HTMLElement | null;
    expect(play).not.toBeNull();
    expect(play?.className).toContain('text-white');
    expect(play?.className).not.toContain('bg-white');
    expect(play?.className).not.toContain('wfs-chip');
  });

  it('hides the artwork when Up Next opens and widens its column', () => {
    act(() => {
      useUi.setState({ fullScreenPanel: 'queue' });
    });
    renderPlayer();
    expect(host.querySelector('[data-wfs-artbox]')).toBeNull();
    expect(host.querySelector('.wfs-tilt')).toBeNull();
    expect(host.querySelector('section[aria-label="Up Next"]')).not.toBeNull();
    const grid = host.querySelector('[data-lyrics]') as HTMLElement | null;
    expect(grid?.className).toContain('minmax(0,44vw)');
    expect(grid?.className).not.toContain('minmax(0,29rem)');
  });

  it('renders roomy Up Next rows with bigger type and artwork', () => {
    act(() => {
      usePlayer.setState({
        queue: [
          { entryId: 'e0', tier: 'user', track: { videoId: 'a', title: 'A' } },
          {
            entryId: 'e1',
            tier: 'user',
            track: {
              videoId: track.videoId,
              title: track.title,
              artists: [{ name: 'M83' }],
              durationSec: 243,
              thumbnail: null,
            },
          },
        ] as unknown as QueueEntry[],
        index: 0,
      });
      useUi.setState({ fullScreenPanel: 'queue' });
    });
    renderPlayer();
    const row = host.querySelector('section[aria-label="Up Next"] li') as HTMLElement | null;
    expect(row).not.toBeNull();
    expect(row?.className).toContain('h-[72px]');
    expect(row?.textContent).toContain('Midnight City');
    const title = row?.querySelector('span') as HTMLElement | null;
    expect(title?.className).toContain('type-title-3-emphasized');
    const panel = host.querySelector('section[aria-label="Up Next"]') as HTMLElement | null;
    const scroller = Array.from(panel?.querySelectorAll('div') ?? []).find((el) =>
      (el as HTMLElement).className.includes('overflow-y-auto'),
    ) as HTMLElement | undefined;
    expect(scroller?.className).toContain('[scrollbar-width:none]');
  });

  it('seats lyrics and more-options in the transport row', () => {
    act(() => {
      usePlayer.setState({
        queue: [{ track: { videoId: track.videoId, title: track.title } } as unknown as QueueEntry],
        index: 0,
      });
    });
    renderPlayer();
    expect(host.querySelector('.flex button[aria-label="Lyrics"]')).not.toBeNull();
    expect(host.querySelector('button[aria-label="More options for Midnight City"]')).not.toBeNull();
    expect(host.querySelector('button[data-fs-corner][aria-label="Lyrics"]')).toBeNull();
    const play = host.querySelector('button[aria-label="Pause"]') as HTMLElement | null;
    const row = play?.closest('div')?.parentElement as HTMLElement | null;
    expect(row?.firstElementChild?.getAttribute('aria-label')).toBe('Lyrics');
    expect(row?.lastElementChild?.getAttribute('aria-label')).toBe('More options for Midnight City');
    const shuffle = host.querySelector('button[aria-label="Shuffle"]') as HTMLElement | null;
    expect(shuffle?.className).not.toContain('wfs-chip');
    expect(shuffle?.className).not.toContain('wfs-dot');
  });

  it('rings the speaker with the circular volume level', () => {
    renderPlayer();
    const ring = host.querySelector('.wfs-ring-progress') as SVGCircleElement | null;
    expect(ring).not.toBeNull();
    const slider = host.querySelector('[role="slider"][aria-label="Volume"]');
    expect(slider?.getAttribute('aria-valuenow')).toBe('100');
    expect(ring?.getAttribute('stroke-dashoffset')).toBe('0');
  });
});
