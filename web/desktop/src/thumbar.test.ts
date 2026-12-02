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
    nativeThemeMock.shouldUseDarkColors = true;
    themeListeners.clear();
  });

  afterEach(() => {
    Object.defineProperty(process, 'platform', { value: originalPlatform, configurable: true });
  });

  it('rasterizes 32x32 premultiplied BGRA glyphs for dark and light taskbars', () => {
    for (const glyph of ['previous', 'play', 'pause', 'next'] as const) {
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
      expect(maxAlpha).toBeGreaterThan(240);
      expect(darkPeakChannel).toBeGreaterThan(240);
      expect(lightPeakChannel).toBeLessThan(30);
    }
  });

  it('normalizes thumbar playback states safely', () => {
    expect(normalizeThumbarState(null)).toBeNull();
    expect(normalizeThumbarState({ hasTrack: 1, playing: 0, hasNext: true })).toEqual({
      hasTrack: true,
      playing: false,
      hasNext: true,
    });
  });

  it('attaches Windows taskbar hover buttons, updates play/pause, and emits actions', () => {
    Object.defineProperty(process, 'platform', { value: 'win32', configurable: true });

    const windowEvents = new Map<string, (() => void)[]>();
    const sent: unknown[] = [];
    let lastButtons: Array<{ tooltip?: string; flags?: string[]; click: () => void; icon: unknown }> = [];

    const mockWindow = {
      isDestroyed: () => false,
      once: (event: string, fn: () => void) => {
        const list = windowEvents.get(event) ?? [];
        list.push(fn);
        windowEvents.set(event, list);
      },
      on: (event: string, fn: () => void) => {
        const list = windowEvents.get(event) ?? [];
        list.push(fn);
        windowEvents.set(event, list);
      },
      setThumbarButtons: vi.fn((buttons: typeof lastButtons) => {
        lastButtons = buttons;
        return true;
      }),
      webContents: {
        send: (channel: string, action: string) => sent.push([channel, action]),
      },
    };

    const controller = setUpThumbar(() => mockWindow as unknown as Electron.BrowserWindow);
    controller.attach(mockWindow as unknown as Electron.BrowserWindow);

    // Trigger ready-to-show -> applies initial disabled state.
    for (const fn of windowEvents.get('ready-to-show') ?? []) fn();
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(1);
    expect(lastButtons.map((b) => [b.tooltip, b.flags?.[0]])).toEqual([
      ['Previous', 'disabled'],
      ['Play', 'disabled'],
      ['Next', 'disabled'],
    ]);

    // Transition to playing track with next available.
    controller.update({ hasTrack: true, playing: true, hasNext: true });
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(2);
    expect(lastButtons.map((b) => [b.tooltip, b.flags?.[0]])).toEqual([
      ['Previous', 'enabled'],
      ['Pause', 'enabled'],
      ['Next', 'enabled'],
    ]);

    // Duplicate update is skipped cleanly.
    controller.update({ hasTrack: true, playing: true, hasNext: true });
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(2);

    // Click buttons -> emits IPC actions to renderer.
    lastButtons[0]!.click();
    lastButtons[1]!.click();
    lastButtons[2]!.click();
    expect(sent).toEqual([
      ['bitchord-playback:thumbar-action', 'previous'],
      ['bitchord-playback:thumbar-action', 'togglePlay'],
      ['bitchord-playback:thumbar-action', 'next'],
    ]);

    // Re-attaches buttons when window is shown again (e.g. restored from tray).
    for (const fn of windowEvents.get('show') ?? []) fn();
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(3);

    // Updates icon contrast when Windows theme changes, until disposed.
    nativeThemeMock.shouldUseDarkColors = false;
    for (const fn of themeListeners) fn();
    expect(mockWindow.setThumbarButtons).toHaveBeenCalledTimes(4);

    controller.dispose();
    expect(themeListeners.size).toBe(0);
  });
});
