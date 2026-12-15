// @vitest-environment happy-dom
import { beforeEach, describe, expect, it } from 'vitest';
import type { SpotifyTrack } from '@bitchord/shared/bridge';
import type { Track } from '@/data/music/types';
import { forgetPick, pickMatch, pickOf, reviewRows, rowOf, rememberPick } from './spotifyMatch';

const spotify = (title: string, artist: string, durationMs = 200_000): SpotifyTrack =>
  ({ id: `sp-${title}`, title, artist, album: null, durationMs, imageUrl: null }) as SpotifyTrack;

const song = (title: string, artist: string, durationSec = 200, videoId = `yt-${title}-${artist}`): Track => ({
  videoId,
  title,
  artists: [{ name: artist, id: null }],
  album: null,
  durationSec,
  explicit: false,
  thumbnail: null,
  index: null,
  plays: null,
});

const target = (t: SpotifyTrack) => ({ title: t.title, artist: t.artist, durationSec: Math.round(t.durationMs / 1000), album: t.album });

beforeEach(() => localStorage.clear());

describe('pickMatch', () => {
  it('is confident when the matcher accepts a row, and picks that row over the first', () => {
    const wanted = spotify('Boston', 'Stella Lefty', 170_000);
    const cover = song('Boston (Acoustic)', 'Someone Else', 150);
    const right = song('Boston', 'Stella Lefty', 170);
    expect(pickMatch([cover, right], target(wanted))).toEqual({ kind: 'confident', track: right });
  });

  it('is a guess when the matcher accepts nothing: the first row, labelled as such', () => {
    const wanted = spotify('Burn This Shit Down', 'Travis Scott', 240_000);
    const other = song('Saint-Tropez', 'Post Malone', 150);
    expect(pickMatch([other, song('Another', 'Band', 100)], target(wanted))).toEqual({ kind: 'guessed', track: other });
  });

  it('is missing when the search returned nothing', () => {
    expect(pickMatch([], target(spotify('Anything', 'Anyone')))).toEqual({ kind: 'missing' });
  });
});

describe('rowOf', () => {
  const wanted = spotify('Boston', 'Stella Lefty');

  it('shows a confident match as the song itself, playable and unmarked', () => {
    const right = song('Boston', 'Stella Lefty');
    const row = rowOf(wanted, { kind: 'confident', track: right });
    expect(row.videoId).toBe(right.videoId);
    expect(row.guess).toBeUndefined();
    expect(row.unavailable).toBeUndefined();
  });

  it('marks a guess, keeps it playable, and borrows Spotify artwork when the song has none', () => {
    const other = song('Rylee Is Calling', 'Someone');
    const row = rowOf({ ...wanted, imageUrl: 'https://i.scdn.co/x' } as SpotifyTrack, { kind: 'guessed', track: other });
    expect(row.guess).toBe(true);
    expect(row.unavailable).toBeUndefined();
    expect(row.thumbnail).toBe('https://i.scdn.co/x');
  });

  it('shows a missing match as the Spotify row, not found', () => {
    const row = rowOf(wanted, { kind: 'missing' });
    expect(row.unavailable).toBe('missing');
    expect(row.title).toBe('Boston');
  });

  it('shows a left-out track as the Spotify row, left out', () => {
    expect(rowOf(wanted, { kind: 'left-out' }).unavailable).toBe('left-out');
  });
});

describe('remembered picks', () => {
  const wanted = spotify('Boston', 'Stella Lefty');

  it('has none until the user chooses', () => {
    expect(pickOf(wanted.id)).toBeNull();
  });

  it('turns a chosen song into a confident match, across reloads of the store', () => {
    const right = song('Boston', 'Stella Lefty');
    rememberPick(wanted.id, { kind: 'confident', track: right });
    expect(pickOf(wanted.id)).toEqual({ kind: 'confident', track: right });
  });

  it('remembers leaving a track out', () => {
    rememberPick(wanted.id, { kind: 'left-out' });
    expect(pickOf(wanted.id)).toEqual({ kind: 'left-out' });
  });

  it('forgets a pick', () => {
    rememberPick(wanted.id, { kind: 'left-out' });
    forgetPick(wanted.id);
    expect(pickOf(wanted.id)).toBeNull();
  });

  it('ignores a store it cannot read', () => {
    localStorage.setItem('bitchord:spotify-picks', '{not json');
    expect(pickOf(wanted.id)).toBeNull();
  });
});

describe('reviewRows', () => {
  it('lists guesses, then songs not found, in playlist order, and skips the rest', () => {
    const rows = [
      song('A', 'x'),
      { ...song('B', 'x'), guess: true },
      { ...song('C', 'x'), unavailable: 'missing' as const },
      { ...song('D', 'x'), unavailable: 'matching' as const },
      { ...song('E', 'x'), unavailable: 'left-out' as const },
      { ...song('F', 'x'), guess: true },
    ];
    expect(reviewRows(rows)).toEqual([1, 5, 2]);
  });
});
