import { useEffect, useState } from 'react';
import { artworkAtPixels } from './artwork';

export interface ArtworkColor {
  /** The background colour behind the page ("joe colour", report §3). */
  background: string;
  /** Whether text on it should be light (a dark colour) or dark. */
  dark: boolean;
}

export interface EdgeColors {
  left: string;
  mid: string;
  right: string;
}

const cache = new Map<string, ArtworkColor>();
const edgeCache = new Map<string, EdgeColors>();

const MZSTATIC_SIZE = /(\/)(\d+)x(\d+)([a-z]*\.(?:jpg|jpeg|png|webp))(\?.*)?$/i;

/** Returns a tiny thumbnail URL suitable for CORS canvas sampling without colliding with full-size image cache. */
export function edgeSampleUrl(url: string): string {
  const m = MZSTATIC_SIZE.exec(url);
  if (m) {
    const w = Number(m[2]);
    const h = Number(m[3]);
    if (w > 0 && h > 0) {
      const targetW = 128;
      const targetH = Math.max(1, Math.round((targetW * h) / w));
      return url.replace(MZSTATIC_SIZE, `$1${targetW}x${targetH}$4$5`);
    }
  }
  return artworkAtPixels(url, 120);
}

function avgRegion(
  data: Uint8ClampedArray,
  width: number,
  xStart: number,
  xEnd: number,
  yStart: number,
  yEnd: number,
): [number, number, number] | null {
  let r = 0;
  let g = 0;
  let b = 0;
  let count = 0;
  for (let y = yStart; y <= yEnd; y++) {
    for (let x = xStart; x <= xEnd; x++) {
      const idx = (y * width + x) * 4;
      const a = data[idx + 3] ?? 255;
      if (a < 16) continue;
      r += data[idx]!;
      g += data[idx + 1]!;
      b += data[idx + 2]!;
      count++;
    }
  }
  if (!count) return null;
  return [Math.round(r / count), Math.round(g / count), Math.round(b / count)];
}

/**
 * Samples the left, right, and top outer background strips of an image so
 * centered portrait artist heroes can melt smoothly into matching edge colors.
 */
export function extractEdgeColors(data: Uint8ClampedArray, width: number, height: number): EdgeColors | null {
  if (width < 4 || height < 4 || data.length < width * height * 4) return null;
  const yStart = 1;
  const yEnd = Math.max(yStart, height - 3);
  const left = avgRegion(data, width, 0, Math.min(2, width - 1), yStart, yEnd);
  const right = avgRegion(data, width, Math.max(0, width - 3), width - 1, yStart, yEnd);
  if (!left || !right) return null;

  const topMid = avgRegion(data, width, 3, Math.max(3, width - 4), 0, Math.min(1, height - 1));
  const mid: [number, number, number] = topMid
    ? [
        Math.round((left[0] + right[0] + topMid[0] * 2) / 4),
        Math.round((left[1] + right[1] + topMid[1] * 2) / 4),
        Math.round((left[2] + right[2] + topMid[2] * 2) / 4),
      ]
    : [
        Math.round((left[0] + right[0]) / 2),
        Math.round((left[1] + right[1]) / 2),
        Math.round((left[2] + right[2]) / 2),
      ];

  const css = ([r, g, b]: [number, number, number]) => `rgb(${r}, ${g}, ${b})`;
  return { left: css(left), mid: css(mid), right: css(right) };
}

async function measureEdges(url: string): Promise<EdgeColors | null> {
  const image = new Image();
  image.crossOrigin = 'anonymous';
  image.referrerPolicy = 'no-referrer';
  image.decoding = 'async';
  image.src = edgeSampleUrl(url);
  await image.decode();
  const size = 16;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = size;
  const context = canvas.getContext('2d', { willReadFrequently: true });
  if (!context) return null;
  context.drawImage(image, 0, 0, size, size);
  const { data } = context.getImageData(0, 0, size, size);
  return extractEdgeColors(data, size, size);
}

/**
 * The artwork's average colour, drawn from a tiny copy of it on a canvas.
 * YouTube's image hosts send `Access-Control-Allow-Origin: *`, so the canvas
 * stays readable without the extension.
 */
async function measure(url: string): Promise<ArtworkColor> {
  const image = new Image();
  image.crossOrigin = 'anonymous';
  image.referrerPolicy = 'no-referrer';
  image.decoding = 'async';
  // 60px: a size YouTube's pages request, so the CDN has it cached (lib/artwork.ts).
  image.src = artworkAtPixels(url, 60);
  await image.decode();
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = 8;
  const context = canvas.getContext('2d', { willReadFrequently: true })!;
  context.drawImage(image, 0, 0, 8, 8);
  const { data } = context.getImageData(0, 0, 8, 8);
  let r = 0;
  let g = 0;
  let b = 0;
  for (let i = 0; i < data.length; i += 4) {
    r += data[i]!;
    g += data[i + 1]!;
    b += data[i + 2]!;
  }
  const n = data.length / 4;
  [r, g, b] = [r / n, g / n, b / n];
  // Apple darkens the colour behind its dark layout; keep text legible.
  const luminance = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
  const dark = luminance < 0.6;
  const k = dark ? Math.min(1, 0.55 / Math.max(luminance, 0.05)) * 0.6 : 1;
  const scale = (v: number) => Math.round(dark ? Math.min(v * k, 90) : v);
  return { background: `rgb(${scale(r)}, ${scale(g)}, ${scale(b)})`, dark };
}

export function useArtworkColor(url: string | null | undefined): ArtworkColor | null {
  const [color, setColor] = useState<ArtworkColor | null>(() => (url ? cache.get(url) ?? null : null));
  useEffect(() => {
    if (!url) return setColor(null);
    const known = cache.get(url);
    if (known) return setColor(known);
    let live = true;
    measure(url)
      .then((measured) => {
        cache.set(url, measured);
        if (live) setColor(measured);
      })
      .catch(() => {
        // An unreadable image leaves the page in its normal colours.
      });
    return () => {
      live = false;
    };
  }, [url]);
  return color;
}

export function useHeroEdgeColors(url: string | null | undefined, enabled = true): EdgeColors | null {
  const activeUrl = enabled ? url ?? null : null;
  const [colors, setColors] = useState<EdgeColors | null>(() => (activeUrl ? edgeCache.get(activeUrl) ?? null : null));

  useEffect(() => {
    if (!activeUrl) {
      setColors(null);
      return;
    }
    const known = edgeCache.get(activeUrl);
    if (known) {
      setColors(known);
      return;
    }
    let live = true;
    measureEdges(activeUrl)
      .then((measured) => {
        if (!measured) return;
        edgeCache.set(activeUrl, measured);
        if (live) setColors(measured);
      })
      .catch(() => {
        if (live) setColors(null);
      });
    return () => {
      live = false;
    };
  }, [activeUrl]);

  return colors;
}
