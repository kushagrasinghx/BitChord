// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useVersionSwitch } from '@/playback/versionSwitch';
import { usePlayer } from '@/state/player';
import { VersionLoadingSheen, useVersionSwitching } from './VersionSheen';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function Harness() {
  const { switching, sheenVisible } = useVersionSwitching();
  return (
    <div data-switching={switching} data-sheen={sheenVisible} className="relative h-2 w-40">
      <VersionLoadingSheen visible={sheenVisible} />
    </div>
  );
}

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.useFakeTimers();
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  useVersionSwitch.setState({ switching: null, missing: [] });
  usePlayer.setState({
    nowPlaying: {
      videoId: 'song-1',
      title: 'Song 1',
      artist: 'Artist',
      artworkUrl: null,
      durationSec: 180,
      streamInfo: null,
      stream: null,
    },
  });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.useRealTimers();
});

describe('VersionLoadingSheen', () => {
  it('mounts on version switch, holds for 600ms minimum, and unmounts after 450ms exit morph', () => {
    act(() => {
      root.render(<Harness />);
    });
    expect(host.querySelector('[data-version-sheen]')).toBeNull();

    act(() => {
      useVersionSwitch.setState({ switching: 'song-1' });
    });
    const sheen = host.querySelector('[data-version-sheen]');
    expect(sheen).not.toBeNull();
    expect(sheen?.className).toContain('opacity-100');

    // Quick switch completing after 150ms keeps the sheen latched until 600ms total.
    act(() => {
      vi.advanceTimersByTime(150);
      useVersionSwitch.setState({ switching: null });
    });
    expect(host.querySelector('[data-version-sheen]')?.className).toContain('opacity-100');

    act(() => {
      vi.advanceTimersByTime(449);
    });
    expect(host.querySelector('[data-version-sheen]')?.className).toContain('opacity-100');

    // Past 600ms minimum hold, exit fade starts (opacity-0) and unmounts after 450ms.
    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(host.querySelector('[data-version-sheen]')?.className).toContain('opacity-0');

    act(() => {
      vi.advanceTimersByTime(450);
    });
    expect(host.querySelector('[data-version-sheen]')).toBeNull();
  });
});
