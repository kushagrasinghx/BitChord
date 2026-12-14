// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PLAYING_BAR_MINIMUMS, PlayingIndicator, playingBarHeight } from './PlayingIndicator';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

describe('PlayingIndicator', () => {
  it('computes asymmetric Android bar heights bounded between minimum and 1', () => {
    PLAYING_BAR_MINIMUMS.forEach((min, index) => {
      const peak = 260 + index * 50;
      const duration = 520 + index * 130;
      expect(playingBarHeight(index, min, 0)).toBeCloseTo(min, 5);
      expect(playingBarHeight(index, min, peak)).toBeCloseTo(1, 5);
      expect(playingBarHeight(index, min, duration)).toBeCloseTo(min, 5);
      expect(playingBarHeight(index, min, 2 * duration - peak)).toBeCloseTo(1, 5);
      for (let ms = 0; ms <= 2000; ms += 37) {
        const h = playingBarHeight(index, min, ms);
        expect(h).toBeGreaterThanOrEqual(min - 1e-6);
        expect(h).toBeLessThanOrEqual(1 + 1e-6);
      }
    });
  });

  it('renders a 3-bar indicator with plate by default and unplated when requested', () => {
    act(() => root.render(<PlayingIndicator playing={false} />));
    const plated = host.querySelector('[aria-label="Now playing"]')!;
    expect(plated.className).toContain('bg-[rgb(0_0_0/0.52)]');
    expect(plated.querySelectorAll(':scope > span > span').length).toBe(3);

    act(() => root.render(<PlayingIndicator playing={false} plate={false} />));
    const bare = host.querySelector('[aria-label="Now playing"]')!;
    expect(bare.className).not.toContain('bg-[rgb(0_0_0/0.52)]');
    expect(bare.querySelectorAll(':scope > span > span').length).toBe(3);
  });
});
