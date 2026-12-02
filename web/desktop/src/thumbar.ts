import { nativeImage, nativeTheme, type BrowserWindow, type NativeImage, type ThumbarButton } from 'electron';

export type ThumbarAction = 'previous' | 'togglePlay' | 'next';

export interface ThumbarPlaybackState {
  hasTrack: boolean;
  playing: boolean;
  hasNext: boolean;
}

export type ThumbarGlyph = 'previous' | 'play' | 'pause' | 'next';

export const THUMBAR_ICON_SIZE = 32;

const DEFAULT_STATE: ThumbarPlaybackState = {
  hasTrack: false,
  playing: false,
  hasNext: false,
};

function clamp01(value: number): number {
  return value < 0 ? 0 : value > 1 ? 1 : value;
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

function glyphSignedDistance(glyph: ThumbarGlyph, px: number, py: number): number {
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
        sdRoundedBox(px, py, 8.4, 16.0, 1.6, 8.0, 0.75),
        sdTriangle(px, py, 23.8, 7.8, 12.2, 16.0, 23.8, 24.2) - 0.75,
      );
    case 'next':
      return Math.min(
        sdTriangle(px, py, 8.2, 7.8, 19.8, 16.0, 8.2, 24.2) - 0.75,
        sdRoundedBox(px, py, 23.6, 16.0, 1.6, 8.0, 0.75),
      );
  }
}

/**
 * Rasterizes an anti-aliased premultiplied BGRA bitmap for a Windows thumbnail
 * toolbar button (`nativeImage.createFromBitmap`).
 */
export function renderThumbarBitmap(glyph: ThumbarGlyph, darkBackground: boolean, size = THUMBAR_ICON_SIZE): Buffer {
  const buf = Buffer.alloc(size * size * 4);
  const channel = darkBackground ? 255 : 24;
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const sd = glyphSignedDistance(glyph, x + 0.5, y + 0.5);
      const alpha = clamp01(0.5 - sd / 1.15);
      if (alpha <= 0) continue;
      const a = Math.round(alpha * 255);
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
  return {
    hasTrack: Boolean(value.hasTrack),
    playing: Boolean(value.playing),
    hasNext: Boolean(value.hasNext),
  };
}

export function sameThumbarState(a: ThumbarPlaybackState, b: ThumbarPlaybackState): boolean {
  return a.hasTrack === b.hasTrack && a.playing === b.playing && a.hasNext === b.hasNext;
}

function buildIconSet(darkBackground: boolean): Record<ThumbarGlyph, NativeImage> {
  const create = (glyph: ThumbarGlyph) =>
    nativeImage.createFromBitmap(renderThumbarBitmap(glyph, darkBackground), {
      width: THUMBAR_ICON_SIZE,
      height: THUMBAR_ICON_SIZE,
    });
  return {
    previous: create('previous'),
    play: create('play'),
    pause: create('pause'),
    next: create('next'),
  };
}

export interface ThumbarController {
  attach(window: BrowserWindow): void;
  update(raw: unknown): void;
  apply(): void;
  dispose(): void;
}

/**
 * Attaches Windows taskbar thumbnail hover controls (Previous / Play-Pause / Next)
 * matching Spotify and native desktop media players. No-ops on non-Windows platforms.
 */
export function setUpThumbar(getWindow: () => BrowserWindow | null): ThumbarController {
  if (process.platform !== 'win32') {
    return { attach() {}, update() {}, apply() {}, dispose() {} };
  }

  let state: ThumbarPlaybackState = { ...DEFAULT_STATE };
  let darkIcons: Record<ThumbarGlyph, NativeImage> | null = null;
  let lightIcons: Record<ThumbarGlyph, NativeImage> | null = null;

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

  const apply = () => {
    const win = getWindow();
    if (!win || win.isDestroyed()) return;
    const icons = iconsForTheme();
    const buttons: ThumbarButton[] = [
      {
        tooltip: 'Previous',
        icon: icons.previous,
        flags: state.hasTrack ? ['enabled'] : ['disabled'],
        click: () => sendAction('previous'),
      },
      {
        tooltip: state.playing ? 'Pause' : 'Play',
        icon: state.playing ? icons.pause : icons.play,
        flags: state.hasTrack ? ['enabled'] : ['disabled'],
        click: () => sendAction('togglePlay'),
      },
      {
        tooltip: 'Next',
        icon: icons.next,
        flags: state.hasNext ? ['enabled'] : ['disabled'],
        click: () => sendAction('next'),
      },
    ];
    win.setThumbarButtons(buttons);
  };

  const onThemeUpdated = () => apply();
  nativeTheme.on('updated', onThemeUpdated);

  return {
    attach(window) {
      window.once('ready-to-show', apply);
      window.on('show', apply);
    },
    update(raw) {
      const next = normalizeThumbarState(raw);
      if (!next || sameThumbarState(state, next)) return;
      state = next;
      apply();
    },
    apply,
    dispose() {
      nativeTheme.removeListener('updated', onThemeUpdated);
    },
  };
}
