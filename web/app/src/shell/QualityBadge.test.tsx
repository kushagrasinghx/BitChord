// @vitest-environment happy-dom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { LosslessWave } from './QualityBadge';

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
});

describe('LosslessWave', () => {
  it('renders a static path at rest and 3 clipped wave-drawn arches when animated', () => {
    act(() => {
      root.render(createElement(LosslessWave, { animated: false }));
    });
    expect(host.querySelectorAll('path')).toHaveLength(1);
    expect(host.querySelector('.animate-lossless-wave')).toBeNull();

    act(() => {
      root.render(createElement(LosslessWave, { animated: true }));
    });
    const animatedPaths = [...host.querySelectorAll<SVGPathElement>('path.animate-lossless-wave')];
    expect(animatedPaths).toHaveLength(3);
    expect(host.querySelector('clipPath')).not.toBeNull();
    expect(host.querySelectorAll('path[opacity]')).toHaveLength(0);
    expect(animatedPaths.map((p) => p.style.animationDelay)).toEqual(['0ms', '-1360ms', '-1120ms']);
  });
});
