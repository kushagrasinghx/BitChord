import { describe, expect, it } from 'vitest';
import { edgeSampleUrl, extractEdgeColors } from './artworkColor';

describe('edgeSampleUrl', () => {
  it('downscales Apple mzstatic hero URLs while preserving aspect ratio', () => {
    const out = edgeSampleUrl('https://is1-ssl.mzstatic.com/image/thumb/Features126/v4/aa/bb/cc/abc/2400x3200bb.jpg');
    expect(out).toBe('https://is1-ssl.mzstatic.com/image/thumb/Features126/v4/aa/bb/cc/abc/128x171bb.jpg');
  });

  it('passes non-resizable URLs through', () => {
    const url = 'https://example.com/artist.jpg';
    expect(edgeSampleUrl(url)).toBe(url);
  });
});

describe('extractEdgeColors', () => {
  it('samples left, mid, and right outer backdrop strips separately', () => {
    const w = 16;
    const h = 16;
    const data = new Uint8ClampedArray(w * h * 4);
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) {
        const i = (y * w + x) * 4;
        if (x <= 2) {
          data[i] = 20;
          data[i + 1] = 40;
          data[i + 2] = 80;
        } else if (x >= w - 3) {
          data[i] = 160;
          data[i + 1] = 100;
          data[i + 2] = 60;
        } else {
          data[i] = 100;
          data[i + 1] = 80;
          data[i + 2] = 70;
        }
        data[i + 3] = 255;
      }
    }

    const result = extractEdgeColors(data, w, h);
    expect(result).toEqual({
      left: 'rgb(20, 40, 80)',
      mid: 'rgb(95, 75, 70)',
      right: 'rgb(160, 100, 60)',
    });
  });

  it('returns null for undersized grids', () => {
    expect(extractEdgeColors(new Uint8ClampedArray(16), 2, 2)).toBeNull();
  });
});
