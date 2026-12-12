import { beforeEach, describe, expect, it } from 'vitest';
import { clearListeningStats, computeStatsSummary, recordPlayEvent, useListeningStats } from './listeningStats';

describe('listeningStats', () => {
  beforeEach(async () => {
    await clearListeningStats();
  });

  it('ignores accidental skips shorter than 10 seconds', async () => {
    await recordPlayEvent({
      videoId: 'v1',
      title: 'Quick Skip',
      artist: 'Artist A',
      album: null,
      artworkUrl: null,
      listenedSec: 4,
      startedAt: Date.now(),
      hour: 14,
    });
    expect(useListeningStats.getState().events).toHaveLength(0);
  });

  it('aggregates top artists, tracks, time windows, and peak hour', async () => {
    const now = Date.UTC(2026, 11, 11, 12, 0, 0);
    const dayMs = 24 * 60 * 60 * 1000;

    await recordPlayEvent({
      videoId: 'v1',
      title: 'Midnight Song',
      artist: 'Artist One, Artist Two',
      album: 'Album X',
      artworkUrl: null,
      listenedSec: 240,
      startedAt: now - 2 * dayMs,
      hour: 23,
    });
    await recordPlayEvent({
      videoId: 'v1',
      title: 'Midnight Song',
      artist: 'Artist One, Artist Two',
      album: 'Album X',
      artworkUrl: null,
      listenedSec: 180,
      startedAt: now - 1 * dayMs,
      hour: 23,
    });
    await recordPlayEvent({
      videoId: 'v2',
      title: 'Old Classic',
      artist: 'Artist Three',
      album: null,
      artworkUrl: null,
      listenedSec: 300,
      startedAt: now - 20 * dayMs,
      hour: 9,
    });

    const events = useListeningStats.getState().events;
    const week = computeStatsSummary(events, '7d', now);
    expect(week.totalPlays).toBe(2);
    expect(week.totalMinutes).toBe(7);
    expect(week.uniqueTracks).toBe(1);
    expect(week.uniqueArtists).toBe(2);
    expect(week.peakHour).toBe(23);
    expect(week.timePersona).toBe('Night Owl');
    expect(week.topTracks[0]?.title).toBe('Midnight Song');

    const month = computeStatsSummary(events, '30d', now);
    expect(month.totalPlays).toBe(3);
    expect(month.totalMinutes).toBe(12);
    expect(month.topArtists[0]?.name).toBe('Artist One');
  });
});
