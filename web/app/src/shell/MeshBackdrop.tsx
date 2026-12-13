import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { artworkAtPixels } from '@/lib/artwork';
import {
  cachedBackdropTrio,
  cachedMeshPalette,
  FALLBACK_TRIO,
  GRID,
  loadBackdropTrio,
  trioFromCells,
  type BackdropTrio,
  type Vec3,
} from '@/lib/meshPalette';

const FRAME_MS = 1000 / 30;
const FADE_MS = 1400;
const MAX_BACKING_DIM = 1440;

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

/** Static multi-stop CSS gradient matching the Apple TV trio while the pill expands. */
function cssBaseGradient(trio: BackdropTrio): string {
  return [
    `radial-gradient(circle at 22% 28%, ${cssRgb(trio.prim, 0.85)} 0%, transparent 65%)`,
    `radial-gradient(circle at 78% 72%, ${cssRgb(trio.acc, 0.58)} 0%, transparent 62%)`,
    `linear-gradient(${cssRgb(trio.deep, 1)}, ${cssRgb(trio.deep, 1)})`,
  ].join(', ');
}

function mixVec3(a: Vec3, b: Vec3, k: number): Vec3 {
  return [a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k, a[2] + (b[2] - a[2]) * k];
}

const VERTEX = `attribute vec2 p; void main() { gl_Position = vec4(p, 0.0, 1.0); }`;

const FRAGMENT = `
precision highp float;

uniform vec2 uRes;
uniform float uTime;
uniform vec3 uDeep;
uniform vec3 uPrim;
uniform vec3 uAcc;
uniform vec4 uOrbit;
uniform vec2 uRot;

vec2 rotVec(vec2 cs, vec2 v) {
  return vec2(cs.x * v.x - cs.y * v.y, cs.y * v.x + cs.x * v.y);
}

void main() {
  vec2 uv = gl_FragCoord.xy / uRes;
  uv.y = 1.0 - uv.y;
  float aspect = clamp(uRes.x / max(uRes.y, 1.0), 0.7, 2.0);
  vec2 p = (uv - 0.5) * vec2(aspect, 1.0);

  float t = uTime;

  // Blurred colour pools with enough spatial contrast to read as ambient
  // artwork light (not a flat wash), drifting on ~25-45s cycles.
  vec2 d1 = p - uOrbit.xy;
  vec2 d2 = p - uOrbit.zw;
  vec2 d3 = p + uOrbit.xy * 0.65;
  vec2 d4 = p - vec2(-uOrbit.z, uOrbit.y) * 0.85;
  float pool1 = exp(-dot(d1, d1) * 2.3);
  float pool2 = exp(-dot(d2, d2) * 2.8);
  float pool3 = exp(-dot(d3, d3) * 2.0);
  float pool4 = exp(-dot(d4, d4) * 3.1);

  vec3 color = uDeep;
  color = mix(color, uPrim, clamp(pool1 * 0.78 + pool3 * 0.30, 0.0, 0.88));
  color = mix(color, uAcc * 0.88, clamp(pool2 * 0.50, 0.0, 0.58));
  color = mix(color, uAcc * 0.72, clamp(pool4 * 0.34, 0.0, 0.40));

  // ONE single slow, sweeping, heavily blurred curved line arching across the frame.
  vec2 rp = rotVec(uRot, p);
  float curve = 0.16 * sin(rp.x * 1.85 + t * 0.09) + 0.06 * cos(rp.x * 1.1 - t * 0.062);
  float dist = rp.y - curve;

  // Wide atmospheric halo + velvety blurred ribbon spine (never sharp, never repeats).
  float halo = exp(-dist * dist * 6.5);
  float core = exp(-dist * dist * 20.0);
  vec3 lineTint = mix(uPrim, uAcc, 0.72);
  color = mix(color, lineTint, halo * 0.5);
  color += lineTint * (core * 0.34);

  // Subtle contrast shaping and luminance ceiling so white lyrics stay effortlessly legible.
  color = clamp(color, 0.0, 1.0);
  color = mix(color, color * color * (3.0 - 2.0 * color), 0.22);
  float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
  if (luma > 0.5) {
    float target = 0.5 + (luma - 0.5) * 0.3;
    color *= target / luma;
  }

  // Gentle Apple TV vignette for cinematic depth.
  float vig = 1.0 - 0.24 * dot(uv - 0.5, uv - 0.5) * 2.2;
  color *= clamp(vig, 0.70, 1.0);

  gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}`;

interface ShaderRenderer {
  draw: (seconds: number, trioA: BackdropTrio, trioB: BackdropTrio, mixK: number) => void;
  resize: (width: number, height: number) => void;
  dispose: () => void;
}

function webglRenderer(canvas: HTMLCanvasElement): ShaderRenderer | null {
  const gl = canvas.getContext('webgl', {
    alpha: false,
    antialias: false,
    depth: false,
    stencil: false,
    preserveDrawingBuffer: false,
    powerPreference: 'high-performance',
  });
  if (!gl) return null;

  const compile = (type: number, source: string) => {
    const s = gl.createShader(type)!;
    gl.shaderSource(s, source);
    gl.compileShader(s);
    return gl.getShaderParameter(s, gl.COMPILE_STATUS) ? s : null;
  };
  const vertex = compile(gl.VERTEX_SHADER, VERTEX);
  const fragment = compile(gl.FRAGMENT_SHADER, FRAGMENT);
  if (!vertex || !fragment) return null;

  const program = gl.createProgram()!;
  gl.attachShader(program, vertex);
  gl.attachShader(program, fragment);
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) return null;
  gl.useProgram(program);

  const buffer = gl.createBuffer();
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
  const pos = gl.getAttribLocation(program, 'p');
  gl.enableVertexAttribArray(pos);
  gl.vertexAttribPointer(pos, 2, gl.FLOAT, false, 0, 0);

  const uRes = gl.getUniformLocation(program, 'uRes');
  const uTime = gl.getUniformLocation(program, 'uTime');
  const uDeep = gl.getUniformLocation(program, 'uDeep');
  const uPrim = gl.getUniformLocation(program, 'uPrim');
  const uAcc = gl.getUniformLocation(program, 'uAcc');
  const uOrbit = gl.getUniformLocation(program, 'uOrbit');
  const uRot = gl.getUniformLocation(program, 'uRot');

  let width = 1280;
  let height = 720;

  const resize = (cssW: number, cssH: number) => {
    const cap = MAX_BACKING_DIM / Math.max(cssW, cssH, MAX_BACKING_DIM);
    const scale = Math.min(window.devicePixelRatio || 1, 1) * cap;
    width = Math.max(1, Math.round(cssW * scale));
    height = Math.max(1, Math.round(cssH * scale));
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width;
      canvas.height = height;
    }
    gl.viewport(0, 0, width, height);
  };
  resize(canvas.clientWidth || window.innerWidth, canvas.clientHeight || window.innerHeight);

  return {
    draw(seconds, trioA, trioB, mixK) {
      const deep = mixK > 0.001 ? mixVec3(trioA.deep, trioB.deep, mixK) : trioA.deep;
      const prim = mixK > 0.001 ? mixVec3(trioA.prim, trioB.prim, mixK) : trioA.prim;
      const acc = mixK > 0.001 ? mixVec3(trioA.acc, trioB.acc, mixK) : trioA.acc;

      // Slow ambient drift (~25-45s cycles) and gentle diagonal curve rock.
      const angle = -0.26 + 0.14 * Math.sin(seconds * 0.037);

      gl.uniform2f(uRes, width, height);
      gl.uniform1f(uTime, seconds);
      gl.uniform3f(uDeep, deep[0], deep[1], deep[2]);
      gl.uniform3f(uPrim, prim[0], prim[1], prim[2]);
      gl.uniform3f(uAcc, acc[0], acc[1], acc[2]);
      gl.uniform4f(
        uOrbit,
        -0.42 + 0.18 * Math.sin(seconds * 0.041),
        -0.18 + 0.14 * Math.cos(seconds * 0.033),
        0.44 + 0.16 * Math.cos(seconds * 0.036),
        0.16 + 0.15 * Math.sin(seconds * 0.029),
      );
      gl.uniform2f(uRot, Math.cos(angle), Math.sin(angle));
      gl.drawArrays(gl.TRIANGLES, 0, 3);
    },
    resize,
    dispose() {
      gl.deleteBuffer(buffer);
      gl.deleteProgram(program);
      gl.deleteShader(vertex);
      gl.deleteShader(fragment);
    },
  };
}

function canvasRenderer(canvas: HTMLCanvasElement): ShaderRenderer | null {
  const context = canvas.getContext('2d', { alpha: false });
  if (!context) return null;
  const sw = 64;
  const sh = 40;
  canvas.width = sw;
  canvas.height = sh;
  return {
    draw(seconds, trioA, trioB, mixK) {
      const deep = mixK > 0.001 ? mixVec3(trioA.deep, trioB.deep, mixK) : trioA.deep;
      const prim = mixK > 0.001 ? mixVec3(trioA.prim, trioB.prim, mixK) : trioA.prim;
      const acc = mixK > 0.001 ? mixVec3(trioA.acc, trioB.acc, mixK) : trioA.acc;
      context.fillStyle = cssRgb(deep, 1);
      context.fillRect(0, 0, sw, sh);
      const count = GRID * GRID;
      const side = Math.max(sw, sh);
      for (let i = 0; i < count; i++) {
        const col = i % GRID;
        const row = Math.floor(i / GRID);
        const cx = ((col + 0.5) / GRID + 0.12 * Math.sin(seconds * 0.024 + i)) * sw;
        const cy = ((row + 0.5) / GRID + 0.12 * Math.cos(seconds * 0.019 + i)) * sh;
        const tint = (col + row) % 2 === 0 ? prim : acc;
        const gradient = context.createRadialGradient(cx, cy, 0, cx, cy, 0.7 * side);
        gradient.addColorStop(0, cssRgb(tint, 0.85));
        gradient.addColorStop(1, cssRgb(tint, 0));
        context.fillStyle = gradient;
        context.fillRect(0, 0, sw, sh);
      }
    },
    resize() {},
    dispose() {},
  };
}

interface SharedShader {
  canvas: HTMLCanvasElement;
  renderer: ShaderRenderer;
  seconds: number;
  lastWidth: number;
  lastHeight: number;
}

/** Kept alive across mounts so the shader only compiles once per tab. */
let shared: SharedShader | null = null;

function ensureSharedShader(): SharedShader | null {
  if (shared) return shared;
  if (typeof document === 'undefined') return null;
  const canvas = document.createElement('canvas');
  canvas.className = 'absolute inset-0 size-full';
  const w = Math.max(1, window.innerWidth || 1280);
  const h = Math.max(1, window.innerHeight || 720);
  const renderer = webglRenderer(canvas) ?? canvasRenderer(canvas);
  if (!renderer) return null;
  renderer.resize(w, h);
  shared = { canvas, renderer, seconds: 0, lastWidth: w, lastHeight: h };
  return shared;
}

/** Pre-compiles the shader and caches the reduced cover trio on idle before the player opens. */
export function warmMeshBackdrop(artworkUrl?: string | null): void {
  const run = () => {
    ensureSharedShader();
    if (artworkUrl) void loadBackdropTrio(artworkUrl).catch(() => undefined);
  };
  if (typeof requestIdleCallback === 'function') {
    requestIdleCallback(run, { timeout: 600 });
  } else {
    setTimeout(run, 120);
  }
}

function initialTrioFor(artworkUrl: string | null): BackdropTrio {
  return cachedBackdropTrio(artworkUrl) ?? trioFromCells(cachedMeshPalette(artworkUrl));
}

/**
 * The full-screen player's background: a lightweight CSS gradient while the
 * pill expands, then a slow, deeply blurred Apple TV-style WebGL backdrop
 * with reduced saturated cover colours and one curved luminous sweep.
 */
export function MeshBackdrop({
  artworkUrl,
  playing,
  active = true,
  paused = false,
  variant = 'simple',
}: {
  artworkUrl: string | null;
  playing: boolean;
  /** Activates the WebGL shader and fades it in (defer until after expand settles). */
  active?: boolean;
  paused?: boolean;
  /** 'simple' (default animated WebGL colour mesh) or 'glassy' (full-bleed blurred album cover + frosted scrim). */
  variant?: 'simple' | 'glassy';
}) {
  const glassy = variant === 'glassy';
  const shaderHostRef = useRef<HTMLDivElement>(null);
  const still = useReducedMotion();
  const animate = !glassy && active && playing && !still && !paused;
  const animateRef = useRef(animate);
  animateRef.current = animate;

  const [trio, setTrio] = useState<BackdropTrio>(() => initialTrioFor(artworkUrl));
  const [generation, setGeneration] = useState(0);
  const [shaderVisible, setShaderVisible] = useState(false);

  const initialTrio = initialTrioFor(artworkUrl);
  const state = useRef<{
    trioA: BackdropTrio;
    trioB: BackdropTrio;
    fadeStart: number;
    url: string | null;
    wake: () => void;
  }>({
    trioA: initialTrio,
    trioB: initialTrio,
    fadeStart: -Infinity,
    url: cachedBackdropTrio(artworkUrl) ? artworkUrl : null,
    wake: () => {},
  });

  // Extract the reduced, properly saturated Apple TV trio for the current cover.
  useEffect(() => {
    if (glassy) return;
    if (!artworkUrl) {
      setTrio(FALLBACK_TRIO);
      return;
    }
    let live = true;
    const apply = (next: BackdropTrio) => {
      if (!live) return;
      setTrio(next);
      const s = state.current;
      if (s.url === artworkUrl && s.trioB === next) return;
      const hadTrack = s.url !== null;
      s.trioA = hadTrack ? s.trioB : next;
      s.trioB = next;
      s.url = artworkUrl;
      s.fadeStart = hadTrack ? performance.now() : -Infinity;
      s.wake();
    };
    const cached = cachedBackdropTrio(artworkUrl);
    if (cached) {
      apply(cached);
    } else {
      void loadBackdropTrio(artworkUrl)
        .then(apply)
        .catch(() => {
          if (live) apply(trioFromCells(cachedMeshPalette(artworkUrl)));
        });
    }
    return () => {
      live = false;
    };
  }, [artworkUrl, glassy]);

  useEffect(() => {
    if (animate) state.current.wake();
  }, [animate]);

  // Attach and fade in the WebGL shader only once `active` becomes true (after expand settles).
  useLayoutEffect(() => {
    if (glassy || !active) {
      setShaderVisible(false);
      return;
    }
    const host = shaderHostRef.current;
    if (!host) return;
    const gpu = ensureSharedShader();
    if (!gpu) return;
    if (gpu.canvas.parentElement !== host) host.append(gpu.canvas);

    const w = host.clientWidth || window.innerWidth;
    const h = host.clientHeight || window.innerHeight;
    if (w > 0 && h > 0 && (w !== gpu.lastWidth || h !== gpu.lastHeight)) {
      gpu.renderer.resize(w, h);
      gpu.lastWidth = w;
      gpu.lastHeight = h;
    }

    const s = state.current;
    const initialMix = s.fadeStart === -Infinity ? 0 : Math.min(1, (performance.now() - s.fadeStart) / FADE_MS);
    gpu.renderer.draw(gpu.seconds, s.trioA, s.trioB, initialMix);

    let revealRaf = requestAnimationFrame(() => setShaderVisible(true));
    let frame = 0;
    let timer = 0;
    let last = performance.now();
    const tick = (now: number) => {
      frame = 0;
      if (document.hidden) return;
      const running = animateRef.current;
      if (running) gpu.seconds += Math.min(now - last, 100) / 1000;
      last = now;
      const rawFade = s.fadeStart === -Infinity ? 1 : Math.min(1, (now - s.fadeStart) / FADE_MS);
      const finishedFade = rawFade >= 1 && s.fadeStart !== -Infinity;
      const mixK = rawFade < 1 ? 1 - (1 - rawFade) ** 3 : 0;
      if (finishedFade) {
        s.trioA = s.trioB;
        s.fadeStart = -Infinity;
      }
      gpu.renderer.draw(gpu.seconds, s.trioA, s.trioB, mixK);
      // Pace redraws at ~30 fps via setTimeout + rAF so high-refresh panels skip idle GPU draws.
      if (running || rawFade < 1) {
        timer = window.setTimeout(
          () => {
            timer = 0;
            if (!document.hidden) frame = requestAnimationFrame(tick);
          },
          Math.max(0, now + FRAME_MS - 4 - performance.now()),
        );
      }
    };

    s.wake = () => {
      if (!frame && !timer && !document.hidden) {
        last = performance.now();
        frame = requestAnimationFrame(tick);
      }
    };

    const onVisibility = () => {
      if (!document.hidden && (animateRef.current || s.fadeStart !== -Infinity)) s.wake();
    };
    document.addEventListener('visibilitychange', onVisibility);

    const resized = new ResizeObserver((entries) => {
      const box = entries[0]?.contentRect;
      if (!box || box.width <= 0 || box.height <= 0) return;
      const rw = Math.round(box.width);
      const rh = Math.round(box.height);
      if (rw === gpu.lastWidth && rh === gpu.lastHeight) return;
      gpu.renderer.resize(rw, rh);
      gpu.lastWidth = rw;
      gpu.lastHeight = rh;
      gpu.renderer.draw(gpu.seconds, s.trioA, s.trioB, 0);
    });
    resized.observe(host);

    const lost = (e: Event) => {
      e.preventDefault();
      if (shared === gpu) {
        gpu.renderer.dispose();
        shared = null;
      }
      setGeneration((g) => g + 1);
    };
    gpu.canvas.addEventListener('webglcontextlost', lost);
    if (animateRef.current) s.wake();

    return () => {
      cancelAnimationFrame(revealRaf);
      cancelAnimationFrame(frame);
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', onVisibility);
      resized.disconnect();
      gpu.canvas.removeEventListener('webglcontextlost', lost);
      if (gpu.canvas.parentElement === host) gpu.canvas.remove();
      s.wake = () => {};
    };
  }, [active, generation]);

  if (glassy) {
    return (
      <div className="absolute inset-0 -z-1 overflow-hidden bg-[#121212]" aria-hidden="true">
        <GlassyArtworkBackdrop artworkUrl={artworkUrl} />
      </div>
    );
  }

  return (
    <div
      className="absolute inset-0 -z-1 overflow-hidden bg-[#121212]"
      style={{ background: cssBaseGradient(trio) }}
      aria-hidden="true"
    >
      {artworkUrl && (
        <img
          key={artworkUrl}
          src={artworkAtPixels(artworkUrl, 226)}
          alt=""
          decoding="async"
          className="pointer-events-none absolute -inset-24 size-[calc(100%+12rem)] max-w-none animate-mesh-drift object-cover opacity-50 [filter:blur(56px)_saturate(1.35)]"
        />
      )}
      <div
        ref={shaderHostRef}
        className={`absolute inset-0 transition-opacity duration-700 ease-out ${
          shaderVisible ? 'opacity-[0.72]' : 'opacity-0'
        }`}
      />
    </div>
  );
}

/**
 * Blurred full-bleed album artwork backdrop matching Android's FullArtworkBlurBackdrop,
 * crossfading smoothly across track changes beneath the contrast + glass scrim.
 */
function GlassyArtworkBackdrop({ artworkUrl }: { artworkUrl: string | null }) {
  const src = artworkUrl ? artworkAtPixels(artworkUrl, 226) : null;
  const [layer, setLayer] = useState<{ current: string | null; prev: string | null; ready: boolean }>(() => ({
    current: src,
    prev: null,
    ready: false,
  }));

  useEffect(() => {
    setLayer((state) => {
      if (state.current === src) return state;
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
    'pointer-events-none absolute -inset-24 size-[calc(100%+12rem)] max-w-none object-cover [filter:blur(52px)_saturate(1.22)]';

  return (
    <>
      {layer.prev && <img src={layer.prev} alt="" decoding="async" className={blurClass} />}
      {layer.current && (
        <img
          key={layer.current}
          ref={(el) => {
            if (el?.complete && el.naturalWidth > 0 && !layer.ready && layer.current === src) {
              setLayer((state) => (state.current === src && !state.ready ? { ...state, ready: true } : state));
            }
          }}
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
