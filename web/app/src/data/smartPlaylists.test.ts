import { describe, expect, it } from 'vitest';
import { evaluateSmartPlaylist, type PlayStatEntry, type SmartPlaylist } from './smartPlaylists';

const stats: Record<string, PlayStatEntry> = {
  a: {
    track: { videoId: 'a', title: 'Midnight City', artists: [{ id: null, name: 'M83' }], album: null, durationSec: 243, explicit: false, index: null, plays: null, thumbnail: null },
    playCount: 12,
    lastPlayed: 1000,
  },
  b: {
    track: { videoId: 'b', title: 'Intro', artists: [{ id: null, name: 'The xx' }], album: null, durationSec: 127, explicit: false, index: null, plays: null, thumbnail: null },
    playCount: 4,
    lastPlayed: 3000,
  },
  c: {
    track: { videoId: 'c', title: 'Explicit Track', artists: [{ id: null, name: 'Artist C' }], album: null, durationSec: 190, explicit: true, index: null, plays: null, thumbnail: null },
    playCount: 25,
    lastPlayed: 2000,
  },
};

describe('evaluateSmartPlaylist', () => {
  it('filters by duration and sorts by playCount', () => {
    const pl: SmartPlaylist = {
      id: 'short',
      name: 'Short',
      match: 'all',
      rules: [{ field: 'durationSec', op: 'lt', value: '180' }],
      sortBy: 'playCount',
      limit: 10,
    };
    const res = evaluateSmartPlaylist(pl, stats);
    expect(res.map((r) => r.track.videoId)).toEqual(['b']);
  });

  it('supports match any across artist and explicit rules', () => {
    const pl: SmartPlaylist = {
      id: 'any-test',
      name: 'Any',
      match: 'any',
      rules: [
        { field: 'artist', op: 'contains', value: 'm83' },
        { field: 'explicit', op: 'equals', value: 'true' },
      ],
      sortBy: 'playCount',
      limit: 10,
    };
    const res = evaluateSmartPlaylist(pl, stats);
    expect(res.map((r) => r.track.videoId)).toEqual(['c', 'a']);
  });
});
