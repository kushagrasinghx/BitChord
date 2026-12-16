import type { AppleMotion } from './motion';
import { HERO_BANNER_MIN_HEIGHT, HERO_BANNER_MIN_WIDTH } from '../artistHeroSource';

/**
 * Reading an Apple Music artist page (no network here, so it can be tested on its own).
 */

/**
 * What Apple Music's artist page shows at the top (Mac / Apple TV quality):
 * the full-resolution hero photograph, an optional looping HLS motion header,
 * the artist's title logo drawn over it as a separate transparent image, and
 * Apple's own colours for that artwork. Most artists have no logo.
 */
export interface AppleArtistArt {
  heroUrl: string;
  /** Width over height of the photograph. */
  heroAspect: number;
  /** Apple Music Mac/TV animated artist header HLS clip, or null when absent. */
  motion: AppleMotion | null;
  /** A transparent PNG, or null for the many artists without one. */
  logoUrl: string | null;
  /** Width over height, so the logo can be sized before it decodes. */
  logoAspect: number;
  /** Apple's `bgColor` for the artwork: what the page is tinted with. */
  background: string;
  /** Apple's `textColor1`. */
  accent: string;
  /** The colour Apple fills the artist's Play button with; absent for some artists. */
  keyColor: string | null;
  /** True when Apple's image dimensions are smaller than a proper hero banner. */
  heroSmall?: true;
  /** True when Apple's crop metadata indicates a circular avatar crop. */
  heroCircular?: true;
}

/** Apple Music Mac/TV serve up to 4K (4320px) wide artist heroes and crisp Retina logos. */
const HERO_MAX_WIDTH = 4320;
const LOGO_MAX_WIDTH = 2400;

const ARTIST_MOTION_KEYS = [
  'motionArtistWide16x9',
  'motionArtistFullscreen16x9',
  'motionDetailWide',
  'motionArtistWide',
  'motionArtistSquare1x1',
  'motionSquareVideo1x1',
  'motionDetailSquare',
  'motionDetailTall',
] as const;

const EDITORIAL_ARTWORK_KEYS = [
  'bannerUber',
  'storeFlowcase',
  'artistBanner',
  'superHeroWide',
  'centeredFullscreenBackground',
  'subscriptionHero',
  'heroPlaceholder',
  'vip',
] as const;

export type Json = Record<string, unknown>;
export const obj = (v: unknown): Json | null => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Json) : null);
export const str = (v: unknown): string => (typeof v === 'string' ? v : '');
export const num = (v: unknown): number => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
export function parse(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

/** Case, accents and punctuation are not what makes two names different (AppleArtistArt.kt's normalized()). */
export function normalized(name: string): string {
  return name.toLowerCase().normalize('NFD').replace(/[^\p{L}\p{N}]/gu, '');
}

/** Apple's colours are six hex digits with no prefix. */
function hex(value: unknown): string | null {
  const v = str(value);
  return /^[0-9a-f]{6}$/i.test(v) ? `#${v.toLowerCase()}` : null;
}

/** Fills Apple's image URL template ({w}x{h}{c}.{f}). */
function fill(template: unknown, w: number, h: number, format: string): string | null {
  const url = str(template);
  if (!url.includes('{w}')) return null;
  return url.replace('{w}', String(w)).replace('{h}', String(h)).replace('{c}', 'bb').replace('{f}', format);
}

/** The first object anywhere in [node] that has an `artistLogo` key: the artist page's header. */
function findHeader(node: unknown): Json | null {
  if (Array.isArray(node)) {
    for (const child of node) {
      const found = findHeader(child);
      if (found) return found;
    }
    return null;
  }
  const o = obj(node);
  if (!o) return null;
  if ('artistLogo' in o) return o;
  for (const child of Object.values(o)) {
    const found = findHeader(child);
    if (found) return found;
  }
  return null;
}

function artistMotionOf(videoArtwork: Json | null): { motion: AppleMotion; previewFrame: Json | null } | null {
  if (!videoArtwork) return null;
  const picks: { url: string; previewFrame: Json | null }[] = [];
  for (const key of ARTIST_MOTION_KEYS) {
    const asset = obj(videoArtwork[key]);
    if (!asset) continue;
    const url = str(asset.video) || str(asset.videoUrl) || str(asset.hlsUrl) || str(asset.url);
    if (!url || !url.startsWith('http')) continue;
    if (!picks.some((p) => p.url === url)) {
      picks.push({ url, previewFrame: obj(asset.previewFrame) });
    }
  }
  const first = picks[0];
  if (!first) return null;
  return {
    motion: { url: first.url, fallbackUrl: picks[1]?.url ?? null },
    previewFrame: first.previewFrame,
  };
}

function buildArt({
  hero,
  logo,
  videoArtwork,
  keyColor,
}: {
  hero: Json;
  logo: Json | null;
  videoArtwork: Json | null;
  keyColor: string | null;
}): AppleArtistArt | null {
  const heroW = num(hero.width);
  const heroH = num(hero.height);
  if (!heroW || !heroH) return null;
  const targetHeroW = Math.min(heroW, HERO_MAX_WIDTH);
  const heroUrl = fill(hero.url, targetHeroW, Math.round((targetHeroW * heroH) / heroW), 'jpg');
  if (!heroUrl) return null;

  const logoW = num(logo?.width);
  const logoH = num(logo?.height);
  const targetLogoW = logo && logoW ? Math.min(logoW, LOGO_MAX_WIDTH) : 0;
  const logoUrl =
    logo && targetLogoW && logoH ? fill(logo.url, targetLogoW, Math.round((targetLogoW * logoH) / logoW), 'png') : null;

  const motionInfo = artistMotionOf(videoArtwork);
  const colourSource = motionInfo?.previewFrame ?? hero;
  const background = hex(colourSource.bgColor) ?? hex(hero.bgColor);
  if (!background) return null;

  const crop = str(hero.crop).toLowerCase();
  const heroSmall = heroW < HERO_BANNER_MIN_WIDTH || heroH < HERO_BANNER_MIN_HEIGHT;
  const heroCircular = crop === 'sr' || crop === 'circle' || crop === 'cc';

  return {
    heroUrl,
    heroAspect: heroW / heroH,
    motion: motionInfo?.motion ?? null,
    logoUrl,
    logoAspect: logoUrl ? logoW / logoH : 1,
    background,
    accent: hex(colourSource.textColor1) ?? hex(hero.textColor1) ?? background,
    keyColor,
    ...(heroSmall ? { heroSmall: true } : {}),
    ...(heroCircular ? { heroCircular: true } : {}),
  };
}

/** The header art in an artist page's hydration JSON; null when it has none. */
export function parseArtistPage(html: string): AppleArtistArt | null {
  const marker = html.indexOf('id="serialized-server-data"');
  if (marker < 0) return null;
  const start = html.indexOf('>', marker) + 1;
  const end = html.indexOf('</script>', start);
  if (start <= 0 || end < 0) return null;
  const header = findHeader(parse(html.slice(start, end)));
  if (!header) return null;

  // Absent for most artists: the key is there and null.
  const logo = obj(obj(header.artistLogo)?.dictionary);
  const hero = obj(obj(header.artwork)?.dictionary) ?? obj(obj(header.colorBackdropArtwork)?.dictionary);
  if (!hero) return null;
  // Prefer Apple's widescreen desktop header loops (`wideVideoArtwork` -> `motionArtistWide16x9`)
  // over square mobile loops (`videoArtwork` -> `motionArtistSquare1x1`) while preserving fallback retry.
  const wideVideo = obj(obj(header.wideVideoArtwork)?.dictionary) ?? obj(header.wideVideoArtwork);
  const squareVideo = obj(obj(header.videoArtwork)?.dictionary) ?? obj(header.videoArtwork);
  const videoArtwork = wideVideo || squareVideo ? { ...squareVideo, ...wideVideo } : null;
  return buildArt({ hero, logo, videoArtwork, keyColor: hex(header.keyColor) });
}

/**
 * Parses an Apple Music Catalog API artist record (`/v1/catalog/.../artists/{id}?extend=editorialArtwork,editorialVideo`)
 * into Mac/TV-quality hero + motion art.
 */
export function parseCatalogArtist(root: unknown): AppleArtistArt | null {
  const record = obj(((obj(root)?.data as unknown[] | undefined) ?? [])[0]);
  const attributes = obj(record?.attributes);
  if (!attributes) return null;
  const editorial = obj(attributes.editorialArtwork);
  let hero: Json | null = null;
  if (editorial) {
    for (const key of EDITORIAL_ARTWORK_KEYS) {
      const candidate = obj(editorial[key]);
      if (candidate && num(candidate.width) > 0 && num(candidate.height) > 0) {
        hero = candidate;
        break;
      }
    }
  }
  hero ??= obj(attributes.artwork);
  if (!hero) return null;
  const videoArtwork = obj(attributes.editorialVideo);
  return buildArt({ hero, logo: null, videoArtwork, keyColor: null });
}
