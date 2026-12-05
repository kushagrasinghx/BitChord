import { ArrowDownCircle, Play, Shuffle, Trash2, WifiOff } from 'lucide-react';
import { detailButton } from '@/components/music/DetailHeader';
import { playList, shuffleList } from '@/components/music/play';
import { TrackList } from '@/components/music/TrackList';
import { removeAllDownloads, useOffline } from '@/playback/offline';

const mb = (bytes: number) => (bytes / 1024 / 1024).toFixed(bytes > 100 * 1024 * 1024 ? 0 : 1);

/** /downloads: songs kept on this computer, playable with no connection. */
export default function DownloadsPage() {
  const items = useOffline((s) => s.items);
  const active = useOffline((s) => Object.keys(s.active).length);
  const tracks = items.map((i) => i.track);
  const size = items.reduce((n, i) => n + i.size, 0);
  const source = { title: 'Downloaded', type: 'library' as const, id: 'downloads' };
  return (
    <>
      <div className="mx-(--body-gutter) flex items-end gap-6 pt-8 pb-6 max-sm:flex-col max-sm:items-start">
        <span
          className="grid size-[180px] flex-none place-items-center rounded-[14px] text-white shadow-[0_0_0_0.5px_rgb(0_0_0/0.2)]"
          style={{ background: 'radial-gradient(120% 120% at 0% 0%, #30d158, #0a84ff)' }}
          aria-hidden
        >
          <ArrowDownCircle size={76} strokeWidth={1.4} />
        </span>
        <div className="flex min-w-0 flex-col gap-1.5">
          <h1 className="type-header-emphasized">Downloaded</h1>
          <p className="type-body text-secondary">
            {items.length} song{items.length === 1 ? '' : 's'} · {mb(size)} MB on this computer
            {active > 0 && ` · downloading ${active}…`}
          </p>
          <p className="inline-flex items-center gap-1.5 type-callout text-tertiary">
            <WifiOff size={13} /> Plays without a connection.
          </p>
          <div className="mt-3 flex items-center gap-3">
            <button className={detailButton.pill} disabled={!tracks.length} onClick={() => playList(tracks, 0, { source })}>
              <Play size={15} fill="currentColor" /> Play
            </button>
            <button className={detailButton.circle} disabled={!tracks.length} aria-label="Shuffle" onClick={() => shuffleList(tracks, { source })}>
              <Shuffle size={16} />
            </button>
            {tracks.length > 0 && (
              <button
                className={detailButton.circle}
                aria-label="Remove All Downloads"
                title="Remove All Downloads"
                onClick={() => {
                  if (confirm(`Remove all ${items.length} downloaded songs from this computer?`)) void removeAllDownloads();
                }}
              >
                <Trash2 size={15} />
              </button>
            )}
          </div>
        </div>
      </div>
      {tracks.length ? (
        <TrackList tracks={tracks} variant="playlist" source={source} />
      ) : (
        <p className="mx-(--body-gutter) mt-10 type-title-3 text-secondary">
          Download songs, albums or playlists from their ⋯ menu or the download button by Play, and they’ll play here even offline.
        </p>
      )}
    </>
  );
}
