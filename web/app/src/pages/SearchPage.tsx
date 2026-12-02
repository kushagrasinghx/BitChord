import { useQuery } from '@tanstack/react-query';
import { X } from 'lucide-react';
import { useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router';
import { searchAddons } from '@/addons/resolve';
import { addonName, ensureAddonsLoaded, useAddons } from '@/addons/store';
import { TrackList } from '@/components/music/TrackList';
import { config } from '@/config';
import type { Track } from '@/data/music/types';
import { PrefetchLink } from '@/components/PrefetchLink';
import { Artwork } from '@/components/music/Artwork';
import { CategoryTiles } from '@/components/music/CategoryTiles';
import { hrefFor } from '@/components/music/links';
import { playTrack, toTrack } from '@/components/music/play';
import { SearchField } from '@/components/music/SearchField';
import { Shelves } from '@/components/music/ShelfView';
import { TrackMenu } from '@/components/music/TrackMenu';
import { EmptyState, LoadError, NeedsExtension } from '@/components/music/States';
import { useCategories, useSearch, useYouTubeReady } from '@/data/music/queries';
import { SearchPick, usePick, useSearchHistory } from '@/data/music/searchHistory';
import { ShelfScroller } from '@/components/music/ShelfView';
import type { MusicItem, SearchResults, Shelf } from '@/data/music/types';
import { SkeletonBlock, SkeletonLine } from '@/components/Skeleton';
import { ShelfSkeleton } from '@/skeletons/ShelfSkeleton';

const KIND_LABEL: Record<MusicItem['kind'], string> = {
  song: 'Song',
  video: 'Video',
  album: 'Album',
  playlist: 'Playlist',
  'spotify-playlist': 'Spotify Playlist',
  artist: 'Artist',
  episode: 'Episode',
  podcast: 'Podcast',
  unknown: '',
};

/** Apple's result shelves, in its order, from results grouped by kind. */
function shelvesFor(results: SearchResults): Shelf[] {
  const shelf = (title: string, items: MusicItem[], layout: Shelf['layout']): Shelf | null =>
    items.length ? { title, strapline: null, layout, items, seeAll: null } : null;
  return [
    shelf('Artists', results.artists, 'circle'),
    shelf('Albums', results.albums, 'square'),
    shelf('Songs', results.songs, 'tracks'),
    shelf('Playlists', results.playlists, 'square'),
    shelf('Videos', results.videos, 'video'),
  ].filter((s): s is Shelf => !!s);
}

const sectionTitle = 'mx-(--body-gutter) mt-3 type-title-2-emphasized';
// Top Results: 3 columns, gap 20px; 118px cards with 90px artwork.
const topGrid =
  'mx-(--body-gutter) mt-3 mb-8 grid grid-cols-3 gap-5 max-lg:grid-cols-2 max-[607px]:grid-cols-[minmax(0,1fr)] max-[607px]:gap-1';
// The card is a relative box and the play/link layer fills it: a playable
// item's track menu is a sibling over the card's bottom-right corner, because a
// button can't be nested inside the card's own link or button.
const topCard = 'group/top relative rounded-[8px] bg-quinary hover:bg-quaternary';
const top =
  'grid min-h-[118px] w-full grid-cols-[90px_minmax(0,1fr)] items-center gap-x-3.5 px-3 py-3.5 text-left';
const topMenu =
  'absolute right-2 bottom-2 z-3 grid size-7 place-items-center rounded-full text-key opacity-0 transition-opacity duration-100 ease-in group-hover/top:opacity-100 focus-visible:opacity-100 hover:bg-quinary data-open:opacity-100';
const topText = 'flex min-w-0 flex-col gap-0.5';
const removeButton =
  'absolute top-2 right-2 z-3 grid size-6 place-items-center rounded-full text-secondary opacity-0 transition-opacity duration-100 ease-in group-hover/top:opacity-100 focus-visible:opacity-100 hover:bg-quinary';

function TopResult({ item, onRemove }: { item: MusicItem; onRemove?: () => void }) {
  const href = hrefFor(item);
  const pick = usePick(item);
  const playable = item.kind === 'song' || item.kind === 'video';
  const body = (
    <>
      <div className="w-[90px]">
        <Artwork src={item.thumbnail} displayWidth={90} radius={item.kind === 'artist' ? '50%' : 'var(--radius-artwork-small)'} />
      </div>
      <div className={playable ? `${topText} pr-9` : topText}>
        <span className="line-clamp-2 type-title-3">{item.title}</span>
        <span className="truncate type-callout text-secondary">
          {[KIND_LABEL[item.kind], item.kind === 'artist' ? null : item.artists.map((a) => a.name).join(', ')].filter(Boolean).join(' · ')}
        </span>
      </div>
    </>
  );
  return (
    <div className={topCard}>
      {href ? (
        <PrefetchLink to={href} className={top} onClick={pick}>
          {body}
        </PrefetchLink>
      ) : (
        <button className={top} onClick={() => (pick(), playTrack(item))}>
          {body}
        </button>
      )}
      {playable && <TrackMenu track={toTrack(item)} className={topMenu} />}
      {onRemove && (
        <button className={removeButton} aria-label={`Remove ${item.title} from Recently Searched`} onClick={onRemove}>
          <X size={14} strokeWidth={2.4} />
        </button>
      )}
    </div>
  );
}

function ResultsSkeleton() {
  return (
    <div aria-busy="true">
      <div className={sectionTitle}>
        <SkeletonLine lineHeight={22} fontSize={17} width={130} />
      </div>
      <div className={topGrid} aria-hidden="true">
        {Array.from({ length: 6 }, (_, i) => (
          <div key={i} className={`${topCard} ${top}`}>
            <SkeletonBlock width={90} height={90} radius="var(--radius-artwork-small)" />
            <div className={topText}>
              <SkeletonLine lineHeight={20} fontSize={15} width="70%" />
              <SkeletonLine lineHeight={15} fontSize={12} width="40%" />
            </div>
          </div>
        ))}
      </div>
      <ShelfSkeleton kind="circle" />
      <ShelfSkeleton kind="square" />
    </div>
  );
}

function Results({ query }: { query: string }) {
  const search = useSearch(query);
  if (search.isError) return <LoadError error={search.error} onRetry={() => void search.refetch()} />;
  if (!search.data) return <ResultsSkeleton />;
  const results = search.data;
  const shelves = shelvesFor(results);
  if (!results.top.length && !shelves.length) {
    return <EmptyState title="No Results" detail={`Try a new search for something other than “${query}”.`} />;
  }
  return (
    <SearchPick.Provider value={useSearchHistory.getState().record}>
      {results.top.length > 0 && (
        <section aria-label="Top Results">
          <h2 className={sectionTitle}>Top Results</h2>
          <div className={topGrid}>
            {results.top.map((item) => (
              <TopResult key={item.id} item={item} />
            ))}
          </div>
        </section>
      )}
      <Shelves shelves={shelves} />
    </SearchPick.Provider>
  );
}

/**
 * What was picked from search lately, newest first, kept on this computer
 * (SearchHistory.kt): the song, album, artist or playlist itself, not the
 * words typed. Picking one again moves it to the front. The phone lists all
 * of them as the whole empty page; here they share it with the categories,
 * so they sit in one scrolling row above them.
 */
function RecentlySearched() {
  const { items, record, remove, clear } = useSearchHistory();
  // A new pick goes to the front: bring the row back to it, wherever it was scrolled.
  // Without a behaviour, scrollTo takes the row's own (smooth, or instant with reduced motion).
  const row = useRef<HTMLDivElement>(null);
  const newest = items[0]?.id;
  useEffect(() => {
    row.current?.querySelector('ul')?.scrollTo({ left: 0 });
  }, [newest]);
  if (!items.length) return null;
  return (
    <section aria-labelledby="recently-searched">
      <div className="mx-(--body-gutter) mt-3 flex items-center">
        <h2 id="recently-searched" className="flex-1 type-title-2-emphasized">
          Recently Searched
        </h2>
        <button className="type-title-3 text-key" onClick={clear}>
          Clear
        </button>
      </div>
      {/* One scrolling row, like the app's other shelves, so the categories below stay put however many there are. */}
      <div ref={row} className="mt-3 mb-8">
        <SearchPick.Provider value={record}>
          <ShelfScroller kind="results">
            {items.map((item) => (
              <li key={item.id}>
                <TopResult item={item} onRemove={() => remove(item.id)} />
              </li>
            ))}
          </ShelfScroller>
        </SearchPick.Provider>
      </div>
    </section>
  );
}

function Landing() {
  const categories = useCategories();
  if (categories.isError) return <LoadError error={categories.error} onRetry={() => void categories.refetch()} />;
  if (!categories.data) {
    return (
      <div className="mx-(--body-gutter) mt-[46px] mb-8 grid grid-cols-4 gap-5" aria-busy="true">
        {Array.from({ length: 12 }, (_, i) => (
          <SkeletonBlock key={i} aspectRatio="16 / 9" radius="var(--radius-artwork-large)" />
        ))}
      </div>
    );
  }
  return <CategoryTiles groups={categories.data.map((g) => ({ ...g, title: g.title || 'Browse Categories' }))} />;
}

/**
 * The enabled addons' rows for [query], played as they are (the phone's Addons
 * search). Each addon's rows in its own order, addons in theirs.
 */
function AddonResults({ query }: { query: string }) {
  const results = useQuery({
    queryKey: ['addons', 'search', query],
    queryFn: () => searchAddons(query),
    staleTime: 5 * 60_000,
  });
  if (results.isError) return <LoadError error={results.error} onRetry={() => void results.refetch()} />;
  if (!results.data) return <ResultsSkeleton />;
  if (!results.data.length) {
    return <EmptyState title="No Results" detail={`None of your addons has anything for “${query}”.`} />;
  }
  const tracks: Track[] = results.data.map(({ key, row, source }) => ({
    videoId: key,
    title: row.title,
    artists: row.artist ? [{ name: row.artist, id: null }] : [{ name: addonName(source), id: null }],
    album: row.album ? { name: row.album, id: null } : null,
    durationSec: row.durationSec,
    explicit: false,
    thumbnail: row.artwork,
    index: null,
    plays: [addonName(source), row.isHiRes ? 'Hi-Res' : row.audioQuality].filter(Boolean).join(' · ') || null,
  }));
  return (
    <section aria-label="Addon results" className="mt-3">
      <TrackList tracks={tracks} variant="playlist" source={{ title: `Addons: ${query}`, type: 'search' }} />
    </section>
  );
}

const scopeButton =
  'rounded-[7px] px-3 py-[3px] type-callout-emphasized text-secondary aria-pressed:bg-segmented-selected aria-pressed:text-primary aria-pressed:shadow-[0_1px_3px_rgb(0_0_0/0.12)]';

/** YouTube Music or your addons, under the field (the phone's search source chips). Desktop, with an addon on. */
function ScopePicker({ scope, onChange }: { scope: 'music' | 'addons'; onChange: (scope: 'music' | 'addons') => void }) {
  const anyAddon = useAddons((s) => s.sources.some((x) => x.enabled));
  useEffect(() => void ensureAddonsLoaded(), []);
  if (!config.desktop || !anyAddon) return null;
  return (
    <div className="mx-(--body-gutter) mt-1 flex">
      <div className="inline-flex gap-0.5 rounded-[9px] bg-segmented p-0.5" role="group" aria-label="Search in">
        <button className={scopeButton} aria-pressed={scope === 'music'} onClick={() => onChange('music')}>
          YouTube Music
        </button>
        <button className={scopeButton} aria-pressed={scope === 'addons'} onClick={() => onChange('addons')}>
          Addons
        </button>
      </div>
    </div>
  );
}

/** Search (report §6): a sticky bar with the field, then categories or grouped results. */
export default function SearchPage() {
  const { missing } = useYouTubeReady();
  const [params, setParams] = useSearchParams();
  const query = params.get('q') ?? '';
  const scope = config.desktop && params.get('in') === 'addons' ? 'addons' : 'music';
  const setSearch = (q: string, nextScope = scope) =>
    setParams({ ...(q ? { q } : {}), ...(nextScope === 'addons' ? { in: 'addons' } : {}) });

  return (
    <>
      {/*
        The sticky scope bar holding the field (report §6: 62px, padding 12px 0). Its glass sits on
        a layer behind it, not on the bar: an element with a backdrop-filter is a backdrop root, so
        the suggestions inside it could only blur the bar itself and showed the page underneath unblurred.
      */}
      <div className="sticky top-0 z-[calc(var(--z-default)+5)] flex justify-center px-(--body-gutter) py-3 before:absolute before:inset-0 before:-z-1 before:bg-header-material before:[backdrop-filter:saturate(180%)_blur(20px)]">
        <SearchField initial={query} onSearch={(q) => setSearch(q)} />
      </div>
      <ScopePicker scope={scope} onChange={(next) => setSearch(query, next)} />
      {scope === 'addons' ? (
        query ? (
          <AddonResults query={query} />
        ) : (
          <EmptyState title="Search Your Addons" detail="Songs straight from your addons, in the quality they offer." />
        )
      ) : missing ? (
        <NeedsExtension what="and search YouTube Music" />
      ) : query ? (
        <Results query={query} />
      ) : (
        <>
          <RecentlySearched />
          <Landing />
        </>
      )}
    </>
  );
}
