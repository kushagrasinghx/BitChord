import { getTimeOfDayBucket, loadMoodProfile } from '@/playback/mood/moodEngine';
import type { FriendProfile, SharedFriendTrack, TasteMatchResult } from './types';

function normaliseArtist(name: string): string {
  return name.trim().toLowerCase().replace(/\s+/g, ' ');
}

function splitArtists(artistStr: string | undefined | null): string[] {
  if (!artistStr) return [];
  return artistStr
    .split(/,|&|\bfeat\.?\b|\bft\.?\b/i)
    .map((s) => s.trim())
    .filter(Boolean);
}

function collectArtists(profile: {
  topArtists?: string[];
  nowPlaying?: SharedFriendTrack | null;
  anthem?: SharedFriendTrack | null;
}): Map<string, string> {
  const map = new Map<string, string>();
  const add = (raw: string) => {
    const key = normaliseArtist(raw);
    if (key && !map.has(key)) map.set(key, raw.trim());
  };
  for (const a of profile.topArtists ?? []) add(a);
  for (const a of splitArtists(profile.nowPlaying?.artist)) add(a);
  for (const a of splitArtists(profile.anthem?.artist)) add(a);
  return map;
}

export function extractOwnTasteSummary(): { topArtists: string[]; moodTag: string } {
  const profile = loadMoodProfile();
  const topArtists = Object.entries(profile.artistAffinity)
    .filter(([, score]) => score > 0.05)
    .sort((a, b) => b[1] - a[1])
    .slice(0, 8)
    .map(([name]) => name);

  let moodTag = 'Balanced';
  const session = profile.session;
  if (session && session.sampleCount > 0) {
    if (session.energy >= 0.72) moodTag = 'Upbeat';
    else if (session.valence <= 0.32) moodTag = 'Sad';
    else if (session.energy <= 0.36) moodTag = 'Late Night';
    else if (session.energy <= 0.48) moodTag = 'Chill';
    else moodTag = 'Focus';
  } else {
    const bucket = getTimeOfDayBucket();
    moodTag =
      bucket === 'morning'
        ? 'Morning'
        : bucket === 'workday'
          ? 'Focus'
          : bucket === 'evening'
            ? 'Chill'
            : 'Late Night';
  }

  return { topArtists, moodTag };
}

export function computeTasteMatch(
  own: {
    topArtists?: string[];
    moodTag?: string;
    nowPlaying?: SharedFriendTrack | null;
    anthem?: SharedFriendTrack | null;
  },
  friend: Pick<FriendProfile, 'topArtists' | 'moodTag' | 'nowPlaying' | 'anthem'>,
): TasteMatchResult {
  const ownMap = collectArtists(own);
  const friendMap = collectArtists(friend);

  const sharedArtists: string[] = [];
  for (const [key, display] of friendMap.entries()) {
    if (ownMap.has(key)) sharedArtists.push(display);
  }

  const moodMatch =
    Boolean(own.moodTag && friend.moodTag) &&
    own.moodTag!.trim().toLowerCase() === friend.moodTag!.trim().toLowerCase();

  if (ownMap.size === 0 || friendMap.size === 0) {
    const base = moodMatch ? 64 : 35;
    return {
      score: base,
      label: moodMatch ? 'Same Vibe' : 'Fresh Taste',
      sharedArtists,
      moodMatch,
    };
  }

  const unionSize = new Set([...ownMap.keys(), ...friendMap.keys()]).size;
  const jaccard = unionSize > 0 ? sharedArtists.length / unionSize : 0;
  const overlapBonus = Math.min(40, sharedArtists.length * 16);
  const rawScore = Math.round(
    18 + jaccard * 48 + overlapBonus + (moodMatch ? 14 : 0),
  );
  const score = Math.max(12, Math.min(99, rawScore));

  let label = 'Fresh Taste';
  if (score >= 82) label = 'Soulmate';
  else if (score >= 64) label = 'High Match';
  else if (score >= 42) label = 'Good Vibe';

  return { score, label, sharedArtists, moodMatch };
}
