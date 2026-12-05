import type { SpotifyPlaylist } from '@bitchord/shared/bridge';
import { CheckCircle2, CircleAlert, Download, Loader2, RefreshCw, X } from 'lucide-react';
import { useRef, useState } from 'react';
import { createPlaylist } from '@/data/music/api';
import { useSignedIn } from '@/data/music/queries';
import { fetchSpotifyTracks, matchToYouTube } from '@/data/spotify/api';
import { AUTO_SYNC_KEY, autoSync, importedCount, lastSync, markSynced, syncImported } from '@/data/spotify/sync';
import { desktop } from '@/lib/desktop';
import { stateStyles } from '@/components/music/States';

/**
 * Settings-free bulk import: the whole Spotify library (Liked Songs and every
 * playlist) made into private YouTube Music playlists in one go. Each song is
 * matched the same way a single playlist page matches it (matchToYouTube).
 */

const IMPORTED_KEY = 'bitchord:spotify-imported';
const MATCH_CONCURRENCY = 6;

type Progress =
  | { state: 'waiting' }
  | { state: 'reading' }
  | { state: 'matching'; done: number; total: number }
  | { state: 'creating'; found: number; total: number }
  | { state: 'done'; found: number; total: number; playlistId: string }
  | { state: 'failed'; message: string };

function loadImported(): Record<string, string> {
  try {
    return JSON.parse(localStorage.getItem(IMPORTED_KEY) ?? '{}') as Record<string, string>;
  } catch {
    return {};
  }
}

function saveImported(map: Record<string, string>): void {
  try {
    localStorage.setItem(IMPORTED_KEY, JSON.stringify(map));
  } catch {
    // Private window: the import still happened.
  }
}

async function mapLimit<T, R>(items: T[], limit: number, fn: (item: T) => Promise<R>, onEach: () => void): Promise<R[]> {
  const out: R[] = new Array(items.length);
  let next = 0;
  const worker = async () => {
    while (next < items.length) {
      const i = next++;
      out[i] = await fn(items[i]!).catch(() => null as R);
      onEach();
    }
  };
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
  return out;
}

function status(p: Progress): string {
  switch (p.state) {
    case 'waiting':
      return 'Waiting';
    case 'reading':
      return 'Reading songs…';
    case 'matching':
      return `Matching ${p.done} of ${p.total}`;
    case 'creating':
      return `Creating playlist (${p.found} songs)…`;
    case 'done':
      return `${p.found} of ${p.total} songs imported`;
    case 'failed':
      return p.message;
  }
}

/** Sync Now, and whether imported playlists follow Spotify on their own. */
function SyncControls() {
  const [text, setText] = useState<string | null>(null);
  const [auto, setAuto] = useState(autoSync);
  const [busy, setBusy] = useState(false);
  if (!importedCount()) return null;
  const last = lastSync();
  return (
    <span className="inline-flex flex-wrap items-center gap-3">
      <button
        className={`${stateStyles.button} mt-0 gap-1.5`}
        disabled={busy}
        onClick={() => {
          setBusy(true);
          void syncImported(setText)
            .then((r) => setText(r.added ? `Added ${r.added} new song${r.added === 1 ? '' : 's'}` : 'Everything’s up to date'))
            .catch(() => setText('Sync failed'))
            .finally(() => setBusy(false));
        }}
      >
        <RefreshCw size={15} strokeWidth={2.4} className={busy ? 'animate-spin' : ''} /> Sync Now
      </button>
      <label className="inline-flex items-center gap-2 type-callout text-secondary">
        <input
          type="checkbox"
          className="size-4 accent-(--keyColor)"
          checked={auto}
          onChange={(e) => {
            localStorage.setItem(AUTO_SYNC_KEY, e.currentTarget.checked ? 'on' : 'off');
            setAuto(e.currentTarget.checked);
          }}
        />
        Keep imported playlists in sync
      </label>
      <span className="type-callout text-tertiary">{text ?? (last ? `Last synced ${new Date(last).toLocaleString()}` : '')}</span>
    </span>
  );
}

export function SpotifyImportButton({ playlists }: { playlists: SpotifyPlaylist[] }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button className={`${stateStyles.button} mt-0 gap-1.5`} onClick={() => setOpen(true)}>
        <Download size={15} strokeWidth={2.4} /> Import Library
      </button>
      <SyncControls />
      {open && <SpotifyImportSheet playlists={playlists} onClose={() => setOpen(false)} />}
    </>
  );
}

function SpotifyImportSheet({ playlists, onClose }: { playlists: SpotifyPlaylist[]; onClose: () => void }) {
  const ytSignedIn = useSignedIn();
  const [imported, setImported] = useState(loadImported);
  const [selected, setSelected] = useState(() => new Set(playlists.filter((p) => !loadImported()[p.id]).map((p) => p.id)));
  const [progress, setProgress] = useState<Record<string, Progress>>({});
  const [running, setRunning] = useState(false);
  const cancelled = useRef(false);

  const toggle = (id: string) =>
    setSelected((s) => {
      const next = new Set(s);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });

  const run = async () => {
    const queue = playlists.filter((p) => selected.has(p.id));
    setRunning(true);
    cancelled.current = false;
    setProgress(Object.fromEntries(queue.map((p) => [p.id, { state: 'waiting' } as Progress])));
    const set = (id: string, p: Progress) => setProgress((all) => ({ ...all, [id]: p }));
    for (const playlist of queue) {
      if (cancelled.current) break;
      try {
        set(playlist.id, { state: 'reading' });
        const tracks = await fetchSpotifyTracks(playlist.id, () => {});
        let done = 0;
        set(playlist.id, { state: 'matching', done, total: tracks.length });
        const matches = await mapLimit(tracks, MATCH_CONCURRENCY, matchToYouTube, () =>
          set(playlist.id, { state: 'matching', done: ++done, total: tracks.length }),
        );
        if (cancelled.current) break;
        const ids = [...new Set(matches.flatMap((m) => (m ? [m.videoId] : [])))];
        if (!ids.length) {
          set(playlist.id, { state: 'failed', message: 'No songs found on YouTube Music' });
          continue;
        }
        set(playlist.id, { state: 'creating', found: ids.length, total: tracks.length });
        const playlistId = await createPlaylist(playlist.name, ids, 'Imported from Spotify with BitChord');
        set(playlist.id, { state: 'done', found: ids.length, total: tracks.length, playlistId });
        markSynced(playlist.id, tracks.map((t) => t.id));
        setImported((map) => {
          const next = { ...map, [playlist.id]: playlistId };
          saveImported(next);
          return next;
        });
      } catch (error) {
        set(playlist.id, { state: 'failed', message: error instanceof Error ? error.message : String(error) });
      }
    }
    setRunning(false);
  };

  return (
    <div className="fixed inset-0 z-(--z-modal) grid place-items-center bg-scrim p-6" onClick={() => !running && onClose()}>
      <div
        role="dialog"
        aria-label="Import Spotify library"
        className="glass-pill relative flex max-h-[80vh] w-[min(560px,100%)] flex-col rounded-[22px] p-5"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="mb-1 flex items-center justify-between">
          <h2 className="type-title-1-emphasized">Import Spotify Library</h2>
          <button aria-label="Close" className="text-secondary" onClick={onClose} disabled={running}>
            <X size={20} />
          </button>
        </div>
        <p className="mb-4 type-body-tall text-secondary">
          Each playlist becomes a private YouTube Music playlist. Songs are matched by title, artist and length; ones that
          aren’t on YouTube Music are left out.
        </p>

        {!ytSignedIn ? (
          <div className="flex flex-col items-start gap-2 py-4">
            <p className="type-title-3">Sign in to YouTube Music first, so there’s somewhere to put the playlists.</p>
            {desktop && (
              <button className={`${stateStyles.button} mt-1`} onClick={() => void desktop?.signIn('google')}>
                Sign In to YouTube Music
              </button>
            )}
          </div>
        ) : (
          <>
            <div className="mb-2 flex gap-3 type-body-emphasized text-key">
              <button disabled={running} onClick={() => setSelected(new Set(playlists.map((p) => p.id)))}>
                Select All
              </button>
              <button disabled={running} onClick={() => setSelected(new Set())}>
                Select None
              </button>
            </div>
            <ul className="-mx-2 min-h-0 flex-1 overflow-y-auto">
              {playlists.map((p) => {
                const prog = progress[p.id];
                return (
                  <li key={p.id}>
                    <label className="flex cursor-pointer items-center gap-3 rounded-[10px] px-2 py-1.5 hover:bg-quinary">
                      <input
                        type="checkbox"
                        className="size-4 accent-(--keyColor)"
                        checked={selected.has(p.id)}
                        disabled={running}
                        onChange={() => toggle(p.id)}
                      />
                      {p.imageUrl ? (
                        <img src={p.imageUrl} alt="" className="size-10 rounded-artwork-sm object-cover" />
                      ) : (
                        <span className="size-10 rounded-artwork-sm bg-joe" />
                      )}
                      <span className="flex min-w-0 flex-1 flex-col">
                        <span className="truncate type-title-3">{p.name}</span>
                        <span className="truncate type-callout text-secondary">
                          {prog ? status(prog) : imported[p.id] ? 'Already imported' : (p.owner ?? 'Spotify')}
                        </span>
                      </span>
                      {prog?.state === 'done' && <CheckCircle2 size={18} className="text-green" />}
                      {prog?.state === 'failed' && <CircleAlert size={18} className="text-red" />}
                      {prog && ['reading', 'matching', 'creating'].includes(prog.state) && (
                        <Loader2 size={18} className="animate-spin text-secondary" />
                      )}
                    </label>
                  </li>
                );
              })}
            </ul>
            <div className="mt-4 flex items-center justify-end gap-3">
              {running && (
                <button className="type-body-emphasized text-secondary" onClick={() => (cancelled.current = true)}>
                  Stop After This One
                </button>
              )}
              <button className={`${stateStyles.button} mt-0`} disabled={running || !selected.size} onClick={() => void run()}>
                {running ? 'Importing…' : `Import ${selected.size} ${selected.size === 1 ? 'Playlist' : 'Playlists'}`}
              </button>
            </div>
          </>
        )}
      </div>
    </div>
  );
}
