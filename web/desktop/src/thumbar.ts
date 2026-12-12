import { nativeImage, nativeTheme, type BrowserWindow, type NativeImage, type ThumbarButton } from 'electron';

export type ThumbarAction = 'toggleShuffle' | 'previous' | 'togglePlay' | 'next' | 'cycleRepeat';
export type ThumbarRepeatMode = 'off' | 'all' | 'one';

export interface ThumbarPlaybackState {
  hasTrack: boolean;
  playing: boolean;
  hasNext: boolean;
  shuffle: boolean;
  repeat: ThumbarRepeatMode;
}

export type ThumbarGlyph =
  | 'shuffleOff'
  | 'shuffleOn'
  | 'previous'
  | 'play'
  | 'pause'
  | 'next'
  | 'repeatOff'
  | 'repeatAll'
  | 'repeatOne';

export const THUMBAR_ICON_SIZE = 32;

const RETRY_DELAYS_MS = [80, 180, 400, 800, 1500] as const;

const DEFAULT_STATE: ThumbarPlaybackState = {
  hasTrack: false,
  playing: false,
  hasNext: false,
  shuffle: false,
  repeat: 'off',
};

function clamp01(value: number): number {
  return value < 0 ? 0 : value > 1 ? 1 : value;
}

function sdCircle(px: number, py: number, cx: number, cy: number, radius: number): number {
  return Math.hypot(px - cx, py - cy) - radius;
}

function sdSegment(px: number, py: number, ax: number, ay: number, bx: number, by: number): number {
  const pax = px - ax;
  const pay = py - ay;
  const bax = bx - ax;
  const bay = by - ay;
  const denom = bax * bax + bay * bay;
  const h = denom > 0 ? clamp01((pax * bax + pay * bay) / denom) : 0;
  return Math.hypot(pax - bax * h, pay - bay * h);
}

function sdRoundedBox(px: number, py: number, cx: number, cy: number, halfW: number, halfH: number, radius: number): number {
  const dx = Math.abs(px - cx) - (halfW - radius);
  const dy = Math.abs(py - cy) - (halfH - radius);
  return Math.hypot(Math.max(dx, 0), Math.max(dy, 0)) + Math.min(Math.max(dx, dy), 0) - radius;
}

function sdTriangle(
  px: number,
  py: number,
  ax: number,
  ay: number,
  bx: number,
  by: number,
  cx: number,
  cy: number,
): number {
  const e0x = bx - ax;
  const e0y = by - ay;
  const e1x = cx - bx;
  const e1y = cy - by;
  const e2x = ax - cx;
  const e2y = ay - cy;

  const v0x = px - ax;
  const v0y = py - ay;
  const v1x = px - bx;
  const v1y = py - by;
  const v2x = px - cx;
  const v2y = py - cy;

  const t0 = clamp01((v0x * e0x + v0y * e0y) / (e0x * e0x + e0y * e0y));
  const t1 = clamp01((v1x * e1x + v1y * e1y) / (e1x * e1x + e1y * e1y));
  const t2 = clamp01((v2x * e2x + v2y * e2y) / (e2x * e2x + e2y * e2y));

  const pq0x = v0x - e0x * t0;
  const pq0y = v0y - e0y * t0;
  const pq1x = v1x - e1x * t1;
  const pq1y = v1y - e1y * t1;
  const pq2x = v2x - e2x * t2;
  const pq2y = v2y - e2y * t2;

  const d2 = Math.min(pq0x * pq0x + pq0y * pq0y, pq1x * pq1x + pq1y * pq1y, pq2x * pq2x + pq2y * pq2y);
  const s = Math.sign(e0x * e2y - e0y * e2x);
  const inside = Math.min(
    s * (v0x * e0y - v0y * e0x),
    s * (v1x * e1y - v1y * e1x),
    s * (v2x * e2y - v2y * e2x),
  );
  return -Math.sqrt(d2) * Math.sign(inside);
}

function sdShuffleShape(px: number, py: number): number {
  const stroke = 1.05;
  const pathA = Math.min(
    sdSegment(px, py, 8.5, 11.0, 12.2, 11.0),
    sdSegment(px, py, 12.2, 11.0, 18.2, 19.2),
    sdSegment(px, py, 18.2, 19.2, 21.8, 19.2),
  ) - stroke;
  const pathB = Math.min(
    sdSegment(px, py, 8.5, 19.2, 12.2, 19.2),
    sdSegment(px, py, 12.2, 19.2, 18.2, 11.0),
    sdSegment(px, py, 18.2, 11.0, 21.8, 11.0),
  ) - stroke;
  const headTop = sdTriangle(px, py, 20.2, 8.4, 24.4, 11.0, 20.2, 13.6) - 0.35;
  const headBottom = sdTriangle(px, py, 20.2, 16.6, 24.4, 19.2, 20.2, 21.8) - 0.35;
  return Math.min(pathA, pathB, headTop, headBottom);
}

function sdRepeatLoop(px: number, py: number): number {
  const stroke = 1.05;
  const topArm = Math.min(
    sdSegment(px, py, 8.8, 15.0, 8.8, 12.4),
    sdSegment(px, py, 8.8, 12.4, 10.6, 10.6),
    sdSegment(px, py, 10.6, 10.6, 21.4, 10.6),
  ) - stroke;
  const bottomArm = Math.min(
    sdSegment(px, py, 23.2, 15.4, 23.2, 17.8),
    sdSegment(px, py, 23.2, 17.8, 21.4, 19.6),
    sdSegment(px, py, 21.4, 19.6, 10.6, 19.6),
  ) - stroke;
  const headRight = sdTriangle(px, py, 19.6, 8.0, 23.8, 10.6, 19.6, 13.2) - 0.35;
  const headLeft = sdTriangle(px, py, 12.4, 17.0, 8.2, 19.6, 12.4, 22.2) - 0.35;
  return Math.min(topArm, bottomArm, headRight, headLeft);
}

function sdRepeatOneDigit(px: number, py: number): number {
  const stem = sdSegment(px, py, 16.2, 13.1, 16.2, 17.2) - 0.85;
  const serif = sdSegment(px, py, 14.8, 14.1, 16.2, 13.1) - 0.75;
  return Math.min(stem, serif);
}

function glyphSample(glyph: ThumbarGlyph, px: number, py: number): number {
  switch (glyph) {
    case 'play':
      return sdTriangle(px, py, 10.5, 6.8, 24.2, 16.0, 10.5, 25.2) - 0.9;
    case 'pause':
      return Math.min(
        sdRoundedBox(px, py, 11.4, 16.0, 2.5, 8.6, 1.1),
        sdRoundedBox(px, py, 20.6, 16.0, 2.5, 8.6, 1.1),
      );
    case 'previous':
      return Math.min(
        sdRoundedBox(px, py, 8.8, 16.0, 1.4, 7.6, 0.7),
        sdTriangle(px, py, 23.2, 8.4, 12.2, 16.0, 23.2, 23.6) - 0.7,
      );
    case 'next':
      return Math.min(
        sdTriangle(px, py, 8.8, 8.4, 19.8, 16.0, 8.8, 23.6) - 0.7,
        sdRoundedBox(px, py, 23.2, 16.0, 1.4, 7.6, 0.7),
      );
    case 'shuffleOff':
      return sdShuffleShape(px, py);
    case 'shuffleOn':
      return Math.min(sdShuffleShape(px, py), sdCircle(px, py, 16.0, 25.0, 1.4));
    case 'repeatOff':
      return sdRepeatLoop(px, py);
    case 'repeatAll':
      return Math.min(sdRepeatLoop(px, py), sdCircle(px, py, 16.0, 25.0, 1.4));
    case 'repeatOne':
      return Math.min(sdRepeatLoop(px, py), sdRepeatOneDigit(px, py), sdCircle(px, py, 16.0, 25.0, 1.4));
  }
}

/**
 * Rasterizes an anti-aliased premultiplied BGRA bitmap for a Windows thumbnail
 * toolbar button (`nativeImage.createFromBitmap`). Inactive toggle states are
 * drawn at reduced opacity so active shuffle/repeat stand out clearly.
 */
export function renderThumbarBitmap(glyph: ThumbarGlyph, darkBackground: boolean, size = THUMBAR_ICON_SIZE): Buffer {
  const buf = Buffer.alloc(size * size * 4);
  const channel = darkBackground ? 255 : 24;
  const opacityScale = glyph === 'shuffleOff' || glyph === 'repeatOff' ? 0.52 : 1;

  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const sd = glyphSample(glyph, x + 0.5, y + 0.5);
      const coverage = clamp01(0.5 - sd / 1.15) * opacityScale;
      if (coverage <= 0) continue;
      const a = Math.round(coverage * 255);
      const premul = darkBackground ? a : Math.round((channel * a) / 255);
      const offset = (y * size + x) * 4;
      buf[offset] = premul;
      buf[offset + 1] = premul;
      buf[offset + 2] = premul;
      buf[offset + 3] = a;
    }
  }
  return buf;
}

export function normalizeThumbarState(raw: unknown): ThumbarPlaybackState | null {
  if (!raw || typeof raw !== 'object') return null;
  const value = raw as Partial<ThumbarPlaybackState>;
  const repeat: ThumbarRepeatMode = value.repeat === 'one' || value.repeat === 'all' ? value.repeat : 'off';
  return {
    hasTrack: Boolean(value.hasTrack),
    playing: Boolean(value.playing),
    hasNext: Boolean(value.hasNext),
    shuffle: Boolean(value.shuffle),
    repeat,
  };
}

export function sameThumbarState(a: ThumbarPlaybackState, b: ThumbarPlaybackState): boolean {
  return (
    a.hasTrack === b.hasTrack &&
    a.playing === b.playing &&
    a.hasNext === b.hasNext &&
    a.shuffle === b.shuffle &&
    a.repeat === b.repeat
  );
}

const ALL_GLYPHS: readonly ThumbarGlyph[] = [
  'shuffleOff',
  'shuffleOn',
  'previous',
  'play',
  'pause',
  'next',
  'repeatOff',
  'repeatAll',
  'repeatOne',
];

function buildIconSet(darkBackground: boolean): Record<ThumbarGlyph, NativeImage> {
  const set = {} as Record<ThumbarGlyph, NativeImage>;
  for (const glyph of ALL_GLYPHS) {
    set[glyph] = nativeImage.createFromBitmap(renderThumbarBitmap(glyph, darkBackground), {
      width: THUMBAR_ICON_SIZE,
      height: THUMBAR_ICON_SIZE,
    });
  }
  return set;
}

export interface ThumbarController {
  attach(window: BrowserWindow): void;
  update(raw: unknown): void;
  apply(): void;
  dispose(): void;
}

/**
 * Attaches Windows taskbar thumbnail hover controls:
 * Shuffle / Previous / Play-Pause / Next / Repeat.
 * No-ops on non-Windows platforms.
 */
export function setUpThumbar(getWindow: () => BrowserWindow | null): ThumbarController {
  if (process.platform !== 'win32') {
    return { attach() {}, update() {}, apply() {}, dispose() {} };
  }

  let state: ThumbarPlaybackState = { ...DEFAULT_STATE };
  let darkIcons: Record<ThumbarGlyph, NativeImage> | null = null;
  let lightIcons: Record<ThumbarGlyph, NativeImage> | null = null;
  let retryTimer: ReturnType<typeof setTimeout> | null = null;

  const clearRetry = () => {
    if (retryTimer !== null) {
      clearTimeout(retryTimer);
      retryTimer = null;
    }
  };

  const iconsForTheme = () => {
    if (nativeTheme.shouldUseDarkColors) {
      darkIcons ??= buildIconSet(true);
      return darkIcons;
    }
    lightIcons ??= buildIconSet(false);
    return lightIcons;
  };

  const sendAction = (action: ThumbarAction) => {
    const win = getWindow();
    if (!win || win.isDestroyed()) return;
    win.webContents.send('bitchord-playback:thumbar-action', action);
  };

  const repeatTooltip = (mode: ThumbarRepeatMode) =>
    mode === 'one' ? 'Repeat: One' : mode === 'all' ? 'Repeat: All' : 'Repeat: Off';

  const repeatGlyph = (mode: ThumbarRepeatMode): ThumbarGlyph =>
    mode === 'one' ? 'repeatOne' : mode === 'all' ? 'repeatAll' : 'repeatOff';

  const applyWithRetry = (attempt = 0) => {
    clearRetry();
    const win = getWindow();
    // Never call setThumbarButtons before the window is visible (show() creates the taskbar button).
    if (!win || win.isDestroyed() || !win.isVisible()) return;

    const icons = iconsForTheme();
    const buttons: ThumbarButton[] = [
      {
        tooltip: state.shuffle ? 'Shuffle: On' : 'Shuffle: Off',
        icon: state.shuffle ? icons.shuffleOn : icons.shuffleOff,
        click: () => sendAction('toggleShuffle'),
      },
      {
        tooltip: 'Previous',
        icon: icons.previous,
        ...(state.hasTrack ? {} : { flags: ['disabled'] }),
        click: () => sendAction('previous'),
      },
      {
        tooltip: state.playing ? 'Pause' : 'Play',
        icon: state.playing ? icons.pause : icons.play,
        ...(state.hasTrack ? {} : { flags: ['disabled'] }),
        click: () => sendAction('togglePlay'),
      },
      {
        tooltip: 'Next',
        icon: icons.next,
        ...(state.hasNext ? {} : { flags: ['disabled'] }),
        click: () => sendAction('next'),
      },
      {
        tooltip: repeatTooltip(state.repeat),
        icon: icons[repeatGlyph(state.repeat)],
        click: () => sendAction('cycleRepeat'),
      },
    ];

    const applied = win.setThumbarButtons(buttons);
    // Windows Explorer creates the taskbar HWND button asynchronously after show();
    // retry cleanly if setThumbarButtons returns false before TaskbarButtonCreated.
    if (!applied && attempt < RETRY_DELAYS_MS.length) {
      retryTimer = setTimeout(() => applyWithRetry(attempt + 1), RETRY_DELAYS_MS[attempt]);
    }
  };

  const apply = () => applyWithRetry(0);
  const onThemeUpdated = () => apply();
  nativeTheme.on('updated', onThemeUpdated);

  return {
    attach(window) {
      window.on('show', apply);
      window.on('restore', apply);
    },
    update(raw) {
      const next = normalizeThumbarState(raw);
      if (!next || sameThumbarState(state, next)) return;
      state = next;
      apply();
    },
    apply,
    dispose() {
      clearRetry();
      nativeTheme.removeListener('updated', onThemeUpdated);
    },
  };
}
