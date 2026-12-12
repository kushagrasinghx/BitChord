import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { artworkAtPixels } from '@/lib/artwork';
import {
  cachedBackdropTrio,
  cachedMeshPalette,
  FALLBACK_TRIO,
  GRID,
  trioFromPixels,
  trioFromCells,
  type BackdropTrio,
  type Vec3,
} from '@/lib/meshPalette';

const FRAME_MS = 1000 / 30;
const FADE_MS = 1400;
const MAX_BACKING_DIM = 480;
const BACKDROP_ARTWORK_SIZE = 60;
const ARTWORK_CACHE_LIMIT = 50;
// Dedicated, versioned cache: never evict any other BitChord resources.
const ARTWORK_STORAGE_NAME = 'bitchord-backdrop-artwork-v1';
const RETRY_DELAY_MS = 2500;
const FAILURE_COOLDOWN_MS = 30000;

type BackdropArtwork = {
  image: HTMLImageElement;
  localUrl: string;
  trio: BackdropTrio | null;
};

// Key by the normalized request URL, so prewarming and mounting share even
// an in-flight download. Data URLs let every consumer reuse the same bytes
// without another CDN request or object-URL lifetime management.
const artworkCache = new Map<string, BackdropArtwork>();
const artworkPending = new Map<string, Promise<BackdropArtwork>>();
type ArtworkCooldown = { until: number; recoverable: boolean };
const artworkCooldown = new Map<string, ArtworkCooldown>();
let storageQueue: Promise<unknown> = Promise.resolve();

// Serialize writes/evictions within this tab. Cache Storage is optional (e.g.
// unavailable on insecure origins, restricted browsers, or when quota is full).
async function openArtworkStorage(): Promise<Cache | null> {
  try {
    return typeof caches !== 'undefined' ? await caches.open(ARTWORK_STORAGE_NAME) : null;
  } catch { return null; }
}

function withArtworkStorage<T>(run: (cache: Cache) => Promise<T>): Promise<T | null> {
  const task = storageQueue.then(async () => {
    try {
      const cache = await openArtworkStorage();
      return cache ? await run(cache) : null;
    } catch { return null; }
  });
  storageQueue = task;
  return task;
}

async function trimArtworkStorage(cache: Cache): Promise<void> {
  const keys = await cache.keys();
  for (const key of keys.slice(0, Math.max(0, keys.length - ARTWORK_CACHE_LIMIT))) {
    await cache.delete(key);
  }
}

function persistArtwork(src: string, blob: Blob): Promise<void | null> {
  return withArtworkStorage(async cache => {
    // Only cache successfully decoded image bytes, not HTTP errors or opaque
    // responses. A fresh Response avoids Vary and CDN response-header issues.
    await cache.delete(src);
    await cache.put(src, new Response(blob, {
      headers: { 'Content-Type': blob.type || 'application/octet-stream' },
    }));
    await trimArtworkStorage(cache);
  });
}

function readStoredArtwork(src: string): Promise<Blob | null> {
  return withArtworkStorage(async cache => {
    const response = await cache.match(src);
    if (!response?.ok) return null;
    const blob = await response.blob();
    // Refresh recency without contacting the CDN. A failed touch must not
    // discard a usable cached image.
    try {
      await cache.delete(src);
      await cache.put(src, new Response(blob, {
        headers: { 'Content-Type': blob.type || 'application/octet-stream' },
      }));
      await trimArtworkStorage(cache);
    } catch { /* still use the bytes we read */ }
    return blob;
  });
}

class ArtworkCooldownError extends Error {
  constructor(readonly retryAt: number, readonly recoverable: boolean) {
    super('Artwork retry cooldown');
  }
}

function remember<T>(map: Map<string, T>, key: string, value: T) {
  map.delete(key);
  map.set(key, value);
  if (map.size > ARTWORK_CACHE_LIMIT) {
    const oldest = map.keys().next().value;
    if (oldest !== undefined) map.delete(oldest);
  }
}

function retryDelay(value: string | null): number {
  if (!value) return RETRY_DELAY_MS;
  const seconds = Number(value);
  const ms = Number.isFinite(seconds) ? seconds * 1000 : Date.parse(value) - Date.now();
  return Number.isFinite(ms) ? Math.max(RETRY_DELAY_MS, ms) : RETRY_DELAY_MS;
}

class ArtworkRequestError extends Error {
  constructor(readonly status: number, readonly delay: number) {
    super(`Backdrop artwork HTTP ${status}`);
  }
}

async function decodeBackdropArtwork(blob: Blob): Promise<BackdropArtwork> {
  const localUrl = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => typeof reader.result === 'string' ? resolve(reader.result) : reject(new Error('Invalid artwork data'));
    reader.onerror = () => reject(reader.error ?? new Error('Artwork read failed'));
    reader.onabort = () => reject(new Error('Artwork read aborted'));
    reader.readAsDataURL(blob);
  });
  const image = new Image();
  image.decoding = 'async';
  image.src = localUrl;
  await image.decode();
  // Preserve the existing palette algorithm without a second image download.
  let trio: BackdropTrio | null = null;
  try {
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 24;
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    if (ctx) {
      ctx.drawImage(image, 0, 0, 24, 24);
      trio = trioFromPixels(ctx.getImageData(0, 0, 24, 24).data);
    }
  } catch { /* CSS and WebGL can still use the decoded image. */ }
  return { image, localUrl, trio };
}

async function fetchBackdropArtwork(src: string): Promise<BackdropArtwork> {
  const response = await fetch(src, {
    mode: 'cors', credentials: 'same-origin', referrerPolicy: 'no-referrer',
  });
  if (!response.ok) {
    const delay = retryDelay(response.headers.get('Retry-After'));
    throw new ArtworkRequestError(response.status,
      response.status === 429 ? Math.max(FAILURE_COOLDOWN_MS, delay) : delay);
  }
  const blob = await response.blob();
  const artwork = await decodeBackdropArtwork(blob);
  await persistArtwork(src, blob);
  return artwork;
}

function isTransientArtworkError(error: unknown): boolean {
  return error instanceof ArtworkRequestError
    ? error.status === 429 || error.status >= 500
    : error instanceof TypeError; // fetch network/CORS failure
}

function loadSharedArtwork(url: string, retryOnce = true): Promise<BackdropArtwork> {
  const src = artworkAtPixels(url, BACKDROP_ARTWORK_SIZE);
  const cached = artworkCache.get(src);
  if (cached) {
    remember(artworkCache, src, cached);
    return Promise.resolve(cached);
  }
  const pending = artworkPending.get(src);
  if (pending) return pending;
  const task = (async () => {
    try {
      // Disk hits must work even during a network cooldown.
      const stored = await readStoredArtwork(src);
      if (stored) {
        try {
          const artwork = await decodeBackdropArtwork(stored);
          remember(artworkCache, src, artwork);
          artworkCooldown.delete(src);
          return artwork;
        } catch {
          // Corrupt/undecodable entry: discard it and try the CDN.
          await withArtworkStorage(cache => cache.delete(src));
        }
      }
      const cooldown = artworkCooldown.get(src);
      if (cooldown && cooldown.until > Date.now()) {
        throw new ArtworkCooldownError(cooldown.until, cooldown.recoverable);
      }
      let artwork: BackdropArtwork;
      try {
        artwork = await fetchBackdropArtwork(src);
      } catch (error) {
        if (!retryOnce || !isTransientArtworkError(error)) throw error;
        const delay = error instanceof ArtworkRequestError ? error.delay : RETRY_DELAY_MS;
        // Very long Retry-After values are handled as cooldowns instead of
        // pinning an in-flight promise or overflowing setTimeout.
        if (delay >= FAILURE_COOLDOWN_MS) throw error;
        await new Promise<void>(resolve => setTimeout(resolve, delay));
        artwork = await fetchBackdropArtwork(src);
      }
      remember(artworkCache, src, artwork);
      artworkCooldown.delete(src);
      return artwork;
    } catch (error) {
      if (error instanceof ArtworkCooldownError) throw error;
      const recoverable = isTransientArtworkError(error);
      const delay = error instanceof ArtworkRequestError ? error.delay : 0;
      const until = Date.now() + Math.max(FAILURE_COOLDOWN_MS, delay);
      remember(artworkCooldown, src, { until, recoverable });
      throw new ArtworkCooldownError(until, recoverable);
    } finally {
      artworkPending.delete(src);
    }
  })();
  artworkPending.set(src, task);
  return task;
}


const reducedMotion = typeof matchMedia === 'function' ? matchMedia('(prefers-reduced-motion: reduce)') : null;
function useReducedMotion(): boolean {
  return useSyncExternalStore(
    (onChange) => {
      reducedMotion?.addEventListener('change', onChange);
      return () => reducedMotion?.removeEventListener('change', onChange);
    },
    () => reducedMotion?.matches ?? false,
  );
}

function cssRgb([r, g, b]: Vec3, a: number): string {
  return `rgb(${Math.round(r * 255)} ${Math.round(g * 255)} ${Math.round(b * 255)} / ${a})`;
}

/** Static multi-stop CSS gradient derived from the cached palette while the pill expands. */
function cssBaseGradient(trio: BackdropTrio): string {
  return [
    `radial-gradient(circle at 22% 28%, ${cssRgb(trio.prim, 0.85)} 0%, transparent 65%)`,
    `radial-gradient(circle at 78% 72%, ${cssRgb(trio.acc, 0.58)} 0%, transparent 62%)`,
    `linear-gradient(${cssRgb(trio.deep, 1)}, ${cssRgb(trio.deep, 1)})`,
  ].join(', ');
}

const VERTEX = `attribute vec2 p; void main() { gl_Position = vec4(p, 0.0, 1.0); }`;

// Magnified artwork, with independent two-dimensional crop motion.
// Time is elapsed playback animation time in seconds, not frame count.
const FRAGMENT = `
precision mediump float;
uniform vec2 uRes;
uniform float uTime;
uniform sampler2D uArtwork;
uniform sampler2D uPreviousArtwork;
uniform float uMix;

vec2 rotate2(vec2 p, float a) {
  float c = cos(a), s = sin(a);
  return vec2(c*p.x - s*p.y, s*p.x + c*p.y);
}

// Reflect outside the texture rather than sticking to a clamped edge.
vec2 mirrorUV(vec2 uv) {
  return 1.0 - abs(mod(uv, 2.0) - 1.0);
}

vec3 sampleArt(sampler2D tex, vec2 p, vec2 focus, float zoom, float angle) {
  vec2 uv = focus + rotate2(p, angle) / zoom;
  return texture2D(tex, mirrorUV(uv)).rgb;
}

float softPool(vec2 p, vec2 center, float width) {
  vec2 d = p - center;
  return exp(-dot(d,d) / (width*width));
}

vec3 artworkFlow(sampler2D tex, vec2 p, float t) {
  // Two local waves and a travelling twist reshape the colour boundaries.
  // Both axes have substantial motion even on very wide lyric screens.
  vec2 q = p + 0.15 * vec2(
    sin(p.y*3.8 + t*0.62) + 0.30*cos(p.x*4.0 - t*0.43),
    cos(p.x*3.4 - t*0.54) + 0.30*sin(p.y*4.2 + t*0.39));
  float twist = 0.60 * sin(t*0.47 + q.y*2.4);
  q = rotate2(q, twist * exp(-dot(q,q)*1.8));

  // A large crop travels through the artwork, not just around its centre.
  // Unequal frequencies avoid the appearance of a repeating left/right pan.
  vec2 fa = vec2(0.50) + vec2(0.26*sin(t*0.52), 0.29*cos(t*0.63 + 0.8));
  vec2 fb = vec2(0.50) + vec2(0.29*cos(t*0.67 + 1.7), 0.25*sin(t*0.49 + 2.1));
  vec2 fc = vec2(0.50) + vec2(0.27*sin(t*0.43 + 2.8), 0.30*cos(t*0.71));
  vec2 fd = vec2(0.50) + vec2(0.24*cos(t*0.57 - 1.1), 0.27*sin(t*0.66 + 0.4));

  // Independently orbiting soft masks keep the entire frame from moving as one image.
  vec2 cb = vec2(0.37*sin(t*0.55 + 0.9), 0.40*cos(t*0.46));
  vec2 cc = vec2(0.43*cos(t*0.48 + 2.2), 0.35*sin(t*0.64));
  vec2 cd = vec2(0.34*sin(t*0.70 + 3.4), 0.43*cos(t*0.52 + 1.7));
  vec3 color = sampleArt(tex, q, fa, 2.9, t*0.24 + 0.3);
  color = mix(color, sampleArt(tex, q-cb, fb, 3.3, -t*0.37 + 1.8), softPool(q,cb,0.58)*0.62);
  color = mix(color, sampleArt(tex, q-cc, fc, 2.5, t*0.46 + 0.9), softPool(q,cc,0.44)*0.62);
  color = mix(color, sampleArt(tex, q-cd, fd, 3.7, -t*0.54 + 2.6), softPool(q,cd,0.35)*0.56);
  float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
  return clamp(mix(vec3(luma), color, 1.12), 0.0, 1.0);
}

void main() {
  // Normalize both axes so vertical motion is not compressed on desktop.
  vec2 p = gl_FragCoord.xy / max(uRes, vec2(1.0)) - 0.5;
  vec3 color = artworkFlow(uArtwork, p, uTime);
  if (uMix < 0.999) {
    color = mix(artworkFlow(uPreviousArtwork, p, uTime), color, uMix);
  }
  gl_FragColor = vec4(color, 1.0);
}`;

interface FlowRenderer {
  setArtwork: (image: HTMLImageElement) => boolean;
  draw: (seconds: number, mix: number) => void;
  resize: (width: number, height: number) => void;
  finishFade: () => void;
  dispose: () => void;
}

function createFlowRenderer(canvas: HTMLCanvasElement): FlowRenderer | null {
  const gl = canvas.getContext('webgl', {
    alpha: false, antialias: false, depth: false, stencil: false,
    preserveDrawingBuffer: false, powerPreference: 'low-power',
  });
  if (!gl || typeof gl.createShader !== 'function' || typeof gl.createProgram !== 'function') return null;

  const compile = (type: number, source: string) => {
    const shader = gl.createShader(type);
    if (!shader) return null;
    gl.shaderSource(shader, source);
    gl.compileShader(shader);
    if (gl.getShaderParameter(shader, gl.COMPILE_STATUS)) return shader;
    gl.deleteShader(shader);
    return null;
  };
  const vertex = compile(gl.VERTEX_SHADER, VERTEX);
  const fragment = compile(gl.FRAGMENT_SHADER, FRAGMENT);
  const program = gl.createProgram();
  if (!vertex || !fragment || !program) {
    if (vertex) gl.deleteShader(vertex);
    if (fragment) gl.deleteShader(fragment);
    if (program) gl.deleteProgram(program);
    return null;
  }
  gl.attachShader(program, vertex);
  gl.attachShader(program, fragment);
  gl.linkProgram(program);
  gl.deleteShader(vertex);
  gl.deleteShader(fragment);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    gl.deleteProgram(program);
    return null;
  }
  const buffer = gl.createBuffer();
  if (!buffer) { gl.deleteProgram(program); return null; }
  gl.useProgram(program);
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1,-1,3,-1,-1,3]), gl.STATIC_DRAW);
  const pos = gl.getAttribLocation(program, 'p');
  gl.enableVertexAttribArray(pos);
  gl.vertexAttribPointer(pos, 2, gl.FLOAT, false, 0, 0);
  const uRes = gl.getUniformLocation(program, 'uRes');
  const uTime = gl.getUniformLocation(program, 'uTime');
  const uMix = gl.getUniformLocation(program, 'uMix');
  gl.uniform1i(gl.getUniformLocation(program, 'uArtwork'), 0);
  gl.uniform1i(gl.getUniformLocation(program, 'uPreviousArtwork'), 1);
  let current: WebGLTexture | null = null;
  let previous: WebGLTexture | null = null;

  // Small pre-blurred texture: the artwork is never recognizable as a photo.
  // Downsampling and blur occur only when a track changes, not per frame.
  const source = document.createElement('canvas');
  source.width = source.height = 48;
  const ctx = source.getContext('2d');
  if (!ctx || typeof ctx.clearRect !== 'function' || typeof ctx.drawImage !== 'function') {
    gl.deleteBuffer(buffer); gl.deleteProgram(program); return null;
  }

  return {
    setArtwork(image) {
      if (!image.naturalWidth || !image.naturalHeight || gl.isContextLost()) return false;
      const texture = gl.createTexture();
      if (!texture) return false;
      try {
        const side = Math.min(image.naturalWidth, image.naturalHeight);
        const sx = (image.naturalWidth - side) / 2;
        const sy = (image.naturalHeight - side) / 2;
        ctx.clearRect(0, 0, 48, 48);
        ctx.filter = 'blur(4px)';
        ctx.drawImage(image, sx, sy, side, side, -12, -12, 72, 72);
        ctx.filter = 'none';
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, texture);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 1);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
        if (gl.getError() !== gl.NO_ERROR) throw new Error('Artwork upload failed');
      } catch {
        gl.deleteTexture(texture);
        // Reset the canvas origin-clean state after a failed upload.
        source.width = 48;
        return false;
      }
      if (previous) gl.deleteTexture(previous);
      previous = current;
      current = texture;
      return true;
    },
    draw(seconds, mix) {
      if (!current || gl.isContextLost()) return;
      gl.useProgram(program);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, current);
      gl.activeTexture(gl.TEXTURE1);
      gl.bindTexture(gl.TEXTURE_2D, previous ?? current);
      gl.uniform2f(uRes, canvas.width, canvas.height);
      gl.uniform1f(uTime, seconds);
      gl.uniform1f(uMix, previous ? mix : 1);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
    },
    resize(width, height) {
      const scale = Math.min(1, MAX_BACKING_DIM / Math.max(width, height, 1));
      canvas.width = Math.max(1, Math.round(width*scale));
      canvas.height = Math.max(1, Math.round(height*scale));
      gl.viewport(0, 0, canvas.width, canvas.height);
    },
    finishFade() {
      if (previous) gl.deleteTexture(previous);
      previous = null;
    },
    dispose() {
      if (previous) gl.deleteTexture(previous);
      if (current) gl.deleteTexture(current);
      gl.deleteBuffer(buffer);
      gl.deleteProgram(program);
    },
  };
}

function initialTrioFor(artworkUrl: string | null): BackdropTrio {
  return (artworkUrl ? artworkCache.get(artworkAtPixels(artworkUrl, BACKDROP_ARTWORK_SIZE))?.trio : null)
    ?? cachedBackdropTrio(artworkUrl) ?? trioFromCells(cachedMeshPalette(artworkUrl));
}

/** Warm the shared backdrop image and palette before the player opens. */
export function warmMeshBackdrop(artworkUrl?: string | null): void {
  const run = () => { if (artworkUrl) void loadSharedArtwork(artworkUrl).catch(() => undefined); };
  if (typeof requestIdleCallback === 'function') requestIdleCallback(run, { timeout: 600 });
  else setTimeout(run, 120);
}

/** Lightweight animated fallback for missing artwork, WebGL or CORS failures. */
function PaletteFallbackBackdrop({ trio, animate, hasArtwork }: {
  trio: BackdropTrio;
  animate: boolean;
  hasArtwork: boolean;
}) {
  const hostRef = useRef<HTMLDivElement>(null);
  const timeRef = useRef(0);

  useEffect(() => {
    const host = hostRef.current;
    if (!host) return;
    const canvas = document.createElement('canvas');
    const context = canvas.getContext('2d', { alpha: false });
    if (!context || typeof context.fillRect !== 'function' ||
        typeof context.createRadialGradient !== 'function') return;
    canvas.className = 'pointer-events-none absolute inset-0 size-full';
    const sw = 64;
    const sh = 40;
    canvas.width = sw;
    canvas.height = sh;
    host.append(canvas);
    const draw = () => {
      const seconds = timeRef.current;
      context.fillStyle = cssRgb(trio.deep, 1);
      context.fillRect(0, 0, sw, sh);
      for (let i = 0; i < GRID * GRID; i++) {
        const col = i % GRID;
        const row = Math.floor(i / GRID);
        const cx = ((col + 0.5) / GRID + 0.20 * Math.sin(seconds * 0.10 + i)) * sw;
        const cy = ((row + 0.5) / GRID + 0.20 * Math.cos(seconds * 0.08 + i)) * sh;
        const tint = (col + row) % 2 === 0 ? trio.prim : trio.acc;
        const gradient = context.createRadialGradient(cx, cy, 0, cx, cy, 0.7 * Math.max(sw, sh));
        gradient.addColorStop(0, cssRgb(tint, 0.85));
        gradient.addColorStop(1, cssRgb(tint, 0));
        context.fillStyle = gradient;
        context.fillRect(0, 0, sw, sh);
      }
    };
    let frame = 0;
    let timer = 0;
    let last = performance.now();
    const stop = () => {
      cancelAnimationFrame(frame);
      clearTimeout(timer);
      frame = timer = 0;
    };
    const tick = (now: number) => {
      frame = 0;
      if (document.hidden || !animate) return;
      timeRef.current += Math.min(now - last, 100) / 1000;
      last = now;
      draw();
      timer = window.setTimeout(() => {
        timer = 0;
        if (!document.hidden) frame = requestAnimationFrame(tick);
      }, Math.max(0, now + FRAME_MS - 4 - performance.now()));
    };
    const wake = () => {
      if (!animate || document.hidden || frame || timer) return;
      last = performance.now();
      frame = requestAnimationFrame(tick);
    };
    const visibility = () => {
      if (document.hidden) stop();
      else wake();
    };
    draw();
    wake();
    document.addEventListener('visibilitychange', visibility);
    return () => {
      stop();
      document.removeEventListener('visibilitychange', visibility);
      canvas.remove();
    };
  }, [trio, animate]);

  return <div ref={hostRef} className="pointer-events-none absolute inset-0"
    style={{ opacity: hasArtwork ? 0.10 : 1 }} />;
}

function ArtworkFlowBackdrop({ artwork, animate, onReady }: {
  artwork: BackdropArtwork | null;
  animate: boolean;
  onReady: (ready: boolean) => void;
}) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const rendererRef = useRef<FlowRenderer | null>(null);
  const animateRef = useRef(animate);
  const onReadyRef = useRef(onReady);
  const [generation, setGeneration] = useState(0);
  animateRef.current = animate;
  onReadyRef.current = onReady;
  const timeRef = useRef(0);
  const fadeRef = useRef(-Infinity);
  const hasArtwork = useRef(false);
  const wakeRef = useRef<() => void>(() => {});
  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const renderer = createFlowRenderer(canvas);
    rendererRef.current = renderer;
    hasArtwork.current = false;
    fadeRef.current = -Infinity;
    if (!renderer) { onReadyRef.current(false); return; }
    let frame = 0;
    let timer = 0;
    let last = 0;
    const draw = (now: number) => {
      if (!hasArtwork.current) return;
      const mix = fadeRef.current === -Infinity ? 1 : Math.min(1, (now-fadeRef.current)/FADE_MS);
      renderer.draw(timeRef.current, mix*mix*(3-2*mix));
      if (mix >= 1 && fadeRef.current !== -Infinity) {
        renderer.finishFade();
        fadeRef.current = -Infinity;
      }
    };
    const stop = () => {
      cancelAnimationFrame(frame);
      clearTimeout(timer);
      frame = timer = 0;
      last = 0;
    };
    const needsFrame = () => hasArtwork.current && (animateRef.current || fadeRef.current !== -Infinity);
    const tick = (now: number) => {
      frame = 0;
      if (document.hidden || !needsFrame()) return;
      if (last && animateRef.current) timeRef.current += Math.min(now-last, 100)/1000;
      last = now;
      draw(now);
      if (needsFrame()) {
        timer = window.setTimeout(() => {
          timer = 0;
          if (!document.hidden && needsFrame()) frame = requestAnimationFrame(tick);
        }, Math.max(0, now + FRAME_MS - 4 - performance.now()));
      }
    };
    const wake = () => {
      if (!frame && !timer && !document.hidden && needsFrame()) {
        last = performance.now();
        frame = requestAnimationFrame(tick);
      }
    };
    wakeRef.current = wake;
    const resize = () => {
      renderer.resize(canvas.clientWidth || 1, canvas.clientHeight || 1);
      draw(performance.now());
    };
    resize();
    const observer = new ResizeObserver(resize);
    observer.observe(canvas);
    const visibility = () => {
      if (document.hidden) stop();
      else wake();
    };
    document.addEventListener('visibilitychange', visibility);
    const lost = (event: Event) => {
      event.preventDefault();
      stop();
      hasArtwork.current = false;
      onReadyRef.current(false);
    };
    const restored = () => setGeneration(g => g + 1);
    canvas.addEventListener('webglcontextlost', lost);
    canvas.addEventListener('webglcontextrestored', restored);
    return () => {
      stop();
      observer.disconnect();
      document.removeEventListener('visibilitychange', visibility);
      canvas.removeEventListener('webglcontextlost', lost);
      canvas.removeEventListener('webglcontextrestored', restored);
      renderer.dispose();
      rendererRef.current = null;
      wakeRef.current = () => {};
    };
  }, [generation]);

  useEffect(() => {
    const renderer = rendererRef.current;
    if (!renderer || !artwork) {
      hasArtwork.current = false;
      onReadyRef.current(false);
      return;
    }
    const hadArtwork = hasArtwork.current;
    if (!renderer.setArtwork(artwork.image)) {
      hasArtwork.current = false;
      onReadyRef.current(false);
      return;
    }
    hasArtwork.current = true;
    fadeRef.current = hadArtwork ? performance.now() : -Infinity;
    if (!hadArtwork) renderer.finishFade();
    renderer.draw(timeRef.current, hadArtwork ? 0 : 1);
    onReadyRef.current(true);
    wakeRef.current();
  }, [artwork, generation]);

  useEffect(() => { wakeRef.current(); }, [animate]);

  return <canvas ref={canvasRef} className="absolute inset-0 size-full" />;
}

export function MeshBackdrop({ artworkUrl, playing, active = true, paused = false, variant = 'simple' }: {
  artworkUrl: string | null;
  playing: boolean;
  active?: boolean;
  paused?: boolean;
  variant?: 'simple' | 'glassy';
}) {
  const glassy = variant === 'glassy';
  const still = useReducedMotion();
  const animate = !glassy && active && playing && !paused && !still;
  const [ready, setReady] = useState(false);
  const [trio, setTrio] = useState<BackdropTrio>(() => initialTrioFor(artworkUrl));
  const enabled = !glassy && active;
  const [artwork, setArtwork] = useState<BackdropArtwork | null>(() => artworkUrl
    ? artworkCache.get(artworkAtPixels(artworkUrl, BACKDROP_ARTWORK_SIZE)) ?? null : null);
  const [artworkStatus, setArtworkStatus] = useState<'idle' | 'loading' | 'ready' | 'failed'>(
    () => artworkUrl ? (artwork ? 'ready' : 'loading') : 'idle');

  useEffect(() => {
    if (!enabled || !artworkUrl) setReady(false);
  }, [enabled, artworkUrl]);

  useEffect(() => {
    if (!artworkUrl) {
      setArtwork(null);
      setArtworkStatus('idle');
      setTrio(FALLBACK_TRIO);
      return;
    }
    let live = true;
    let recoveryTimer: ReturnType<typeof setTimeout> | undefined;
    let recoveryUsed = false;
    setArtworkStatus('loading');
    // Keep the previous image while the new one loads, then crossfade as before.
    setTrio(initialTrioFor(artworkUrl));
    const load = () => {
      if (!live) return;
      setArtworkStatus('loading');
      void loadSharedArtwork(artworkUrl, !recoveryUsed).then(next => {
        if (!live) return;
        setArtwork(next);
        setArtworkStatus('ready');
        if (next.trio) setTrio(next.trio);
      }).catch((error: unknown) => {
        if (!live) return;
        setArtwork(null);
        setReady(false);
        setArtworkStatus('failed');
        // One recovery per mounted track; never poll endlessly or retry a
        // permanent HTTP failure. Honor Retry-After even if it is very long.
        if (!recoveryUsed && error instanceof ArtworkCooldownError && error.recoverable) {
          recoveryUsed = true;
          const waitForCooldown = () => {
            if (!live) return;
            const remaining = error.retryAt - Date.now();
            if (remaining > 0) {
              recoveryTimer = setTimeout(waitForCooldown, Math.min(remaining, 2_000_000_000));
            } else load();
          };
          waitForCooldown();
        }
      });
    };
    load();
    return () => {
      live = false;
      if (recoveryTimer !== undefined) clearTimeout(recoveryTimer);
    };
  }, [artworkUrl]);

  return (
    <div className="absolute inset-0 -z-1 overflow-hidden bg-[#121212]"
      style={glassy ? undefined : { background: cssBaseGradient(trio) }}
      data-backdrop-renderer={glassy ? 'glassy' : ready && artwork ? 'webgl-artwork' : artwork ? 'css-artwork' : 'palette'}
      data-backdrop-artwork-status={artworkStatus}
      data-backdrop-motion={animate ? 'running' : 'paused'} aria-hidden="true">
      {/* Existing glassy mode and CORS/WebGL fallback. */}
      <GlassyArtworkBackdrop src={artwork?.localUrl ?? null} animate={animate && !ready} flow={!glassy} />
      {enabled && !ready && (
        <PaletteFallbackBackdrop trio={trio} animate={animate} hasArtwork={Boolean(artwork)} />
      )}
      {enabled && artworkUrl && (
        <div className="pointer-events-none absolute inset-0" style={{ opacity: ready ? 1 : 0,
          transition: still ? 'none' : 'opacity 700ms ease-out' }}>
          {/* Overscan prevents transparent blurred edges. */}
          <div className="absolute" style={{ inset: -96, filter: 'blur(42px)' }}>
            <ArtworkFlowBackdrop artwork={artwork} animate={animate} onReady={setReady} />
          </div>
          <div className="absolute inset-0" style={{ background:
            'linear-gradient(180deg, rgba(0,0,0,.26), rgba(0,0,0,.39) 55%, rgba(0,0,0,.62))' }} />
        </div>
      )}
    </div>
  );
}

/**
 * Blurred full-bleed album artwork backdrop matching Android's FullArtworkBlurBackdrop,
 * crossfading smoothly across track changes beneath the contrast + glass scrim.
 */
function GlassyArtworkBackdrop({ src, animate = false, flow = false }: { src: string | null; animate?: boolean; flow?: boolean }) {
  const [layer, setLayer] = useState<{ current: string | null; prev: string | null; ready: boolean }>(() => ({
    current: src,
    prev: null,
    ready: false,
  }));
  const animationStyle = {
    animation: 'bitchord-artwork-fallback-drift 12s ease-in-out infinite alternate',
    animationPlayState: animate ? 'running' as const : 'paused' as const,
  };

  useEffect(() => {
    setLayer((state) => {
      if (state.current === src) return state;
      if (!src) return { current: null, prev: null, ready: false };
      return {
        current: src,
        prev: state.ready ? state.current : state.prev,
        ready: false,
      };
    });
  }, [src]);

  useEffect(() => {
    if (!layer.ready || !layer.prev) return;
    const id = setTimeout(() => {
      setLayer((state) => (state.ready ? { ...state, prev: null } : state));
    }, 340);
    return () => clearTimeout(id);
  }, [layer.ready, layer.prev]);

  const blurClass =
    'pointer-events-none absolute -inset-24 size-[calc(100%+12rem)] max-w-none object-cover will-change-transform [filter:blur(36px)_saturate(1.30)]';

  // DOM images reuse the shared download if WebGL texture upload fails. In simple mode, use three separately moving, zoomed artwork
  // layers rather than the old single-image translation fallback.
  const flowStyle = (name: string, duration: number) => ({
    animation: `${name} ${duration}s ease-in-out infinite`,
    animationPlayState: animate ? 'running' as const : 'paused' as const,
  });
  const flowImages = (url: string, current: boolean) => (
    <div key={url} className={`pointer-events-none absolute inset-0 overflow-hidden ${current ? `transition-opacity duration-300 ease-out ${layer.ready ? 'opacity-100' : 'opacity-0'}` : ''}`}>
      <div className="absolute" style={{ inset: -96, filter: 'blur(54px) saturate(1.12)' }}>
        <img src={url} alt="" decoding="async"
          ref={current ? (el) => {
            if (el?.complete && el.naturalWidth > 0 && !layer.ready && layer.current === src) {
              setLayer(state => state.current === src && !state.ready ? { ...state, ready: true } : state);
            }
          } : undefined}
          onLoad={current ? () => setLayer(state => state.current === src ? { ...state, ready: true } : state) : undefined}
          className="absolute inset-0 size-full max-w-none object-cover will-change-transform"
          data-bitchord-fallback-drift="" style={flowStyle('bitchord-flow-base', 11)} />
        <div className="absolute inset-0 overflow-hidden" style={{ maskImage: 'radial-gradient(ellipse at 28% 35%, black 0%, transparent 75%)', opacity: 0.65 }}>
          <img src={url} alt="" decoding="async" className="absolute inset-0 size-full max-w-none object-cover will-change-transform"
            data-bitchord-fallback-drift="" style={flowStyle('bitchord-flow-upper', 13)} />
        </div>
        <div className="absolute inset-0 overflow-hidden" style={{ maskImage: 'radial-gradient(ellipse at 73% 70%, black 0%, transparent 75%)', opacity: 0.58 }}>
          <img src={url} alt="" decoding="async" className="absolute inset-0 size-full max-w-none object-cover will-change-transform"
            data-bitchord-fallback-drift="" style={flowStyle('bitchord-flow-lower', 9)} />
        </div>
      </div>
    </div>
  );

  if (flow) return (
    <>
      {(layer.current || layer.prev) && <style>{`
        @keyframes bitchord-flow-base {
          0%,100% { transform: translate3d(-35%, -43%, 0) rotate(-16deg) scale(2.75); }
          25% { transform: translate3d(40%, -30%, 0) rotate(22deg) scale(2.95); }
          50% { transform: translate3d(30%, 49%, 0) rotate(42deg) scale(2.8); }
          75% { transform: translate3d(-42%, 32%, 0) rotate(-27deg) scale(3.05); }
        }
        @keyframes bitchord-flow-upper {
          0%,100% { transform: translate3d(44%, 32%, 0) rotate(38deg) scale(3.3); }
          25% { transform: translate3d(-28%, 48%, 0) rotate(-32deg) scale(3.1); }
          50% { transform: translate3d(-45%, -35%, 0) rotate(-60deg) scale(3.45); }
          75% { transform: translate3d(30%, -45%, 0) rotate(12deg) scale(3.2); }
        }
        @keyframes bitchord-flow-lower {
          0%,100% { transform: translate3d(10%, -49%, 0) rotate(-40deg) scale(3.05); }
          25% { transform: translate3d(-44%, 10%, 0) rotate(18deg) scale(2.9); }
          50% { transform: translate3d(15%, 49%, 0) rotate(49deg) scale(3.2); }
          75% { transform: translate3d(43%, -15%, 0) rotate(8deg) scale(3.0); }
        }
        @media (prefers-reduced-motion: reduce) {
          [data-bitchord-fallback-drift] { animation-play-state: paused !important; }
        }
      `}</style>}
      {layer.prev && layer.prev !== layer.current && flowImages(layer.prev, false)}
      {layer.current && flowImages(layer.current, true)}
      <div className="pointer-events-none absolute inset-0" style={{ background: 'linear-gradient(180deg, rgba(0,0,0,.26), rgba(0,0,0,.39) 55%, rgba(0,0,0,.62))' }} />
    </>
  );

  return (
    <>
      {(layer.current || layer.prev) && <style>{`
        @keyframes bitchord-artwork-fallback-drift {
          0% { transform: translate3d(-8%, -4%, 0) rotate(-4deg) scale(1.18); }
          50% { transform: translate3d(3%, -7%, 0) rotate(2deg) scale(1.28); }
          100% { transform: translate3d(8%, 5%, 0) rotate(4deg) scale(1.20); }
        }
        @media (prefers-reduced-motion: reduce) {
          [data-bitchord-fallback-drift] { animation-play-state: paused !important; }
        }
      `}</style>}
      {layer.prev && <img data-bitchord-fallback-drift="" style={animationStyle} src={layer.prev} alt="" decoding="async" className={blurClass} />}
      {layer.current && (
        <img
          key={layer.current}
          ref={(el) => {
            if (el?.complete && el.naturalWidth > 0 && !layer.ready && layer.current === src) {
              setLayer((state) => (state.current === src && !state.ready ? { ...state, ready: true } : state));
            }
          }}
          data-bitchord-fallback-drift=""
          style={animationStyle}
          src={layer.current}
          alt=""
          decoding="async"
          onLoad={() => setLayer((state) => (state.current === src ? { ...state, ready: true } : state))}
          onTransitionEnd={() => setLayer((state) => (state.ready ? { ...state, prev: null } : state))}
          className={`${blurClass} transition-opacity duration-300 ease-out ${
            layer.ready ? 'opacity-100' : 'opacity-0'
          }`}
        />
      )}
      <div className="pointer-events-none absolute inset-0 bg-[linear-gradient(180deg,rgba(0,0,0,0.34)_0%,rgba(0,0,0,0.48)_55%,rgba(0,0,0,0.64)_100%)]" />
      <div className="pointer-events-none absolute inset-0 bg-[radial-gradient(115%_55%_at_50%_0%,rgba(255,255,255,0.08)_0%,transparent_60%)]" />
    </>
  );
}
