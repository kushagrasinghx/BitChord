import { describe, expect, it } from 'vitest';
import { parseArtistPage, parseCatalogArtist } from './artistPage';

/** The shape AppleArtistArt.kt reads: the header sits somewhere in the page's hydration JSON. */
function page(header: object): string {
  const data = [{ intent: {}, data: { sections: [{ id: 'header', items: [header] }] } }];
  return `<html><script type="application/json" id="serialized-server-data">${JSON.stringify(data)}</script></html>`;
}

const hero = { url: 'https://is1-ssl.mzstatic.com/image/thumb/a/{w}x{h}{c}.{f}', width: 4320, height: 1080, bgColor: '1a2b3c', textColor1: 'f0e0d0' };

describe('parseArtistPage', () => {
  it('reads the full Mac/TV resolution photo, the title logo and Apple’s colours', () => {
    const art = parseArtistPage(
      page({
        artistLogo: { dictionary: { url: 'https://is1-ssl.mzstatic.com/image/thumb/logo/{w}x{h}{c}.{f}', width: 2000, height: 500 } },
        artwork: { dictionary: hero },
        keyColor: 'FA2D48',
      }),
    );
    expect(art).toEqual({
      heroUrl: 'https://is1-ssl.mzstatic.com/image/thumb/a/4320x1080bb.jpg',
      heroAspect: 4,
      motion: null,
      logoUrl: 'https://is1-ssl.mzstatic.com/image/thumb/logo/2000x500bb.png',
      logoAspect: 4,
      background: '#1a2b3c',
      accent: '#f0e0d0',
      keyColor: '#fa2d48',
    });
  });

  it('extracts wide Apple TV/Mac motion video and previewFrame colours when present', () => {
    const art = parseArtistPage(
      page({
        artistLogo: null,
        artwork: { dictionary: hero },
        videoArtwork: {
          dictionary: {
            motionArtistWide16x9: {
              video: 'https://mvod.itunes.apple.com/wide.m3u8',
              previewFrame: { bgColor: '090a0b', textColor1: 'ffffff' },
            },
            motionArtistSquare1x1: {
              video: 'https://mvod.itunes.apple.com/square.m3u8',
            },
          },
        },
      }),
    );
    expect(art?.motion).toEqual({
      url: 'https://mvod.itunes.apple.com/wide.m3u8',
      fallbackUrl: 'https://mvod.itunes.apple.com/square.m3u8',
    });
    expect(art?.background).toBe('#090a0b');
    expect(art?.accent).toBe('#ffffff');
  });

  it('keeps the photo for an artist with no logo and no key colour', () => {
    const art = parseArtistPage(page({ artistLogo: null, artwork: { dictionary: hero } }));
    expect(art?.logoUrl).toBeNull();
    expect(art?.keyColor).toBeNull();
    expect(art?.background).toBe('#1a2b3c');
  });

  it('falls back to the colour backdrop artwork', () => {
    const art = parseArtistPage(page({ artistLogo: null, artwork: null, colorBackdropArtwork: { dictionary: hero } }));
    expect(art?.heroUrl).toContain('4320x1080bb.jpg');
  });

  it('prefers wideVideoArtwork 16:9 loops ahead of square videoArtwork while preserving fallback', () => {
    const art = parseArtistPage(
      page({
        artistLogo: null,
        artwork: { dictionary: hero },
        videoArtwork: {
          dictionary: {
            motionArtistSquare1x1: { video: 'https://mvod.itunes.apple.com/square.m3u8' },
          },
        },
        wideVideoArtwork: {
          dictionary: {
            motionArtistWide16x9: {
              video: 'https://mvod.itunes.apple.com/wide16x9.m3u8',
              previewFrame: { bgColor: '40585a', textColor1: 'd3f6ea' },
            },
          },
        },
      }),
    );
    expect(art?.motion).toEqual({
      url: 'https://mvod.itunes.apple.com/wide16x9.m3u8',
      fallbackUrl: 'https://mvod.itunes.apple.com/square.m3u8',
    });
    expect(art?.background).toBe('#40585a');
  });

  it('is nothing for a page without the header or with broken JSON', () => {
    expect(parseArtistPage('<html></html>')).toBeNull();
    expect(parseArtistPage('<script id="serialized-server-data">{nope</script>')).toBeNull();
    expect(parseArtistPage(page({ artistLogo: null, artwork: { dictionary: { ...hero, bgColor: '' } } }))).toBeNull();
  });
});

describe('parseCatalogArtist', () => {
  it('reads Apple Music Catalog editorial artwork and motion video', () => {
    const art = parseCatalogArtist({
      data: [
        {
          id: '479756766',
          attributes: {
            editorialArtwork: {
              bannerUber: { url: 'https://is1-ssl.mzstatic.com/image/thumb/uber/{w}x{h}{c}.{f}', width: 3840, height: 2160, bgColor: '112233', textColor1: 'eeeeee' },
            },
            editorialVideo: {
              motionArtistWide16x9: { video: 'https://mvod.itunes.apple.com/tv.m3u8' },
            },
          },
        },
      ],
    });
    expect(art?.heroUrl).toBe('https://is1-ssl.mzstatic.com/image/thumb/uber/3840x2160bb.jpg');
    expect(art?.motion).toEqual({ url: 'https://mvod.itunes.apple.com/tv.m3u8', fallbackUrl: null });
    expect(art?.background).toBe('#112233');
  });

  it('flags small or circular Apple artist artwork so the page can prefer YouTube banners', () => {
    const small = parseArtistPage(
      page({
        artistLogo: null,
        artwork: { dictionary: { ...hero, width: 400, height: 400, crop: 'sr' } },
      }),
    );
    expect(small?.heroSmall).toBe(true);
    expect(small?.heroCircular).toBe(true);
  });
});
