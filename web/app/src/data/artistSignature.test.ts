import { describe, expect, it } from 'vitest';
import { effectiveSignatureBaseUrl, isValidSignatureApiUrl, normalizeSignatureApiUrl, parseArtistSignature } from './artistSignature';

describe('artistSignature helpers', () => {
  it('normalizes and validates signature API URLs like Android AppSettings', () => {
    expect(normalizeSignatureApiUrl('  https://sigs.example.com///  ')).toBe('https://sigs.example.com');
    expect(isValidSignatureApiUrl('https://sigs.example.com')).toBe(true);
    expect(isValidSignatureApiUrl('http://localhost:8080/')).toBe(true);
    expect(isValidSignatureApiUrl('ftp://sigs.example.com')).toBe(false);
    expect(effectiveSignatureBaseUrl(false, 'https://sigs.example.com')).toBeNull();
    expect(effectiveSignatureBaseUrl(true, 'https://sigs.example.com/')).toBe('https://sigs.example.com');
  });

  it('returns null when ambiguous matches[] exist without signatures[]', () => {
    expect(parseArtistSignature(JSON.stringify({ matches: [{ name: 'A' }, { name: 'B' }] }))).toBeNull();
  });

  it('ranks license, SVG format, verification, panoramic bonus, then resolution area', () => {
    const body = JSON.stringify({
      signatures: [
        {
          url: 'https://img.example.com/raster-unverified.png',
          format: 'png',
          width: 800,
          height: 300,
          verification: 'unverified',
          license: { status: 'known' },
        },
        {
          asset: {
            url: 'https://img.example.com/vector-verified.svg',
            format: 'svg',
            width: 500,
            height: 200,
          },
          verification: 'artist_verified',
          license: { status: 'known' },
        },
      ],
    });
    expect(parseArtistSignature(body)).toEqual({
      imageUrl: 'https://img.example.com/vector-verified.svg',
      aspect: 2.5,
      format: 'svg',
    });
  });

  it('supports legacy original_url and plain-string asset shapes', () => {
    expect(
      parseArtistSignature(
        JSON.stringify({
          signatures: [{ asset: 'https://upload.wikimedia.org/sig.png?v=1' }],
        }),
      ),
    ).toEqual({
      imageUrl: 'https://upload.wikimedia.org/sig.png?v=1',
      aspect: 2.5,
      format: 'png',
    });

    expect(
      parseArtistSignature(
        JSON.stringify({
          signatures: [{ original_url: 'https://upload.wikimedia.org/sig.svg' }],
        }),
      ),
    ).toEqual({
      imageUrl: 'https://upload.wikimedia.org/sig.svg',
      aspect: 2.5,
      format: 'svg',
    });
  });
});
