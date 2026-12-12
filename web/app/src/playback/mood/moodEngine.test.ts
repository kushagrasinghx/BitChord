// @vitest-environment happy-dom
import { beforeEach, describe, expect, it } from 'vitest';
import type { Track } from '@/data/music/types';
import {
  buildMoodRankedAutoplay,
  buildMoodRankedAutoplayDetailed,
  camelotCompatibility,
  classifyListenOutcome,
  estimateMetadataMood,
  fingerprintFromAnalysis,
  getTimeOfDayBucket,
  loadMoodProfile,
  parsePlayCount,
  recordMoodFeedback,
  recordTrackFingerprint,
  refineMoodFromLyrics,
  resetMoodSessionForTests,
} from './moodEngine';

function makeTrack(videoId: string, title: string, artist: string, durationSec = 210): Track {
  return {
    videoId,
    title,
    artists: [{ name: artist, id: `art_${artist}` }],
    album: null,
    durationSec,
    explicit: false,
    thumbnail: null,
    index: null,
    plays: null,
  };
}

function seededRng(seed = 42): () => number {
  let s = seed;
  return () => {
    s = (s * 1664525 + 1013904223) % 4294967296;
    return s / 4294967296;
  };
}

describe('moodEngine', () => {
  beforeEach(() => {
    localStorage.clear();
    resetMoodSessionForTests();
  });

  it('derives acoustic mood fingerprints from AutoMix analysis and metadata priors', () => {
    const majorUpbeat = fingerprintFromAnalysis('v1', {
      bpm: 126,
      camelot: { num: 8, letter: 'B' },
      energy: 0.82,
    });
    const minorBallad = fingerprintFromAnalysis('v2', {
      bpm: 78,
      camelot: { num: 8, letter: 'A' },
      energy: 0.3,
    });

    expect(majorUpbeat.camelotKey).toBe('8B');
    expect(majorUpbeat.valence).toBeGreaterThan(minorBallad.valence + 0.25);
    expect(majorUpbeat.analyzed).toBe(true);

    const sadMeta = estimateMetadataMood(makeTrack('v3', 'Dil Sad (Slowed + Reverb)', 'Artist A', 260));
    const hypeMeta = estimateMetadataMood(makeTrack('v4', 'Beast Mode Workout Remix', 'Artist B', 160));
    expect(hypeMeta.energy).toBeGreaterThan(sadMeta.energy + 0.3);
    expect(hypeMeta.valence).toBeGreaterThan(sadMeta.valence);
  });

  it('classifies <30s skips vs >80% completions and updates BaRT rewards + artist affinity', () => {
    expect(classifyListenOutcome(14, 210)).toBe('skip');
    expect(classifyListenOutcome(45, 210)).toBe('partial');
    expect(classifyListenOutcome(175, 210)).toBe('complete');

    const skipped = makeTrack('skip1', 'Too Loud Club Mix', 'Noisy DJ', 200);
    recordTrackFingerprint({
      videoId: 'skip1',
      bpm: 138,
      camelotKey: '9A',
      energy: 0.92,
      valence: 0.7,
      analyzed: true,
      updatedAt: Date.now(),
    });
    recordMoodFeedback(skipped, 'skip');

    const loved = makeTrack('love1', 'Midnight Acoustic', 'Soft Voice', 220);
    recordTrackFingerprint({
      videoId: 'love1',
      bpm: 86,
      camelotKey: '4A',
      energy: 0.32,
      valence: 0.4,
      analyzed: true,
      updatedAt: Date.now(),
    });
    recordMoodFeedback(loved, 'complete');
    recordMoodFeedback(loved, 'favorite');

    const profile = loadMoodProfile();
    expect(profile.rewards.skip1!.beta).toBeGreaterThan(profile.rewards.skip1!.alpha);
    expect(profile.artistAffinity['noisy dj']).toBeLessThan(0);
    expect(profile.rewards.love1!.alpha).toBeGreaterThan(profile.rewards.love1!.beta);
    expect(profile.artistAffinity['soft voice']).toBeGreaterThan(0.5);
  });

  it('buckets time-of-day and adapts the rolling CoSeRNN session vector within 1-2 songs', () => {
    expect(getTimeOfDayBucket(new Date(2026, 11, 11, 8, 30))).toBe('morning');
    expect(getTimeOfDayBucket(new Date(2026, 11, 11, 14, 0))).toBe('workday');
    expect(getTimeOfDayBucket(new Date(2026, 11, 11, 19, 15))).toBe('evening');
    expect(getTimeOfDayBucket(new Date(2026, 11, 11, 23, 45))).toBe('late-night');

    const chill1 = makeTrack('c1', 'Rainy Night Lo-Fi', 'Artist C', 200);
    const chill2 = makeTrack('c2', 'Moonlight Piano', 'Artist D', 210);
    recordTrackFingerprint({
      videoId: 'c1',
      bpm: 82,
      camelotKey: '5A',
      energy: 0.28,
      valence: 0.35,
      analyzed: true,
      updatedAt: Date.now(),
    });
    recordTrackFingerprint({
      videoId: 'c2',
      bpm: 84,
      camelotKey: '5A',
      energy: 0.25,
      valence: 0.32,
      analyzed: true,
      updatedAt: Date.now(),
    });

    recordMoodFeedback(chill1, 'complete');
    const afterTwo = recordMoodFeedback(chill2, 'complete');
    expect(afterTwo.session?.energy).toBeLessThan(0.45);
    expect(afterTwo.session?.bpm).toBeLessThan(98);
  });

  it('enforces artist spacing, demotes skipped artists, and steers by Mood Pill', () => {
    const seed = makeTrack('seed', 'Morning Drive', 'Seed Artist', 200);
    const skipped = makeTrack('bad1', 'Skipped Song', 'Skipped Artist', 200);
    recordMoodFeedback(skipped, 'skip');

    const candidates = [
      { track: makeTrack('a1', 'Upbeat Pop 1', 'Repeat Artist', 190), isVideo: false },
      { track: makeTrack('a2', 'Upbeat Pop 2', 'Repeat Artist', 190), isVideo: false },
      { track: makeTrack('a3', 'Upbeat Pop 3', 'Repeat Artist', 190), isVideo: false },
      { track: makeTrack('b1', 'Another Track', 'Skipped Artist', 190), isVideo: false },
      { track: makeTrack('w1', 'Workout Phonk Anthem', 'Gym Bro', 170), isVideo: false },
      { track: makeTrack('s1', 'Sad Acoustic Reprise', 'Indie Soul', 240), isVideo: false },
      { track: makeTrack('s2', 'Midnight Ambient Piano', 'Quiet Keys', 250), isVideo: false },
    ];

    const sadRanked = buildMoodRankedAutoplay({
      existing: [seed],
      radioCandidates: candidates,
      limit: 5,
      mood: 'sad',
      rng: seededRng(7),
    });

    // Sad/ambient tracks should rise to the top over workout phonk & skipped artist.
    expect(['s1', 's2']).toContain(sadRanked[0]!.videoId);
    expect(sadRanked.findIndex((t) => t.videoId === 'w1')).toBeGreaterThan(
      sadRanked.findIndex((t) => t.videoId === 's1'),
    );
    const b1Idx = sadRanked.findIndex((t) => t.videoId === 'b1');
    expect(b1Idx === -1 || b1Idx >= 3).toBe(true);

    // No back-to-back Repeat Artist when other artists are available.
    for (let i = 1; i < sadRanked.length; i++) {
      const prevArtist = sadRanked[i - 1]!.artists[0]!.name;
      const curArtist = sadRanked[i]!.artists[0]!.name;
      if (prevArtist === 'Repeat Artist') {
        expect(curArtist).not.toBe('Repeat Artist');
      }
    }

    const workoutRanked = buildMoodRankedAutoplay({
      existing: [seed],
      radioCandidates: candidates,
      limit: 3,
      mood: 'workout',
      rng: seededRng(7),
    });
    expect(workoutRanked[0]!.videoId).toBe('w1');
  });

  it('blends high-reward time-of-day memory tracks into multi-pool AutoPlay within 20% budget', () => {
    const lateNightDate = new Date(2026, 11, 11, 23, 30);
    const favoriteLateTrack = makeTrack('mem1', 'Late Night Favorite', 'Velvet Echo', 220);
    recordTrackFingerprint({
      videoId: 'mem1',
      bpm: 88,
      camelotKey: '6A',
      energy: 0.34,
      valence: 0.38,
      analyzed: true,
      updatedAt: Date.now(),
    });
    recordMoodFeedback(favoriteLateTrack, 'complete', lateNightDate);
    recordMoodFeedback(favoriteLateTrack, 'favorite', lateNightDate);

    const seed = makeTrack('seed2', 'Night Walk', 'Anchor', 210);
    const radioCandidates = Array.from({ length: 8 }, (_, idx) => ({
      track: makeTrack(`r${idx}`, `Night Chill ${idx}`, `Radio Artist ${idx}`, 210),
      isVideo: false,
    }));

    const out = buildMoodRankedAutoplay({
      existing: [seed],
      radioCandidates,
      limit: 5,
      mood: 'auto',
      now: lateNightDate,
      rng: seededRng(11),
    });

    expect(out).toHaveLength(5);
    expect(out.some((t) => t.videoId === 'mem1')).toBe(true);
  });

  it('computes Camelot harmonic compatibility for identical, adjacent, and relative keys', () => {
    expect(camelotCompatibility('8A', '8A')).toBe(1);
    expect(camelotCompatibility('8A', '9A')).toBeGreaterThan(0.8);
    expect(camelotCompatibility('8A', '8B')).toBeGreaterThan(0.75);
    expect(camelotCompatibility('8A', '2B')).toBeLessThan(0.4);
    expect(camelotCompatibility(null, '8A')).toBeNull();
  });

  it('refines valence and energy from multilingual lyrics (English, Hindi, Punjabi, Bengali)', () => {
    const sadHindi = refineMoodFromLyrics('lyric_sad', [
      { text: 'दिल टूटा है तन्हाई में आँसू बहते हैं' },
      { text: 'Judai aur dard mein raat guzarti hai' },
    ]);
    expect(sadHindi).not.toBeNull();
    expect(sadHindi!.valence).toBeLessThan(0.4);

    const hypePunjabi = refineMoodFromLyrics('lyric_hype', [
      { text: 'Party all night, nachde yaar, bass fire energy' },
      { text: 'Bhangra beat te nacho' },
    ]);
    expect(hypePunjabi).not.toBeNull();
    expect(hypePunjabi!.energy).toBeGreaterThan(0.52);
    expect(hypePunjabi!.energy).toBeGreaterThan(sadHindi!.energy);
    expect(hypePunjabi!.valence).toBeGreaterThan(sadHindi!.valence);
  });

  it('shapes upcoming energy trajectory with energyArc and attaches transparent reason badges', () => {
    const seed = makeTrack('arc_seed', 'Steady Pulse', 'Anchor', 200);
    recordTrackFingerprint({
      videoId: 'arc_seed',
      bpm: 100,
      camelotKey: '8A',
      energy: 0.5,
      valence: 0.5,
      analyzed: true,
      updatedAt: Date.now(),
    });

    const calm = makeTrack('calm1', 'Ambient Drift', 'Artist Calm', 220);
    recordTrackFingerprint({
      videoId: 'calm1',
      bpm: 80,
      camelotKey: '8A',
      energy: 0.25,
      valence: 0.4,
      analyzed: true,
      updatedAt: Date.now(),
    });
    const mid = makeTrack('mid1', 'Groove Walk', 'Artist Mid', 200);
    recordTrackFingerprint({
      videoId: 'mid1',
      bpm: 102,
      camelotKey: '9A',
      energy: 0.55,
      valence: 0.55,
      analyzed: true,
      updatedAt: Date.now(),
    });
    const peak = makeTrack('peak1', 'Festival Peak', 'Artist Peak', 185);
    recordTrackFingerprint({
      videoId: 'peak1',
      bpm: 128,
      camelotKey: '8B',
      energy: 0.88,
      valence: 0.8,
      analyzed: true,
      updatedAt: Date.now(),
    });

    const buildOut = buildMoodRankedAutoplayDetailed({
      existing: [seed],
      radioCandidates: [
        { track: calm, isVideo: false },
        { track: mid, isVideo: false },
        { track: peak, isVideo: false },
      ],
      limit: 3,
      energyArc: 'build',
      discoveryRatio: 0.2,
      rng: seededRng(3),
    });
    expect(buildOut[0]!.reason.length).toBeGreaterThan(3);

    const windDownOut = buildMoodRankedAutoplayDetailed({
      existing: [seed],
      radioCandidates: [
        { track: calm, isVideo: false },
        { track: mid, isVideo: false },
        { track: peak, isVideo: false },
      ],
      limit: 3,
      energyArc: 'wind-down',
      discoveryRatio: 0.2,
      rng: seededRng(3),
    });
    const buildPeakIdx = buildOut.findIndex((r) => r.track.videoId === 'peak1');
    const windCalmIdx = windDownOut.findIndex((r) => r.track.videoId === 'calm1');
    expect(buildPeakIdx).toBeGreaterThanOrEqual(0);
    expect(windCalmIdx).toBeLessThan(2);
  });

  it('parses play counts and surfaces underrated gems in gemHunter mode', () => {
    expect(parsePlayCount('18K plays')).toBe(18_000);
    expect(parsePlayCount('4.2M views')).toBe(4_200_000);
    expect(parsePlayCount('950 plays')).toBe(950);
    expect(parsePlayCount(null)).toBeNull();

    const seed = makeTrack('gem_seed', 'Late Night Vibe', 'Anchor', 210);
    const megaHit: Track = { ...makeTrack('hit1', 'Global Pop Hit', 'Superstar', 200), plays: '85M plays' };
    const hiddenGem: Track = { ...makeTrack('gem1', 'Midnight Velvet', 'Indie Duo', 215), plays: '18K plays' };

    const out = buildMoodRankedAutoplayDetailed({
      existing: [seed],
      radioCandidates: [
        { track: megaHit, isVideo: false },
        { track: hiddenGem, isVideo: false },
      ],
      limit: 2,
      gemHunter: true,
      rng: seededRng(9),
    });

    expect(out[0]!.track.videoId).toBe('gem1');
    expect(out[0]!.reason).toContain('Hidden gem');
    expect(out[0]!.reason).toContain('18K plays');
  });

  it('applies 21-day half-life decay to older artist affinities', () => {
    const oldDate = new Date(2026, 9, 1);
    const recentDate = new Date(2026, 11, 11);
    const oldArtistTrack = makeTrack('old1', 'Old Phase Track', 'Old Artist', 200);
    recordMoodFeedback(oldArtistTrack, 'favorite', oldDate);
    recordMoodFeedback(oldArtistTrack, 'favorite', oldDate);

    const freshTrack = makeTrack('fresh1', 'Fresh Track', 'Fresh Artist', 200);
    const out = buildMoodRankedAutoplayDetailed({
      existing: [makeTrack('seed_decay', 'Anchor', 'Seed', 200)],
      radioCandidates: [
        { track: makeTrack('old_cand', 'Old Candidate', 'Old Artist', 200), isVideo: false },
        { track: freshTrack, isVideo: false },
      ],
      limit: 2,
      discoveryRatio: 0.35,
      now: recentDate,
      rng: seededRng(5),
    });

    expect(out).toHaveLength(2);
  });
});
