import { Moon, Play, RotateCcw, Sparkles, Wand2 } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Navigate, useParams } from 'react-router';
import { PageHeader } from '@/components/PageHeader';
import { CircleLockup, SquareLockup, VideoLockup } from '@/components/music/Lockups';
import { playList } from '@/components/music/play';
import { EmptyState, LoadError, LoadMoreError, NeedsExtension } from '@/components/music/States';
import { TrackList } from '@/components/music/TrackList';
import { isLibrarySection, LIBRARY_SECTIONS } from '@/data/music/library';
import { useLibrary, useSignedIn, useYouTubeReady } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { useYtAuth } from '@/extension/useYtAuth';
import { initListeningStats, useListeningStats } from '@/playback/listeningStats';
import { PlainSkeleton } from '@/skeletons/PageSkeletons';
import { toast } from '@/state/toast';
import { seeAllGrid, seeAllTracks } from './pageStyles';

/** Asks for the next page when [target] scrolls into view. */
function useLoadMore(onVisible: (() => void) | null) {
  const target = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const node = target.current;
    if (!node || !onVisible) return;
    const observer = new IntersectionObserver((entries) => entries.some((e) => e.isIntersecting) && onVisible(), {
      rootMargin: '600px 0px',
    });
    observer.observe(node);
    return () => observer.disconnect();
  }, [onVisible]);
  return target;
}

/** A library section (prompt §5.3): Recently Played, Artists, Albums, Songs, Made for You, All Playlists. */
export default function LibraryPage() {
  const section = useParams().section ?? '';
  const { missing } = useYouTubeReady();
  const auth = useYtAuth();
  const signedIn = useSignedIn();
  const library = useLibrary(isLibrarySection(section) ? section : 'playlists');
  const loadMore = useLoadMore(
    library.hasNextPage && !library.isFetchingNextPage && !library.isFetchNextPageError
      ? () => void library.fetchNextPage()
      : null,
  );

  if (!isLibrarySection(section)) return <Navigate to="/home" replace />;
  const title = LIBRARY_SECTIONS[section].title;
  if (missing) return <NeedsExtension what="your library" />;
  if (auth.state === 'ready' && !signedIn) {
    return (
      <>
        <PageHeader title={title} />
        <EmptyState
          title="Sign in to see your library"
          detail="BitChord uses the YouTube Music account this browser is signed in to. Sign in on music.youtube.com, then come back."
        />
      </>
    );
  }
  if (library.isError && !library.data) return <LoadError error={library.error} onRetry={() => void library.refetch()} />;
  if (!library.data) return <PlainSkeleton />;

  const grid = library.data.pages.flatMap((page) => page.data.grid);
  const tracks = library.data.pages.flatMap((page) => page.data.tracks);
  return (
    <>
      <PageHeader title={title} />
      {section === 'playlists' && <SmartMixesStrip />}
      {!grid.length && !tracks.length && <EmptyState title="Nothing here yet" />}
      {grid.length > 0 && (
        <ul className={seeAllGrid} data-wide={grid.every((i) => i.wide) || undefined}>
          {grid.map((item, i) => (
            <li key={`${item.id}-${i}`}>
              {item.kind === 'artist' ? (
                <CircleLockup item={item} />
              ) : item.wide ? (
                <VideoLockup item={item} />
              ) : (
                <SquareLockup item={item} />
              )}
            </li>
          ))}
        </ul>
      )}
      {tracks.length > 0 && (
        <div className={seeAllTracks}>
          <TrackList
            tracks={tracks}
            variant="playlist"
            source={{ title, type: 'library', id: section }}
            onNearEnd={
              library.hasNextPage && !library.isFetchingNextPage && !library.isFetchNextPageError
                ? () => void library.fetchNextPage()
                : undefined
            }
          />
        </div>
      )}
      {grid.length > 0 && <div ref={loadMore} aria-hidden="true" />}
      {library.isFetchNextPageError && <LoadMoreError onRetry={() => void library.fetchNextPage()} />}
    </>
  );
}

const PLAYGROUND_MOODS = ['Late Night Study', 'High Energy Workout', 'Acoustic & Chill', 'Throwback Hits'] as const;

function SmartMixesStrip() {
  const initialized = useListeningStats((s) => s.initialized);
  const events = useListeningStats((s) => s.events);
  const [prompt, setPrompt] = useState('');
  useEffect(() => {
    if (!initialized) void initListeningStats();
  }, [initialized]);

  const { mixes, allPool } = useMemo(() => {
    if (!events.length) return { mixes: [], allPool: [] };
    const byId = new Map<string, { track: Track; count: number; lastAt: number; lateNight: number }>();
    for (const ev of events) {
      const hour = ev.hour;
      const isNight = hour >= 22 || hour < 4 ? 1 : 0;
      const existing = byId.get(ev.videoId);
      if (existing) {
        existing.count += 1;
        existing.lateNight += isNight;
        existing.lastAt = Math.max(existing.lastAt, ev.startedAt);
      } else {
        byId.set(ev.videoId, {
          count: 1,
          lateNight: isNight,
          lastAt: ev.startedAt,
          track: {
            videoId: ev.videoId,
            title: ev.title,
            artists: [{ name: ev.artist, id: null }],
            album: ev.album ? { name: ev.album, id: null } : null,
            durationSec: ev.listenedSec,
            explicit: false,
            thumbnail: ev.artworkUrl,
            index: null,
            plays: null,
          },
        });
      }
    }
    const entries = [...byId.values()];
    const mostPlayed = [...entries].sort((a, b) => b.count - a.count).slice(0, 25).map((e) => e.track);
    const lateNight = entries.filter((e) => e.lateNight > 0).sort((a, b) => b.lateNight - a.lateNight).slice(0, 25).map((e) => e.track);
    const twoWeeksAgo = Date.now() - 14 * 86400_000;
    const rediscover = entries.filter((e) => e.lastAt < twoWeeksAgo).sort((a, b) => a.lastAt - b.lastAt).slice(0, 25).map((e) => e.track);
    const fallbackRediscover = rediscover.length ? rediscover : [...entries].sort((a, b) => a.lastAt - b.lastAt).slice(0, 25).map((e) => e.track);
    return {
      allPool: entries,
      mixes: [
        { id: 'most-played', title: 'Most Played', sub: `${mostPlayed.length} top tracks`, icon: <Sparkles size={16} />, tracks: mostPlayed },
        ...(lateNight.length ? [{ id: 'late-night', title: 'Late Night', sub: `${lateNight.length} after-hours picks`, icon: <Moon size={16} />, tracks: lateNight }] : []),
        ...(fallbackRediscover.length ? [{ id: 'rediscover', title: 'Rediscover', sub: `${fallbackRediscover.length} older favorites`, icon: <RotateCcw size={16} />, tracks: fallbackRediscover }] : []),
      ],
    };
  }, [events]);

  const buildPlaygroundMix = (rawPrompt: string) => {
    const q = rawPrompt.trim().toLowerCase();
    if (!q || !allPool.length) {
      toast(allPool.length ? 'Enter a mood or vibe to generate a mix' : 'Listen to a few songs first to build a mix');
      return;
    }
    const tokens = q.split(/\s+/).filter(Boolean);
    const scored = allPool.map((entry) => {
      const hay = `${entry.track.title} ${entry.track.artists.map((a) => a.name).join(' ')} ${entry.track.album?.name ?? ''}`.toLowerCase();
      let score = entry.count * 0.25;
      for (const tok of tokens) {
        if (hay.includes(tok)) score += 10;
      }
      if ((q.includes('night') || q.includes('study') || q.includes('chill')) && entry.lateNight > 0) score += 4;
      if (q.includes('throwback') || q.includes('old')) score += Math.max(0, (Date.now() - entry.lastAt) / (86400_000 * 7));
      if (q.includes('workout') || q.includes('energy')) score += entry.count * 0.6;
      return { track: entry.track, score };
    });
    const picked = scored.sort((a, b) => b.score - a.score).slice(0, 20).map((s) => s.track);
    if (!picked.length) return;
    playList(picked, 0, { source: { title: `Playground: ${rawPrompt.trim()}`, type: 'playlist', id: `playground:${q}` } });
    toast(`Playing "${rawPrompt.trim()}" (${picked.length} tracks)`);
  };

  if (!mixes.length) return null;
  return (
    <section className="mx-(--body-gutter) mb-6 space-y-5" aria-label="Smart Mixes">
      <div className="rounded-[14px] border border-white/10 bg-white/[0.03] p-4">
        <div className="flex items-center gap-2 type-body-emphasized text-primary">
          <Wand2 size={16} className="text-key" />
          <span>Playlist Playground</span>
        </div>
        <p className="mt-1 type-caption-1 text-secondary">
          Describe a mood, activity, or artist vibe to generate an instant mix from your listening history.
        </p>
        <form
          className="mt-3 flex flex-wrap gap-2"
          onSubmit={(e) => {
            e.preventDefault();
            buildPlaygroundMix(prompt);
          }}
        >
          <input
            type="text"
            value={prompt}
            onChange={(e) => setPrompt(e.target.value)}
            placeholder="e.g. late night acoustic, workout energy, throwback..."
            className="min-w-[220px] flex-1 rounded-[10px] border border-white/15 bg-black/25 px-3 py-1.5 type-callout text-primary placeholder:text-tertiary focus:border-key focus:outline-none"
          />
          <button
            type="submit"
            className="inline-flex items-center gap-1.5 rounded-[10px] bg-key-bg px-3.5 py-1.5 type-callout-emphasized text-white transition-opacity hover:opacity-90"
          >
            <Wand2 size={14} />
            Generate
          </button>
        </form>
        <div className="mt-2.5 flex flex-wrap gap-1.5">
          {PLAYGROUND_MOODS.map((mood) => (
            <button
              key={mood}
              type="button"
              onClick={() => {
                setPrompt(mood);
                buildPlaygroundMix(mood);
              }}
              className="rounded-full border border-white/10 bg-white/[0.05] px-2.5 py-1 type-caption-1 text-secondary transition-colors hover:bg-white/[0.12] hover:text-primary"
            >
              {mood}
            </button>
          ))}
        </div>
      </div>

      <div>
        <h2 className="mb-3 type-title-3-emphasized text-secondary">Smart Mixes</h2>
        <div className="grid gap-3 sm:grid-cols-3">
          {mixes.map((mix) => (
            <button
              key={mix.id}
              type="button"
              onClick={() => playList(mix.tracks, 0, { source: { title: mix.title, type: 'playlist', id: `smart:${mix.id}` } })}
              className="group flex items-center justify-between gap-3 rounded-[14px] border border-white/10 bg-white/[0.04] px-4 py-3 text-left transition-colors hover:bg-white/[0.08]"
            >
              <div className="min-w-0">
                <div className="flex items-center gap-1.5 type-body-emphasized text-primary">
                  <span className="text-key">{mix.icon}</span>
                  <span className="truncate">{mix.title}</span>
                </div>
                <div className="mt-0.5 type-caption-1 text-secondary">{mix.sub}</div>
              </div>
              <span className="grid size-8 shrink-0 place-items-center rounded-full bg-key-bg text-white opacity-85 transition-transform group-hover:scale-105 group-hover:opacity-100">
                <Play size={14} />
              </span>
            </button>
          ))}
        </div>
      </div>
    </section>
  );
}
