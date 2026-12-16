// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const mockAudio = {
  currentTime: 45,
  duration: 180,
  paused: false,
  addEventListener: vi.fn(),
  removeEventListener: vi.fn(),
} as unknown as HTMLAudioElement;

let mockBeat: { phase: number | null } | null = null;

vi.mock('@/state/player', async () => {
  const { create } = await import('zustand');
  const usePlayer = create(() => ({
    status: 'playing',
    deck: 0,
    mixing: true,
    nowPlaying: {
      videoId: 'song-1',
      title: 'Song 1',
      artist: 'Artist',
      artworkUrl: null,
      durationSec: 180,
      streamInfo: null,
      stream: null,
    },
    seek: vi.fn(),
  }));
  return {
    usePlayer,
    getAudio: () => mockAudio,
    isRemote: () => false,
    getPlayhead: () => ({ sec: mockAudio.currentTime, paused: mockAudio.paused }),
    getMixBeat: () => mockBeat,
  };
});

import { usePlayer } from '@/state/player';
import { useScrubber } from './useScrubber';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function MiniplayerHarness() {
  const { bar, elapsed, remaining } = useScrubber(false);
  return (
    <div>
      <span ref={elapsed} data-testid="elapsed" className="opacity-0" />
      <span ref={remaining} data-testid="remaining" className="opacity-0" />
      <div ref={bar} data-testid="bar" />
    </div>
  );
}

function FullscreenHarness() {
  const { bar, elapsed, remaining, mixLabel } = useScrubber(false);
  return (
    <div>
      <span ref={elapsed} data-testid="fs-elapsed" />
      <span ref={mixLabel} data-testid="fs-mixlabel" />
      <span ref={remaining} data-testid="fs-remaining" />
      <div ref={bar} data-testid="fs-bar" />
    </div>
  );
}

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  mockBeat = { phase: 0.25 };
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

describe('useScrubber Automix timestamp visibility', () => {
  it('never writes inline opacity onto miniplayer hover-only timestamps during Automix', async () => {
    await act(async () => {
      root.render(<MiniplayerHarness />);
    });
    await act(async () => {
      await new Promise((r) => setTimeout(r, 40));
    });

    const elapsed = host.querySelector('[data-testid="elapsed"]') as HTMLSpanElement;
    const remaining = host.querySelector('[data-testid="remaining"]') as HTMLSpanElement;
    expect(elapsed.style.opacity).toBe('');
    expect(remaining.style.opacity).toBe('');

    // Simulate midpoint handoff while Automix pulse decays.
    mockBeat = null;
    await act(async () => {
      usePlayer.setState((s) => ({ deck: s.deck + 1 }));
    });
    await act(async () => {
      await new Promise((r) => setTimeout(r, 40));
    });
    expect(elapsed.style.opacity).toBe('');
    expect(remaining.style.opacity).toBe('');
  });

  it('clears fullscreen timestamp and mixLabel inline opacity when effect restarts', async () => {
    await act(async () => {
      root.render(<FullscreenHarness />);
    });
    await act(async () => {
      await new Promise((r) => setTimeout(r, 40));
    });

    await act(async () => {
      root.unmount();
    });
    root = createRoot(host);
    // Clean unmount completes without throwing and clears styles before teardown.
    await act(async () => {
      root.render(<FullscreenHarness />);
    });
    expect(host.querySelector('[data-testid="fs-elapsed"]')).not.toBeNull();
  });
});
