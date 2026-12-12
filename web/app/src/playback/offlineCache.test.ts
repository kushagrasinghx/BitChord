import { describe, expect, it } from 'vitest';
import { selectTracksToEvict, type OfflineTrackMeta } from './offlineCache';

function makeTrack(videoId: string, sizeBytes: number, cachedAt: number): OfflineTrackMeta {
  return {
    videoId,
    title: videoId,
    artist: 'Artist',
    album: null,
    durationSec: 180,
    artworkUrl: null,
    mime: 'audio/mp4',
    sizeBytes,
    cachedAt,
  };
}

describe('offlineCache LRU eviction', () => {
  it('returns empty list when limit is unlimited (0)', () => {
    const tracks = [makeTrack('a', 500, 1), makeTrack('b', 500, 2)];
    expect(selectTracksToEvict(tracks, 0, 200)).toEqual([]);
  });

  it('evicts oldest tracks first until total fits within limit', () => {
    const tracks = [
      makeTrack('oldest', 400, 100),
      makeTrack('middle', 400, 200),
      makeTrack('newest', 400, 300),
    ];
    // Total is 1200 + 200 incoming = 1400; limit = 1000 -> need to free >= 400 -> evicts 'oldest'
    expect(selectTracksToEvict(tracks, 1000, 200)).toEqual(['oldest']);
    // Limit = 600 -> need to free >= 800 -> evicts 'oldest' and 'middle'
    expect(selectTracksToEvict(tracks, 600, 200)).toEqual(['oldest', 'middle']);
  });
});
