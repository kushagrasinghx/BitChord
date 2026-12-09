// @vitest-environment happy-dom
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
import { act, createElement } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  REPEAT_ALL,
  REPEAT_OFF,
  REPEAT_ONE,
  type ConnectCommand,
  type ConnectPlaybackReport,
  type PublishedWindow,
} from '@bitchord/shared/connect';
import type { Track } from './data/music/types';

let lockedMock = false;
const publishedReports: ConnectPlaybackReport[] = [];
const commandListeners = new Set<(event: { command: ConnectCommand; window: PublishedWindow | null }) => void>();
const forceResyncMock = vi.fn();
const invalidateWindowMock = vi.fn();

vi.mock('@/party/useParty', () => ({
  controlsLocked: () => lockedMock,
}));

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    connect: {
      publish: (report: ConnectPlaybackReport) => publishedReports.push(report),
      forceResync: () => forceResyncMock(),
      invalidateWindow: () => invalidateWindowMock(),
      onCommand: (cb: (event: { command: ConnectCommand; window: PublishedWindow | null }) => void) => {
        commandListeners.add(cb);
        return () => commandListeners.delete(cb);
      },
    },
  },
}));

const {
  applyConnectCommand,
  captureConnectPlaybackReport,
  connectTrackToTrack,
  fromConnectRepeat,
  toConnectRepeat,
  useDesktopConnectSync,
} = await import('./desktopConnectSync');
const { connectPlayer, usePlayer } = await import('./state/player');

const trackA: Track = {
  videoId: 'vidA',
  title: 'Song A',
  artists: [{ name: 'Artist A', id: null }],
  album: { name: 'Album A', id: null },
  durationSec: 180,
  explicit: false,
  thumbnail: 'https://lh3.googleusercontent.com/abc=w120-h120',
  index: null,
  plays: null,
};

const trackB: Track = {
  ...trackA,
  videoId: 'vidB',
  title: 'Song B',
  durationSec: 210,
};

function Harness() {
  useDesktopConnectSync();
  return null;
}

describe('desktopConnectSync helpers', () => {
  beforeEach(() => {
    lockedMock = false;
    publishedReports.length = 0;
    commandListeners.clear();
    forceResyncMock.mockClear();
    invalidateWindowMock.mockClear();
    usePlayer.setState({
      queue: [
        { entryId: 'e1', track: trackA, tier: 'context', source: { title: 'Test', type: 'other' } },
        { entryId: 'e2', track: trackB, tier: 'context', source: { title: 'Test', type: 'other' } },
      ],
      index: 0,
      nowPlaying: {
        videoId: 'vidA',
        title: 'Song A',
        artist: 'Artist A',
        artworkUrl: null,
        durationSec: 180,
        streamInfo: null,
        stream: null,
      },
      status: 'playing',
      volume: 0.8,
      muted: false,
      repeat: 'all',
      shuffle: true,
    });
  });

  it('converts repeat modes and wire tracks accurately', () => {
    expect(toConnectRepeat('off')).toBe(REPEAT_OFF);
    expect(toConnectRepeat('one')).toBe(REPEAT_ONE);
    expect(toConnectRepeat('all')).toBe(REPEAT_ALL);
    expect(fromConnectRepeat(REPEAT_OFF)).toBe('off');
    expect(fromConnectRepeat(REPEAT_ONE)).toBe('one');
    expect(fromConnectRepeat(REPEAT_ALL)).toBe('all');

    const track = connectTrackToTrack({
      videoId: 'vidX',
      title: 'Title X',
      artist: 'First, Second',
      albumName: 'Album X',
      thumbnailUrl: 'https://example.com/art.jpg',
      durationMs: 195_400,
    });
    expect(track.videoId).toBe('vidX');
    expect(track.artists).toEqual([
      { name: 'First', id: null },
      { name: 'Second', id: null },
    ]);
    expect(track.album).toEqual({ name: 'Album X', id: null });
    expect(track.durationSec).toBe(195);
  });

  it('captures current playback report with fallback metadata duration and mute-aware volume', () => {
    const report = captureConnectPlaybackReport();
    expect(report.isPlaying).toBe(true);
    expect(report.durationMs).toBe(180_000);
    expect(report.volume).toBe(0.8);
    expect(report.repeatMode).toBe(REPEAT_ALL);
    expect(report.shuffle).toBe(true);
    expect(report.tracks.map((t) => t.videoId)).toEqual(['vidA', 'vidB']);

    usePlayer.setState({ muted: true });
    expect(captureConnectPlaybackReport().volume).toBe(0);
  });

  it('applies playback commands, respects Listen Together lock, and forces resync on stale window edits', () => {
    const playSpy = vi.spyOn(connectPlayer, 'play').mockImplementation(() => {});
    const pauseSpy = vi.spyOn(connectPlayer, 'pause').mockImplementation(() => {});
    const stopSpy = vi.spyOn(connectPlayer, 'stop').mockImplementation(() => {});
    const repeatSpy = vi.spyOn(connectPlayer, 'setRepeat').mockImplementation(() => {});
    const shuffleSpy = vi.spyOn(connectPlayer, 'setShuffle').mockImplementation(() => {});
    const replaceSpy = vi.spyOn(connectPlayer, 'replaceUpcomingSlice').mockImplementation(() => {});
    const jumpSpy = vi.spyOn(connectPlayer, 'jumpToIndex').mockResolvedValue();
    const seekSpy = vi.spyOn(usePlayer.getState(), 'seek').mockImplementation(() => {});
    const nextSpy = vi.spyOn(usePlayer.getState(), 'next').mockImplementation(() => {});
    const volSpy = vi.spyOn(usePlayer.getState(), 'setVolume').mockImplementation(() => {});

    const callbacks = { forceResync: forceResyncMock, invalidateWindow: invalidateWindowMock };
    const validWin: PublishedWindow = {
      revision: 4,
      start: 0,
      len: 2,
      totalLen: 2,
      currentIndex: 0,
      currentId: 'vidA',
      windowIds: ['vidA', 'vidB'],
    };

    applyConnectCommand({ action: 'play' }, validWin, callbacks);
    applyConnectCommand({ action: 'pause' }, validWin, callbacks);
    applyConnectCommand({ action: 'stop' }, validWin, callbacks);
    applyConnectCommand({ action: 'seek', positionMs: 42_500 }, validWin, callbacks);
    applyConnectCommand({ action: 'setVolume', volume: 0.4 }, validWin, callbacks);
    applyConnectCommand({ action: 'setRepeat', repeatMode: REPEAT_ONE }, validWin, callbacks);
    applyConnectCommand({ action: 'setShuffle', shuffle: false }, validWin, callbacks);
    expect(playSpy).toHaveBeenCalledTimes(1);
    expect(pauseSpy).toHaveBeenCalledTimes(1);
    expect(stopSpy).toHaveBeenCalledTimes(1);
    expect(seekSpy).toHaveBeenCalledWith(42.5);
    expect(volSpy).toHaveBeenCalledWith(0.4);
    expect(repeatSpy).toHaveBeenCalledWith('one');
    expect(shuffleSpy).toHaveBeenCalledWith(false);

    // Valid updateUpcoming
    applyConnectCommand(
      {
        action: 'updateUpcoming',
        windowRev: 4,
        tracks: [{ videoId: 'vidC', title: 'Song C', artist: 'Artist C' }],
      },
      validWin,
      callbacks,
    );
    expect(invalidateWindowMock).toHaveBeenCalledTimes(1);
    expect(replaceSpy).toHaveBeenCalledWith(1, 2, expect.any(Array), ['user']);

    // Stale updateUpcoming triggers forceResync instead of mutating queue
    applyConnectCommand(
      {
        action: 'updateUpcoming',
        windowRev: 3,
        tracks: [{ videoId: 'vidD', title: 'Song D', artist: 'Artist D' }],
      },
      validWin,
      callbacks,
    );
    expect(forceResyncMock).toHaveBeenCalledTimes(1);
    expect(replaceSpy).toHaveBeenCalledTimes(1);

    // Valid jumpTo vs unresolvable jumpTo
    applyConnectCommand({ action: 'jumpTo', videoId: 'vidB', index: 1, positionMs: 1000, play: true }, validWin, callbacks);
    expect(jumpSpy).toHaveBeenCalledWith(1, 1, true);
    applyConnectCommand({ action: 'jumpTo', videoId: 'missing', index: 1, positionMs: 0, play: true }, validWin, callbacks);
    expect(forceResyncMock).toHaveBeenCalledTimes(2);

    // When Listen Together locks controls, queue/seek/next are ignored while stop degrades to pause
    lockedMock = true;
    applyConnectCommand({ action: 'next' }, validWin, callbacks);
    applyConnectCommand({ action: 'seek', positionMs: 1000 }, validWin, callbacks);
    applyConnectCommand({ action: 'stop' }, validWin, callbacks);
    expect(nextSpy).not.toHaveBeenCalled();
    expect(seekSpy).toHaveBeenCalledTimes(1);
    expect(stopSpy).toHaveBeenCalledTimes(1);
    expect(pauseSpy).toHaveBeenCalledTimes(2);

    playSpy.mockRestore();
    pauseSpy.mockRestore();
    stopSpy.mockRestore();
    repeatSpy.mockRestore();
    shuffleSpy.mockRestore();
    replaceSpy.mockRestore();
    jumpSpy.mockRestore();
    seekSpy.mockRestore();
    nextSpy.mockRestore();
    volSpy.mockRestore();
  });
});

describe('useDesktopConnectSync', () => {
  let container: HTMLDivElement;
  let root: ReturnType<typeof createRoot>;

  beforeEach(() => {
    publishedReports.length = 0;
    commandListeners.clear();
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
  });

  it('publishes initial playback report on mount and republishes on player state changes and incoming commands', async () => {
    const pauseSpy = vi.spyOn(connectPlayer, 'pause').mockImplementation(() => {});

    await act(async () => {
      root.render(createElement(Harness));
    });
    expect(publishedReports.length).toBeGreaterThanOrEqual(1);

    const beforeChange = publishedReports.length;
    await act(async () => {
      usePlayer.setState({ shuffle: false });
    });
    expect(publishedReports.length).toBeGreaterThan(beforeChange);
    expect(publishedReports.at(-1)?.shuffle).toBe(false);

    const beforeCmd = publishedReports.length;
    for (const listener of commandListeners) {
      listener({ command: { action: 'pause' }, window: null });
    }
    expect(pauseSpy).toHaveBeenCalledTimes(1);
    expect(publishedReports.length).toBeGreaterThan(beforeCmd);

    pauseSpy.mockRestore();
  });
});
