import { create } from 'zustand';
import { persist } from 'zustand/middleware';

/**
 * Settings › Appearance: the look of the whole app. "Liquid Glass" turns the
 * sidebar, side panel, menus and the player pill into refracting glass
 * (styles/liquid.css, shell/LiquidGlass.tsx) over an ambient backdrop.
 */
export type AppStyle = 'classic' | 'liquid';
export type GlassTint = 'clear' | 'frosted' | 'tinted';
export type Backdrop = 'artwork' | 'mesh' | 'desktop' | 'none';

export interface Appearance {
  style: AppStyle;
  tint: GlassTint;
  /** 0–100: how much of what's behind shows through the glass. */
  transparency: number;
  /** 0–40 px of backdrop blur. */
  blur: number;
  /** 0–100: how strongly the glass bends what's behind it at its edges. */
  refraction: number;
  /** 0–100: the bright rim light on the glass edges. */
  specular: number;
  /** What the glass stands on. */
  backdrop: Backdrop;
  /** 0–100: how strongly the ambient backdrop shows. */
  ambience: number;
  /** The sidebar as a floating, rounded glass pane. */
  floatingSidebar: boolean;
  /** Corner roundness, 50–160 (% of the original radii). */
  roundness: number;
  /** A custom key colour (#rrggbb), or null for BitChord's red. */
  accent: string | null;
  /** Draw the glass on the GPU (WebGL2 refraction) or with CSS backdrop filters. */
  renderer: 'gpu' | 'css';
  /** 0–100: colour fringing at the glass edge (GPU only). */
  dispersion: number;
  /** The backdrop flows slowly (GPU only). */
  animateBackdrop: boolean;
  /** The Windows 11 window material used when the backdrop is the desktop. */
  windowMaterial: 'acrylic' | 'mica' | 'tabbed';
}

export const APPEARANCE_DEFAULTS: Appearance = {
  style: 'liquid',
  tint: 'clear',
  transparency: 70,
  blur: 14,
  refraction: 55,
  specular: 70,
  backdrop: 'artwork',
  ambience: 45,
  floatingSidebar: false,
  roundness: 100,
  accent: null,
  windowMaterial: 'acrylic',
  renderer: 'gpu',
  dispersion: 40,
  animateBackdrop: true,
};

export const ACCENTS: { name: string; value: string | null }[] = [
  { name: 'BitChord Red', value: null },
  { name: 'Pink', value: '#ff2d92' },
  { name: 'Purple', value: '#bf5af2' },
  { name: 'Indigo', value: '#5e5ce6' },
  { name: 'Blue', value: '#0a84ff' },
  { name: 'Teal', value: '#40c8e0' },
  { name: 'Green', value: '#30d158' },
  { name: 'Yellow', value: '#ffd60a' },
  { name: 'Orange', value: '#ff9f0a' },
  { name: 'Graphite', value: '#8e8e93' },
];

interface AppearanceState extends Appearance {
  set: (change: Partial<Appearance>) => void;
  reset: () => void;
}

export const useAppearance = create<AppearanceState>()(
  persist(
    (set) => ({
      ...APPEARANCE_DEFAULTS,
      set: (change) => set(change),
      reset: () => set(APPEARANCE_DEFAULTS),
    }),
    {
      name: 'bitchord:appearance',
      version: 3,
      // v3: the sidebar docks to the window's left edge by default.
      migrate: (old, version) => ({ ...APPEARANCE_DEFAULTS, ...(old as object), ...(version < 3 ? { floatingSidebar: false } : {}) }),
    },
  ),
);

function rgbOf(hex: string): [number, number, number] {
  const n = parseInt(hex.replace('#', ''), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

const shade = ([r, g, b]: [number, number, number], k: number) =>
  `rgb(${[r, g, b].map((c) => Math.round(k > 0 ? c + (255 - c) * k : c * (1 + k))).join(' ')})`;

const RADII: Record<string, number> = {
  '--radius-artwork-small': 5,
  '--radius-artwork-medium': 7,
  '--radius-artwork-large': 10,
  '--radius-nav-item': 8,
  '--radius-track-row': 6,
};

/** Writes the appearance onto <html> as data attributes and custom properties. */
export function applyAppearance(a: Appearance): void {
  const root = document.documentElement;
  const liquid = a.style === 'liquid';
  root.dataset.style = a.style;
  root.dataset.glassTint = a.tint;
  root.dataset.backdrop = liquid ? a.backdrop : 'none';
  root.dataset.floating = String(liquid && a.floatingSidebar);

  const css = root.style;
  css.setProperty('--lg-alpha', String(((100 - a.transparency) / 100) * 0.8 + 0.04));
  css.setProperty('--lg-blur', `${a.blur}px`);
  css.setProperty('--lg-spec', String(a.specular / 100));
  css.setProperty('--lg-ambience', String(a.ambience / 100));
  css.setProperty('--lg-filter', liquid && a.refraction > 0 ? 'url(#bc-liquid-glass)' : '');

  for (const [name, px] of Object.entries(RADII)) css.setProperty(name, `${(px * a.roundness) / 100}px`);
  css.setProperty('--lg-radius', `${(22 * a.roundness) / 100}px`);

  const keys = ['--keyColor', '--keyColor-rgb', '--keyColorBG', '--keyColor-rollover', '--keyColor-pressed', '--selectionColor'];
  if (a.accent) {
    const rgb = rgbOf(a.accent);
    css.setProperty('--keyColor', a.accent);
    css.setProperty('--keyColor-rgb', rgb.join(', '));
    css.setProperty('--keyColorBG', a.accent);
    css.setProperty('--keyColor-rollover', shade(rgb, 0.15));
    css.setProperty('--keyColor-pressed', shade(rgb, -0.15));
    css.setProperty('--selectionColor', shade(rgb, -0.2));
  } else {
    for (const k of keys) css.removeProperty(k);
  }
}
