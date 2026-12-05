import { useEffect, useState } from 'react';
import { desktop } from '@/lib/desktop';
import { applyAppearance, useAppearance } from '@/state/appearance';
import { usePlayer } from '@/state/player';
import { useDesktopMedia } from './DesktopMedia';
import { GlassRenderer, gpuGlassSupported } from './GlassRenderer';
import { MeshBackdrop } from './MeshBackdrop';
import { SignInSheet } from './SignInSheet';

const GPU = typeof document !== 'undefined' && gpuGlassSupported();

/**
 * The lens the glass refracts through: a displacement map that is neutral
 * (no shift) in the middle and bends the backdrop more and more towards the
 * edges, the way a thick pane of curved glass does. Red shifts x, green y.
 */
const DISPLACEMENT_MAP =
  'data:image/svg+xml,' +
  encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200" viewBox="0 0 200 200" preserveAspectRatio="none">
<defs>
<linearGradient id="x" x1="0" x2="1" y1="0" y2="0"><stop offset="0" stop-color="#ff0000"/><stop offset="1" stop-color="#000000"/></linearGradient>
<linearGradient id="y" x1="0" x2="0" y1="0" y2="1"><stop offset="0" stop-color="#00ff00"/><stop offset="1" stop-color="#000000"/></linearGradient>
<filter id="soft" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="14"/></filter>
</defs>
<rect width="200" height="200" fill="#000"/>
<rect width="200" height="200" fill="url(#x)"/>
<rect width="200" height="200" fill="url(#y)" style="mix-blend-mode:screen"/>
<rect x="22" y="22" width="156" height="156" rx="36" fill="#808080" filter="url(#soft)"/>
</svg>`);

/** The SVG filter `backdrop-filter: url(#bc-liquid-glass)` points at (styles/liquid.css). */
function RefractionFilter({ strength }: { strength: number }) {
  return (
    <svg aria-hidden width="0" height="0" style={{ position: 'absolute', width: 0, height: 0 }}>
      <filter id="bc-liquid-glass" x="0%" y="0%" width="100%" height="100%" colorInterpolationFilters="sRGB">
        <feImage href={DISPLACEMENT_MAP} x="0" y="0" width="100%" height="100%" preserveAspectRatio="none" result="map" />
        <feDisplacementMap in="SourceGraphic" in2="map" scale={strength} xChannelSelector="R" yChannelSelector="G" result="bent" />
        {/* A whisper of chromatic separation at the rim, as real glass splits light. */}
        <feColorMatrix in="bent" type="saturate" values="1.15" />
      </filter>
    </svg>
  );
}

/** The current song's artwork, blown up and blurred behind everything. */
function ArtworkGlow({ url }: { url: string | null }) {
  const [shown, setShown] = useState(url);
  useEffect(() => {
    if (url) setShown(url);
  }, [url]);
  return (
    <div aria-hidden className="liquid-ambient">
      {shown && <img key={shown} src={shown} alt="" className="liquid-ambient-art" />}
      <div className="liquid-ambient-blobs" />
    </div>
  );
}

/**
 * Appearance plumbing for the app shell: keeps <html> in step with
 * Settings › Appearance, provides the refraction filter, the ambient
 * backdrop the glass sits on, and the desktop sign-in toast.
 */
export function LiquidGlass() {
  const appearance = useAppearance();
  const artwork = usePlayer((s) => s.nowPlaying?.artworkUrl ?? null);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');

  useEffect(() => applyAppearance(appearance), [appearance]);

  // The window is see-through (Mica/Acrylic) only while the glass stands on the desktop.
  const material = appearance.style === 'liquid' && appearance.backdrop === 'desktop' ? appearance.windowMaterial : 'none';
  useEffect(() => {
    void desktop?.setPrefs({ material });
  }, [material]);

  useDesktopMedia();
  const liquid = appearance.style === 'liquid';
  const gpu = liquid && GPU && appearance.renderer === 'gpu' && appearance.backdrop !== 'desktop';
  return (
    <>
      <RefractionFilter strength={appearance.refraction * 0.9} />
      {gpu && <GlassRenderer />}
      {!gpu && liquid && appearance.backdrop === 'artwork' && <ArtworkGlow url={artwork} />}
      {!gpu && liquid && appearance.backdrop === 'mesh' && (
        <div aria-hidden className="liquid-ambient liquid-ambient-mesh">
          <MeshBackdrop artworkUrl={artwork} playing={playing} />
        </div>
      )}
      <SignInSheet />
    </>
  );
}
