import { Play } from 'lucide-react';
import { useEffect, useMemo, useRef } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { playList } from '@/components/music/play';
import { Shelves, TrackShelf } from '@/components/music/ShelfView';
import { LoadError, LoadMoreError, NeedsExtension } from '@/components/music/States';
import { useHome, useLibrary, useYouTubeReady } from '@/data/music/queries';
import { shouldShowHomeShelf, useContentPrefs } from '@/data/music/contentPrefs';
import type { Track } from '@/data/music/types';
import { initListeningStats, useListeningStats } from '@/playback/listeningStats';
import { buildDailyMixes } from '@/playback/mood/dailyMixes';
import { HomeSkeleton } from '@/skeletons/PageSkeletons';
import { ShelfSkeleton } from '@/skeletons/ShelfSkeleton';

const RECENT_TITLE = 'Recently Played';
const RECENT_LIMIT = 20;
const RECENT_SOURCE = { title: RECENT_TITLE, type: 'home' as const };

/**
 * The account's listening history, newest first, one row per song
 * (YtMusicRepository.recentlyPlayed): the first 20, signed in only. The same
 * query as Library's Recently Played, so either page warms the other.
 */
function useRecentlyPlayed(): Track[] {
  const history = useLibrary('recent');
  const first = history.data?.pages[0]?.data.tracks ?? [];
  const seen = new Set<string>();
  return first.filter((t) => !seen.has(t.videoId) && seen.add(t.videoId)).slice(0, RECENT_LIMIT);
}

/** YouTube Music's home feed, as Apple's Home: shelf after shelf, more as you scroll. */
export default function HomePage() {
  const { missing } = useYouTubeReady();
  const home = useHome();
  const recent = useRecentlyPlayed();
  const statsInit = useListeningStats((s) => s.initialized);
  const events = useListeningStats((s) => s.events);
  const showDailyMixes = useContentPrefs((s) => s.showDailyMixes);
  const showRecentlyPlayed = useContentPrefs((s) => s.showRecentlyPlayed);
  const hideQuickPicks = useContentPrefs((s) => s.hideQuickPicks);
  const hideCharts = useContentPrefs((s) => s.hideCharts);
  const hidePodcasts = useContentPrefs((s) => s.hidePodcasts);
  const hiddenShelfKeywords = useContentPrefs((s) => s.hiddenShelfKeywords);
  const sentinel = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!statsInit) void initListeningStats();
  }, [statsInit]);

  const mixes = useMemo(() => buildDailyMixes(events, recent), [events, recent]);
  const prefs = useMemo(
    () => ({
      showDailyMixes,
      showRecentlyPlayed,
      hideQuickPicks,
      hideCharts,
      hidePodcasts,
      hiddenShelfKeywords,
    }),
    [showDailyMixes, showRecentlyPlayed, hideQuickPicks, hideCharts, hidePodcasts, hiddenShelfKeywords],
  );

  // Loads the next shelves before the bottom comes into view; after a failed
  // page it waits for Try Again rather than retrying on every scroll.
  useEffect(() => {
    const el = sentinel.current;
    if (!el || !home.hasNextPage || home.isFetchNextPageError) return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry?.isIntersecting && !home.isFetchingNextPage) void home.fetchNextPage();
      },
      { root: document.getElementById('scrollable-page'), rootMargin: '600px' },
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [home.hasNextPage, home.isFetchingNextPage, home.isFetchNextPageError, home.fetchNextPage]);

  if (missing) {
    return (
      <>
        <PageHeader title="Home" />
        <NeedsExtension />
      </>
    );
  }
  // Only a failed first page replaces the feed; a later one is shown under it.
  if (home.isError && !home.data) {
    return (
      <>
        <PageHeader title="Home" />
        <LoadError error={home.error} onRetry={() => void home.refetch()} />
      </>
    );
  }
  if (!home.data) return <HomeSkeleton />;

  // YouTube's feed can carry its own, older Recently Played; the history wins, as on the phone.
  const shelves = home.data.pages
    .flatMap((page) => page.data)
    .filter((shelf) => !(recent.length > 0 && shelf.title.trim().toLowerCase() === RECENT_TITLE.toLowerCase()))
    .filter((shelf) => shouldShowHomeShelf(shelf.title, prefs));
  return (
    <>
      <PageHeader title="Home" />
      {showDailyMixes && mixes.length > 0 && (
        <section className="mx-(--body-gutter) mb-7">
          <h2 className="mb-3 type-title-2-emphasized text-primary">Made for Your Day</h2>
          <div className="grid gap-3 sm:grid-cols-3">
            {mixes.map((mix) => (
              <button
                key={mix.id}
                type="button"
                onClick={() => playList(mix.tracks, 0, { source: { title: mix.title, type: 'home' } })}
                className={`group relative flex flex-col justify-between overflow-hidden rounded-[18px] border border-white/12 bg-gradient-to-br ${mix.gradient} bg-white/[0.04] p-4 text-left transition-all hover:border-white/25 hover:bg-white/[0.08]`}
              >
                <div>
                  <div className="type-title-3-emphasized text-primary">{mix.title}</div>
                  <div className="mt-1 line-clamp-2 type-caption-1 text-secondary">{mix.subtitle}</div>
                </div>
                <div className="mt-4 flex items-center justify-between">
                  <span className="type-caption-1 text-secondary">{mix.tracks.length} songs</span>
                  <span className="grid size-8 place-items-center rounded-full bg-pill-bg text-pill transition-transform group-hover:scale-105">
                    <Play size={14} fill="currentColor" />
                  </span>
                </div>
              </button>
            ))}
          </div>
        </section>
      )}
      {showRecentlyPlayed && recent.length > 0 && <TrackShelf title={RECENT_TITLE} to="/library/recent" tracks={recent} source={RECENT_SOURCE} />}
      <Shelves shelves={shelves} />
      <div ref={sentinel} />
      {home.isFetchingNextPage && <ShelfSkeleton kind="square" />}
      {home.isFetchNextPageError && <LoadMoreError onRetry={() => void home.fetchNextPage()} />}
    </>
  );
}
