import { searchSongs } from '@/data/music/api';
import type { Track } from '@/data/music/types';
import type { FriendProfile } from '@/friends/types';
import type { PlayEvent } from '@/playback/listeningStats';
import { useListeningStats } from '@/playback/listeningStats';

export type TimeBucket = 'morning' | 'afternoon' | 'evening' | 'night';

export interface DailyMix {
  id: string;
  title: string;
  subtitle: string;
  gradient: string;
  tracks: Track[];
}

export function getTimeBucket(hour: number): TimeBucket {
  if (hour >= 5 && hour < 12) return 'morning';
  if (hour >= 12 && hour < 17) return 'afternoon';
  if (hour >= 17 && hour < 22) return 'evening';
  return 'night';
}

const BUCKET_META: Record<TimeBucket, { title: string; subtitle: string; gradient: string }> = {
  morning: {
    title: 'Morning Focus Mix',
    subtitle: 'Your go-to tracks for starting the day',
    gradient: 'from-amber-500/30 via-orange-500/15 to-transparent',
  },
  afternoon: {
    title: 'Afternoon Energy Mix',
    subtitle: 'Midday momentum from your rotation',
    gradient: 'from-sky-500/30 via-cyan-500/15 to-transparent',
  },
  evening: {
    title: 'Evening Unwind Mix',
    subtitle: 'Smooth transitions as the day winds down',
    gradient: 'from-rose-500/30 via-fuchsia-500/15 to-transparent',
  },
  night: {
    title: 'Late-Night Chill Mix',
    subtitle: 'Deep cuts & after-hours favorites',
    gradient: 'from-indigo-500/35 via-violet-500/15 to-transparent',
  },
};

function eventToTrack(e: PlayEvent): Track {
  return {
    videoId: e.videoId,
    title: e.title,
    artists: e.artist
      .split(',')
      .map((a) => a.trim())
      .filter(Boolean)
      .map((name) => ({ name, id: null })),
    album: e.album ? { name: e.album, id: null } : null,
    durationSec: null,
    explicit: false,
    thumbnail: e.artworkUrl,
    index: null,
    plays: null,
  };
}

function dedupeTracks(tracks: Track[]): Track[] {
  const seen = new Set<string>();
  const out: Track[] = [];
  for (const t of tracks) {
    if (!t.videoId || t.unavailable || seen.has(t.videoId)) continue;
    seen.add(t.videoId);
    out.push(t);
  }
  return out;
}

export function buildDailyMixes(
  events: PlayEvent[],
  fallbackTracks: Track[],
  now = new Date(),
): DailyMix[] {
  const bucket = getTimeBucket(now.getHours());
  const meta = BUCKET_META[bucket];
  const fallback = dedupeTracks(fallbackTracks);

  // 1. Time-of-Day Mix: prioritize tracks played in this time bucket, topped up with fallback.
  const bucketScores = new Map<string, { event: PlayEvent; score: number }>();
  const overallScores = new Map<string, { event: PlayEvent; score: number }>();

  for (const e of events) {
    const prevOverall = overallScores.get(e.videoId);
    overallScores.set(e.videoId, { event: e, score: (prevOverall?.score ?? 0) + e.listenedSec });

    if (getTimeBucket(e.hour) === bucket) {
      const prevBucket = bucketScores.get(e.videoId);
      bucketScores.set(e.videoId, { event: e, score: (prevBucket?.score ?? 0) + e.listenedSec });
    }
  }

  const bucketTracks = [...bucketScores.values()]
    .sort((a, b) => b.score - a.score)
    .map((x) => eventToTrack(x.event));
  const timeMixTracks = dedupeTracks([...bucketTracks, ...fallback]).slice(0, 20);

  // 2. On Repeat Mix: most listened overall.
  const repeatTracks = [...overallScores.values()]
    .sort((a, b) => b.score - a.score)
    .map((x) => eventToTrack(x.event));
  const onRepeatMixTracks = dedupeTracks([...repeatTracks, ...fallback]).slice(0, 20);

  // 3. Fresh Discovery Mix: tracks from fallback not in top 5 repeats, rotated by day-of-year.
  const topIds = new Set(repeatTracks.slice(0, 5).map((t) => t.videoId));
  const freshPool = fallback.filter((t) => !topIds.has(t.videoId));
  const daySeed = Math.floor(now.getTime() / (24 * 60 * 60 * 1000));
  const rotated =
    freshPool.length > 0
      ? [...freshPool.slice(daySeed % freshPool.length), ...freshPool.slice(0, daySeed % freshPool.length)]
      : fallback;

  return [
    {
      id: `daily:${bucket}`,
      title: meta.title,
      subtitle: meta.subtitle,
      gradient: meta.gradient,
      tracks: timeMixTracks,
    },
    {
      id: 'daily:repeat',
      title: 'On Repeat',
      subtitle: 'Your most-played tracks right now',
      gradient: 'from-emerald-500/30 via-teal-500/15 to-transparent',
      tracks: onRepeatMixTracks,
    },
    {
      id: 'daily:discovery',
      title: 'Fresh Rotation',
      subtitle: 'Rediscovered picks & recent gems',
      gradient: 'from-purple-500/30 via-pink-500/15 to-transparent',
      tracks: rotated.slice(0, 20),
    },
  ].filter((m) => m.tracks.length > 0);
}

/** Interleaves user tracks and friend tracks 1-for-1, deduplicated by videoId. */
export function interleaveBlendTracks(own: Track[], friendTracks: Track[], limit = 24): Track[] {
  const seen = new Set<string>();
  const out: Track[] = [];
  const maxLen = Math.max(own.length, friendTracks.length);

  for (let i = 0; i < maxLen && out.length < limit; i++) {
    const a = own[i];
    if (a && a.videoId && !seen.has(a.videoId)) {
      seen.add(a.videoId);
      out.push(a);
    }
    if (out.length >= limit) break;
    const b = friendTracks[i];
    if (b && b.videoId && !seen.has(b.videoId)) {
      seen.add(b.videoId);
      out.push(b);
    }
  }
  return out;
}

export async function buildFriendBlendTracks(
  friend: FriendProfile,
  ownFallbackTracks: Track[] = [],
): Promise<Track[]> {
  const ownEvents = useListeningStats.getState().events;
  const ownCounts = new Map<string, { event: PlayEvent; sec: number }>();
  for (const e of ownEvents) {
    const prev = ownCounts.get(e.videoId);
    ownCounts.set(e.videoId, { event: e, sec: (prev?.sec ?? 0) + e.listenedSec });
  }
  const ownTop = [...ownCounts.values()]
    .sort((a, b) => b.sec - a.sec)
    .slice(0, 12)
    .map((x) => eventToTrack(x.event));
  const ownPool = dedupeTracks([...ownTop, ...ownFallbackTracks]).slice(0, 12);

  const queries: string[] = [];
  if (friend.nowPlaying?.title) {
    queries.push(`${friend.nowPlaying.title} ${friend.nowPlaying.artist}`.trim());
  }
  if (friend.anthem?.title) {
    queries.push(`${friend.anthem.title} ${friend.anthem.artist}`.trim());
  }
  for (const artist of (friend.topArtists ?? []).slice(0, 4)) {
    queries.push(artist);
  }

  const friendResults = await Promise.all(
    queries.slice(0, 5).map((q) =>
      searchSongs(q)
        .then((list) => list.slice(0, 3))
        .catch(() => [] as Track[]),
    ),
  );
  const friendPool = dedupeTracks(friendResults.flat()).slice(0, 12);
  return interleaveBlendTracks(ownPool, friendPool, 24);
}
