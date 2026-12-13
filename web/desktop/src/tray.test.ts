import { describe, expect, it, vi } from 'vitest';

vi.mock('electron', () => ({
  app: {
    getPath: () => 'C:\\tmp',
    on: () => {},
    whenReady: () => Promise.resolve(),
    quit: () => {},
  },
  BrowserWindow: class {},
  ipcMain: {
    handle: () => {},
    on: () => {},
  },
  Menu: {
    buildFromTemplate: (items: unknown[]) => items,
  },
  nativeImage: {
    createFromPath: () => ({}),
  },
  powerMonitor: {
    on: () => {},
  },
  screen: {
    getCursorScreenPoint: () => ({ x: 0, y: 0 }),
    getDisplayNearestPoint: () => ({ workArea: { x: 0, y: 0, width: 1920, height: 1040 } }),
  },
  Tray: class {},
}));

const { buildTrayMenuTemplate, computeTrayPopupBounds, formatTrayTooltip, normalizeTrayState, resolveTrayRpc } = await import('./tray');

describe('tray', () => {
  it('normalizes playback state and sanitizes artwork URLs safely', () => {
    expect(normalizeTrayState(null)).toBeNull();
    expect(
      normalizeTrayState({
        hasTrack: 1,
        playing: 1,
        hasNext: 0,
        shuffle: 1,
        repeat: 'one',
        muted: 1,
        canRate: 1,
        canRadio: 1,
        radioActive: 1,
        liked: 1,
        title: '  Let Down  ',
        artist: '  Radiohead  ',
        artworkUrl: 'https://lh3.googleusercontent.com/cover.jpg',
      }),
    ).toEqual({
      hasTrack: true,
      playing: true,
      hasNext: false,
      shuffle: true,
      repeat: 'one',
      muted: true,
      canRate: true,
      canRadio: true,
      radioActive: true,
      liked: true,
      title: 'Let Down',
      artist: 'Radiohead',
      artworkUrl: 'https://lh3.googleusercontent.com/cover.jpg',
    });

    expect(
      normalizeTrayState({
        hasTrack: false,
        playing: false,
        hasNext: false,
        repeat: 'bogus',
        title: '   ',
        artist: undefined,
        artworkUrl: 'javascript:alert(1)',
      }),
    ).toEqual({
      hasTrack: false,
      playing: false,
      hasNext: false,
      shuffle: false,
      repeat: 'off',
      muted: false,
      canRate: false,
      canRadio: false,
      radioActive: false,
      liked: false,
      title: null,
      artist: null,
      artworkUrl: null,
    });
  });

  it('positions the custom glass popup cleanly above bottom taskbars and below top taskbars', () => {
    const workArea = { x: 0, y: 0, width: 1920, height: 1032 };
    const bottomBounds = computeTrayPopupBounds(
      { x: 1760, y: 1036, width: 24, height: 40 },
      { x: 1772, y: 1050 },
      workArea,
      268,
      290,
    );
    // Centered on the tray icon and hovering cleanly above the bottom taskbar.
    expect(bottomBounds.x).toBe(1638);
    expect(bottomBounds.y).toBe(734);
    expect(bottomBounds.width).toBe(268);
    expect(bottomBounds.height).toBe(290);

    const topWorkArea = { x: 0, y: 40, width: 1920, height: 1040 };
    const topBounds = computeTrayPopupBounds(
      { x: 1700, y: 0, width: 24, height: 40 },
      { x: 1712, y: 20 },
      topWorkArea,
      268,
      290,
    );
    expect(topBounds.y).toBe(48);
  });

  it('formats tray tooltip with active track or app name', () => {
    expect(
      formatTrayTooltip({
        hasTrack: false,
        playing: false,
        hasNext: false,
        shuffle: false,
        repeat: 'off',
        muted: false,
        canRate: false,
        canRadio: false,
        radioActive: false,
        liked: false,
        title: null,
        artist: null,
        artworkUrl: null,
      }),
    ).toBe('BitChord');

    expect(
      formatTrayTooltip({
        hasTrack: true,
        playing: true,
        hasNext: true,
        shuffle: false,
        repeat: 'off',
        muted: false,
        canRate: true,
        canRadio: true,
        radioActive: false,
        liked: false,
        title: 'Paranoid Android',
        artist: 'Radiohead',
        artworkUrl: null,
      }),
    ).toBe('Paranoid Android — Radiohead • BitChord');
  });

  it('builds fallback menu template cleanly', () => {
    const onAction = vi.fn();
    const template = buildTrayMenuTemplate(
      {
        hasTrack: true,
        playing: true,
        hasNext: true,
        shuffle: true,
        repeat: 'all',
        muted: false,
        canRate: true,
        canRadio: true,
        radioActive: false,
        liked: false,
        title: 'Simon & Garfunkel',
        artist: 'Bridge Over Troubled Water',
        artworkUrl: null,
      },
      { windowVisible: true, onAction, onShow: vi.fn(), onHide: vi.fn(), onQuit: vi.fn() },
    );

    expect(template[0]).toMatchObject({
      label: 'Simon && Garfunkel — Bridge Over Troubled Water',
      enabled: false,
    });
    expect(template.find((item) => item.label === 'Minimize to Tray')).toBeDefined();
    expect(() => resolveTrayRpc({ id: 999, ok: true })).not.toThrow();
  });
});
