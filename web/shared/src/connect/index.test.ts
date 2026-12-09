import { describe, expect, it } from 'vitest';
import {
  ACTION_JUMP_TO,
  ACTION_LOAD_QUEUE,
  ACTION_NEXT,
  ACTION_PAUSE,
  ACTION_PLAY,
  ACTION_PREVIOUS,
  ACTION_SEEK,
  ACTION_SET_REPEAT,
  ACTION_SET_SHUFFLE,
  ACTION_SET_VOLUME,
  ACTION_STOP,
  ACTION_TOGGLE_PLAY_PAUSE,
  ACTION_UPDATE_UPCOMING,
  buildPairingLink,
  computeQueueWindow,
  FRAME_CONTROL,
  isValidPin,
  normalizeCustomPin,
  normalizeRepeatMode,
  parseControlFrame,
  REPEAT_ALL,
  REPEAT_OFF,
  REPEAT_ONE,
  resolveJumpTarget,
  sanitizeConnectTrack,
  validateUpcomingWindowEdit,
  type PublishedWindow,
} from './index';

describe('shared connect helpers', () => {
  it('validates and normalizes 4-to-6 digit PINs', () => {
    expect(isValidPin('1234')).toBe(true);
    expect(isValidPin('004219')).toBe(true);
    expect(isValidPin('123')).toBe(false);
    expect(isValidPin('1234567')).toBe(false);
    expect(isValidPin('12a4')).toBe(false);

    expect(normalizeCustomPin(' 48-29 10 ')).toBe('482910');
    expect(normalizeCustomPin('123')).toBeNull();
    expect(normalizeCustomPin('1234567')).toBeNull();
  });

  it('normalizes repeat modes case-insensitively', () => {
    expect(normalizeRepeatMode('one')).toBe(REPEAT_ONE);
    expect(normalizeRepeatMode(' ALL ')).toBe(REPEAT_ALL);
    expect(normalizeRepeatMode('off')).toBe(REPEAT_OFF);
    expect(normalizeRepeatMode('unknown')).toBe(REPEAT_OFF);
    expect(normalizeRepeatMode(null)).toBe(REPEAT_OFF);
  });

  it('builds URL-encoded bitchord-connect://pair links', () => {
    const link = buildPairingLink('192.168.1.42', 17420, '482910', 'dev-1', 'My Living Room PC');
    expect(link).toBe('bitchord-connect://pair?host=192.168.1.42&port=17420&pin=482910&id=dev-1&name=My%20Living%20Room%20PC');
  });

  it('sanitizes tracks and drops entries without a videoId', () => {
    expect(sanitizeConnectTrack(null)).toBeNull();
    expect(sanitizeConnectTrack({ videoId: '   ', title: 'No ID' })).toBeNull();
    expect(
      sanitizeConnectTrack({
        videoId: ' abc12345678 ',
        title: 'Song',
        artist: 'Artist',
        albumName: ' ',
        thumbnailUrl: 'https://img.example/a.jpg',
        durationMs: 185400.4,
        fromAutoplay: true,
      }),
    ).toEqual({
      videoId: 'abc12345678',
      title: 'Song',
      artist: 'Artist',
      albumName: null,
      thumbnailUrl: 'https://img.example/a.jpg',
      durationMs: 185400,
      isVideo: false,
      fromAutoplay: true,
    });
  });

  it('parses all 13 control actions and rejects malformed frames', () => {
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_PLAY })).toEqual({ action: 'play' });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_PAUSE })).toEqual({ action: 'pause' });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_TOGGLE_PLAY_PAUSE })).toEqual({
      action: 'togglePlayPause',
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_STOP })).toEqual({ action: 'stop' });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_NEXT })).toEqual({ action: 'next' });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_PREVIOUS })).toEqual({ action: 'previous' });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SEEK, positionMs: -50 })).toEqual({
      action: 'seek',
      positionMs: 0,
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SEEK, positionMs: 12345.7 })).toEqual({
      action: 'seek',
      positionMs: 12346,
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SET_VOLUME, volume: 1.5 })).toEqual({
      action: 'setVolume',
      volume: 1,
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SET_VOLUME })).toBeNull();
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SET_REPEAT, repeatMode: 'one' })).toEqual({
      action: 'setRepeat',
      repeatMode: REPEAT_ONE,
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SET_REPEAT })).toBeNull();
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SET_SHUFFLE, shuffle: true })).toEqual({
      action: 'setShuffle',
      shuffle: true,
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_SET_SHUFFLE })).toBeNull();

    expect(
      parseControlFrame({
        type: FRAME_CONTROL,
        action: ACTION_LOAD_QUEUE,
        tracks: [{ videoId: 'v1', title: 'One', artist: 'A' }],
        index: 0,
        positionMs: 3000,
        play: false,
        repeatMode: 'ALL',
      }),
    ).toEqual({
      action: 'loadQueue',
      tracks: [
        {
          videoId: 'v1',
          title: 'One',
          artist: 'A',
          albumName: null,
          thumbnailUrl: null,
          durationMs: null,
          isVideo: false,
          fromAutoplay: false,
        },
      ],
      index: 0,
      positionMs: 3000,
      play: false,
      repeatMode: REPEAT_ALL,
    });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_LOAD_QUEUE, tracks: [] })).toBeNull();

    expect(
      parseControlFrame({
        type: FRAME_CONTROL,
        action: ACTION_UPDATE_UPCOMING,
        tracks: [{ videoId: 'v2', title: 'Two', artist: 'B' }],
        windowRev: 7,
      }),
    ).toMatchObject({ action: 'updateUpcoming', windowRev: 7 });

    expect(
      parseControlFrame({
        type: FRAME_CONTROL,
        action: ACTION_JUMP_TO,
        videoId: 'v3',
        index: 2,
        positionMs: 500,
        play: true,
      }),
    ).toEqual({ action: 'jumpTo', videoId: 'v3', index: 2, positionMs: 500, play: true });
    expect(parseControlFrame({ type: FRAME_CONTROL, action: ACTION_JUMP_TO })).toBeNull();
    expect(parseControlFrame({ type: FRAME_CONTROL, action: 'unknownAction' })).toBeNull();
  });

  it('windows queues > 100 items with 15 items of history', () => {
    const small = computeQueueWindow(['a', 'b', 'c'], 1, 100);
    expect(small).toEqual({ start: 0, items: ['a', 'b', 'c'], adjustedIndex: 1 });

    const large = Array.from({ length: 150 }, (_, i) => `t${i}`);
    const win = computeQueueWindow(large, 40, 100);
    expect(win.start).toBe(25);
    expect(win.items).toHaveLength(100);
    expect(win.adjustedIndex).toBe(15);
    expect(win.items[win.adjustedIndex]).toBe('t40');
  });

  it('validates updateUpcoming edits and rejects stale revisions or diverged queues', () => {
    const live = ['a', 'b', 'c', 'd', 'e'];
    const win: PublishedWindow = {
      revision: 3,
      start: 1,
      len: 3,
      totalLen: 5,
      currentIndex: 2,
      currentId: 'c',
      windowIds: ['b', 'c', 'd'],
    };

    expect(validateUpcomingWindowEdit(live, 2, win, 3)).toEqual({ replaceStart: 3, replaceEnd: 4 });
    expect(validateUpcomingWindowEdit(live, 2, win, 2)).toBeNull();
    expect(validateUpcomingWindowEdit(live, 2, win, undefined)).toBeNull();
    expect(validateUpcomingWindowEdit(live, 1, win, 3)).toBeNull();
    expect(validateUpcomingWindowEdit(['a', 'b', 'X', 'd', 'e'], 2, win, 3)).toBeNull();
    expect(validateUpcomingWindowEdit(['a', 'b', 'c', 'd'], 2, win, 3)).toBeNull();
  });

  it('resolves jumpTo targets across windowed indices and guards index-only jumps', () => {
    const live = ['t0', 't1', 't2', 't3', 't4'];
    const win: PublishedWindow = {
      revision: 1,
      start: 1,
      len: 3,
      totalLen: 5,
      currentIndex: 2,
      currentId: 't2',
      windowIds: ['t1', 't2', 't3'],
    };

    // Exact index + videoId inside window
    expect(resolveJumpTarget(live, win, 't3', 2)).toBe(3);
    // Shifted videoId inside window
    expect(resolveJumpTarget(live, win, 't1', 2)).toBe(1);
    // Fallback to videoId outside window
    expect(resolveJumpTarget(live, win, 't4', 0)).toBe(4);
    // Index-only allowed when window still matches live
    expect(resolveJumpTarget(live, win, '', 2)).toBe(3);
    // Index-only rejected when live queue diverged
    expect(resolveJumpTarget(['t0', 'X', 't2', 't3', 't4'], win, '', 2)).toBeNull();
  });
});
