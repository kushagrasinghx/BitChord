// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { create } from 'zustand';

const pauseMock = vi.fn();
const ended = new Set<() => void>();

interface MockPlayerState {
  index: number;
  queue: Array<{ entryId: string }>;
  nowPlaying: { videoId: string } | null;
  status: string;
  pause: () => void;
}

const player = create<MockPlayerState>()(() => ({
  index: 0,
  queue: [{ entryId: 'e1' }, { entryId: 'e2' }],
  nowPlaying: { videoId: 'track-1' },
  status: 'playing',
  pause: pauseMock,
}));

vi.mock('@/state/player', () => ({
  usePlayer: player,
  onTrackEnded: (listener: () => void) => {
    ended.add(listener);
    return () => ended.delete(listener);
  },
}));

const { useSleepTimer } = await import('./sleepTimer');

describe('sleepTimer', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    pauseMock.mockReset();
    ended.clear();
    player.setState({
      index: 0,
      queue: [{ entryId: 'e1' }, { entryId: 'e2' }],
      nowPlaying: { videoId: 'track-1' },
      status: 'playing',
    });
    useSleepTimer.getState().cancel();
  });

  afterEach(() => {
    useSleepTimer.getState().cancel();
    vi.useRealTimers();
  });

  it('counts down a timed preset and calls pause when it expires', () => {
    useSleepTimer.getState().set(15);
    expect(useSleepTimer.getState().mode).toBe('timed');
    expect(useSleepTimer.getState().preset).toBe(15);
    expect(useSleepTimer.getState().remainingSec).toBe(900);

    vi.advanceTimersByTime(60_000);
    expect(useSleepTimer.getState().remainingSec).toBe(840);
    expect(pauseMock).not.toHaveBeenCalled();

    vi.advanceTimersByTime(840_000);
    expect(pauseMock).toHaveBeenCalledTimes(1);
    expect(useSleepTimer.getState().mode).toBeNull();
    expect(useSleepTimer.getState().remainingSec).toBeNull();
  });

  it('does not pause when cancelled before expiration', () => {
    useSleepTimer.getState().set(15);
    vi.advanceTimersByTime(5_000);
    useSleepTimer.getState().cancel();

    vi.advanceTimersByTime(1_000_000);
    expect(pauseMock).not.toHaveBeenCalled();
    expect(useSleepTimer.getState().mode).toBeNull();
  });

  it('pauses at end-of-track on natural ended event (including repeat-one)', () => {
    useSleepTimer.getState().set('end-of-track');
    expect(useSleepTimer.getState().mode).toBe('end-of-track');

    ended.forEach((listener) => listener());
    expect(pauseMock).toHaveBeenCalledTimes(1);
    expect(useSleepTimer.getState().mode).toBeNull();
  });

  it('ignores index shifts when entryId is unchanged, and pauses when track changes', () => {
    player.setState({
      index: 1,
      queue: [{ entryId: 'e0' }, { entryId: 'e1' }, { entryId: 'e2' }],
      nowPlaying: { videoId: 'track-1' },
    });
    useSleepTimer.getState().set('end-of-track');

    // Pruned earlier track: index moves 1 -> 0, but entryId stays 'e1'.
    player.setState({
      index: 0,
      queue: [{ entryId: 'e1' }, { entryId: 'e2' }],
    });
    expect(pauseMock).not.toHaveBeenCalled();

    // Advance to next track (e.g. crossfade / AutoMix handoff): entryId changes 'e1' -> 'e2'.
    player.setState({
      index: 1,
      nowPlaying: { videoId: 'track-2' },
    });
    expect(pauseMock).toHaveBeenCalledTimes(1);
    expect(useSleepTimer.getState().mode).toBeNull();
  });

  it('clears prior end-of-track listener when switching to timed mode', () => {
    useSleepTimer.getState().set('end-of-track');
    useSleepTimer.getState().set(30);

    ended.forEach((listener) => listener());
    expect(pauseMock).not.toHaveBeenCalled();
    expect(useSleepTimer.getState().mode).toBe('timed');
    expect(useSleepTimer.getState().preset).toBe(30);
  });
});
