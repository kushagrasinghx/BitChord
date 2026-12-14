import { describe, expect, it } from 'vitest';
import { trioFromPixels } from './meshPalette';

function solidPixels(colors: [number, number, number][]): Uint8ClampedArray {
  const out = new Uint8ClampedArray(colors.length * 4);
  colors.forEach(([r, g, b], i) => {
    out[i * 4] = r;
    out[i * 4 + 1] = g;
    out[i * 4 + 2] = b;
    out[i * 4 + 3] = 255;
  });
  return out;
}

function luma([r, g, b]: [number, number, number]): number {
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function chroma([r, g, b]: [number, number, number]): number {
  return Math.max(r, g, b) - Math.min(r, g, b);
}

describe('trioFromPixels', () => {
  it('ignores white borders and extracts rich saturated primary + secondary colours', () => {
    // 60% white border, 25% warm gold, 15% crimson (like a framed pop album cover)
    const pixels = solidPixels([
      ...Array.from({ length: 60 }, (): [number, number, number] => [252, 252, 252]),
      ...Array.from({ length: 25 }, (): [number, number, number] => [230, 175, 45]),
      ...Array.from({ length: 15 }, (): [number, number, number] => [205, 42, 78]),
    ]);
    const trio = trioFromPixels(pixels);
    expect(chroma(trio.prim)).toBeGreaterThan(0.18);
    expect(chroma(trio.acc)).toBeGreaterThan(0.2);
    expect(luma(trio.deep)).toBeLessThan(0.2);
    expect(luma(trio.acc)).toBeGreaterThan(luma(trio.prim));
    // Gold dominates prim (R > G > B), crimson becomes distinct accent (R >> G)
    expect(trio.prim[0]).toBeGreaterThan(trio.prim[2]);
    expect(trio.acc[0]).toBeGreaterThan(trio.acc[1] * 1.4);
  });

  it('keeps black-and-white covers neutral instead of inventing fake colour', () => {
    const pixels = solidPixels([
      ...Array.from({ length: 50 }, (): [number, number, number] => [30, 30, 30]),
      ...Array.from({ length: 50 }, (): [number, number, number] => [210, 210, 210]),
    ]);
    const trio = trioFromPixels(pixels);
    expect(chroma(trio.deep)).toBeLessThan(0.03);
    expect(chroma(trio.prim)).toBeLessThan(0.03);
    expect(chroma(trio.acc)).toBeLessThan(0.04);
  });

  it('keeps dark covers moody and dark', () => {
    const pixels = solidPixels(Array.from({ length: 100 }, (): [number, number, number] => [18, 22, 34]));
    const trio = trioFromPixels(pixels);
    expect(luma(trio.deep)).toBeLessThan(0.14);
    expect(luma(trio.prim)).toBeLessThan(0.28);
  });
});
