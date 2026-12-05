import { useEffect, useRef } from 'react';
import { artworkAtPixels } from '@/lib/artwork';
import { useAppearance } from '@/state/appearance';
import { usePlayer } from '@/state/player';

/**
 * GPU Liquid Glass. One WebGL2 canvas behind the whole window does two passes
 * every frame:
 *
 * 1. The backdrop: the current artwork, as large slowly turning copies taken
 *    from far down its mip chain (Apple Music's moving backdrop), cross-faded on track change, into a half-resolution
 *    framebuffer with mipmaps (the mip chain is the frosted blur).
 * 2. The glass: every element marked `data-gpu-glass` (sidebar, title bar) is
 *    a rounded-rectangle SDF. Inside it the backdrop is sampled through a lens
 *    profile (strong bend at the bezel, none in the middle), with per-channel
 *    dispersion, a Fresnel rim lit from the pointer's direction, a tint and a
 *    soft drop shadow outside.
 *
 * Shader approach inspired by liquid-glass-js by Armagan Amcalar (MIT).
 */

const MAX_PANES = 8;

const VERT = `#version 300 es
in vec2 aPos;
out vec2 vUv;
void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }`;

const NOISE = `
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float noise(vec2 p) {
  vec2 i = floor(p), f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1, 0)), u.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), u.x), u.y);
}
float fbm(vec2 p) {
  float v = 0.0, a = 0.5;
  for (int i = 0; i < 5; i++) { v += a * noise(p); p = p * 2.03 + vec2(1.7, 9.2); a *= 0.5; }
  return v;
}`;

const BG_FRAG = `#version 300 es
precision highp float;
in vec2 vUv;
out vec4 outColor;
uniform sampler2D uArtA;
uniform sampler2D uArtB;
uniform float uMix, uHasA, uHasB, uTime, uWarp, uAmb, uAspect, uDark;
uniform vec3 uKey, uBase;
${NOISE}
vec2 rot(vec2 p, float a) { float c = cos(a), s = sin(a); return mat2(c, -s, s, c) * p; }
// With no artwork: soft pools of the accent and a cool blue in the dark.
vec3 procedural(vec2 uv, float t) {
  vec3 col = uBase;
  col = mix(col, uKey * 0.9, 0.55 * smoothstep(0.75, 0.0, length(uv - vec2(0.25 + 0.06 * sin(t * 0.11), 0.3))));
  col = mix(col, vec3(0.16, 0.32, 0.85), 0.45 * smoothstep(0.8, 0.0, length(uv - vec2(0.8, 0.75 + 0.05 * cos(t * 0.09)))));
  return col;
}
// Apple Music's moving backdrop: a few huge, slowly turning copies of the cover,
// sampled from far down its mip chain, so only its colours remain.
vec3 cover(sampler2D tex, vec2 uv, float t) {
  vec3 c = textureLod(tex, rot(uv - vec2(0.28, 0.3), t * 0.045) * 0.6 + 0.5, 5.0).rgb;
  c += textureLod(tex, rot(uv - vec2(0.78, 0.62), -t * 0.035 + 1.7) * 0.75 + 0.5, 5.5).rgb;
  c += textureLod(tex, rot(uv - vec2(0.45, 0.95), t * 0.03 + 3.1) * 0.5 + 0.5, 4.5).rgb;
  return c / 3.0;
}
void main() {
  float t = uTime;
  vec2 uv = vec2((vUv.x - 0.5) * uAspect + 0.5, vUv.y);
  vec2 q = vec2(fbm(uv * 1.3 + t * 0.03), fbm(uv * 1.3 + vec2(5.2, 1.3) - t * 0.025));
  vec2 w = uv + (q - 0.5) * uWarp;
  vec3 p = procedural(w, t);
  vec3 ca = mix(p, cover(uArtA, w, t), uHasA);
  vec3 cb = mix(p, cover(uArtB, w, t), uHasB);
  vec3 col = mix(ca, cb, uMix);
  // Richer colour, then held down so white text always reads on it.
  float l = dot(col, vec3(0.299, 0.587, 0.114));
  col = mix(vec3(l), col, 1.45);
  col = uDark > 0.5 ? col * 0.58 / (1.0 + l * 0.6) : mix(col, vec3(1.0), 0.55);
  // Vignette, a little heavier at the bottom where the player sits.
  vec2 v = vUv - vec2(0.5, 0.55);
  col *= mix(uDark > 0.5 ? 0.55 : 0.92, 1.0, smoothstep(0.95, 0.2, length(v * vec2(1.0, 1.25))));
  col = mix(uBase, col, uAmb);
  outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}`;

const GLASS_FRAG = `#version 300 es
precision highp float;
in vec2 vUv;
out vec4 outColor;
uniform sampler2D uBg;
uniform vec2 uRes;
uniform float uDpr;
uniform int uCount;
uniform vec4 uPanes[${MAX_PANES}];
uniform vec4 uRadii[${MAX_PANES}];
uniform float uHover[${MAX_PANES}];
uniform vec2 uLight;
uniform float uRefraction, uLod, uSpec, uAlpha, uDispersion;
uniform vec3 uTint;
uniform float uShowBg;
uniform vec3 uBase;

// Per-corner radii (top-left, top-right, bottom-right, bottom-left), y down.
float sdRR(vec2 p, vec2 b, vec4 rs) {
  float r = p.x > 0.0 ? (p.y > 0.0 ? rs.z : rs.y) : (p.y > 0.0 ? rs.w : rs.x);
  vec2 q = abs(p) - b + r;
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}
vec3 bg(vec2 px, float lod) {
  vec2 uv = px / uRes;
  return textureLod(uBg, vec2(uv.x, 1.0 - uv.y), lod).rgb;
}
void main() {
  vec2 px = vec2(gl_FragCoord.x, uRes.y - gl_FragCoord.y);
  vec3 col = mix(uBase, bg(px, 0.6), uShowBg);
  for (int i = 0; i < ${MAX_PANES}; i++) {
    if (i >= uCount) break;
    vec4 R = uPanes[i];
    vec2 hb = R.zw * 0.5;
    vec2 c = R.xy + hb;
    vec4 r = min(uRadii[i], vec4(min(hb.x, hb.y)));
    vec2 p = px - c;
    float d = sdRR(p, hb, r);

    // Soft drop shadow below the pane.
    if (d > 0.0) {
      float ds = sdRR(p - vec2(0.0, 7.0 * uDpr), hb, r);
      col *= 1.0 - 0.22 * exp(-max(ds, 0.0) / (18.0 * uDpr)) * (1.0 - smoothstep(-1.0, 1.0, -ds));
      continue;
    }

    float bezel = min(26.0 * uDpr, min(hb.x, hb.y) * 0.9);
    float t = clamp(-d / bezel, 0.0, 1.0);       // 0 at the rim, 1 past the bezel
    float edge = 1.0 - t;
    vec2 e = vec2(1.0, 0.0);
    vec2 n = vec2(sdRR(p + e.xy, hb, r) - sdRR(p - e.xy, hb, r), sdRR(p + e.yx, hb, r) - sdRR(p - e.yx, hb, r));
    n = normalize(n + 1e-6);

    // Lens profile: a quarter-circle bezel, so the bend is steepest at the rim.
    float slope = edge * edge * (3.0 - 2.0 * edge);
    vec2 off = -n * slope * uRefraction * bezel * 1.15;
    float disp = uDispersion * slope;
    vec3 g;
    g.r = bg(px + off * (1.0 - disp), uLod).r;
    g.g = bg(px + off, uLod).g;
    g.b = bg(px + off * (1.0 + disp), uLod).b;

    // Body tint, a touch lighter where the pointer is.
    g = mix(g, uTint, uAlpha);
    g += uHover[i] * 0.035;

    // The rim: a crisp hairline all round, lit on the side facing the light
    // (the pointer), with a soft specular sheen just inside it.
    vec2 L = normalize(uLight - c + vec2(0.001));
    float lit = max(dot(n, L), 0.0);
    float hair = 1.0 - smoothstep(0.0, 1.1 * uDpr, -d);
    g += hair * (0.07 + uSpec * 0.32 * lit);
    g += pow(edge, 10.0) * uSpec * 0.12 * (0.3 + lit);
    // Faint inner glow along the top edge, as light through a slab.
    g += smoothstep(14.0 * uDpr, 0.0, p.y + hb.y) * uSpec * 0.035;

    float aa = clamp(0.5 - d / uDpr, 0.0, 1.0);
    col = mix(col, g, aa);
  }
  outColor = vec4(col, 1.0);
}`;

function compile(gl: WebGL2RenderingContext, vs: string, fs: string): WebGLProgram {
  const make = (type: number, src: string) => {
    const s = gl.createShader(type)!;
    gl.shaderSource(s, src);
    gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s) ?? 'shader');
    return s;
  };
  const p = gl.createProgram()!;
  gl.attachShader(p, make(gl.VERTEX_SHADER, vs));
  gl.attachShader(p, make(gl.FRAGMENT_SHADER, fs));
  gl.bindAttribLocation(p, 0, 'aPos');
  gl.linkProgram(p);
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p) ?? 'link');
  return p;
}

function cssRgb(name: string, fallback: [number, number, number]): [number, number, number] {
  const raw = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  const parts = raw.split(/[\s,/]+/).map(Number).filter((n) => !Number.isNaN(n));
  return parts.length >= 3 ? [parts[0]! / 255, parts[1]! / 255, parts[2]! / 255] : fallback;
}

export function gpuGlassSupported(): boolean {
  try {
    return !!document.createElement('canvas').getContext('webgl2');
  } catch {
    return false;
  }
}

/** The renderer; mounted by LiquidGlass when Appearance › Renderer is GPU. */
export function GlassRenderer() {
  const canvas = useRef<HTMLCanvasElement>(null);
  const artworkUrl = usePlayer((s) => s.nowPlaying?.artworkUrl ?? null);
  const artRef = useRef<{ url: string | null; changed: number }>({ url: null, changed: 0 });

  useEffect(() => {
    artRef.current = { url: artworkUrl ? artworkAtPixels(artworkUrl, 256) : null, changed: performance.now() };
  }, [artworkUrl]);

  useEffect(() => {
    const el = canvas.current!;
    const gl = el.getContext('webgl2', { antialias: false, alpha: false, premultipliedAlpha: false, powerPreference: 'high-performance' });
    if (!gl) return;
    document.documentElement.dataset.gpu = 'on';

    let bgProg: WebGLProgram, glassProg: WebGLProgram;
    try {
      bgProg = compile(gl, VERT, BG_FRAG);
      glassProg = compile(gl, VERT, GLASS_FRAG);
    } catch (error) {
      console.warn('BitChord: GPU glass shaders failed; using CSS glass', error);
      document.documentElement.dataset.gpu = 'off';
      return;
    }

    const quad = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, quad);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);

    const blankTexture = () => {
      const t = gl.createTexture()!;
      gl.bindTexture(gl.TEXTURE_2D, t);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([0, 0, 0, 255]));
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      return t;
    };
    // Two artwork slots, cross-faded: [current, previous].
    const art = [
      { tex: blankTexture(), has: 0, url: null as string | null },
      { tex: blankTexture(), has: 0, url: null as string | null },
    ];
    let fadeStart = 0;
    let loadingUrl: string | null = null;

    const loadArt = (url: string) => {
      loadingUrl = url;
      const img = new Image();
      img.crossOrigin = 'anonymous';
      img.onload = () => {
        if (loadingUrl !== url) return;
        // The old current becomes the previous; the new image fades in over it.
        art.reverse();
        try {
          gl.bindTexture(gl.TEXTURE_2D, art[0]!.tex);
          gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img);
          gl.generateMipmap(gl.TEXTURE_2D);
          gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
          art[0]!.has = 1;
        } catch {
          art[0]!.has = 0; // Tainted (no CORS): the procedural colours stand in.
        }
        art[0]!.url = url;
        fadeStart = performance.now();
      };
      img.src = url;
    };

    // The half-resolution backdrop target, with mipmaps for the frosted blur.
    let fbo: WebGLFramebuffer | null = null;
    let fboTex: WebGLTexture | null = null;
    let bw = 0;
    let bh = 0;
    const resize = () => {
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const w = Math.max(1, Math.round(el.clientWidth * dpr));
      const h = Math.max(1, Math.round(el.clientHeight * dpr));
      if (el.width === w && el.height === h && fbo) return;
      el.width = w;
      el.height = h;
      bw = Math.max(1, w >> 1);
      bh = Math.max(1, h >> 1);
      if (fboTex) gl.deleteTexture(fboTex);
      if (fbo) gl.deleteFramebuffer(fbo);
      fboTex = gl.createTexture()!;
      gl.bindTexture(gl.TEXTURE_2D, fboTex);
      gl.texStorage2D(gl.TEXTURE_2D, Math.floor(Math.log2(Math.max(bw, bh))) + 1, gl.RGBA8, bw, bh);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      fbo = gl.createFramebuffer()!;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, fboTex, 0);
    };

    const u = (p: WebGLProgram, name: string) => gl.getUniformLocation(p, name);
    const bgU = Object.fromEntries(
      ['uArtA', 'uArtB', 'uMix', 'uHasA', 'uHasB', 'uTime', 'uWarp', 'uAmb', 'uAspect', 'uDark', 'uKey', 'uBase'].map((n) => [n, u(bgProg, n)]),
    );
    const glU = Object.fromEntries(
      [
        'uBg', 'uRes', 'uDpr', 'uCount', 'uPanes', 'uRadii', 'uHover', 'uLight', 'uRefraction', 'uLod', 'uSpec', 'uAlpha',
        'uDispersion', 'uTint', 'uShowBg', 'uBase',
      ].map((n) => [n, u(glassProg, n)]),
    );

    const pointer = { x: -1, y: -1, active: false };
    const onMove = (e: PointerEvent) => {
      pointer.x = e.clientX;
      pointer.y = e.clientY;
      pointer.active = true;
    };
    window.addEventListener('pointermove', onMove, { passive: true });

    const light = { x: 0, y: 0 };
    const hover = new Float32Array(MAX_PANES);
    const rects = new Float32Array(MAX_PANES * 4);
    const radii = new Float32Array(MAX_PANES * 4);
    const start = performance.now();
    let frame = 0;
    let styleCache = { at: 0, base: [0.12, 0.12, 0.12] as [number, number, number], tint: [0.15, 0.15, 0.16] as [number, number, number], key: [0.98, 0.35, 0.42] as [number, number, number], alpha: 0.3, dark: true };

    const draw = (now: number) => {
      frame = requestAnimationFrame(draw);
      if (document.hidden) return;
      resize();
      const a = useAppearance.getState();
      const dpr = el.width / Math.max(1, el.clientWidth);

      if (now - styleCache.at > 500) {
        const root = getComputedStyle(document.documentElement);
        const base = cssRgb('--pageBG-rgb', [0.12, 0.12, 0.12]);
        styleCache = {
          at: now,
          base,
          tint: cssRgb('--lg-tint-rgb', [0.15, 0.15, 0.16]),
          key: cssRgb('--keyColor-rgb', [0.98, 0.35, 0.42]),
          alpha: Math.min(0.85, parseFloat(root.getPropertyValue('--lg-alpha')) || 0.3),
          // The app's own theme, which may differ from the system's.
          dark: base[0] * 0.3 + base[1] * 0.59 + base[2] * 0.11 < 0.5,
        };
      }

      const want = artRef.current.url;
      if (want && want !== loadingUrl) loadArt(want);
      const mix = art[1]!.url ? Math.min(1, (now - fadeStart) / 1800) : 1;

      // Pass 1: the flowing backdrop.
      const t = a.animateBackdrop ? (now - start) / 1000 : 0;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.viewport(0, 0, bw, bh);
      gl.useProgram(bgProg);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, art[1]!.tex);
      gl.activeTexture(gl.TEXTURE1);
      gl.bindTexture(gl.TEXTURE_2D, art[0]!.tex);
      gl.uniform1i(bgU.uArtA!, 0);
      gl.uniform1i(bgU.uArtB!, 1);
      gl.uniform1f(bgU.uMix!, mix);
      gl.uniform1f(bgU.uHasA!, art[1]!.has);
      gl.uniform1f(bgU.uHasB!, art[0]!.has);
      gl.uniform1f(bgU.uTime!, t);
      gl.uniform1f(bgU.uWarp!, a.backdrop === 'mesh' ? 0.35 : 0.14);
      gl.uniform1f(bgU.uAmb!, Math.min(1, (a.ambience / 100) * 1.8));
      gl.uniform1f(bgU.uDark!, styleCache.dark ? 1 : 0);
      gl.uniform1f(bgU.uAspect!, bw / Math.max(1, bh));
      gl.uniform3fv(bgU.uKey!, styleCache.key);
      gl.uniform3fv(bgU.uBase!, styleCache.base);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      gl.bindTexture(gl.TEXTURE_2D, fboTex);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, fboTex);
      gl.generateMipmap(gl.TEXTURE_2D);

      // The panes, measured from the DOM every frame (there are only a few).
      const panes = document.querySelectorAll<HTMLElement>('[data-gpu-glass]');
      let count = 0;
      panes.forEach((p) => {
        if (count >= MAX_PANES) return;
        const r = p.getBoundingClientRect();
        if (r.width < 2 || r.height < 2) return;
        const cs = getComputedStyle(p);
        rects.set([r.left * dpr, r.top * dpr, r.width * dpr, r.height * dpr], count * 4);
        radii.set(
          [cs.borderTopLeftRadius, cs.borderTopRightRadius, cs.borderBottomRightRadius, cs.borderBottomLeftRadius].map((v) => (parseFloat(v) || 0) * dpr),
          count * 4,
        );
        const inside = pointer.active && pointer.x >= r.left && pointer.x <= r.right && pointer.y >= r.top && pointer.y <= r.bottom;
        hover[count] = hover[count]! + ((inside ? 1 : 0) - hover[count]!) * 0.12;
        count++;
      });

      // The light drifts towards the pointer, or sits top-left.
      const tx = pointer.active ? pointer.x * dpr : 0;
      const ty = pointer.active ? pointer.y * dpr : 0;
      light.x += (tx - light.x) * 0.08;
      light.y += (ty - light.y) * 0.08;

      // Pass 2: backdrop + glass to the screen.
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.viewport(0, 0, el.width, el.height);
      gl.useProgram(glassProg);
      gl.uniform1i(glU.uBg!, 0);
      gl.uniform2f(glU.uRes!, el.width, el.height);
      gl.uniform1f(glU.uDpr!, dpr);
      gl.uniform1i(glU.uCount!, count);
      gl.uniform4fv(glU.uPanes!, rects);
      gl.uniform4fv(glU.uRadii!, radii);
      gl.uniform1fv(glU.uHover!, hover);
      gl.uniform2f(glU.uLight!, light.x, light.y);
      gl.uniform1f(glU.uRefraction!, a.refraction / 100);
      gl.uniform1f(glU.uLod!, Math.log2(Math.max(1, (a.blur * dpr) / 2)) + 0.5);
      gl.uniform1f(glU.uSpec!, a.specular / 100);
      gl.uniform1f(glU.uAlpha!, styleCache.alpha);
      gl.uniform1f(glU.uDispersion!, a.dispersion / 100 * 0.18);
      gl.uniform3fv(glU.uTint!, styleCache.tint);
      gl.uniform1f(glU.uShowBg!, a.backdrop === 'none' ? 0 : 1);
      gl.uniform3fv(glU.uBase!, styleCache.base);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    };
    frame = requestAnimationFrame(draw);

    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener('pointermove', onMove);
      document.documentElement.dataset.gpu = 'off';
      gl.getExtension('WEBGL_lose_context')?.loseContext();
    };
  }, []);

  return <canvas ref={canvas} aria-hidden className="gpu-glass-canvas" />;
}
