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
let glDraws = 0;
let frameRequests = 0;
let webglEnabled = false;
const fallbackDraws = () => fills / (1 + GRID * GRID);
const fetchArtwork = vi.fn(async () => new Response(new Blob(['mock artwork'], { type: 'image/png' })));
const dataUrl = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jf2sAAAAASUVORK5CYII=';

class FakeImage {
  naturalWidth = 60;
  naturalHeight = 60;
  decoding = 'async';
  src = '';
  async decode() {}
}

// Make the asynchronous byte-to-image pipeline deterministic in happy-dom.
class FakeFileReader {
  result: string | null = null;
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  readAsDataURL(_blob: Blob) {
    this.result = dataUrl;
    this.onload?.();
  }
}

class FakeResizeObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
}

function fakeWebGL() {
  return {
    VERTEX_SHADER: 1, FRAGMENT_SHADER: 2, COMPILE_STATUS: 3,
    LINK_STATUS: 4, ARRAY_BUFFER: 5, STATIC_DRAW: 6,
    TEXTURE0: 7, TEXTURE1: 8, TEXTURE_2D: 9,
    TEXTURE_MIN_FILTER: 10, TEXTURE_MAG_FILTER: 11,
    TEXTURE_WRAP_S: 12, TEXTURE_WRAP_T: 13, LINEAR: 14,
    CLAMP_TO_EDGE: 15, UNPACK_FLIP_Y_WEBGL: 16, RGBA: 17,
    UNSIGNED_BYTE: 18, NO_ERROR: 0, TRIANGLES: 19,
    createShader: () => ({}), shaderSource() {}, compileShader() {},
    getShaderParameter: () => true, deleteShader() {},
    createProgram: () => ({}), attachShader() {}, linkProgram() {},
    getProgramParameter: () => true, deleteProgram() {},
    createBuffer: () => ({}), bindBuffer() {}, bufferData() {}, useProgram() {},
    getAttribLocation: () => 0, enableVertexAttribArray() {}, vertexAttribPointer() {},
    getUniformLocation: () => ({}), uniform1i() {}, uniform1f() {}, uniform2f() {},
    createTexture: () => ({}), activeTexture() {}, bindTexture() {}, texParameteri() {},
    pixelStorei() {}, texImage2D() {}, getError: () => 0, deleteTexture() {},
    deleteBuffer() {}, viewport() {}, drawArrays: () => glDraws++, isContextLost: () => false,
  };
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'requestAnimationFrame', 'cancelAnimationFrame', 'performance'] });
  const request = window.requestAnimationFrame;
  vi.spyOn(window, 'requestAnimationFrame').mockImplementation(callback => {
    frameRequests++;
    return request(callback);
  });
  fetchArtwork.mockClear();
  vi.stubGlobal('fetch', fetchArtwork);
  vi.stubGlobal('caches', undefined);
  vi.stubGlobal('Image', FakeImage);
  vi.stubGlobal('FileReader', FakeFileReader);
  vi.stubGlobal('ResizeObserver', FakeResizeObserver);
  webglEnabled = false;
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockImplementation(((kind: string) => {
    if (kind === 'webgl') return webglEnabled ? fakeWebGL() : null;
    if (kind !== '2d') return null;
    return {
      fillRect: () => fills++,
      createRadialGradient: () => ({ addColorStop() {} }),
      set fillStyle(_: unknown) {},
      clearRect() {}, drawImage() {}, filter: 'none',
      getImageData: () => ({ data: new Uint8ClampedArray(24 * 24 * 4).fill(128) }),
    };
  }) as never);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  fills = glDraws = frameRequests = 0;
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

const settle = () => act(() => vi.advanceTimersByTime(500));
const advanceSecond = () => act(() => vi.advanceTimersByTime(1000));
const renderer = () => host.querySelector('[data-backdrop-renderer]')?.getAttribute('data-backdrop-renderer');

async function settleArtwork() {
  // Flush the async fetch/decode pipeline, then let React commit the renderer.
  await act(async () => { await vi.advanceTimersByTimeAsync(500); });
  settle();
}

describe('MeshBackdrop', () => {
  it('draws about 30 times a second while playing without artwork or WebGL', () => {
    act(() => root.render(<MeshBackdrop artworkUrl={null} playing />));
    settle();
    expect(renderer()).toBe('palette');
    fills = frameRequests = 0;
    advanceSecond();
    expect(frameRequests).toBeLessThanOrEqual(35);
    expect(fallbackDraws()).toBeGreaterThanOrEqual(25);
    expect(fallbackDraws()).toBeLessThanOrEqual(35);
    expect(fetchArtwork).not.toHaveBeenCalled();
  });

  it('holds the fallback still when not playing', () => {
    act(() => root.render(<MeshBackdrop artworkUrl={null} playing={false} />));
    settle();
    expect(fallbackDraws()).toBeGreaterThan(0);
    fills = 0;
    advanceSecond();
    expect(fallbackDraws()).toBe(0);
  });

  it('draws the artwork WebGL path about 30 times a second', async () => {
    webglEnabled = true;
    act(() => root.render(<MeshBackdrop artworkUrl="https://example.com/flow-playing.png" playing />));
    await settleArtwork();
    expect(renderer()).toBe('webgl-artwork');
    expect(glDraws).toBeGreaterThan(0);
    expect(fetchArtwork).toHaveBeenCalledTimes(1);
    glDraws = frameRequests = 0;
    advanceSecond();
    expect(frameRequests).toBeLessThanOrEqual(35);
    expect(glDraws).toBeGreaterThanOrEqual(25);
    expect(glDraws).toBeLessThanOrEqual(35);
  });

  it('initializes WebGL artwork and holds it still while paused', async () => {
    webglEnabled = true;
    act(() => root.render(<MeshBackdrop artworkUrl="https://example.com/flow-paused.png" playing={false} />));
    await settleArtwork();
    expect(renderer()).toBe('webgl-artwork');
    expect(glDraws).toBeGreaterThan(0);
    glDraws = 0;
    advanceSecond();
    expect(glDraws).toBe(0);
  });

  it('deduplicates concurrent loads and reuses RAM artwork on remount', async () => {
    const url = 'https://example.com/flow-shared.png';
    act(() => root.render(<><MeshBackdrop artworkUrl={url} playing={false} /><MeshBackdrop artworkUrl={url} playing={false} /></>));
    await settleArtwork();
    expect(fetchArtwork).toHaveBeenCalledTimes(1);
    expect(host.querySelectorAll('[data-backdrop-renderer="css-artwork"]')).toHaveLength(2);
    act(() => root.render(null));
    act(() => root.render(<MeshBackdrop artworkUrl={url} playing={false} />));
    await settleArtwork();
    expect(renderer()).toBe('css-artwork');
    expect(fetchArtwork).toHaveBeenCalledTimes(1);
  });
});
