// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { GRID } from '@/lib/meshPalette';
import { MeshBackdrop } from './MeshBackdrop';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
let fills = 0;
let frameRequests = 0;
// The 2D fallback paints the base colour and then one gradient per cell.
const draws = () => fills / (1 + GRID * GRID);

beforeEach(() => {
  // Fake timers step requestAnimationFrame at 60 Hz.
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'requestAnimationFrame', 'cancelAnimationFrame', 'performance'] });
  const request = window.requestAnimationFrame;
  vi.spyOn(window, 'requestAnimationFrame').mockImplementation((callback) => {
    frameRequests++;
    return request(callback);
  });
  // No WebGL here: the mesh draws with its 2D fallback, whose fills are counted.
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockImplementation(((kind: string) =>
    kind === '2d'
      ? {
          fillRect: () => fills++,
          createRadialGradient: () => ({ addColorStop() {} }),
          set fillStyle(_: unknown) {},
        }
      : null) as never);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  fills = 0;
  frameRequests = 0;
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
  vi.useRealTimers();
});

const settle = () => act(() => vi.advanceTimersByTime(500));

describe('MeshBackdrop', () => {
  it('draws about 30 times a second while playing, asking for a frame only for each', () => {
    act(() => root.render(<MeshBackdrop artworkUrl={null} playing />));
    settle();
    fills = 0;
    frameRequests = 0;
    act(() => vi.advanceTimersByTime(1000));
    expect(frameRequests).toBeLessThanOrEqual(35);
    expect(draws()).toBeGreaterThanOrEqual(25);
    expect(draws()).toBeLessThanOrEqual(35);
  });

  it('holds still when not playing', () => {
    act(() => root.render(<MeshBackdrop artworkUrl={null} playing={false} />));
    settle();
    fills = 0;
    act(() => vi.advanceTimersByTime(1000));
    expect(draws()).toBe(0);
  });
});
