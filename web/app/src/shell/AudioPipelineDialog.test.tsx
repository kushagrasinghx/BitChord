// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useUi } from '@/state/ui';
import { AudioPipelineDialog } from './AudioPipelineDialog';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  useUi.setState({ audioPipelineOpen: true });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  useUi.setState({ audioPipelineOpen: false });
  vi.restoreAllMocks();
});

describe('AudioPipelineDialog pill scrollbar', () => {
  it('uses the vertical pill shape at the same size and only shows when pointer moves near the scroll edge', () => {
    act(() => root.render(<AudioPipelineDialog />));

    const trackBefore = document.body.querySelector('[data-pipeline-scrollbar-track]');
    expect(trackBefore).toBeNull();

    const scrollEl = document.body.querySelector<HTMLDivElement>('div.overflow-y-auto');
    expect(scrollEl).not.toBeNull();
    const wrap = scrollEl!.parentElement!;

    Object.defineProperty(scrollEl!, 'scrollHeight', { configurable: true, value: 900 });
    Object.defineProperty(scrollEl!, 'clientHeight', { configurable: true, value: 400 });

    act(() => {
      scrollEl!.dispatchEvent(new Event('scroll'));
    });

    const track = document.body.querySelector<HTMLDivElement>('[data-pipeline-scrollbar-track]');
    const thumb = document.body.querySelector<HTMLDivElement>('[data-pipeline-scrollbar-thumb]');
    expect(track).not.toBeNull();
    expect(thumb).not.toBeNull();

    // Same size (w-1.5, clamped 28..52px) with true rounded-pill styling.
    expect(thumb!.className).toContain('rounded-pill');
    expect(thumb!.className).toContain('w-1.5');
    expect(thumb!.className).not.toContain('rounded-full');
    expect(thumb!.style.height).toBe('52px');

    // Wheel scrolling alone does not reveal it when the mouse is away.
    expect(track!.getAttribute('data-visible')).toBeNull();
    expect(track!.className).toContain('opacity-0');

    vi.spyOn(wrap, 'getBoundingClientRect').mockReturnValue({
      left: 0,
      top: 0,
      right: 350,
      bottom: 400,
      width: 350,
      height: 400,
      x: 0,
      y: 0,
      toJSON: () => ({}),
    });

    act(() => {
      wrap.dispatchEvent(new PointerEvent('pointermove', { bubbles: true, clientX: 150, clientY: 120, pointerType: 'mouse' }));
    });
    expect(track!.getAttribute('data-visible')).toBeNull();

    act(() => {
      wrap.dispatchEvent(new PointerEvent('pointermove', { bubbles: true, clientX: 330, clientY: 120, pointerType: 'mouse' }));
    });
    expect(track!.getAttribute('data-visible')).toBe('true');
    expect(track!.className).toContain('opacity-100');
  });
});
