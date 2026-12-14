import { FolderOpen, HardDrive, ListPlus, Play, Search, Trash2, Upload } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { toast } from '@/state/toast';
import {
  clearLocalTracks,
  importLocalFiles,
  listLocalTracks,
  localRecordToTrack,
  removeLocalTrack,
  type LocalTrackRecord,
} from '@/playback/localLibrary';
import { usePlayer } from '@/state/player';

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb.toFixed(0)} KB`;
  return `${(kb / 1024).toFixed(1)} MB`;
}

function formatDuration(sec: number | null): string {
  if (!sec || !Number.isFinite(sec)) return '—';
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}:${String(s).padStart(2, '0')}`;
}

export default function LocalMusicPage() {
  const [tracks, setTracks] = useState<LocalTrackRecord[]>([]);
  const [query, setQuery] = useState('');
  const [dragging, setDragging] = useState(false);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const folderInputRef = useRef<HTMLInputElement>(null);
  const playTracks = usePlayer((s) => s.playTracks);
  const playTrack = usePlayer((s) => s.playTrack);
  const addToQueue = usePlayer((s) => s.addToQueue);

  const reload = async () => {
    setTracks(await listLocalTracks());
  };

  useEffect(() => {
    void reload();
  }, []);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return tracks;
    return tracks.filter(
      (t) =>
        t.title.toLowerCase().includes(q) ||
        t.artist.toLowerCase().includes(q) ||
        t.fileName.toLowerCase().includes(q),
    );
  }, [tracks, query]);

  const handleImport = async (files: FileList | File[] | null) => {
    if (!files || !files.length) return;
    const added = await importLocalFiles(files);
    await reload();
    if (added.length > 0) {
      toast(`Imported ${added.length} local ${added.length === 1 ? 'track' : 'tracks'}`);
    } else {
      toast('No supported audio files found');
    }
  };

  const playAll = (startIdx = 0) => {
    if (!filtered.length) return;
    playTracks(
      filtered.map(localRecordToTrack),
      startIdx,
      { title: 'Local Music', type: 'other' },
    );
  };

  return (
    <div
      className="mx-(--body-gutter) pb-16"
      onDragOver={(e) => {
        e.preventDefault();
        setDragging(true);
      }}
      onDragLeave={() => setDragging(false)}
      onDrop={(e) => {
        e.preventDefault();
        setDragging(false);
        void handleImport(e.dataTransfer.files);
      }}
    >
      <div className="flex flex-wrap items-center justify-between gap-3 pt-5 pb-4">
        <PageHeader title="Local Music" />
        <div className="flex flex-wrap items-center gap-2">
          <input
            ref={fileInputRef}
            type="file"
            multiple
            accept="audio/*,.mp3,.flac,.m4a,.wav,.ogg,.opus,.aac"
            className="hidden"
            onChange={(e) => {
              void handleImport(e.target.files);
              e.target.value = '';
            }}
          />
          <input
            ref={folderInputRef}
            type="file"
            multiple
            {...({ webkitdirectory: '' } as Record<string, string>)}
            className="hidden"
            onChange={(e) => {
              void handleImport(e.target.files);
              e.target.value = '';
            }}
          />
          <button
            type="button"
            className="inline-flex items-center gap-1.5 rounded-pill border border-white/12 bg-white/[0.06] px-3.5 py-1.5 type-subhead-emphasized text-primary hover:bg-white/[0.12]"
            onClick={() => fileInputRef.current?.click()}
          >
            <Upload size={15} />
            <span>Add Files</span>
          </button>
          <button
            type="button"
            className="inline-flex items-center gap-1.5 rounded-pill border border-white/12 bg-white/[0.06] px-3.5 py-1.5 type-subhead-emphasized text-primary hover:bg-white/[0.12]"
            onClick={() => folderInputRef.current?.click()}
          >
            <FolderOpen size={15} />
            <span>Import Folder</span>
          </button>
          {filtered.length > 0 && (
            <button
              type="button"
              className="inline-flex items-center gap-1.5 rounded-pill bg-pill-bg px-3.5 py-1.5 type-subhead-emphasized text-pill hover:opacity-90"
              onClick={() => playAll(0)}
            >
              <Play size={14} fill="currentColor" />
              <span>Play All</span>
            </button>
          )}
          {tracks.length > 0 && (
            <button
              type="button"
              className="inline-flex items-center gap-1.5 rounded-pill border border-white/12 bg-white/[0.05] px-3 py-1.5 type-subhead-emphasized text-secondary hover:bg-white/[0.1] hover:text-primary"
              onClick={() => {
                void clearLocalTracks().then(reload);
              }}
            >
              <Trash2 size={14} />
              <span>Clear</span>
            </button>
          )}
        </div>
      </div>

      {/* Dropzone */}
      <div
        className={`mb-5 rounded-[16px] border border-dashed p-5 text-center transition-colors ${
          dragging ? 'border-key bg-key/10' : 'border-white/15 bg-white/[0.03]'
        }`}
      >
        <HardDrive size={22} className="mx-auto mb-1.5 text-secondary" />
        <p className="type-body-reduced text-primary">
          Drag and drop MP3, FLAC, M4A, WAV, OGG, or Opus files here
        </p>
        <p className="mt-0.5 type-caption-1 text-secondary">
          Stored locally in IndexedDB so your files stay ready offline.
        </p>
      </div>

      {tracks.length > 0 && (
        <div className="relative mb-4 max-w-sm">
          <Search size={15} className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-secondary" />
          <input
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Filter local tracks..."
            className="w-full rounded-pill border border-white/12 bg-white/[0.05] py-1.5 pr-3 pl-9 type-body-reduced text-primary placeholder:text-secondary focus:border-white/25 focus:outline-none"
          />
        </div>
      )}

      {filtered.length === 0 ? (
        <div className="rounded-[18px] border border-white/10 bg-white/[0.04] p-8 text-center">
          <p className="type-title-3-emphasized text-primary">
            {tracks.length === 0 ? 'No local tracks yet' : 'No matching tracks'}
          </p>
          <p className="mt-1 type-body-reduced text-secondary">
            {tracks.length === 0
              ? 'Use Add Files, Import Folder, or drop audio files anywhere on BitChord.'
              : 'Try a different search filter.'}
          </p>
        </div>
      ) : (
        <div className="overflow-hidden rounded-[16px] border border-white/10 bg-white/[0.03]">
          <ul className="divide-y divide-white/[0.06]">
            {filtered.map((track, idx) => (
              <li
                key={track.videoId}
                className="group flex items-center justify-between gap-3 px-4 py-2.5 transition-colors hover:bg-white/[0.05]"
              >
                <button
                  type="button"
                  className="flex min-w-0 flex-1 items-center gap-3 text-left"
                  onClick={() => playTrack(localRecordToTrack(track), { title: 'Local Music', type: 'other' })}
                >
                  <span className="w-6 text-right type-caption-1 text-secondary">{idx + 1}</span>
                  <div className="min-w-0 flex-1">
                    <div className="truncate type-body-reduced text-primary">{track.title}</div>
                    <div className="truncate type-caption-1 text-secondary">
                      {track.artist} · {formatBytes(track.sizeBytes)}
                    </div>
                  </div>
                </button>
                <div className="flex shrink-0 items-center gap-2">
                  <span className="type-caption-1 text-secondary">{formatDuration(track.durationSec)}</span>
                  <button
                    type="button"
                    className="rounded-pill p-1.5 text-secondary hover:bg-white/10 hover:text-primary"
                    title="Add to queue"
                    onClick={() => {
                      addToQueue([localRecordToTrack(track)], { title: 'Local Music', type: 'other' });
                      toast(`Queued ${track.title}`);
                    }}
                  >
                    <ListPlus size={15} />
                  </button>
                  <button
                    type="button"
                    className="rounded-pill p-1.5 text-secondary hover:bg-white/10 hover:text-primary"
                    title="Remove local track"
                    onClick={() => void removeLocalTrack(track.videoId).then(reload)}
                  >
                    <Trash2 size={15} />
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
