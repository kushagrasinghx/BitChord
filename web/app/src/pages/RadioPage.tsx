import { Pause, Play, Plus, Radio, Trash2 } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { usePlayer } from '@/state/player';

interface RadioStation {
  id: string;
  name: string;
  genre: string;
  url: string;
  custom?: boolean;
}

const PRESET_STATIONS: RadioStation[] = [
  { id: 'rad-paradise', name: 'Radio Paradise (Main Mix)', genre: 'Eclectic / Rock / Indie', url: 'https://stream.radioparadise.com/aac-320' },
  { id: 'soma-groove', name: 'SomaFM: Groove Salad', genre: 'Ambient / Chillout', url: 'https://ice2.somafm.com/groovesalad-128-mp3' },
  { id: 'soma-defcon', name: 'SomaFM: DEF CON Radio', genre: 'Electronic / Synth', url: 'https://ice2.somafm.com/defcon-128-mp3' },
  { id: 'soma-drone', name: 'SomaFM: Drone Zone', genre: 'Atmospheric / Space', url: 'https://ice2.somafm.com/dronezone-128-mp3' },
  { id: 'nightwave', name: 'Nightwave Plaza', genre: 'Vaporwave / Synthwave', url: 'https://radio.plaza.one/mp3' },
  { id: 'fip', name: 'FIP Radio France', genre: 'Jazz / Soul / World', url: 'https://icecast.radiofrance.fr/fip-hifi.aac' },
];

const CUSTOM_KEY = 'hemu:custom-radio';

function loadCustom(): RadioStation[] {
  try {
    return JSON.parse(localStorage.getItem(CUSTOM_KEY) ?? '[]') as RadioStation[];
  } catch {
    return [];
  }
}

export default function RadioPage() {
  const [custom, setCustom] = useState<RadioStation[]>(loadCustom);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [playing, setPlaying] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [newName, setNewName] = useState('');
  const [newGenre, setNewGenre] = useState('');
  const [newUrl, setNewUrl] = useState('');
  const audioRef = useRef<HTMLAudioElement | null>(null);

  useEffect(() => {
    return () => {
      audioRef.current?.pause();
      audioRef.current = null;
    };
  }, []);

  const toggleStation = (station: RadioStation) => {
    setError(null);
    if (activeId === station.id && playing) {
      audioRef.current?.pause();
      setPlaying(false);
      return;
    }

    // Pause main music player so radio and music never overlap
    const playerState = usePlayer.getState();
    if (playerState.status === 'playing') playerState.togglePlay();

    if (!audioRef.current) {
      audioRef.current = new Audio();
      audioRef.current.onerror = () => {
        setError('Stream unavailable or blocked by CORS.');
        setPlaying(false);
      };
    }

    if (activeId !== station.id) {
      audioRef.current.src = station.url;
      setActiveId(station.id);
    }

    void audioRef.current
      .play()
      .then(() => setPlaying(true))
      .catch(() => {
        setError('Could not start stream.');
        setPlaying(false);
      });
  };

  const addStation = () => {
    if (!newName.trim() || !newUrl.trim()) return;
    const next: RadioStation[] = [
      ...custom,
      { id: `custom-${Date.now()}`, name: newName.trim(), genre: newGenre.trim() || 'Custom Stream', url: newUrl.trim(), custom: true },
    ];
    localStorage.setItem(CUSTOM_KEY, JSON.stringify(next));
    setCustom(next);
    setNewName('');
    setNewGenre('');
    setNewUrl('');
    setAdding(false);
  };

  const removeCustom = (id: string) => {
    const next = custom.filter((s) => s.id !== id);
    localStorage.setItem(CUSTOM_KEY, JSON.stringify(next));
    setCustom(next);
    if (activeId === id) {
      audioRef.current?.pause();
      setPlaying(false);
      setActiveId(null);
    }
  };

  const all = [...PRESET_STATIONS, ...custom];

  return (
    <div className="mx-auto flex w-full max-w-4xl flex-col gap-6 px-6 pb-28 pt-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <PageHeader title="Radio & Streams" />
        <button
          type="button"
          onClick={() => setAdding((v) => !v)}
          className="inline-flex items-center gap-1.5 rounded-full bg-key px-3.5 py-1.5 text-xs font-semibold text-white hover:opacity-90"
        >
          <Plus size={14} />
          Add Stream URL
        </button>
      </div>

      {error && <div className="rounded-xl border border-red-500/30 bg-red-500/10 px-4 py-2 text-xs text-red-300">{error}</div>}

      {adding && (
        <div className="flex flex-col gap-2.5 rounded-2xl border border-white/15 bg-white/5 p-4">
          <input
            type="text"
            placeholder="Station or Podcast Name..."
            value={newName}
            onChange={(e) => setNewName(e.target.value)}
            className="rounded-lg border border-white/15 bg-black/30 px-3 py-1.5 text-sm text-primary outline-none"
          />
          <input
            type="text"
            placeholder="Genre or Show (optional)..."
            value={newGenre}
            onChange={(e) => setNewGenre(e.target.value)}
            className="rounded-lg border border-white/15 bg-black/30 px-3 py-1.5 text-sm text-primary outline-none"
          />
          <input
            type="url"
            placeholder="Direct Icecast / MP3 / AAC / Podcast audio URL (https://...)"
            value={newUrl}
            onChange={(e) => setNewUrl(e.target.value)}
            className="rounded-lg border border-white/15 bg-black/30 px-3 py-1.5 text-sm text-primary outline-none"
          />
          <div className="flex justify-end gap-2">
            <button type="button" onClick={() => setAdding(false)} className="px-3 py-1 text-xs text-secondary hover:text-primary">
              Cancel
            </button>
            <button type="button" onClick={addStation} className="rounded-lg bg-key px-3.5 py-1 text-xs font-semibold text-white">
              Add Station
            </button>
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        {all.map((station) => {
          const isCurrent = activeId === station.id;
          const isPlaying = isCurrent && playing;
          return (
            <div
              key={station.id}
              className={`flex items-center justify-between gap-3 rounded-2xl border p-4 transition-colors ${
                isCurrent ? 'border-key bg-key/15' : 'border-white/10 bg-white/5 hover:bg-white/10'
              }`}
            >
              <div className="flex min-w-0 items-center gap-3">
                <span className="grid size-10 flex-none place-items-center rounded-xl bg-white/10 text-key">
                  <Radio size={18} />
                </span>
                <div className="min-w-0">
                  <div className="truncate text-sm font-semibold text-primary">{station.name}</div>
                  <div className="truncate text-xs text-secondary">{station.genre}</div>
                </div>
              </div>
              <div className="flex items-center gap-1.5">
                {station.custom && (
                  <button
                    type="button"
                    aria-label={`Delete ${station.name}`}
                    onClick={() => removeCustom(station.id)}
                    className="rounded-full p-2 text-secondary hover:bg-white/10 hover:text-red-400"
                  >
                    <Trash2 size={14} />
                  </button>
                )}
                <button
                  type="button"
                  aria-label={isPlaying ? `Pause ${station.name}` : `Play ${station.name}`}
                  onClick={() => toggleStation(station)}
                  className="grid size-9 place-items-center rounded-full bg-key text-white hover:opacity-90"
                >
                  {isPlaying ? <Pause size={15} /> : <Play size={15} />}
                </button>
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
}
