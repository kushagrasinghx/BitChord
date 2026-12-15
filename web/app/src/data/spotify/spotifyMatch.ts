import type { SpotifyTrack } from '@bitchord/shared/bridge';
import { best, type MatchCandidate, type MatchTarget } from '@/data/match/trackMatcher';
import type { Track } from '@/data/music/types';

/**
 * What looking for a Spotify track on YouTube Music came to
 * (SpotifyMatchOutcome on the phone). "Found something" hides two different
 * answers: a song the matcher vouched for, and the search's first hit taken
 * because the matcher accepted nothing. The second still plays, since a track
 * that plays beats one that doesn't, but it is often a cover or another song
 * of the same name, so it is labelled a guess and offered for review.
 */
export type SpotifyMatch =
  | { kind: 'confident'; track: Track }
  | { kind: 'guessed'; track: Track }
  | { kind: 'missing' }
  /** The user chose, when reviewing, to keep this track out of the import. */
  | { kind: 'left-out' };

export function candidateOf(track: Track): MatchCandidate {
  return {
    title: track.title,
    artist: track.artists.map((a) => a.name).join(', '),
    durationSec: track.durationSec,
    album: track.album?.name ?? null,
    explicit: track.explicit,
  };
}

export function targetOf(track: SpotifyTrack): MatchTarget {
  return {
    title: track.title,
    artist: track.artist,
    durationSec: track.durationMs > 0 ? Math.round(track.durationMs / 1000) : null,
    album: track.album,
  };
}

/** Which of [candidates] (search rows, in the search's order) stands for [target], and how sure that is. */
export function pickMatch(candidates: Track[], target: MatchTarget): SpotifyMatch {
  const accepted = best(
    candidates.map((track) => ({ ...candidateOf(track), track })),
    target,
  );
  if (accepted) return { kind: 'confident', track: accepted.track };
  const first = candidates[0];
  return first ? { kind: 'guessed', track: first } : { kind: 'missing' };
}

/** A Spotify row as a list row, before its YouTube Music version is known. */
export function pendingTrack(track: SpotifyTrack, unavailable: NonNullable<Track['unavailable']> = 'matching'): Track {
  return {
    videoId: `spotify:${track.id}`,
    title: track.title,
    artists: track.artist ? track.artist.split(', ').map((name) => ({ name, id: null })) : [],
    album: track.album ? { name: track.album, id: null } : null,
    durationSec: track.durationMs > 0 ? Math.round(track.durationMs / 1000) : null,
    explicit: false,
    thumbnail: track.imageUrl,
    index: null,
    plays: null,
    unavailable,
  };
}

/** The list row for [track] once its match is known. */
export function rowOf(track: SpotifyTrack, match: SpotifyMatch): Track {
  switch (match.kind) {
    case 'missing':
    case 'left-out':
      return pendingTrack(track, match.kind);
    case 'confident':
    case 'guessed': {
      const row: Track = { ...match.track, thumbnail: match.track.thumbnail ?? track.imageUrl };
      if (match.kind === 'guessed') row.guess = true;
      return row;
    }
  }
}

/**
 * Indexes of the rows worth a second look, in the order the review shows
 * them: guesses first (they play, and may be the wrong song), then the
 * tracks that found nothing, each group in playlist order.
 */
export function reviewRows(rows: readonly Track[]): number[] {
  const guesses: number[] = [];
  const missing: number[] = [];
  rows.forEach((row, i) => {
    if (row.guess && !row.unavailable) guesses.push(i);
    else if (row.unavailable === 'missing') missing.push(i);
  });
  return [...guesses, ...missing];
}

// ---- The user's own picks (SpotifyMatchOverrides on the phone) -----------------------

const PICKS_KEY = 'bitchord:spotify-picks';
/** Old picks go first once the store holds this many, so it can't grow without end. */
const MAX_PICKS = 2000;

export type UserPick = Extract<SpotifyMatch, { kind: 'confident' } | { kind: 'left-out' }>;

function readPicks(): Record<string, UserPick> {
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(PICKS_KEY) ?? '{}');
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? (parsed as Record<string, UserPick>) : {};
  } catch {
    return {};
  }
}

function writePicks(picks: Record<string, UserPick>) {
  const ids = Object.keys(picks);
  for (const id of ids.slice(0, Math.max(0, ids.length - MAX_PICKS))) delete picks[id];
  try {
    localStorage.setItem(PICKS_KEY, JSON.stringify(picks));
  } catch {
    // A full or blocked store only means the pick lasts for this session.
  }
}

/**
 * What the user chose for the Spotify track [spotifyId] when reviewing, or
 * null when they never did. A chosen song counts as confident from then on,
 * in every playlist the track is in.
 */
export function pickOf(spotifyId: string): UserPick | null {
  const pick = readPicks()[spotifyId];
  if (pick?.kind === 'left-out') return { kind: 'left-out' };
  if (pick?.kind === 'confident' && pick.track && typeof pick.track.videoId === 'string') return { kind: 'confident', track: pick.track };
  return null;
}

export function rememberPick(spotifyId: string, pick: UserPick) {
  const picks = readPicks();
  delete picks[spotifyId];
  picks[spotifyId] = pick.kind === 'left-out' ? { kind: 'left-out' } : { kind: 'confident', track: { ...pick.track, guess: undefined } };
  writePicks(picks);
}

export function forgetPick(spotifyId: string) {
  const picks = readPicks();
  if (!(spotifyId in picks)) return;
  delete picks[spotifyId];
  writePicks(picks);
}
