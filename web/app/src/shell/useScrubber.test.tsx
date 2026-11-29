// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const audio = Object.assign(document.createElement('audio'), {});
Object.defineProperties(audio, {
  duration: { value: 200 },
  paused: { value: false },
  currentTime: { value: 30, writable: true },
});
vi.mock('@/state/player', () => ({
  getAudio: () => audio,
  getPlayhead: () => null,
  getMixBeat: () => null,
  usePlayer: (pick: (s: object) => unknown) => pick({ status: 'playing', deck: 0, mixing: false, seek: () => {} }),
}));
const { useScrubber } = await import('./useScrubber');

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
let draws = 0;

function Bar() {
  const { bar } = useScrubber();
  return <div ref={bar} />;
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'requestAnimationFrame', 'cancelAnimationFrame', 'performance'] });
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  act(() => root.render(<Bar />));
  const bar = host.firstElementChild as HTMLElement;
  const setProperty = bar.style.setProperty.bind(bar.style);
  bar.style.setProperty = (name: string, ...rest: [string, string?]) => {
    if (name === '--progress') draws++;
    setProperty(name, ...rest);
  };
  draws = 0;
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.useRealTimers();
});

describe('useScrubber', () => {
  it('redraws a steadily playing bar about four times a second, not every frame', () => {
    vi.advanceTimersByTime(1000);
    expect(draws).toBeGreaterThanOrEqual(3);
    expect(draws).toBeLessThanOrEqual(5);
  });

  it('keeps that pace after several seeks, rather than adding a loop for each', () => {
    for (let i = 0; i < 5; i++) audio.dispatchEvent(new Event('seeked'));
    draws = 0;
    vi.advanceTimersByTime(1000);
    expect(draws).toBeLessThanOrEqual(5);
  });
});
