import { describe, expect, it } from 'vitest';
import {
  albumIdOf,
  connectionSpeedTier,
  matches,
  motionUrls,
  normalizeForMatch,
  ranked,
  rankedLevelIndices,
  resolveMotionLevelPlan,
  resolveMotionPlacement,
  splitArtists,
} from './motion';

const song = (name: string, artistName: string, albumName: string, url = '') => ({ attributes: { name, artistName, albumName, url } });

describe('Apple motion artwork matching', () => {
  it('folds accents, case and punctuation, and keeps only a-z0-9 as the phone does', () => {
    expect(normalizeForMatch('Beyoncé - CRAZY IN LOVE (feat. JAY-Z)')).toBe('beyonce crazy in love feat jay z');
  });

  it('splits credit lines on every separator the services use', () => {
    expect(splitArtists('Anuv Jain, AP Dhillon')).toEqual(['anuv jain', 'ap dhillon']);
    expect(splitArtists('Calvin Harris feat. Rihanna')).toEqual(['calvin harris', 'rihanna']);
    expect(splitArtists('A x B & C')).toEqual(['a', 'b', 'c']);
  });

  it('ranks the exact hit first and drops another artist and compilations', () => {
    const hits = [
      song('Lavender Haze', 'Taylor Swift', 'Midnights'),
      song('Anti-Hero', 'Taylor Swift', 'Midnights'),
      song('Anti-Hero', 'Somebody Else', 'Midnights'),
      song('Anti-Hero', 'Taylor Swift', "Today's Hits"),
    ];
    const out = ranked(hits, 'Anti-Hero', 'Taylor Swift', 'Midnights');
    expect(out[0]).toBe(hits[1]);
    expect(out).not.toContain(hits[2]);
    expect(out).not.toContain(hits[3]);
    // Another song on the right album clears the bar, as on the phone; the re-check is what turns it away.
    expect(matches({ title: 'Lavender Haze', artist: 'Taylor Swift', album: 'Midnights' }, 'Anti-Hero', 'Taylor Swift', 'Midnights')).toBe(false);
  });

  it('prefers the plain album over a deluxe edition on an album search', () => {
    const plain = { attributes: { name: 'Midnights', artistName: 'Taylor Swift' } };
    const deluxe = { attributes: { name: 'Midnights (The Til Dawn Edition)', artistName: 'Taylor Swift' } };
    expect(ranked([deluxe, plain], 'Midnights', 'Taylor Swift', 'Midnights', true)[0]).toBe(plain);
  });

  it('takes the square rendition first, the next one as the retry', () => {
    expect(
      motionUrls({ motionDetailTall: { video: 'tall.m3u8' }, motionDetailSquare: { video: 'square.m3u8' } }),
    ).toEqual({ url: 'square.m3u8', fallbackUrl: 'tall.m3u8' });
    expect(motionUrls({})).toBeNull();
  });

  it('finds the album id in a relationship or at the end of the web URL', () => {
    expect(albumIdOf({ relationships: { albums: { data: [{ id: '1649434004' }] } } })).toBe('1649434004');
    expect(albumIdOf(song('x', 'y', 'z', 'https://music.apple.com/us/album/midnights/1649434004?i=1649434012'))).toBe('1649434004');
    expect(albumIdOf({ relationships: { albums: { data: [{ id: 'pl.123' }] } } })).toBeNull();
  });

  it('re-checks an answer: the album only counts when both sides know it', () => {
    const found = { title: 'Afsos', artist: 'Anuv Jain, AP Dhillon', album: 'Afsos - Single' };
    expect(matches(found, 'Afsos', 'Anuv Jain, AP Dhillon', null)).toBe(true);
    expect(matches(found, 'Afsos', 'Anuv Jain', 'Something Else')).toBe(false);
    expect(matches({ title: 'Afsos', artist: 'Anuv Jain, AP Dhillon', album: 'Afsos - Single' }, 'Husn', 'Anuv Jain', null)).toBe(false);
  });
});

describe('Motion artwork quality selection', () => {
  const levels = [
    { width: 720, height: 720, bitrate: 1_200_000 },
    { width: 480, height: 480, bitrate: 500_000 },
    { width: 1080, height: 1080, bitrate: 4_500_000 },
  ];

  it('classifies connection speed tiers accurately', () => {
    expect(connectionSpeedTier(undefined)).toBe('high');
    expect(connectionSpeedTier({ saveData: true, effectiveType: '4g', downlink: 10 })).toBe('low');
    expect(connectionSpeedTier({ effectiveType: '2g', downlink: 0.3 })).toBe('low');
    expect(connectionSpeedTier({ effectiveType: '4g', downlink: 3 })).toBe('medium');
    expect(connectionSpeedTier({ effectiveType: '4g', downlink: 10 })).toBe('high');
  });

  it('ranks HLS levels ascending by resolution then bitrate', () => {
    expect(rankedLevelIndices(levels)).toEqual([1, 0, 2]);
  });

  it('selects highest quality on fast Auto and High, and lowest on Low or slow Auto', () => {
    expect(resolveMotionLevelPlan(levels, 'auto', 'high')).toEqual({
      startLevel: 2,
      lockedLevel: -1,
      autoLevelCapping: -1,
      ordered: [1, 0, 2],
    });
    expect(resolveMotionLevelPlan(levels, 'auto', 'low')).toEqual({
      startLevel: 1,
      lockedLevel: 1,
      autoLevelCapping: 1,
      ordered: [1, 0, 2],
    });
    expect(resolveMotionLevelPlan(levels, 'high', 'low')).toEqual({
      startLevel: 2,
      lockedLevel: 2,
      autoLevelCapping: -1,
      ordered: [1, 0, 2],
    });
    expect(resolveMotionLevelPlan(levels, 'low', 'high')).toEqual({
      startLevel: 1,
      lockedLevel: 1,
      autoLevelCapping: 1,
      ordered: [1, 0, 2],
    });
  });

  it('preserves aspect ratio and picks focal positioning by layout and clip dimensions', () => {
    // 1:1 square clip on wide apple-hero keeps its square centered box unstretched.
    expect(
      resolveMotionPlacement({
        videoWidth: 1080,
        videoHeight: 1080,
        containerWidth: 1200,
        containerHeight: 600,
        layout: 'apple-hero',
      }),
    ).toEqual({
      naturalAspect: 1,
      objectFit: 'contain',
      objectPosition: '50% 20%',
      preserveCenteredBox: true,
    });

    // 16:9 wide clip matching container aspect avoids unnecessary cropping.
    expect(
      resolveMotionPlacement({
        videoWidth: 1920,
        videoHeight: 1080,
        containerWidth: 1280,
        containerHeight: 720,
        layout: 'apple-hero',
      }),
    ).toEqual({
      naturalAspect: 16 / 9,
      objectFit: 'contain',
      objectPosition: '50% 50%',
      preserveCenteredBox: false,
    });

    // Wide clip inside an ultrawide hero uses upper focal framing instead of blind center.
    expect(
      resolveMotionPlacement({
        videoWidth: 1920,
        videoHeight: 1080,
        containerWidth: 1660,
        containerHeight: 704,
        layout: 'apple-hero',
      }),
    ).toEqual({
      naturalAspect: 16 / 9,
      objectFit: 'cover',
      objectPosition: '50% 22%',
      preserveCenteredBox: false,
    });

    // 3:4 portrait clip inside a 1:1 album cover anchors higher than 50% center.
    expect(
      resolveMotionPlacement({
        videoWidth: 720,
        videoHeight: 960,
        containerWidth: 270,
        containerHeight: 270,
        layout: 'cover',
      }),
    ).toEqual({
      naturalAspect: 0.75,
      objectFit: 'cover',
      objectPosition: '50% 24%',
      preserveCenteredBox: false,
    });
  });
});
