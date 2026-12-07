import { describe, expect, it } from 'vitest';
import { isRectangularBannerDimensions, selectArtistHeroSource } from './artistHeroSource';

describe('artistHeroSource', () => {
  it('detects proper wide rectangular banners vs portrait, square/circular, and small images', () => {
    expect(isRectangularBannerDimensions({ width: 2880, height: 1200 })).toBe(true);
    expect(isRectangularBannerDimensions({ width: 1920, height: 1080 })).toBe(true);
    expect(isRectangularBannerDimensions({ width: 1200, height: 1200 })).toBe(false);
    expect(isRectangularBannerDimensions({ width: 900, height: 1200 })).toBe(false);
    expect(isRectangularBannerDimensions({ width: 480, height: 200 })).toBe(false);
  });

  it('prefers Apple animated banner when enabled in settings and available', () => {
    expect(
      selectArtistHeroSource({
        allowMotion: true,
        apple: { heroAspect: 1, hasMotion: true },
        appleLoaded: { width: 1200, height: 1200 },
        youtubeUrl: 'https://yt/banner.jpg',
        youtubeLoaded: { width: 2880, height: 1200 },
      }),
    ).toBe('apple-motion');
  });

  it('falls back to YouTube Music banner when animated setting is off and Apple photo is portrait/circular/small', () => {
    // Portrait Apple photo -> YouTube wide banner
    expect(
      selectArtistHeroSource({
        allowMotion: false,
        apple: { heroAspect: 0.75, hasMotion: true },
        appleLoaded: { width: 900, height: 1200 },
        youtubeUrl: 'https://yt/banner.jpg',
        youtubeLoaded: { width: 2880, height: 1200 },
      }),
    ).toBe('youtube');

    // Circular / 1:1 Apple photo -> YouTube wide banner
    expect(
      selectArtistHeroSource({
        allowMotion: false,
        apple: { heroAspect: 1, hasMotion: false, heroCircular: true },
        appleLoaded: { width: 1200, height: 1200 },
        youtubeUrl: 'https://yt/banner.jpg',
        youtubeLoaded: { width: 1920, height: 800 },
      }),
    ).toBe('youtube');

    // Small Apple photo -> YouTube banner
    expect(
      selectArtistHeroSource({
        allowMotion: false,
        apple: { heroAspect: 2, hasMotion: false, heroSmall: true },
        appleLoaded: { width: 400, height: 200 },
        youtubeUrl: 'https://yt/banner.jpg',
        youtubeLoaded: { width: 1440, height: 600 },
      }),
    ).toBe('youtube');
  });

  it('prefers Apple rectangle banner when both Apple and YouTube have rectangle banners', () => {
    expect(
      selectArtistHeroSource({
        allowMotion: false,
        apple: { heroAspect: 4, hasMotion: false },
        appleLoaded: { width: 4320, height: 1080 },
        youtubeUrl: 'https://yt/banner.jpg',
        youtubeLoaded: { width: 2880, height: 1200 },
      }),
    ).toBe('apple');
  });

  it('falls back to Apple if YouTube hero image errors out', () => {
    expect(
      selectArtistHeroSource({
        allowMotion: false,
        apple: { heroAspect: 1, hasMotion: false },
        appleLoaded: { width: 1200, height: 1200 },
        youtubeUrl: 'https://yt/banner.jpg',
        youtubeLoaded: null,
        youtubeError: true,
      }),
    ).toBe('apple');
  });
});
