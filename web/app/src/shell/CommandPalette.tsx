import { CornerDownLeft, Search } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router';
import { startRadio } from '@/components/music/play';
import { hrefFor } from '@/components/music/links';
import { useLibraryPlaylists } from '@/data/music/queries';
import { useSpotifyPlaylists } from '@/data/spotify/queries';
import { desktop } from '@/lib/desktop';
import { useSound } from '@/playback/effects';
import { SMART_PLAYLISTS } from '@/state/history';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';

interface Command {
  id: string;
  title: string;
  group: 'Playback' | 'Go To' | 'Playlists' | 'Sound' | 'Window';
  keys?: string;
  run: () => void;
}

/** Subsequence match, scored: earlier, tighter and word-start hits rank higher. */
function score(text: string, query: string): number {
  const t = text.toLowerCase();
  const q = query.toLowerCase().trim();
  if (!q) return 1;
  if (t.startsWith(q)) return 1000 - t.length;
  const at = t.indexOf(q);
  if (at >= 0) return 800 - at - t.length / 10;
  let i = 0;
  let s = 0;
  let last = -1;
  for (const ch of q) {
    const found = t.indexOf(ch, i);
    if (found < 0) return 0;
    s += found === last + 1 ? 6 : 1;
    if (found === 0 || t[found - 1] === ' ') s += 4;
    last = found;
    i = found + 1;
  }
  return s;
}

/**
 * Ctrl+P: every action and place in one list, typed down to what you want.
 * Playback, pages, playlists, sound settings and window commands.
 */
export function CommandPalette() {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const input = useRef<HTMLInputElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const navigate = useNavigate();
  const library = useLibraryPlaylists();
  const spotify = useSpotifyPlaylists();

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key.toLowerCase() === 'p') {
        e.preventDefault();
        setOpen((o) => !o);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  useEffect(() => {
    if (open) {
      setQuery('');
      setActive(0);
      requestAnimationFrame(() => input.current?.focus());
    }
  }, [open]);

  const commands = useMemo<Command[]>(() => {
    if (!open) return [];
    const p = usePlayer.getState();
    const s = useSound.getState();
    const go = (title: string, to: string, keys?: string): Command => ({ id: `go:${to}`, title, group: 'Go To', keys, run: () => navigate(to) });
    const now = p.queue[p.index]?.track;
    const out: Command[] = [
      { id: 'toggle', title: p.status === 'playing' ? 'Pause' : 'Play', group: 'Playback', keys: 'Space', run: () => p.togglePlay() },
      { id: 'next', title: 'Next Song', group: 'Playback', run: () => p.next() },
      { id: 'prev', title: 'Previous Song', group: 'Playback', run: () => p.previous() },
      { id: 'shuffle', title: p.shuffle ? 'Turn Shuffle Off' : 'Turn Shuffle On', group: 'Playback', run: () => p.toggleShuffle() },
      { id: 'repeat', title: `Repeat: ${p.repeat === 'off' ? 'All' : p.repeat === 'all' ? 'One' : 'Off'}`, group: 'Playback', run: () => p.cycleRepeat() },
      { id: 'mute', title: p.muted ? 'Unmute' : 'Mute', group: 'Playback', run: () => p.toggleMute() },
      ...(now ? [{ id: 'radio', title: `Start Radio from “${now.title}”`, group: 'Playback' as const, run: () => void startRadio(now) }] : []),
      { id: 'full', title: 'Open Now Playing', group: 'Window', run: () => useUi.getState().setFullScreen(true) },
      { id: 'lyrics', title: 'Show Lyrics', group: 'Window', run: () => useUi.getState().toggleSidePanel('lyrics') },
      { id: 'upnext', title: 'Show Up Next', group: 'Window', run: () => useUi.getState().toggleSidePanel('up-next') },
      { id: 'sidebar', title: useUi.getState().sidebarCollapsed ? 'Show Sidebar' : 'Hide Sidebar', group: 'Window', keys: 'Ctrl \\', run: () => useUi.getState().toggleSidebar() },
      ...(desktop
        ? [
            { id: 'mini', title: 'Open Mini Player', group: 'Window' as const, keys: 'Ctrl Alt M', run: () => desktop?.miniPlayer() },
            { id: 'lyricsOverlay', title: 'Show Desktop Lyrics', group: 'Window' as const, run: () => desktop?.lyricsOverlay?.() },
            { id: 'sleep30', title: 'Sleep Timer: 30 Minutes', group: 'Playback' as const, run: () => void desktop?.setSleep(30) },
            { id: 'sleepOff', title: 'Sleep Timer: Off', group: 'Playback' as const, run: () => void desktop?.setSleep(0) },
          ]
        : []),
      { id: 'eq', title: s.eqOn ? 'Turn Equalizer Off' : 'Turn Equalizer On', group: 'Sound', run: () => s.setEq(!s.eqOn) },
      { id: 'spatial', title: s.spatial ? 'Turn Spatial Audio Off' : 'Turn Spatial Audio On', group: 'Sound', run: () => s.setSpatial(!s.spatial) },
      { id: 'check', title: s.soundCheck ? 'Turn Sound Check Off' : 'Turn Sound Check On', group: 'Sound', run: () => s.setSoundCheck(!s.soundCheck) },
      ...['Flat', 'Bass Booster', 'Vocal Booster', 'Late Night', 'Rock', 'Electronic'].map((name) => ({
        id: `preset:${name}`,
        title: `Equalizer: ${name}`,
        group: 'Sound' as const,
        run: () => s.setPreset(name),
      })),
      go('Home', '/home'),
      go('New', '/new'),
      go('Search', '/search', 'Ctrl K'),
      go('Recently Played', '/smart/history'),
      go('Downloaded', '/downloads'),
      go('Smart Playlists', '/smart'),
      go('Equalizer & Sound', '/settings/sound'),
      go('Appearance', '/settings/appearance'),
      go('Settings', '/settings'),
      go('Listen Together', '/settings/listen-together'),
      ...SMART_PLAYLISTS.map((sp) => go(sp.title, `/smart/${sp.id}`)),
      ...(library.data ?? []).map((pl) => ({ id: `yt:${pl.id}`, title: pl.title, group: 'Playlists' as const, run: () => navigate(hrefFor(pl) ?? '/library/playlists') })),
      ...(spotify.data ?? []).map((pl) => ({
        id: `sp:${pl.id}`,
        title: pl.name,
        group: 'Playlists' as const,
        run: () => navigate(`/spotify/playlist/${encodeURIComponent(pl.id)}`),
      })),
    ];
    return out;
  }, [open, navigate, library.data, spotify.data]);

  const results = useMemo(
    () =>
      commands
        .map((c) => ({ c, s: score(`${c.title} ${c.group}`, query) }))
        .filter((r) => r.s > 0)
        .sort((a, b) => b.s - a.s)
        .slice(0, 60)
        .map((r) => r.c),
    [commands, query],
  );

  useEffect(() => {
    list.current?.querySelector('[data-active]')?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  if (!open) return null;
  const run = (c: Command | undefined) => {
    if (!c) return;
    setOpen(false);
    c.run();
  };

  return (
    <div className="palette-scrim fixed inset-0 z-(--z-contextual-menus) flex justify-center pt-[12vh]" onMouseDown={() => setOpen(false)}>
      <div className="palette w-[min(620px,calc(100vw-32px))] self-start overflow-hidden" role="dialog" aria-label="Command Palette" onMouseDown={(e) => e.stopPropagation()}>
        <div className="flex h-13 items-center gap-3 px-4">
          <Search size={18} strokeWidth={2.2} className="flex-none text-secondary" />
          <input
            ref={input}
            value={query}
            onChange={(e) => {
              setQuery(e.currentTarget.value);
              setActive(0);
            }}
            onKeyDown={(e) => {
              if (e.key === 'ArrowDown') {
                e.preventDefault();
                setActive((i) => Math.min(i + 1, results.length - 1));
              } else if (e.key === 'ArrowUp') {
                e.preventDefault();
                setActive((i) => Math.max(i - 1, 0));
              } else if (e.key === 'Enter') {
                e.preventDefault();
                run(results[active]);
              } else if (e.key === 'Escape') setOpen(false);
            }}
            placeholder="Type a command, page or playlist"
            className="title-search-input h-full min-w-0 flex-1 type-[400_18px/24px] placeholder:text-tertiary"
            spellCheck={false}
            aria-label="Command"
          />
          <kbd className="title-kbd">Esc</kbd>
        </div>
        <ul ref={list} className="max-h-[min(440px,60vh)] overflow-y-auto border-t-[0.5px] border-[rgb(128_128_128/0.25)] p-1.5" role="listbox">
          {results.length === 0 && <li className="search-pop-empty">No matches</li>}
          {results.map((c, i) => (
            <li
              key={c.id}
              role="option"
              aria-selected={i === active}
              data-active={i === active || undefined}
              className="search-pop-row"
              onMouseEnter={() => setActive(i)}
              onClick={() => run(c)}
            >
              <span className="min-w-0 flex-1 truncate">{c.title}</span>
              {c.keys && <kbd className="title-kbd">{c.keys}</kbd>}
              <span className="search-pop-sub w-20 text-right">{c.group}</span>
              {i === active && <CornerDownLeft size={13} className="opacity-70" />}
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}
