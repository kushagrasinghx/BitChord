import { describe, expect, it } from 'vitest';
import type { Track } from '@/data/music/types';
import type { PlayEvent } from '@/playback/listeningStats';
import { buildDailyMixes, getTimeBucket, interleaveBlendTracks } from './dailyMixes';

const track = (id: string, title = `Song ${id}`): Track => ({
  videoId: id,
  title,
  artists: [{ name: 'Artist', id: null }],
  album: null,
  durationSec: 180,
  durationText: '3:00',
  thumbnail: null,
  explicit: false,
});

describe('dailyMixes', () => {
  it('classifies hours into morning, afternoon, evening, and night buckets', () => {
    expect(getTimeBucket(8)).toBe('morning');
    expect(getTimeBucket(14)).toBe('afternoon');
    expect(getTimeBucket(19)).toBe('evening');
    expect(getTimeBucket(23)).toBe('night');
    expect(getTimeBucket(2)).toBe('night');
  });

  it('builds time-of-day, on-repeat, and discovery mixes', () => {
    const events: PlayEvent[] = [
      { videoId: 'm1', title: 'Morning Song', artist: 'A', album: null, artworkUrl: null, listenedSec: 300, startedAt: 1, hour: 8 },
      { videoId: 'n1', title: 'Night Song', artist: 'B', album: null, artworkUrl: null, listenedSec: 600, startedAt: 2, hour: 23 },
    ];
    const fallback = [track('f1'), track('f2'), track('f3')];
    const morningDate = new Date(2026, 11, 11, 9, 0, 0);

    const mixes = buildDailyMixes(events, fallback, morningDate);
    expect(mixes).toHaveLength(3);
    expect(mixes[0]?.title).toBe('Morning Focus Mix');
    expect(mixes[0]?.tracks[0]?.videoId).toBe('m1');
    expect(mixes[1]?.title).toBe('On Repeat');
    expect(mixes[1]?.tracks[0]?.videoId).toBe('n1');
  });

  it('interleaves and deduplicates friend blend tracks 1-for-1', () => {
    const own = [track('a1'), track('shared'), track('a2')];
    const friend = [track('b1'), track('shared'), track('b2')];
    const blended = interleaveBlendTracks(own, friend);
    expect(blended.map((t) => t.videoId)).toEqual(['a1', 'b1', 'shared', 'a2', 'b2']);
  });
});
