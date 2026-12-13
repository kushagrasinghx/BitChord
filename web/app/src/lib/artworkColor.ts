import { useEffect, useState } from 'react';
import { artworkAtPixels } from './artwork';

export interface ArtworkColor {
  /** The background colour behind the page ("joe colour", report §3). */
  background: string;
  /** Whether text on it should be light (a dark colour) or dark. */
  dark: boolean;
  /** A chromatic accent colour sampled from the artwork, if it isn't grayscale. */
  accent?: string | null;
}

const cache = new Map<string, ArtworkColor>();

function hexByte(n: number): string {
  return Math.max(0, Math.min(255, Math.round(n))).toString(16).padStart(2, '0');
}

function toHex(r: number, g: number, b: number): string {
  return `#${hexByte(r)}${hexByte(g)}${hexByte(b)}`;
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
  let bestScore = 0;
  let bestRgb: [number, number, number] | null = null;
  for (let i = 0; i < data.length; i += 4) {
    const pr = data[i]!;
    const pg = data[i + 1]!;
    const pb = data[i + 2]!;
    r += pr;
    g += pg;
    b += pb;
    const max = Math.max(pr, pg, pb);
    const min = Math.min(pr, pg, pb);
    const chroma = max - min;
    const luma = 0.2126 * pr + 0.7152 * pg + 0.0722 * pb;
    if (chroma >= 24 && luma >= 28 && luma <= 232) {
      const score = chroma * (1 - Math.abs(luma - 130) / 160);
      if (score > bestScore) {
        bestScore = score;
        bestRgb = [pr, pg, pb];
      }
    }
  }
  const n = data.length / 4;
  [r, g, b] = [r / n, g / n, b / n];
  const avgChroma = Math.max(r, g, b) - Math.min(r, g, b);
  const accent = bestRgb ? toHex(...bestRgb) : avgChroma >= 20 ? toHex(r, g, b) : null;
  // Apple darkens the colour behind its dark layout; keep text legible.
  const luminance = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
  const dark = luminance < 0.6;
  const k = dark ? Math.min(1, 0.55 / Math.max(luminance, 0.05)) * 0.6 : 1;
  const scale = (v: number) => Math.round(dark ? Math.min(v * k, 90) : v);
  return { background: `rgb(${scale(r)}, ${scale(g)}, ${scale(b)})`, dark, accent };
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
