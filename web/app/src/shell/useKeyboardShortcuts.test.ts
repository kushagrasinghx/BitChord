// @vitest-environment happy-dom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const playerMocks = {
  nowPlaying: { videoId: 'abc' },
  volume: 0.5,
  togglePlay: vi.fn(),
  toggleMute: vi.fn(),
  setVolume: vi.fn((v: number) => {
    playerMocks.volume = v;
  }),
  next: vi.fn(),
  previous: vi.fn(),
};

const uiMocks = {
  fullScreen: false,
  sidePanel: null as 'lyrics' | 'up-next' | null,
  fullScreenPanel: null as 'lyrics' | 'queue' | null,
  setFullScreen: vi.fn((open: boolean) => {
    uiMocks.fullScreen = open;
  }),
  toggleSidePanel: vi.fn((panel: 'lyrics' | 'up-next') => {
    uiMocks.sidePanel = uiMocks.sidePanel === panel ? null : panel;
  }),
  closeSidePanel: vi.fn(() => {
    uiMocks.sidePanel = null;
  }),
  setFullScreenPanel: vi.fn((panel: 'lyrics' | 'queue' | null) => {
    uiMocks.fullScreenPanel = panel;
  }),
  revealVolume: vi.fn(),
};

vi.mock('@/state/player', () => ({
  usePlayer: {
    getState: () => playerMocks,
  },
}));

vi.mock('@/state/ui', () => ({
  useUi: {
    getState: () => uiMocks,
  },
}));

import { useKeyboardShortcuts } from './useKeyboardShortcuts';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function Harness() {
  useKeyboardShortcuts();
  return null;
}

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  playerMocks.nowPlaying = { videoId: 'abc' };
  playerMocks.volume = 0.5;
  playerMocks.togglePlay.mockClear();
  playerMocks.toggleMute.mockClear();
  playerMocks.setVolume.mockClear();
  playerMocks.next.mockClear();
  playerMocks.previous.mockClear();
  uiMocks.fullScreen = false;
  uiMocks.sidePanel = null;
  uiMocks.fullScreenPanel = null;
  uiMocks.setFullScreen.mockClear();
  uiMocks.toggleSidePanel.mockClear();
  uiMocks.closeSidePanel.mockClear();
  uiMocks.setFullScreenPanel.mockClear();

  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  act(() => {
    root.render(createElement(MemoryRouter, null, createElement(Harness)));
  });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
});

function press(key: string, init: KeyboardEventInit = {}, target: EventTarget = window) {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init });
  target.dispatchEvent(event);
  return event;
}

describe('useKeyboardShortcuts', () => {
  it('toggles play on Space anywhere outside inputs, including focused buttons', () => {
    press(' ');
    expect(playerMocks.togglePlay).toHaveBeenCalledTimes(1);

    const btn = document.createElement('button');
    host.append(btn);
    press(' ', { code: 'Space' }, btn);
    expect(playerMocks.togglePlay).toHaveBeenCalledTimes(2);

    const input = document.createElement('input');
    host.append(input);
    press(' ', {}, input);
    expect(playerMocks.togglePlay).toHaveBeenCalledTimes(2);
  });

  it('toggles fullscreen (F), mute (M), and lyrics panel / fullscreen lyrics (L)', () => {
    press('f');
    expect(uiMocks.setFullScreen).toHaveBeenCalledWith(true);

    press('L');
    expect(uiMocks.setFullScreenPanel).toHaveBeenCalledWith('lyrics');
    press('l');
    expect(uiMocks.setFullScreenPanel).toHaveBeenCalledWith(null);

    uiMocks.fullScreen = false;
    press('l');
    expect(uiMocks.toggleSidePanel).toHaveBeenCalledWith('lyrics');

    press('m');
    expect(playerMocks.toggleMute).toHaveBeenCalledTimes(1);
  });

  it('adjusts volume with Up/Down arrows and skips with Ctrl+Left/Right', () => {
    press('ArrowUp');
    expect(playerMocks.setVolume).toHaveBeenLastCalledWith(0.55);

    press('ArrowDown');
    expect(playerMocks.setVolume).toHaveBeenLastCalledWith(0.5);

    press('ArrowRight', { ctrlKey: true });
    expect(playerMocks.next).toHaveBeenCalledTimes(1);

    press('ArrowLeft', { ctrlKey: true });
    expect(playerMocks.previous).toHaveBeenCalledTimes(1);
  });
});
