// @vitest-environment happy-dom
import { afterAll, describe, expect, it, vi } from 'vitest';

const shakaCalls = { load: 0, unload: 0 };
vi.mock('shaka-player/dist/shaka-player.compiled', () => ({
  default: {
    Player: class {
      configure() {}
      async attach() {}
      addEventListener() {}
      async load() {
        shakaCalls.load++;
      }
      async unload() {
        shakaCalls.unload++;
      }
      getVariantTracks() {
        return [{ active: true, height: 144, videoCodec: 'avc1' }];
      }
    },
  },
}));
const { followVideo, stopVideo } = await import('./videoDeck');
const { getVideoElement, useVideo } = await import('@/state/video');

// The picture's first frame is there as soon as it loads.
Object.defineProperty(getVideoElement(), 'readyState', { get: () => HTMLMediaElement.HAVE_ENOUGH_DATA });
let hidden = false;
Object.defineProperty(document, 'hidden', { configurable: true, get: () => hidden });
const setHidden = (value: boolean) => {
  hidden = value;
  document.dispatchEvent(new Event('visibilitychange'));
};

const engine = {
  videoStream: async () => ({ videoId: 'clip', manifest: '<MPD/>', aspect: 16 / 9, heights: [1080, 720, 144] }),
};

afterAll(() => stopVideo());

describe('videoDeck', () => {
  it("stops decoding a hidden page's picture, and keeps its place on screen until it's back", async () => {
    const shown: (string | null)[] = [];
    useVideo.subscribe((state) => shown.push(state.videoId));
    useVideo.setState({ surfaces: 1 });

    followVideo(engine as never, document.createElement('audio'));
    await vi.waitFor(() => expect(useVideo.getState().videoId).toBe('clip'));

    const unloads = shakaCalls.unload;
    setHidden(true);
    await vi.waitFor(() => expect(shakaCalls.unload).toBe(unloads + 1));
    expect(useVideo.getState().videoId).toBe('clip');

    const loads = shakaCalls.load;
    setHidden(false);
    await vi.waitFor(() => expect(shakaCalls.load).toBe(loads + 1));
    await vi.waitFor(() => expect(useVideo.getState().videoId).toBe('clip'));

    // The full-screen player reads videoId: it never dropped, so its layout never jumped.
    expect(shown.slice(shown.indexOf('clip'))).not.toContain(null);
  });
});
