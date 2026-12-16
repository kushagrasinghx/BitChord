// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const mockShakaAttach = vi.fn().mockResolvedValue(undefined);
const mockShakaDetach = vi.fn().mockResolvedValue(undefined);
const mockShakaUnload = vi.fn().mockResolvedValue(undefined);
const mockShakaLoad = vi.fn().mockResolvedValue(undefined);
let attachedElement: HTMLMediaElement | null = null;

vi.mock('shaka-player/dist/shaka-player.compiled', () => {
  class FakePlayer {
    static isBrowserSupported = () => true;
    configure = vi.fn();
    attach = async (el: HTMLMediaElement) => {
      attachedElement = el;
      await mockShakaAttach(el);
    };
    detach = async () => {
      attachedElement = null;
      await mockShakaDetach();
    };
    getMediaElement = () => attachedElement;
    unload = async () => {
      await mockShakaUnload();
    };
    load = async (...args: unknown[]) => {
      await mockShakaLoad(...args);
      if (attachedElement) {
        Object.defineProperty(attachedElement, 'readyState', { value: 4, configurable: true });
        attachedElement.dispatchEvent(new Event('canplay'));
      }
    };
    getNetworkingEngine = () => ({ registerRequestFilter: vi.fn() });
    addEventListener = vi.fn();
    getVariantTracks = () => [
      {
        active: true,
        audioCodec: 'mp4a.40.2',
        audioBandwidth: 128000,
        bandwidth: 128000,
        audioSamplingRate: 44100,
        channelsCount: 2,
        originalAudioId: '140',
      },
    ];
    selectVariantTrack = vi.fn();
  }
  return {
    default: {
      polyfill: { installAll: vi.fn() },
      Player: FakePlayer,
      net: {
        NetworkingEngine: { registerScheme: vi.fn(), PluginPriority: { FALLBACK: 1 } },
        HttpFetchPlugin: { parse: vi.fn() },
      },
      util: { Error: class extends Error {} },
    },
  };
});

const mockAddonStreamFor = vi.fn().mockResolvedValue(null);
const mockStreamForKey = vi.fn();

vi.mock('@/addons/resolve', async () => {
  const actual = await vi.importActual<typeof import('@/addons/resolve')>('@/addons/resolve');
  return {
    ...actual,
    addonStreamFor: (...args: unknown[]) => mockAddonStreamFor(...args),
    streamForKey: (...args: unknown[]) => mockStreamForKey(...args),
  };
});

vi.mock('@/desktop', () => ({
  desktop: {
    platform: 'win32',
    downloads: {
      exists: vi.fn().mockResolvedValue(true),
      save: vi.fn(),
      reveal: vi.fn(),
    },
  },
}));

const mockGetInnertube = vi.fn();
const mockResolvePlayer = vi.fn();

vi.mock('./youtube/innertube', () => ({
  getInnertube: (...args: unknown[]) => mockGetInnertube(...args),
  getSignedInnertube: vi.fn(),
}));

vi.mock('./youtube/resolver', () => ({
  CLIENT_ATTEMPTS: 1,
  usesWebPo: () => false,
  excludeClient: vi.fn(),
  playerRequest: vi.fn(),
  resolvePlayer: (...args: unknown[]) => mockResolvePlayer(...args),
  UnplayableError: class extends Error {
    ageGated = false;
  },
}));

vi.mock('./youtube/botguard', () => ({
  botguard: { init: vi.fn().mockResolvedValue(undefined), coldStartToken: vi.fn(), mint: vi.fn() },
}));

vi.mock('./youtube/premium', () => ({
  premiumRouteActive: () => false,
}));

import { useDownloads } from './download';
import { fetchTrackAudio } from './automix/fetchAudio';
import { YouTubeEngine } from './youtube/engine';

beforeEach(() => {
  attachedElement = null;
  mockShakaAttach.mockClear();
  mockShakaDetach.mockClear();
  mockShakaUnload.mockClear();
  mockShakaLoad.mockClear();
  mockAddonStreamFor.mockClear();
  mockStreamForKey.mockClear();
  mockGetInnertube.mockReset();
  mockResolvePlayer.mockReset();
  useDownloads.setState({ active: {}, activeMeta: {}, downloaded: {}, meta: {}, failed: {}, collections: {} });
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

function makeFakeAudio(): HTMLAudioElement {
  const target = new EventTarget();
  let srcVal = '';
  let durationVal = 210;
  let readyStateVal = 0;
  let pausedVal = true;
  let mutedVal = false;
  let currentTimeVal = 0;

  const audio = {
    preload: 'auto',
    crossOrigin: 'anonymous',
    error: null,
    get src() {
      return srcVal;
    },
    set src(value: string) {
      srcVal = value;
    },
    get duration() {
      return durationVal;
    },
    get readyState() {
      return readyStateVal;
    },
    get paused() {
      return pausedVal;
    },
    get muted() {
      return mutedVal;
    },
    set muted(value: boolean) {
      mutedVal = value;
    },
    get currentTime() {
      return currentTimeVal;
    },
    set currentTime(value: number) {
      currentTimeVal = value;
    },
    getAttribute: vi.fn((attr: string) => (attr === 'src' ? (srcVal || null) : null)),
    removeAttribute: vi.fn((attr: string) => {
      if (attr === 'src') srcVal = '';
    }),
    load: vi.fn(() => {
      if (srcVal) {
        readyStateVal = 4;
        queueMicrotask(() => {
          target.dispatchEvent(new Event('loadedmetadata'));
          target.dispatchEvent(new Event('canplay'));
        });
      } else {
        readyStateVal = 0;
      }
    }),
    play: vi.fn(async () => {
      pausedVal = false;
      readyStateVal = 4;
    }),
    pause: vi.fn(() => {
      pausedVal = true;
    }),
    addEventListener: target.addEventListener.bind(target),
    removeEventListener: target.removeEventListener.bind(target),
    dispatchEvent: target.dispatchEvent.bind(target),
  };
  return audio as unknown as HTMLAudioElement;
}

describe('local download playback & transitions', () => {
  it('plays locally downloaded track without touching network or Shaka, then transitions cleanly to a stream and back', async () => {
    useDownloads.setState({
      downloaded: { 'yt-local': 'C:\\Music\\BitChord\\songs\\Artist - Local Song.flac' },
      meta: {
        'yt-local': {
          track: {
            videoId: 'yt-local',
            title: 'Local Song',
            artists: [{ id: null, name: 'Artist' }],
            album: { id: null, name: 'Offline Album' },
            durationSec: 210,
            explicit: false,
            thumbnail: 'bitchord-cover://track/Artist%20-%20Local%20Song.flac',
            index: 1,
            plays: null,
          },
          ext: 'flac',
          sizeBytes: 25 * 1024 * 1024,
          downloadedAt: 1000,
        },
      },
    });

    const audio = makeFakeAudio();
    const engine = new YouTubeEngine(audio);

    // 1. Local track plays directly from bitchord-local:// without calling Innertube or Shaka.
    const localLoaded = await engine.load('yt-local', { autoplay: true });
    expect(mockShakaLoad).not.toHaveBeenCalled();
    expect(localLoaded.stream.mode).toBe('local');
    expect(localLoaded.stream.codec).toBe('FLAC');
    expect(localLoaded.client).toBe('Local Storage');
    expect(audio.src).toContain('bitchord-local://track/Artist%20-%20Local%20Song.flac');
    expect(mockGetInnertube).not.toHaveBeenCalled();

    // 2. Switching to an online addon stream clears local audio and re-attaches Shaka seamlessly.
    mockStreamForKey.mockResolvedValue({
      url: 'https://cdn.example.com/stream.m4a',
      transport: null,
      format: { codec: 'aac', kbps: 256, sampleRateHz: 44100, bitDepth: null },
      durationSec: 200,
      configId: 'addon-1',
      sourceName: 'TestAddon',
      trackId: 't1',
      belowRequest: false,
    });
    const streamLoaded = await engine.load('src:addon-1::t1', {
      autoplay: true,
      meta: { title: 'Stream Song', artist: 'Singer', album: null, durationSec: 200, artworkUrl: null },
    });
    expect(streamLoaded.stream.mode).toBe('addon');
    expect(audio.getAttribute('src')).toBeNull();
    expect(mockShakaAttach).toHaveBeenCalledTimes(1);
    expect(mockShakaLoad).toHaveBeenCalledTimes(1);

    // 3. Switching back from a stream to a local track unloads & detaches Shaka before playing local audio.
    const backLocal = await engine.load('yt-local', { autoplay: true });
    expect(backLocal.stream.mode).toBe('local');
    expect(mockShakaUnload).toHaveBeenCalled();
    expect(mockShakaDetach).toHaveBeenCalledTimes(1);
    expect(audio.src).toContain('bitchord-local://track/Artist%20-%20Local%20Song.flac');
  });

  it('reads local download bytes directly in fetchTrackAudio for Automix transitions', async () => {
    useDownloads.setState({
      downloaded: { 'yt-local': 'C:\\Music\\BitChord\\songs\\Mix Track.m4a' },
    });
    const localBytes = new Uint8Array([0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70]);
    const mockFetch = vi.fn().mockResolvedValue({
      ok: true,
      headers: new Headers({ 'content-type': 'audio/mp4' }),
      arrayBuffer: async () => localBytes.buffer.slice(0),
    });
    vi.stubGlobal('fetch', mockFetch);

    const res = await fetchTrackAudio('yt-local');
    expect(mockFetch).toHaveBeenCalledWith('bitchord-local://track/Mix%20Track.m4a', expect.any(Object));
    expect(mockGetInnertube).not.toHaveBeenCalled();
    expect(new Uint8Array(res.bytes)).toEqual(localBytes);
  });
});
