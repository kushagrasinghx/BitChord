/**
 * Decides which artist hero media source to display:
 * 1. Apple Music animated banner (`motion`) when enabled in Settings and available.
 * 2. Apple Music static rectangle banner when Apple has a wide rectangular image.
 * 3. YouTube Music banner when Apple's photo is portrait, square/circular, small, or absent.
 */

export const HERO_BANNER_MIN_ASPECT = 1.35;
export const HERO_BANNER_MIN_WIDTH = 640;
export const HERO_BANNER_MIN_HEIGHT = 240;

export type ArtistHeroSource = 'apple-motion' | 'apple' | 'youtube' | 'none';

export interface HeroDimensions {
  width: number;
  height: number;
}

export function isRectangularBannerDimensions(dims: HeroDimensions | null | undefined): boolean {
  if (!dims || dims.width <= 0 || dims.height <= 0) return false;
  return (
    dims.width >= HERO_BANNER_MIN_WIDTH &&
    dims.height >= HERO_BANNER_MIN_HEIGHT &&
    dims.width / dims.height >= HERO_BANNER_MIN_ASPECT
  );
}

export interface HeroSourceInput {
  allowMotion: boolean;
  apple: {
    heroAspect: number;
    hasMotion: boolean;
    heroSmall?: boolean;
    heroCircular?: boolean;
  } | null;
  appleLoaded: HeroDimensions | null;
  youtubeUrl: string | null;
  youtubeLoaded: HeroDimensions | null;
  youtubeError?: boolean;
}

export function selectArtistHeroSource({
  allowMotion,
  apple,
  appleLoaded,
  youtubeUrl,
  youtubeLoaded,
  youtubeError = false,
}: HeroSourceInput): ArtistHeroSource {
  if (allowMotion && apple?.hasMotion) {
    return 'apple-motion';
  }

  const appleIsNonBanner = Boolean(apple && (apple.heroSmall || apple.heroCircular));
  const appleIsBanner = Boolean(
    apple &&
      !appleIsNonBanner &&
      (appleLoaded ? isRectangularBannerDimensions(appleLoaded) : apple.heroAspect >= HERO_BANNER_MIN_ASPECT),
  );

  const hasYoutube = Boolean(youtubeUrl && !youtubeError);
  const youtubeIsBanner = hasYoutube && isRectangularBannerDimensions(youtubeLoaded);

  if (appleIsBanner) {
    return 'apple';
  }

  if (apple && hasYoutube) {
    if (youtubeIsBanner) return 'youtube';
    if (!youtubeLoaded) return 'youtube';
    const appleAspect = appleLoaded ? appleLoaded.width / appleLoaded.height : apple.heroAspect;
    const ytAspect = youtubeLoaded.width / youtubeLoaded.height;
    const appleWidth = appleLoaded?.width ?? 0;
    const appleTooSmall = Boolean(apple.heroSmall) || (appleLoaded !== null && (appleLoaded.width < HERO_BANNER_MIN_WIDTH || appleLoaded.height < HERO_BANNER_MIN_HEIGHT));
    if (appleTooSmall && youtubeLoaded.width >= appleWidth) return 'youtube';
    if (ytAspect > appleAspect + 0.15) return 'youtube';
    // Both are non-banners (e.g. 1:1); keep Apple unless YouTube is actually wider or higher resolution.
    if (appleLoaded && youtubeLoaded.width > appleLoaded.width) return 'youtube';
    return 'apple';
  }

  if (apple) return 'apple';
  if (hasYoutube) return 'youtube';
  return 'none';
}
