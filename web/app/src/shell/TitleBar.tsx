import { ChevronLeft, ChevronRight, Clock, CornerDownLeft, Search, X } from 'lucide-react';
import { useEffect, useId, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { Artwork } from '@/components/music/Artwork';
import { hrefFor } from '@/components/music/links';
import { playTrack } from '@/components/music/play';
import { useSuggestions } from '@/data/music/queries';
import type { MusicItem } from '@/data/music/types';
import { desktop } from '@/lib/desktop';
import { SidebarToggle } from './Sidebar';

const RECENT_KEY = 'bitchord:recent-searches';
const RECENT_MAX = 6;

function loadRecent(): string[] {
  try {
    const saved = JSON.parse(localStorage.getItem(RECENT_KEY) ?? '[]');
    return Array.isArray(saved) ? saved.filter((q): q is string => typeof q === 'string').slice(0, RECENT_MAX) : [];
  } catch {
    return [];
  }
}

function remember(query: string): string[] {
  const next = [query, ...loadRecent().filter((q) => q.toLocaleLowerCase() !== query.toLocaleLowerCase())].slice(0, RECENT_MAX);
  localStorage.setItem(RECENT_KEY, JSON.stringify(next));
  return next;
}

type Option =
  | { kind: 'recent'; text: string }
  | { kind: 'query'; text: string; typed: string; rest: string }
  | { kind: 'item'; item: MusicItem };

const KIND: Record<MusicItem['kind'], string> = {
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

/**
 * The title bar's search, like Spotlight: recent searches when empty, then
 * completions and top hits with artwork as you type. Arrow keys move, Enter
 * picks, Escape closes; Ctrl+K or Ctrl+L focus it from anywhere.
 */
function TitleSearch() {
  const navigate = useNavigate();
  const location = useLocation();
  const [query, setQuery] = useState('');
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
  const [recent, setRecent] = useState(loadRecent);
  const input = useRef<HTMLInputElement>(null);
  const listId = useId();
  const typed = query.trim();
  const suggestions = useSuggestions(open ? query : '');

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && (e.key === 'k' || e.key === 'l')) {
        e.preventDefault();
        input.current?.focus();
        input.current?.select();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  useEffect(() => {
    if (location.pathname === '/search') setQuery(new URLSearchParams(location.search).get('q') ?? '');
    setOpen(false);
  }, [location]);

  const options: Option[] = typed
    ? [
        ...(suggestions.data?.queries ?? []).slice(0, 4).map((q) => ({ kind: 'query' as const, ...q })),
        ...(suggestions.data?.items ?? []).slice(0, 5).map((item) => ({ kind: 'item' as const, item })),
      ]
    : recent.map((text) => ({ kind: 'recent' as const, text }));
  const firstItem = options.findIndex((o) => o.kind === 'item');
  const show = open;

  const search = (text: string) => {
    const q = text.trim();
    if (q) setRecent(remember(q));
    setQuery(q);
    navigate(q ? `/search?q=${encodeURIComponent(q)}` : '/search');
    setOpen(false);
    input.current?.blur();
  };

  const pick = (option: Option | undefined) => {
    if (!option) return search(query);
    if (option.kind !== 'item') return search(option.text);
    if (typed) setRecent(remember(typed));
    setOpen(false);
    input.current?.blur();
    const href = hrefFor(option.item);
    if (href) navigate(href);
    else playTrack(option.item);
  };

  return (
    <div className="relative w-full [-webkit-app-region:no-drag]">
      <form
        className="title-search flex h-[30px] w-full items-center gap-2 ps-3 pe-1.5"
        data-open={show || undefined}
        role="search"
        onSubmit={(e) => {
          e.preventDefault();
          pick(active >= 0 ? options[active] : undefined);
        }}
      >
        <Search size={14} strokeWidth={2.4} className="flex-none text-tertiary" />
        <input
          ref={input}
          value={query}
          onChange={(e) => {
            setQuery(e.currentTarget.value);
            setOpen(true);
            setActive(-1);
          }}
          onFocus={() => setOpen(true)}
          onBlur={() => setTimeout(() => setOpen(false), 120)}
          onKeyDown={(e) => {
            if (e.key === 'ArrowDown') {
              e.preventDefault();
              setActive((i) => Math.min(i + 1, options.length - 1));
            } else if (e.key === 'ArrowUp') {
              e.preventDefault();
              setActive((i) => Math.max(i - 1, -1));
            } else if (e.key === 'Escape') {
              if (query) setQuery('');
              else input.current?.blur();
              setOpen(false);
            }
          }}
          placeholder="Search songs, artists, albums"
          aria-label="Search songs, artists, albums"
          role="combobox"
          aria-expanded={show}
          aria-controls={listId}
          aria-activedescendant={active >= 0 ? `${listId}-${active}` : undefined}
          className="title-search-input h-full min-w-0 flex-1 type-body placeholder:text-tertiary"
          spellCheck={false}
          autoComplete="off"
        />
        {query ? (
          <button
            type="button"
            className="grid size-[18px] flex-none place-items-center rounded-full bg-[rgb(128_128_128/0.35)] text-(--pageBG) hover:bg-[rgb(128_128_128/0.55)]"
            aria-label="Clear"
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => {
              setQuery('');
              setActive(-1);
              input.current?.focus();
            }}
          >
            <X size={11} strokeWidth={3.2} />
          </button>
        ) : (
          <kbd className="title-kbd">Ctrl K</kbd>
        )}
      </form>

      {show && (
        <div className="search-pop absolute top-[calc(100%+8px)] left-1/2 z-(--z-contextual-menus) w-[min(520px,calc(100vw-24px))] -translate-x-1/2">
          <ul id={listId} role="listbox" className="max-h-[min(520px,70vh)] overflow-y-auto p-1.5">
            {!typed && recent.length > 0 && (
              <li className="search-pop-head" role="presentation">
                <span>Recent Searches</span>
                <button
                  className="search-pop-clear"
                  onMouseDown={(e) => e.preventDefault()}
                  onClick={() => {
                    localStorage.removeItem(RECENT_KEY);
                    setRecent([]);
                  }}
                >
                  Clear
                </button>
              </li>
            )}
            {typed && options.length === 0 && (
              <li className="search-pop-empty" role="presentation">
                {suggestions.isFetching ? 'Searching…' : 'Press Enter to search'}
              </li>
            )}
            {options.map((option, i) => (
              <Row
                key={option.kind === 'item' ? `i-${option.item.id}` : `${option.kind}-${option.text}`}
                id={`${listId}-${i}`}
                option={option}
                active={i === active}
                heading={i === firstItem ? 'Top Results' : undefined}
                onHover={() => setActive(i)}
                onPick={() => pick(option)}
              />
            ))}
            {typed && (
              <li
                id={`${listId}-all`}
                role="option"
                aria-selected={false}
                className="search-pop-row search-pop-all"
                onMouseDown={(e) => e.preventDefault()}
                onClick={() => search(query)}
              >
                <Search size={14} strokeWidth={2.4} />
                <span className="min-w-0 flex-1 truncate">
                  See all results for “<b>{typed}</b>”
                </span>
                <CornerDownLeft size={13} strokeWidth={2.2} className="opacity-60" />
              </li>
            )}
            {!typed && recent.length === 0 && (
              <li className="search-pop-empty" role="presentation">
                Search for songs, artists, albums, playlists and lyrics.
              </li>
            )}
          </ul>
        </div>
      )}
    </div>
  );
}

function Row({
  id,
  option,
  active,
  heading,
  onHover,
  onPick,
}: {
  id: string;
  option: Option;
  active: boolean;
  heading?: string;
  onHover: () => void;
  onPick: () => void;
}) {
  return (
    <>
      {heading && (
        <li className="search-pop-head" role="presentation">
          <span>{heading}</span>
        </li>
      )}
      <li
        id={id}
        role="option"
        aria-selected={active}
        data-active={active || undefined}
        className={`search-pop-row ${option.kind === 'item' ? 'search-pop-item' : ''}`}
        onMouseDown={(e) => e.preventDefault()}
        onMouseEnter={onHover}
        onClick={onPick}
      >
        {option.kind === 'recent' && (
          <>
            <Clock size={14} strokeWidth={2.2} className="flex-none opacity-60" />
            <span className="min-w-0 flex-1 truncate">{option.text}</span>
          </>
        )}
        {option.kind === 'query' && (
          <>
            <Search size={14} strokeWidth={2.4} className="flex-none opacity-60" />
            <span className="min-w-0 flex-1 truncate">
              <b>{option.typed}</b>
              <span className="opacity-70">{option.rest}</span>
            </span>
          </>
        )}
        {option.kind === 'item' && (
          <>
            <div className="w-9 flex-none">
              <Artwork
                src={option.item.thumbnail}
                displayWidth={36}
                radius={option.item.kind === 'artist' ? '50%' : '6px'}
              />
            </div>
            <div className="flex min-w-0 flex-1 flex-col">
              <span className="truncate">{option.item.title}</span>
              <span className="search-pop-sub truncate">
                {[KIND[option.item.kind], option.item.subtitle].filter(Boolean).join(' · ')}
              </span>
            </div>
          </>
        )}
      </li>
    </>
  );
}

/**
 * The desktop window's own title bar: a clear strip the window is dragged
 * by, with the sidebar toggle, back/forward and the search field in the
 * middle. Windows draws its caption buttons over the right end
 * (titleBarOverlay); the `titlebar-area-*` env() values keep the content
 * clear of them.
 */
export function TitleBar() {
  const navigate = useNavigate();
  if (!desktop) return null;

  const nav =
    'grid size-7 place-items-center rounded-full text-secondary transition-[background-color,color,transform] duration-200 hover:bg-(--tb-hover) hover:text-primary active:scale-90 [-webkit-app-region:no-drag]';
  return (
    <header
      className="title-bar relative z-(--z-web-chrome) grid h-10 grid-cols-[1fr_minmax(0,480px)_1fr] items-center gap-3 ps-3 [-webkit-app-region:drag]"
      onDoubleClick={(e) => e.target === e.currentTarget && desktop?.windowAction('maximize')}
    >
      <div className="flex items-center gap-0.5">
        <SidebarToggle className="me-1 [-webkit-app-region:no-drag] hover:bg-(--tb-hover)" />
        <button className={nav} aria-label="Back" onClick={() => navigate(-1)}>
          <ChevronLeft size={18} strokeWidth={2.2} />
        </button>
        <button className={nav} aria-label="Forward" onClick={() => navigate(1)}>
          <ChevronRight size={18} strokeWidth={2.2} />
        </button>
      </div>
      <TitleSearch />
      <div aria-hidden />
    </header>
  );
}
