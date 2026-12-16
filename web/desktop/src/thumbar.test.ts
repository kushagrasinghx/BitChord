import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const themeListeners = new Set<() => void>();
const nativeThemeMock = {
  shouldUseDarkColors: true,
  on: (event: string, fn: () => void) => {
    if (event === 'updated') themeListeners.add(fn);
  },
  removeListener: (event: string, fn: () => void) => {
    if (event === 'updated') themeListeners.delete(fn);
  },
};

vi.mock('electron', () => ({
  nativeImage: {
    createFromBitmap: (buf: Buffer, opts: { width: number; height: number }) => ({ buf, ...opts }),
  },
  nativeTheme: nativeThemeMock,
}));

const { normalizeThumbarState, renderThumbarBitmap, setUpThumbar, THUMBAR_ICON_SIZE } = await import('./thumbar');

describe('thumbar', () => {
  const originalPlatform = process.platform;

  beforeEach(() => {
    vi.useFakeTimers();
    nativeThemeMock.shouldUseDarkColors = true;
    themeListeners.clear();
  });

  afterEach(() => {
    vi.useRealTimers();
    Object.defineProperty(process, 'platform', { value: originalPlatform, configurable: true });
  });

  it('rasterizes 32x32 premultiplied BGRA glyphs for dark and light taskbars', () => {
    for (const glyph of [
      'shuffleOff',
      'shuffleOn',
      'previous',
      'play',
      'pause',
      'next',
      'repeatOff',
      'repeatAll',
      'repeatOne',
    ] as const) {
      const darkBuf = renderThumbarBitmap(glyph, true);
      const lightBuf = renderThumbarBitmap(glyph, false);
      expect(darkBuf.length).toBe(THUMBAR_ICON_SIZE * THUMBAR_ICON_SIZE * 4);
      expect(lightBuf.length).toBe(THUMBAR_ICON_SIZE * THUMBAR_ICON_SIZE * 4);
      // Top-left corner pixel stays transparent.
      expect(darkBuf[3]).toBe(0);

      let maxAlpha = 0;
      let darkPeakChannel = 0;
      let lightPeakChannel = 255;
      for (let i = 0; i < darkBuf.length; i += 4) {
        if ((darkBuf[i + 3] ?? 0) > maxAlpha) {
          maxAlpha = darkBuf[i + 3] ?? 0;
          darkPeakChannel = darkBuf[i] ?? 0;
          lightPeakChannel = lightBuf[i] ?? 255;
        }
      }
      const expectedMin = glyph === 'shuffleOff' || glyph === 'repeatOff' ? 120 : 240;
      expect(maxAlpha).toBeGreaterThan(expectedMin);
      expect(darkPeakChannel).toBeGreaterThan(expectedMin);
      expect(lightPeakChannel).toBeLessThan(30);
    }
  });

  it('normalizes thumbar playback states safely', () => {
    expect(normalizeThumbarState(null)).toBeNull();
    expect(normalizeThumbarState({ hasTrack: 1, playing: 0, hasNext: true, shuffle: 1, repeat: 'one' })).toEqual({
      hasTrack: true,
      playing: false,
      hasNext: true,
      shuffle: true,
      repeat: 'one',
    });
    expect(normalizeThumbarState({ hasTrack: false, playing: false, hasNext: false, repeat: 'invalid' })).toEqual({
      hasTrack: false,
      playing: false,
      hasNext: false,
      shuffle: false,
      repeat: 'off',
    });
  });

  it('attaches 5 Windows taskbar hover buttons only when visible, retries until ready, and emits actions', () => {
    Object.defineProperty(process, 'platform', { value: 'win32', configurable: true });

    const windowEvents = new Map<string, (() => void)[]>();
    const sent: unknown[] = [];
    let lastButtons: Array<{ tooltip?: string; flags?: string[]; click: () => void; icon: unknown }> = [];
    let visible = false;
    let nextReturn = true;

    const mockWindow = {
      isDestroyed: () => false,
      isVisible: () => visible,
      on: (event: string, fn: () => void) => {
        const list = windowEvents.get(event) ?? [];
        list.push(fn);
        windowEvents.set(event, list);
      },
      setThumbarButtons: vi.fn((buttons: typeof lastButtons) => {
        lastButtons = buttons;
        return nextReturn;
      }),
      webContents: {
        send: (channel: string, action: string) => sent.push([channel, action]),
      },
    };

    const controller = setUpThumbar(() => mockWindow as unknown as Electron.BrowserWindow);
    controller.attach(mockWindow as unknown as Electron.BrowserWindow);

    // State update before show() must not call setThumbarButtons on a hidden window.
    controller.update({ hasTrack: true, playing: false, hasNext: true, shuffle: false, repeat: 'off' });
    expect(mockWindow.setThumbarButtons).not.toHaveBeenCalled();

    // Window becomes visible and emits show -> retries once if Explorer isn't ready yet.
    visible = true;
    nextReturn = false;
    for (const fn of windowEvents.get('show') ?? []) fn();
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(1);

    nextReturn = true;
    vi.advanceTimersByTime(100);
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(2);
    expect(lastButtons.map((b) => [b.tooltip, b.flags?.[0] ?? 'enabled'])).toEqual([
      ['Shuffle: Off', 'enabled'],
      ['Previous', 'enabled'],
      ['Play', 'enabled'],
      ['Next', 'enabled'],
      ['Repeat: Off', 'enabled'],
    ]);

    // Update to playing, shuffle on, repeat one.
    controller.update({ hasTrack: true, playing: true, hasNext: true, shuffle: true, repeat: 'one' });
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(3);
    expect(lastButtons.map((b) => [b.tooltip, b.flags?.[0] ?? 'enabled'])).toEqual([
      ['Shuffle: On', 'enabled'],
      ['Previous', 'enabled'],
      ['Pause', 'enabled'],
      ['Next', 'enabled'],
      ['Repeat: One', 'enabled'],
    ]);

    // Duplicate update is skipped cleanly.
    controller.update({ hasTrack: true, playing: true, hasNext: true, shuffle: true, repeat: 'one' });
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(3);

    // Click all 5 buttons -> emits IPC actions to renderer.
    for (const button of lastButtons) button.click();
    expect(sent).toEqual([
      ['bitchord-playback:thumbar-action', 'toggleShuffle'],
      ['bitchord-playback:thumbar-action', 'previous'],
      ['bitchord-playback:thumbar-action', 'togglePlay'],
      ['bitchord-playback:thumbar-action', 'next'],
      ['bitchord-playback:thumbar-action', 'cycleRepeat'],
    ]);

    // Re-attaches buttons on restore.
    for (const fn of windowEvents.get('restore') ?? []) fn();
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(4);

    // Updates icon contrast when Windows theme changes, until disposed.
    nativeThemeMock.shouldUseDarkColors = false;
    for (const fn of themeListeners) fn();
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(5);

    controller.dispose();
    expect(themeListeners.size).toBe(0);
  });
});
