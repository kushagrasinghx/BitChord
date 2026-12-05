import { Play, Shuffle, Trash2 } from 'lucide-react';
import { SmartCover } from '@/components/music/SmartCover';
import { useMemo } from 'react';
import { useParams } from 'react-router';
import { PrefetchLink } from '@/components/PrefetchLink';
import { detailButton } from '@/components/music/DetailHeader';
import { playList, shuffleList } from '@/components/music/play';
import { TrackList } from '@/components/music/TrackList';
import type { Track } from '@/data/music/types';
import { recentlyPlayed, SMART_PLAYLISTS, useHistory } from '@/state/history';

function Header({
  cover,
  title,
  detail,
  tracks,
  sourceId,
  onClear,
}: {
  cover: React.ReactNode;
  title: string;
  detail: string;
  tracks: Track[];
  sourceId: string;
  onClear?: () => void;
}) {
  const source = { title, type: 'playlist' as const, id: sourceId };
  return (
    <div className="mx-(--body-gutter) flex items-end gap-6 pt-8 pb-6 max-sm:flex-col max-sm:items-start">
      {cover}
      <div className="flex min-w-0 flex-col gap-1.5">
        <span className="type-callout-emphasized text-secondary uppercase">Smart Playlist</span>
        <h1 className="type-header-emphasized">{title}</h1>
        <p className="type-body text-secondary">
          {detail} {tracks.length > 0 && `· ${tracks.length} song${tracks.length === 1 ? '' : 's'}`}
        </p>
        <div className="mt-3 flex items-center gap-3">
          <button className={detailButton.pill} disabled={!tracks.length} onClick={() => playList(tracks, 0, { source })}>
            <Play size={15} fill="currentColor" /> Play
          </button>
          <button className={detailButton.circle} disabled={!tracks.length} aria-label="Shuffle" onClick={() => shuffleList(tracks, { source })}>
            <Shuffle size={16} />
          </button>
          {onClear && tracks.length > 0 && (
            <button className={detailButton.circle} aria-label="Clear History" title="Clear History" onClick={onClear}>
              <Trash2 size={15} />
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

function Empty({ text }: { text: string }) {
  return <p className="mx-(--body-gutter) mt-10 type-title-3 text-secondary">{text}</p>;
}

/** /history: every song played for 30 seconds or more, newest first. */
export function HistoryView() {
  const plays = useHistory((s) => s.plays);
  const tracks = useHistory((s) => s.tracks);
  const clear = useHistory((s) => s.clear);
  const list = useMemo(() => recentlyPlayed(plays, tracks), [plays, tracks]);
  return (
    <>
      <Header
        cover={<SmartCover list={{ id: 'history', title: 'Recently Played', colors: ['#8e8e93', '#48484a'] }} size={180} />}
        title="Recently Played"
        detail="Everything you’ve listened to, newest first. Kept on this computer."
        tracks={list}
        sourceId="history"
        onClear={() => {
          if (confirm('Clear your listening history? Smart Playlists are built from it.')) clear();
        }}
      />
      {list.length ? (
        <TrackList tracks={list} variant="playlist" source={{ title: 'Recently Played', type: 'playlist', id: 'history' }} />
      ) : (
        <Empty text="Songs you listen to for 30 seconds or more show up here." />
      )}
    </>
  );
}

/** /smart: every smart playlist. /smart/:id: one of them. */
export default function SmartPage() {
  const { id } = useParams();
  const plays = useHistory((s) => s.plays);
  const tracks = useHistory((s) => s.tracks);
  const smart = SMART_PLAYLISTS.find((p) => p.id === id);
  const list = useMemo(() => (smart ? smart.build(plays, tracks) : []), [smart, plays, tracks]);

  if (id === 'history') return <HistoryView />;
  if (!smart) {
    return (
      <>
        <div className="mx-(--body-gutter) pt-8">
          <h1 className="type-header-emphasized">Smart Playlists</h1>
          <p className="mt-1 type-body text-secondary">Made for you from what you play, and updated as you listen.</p>
        </div>
        <ul className="mx-(--body-gutter) mt-6 mb-10 grid grid-cols-[repeat(auto-fill,minmax(170px,1fr))] gap-x-5 gap-y-6">
          {SMART_PLAYLISTS.map((p) => (
            <li key={p.id}>
              <PrefetchLink to={`/smart/${p.id}`} className="group flex flex-col gap-2">
                <span className="block aspect-square w-full transition-transform duration-300 group-hover:scale-[1.02]">
                  <SmartCover list={p} size="fill" />
                </span>
                <span className="type-body-emphasized">{p.title}</span>
                <span className="-mt-1.5 line-clamp-2 type-callout text-secondary">{p.detail}</span>
              </PrefetchLink>
            </li>
          ))}
        </ul>
      </>
    );
  }
  return (
    <>
      <Header cover={<SmartCover list={smart} size={180} />} title={smart.title} detail={smart.detail} tracks={list} sourceId={`smart:${smart.id}`} />
      {list.length ? (
        <TrackList tracks={list} variant="playlist" source={{ title: smart.title, type: 'playlist', id: `smart:${smart.id}` }} />
      ) : (
        <Empty text="Nothing here yet. Keep listening and this fills in by itself." />
      )}
    </>
  );
}
