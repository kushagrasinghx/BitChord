/**
 * Apple-style miniplayer <-> full-screen player spring transition.
 *
 * Uses Web Animations API (WAAPI) keyframes sampled along a critically-damped
 * spring (~480 ms open / ~420 ms close, zero bounce) so:
 *  - the full-screen container expands out of / collapses back into the
 *    miniplayer pill (`clip-path: inset(... round ...)`),
 *  - the mesh backdrop blooms in from / dissolves back into the glass pill,
 *  - the artwork flies smoothly via FLIP (`translate3d` + `scale` + corner
 *    radius compensation) between the miniplayer thumbnail and the full-screen
 *    artwork sleeve, and
 *  - chrome, metadata, transport and lyrics fade cleanly without blocking the
 *    eye from following the artwork home.
 *
 * The expensive work (building the keyframe arrays and starting the
 * animations) is deferred to a requestAnimationFrame so the first paint of the
 * overlay is never blocked by it; the starting clip-path is pinned
 * synchronously first, so there is no flash of the end state.
 */

const OPEN_MS = 480;
// Same as open: the close should feel like the open played in reverse.
const CLOSE_MS = 480;
const REDUCED_MS = 150;
// Sampled along the spring. 48 is smooth on 60/120/144 Hz displays without the
// per-frame array cost of 72 (which hitched the first frame on slower devices).
const STEPS = 48;
/** Critically-damped spring frequency (matches ~0.45s Apple Music settle). */
const OMEGA = 7.5;
const SPRING_NORM = 1 - (1 + OMEGA) * Math.exp(-OMEGA);

function spring(u: number): number {
  if (u <= 0) return 0;
  if (u >= 1) return 1;
  return (1 - (1 + OMEGA * u) * Math.exp(-OMEGA * u)) / SPRING_NORM;
}

const lerp = (a: number, b: number, t: number) => a + (b - a) * t;
const clamp01 = (v: number) => (v < 0 ? 0 : v > 1 ? 1 : v);

interface Rect {
  left: number;
  top: number;
  width: number;
  height: number;
}

interface ClipInsets {
  top: number;
  right: number;
  bottom: number;
  left: number;
  radius: number;
}

function lerpRect(a: Rect, b: Rect, t: number): Rect {
  return {
    left: lerp(a.left, b.left, t),
    top: lerp(a.top, b.top, t),
    width: lerp(a.width, b.width, t),
    height: lerp(a.height, b.height, t),
  };
}

function lerpClip(a: ClipInsets, b: ClipInsets, t: number): string {
  return `inset(${lerp(a.top, b.top, t).toFixed(2)}px ${lerp(a.right, b.right, t).toFixed(2)}px ${lerp(a.bottom, b.bottom, t).toFixed(2)}px ${lerp(a.left, b.left, t).toFixed(2)}px round ${lerp(a.radius, b.radius, t).toFixed(2)}px)`;
}

function parseClipInsets(clipPath: string): ClipInsets | null {
  const m = clipPath.match(/^inset\(([^)]+)\)$/);
  if (!m) return null;
  const parts = m[1]!.split('round');
  const edges = parts[0]!.trim().split(/\s+/).map((s) => parseFloat(s));
  if (edges.some(Number.isNaN)) return null;
  const [t = 0, r = t, b = t, l = r] = edges;
  const radius = parts[1] ? parseFloat(parts[1].trim()) || 0 : 0;
  return { top: t, right: r, bottom: b, left: l, radius };
}

function fallbackPillRect(vw: number, vh: number): Rect {
  const width = Math.min(668, Math.max(240, vw - 40));
  return {
    left: (vw - width) / 2,
    top: Math.max(0, vh - 76),
    width,
    height: 56,
  };
}

export interface TransitionHandle {
  cancel: () => void;
}

export interface TransitionParams {
  open: boolean;
  rootEl: HTMLElement;
  backdropEl: HTMLElement | null;
  artOuterEl: HTMLElement | null;
  artInnerEl: HTMLElement | null;
  infoEl: HTMLElement | null;
  transportEl: HTMLElement | null;
  playing: boolean;
  previous: TransitionHandle | null;
  onFinish: () => void;
}

export function startFullScreenTransition({
  open,
  rootEl,
  backdropEl,
  artOuterEl,
  artInnerEl,
  infoEl,
  transportEl,
  playing,
  previous,
  onFinish,
}: TransitionParams): TransitionHandle {
  const reduced = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  const miniArtEl = document.querySelector<HTMLElement>('[data-mini-art]');
  const miniInfoEl = document.querySelector<HTMLElement>('[data-mini-info]');
  const miniTransportEl = document.querySelector<HTMLElement>('[data-mini-transport]');

  // Capture mid-flight visual state before cancelling prior animations so
  // rapid open/close reversals continue smoothly from their current position.
  const hadPrevious = previous !== null;
  const currentRootOpacity = clamp01(parseFloat(getComputedStyle(rootEl).opacity) || 1);
  const currentBackdropOpacity = backdropEl
    ? clamp01(parseFloat(getComputedStyle(backdropEl).opacity) || (open ? 0 : 1))
    : 1;
  const currentClip = hadPrevious ? parseClipInsets(getComputedStyle(rootEl).clipPath) : null;
  const currentArtRect = hadPrevious && artInnerEl ? artInnerEl.getBoundingClientRect() : null;

  previous?.cancel();

  // Drop any inline state left by the previous transition so it can't fight
  // the new one's first frame (a stale pill clip-path here was making the
  // close read as a fade instead of a collapse).
  rootEl.style.clipPath = '';
  rootEl.style.opacity = '';
  if (backdropEl) backdropEl.style.opacity = '';

  let cancelled = false;
  const animations: Animation[] = [];
  const restoreMiniArt = () => {
    if (miniArtEl) miniArtEl.style.opacity = '';
  };

  if (reduced || typeof rootEl.animate !== 'function') {
    restoreMiniArt();
    const anim =
      typeof rootEl.animate === 'function'
        ? rootEl.animate(
            [{ opacity: hadPrevious ? currentRootOpacity : open ? 0 : 1 }, { opacity: open ? 1 : 0 }],
            { duration: REDUCED_MS, easing: 'ease-out', fill: 'forwards' },
          )
        : null;
    if (anim) {
      animations.push(anim);
      anim.onfinish = () => {
        if (cancelled) return;
        if (open) anim.cancel();
        onFinish();
      };
    } else {
      onFinish();
    }
    return {
      cancel() {
        cancelled = true;
        animations.forEach((a) => a.cancel());
        rootEl.style.clipPath = '';
        if (pillEl) pillEl.style.opacity = '1';
      },
    };
  }

  const vw = window.innerWidth;
  const vh = window.innerHeight;

  const pillEl = document.querySelector<HTMLElement>('[data-mini-pill]');
  const measuredPill = pillEl?.getBoundingClientRect();
  const pillRect: Rect =
    measuredPill && measuredPill.width > 0 && measuredPill.height > 0 ? measuredPill : fallbackPillRect(vw, vh);

  const pillInsets: ClipInsets = {
    top: pillRect.top,
    right: Math.max(0, vw - (pillRect.left + pillRect.width)),
    bottom: Math.max(0, vh - (pillRect.top + pillRect.height)),
    left: pillRect.left,
    radius: Math.min(pillRect.height / 2, 28),
  };
  const fullInsets: ClipInsets = { top: 0, right: 0, bottom: 0, left: 0, radius: 0 };

  const startInsets = open ? (currentClip ?? pillInsets) : (currentClip ?? fullInsets);
  const endInsets = open ? fullInsets : pillInsets;

  const fullArtRect = artInnerEl ? artInnerEl.getBoundingClientRect() : null;
  const miniArtRect = miniArtEl?.getBoundingClientRect();
  const canFlyArt = !!(
    artOuterEl &&
    artInnerEl &&
    fullArtRect &&
    fullArtRect.width > 0 &&
    fullArtRect.height > 0 &&
    miniArtRect &&
    miniArtRect.width > 0 &&
    miniArtRect.height > 0
  );

  // Pin the starting clip-path synchronously so the first paint shows the pill
  // (or the full sheet on close) instead of a one-frame flash of the end state.
  // The heavy animation work is deferred to a frame below.
  rootEl.style.clipPath = lerpClip(startInsets, startInsets, 0);
  if (canFlyArt && miniArtEl) miniArtEl.style.opacity = '0';
  // On close, hide the real mini player pill during the flight so the collapsing
  // sheet reads as *becoming* the pill rather than collapsing onto a static box.
  if (!open && pillEl) pillEl.style.opacity = '0';

  // Promote the properties that change every frame.
  const hints: { el: HTMLElement; previous: string; value: string }[] = [
    { el: rootEl, previous: rootEl.style.willChange, value: 'clip-path, opacity' },
  ];
  if (backdropEl) hints.push({ el: backdropEl, previous: backdropEl.style.willChange, value: 'opacity' });
  if (canFlyArt && artOuterEl) hints.push({ el: artOuterEl, previous: artOuterEl.style.willChange, value: 'transform' });
  if (canFlyArt && artInnerEl) hints.push({ el: artInnerEl, previous: artInnerEl.style.willChange, value: 'border-radius' });
  for (const hint of hints) hint.el.style.willChange = hint.value;
  const restoreHints = () => {
    for (const hint of hints) hint.el.style.willChange = hint.previous;
  };

  const duration = open ? OPEN_MS : CLOSE_MS;

  // Handle returned immediately; the animation creation is deferred one frame so
  // the browser can paint the pinned starting state first (no first-frame hitch).
  const handle: TransitionHandle = {
    cancel() {
      cancelled = true;
      restoreMiniArt();
      animations.forEach((a) => a.cancel());
      restoreHints();
    },
  };

  let rafId = requestAnimationFrame(() => {
    if (cancelled) return;

    // 1. Root sheet clip-path morph (+ gentle fade at the very end of close).
    const animateRootOpacity = !open || hadPrevious;
    const rootFrames: Keyframe[] = [];
    for (let i = 0; i <= STEPS; i++) {
      const u = i / STEPS;
      // Open: critically-damped spring (gentle start, settle). Close: ease-out
      // cubic so the sheet responds immediately instead of lingering full-size.
      const p = open ? spring(u) : 1 - Math.pow(1 - u, 3);
      const clipPath = lerpClip(startInsets, endInsets, p);
      if (!animateRootOpacity) {
        rootFrames.push({ offset: u, clipPath });
        continue;
      }
      const opacity = open
        ? lerp(currentRootOpacity, 1, p)
        // Close: keep the sheet visible until the collapse is mostly done, then
        // dissolve, so the shrink into the pill is actually seen.
        : lerp(currentRootOpacity, 0, clamp01((p - 0.7) / 0.3));
      rootFrames.push({ offset: u, clipPath, opacity });
    }
    const rootAnim = rootEl.animate(rootFrames, { duration, easing: 'linear', fill: 'forwards' });
    animations.push(rootAnim);

    // 2. Mesh backdrop bloom/dissolve.
    if (backdropEl) {
      const backdropFrames: Keyframe[] = [];
      const fromOpacity = hadPrevious ? currentBackdropOpacity : open ? 0 : 1;
      for (let i = 0; i <= STEPS; i++) {
        const u = i / STEPS;
        const p = open ? spring(u) : 1 - Math.pow(1 - u, 3);
        const opacity = open
          ? lerp(fromOpacity, 1, clamp01(p / 0.35))
          : lerp(fromOpacity, 0, clamp01((p - 0.6) / 0.4));
        backdropFrames.push({ offset: u, opacity });
      }
      animations.push(backdropEl.animate(backdropFrames, { duration, easing: 'linear', fill: 'forwards' }));
    }

    // 2b. Mini player pill fade-in on close: the collapsing sheet *becomes* the
    // pill, so the real pill is revealed only as the sheet finishes.
    if (!open && pillEl) {
      const pillFrames: Keyframe[] = [];
      for (let i = 0; i <= STEPS; i++) {
        const u = i / STEPS;
        const p = 1 - Math.pow(1 - u, 3);
        const opacity = clamp01((p - 0.8) / 0.2);
        pillFrames.push({ offset: u, opacity });
      }
      animations.push(pillEl.animate(pillFrames, { duration, easing: 'linear', fill: 'forwards' }));
    }

    // 3. Artwork FLIP flight.
    if (canFlyArt && artOuterEl && artInnerEl && fullArtRect && miniArtRect) {
      const startArt = open
        ? currentArtRect && currentArtRect.width > 0
          ? currentArtRect
          : miniArtRect
        : currentArtRect && currentArtRect.width > 0
          ? currentArtRect
          : fullArtRect;
      const endArt = open ? fullArtRect : miniArtRect;

      const fullCx = fullArtRect.left + fullArtRect.width / 2;
      const fullCy = fullArtRect.top + fullArtRect.height / 2;
      const pauseScale = playing ? 1 : 0.92;
      const startCorner = open ? 6 : 10 * pauseScale;
      const endCorner = open ? 10 * pauseScale : 6;

      const outerFrames: Keyframe[] = [];
      const innerFrames: Keyframe[] = [];
      for (let i = 0; i <= STEPS; i++) {
        const u = i / STEPS;
        const p = open ? spring(u) : 1 - Math.pow(1 - u, 3);
        const r = lerpRect(startArt, endArt, p);
        const tx = r.left + r.width / 2 - fullCx;
        const ty = r.top + r.height / 2 - fullCy;
        const sx = r.width / fullArtRect.width;
        const sy = r.height / fullArtRect.height;

        // Crossfade the flying sleeve at the ends so the handover to the real
        // mini thumbnail (and back) has no hard cut: it fades in over the
        // first 18% on open and out over the last 18% on close.
        const sleeveOpacity = open
          ? clamp01(p / 0.18)
          : clamp01((1 - p) / 0.15);
        outerFrames.push({
          offset: u,
          opacity: sleeveOpacity,
          transform: `translate3d(${tx.toFixed(2)}px, ${ty.toFixed(2)}px, 0) scale(${sx.toFixed(4)}, ${sy.toFixed(4)})`,
        });
        const visualRadius = lerp(startCorner, endCorner, p);
        const cssRadius = visualRadius / Math.max(0.05, Math.min(sx, sy) * pauseScale);
        innerFrames.push({
          offset: u,
          borderRadius: `${cssRadius.toFixed(2)}px`,
        });
      }

      animations.push(artOuterEl.animate(outerFrames, { duration, easing: 'linear', fill: 'forwards' }));
      animations.push(artInnerEl.animate(innerFrames, { duration, easing: 'linear', fill: 'forwards' }));
    }

    // 3b. Info + transport FLIP flight (the mini player's title/artist and
    // transport controls fly into their full-screen positions).
    const miniInfoRect = miniInfoEl?.getBoundingClientRect();
    const miniTransportRect = miniTransportEl?.getBoundingClientRect();
    const fullInfoRect = infoEl?.getBoundingClientRect();
    const fullTransportRect = transportEl?.getBoundingClientRect();

    if (infoEl && fullInfoRect && miniInfoRect && miniInfoRect.width > 0 && fullInfoRect.width > 0) {
      const dx = open ? miniInfoRect.left - fullInfoRect.left : 0;
      const dy = open ? miniInfoRect.top - fullInfoRect.top : 0;
      const sx = open ? Math.max(0.45, miniInfoRect.height / Math.max(1, fullInfoRect.height)) : 1;
      const from = open ? `translate3d(${dx}px, ${dy}px, 0) scale(${sx})` : 'translate3d(0, 0, 0) scale(1)';
      const to = open ? 'translate3d(0, 0, 0) scale(1)' : `translate3d(${dx}px, ${dy}px, 0) scale(${sx})`;
      // sync origin
      infoEl.style.transformOrigin = '0 0';
      infoEl.style.transform = open ? from : to;
      animations.push(infoEl.animate([{ transform: from }, { transform: to }], { duration, easing: 'linear', fill: 'forwards' }));
    }

    if (transportEl && fullTransportRect && miniTransportRect && miniTransportRect.width > 0 && fullTransportRect.width > 0) {
      const dx = open ? (miniTransportRect.left + miniTransportRect.width / 2) - (fullTransportRect.left + fullTransportRect.width / 2) : 0;
      const dy = open ? (miniTransportRect.top + miniTransportRect.height / 2) - (fullTransportRect.top + fullTransportRect.height / 2) : 0;
      const sx = open ? Math.min(1, Math.max(0.35, miniTransportRect.width / Math.max(1, fullTransportRect.width))) : 1;
      const from = open ? `translate3d(${dx}px, ${dy}px, 0) scale(${sx})` : 'translate3d(0, 0, 0) scale(1)';
      const to = open ? 'translate3d(0, 0, 0) scale(1)' : `translate3d(${dx}px, ${dy}px, 0) scale(${sx})`;
      transportEl.style.transformOrigin = 'center center';
      transportEl.style.transform = open ? from : to;
      animations.push(transportEl.animate([{ transform: from }, { transform: to }], { duration, easing: 'linear', fill: 'forwards' }));
    }

    // 4. Metadata, transport, corner chrome and lyrics/queue fade & settle.
    const fadeNodes = rootEl.querySelectorAll<HTMLElement>('[data-fs-fade]');
    fadeNodes.forEach((node) => {
      const frames: Keyframe[] = [];
      for (let i = 0; i <= STEPS; i++) {
        const u = i / STEPS;
        const p = open ? spring(u) : 1 - Math.pow(1 - u, 3);
        if (open) {
          const alpha = clamp01((p - 0.16) / 0.62);
          const y = lerp(14, 0, clamp01((p - 0.12) / 0.72));
          frames.push({ offset: u, opacity: alpha, transform: `translate3d(0, ${y.toFixed(2)}px, 0)` });
        } else {
          const alpha = clamp01(1 - (p - 0.3) / 0.5);
          const y = lerp(0, 6, clamp01(p / 0.5));
          frames.push({ offset: u, opacity: alpha, transform: `translate3d(0, ${y.toFixed(2)}px, 0)` });
        }
      }
      animations.push(node.animate(frames, { duration, easing: 'linear', fill: 'forwards' }));
    });

    rootAnim.onfinish = () => {
      if (cancelled) return;
      // Release every animation's fill:forwards first, otherwise the inline
      // opacity/transform they hold (e.g. the pill at 0 during the flight)
      // survives the manual clear below.
      animations.forEach((a) => a.cancel());
      restoreMiniArt();
      if (pillEl) pillEl.style.opacity = '1';
      rootEl.style.clipPath = '';
      if (backdropEl) backdropEl.style.opacity = '';
      if (infoEl) infoEl.style.transform = '';
      if (transportEl) transportEl.style.transform = '';
      restoreHints();
      onFinish();
    };
  });

  // Make sure a cancellation during the deferred frame still cleans up.
  const originalCancel = handle.cancel;
  handle.cancel = () => {
    cancelled = true;
    cancelAnimationFrame(rafId);
    restoreMiniArt();
    animations.forEach((a) => a.cancel());
    rootEl.style.clipPath = '';
    if (backdropEl) backdropEl.style.opacity = '';
    if (pillEl) pillEl.style.opacity = '';
    restoreHints();
    originalCancel();
  };

  return handle;
}