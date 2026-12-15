// @vitest-environment happy-dom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { BitPerfectMark, LosslessWave } from './QualityBadge';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.useFakeTimers();
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.useRealTimers();
});

describe('LosslessWave', () => {
  it('draws the waves into the solid confirmed symbol when the same track finishes upgrading', () => {
    act(() => {
      root.render(createElement(LosslessWave, { animated: true, trackKey: 'vid1' }));
    });
    const wavePaths = [...host.querySelectorAll<SVGPathElement>('path.animate-lossless-wave')];
    expect(wavePaths).toHaveLength(3);
    expect(wavePaths.map((p) => p.style.animationDelay)).toEqual(['0ms', '-1360ms', '-1120ms']);

    // Upgrade completes for the same track -> plays resolve + seal + bloom finale.
    act(() => {
      root.render(createElement(LosslessWave, { animated: false, trackKey: 'vid1' }));
    });
    const resolvePaths = [...host.querySelectorAll<SVGPathElement>('path.animate-lossless-resolve')];
    expect(resolvePaths).toHaveLength(3);
    expect(resolvePaths.map((p) => p.style.animationDelay)).toEqual(['0ms', '75ms', '150ms']);
    expect(host.querySelector('path[data-seal="true"]')).not.toBeNull();
    expect(host.querySelector('g.animate-lossless-bloom')).not.toBeNull();

    // After finale settles, leaves the crisp static symbol cleanly.
    act(() => {
      vi.advanceTimersByTime(850);
    });
    expect(host.querySelectorAll('path.animate-lossless-resolve')).toHaveLength(0);
    expect(host.querySelector('path[data-solid="true"]')).not.toBeNull();
  });

  it('skips the resolve finale when switching directly to another track', () => {
    act(() => {
      root.render(createElement(LosslessWave, { animated: true, trackKey: 'vid1' }));
    });
    act(() => {
      root.render(createElement(LosslessWave, { animated: false, trackKey: 'vid2' }));
    });
    expect(host.querySelectorAll('path.animate-lossless-resolve')).toHaveLength(0);
    expect(host.querySelector('path[data-solid="true"]')).not.toBeNull();
  });
});

describe('BitPerfectMark', () => {
  it('streams the upgrading wave loop and locks with draw-in + bloom into static when engaged', () => {
    act(() => {
      root.render(createElement(BitPerfectMark, { animated: true, trackKey: 'vid-bp-up' }));
    });
    expect(host.querySelector('path.animate-bitperfect-wave')).not.toBeNull();

    act(() => {
      root.render(createElement(BitPerfectMark, { animated: false, animateOnEnter: true, trackKey: 'vid-bp-up' }));
    });
    expect(host.querySelector('path.animate-bitperfect-resolve')).not.toBeNull();
    expect(host.querySelector('g.animate-bitperfect-bloom')).not.toBeNull();

    act(() => {
      vi.advanceTimersByTime(1750);
    });
    expect(host.querySelector('path.animate-bitperfect-resolve')).toBeNull();
    expect(host.querySelector('path[data-solid="true"]')).not.toBeNull();
  });

  it('plays the vector draw-in and bloom once on entry, then stays static', () => {
    act(() => {
      root.render(createElement(BitPerfectMark, { animateOnEnter: true, trackKey: 'vid-bp' }));
    });
    expect(host.querySelector('path.animate-bitperfect-resolve')).not.toBeNull();
    expect(host.querySelector('g.animate-bitperfect-bloom')).not.toBeNull();

    act(() => {
      vi.advanceTimersByTime(850);
    });
    expect(host.querySelector('path.animate-bitperfect-resolve')).not.toBeNull();

    act(() => {
      vi.advanceTimersByTime(900);
    });
    expect(host.querySelector('path.animate-bitperfect-resolve')).toBeNull();
    expect(host.querySelector('path[data-solid="true"]')).not.toBeNull();
  });

  it('renders static immediately when animateOnEnter is false', () => {
    act(() => {
      root.render(createElement(BitPerfectMark, { animateOnEnter: false, trackKey: 'vid-bp-2' }));
    });
    expect(host.querySelector('path.animate-bitperfect-resolve')).toBeNull();
    expect(host.querySelector('path[data-solid="true"]')).not.toBeNull();
  });
});
