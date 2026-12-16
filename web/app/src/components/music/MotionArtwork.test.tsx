// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MotionArtwork } from './MotionArtwork';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
let reportInView: (...visible: boolean[]) => void;
const play = vi.fn(() => Promise.resolve());
const pause = vi.fn();

beforeEach(() => {
  vi.stubGlobal(
    'IntersectionObserver',
    class {
      constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
        reportInView = (...visible) => act(() => callback(visible.map((isIntersecting) => ({ isIntersecting }))));
      }
      observe() {}
      disconnect() {}
    },
  );
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockImplementation(play);
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(pause);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  play.mockClear();
  pause.mockClear();
});

const motion = { url: 'https://example.com/clip.m3u8', fallbackUrl: null } as never;
const render = (playing: boolean) => act(() => root.render(<MotionArtwork motion={motion} playing={playing} />));

describe('MotionArtwork', () => {
  it('plays while on screen, and holds still while scrolled out of view', () => {
    render(true);
    expect(play).toHaveBeenCalledTimes(1);

    reportInView(false);
    expect(pause).toHaveBeenCalledTimes(1);

    reportInView(true);
    expect(play).toHaveBeenCalledTimes(2);
  });

  it("doesn't autoplay while out of view, so a source attached later stays still", () => {
    render(true);
    const video = host.querySelector('video')!;
    expect(video.autoplay).toBe(true);
    reportInView(false);
    expect(video.autoplay).toBe(false);
    reportInView(true);
    expect(video.autoplay).toBe(true);
  });

  it('follows the latest change when one report carries several', () => {
    render(true);
    reportInView(false);
    reportInView(false, true);
    expect(play).toHaveBeenCalledTimes(2);
  });

  it('stays still when not playing, even on screen', () => {
    render(false);
    reportInView(true);
    expect(play).not.toHaveBeenCalled();
    expect(pause).toHaveBeenCalled();
  });

  it('plays local downloaded bitchord-thumb:// MP4 clips directly without HLS', () => {
    const localMotion = { url: 'bitchord-thumb://track/After%20Hours.mp4', fallbackUrl: null } as never;
    act(() => root.render(<MotionArtwork motion={localMotion} playing />));
    const video = host.querySelector('video')!;
    expect(video.getAttribute('src')).toBe('bitchord-thumb://track/After%20Hours.mp4');
    expect(play).toHaveBeenCalled();
  });
});
