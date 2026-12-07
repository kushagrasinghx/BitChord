import { artworkAtPixels } from './artwork';

export type Rgb = [number, number, number];
/** Normalized 0..1 RGB triple for WebGL uniforms. */
export type Vec3 = [number, number, number];
/** Reduced 3-colour Apple TV-style mood palette: velvety dark base, saturated dominant tone, glowing accent. */
export interface BackdropTrio {
  deep: Vec3;
  prim: Vec3;
  acc: Vec3;
}

export const FALLBACK_TRIO: BackdropTrio = {
  deep: [0.07, 0.07, 0.085],
  prim: [0.16, 0.16, 0.19],
  acc: [0.28, 0.28, 0.33],
};

/** The mesh is the artwork averaged into a GRID × GRID square of means. */
export const GRID = 4;

const MAX_PALETTE_CACHE = 48;
const cache = new Map<string, Rgb[]>();
const trioCache = new Map<string, BackdropTrio>();

function setBounded<T>(map: Map<string, T>, key: string, value: T) {
  if (map.has(key)) map.delete(key);
  map.set(key, value);
  if (map.size > MAX_PALETTE_CACHE) {
    const oldest = map.keys().next().value;
    if (oldest) map.delete(oldest);
  }
}

function clamp(v: number, lo: number, hi: number): number {
  return v < lo ? lo : v > hi ? hi : v;
}

function rgbToHsl(r: number, g: number, b: number): [number, number, number] {
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) * 0.5;
  const d = max - min;
  if (d < 1e-4) return [0, 0, l];
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  let h = 0;
  if (max === r) h = ((g - b) / d + (g < b ? 6 : 0)) / 6;
  else if (max === g) h = ((b - r) / d + 2) / 6;
  else h = ((r - g) / d + 4) / 6;
  return [h, s, l];
}

function hslToRgb(h: number, s: number, l: number): Vec3 {
  if (s <= 1e-4) return [l, l, l];
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
  const p = 2 * l - q;
  const hue = (t: number) => {
    const x = t < 0 ? t + 1 : t > 1 ? t - 1 : t;
    if (x < 1 / 6) return p + (q - p) * 6 * x;
    if (x < 0.5) return q;
    if (x < 2 / 3) return p + (q - p) * (2 / 3 - x) * 6;
    return p;
  };
  return [clamp(hue(h + 1 / 3), 0, 1), clamp(hue(h), 0, 1), clamp(hue(h - 1 / 3), 0, 1)];
}

/** Shapes an HSL colour so perceptual Rec.709 luminance stays consistent across hues (yellow vs blue/red). */
function shapeHsl(h: number, s: number, targetLuma: number): Vec3 {
  let l = targetLuma;
  let rgb = hslToRgb(h, s, l);
  const y = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
  if (y > 1e-4) {
    l = clamp(l + (targetLuma - y) * 0.75, 0.05, 0.72);
    rgb = hslToRgb(h, s, l);
  }
  return rgb;
}

/**
 * Reduces raw RGBA cover pixels into a cohesive 3-colour Apple TV mood palette:
 * ignores white/black borders via midtone-chroma weighting, picks up to 2 main hues,
 * and shapes saturation & lightness so white lyrics stay legible without muddiness.
 */
export function trioFromPixels(data: ArrayLike<number>): BackdropTrio {
  const BINS = 12;
  const bins = Array.from({ length: BINS }, () => ({ w: 0, r: 0, g: 0, b: 0 }));
  let sumR = 0;
  let sumG = 0;
  let sumB = 0;
  let sumL = 0;
  let sumS = 0;
  let count = 0;

  for (let i = 0; i + 2 < data.length; i += 4) {
    const r = data[i]! / 255;
    const g = data[i + 1]! / 255;
    const b = data[i + 2]! / 255;
    const [h, s, l] = rgbToHsl(r, g, b);
    sumR += r;
    sumG += g;
    sumB += b;
    sumL += l;
    sumS += s;
    count++;

    const midtone = Math.sin(Math.PI * l);
    const w = s * s * midtone;
    if (w > 0.008) {
      const bin = bins[Math.floor(h * BINS) % BINS]!;
      bin.w += w;
      bin.r += r * w;
      bin.g += g * w;
      bin.b += b * w;
    }
  }
  if (count === 0) return FALLBACK_TRIO;

  const avgL = sumL / count;
  const avgS = sumS / count;
  let bestIdx = 0;
  for (let i = 1; i < BINS; i++) {
    if (bins[i]!.w > bins[bestIdx]!.w) bestIdx = i;
  }
  const best = bins[bestIdx]!;

  // Achromatic / black-and-white cover: keep refined neutral charcoal tones.
  if (best.w / count < 0.012 || avgS < 0.08) {
    const [nh, ns] = rgbToHsl(sumR / count, sumG / count, sumB / count);
    const s = Math.min(ns, 0.07);
    const k = avgL < 0.18 ? 0.78 : 1;
    return {
      deep: hslToRgb(nh, s, 0.08 * k),
      prim: hslToRgb(nh, s, 0.17 * k),
      acc: hslToRgb(nh, s, 0.3 * k),
    };
  }

  const [ph, ps, pl] = rgbToHsl(best.r / best.w, best.g / best.w, best.b / best.w);

  // Pick a distinct harmonious secondary hue (>= 60 deg away) if prominent enough; otherwise analogous shift.
  let secondIdx = -1;
  for (let i = 0; i < BINS; i++) {
    const dist = Math.min(Math.abs(i - bestIdx), BINS - Math.abs(i - bestIdx));
    if (dist < 2) continue;
    if (bins[i]!.w >= best.w * 0.25 && (secondIdx === -1 || bins[i]!.w > bins[secondIdx]!.w)) {
      secondIdx = i;
    }
  }
  const [ah, as, al] =
    secondIdx !== -1
      ? rgbToHsl(bins[secondIdx]!.r / bins[secondIdx]!.w, bins[secondIdx]!.g / bins[secondIdx]!.w, bins[secondIdx]!.b / bins[secondIdx]!.w)
      : [(ph + 0.06) % 1, ps, pl];

  const darkScale = avgL < 0.18 ? 0.72 + (avgL / 0.18) * 0.28 : 1;
  return {
    deep: shapeHsl(ph, clamp(ps * 0.85, 0.24, 0.58), clamp(0.08 + pl * 0.05, 0.07, 0.12) * darkScale),
    prim: shapeHsl(ph, clamp(ps * 1.12, 0.42, 0.76), clamp(0.18 + pl * 0.1, 0.17, 0.27) * darkScale),
    acc: shapeHsl(ah, clamp(as * 1.18, 0.48, 0.84), clamp(0.28 + al * 0.12, 0.28, 0.4) * darkScale),
  };
}

/** Fast synchronous fallback when only the 4x4 meshPalette cells are cached so far. */
export function trioFromCells(cells: Rgb[] | null): BackdropTrio {
  if (!cells || cells.length === 0) return FALLBACK_TRIO;
  const rgba = new Uint8ClampedArray(cells.length * 4);
  for (let i = 0; i < cells.length; i++) {
    const [r, g, b] = cells[i]!;
    rgba[i * 4] = r;
    rgba[i * 4 + 1] = g;
    rgba[i * 4 + 2] = b;
    rgba[i * 4 + 3] = 255;
  }
  return trioFromPixels(rgba);
}

export function cachedBackdropTrio(url: string | null | undefined): BackdropTrio | null {
  return url ? (trioCache.get(url) ?? null) : null;
}

export async function loadBackdropTrio(url: string): Promise<BackdropTrio> {
  const known = trioCache.get(url);
  if (known) return known;
  const img = new Image();
  img.crossOrigin = 'anonymous';
  img.referrerPolicy = 'no-referrer';
  img.decoding = 'async';
  img.src = artworkAtPixels(url, 60);
  await img.decode();
  const side = 24;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = side;
  const ctx = canvas.getContext('2d', { willReadFrequently: true })!;
  ctx.drawImage(img, 0, 0, side, side);
  const trio = trioFromPixels(ctx.getImageData(0, 0, side, side).data);
  setBounded(trioCache, url, trio);
  return trio;
}

/**
 * Pushes a cell's colour toward something white text stands on: a little more
 * saturated, and no brighter than a mid-dark tone. Dark cells stay as they are,
 * so a mostly black sleeve still makes a mostly black backdrop.
 */
function shape([r, g, b]: Rgb): Rgb {
  const gray = 0.2126 * r + 0.7152 * g + 0.0722 * b;
  const saturated = [r, g, b].map((v) => gray + (v - gray) * 1.3) as Rgb;
  const luminance = gray / 255;
  const k = luminance > 0.38 ? 0.38 / luminance : 1;
  return saturated.map((v) => Math.round(Math.min(255, Math.max(0, v * k)))) as Rgb;
}

/**
 * The artwork's colours, roughly where and in the proportions they are on the
 * sleeve, as GRID² cells read row by row (the approach of the desktop's
 * ArtworkMeshBackdrop.kt; no quantiser, so nine-tenths black stays black).
 * YouTube's image hosts send `Access-Control-Allow-Origin: *`, so the canvas
 * stays readable without the extension.
 */
async function measure(url: string): Promise<Rgb[]> {
  const image = new Image();
  image.crossOrigin = 'anonymous';
  image.referrerPolicy = 'no-referrer';
  image.decoding = 'async';
  // 60px: a size YouTube's pages request, so the CDN has it cached (lib/artwork.ts).
  image.src = artworkAtPixels(url, 60);
  await image.decode();
  const side = GRID * 3;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = side;
  const context = canvas.getContext('2d', { willReadFrequently: true })!;
  context.drawImage(image, 0, 0, side, side);
  const { data } = context.getImageData(0, 0, side, side);
  const cells: Rgb[] = [];
  for (let row = 0; row < GRID; row++) {
    for (let col = 0; col < GRID; col++) {
      const sum: Rgb = [0, 0, 0];
      for (let y = row * 3; y < row * 3 + 3; y++) {
        for (let x = col * 3; x < col * 3 + 3; x++) {
          const i = (y * side + x) * 4;
          sum[0] += data[i]!;
          sum[1] += data[i + 1]!;
          sum[2] += data[i + 2]!;
        }
      }
      cells.push(shape(sum.map((v) => v / 9) as Rgb));
    }
  }
  return cells;
}

export function cachedMeshPalette(url: string | null | undefined): Rgb[] | null {
  return url ? (cache.get(url) ?? null) : null;
}

export function meshPalette(url: string): Promise<Rgb[]> {
  const known = cache.get(url);
  if (known) return Promise.resolve(known);
  return measure(url).then((cells) => {
    setBounded(cache, url, cells);
    return cells;
  });
}
