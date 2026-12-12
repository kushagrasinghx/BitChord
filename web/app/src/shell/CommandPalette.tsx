import {
  Disc3,
  Globe,
  Headphones,
  Home,
  Library,
  ListMusic,
  Maximize2,
  Mic,
  Pause,
  Play,
  Radio,
  Search,
  Settings,
  Shuffle,
  SkipBack,
  SkipForward,
  Sparkles,
  X,
} from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router';
import { MOOD_OPTIONS } from '@/playback/mood/moodEngine';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';

interface CommandItem {
  id: string;
  label: string;
  detail: string;
  group: 'Playback' | 'Moods & Radio' | 'India & Charts' | 'Navigate';
  keywords: string;
  icon: React.ComponentType<{ size?: number; className?: string }>;
  run: () => void;
}

const INDIA_HUBS = [
  { id: 'india-charts', label: 'India Top 50 & Viral Charts', detail: 'Trending across India right now', query: 'Top 50 India Viral Hits' },
  { id: 'india-hindi', label: 'Hindi & Bollywood Hits', detail: 'Arijit Singh, Pritam, Shreya Ghoshal', query: 'Bollywood Hindi Top Hits' },
  { id: 'india-bengali', label: 'Bengali & Rabindra Sangeet', detail: 'Anupam Roy, Fossils, Kolkata Indie', query: 'Bengali Hits Anupam Roy' },
  { id: 'india-punjabi', label: 'Punjabi & Desi Hip-Hop', detail: 'Diljit Dosanjh, Karan Aujla, AP Dhillon', query: 'Punjabi Hits Top' },
  { id: 'india-south', label: 'Tamil, Telugu & South Indie', detail: 'Anirudh, A.R. Rahman, Ilaiyaraaja', query: 'Tamil Telugu Top Hits Anirudh' },
  { id: 'india-sufi', label: 'Sufi, Ghazal & Coke Studio', detail: 'Nusrat Fateh Ali Khan, Coke Studio', query: 'Coke Studio Sufi Hits' },
] as const;

export function CommandPalette() {
  const open = useUi((s) => s.commandPaletteOpen);
  const setOpen = useUi((s) => s.setCommandPaletteOpen);
  const navigate = useNavigate();
  const inputRef = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState('');
  const [activeIndex, setActiveIndex] = useState(0);

  const playing = usePlayer((s) => s.status === 'playing');
  const hasTrack = usePlayer((s) => s.nowPlaying !== null);
  const shuffle = usePlayer((s) => s.shuffle);
  const fullScreen = useUi((s) => s.fullScreen);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k' && !e.shiftKey && !e.altKey) {
        if (e.repeat) return;
        e.preventDefault();
        setOpen(!useUi.getState().commandPaletteOpen);
      }
    };
    window.addEventListener('keydown', onKeyDown, true);
    return () => window.removeEventListener('keydown', onKeyDown, true);
  }, [setOpen]);

  useEffect(() => {
    if (!open) return;
    useUi.getState().pushModalDepth();
    setQuery('');
    setActiveIndex(0);
    const raf = requestAnimationFrame(() => inputRef.current?.focus());
    return () => {
      cancelAnimationFrame(raf);
      useUi.getState().popModalDepth();
    };
  }, [open]);

  const items = useMemo<CommandItem[]>(() => {
    const close = () => setOpen(false);
    const player = usePlayer.getState();
    const ui = useUi.getState();

    const list: CommandItem[] = [
      ...(hasTrack
        ? [
            {
              id: 'play-pause',
              label: playing ? 'Pause playback' : 'Resume playback',
              detail: playing ? 'Pause the current track' : 'Play the current track',
              group: 'Playback' as const,
              keywords: 'play pause toggle resume',
              icon: playing ? Pause : Play,
              run: () => {
                player.togglePlay();
                close();
              },
            },
            {
              id: 'next-track',
              label: 'Next track',
              detail: 'Skip to the next song in queue',
              group: 'Playback' as const,
              keywords: 'next skip forward',
              icon: SkipForward,
              run: () => {
                player.next();
                close();
              },
            },
            {
              id: 'prev-track',
              label: 'Previous track',
              detail: 'Go back to the previous song',
              group: 'Playback' as const,
              keywords: 'previous back rewind',
              icon: SkipBack,
              run: () => {
                player.previous();
                close();
              },
            },
            {
              id: 'toggle-fullscreen',
              label: fullScreen ? 'Exit Full-Screen Player' : 'Open Full-Screen Player',
              detail: 'Liquid Glass now playing & synced lyrics',
              group: 'Playback' as const,
              keywords: 'fullscreen now playing expand minimize',
              icon: Maximize2,
              run: () => {
                ui.setFullScreen(!fullScreen);
                close();
              },
            },
          ]
        : []),
      {
        id: 'toggle-lyrics',
        label: 'Toggle Lyrics panel',
        detail: 'Show or hide live synced lyrics',
        group: 'Playback',
        keywords: 'lyrics singalong',
        icon: Mic,
        run: () => {
          if (ui.fullScreen) ui.setFullScreenPanel(ui.fullScreenPanel === 'lyrics' ? null : 'lyrics');
          else ui.toggleSidePanel('lyrics');
          close();
        },
      },
      {
        id: 'toggle-queue',
        label: 'Toggle Up Next queue',
        detail: 'View and steer upcoming tracks',
        group: 'Playback',
        keywords: 'queue up next autoplay',
        icon: ListMusic,
        run: () => {
          if (ui.fullScreen) ui.setFullScreenPanel(ui.fullScreenPanel === 'queue' ? null : 'queue');
          else ui.toggleSidePanel('up-next');
          close();
        },
      },
      {
        id: 'toggle-shuffle',
        label: shuffle ? 'Turn Shuffle off' : 'Turn Shuffle on',
        detail: 'Toggle queue shuffle mode',
        group: 'Playback',
        keywords: 'shuffle random',
        icon: Shuffle,
        run: () => {
          player.toggleShuffle();
          close();
        },
      },
      ...MOOD_OPTIONS.map((m) => ({
        id: `mood-${m.id}`,
        label: `Mood: ${m.label}`,
        detail: m.description,
        group: 'Moods & Radio' as const,
        keywords: `mood radio ${m.label} ${m.description}`,
        icon: Radio,
        run: () => {
          player.setMood(m.id);
          close();
        },
      })),
      ...INDIA_HUBS.map((h) => ({
        id: h.id,
        label: h.label,
        detail: h.detail,
        group: 'India & Charts' as const,
        keywords: `india regional ${h.label} ${h.detail}`,
        icon: Globe,
        run: () => {
          navigate(`/search?q=${encodeURIComponent(h.query)}`);
          close();
        },
      })),
      {
        id: 'nav-home',
        label: 'Go to Home',
        detail: 'Personalized mixes & recent listening',
        group: 'Navigate',
        keywords: 'home start',
        icon: Home,
        run: () => {
          navigate('/');
          close();
        },
      },
      {
        id: 'nav-new',
        label: 'Go to New & India Discovery',
        detail: 'Fresh releases, moods & India music hub',
        group: 'Navigate',
        keywords: 'new explore discover india',
        icon: Sparkles,
        run: () => {
          navigate('/new');
          close();
        },
      },
      {
        id: 'nav-library',
        label: 'Go to Library',
        detail: 'Saved playlists, albums & liked songs',
        group: 'Navigate',
        keywords: 'library playlists saved favorites',
        icon: Library,
        run: () => {
          navigate('/library');
          close();
        },
      },
      {
        id: 'nav-search',
        label: 'Go to Search',
        detail: 'Search songs, albums, artists & videos',
        group: 'Navigate',
        keywords: 'search find',
        icon: Search,
        run: () => {
          navigate('/search');
          close();
        },
      },
      {
        id: 'nav-settings',
        label: 'Go to Settings',
        detail: 'Audio quality, India regions & lyric sources',
        group: 'Navigate',
        keywords: 'settings preferences audio lyrics',
        icon: Settings,
        run: () => {
          navigate('/settings');
          close();
        },
      },
    ];
    return list;
  }, [fullScreen, hasTrack, navigate, playing, setOpen, shuffle]);

  const trimmed = query.trim();
  const filtered = useMemo(() => {
    const q = trimmed.toLowerCase();
    const matched = q
      ? items.filter(
          (item) =>
            item.label.toLowerCase().includes(q) ||
            item.detail.toLowerCase().includes(q) ||
            item.keywords.toLowerCase().includes(q),
        )
      : items;

    if (!trimmed) return matched;
    const searchAction: CommandItem = {
      id: 'search-query',
      label: `Search BitChord for "${trimmed}"`,
      detail: 'Jump directly to songs, albums, artists, and music videos',
      group: 'Navigate',
      keywords: trimmed,
      icon: Disc3,
      run: () => {
        navigate(`/search?q=${encodeURIComponent(trimmed)}`);
        setOpen(false);
      },
    };
    return [searchAction, ...matched];
  }, [items, navigate, setOpen, trimmed]);

  useEffect(() => {
    setActiveIndex(0);
  }, [trimmed]);

  if (!open) return null;

  return createPortal(
    <div
      className="fixed inset-0 z-(--z-modal) flex items-start justify-center bg-scrim px-4 pt-[12vh]"
      onPointerDown={(e) => {
        if (e.target === e.currentTarget) setOpen(false);
      }}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Command palette"
        className="liquid-glass flex w-[min(600px,100%)] flex-col overflow-hidden rounded-[22px] border border-white/16 shadow-[0_28px_80px_rgba(0,0,0,0.48)]"
        onKeyDown={(e) => {
          if (e.key === 'Escape') {
            e.preventDefault();
            e.stopPropagation();
            setOpen(false);
          } else if (e.key === 'ArrowDown') {
            e.preventDefault();
            setActiveIndex((i) => (filtered.length ? (i + 1) % filtered.length : 0));
          } else if (e.key === 'ArrowUp') {
            e.preventDefault();
            setActiveIndex((i) => (filtered.length ? (i - 1 + filtered.length) % filtered.length : 0));
          } else if (e.key === 'Enter') {
            e.preventDefault();
            filtered[activeIndex]?.run();
          }
        }}
      >
        <div className="flex items-center gap-3 border-b border-white/12 px-4 py-3.5">
          <Search size={18} className="flex-none text-secondary" />
          <input
            ref={inputRef}
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search songs, moods, India charts, or commands…"
            className="min-w-0 flex-1 bg-transparent type-body text-primary placeholder:text-tertiary focus:outline-none"
          />
          <kbd className="rounded-[6px] bg-quinary px-1.5 py-0.5 text-[11px] font-medium text-secondary">
            ESC
          </kbd>
          <button
            type="button"
            className="grid size-7 place-items-center rounded-full text-secondary hover:bg-quinary hover:text-primary"
            aria-label="Close command palette"
            onClick={() => setOpen(false)}
          >
            <X size={15} />
          </button>
        </div>

        <div className="max-h-[min(440px,55vh)] overflow-y-auto p-2">
          {filtered.length === 0 ? (
            <div className="flex flex-col items-center justify-center gap-1.5 py-10 text-center text-secondary">
              <Headphones size={22} className="opacity-60" />
              <p className="type-callout">No matching commands</p>
            </div>
          ) : (
            filtered.map((item, idx) => {
              const Icon = item.icon;
              const selected = idx === activeIndex;
              return (
                <button
                  key={item.id}
                  type="button"
                  onMouseEnter={() => setActiveIndex(idx)}
                  onClick={item.run}
                  className={`flex w-full items-center gap-3 rounded-[14px] px-3 py-2.5 text-left transition-colors ${
                    selected ? 'bg-quinary text-primary' : 'text-secondary hover:bg-quinary/60 hover:text-primary'
                  }`}
                >
                  <span
                    className={`grid size-8 flex-none place-items-center rounded-[10px] ${
                      selected ? 'bg-key/18 text-key' : 'bg-quaternary/60 text-secondary'
                    }`}
                  >
                    <Icon size={16} />
                  </span>
                  <span className="flex min-w-0 flex-1 flex-col">
                    <span className="truncate type-body-emphasized text-primary">{item.label}</span>
                    <span className="truncate type-caption-1 text-secondary">{item.detail}</span>
                  </span>
                  <span className="flex-none rounded-pill bg-quaternary/60 px-2 py-0.5 text-[10px] font-medium text-secondary">
                    {item.group}
                  </span>
                </button>
              );
            })
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
