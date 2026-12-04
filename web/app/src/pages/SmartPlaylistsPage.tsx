import { Download, Play, Plus, Sparkles, Trash2, Upload } from 'lucide-react';
import { useMemo, useRef, useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import {
  evaluateSmartPlaylist,
  useSmartLibrary,
  type SmartPlaylist,
  type SmartRule,
  type SmartRuleField,
  type SmartRuleOp,
} from '@/data/smartPlaylists';
import { isTrackAllowed, useContentFilter } from '@/state/contentFilter';
import { usePlayer } from '@/state/player';

export default function SmartPlaylistsPage() {
  const { playlists, stats, savePlaylist, deletePlaylist, exportSnapshot, importSnapshot } = useSmartLibrary();
  const filter = useContentFilter();
  const [selectedId, setSelectedId] = useState<string>(playlists[0]?.id ?? 'most-played');
  const [creating, setCreating] = useState(false);
  const [name, setName] = useState('');
  const [match, setMatch] = useState<'all' | 'any'>('all');
  const [sortBy, setSortBy] = useState<SmartPlaylist['sortBy']>('playCount');
  const [limit, setLimit] = useState(50);
  const [rules, setRules] = useState<SmartRule[]>([{ field: 'playCount', op: 'gt', value: '0' }]);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const importRef = useRef<HTMLInputElement>(null);

  const selected = playlists.find((p) => p.id === selectedId) ?? playlists[0];

  const tracks = useMemo(() => {
    if (!selected) return [];
    return evaluateSmartPlaylist(selected, stats)
      .map((e) => e.track)
      .filter((t) => isTrackAllowed(t, filter));
  }, [selected, stats, filter]);

  const handleExport = () => {
    const snap = exportSnapshot();
    const blob = new Blob([JSON.stringify(snap, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `hemu-library-snapshot-${new Date().toISOString().slice(0, 10)}.json`;
    a.click();
    URL.revokeObjectURL(url);
    setStatusMsg('Exported library snapshot.');
  };

  const handleCreate = () => {
    if (!name.trim()) return;
    const id = `smart-${Date.now()}`;
    const created: SmartPlaylist = { id, name: name.trim(), match, rules, sortBy, limit };
    savePlaylist(created);
    setSelectedId(id);
    setCreating(false);
    setName('');
  };

  return (
    <div className="mx-auto flex w-full max-w-4xl flex-col gap-6 px-6 pb-28 pt-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <PageHeader title="Smart Playlists & Snapshots" />
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={handleExport}
            className="inline-flex items-center gap-1.5 rounded-full border border-white/15 bg-white/5 px-3.5 py-1.5 text-xs font-semibold text-primary hover:bg-white/10"
          >
            <Download size={14} />
            Export JSON
          </button>
          <button
            type="button"
            onClick={() => importRef.current?.click()}
            className="inline-flex items-center gap-1.5 rounded-full border border-white/15 bg-white/5 px-3.5 py-1.5 text-xs font-semibold text-primary hover:bg-white/10"
          >
            <Upload size={14} />
            Import JSON
          </button>
          <button
            type="button"
            onClick={() => setCreating((v) => !v)}
            className="inline-flex items-center gap-1.5 rounded-full bg-key px-3.5 py-1.5 text-xs font-semibold text-white hover:opacity-90"
          >
            <Plus size={14} />
            New Smart Playlist
          </button>
          <input
            ref={importRef}
            type="file"
            accept="application/json,.json"
            className="hidden"
            onChange={(e) => {
              const file = e.target.files?.[0];
              if (!file) return;
              void file.text().then((txt) => {
                const res = importSnapshot(txt);
                setStatusMsg(res.ok ? 'Imported library snapshot.' : (res.error ?? 'Import failed.'));
              });
              e.target.value = '';
            }}
          />
        </div>
      </div>

      {statusMsg && <div className="rounded-xl border border-white/10 bg-white/5 px-4 py-2 text-xs text-primary">{statusMsg}</div>}

      {creating && (
        <div className="flex flex-col gap-3 rounded-2xl border border-white/15 bg-white/5 p-4">
          <div className="flex flex-wrap gap-2">
            <input
              type="text"
              placeholder="Playlist name..."
              value={name}
              onChange={(e) => setName(e.target.value)}
              className="min-w-48 flex-1 rounded-lg border border-white/15 bg-black/30 px-3 py-1.5 text-sm text-primary outline-none"
            />
            <select
              value={match}
              onChange={(e) => setMatch(e.target.value as 'all' | 'any')}
              className="rounded-lg border border-white/15 bg-black/30 px-2.5 py-1.5 text-xs text-primary"
            >
              <option value="all">Match ALL rules</option>
              <option value="any">Match ANY rule</option>
            </select>
            <select
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value as SmartPlaylist['sortBy'])}
              className="rounded-lg border border-white/15 bg-black/30 px-2.5 py-1.5 text-xs text-primary"
            >
              <option value="playCount">Sort by Most Played</option>
              <option value="lastPlayed">Sort by Recently Played</option>
              <option value="title">Sort by Title</option>
              <option value="duration">Sort by Duration</option>
            </select>
            <input
              type="number"
              min={1}
              max={200}
              value={limit}
              onChange={(e) => setLimit(Number(e.target.value) || 25)}
              className="w-20 rounded-lg border border-white/15 bg-black/30 px-2.5 py-1.5 text-xs text-primary"
            />
          </div>

          <div className="flex flex-col gap-2">
            {rules.map((r, idx) => (
              <div key={idx} className="flex flex-wrap items-center gap-2">
                <select
                  value={r.field}
                  onChange={(e) =>
                    setRules(rules.map((item, i) => (i === idx ? { ...item, field: e.target.value as SmartRuleField } : item)))
                  }
                  className="rounded-lg border border-white/15 bg-black/30 px-2.5 py-1 text-xs text-primary"
                >
                  <option value="playCount">Play Count</option>
                  <option value="durationSec">Duration (sec)</option>
                  <option value="title">Title</option>
                  <option value="artist">Artist</option>
                  <option value="explicit">Explicit</option>
                </select>
                <select
                  value={r.op}
                  onChange={(e) =>
                    setRules(rules.map((item, i) => (i === idx ? { ...item, op: e.target.value as SmartRuleOp } : item)))
                  }
                  className="rounded-lg border border-white/15 bg-black/30 px-2.5 py-1 text-xs text-primary"
                >
                  <option value="contains">contains</option>
                  <option value="equals">equals</option>
                  <option value="gt">greater than</option>
                  <option value="lt">less than</option>
                </select>
                <input
                  type="text"
                  value={r.value}
                  onChange={(e) => setRules(rules.map((item, i) => (i === idx ? { ...item, value: e.target.value } : item)))}
                  placeholder="Value..."
                  className="flex-1 rounded-lg border border-white/15 bg-black/30 px-2.5 py-1 text-xs text-primary outline-none"
                />
                <button
                  type="button"
                  onClick={() => setRules(rules.filter((_, i) => i !== idx))}
                  className="p-1 text-secondary hover:text-red-400"
                >
                  <Trash2 size={14} />
                </button>
              </div>
            ))}
          </div>

          <div className="flex justify-between pt-1">
            <button
              type="button"
              onClick={() => setRules([...rules, { field: 'artist', op: 'contains', value: '' }])}
              className="text-xs font-medium text-key hover:underline"
            >
              + Add Rule
            </button>
            <div className="flex gap-2">
              <button type="button" onClick={() => setCreating(false)} className="px-3 py-1 text-xs text-secondary hover:text-primary">
                Cancel
              </button>
              <button type="button" onClick={handleCreate} className="rounded-lg bg-key px-3 py-1 text-xs font-semibold text-white">
                Save Playlist
              </button>
            </div>
          </div>
        </div>
      )}

      <div className="flex flex-wrap gap-2">
        {playlists.map((pl) => (
          <div
            key={pl.id}
            className={`flex items-center gap-2 rounded-full border px-3.5 py-1.5 text-xs font-semibold transition-colors ${
              selected?.id === pl.id
                ? 'border-key bg-key/20 text-white'
                : 'border-white/10 bg-white/5 text-secondary hover:bg-white/10 hover:text-primary'
            }`}
          >
            <button type="button" onClick={() => setSelectedId(pl.id)} className="flex items-center gap-1.5">
              <Sparkles size={13} />
              {pl.name}
            </button>
            {!['most-played', 'recently-played', 'short-punchy'].includes(pl.id) && (
              <button type="button" onClick={() => deletePlaylist(pl.id)} className="opacity-60 hover:text-red-400 hover:opacity-100">
                <Trash2 size={12} />
              </button>
            )}
          </div>
        ))}
      </div>

      {selected && (
        <div className="flex flex-col gap-3 rounded-2xl border border-white/10 bg-white/5 p-4">
          <div className="flex items-center justify-between">
            <div>
              <h2 className="type-title-3 text-primary">{selected.name}</h2>
              <p className="text-xs text-secondary">
                {tracks.length} matching {tracks.length === 1 ? 'track' : 'tracks'} from your listening history
              </p>
            </div>
            {tracks.length > 0 && (
              <button
                type="button"
                onClick={() => usePlayer.getState().playTracks(tracks, 0, { type: 'playlist', id: selected.id, title: selected.name })}
                className="inline-flex items-center gap-1.5 rounded-full bg-key px-4 py-1.5 text-xs font-semibold text-white hover:opacity-90"
              >
                <Play size={14} />
                Play All
              </button>
            )}
          </div>

          {tracks.length === 0 ? (
            <p className="py-6 text-center text-sm text-secondary">
              No matching tracks yet — play songs in Hemu to populate your local listening stats.
            </p>
          ) : (
            <ul className="divide-y divide-white/10">
              {tracks.map((track, idx) => {
                const count = stats[track.videoId]?.playCount ?? 0;
                return (
                  <li key={track.videoId} className="flex items-center justify-between gap-3 py-2">
                    <button
                      type="button"
                      onClick={() =>
                        usePlayer.getState().playTracks(tracks, idx, { type: 'playlist', id: selected.id, title: selected.name })
                      }
                      className="flex min-w-0 flex-1 items-center gap-3 text-left hover:opacity-80"
                    >
                      <span className="w-5 text-right text-xs text-secondary tabular-nums">{idx + 1}</span>
                      <div className="min-w-0 flex-1">
                        <div className="truncate text-sm font-medium text-primary">{track.title}</div>
                        <div className="truncate text-xs text-secondary">{track.artists.map((a) => a.name).join(', ')}</div>
                      </div>
                    </button>
                    <span className="text-xs text-secondary tabular-nums">{count} plays</span>
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}
