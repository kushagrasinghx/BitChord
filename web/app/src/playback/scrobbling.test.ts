import { describe, expect, it } from 'vitest';
import { md5, shouldScrobbleAt, signLastfmParams } from './scrobbling';

describe('scrobbling', () => {
  it('computes RFC 1321 MD5 digests accurately', () => {
    expect(md5('')).toBe('d41d8cd98f00b204e9800998ecf8427e');
    expect(md5('abc')).toBe('900150983cd24fb0d6963f7d28e17f72');
    expect(md5('message digest')).toBe('f96b697d7cb7938d525a2f31aaf161d0');
  });

  it('signs Last.fm parameters in alphabetical order omitting format', () => {
    const sig = signLastfmParams(
      {
        track: 'Time',
        artist: 'Pink Floyd',
        api_key: 'testkey',
        method: 'track.scrobble',
        format: 'json',
      },
      'mysecret',
    );
    expect(sig).toBe(md5('api_keytestkeyartistPink Floydmethodtrack.scrobbletrackTimemysecret'));
  });

  it('enforces Last.fm / ListenBrainz scrobble duration thresholds', () => {
    expect(shouldScrobbleAt(20, 180)).toBe(false);
    expect(shouldScrobbleAt(89, 180)).toBe(false);
    expect(shouldScrobbleAt(90, 180)).toBe(true);
    expect(shouldScrobbleAt(240, 600)).toBe(true);
    expect(shouldScrobbleAt(30, null)).toBe(true);
  });
});
