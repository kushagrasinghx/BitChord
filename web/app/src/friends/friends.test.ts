// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest';
import { mergeFriendLists, normaliseFriendCode } from './friendsStore';
import { computeTasteMatch } from './tasteMatch';
import type { FriendProfile } from './types';

function makeFriend(overrides: Partial<FriendProfile> = {}): FriendProfile {
  return {
    userId: 'BC-AAAA-BBBB',
    friendCode: 'BC-AAAA-BBBB',
    displayName: 'Alex',
    avatarUrl: null,
    nowPlaying: null,
    isPlaying: false,
    partyCode: null,
    updatedAtMs: 1000,
    lastSeenMs: 1000,
    source: 'bitchord',
    ...overrides,
  };
}

describe('Friends Listening & Profiles', () => {
  it('normalises valid friend codes and rejects malformed ones', () => {
    expect(normaliseFriendCode('bc-abcd-ef23')).toBe('BC-ABCD-EF23');
    expect(normaliseFriendCode('  abcdef23 ')).toBe('BC-ABCD-EF23');
    expect(normaliseFriendCode('BC ABCD EF23')).toBe('BC-ABCD-EF23');
    expect(normaliseFriendCode('short')).toBe('');
    expect(normaliseFriendCode('BC-1234-567!')).toBe('');
  });

  it('computes higher taste match when artists and mood align', () => {
    const high = computeTasteMatch(
      { topArtists: ['Arijit Singh', 'Pritam', 'Coldplay'], moodTag: 'Late Night' },
      makeFriend({
        topArtists: ['Arijit Singh', 'Pritam', 'KK'],
        moodTag: 'Late Night',
      }),
    );
    const low = computeTasteMatch(
      { topArtists: ['Arijit Singh', 'Pritam', 'Coldplay'], moodTag: 'Late Night' },
      makeFriend({
        topArtists: ['Metallica', 'Slipknot'],
        moodTag: 'Workout',
      }),
    );

    expect(high.sharedArtists).toEqual(['Arijit Singh', 'Pritam']);
    expect(high.moodMatch).toBe(true);
    expect(high.score).toBeGreaterThan(low.score);
    expect(high.score).toBeGreaterThanOrEqual(64);
  });

  it('merges BitChord and Spotify friends, deduplicating by display name and sorting live first', () => {
    const bcLive = makeFriend({
      userId: 'BC-1111-2222',
      friendCode: 'BC-1111-2222',
      displayName: 'Riya',
      isPlaying: true,
      nowPlaying: { videoId: 'v1', title: 'Song A', artist: 'Artist A' },
      updatedAtMs: 2000,
    });
    const bcOffline = makeFriend({
      userId: 'BC-3333-4444',
      friendCode: 'BC-3333-4444',
      displayName: 'Kabir',
      isPlaying: false,
      updatedAtMs: 5000,
    });
    const spDuplicate = makeFriend({
      userId: 'spotify:riya',
      friendCode: 'SP-RIYA',
      displayName: 'riya',
      isPlaying: true,
      nowPlaying: { videoId: 'spotify:s1', title: 'Other', artist: 'Other' },
      updatedAtMs: 9000,
      source: 'spotify',
    });
    const spLive = makeFriend({
      userId: 'spotify:dev',
      friendCode: 'SP-DEV',
      displayName: 'Dev',
      isPlaying: true,
      nowPlaying: { videoId: 'spotify:s2', title: 'Song B', artist: 'Artist B' },
      updatedAtMs: 3000,
      source: 'spotify',
    });

    const merged = mergeFriendLists([bcOffline, bcLive], [spDuplicate, spLive]);
    expect(merged.map((f) => f.displayName)).toEqual(['Dev', 'Riya', 'Kabir']);
    expect(merged.find((f) => f.displayName === 'Riya')?.source).toBe('bitchord');
  });
});
