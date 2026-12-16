// Registers <am-lyrics>.
import '@uimaxbai/am-lyrics/am-lyrics.js';
import { Check, ChevronDown, Languages, Minus, Settings2, Speech } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { PillLoader } from '@/components/PillLoader';
import { useCanvas } from '@/data/spotify/canvas';
import { desktop } from '@/desktop';
import { getBridge } from '@/extension/bridge';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { LyricClock } from '@/lyrics/clock';
import { onUngrantedChange, ungrantedOrigins } from '@/lyrics/http';
import type { LyricsResult, LyricsResultSource, SourceState } from '@/lyrics/repository';
import {
  adjustedLyricsPositionMs,
  adjustedLyricsSeekTargetSec,
  enabledSources,
  useLyricsSettings,
} from '@/lyrics/settings';
import { sourceById, type LyricsSourceId } from '@/lyrics/sources';
import { useLyrics, useLyricsUi } from '@/lyrics/useLyrics';
import { useIsDarkTheme } from '@/lib/usePageTint';
import { isWordSynced } from '@/lyrics/model';
import { parseTtml } from '@/lyrics/parse';
import { setKaraokeSingable, useKaraoke } from '@/playback/karaoke/store';
import { getAudio, getAudioOutputDelaySec, getPlayhead, isRemote, usePlayer } from '@/state/player';
import { KaraokeControl, KaraokeNote } from './KaraokeControl';
import { LyricsSettings } from './LyricsSettings';

type AmLyricsElement = HTMLElement & {
  currentTime: number;
  ttml?: string;
  interpolate: boolean;
  autoScroll: boolean;
  noBlur: boolean;
  highlightColor: string;
  fontFamily?: string;
  showRomanization: boolean;
  showTranslation: boolean;
  toggleRomanization: () => Promise<void>;
  toggleTranslation: () => Promise<void>;
  updateComplete?: Promise<unknown>;
};

/**
 * am-lyrics' own footer offers to fetch from its own providers; ours decide
 * (prompt §10.2). It stays in the layout, only unseen: am-lyrics measures its
 * scroll range to the footer, and `display: none` collapsed that range to zero,
 * so the lyrics never scrolled.
 */
const HIDE_FOOTER = '.lyrics-footer { visibility: hidden !important; pointer-events: none !important; }';

/**
 * The side panel and the full-screen player carry the pronounce and translate
 * controls in their own footer, so am-lyrics' header (and its download menu)
 * is hidden there.
 */
const HIDE_HEADER =
  '.lyrics-header { visibility: hidden !important; pointer-events: none !important; }';

/** The phone's lyric typeface (@font-face in styles/global.css), then the app's. */
const LYRIC_FONT = "'BitChord SF Pro Display', 'DM Sans', system-ui, sans-serif";

let lyricFont: Promise<void> | null = null;
let lyricFontLoaded = false;
let sharedLyricSheet: CSSStyleSheet | null = null;

/** Suppresses every residual line blur (including .scroll-exiting) while `no-blur` is active during transitions. */
const NO_BLUR = ':host([no-blur]) .lyrics-line { filter: none !important; }';

function getLyricSheet(): CSSStyleSheet {
  if (!sharedLyricSheet) {
    sharedLyricSheet = new CSSStyleSheet();
    sharedLyricSheet.replaceSync(HIDE_FOOTER + HIDE_HEADER + FAR_LINES + LIGHT_THEME + FULL_SIZE + NO_BLUR);
  }
  return sharedLyricSheet;
}

/**
 * Both weights, fetched once. am-lyrics measures its lines for the scroll and
 * the wipe, so it's only built once the face is in: built earlier, it laid
 * out in the fallback and then jumped when the font arrived. A slow network
 * gives up after 1.5 s and lets the fallback show.
 */
export function preloadLyricFont(): Promise<void> {
  lyricFont ??= Promise.race([
    Promise.all([document.fonts.load(`700 28px ${LYRIC_FONT}`), document.fonts.load(`400 28px ${LYRIC_FONT}`)]),
    new Promise((resolve) => setTimeout(resolve, 1500)),
  ])
    .catch(() => undefined)
    .then(() => {
      lyricFontLoaded = true;
    });
  return lyricFont;
}

function useLyricFont(): boolean {
  const [ready, setReady] = useState(lyricFontLoaded);
  useEffect(() => {
    if (!ready) void preloadLyricFont().then(() => setReady(true));
  }, [ready]);
  return ready;
}

/**
 * am-lyrics fades the four lines either side of the current one (0.7, 0.58,
 * 0.46) and leaves every line past them at its base 0.8, so the fifth line on
 * came back brighter. Those stay at the farthest step. Gaps keep their own
 * opacity, and the library's !important rules (scrolling by hand, unsynced
 * lyrics) still win.
 */
const FAR_LINES =
  ':host(:not([data-light])) .lyrics-line:not(.active):not(.pre-active):not(.lyrics-activest):not(.post-active-line):not(.next-active-line)' +
  ':not(.prev-2):not(.prev-3):not(.next-2):not(.next-3):not(.lyrics-gap) { opacity: 0.46; }';

/** Crisp light-mode palette (#222225 active, #B8B8BC / --lyrics-inactive inactive) for light panels. */
const LIGHT_THEME = `
  :host([data-light]) {
    --am-lyrics-highlight-color: #222225;
    --lyplus-lyrics-palette: #222225;
    --lyplus-text-primary: #222225;
    --lyplus-text-secondary: #8E8E93;
    --word-inactive-color: var(--lyrics-inactive, #B8B8BC);
    --am-lyrics-highlight-surface: rgba(34, 34, 37, 0.06);
  }
  :host([data-light]) .lyrics-line {
    opacity: 1 !important;
    color: var(--lyrics-inactive, #B8B8BC);
  }
  :host([data-light]) .lyrics-container:not(.is-unsynced) .lyrics-line:not(.active):not(.pre-active):not(.lyrics-gap) .lyrics-syllable.no-chars:not(.line-synced),
  :host([data-light]) .lyrics-container:not(.is-unsynced) .lyrics-line:not(.active):not(.pre-active):not(.lyrics-gap) .lyrics-syllable span.char {
    background-color: var(--lyrics-inactive, #B8B8BC) !important;
  }
  :host([data-light]) .lyrics-syllable.line-synced {
    opacity: 1 !important;
    color: var(--lyrics-inactive, #B8B8BC) !important;
  }
  :host([data-light]) .lyrics-line:is(.active, .pre-active) {
    opacity: 1 !important;
    color: #222225;
  }
  :host([data-light]) .lyrics-line:is(.active, .pre-active):not(.lyrics-gap) .lyrics-syllable.no-chars:not(.line-synced),
  :host([data-light]) .lyrics-line:is(.active, .pre-active):not(.lyrics-gap) .lyrics-syllable span.char {
    background-color: #8E8E93;
  }
  :host([data-light]) .lyrics-line:is(.active, .pre-active):not(.lyrics-gap) .lyrics-syllable.finished:not(.has-chars),
  :host([data-light]) .lyrics-line:is(.active, .pre-active):not(.lyrics-gap) .lyrics-syllable.finished span.char {
    background-color: #222225;
  }
  :host([data-light]) .lyrics-line:is(.active, .pre-active) .lyrics-syllable.line-synced {
    opacity: 1 !important;
    color: #222225 !important;
  }
  :host([data-light]) .lyrics-line:is(.active, .pre-active) .lyrics-syllable.line-synced span.char {
    background-image: none !important;
    background-color: #222225 !important;
  }
  :host([data-light]) .lyrics-line.active .char.native-motion[data-glow]:after {
    display: none !important;
  }
`;

/**
 * The full-screen player's sizing (report §7): its line size, set on the host
 * by breakpoint, replaces all three of am-lyrics' container tiers, and the
 * current line sits a third of the way down. Scoped to `data-full`, so the
 * side panel keeps the library's own sizes.
 */
const FULL_SIZE =
  ':host([data-full]) .lyrics-container { --lyplus-font-size-base: var(--bitchord-lyric-size, 34px);' +
  ' --am-lyrics-line-height: 1.2; --am-lyrics-line-spacing: calc(var(--bitchord-lyric-size, 34px) * 0.7);' +
  ' --lyrics-scroll-padding-top: 30%; --am-lyrics-inline-padding: 0px; }';

/**
 * am-lyrics, exactly as it is, fed our TTML and a steered clock (prompt §10.2).
 * The clock reads the media time each frame, stamps the reading with when it
 * was taken, and is told about every seek and track change: the "lyric clock
 * dates readings by sample time" lesson. No React state per frame: the time is
 * written straight onto the element.
 */
function LyricsView({
  ttml,
  full,
  trackId,
  paused = false,
  noBlur = false,
  hasCanvas = false,
  darkSurface = false,
}: {
  ttml: string;
  full: boolean;
  trackId?: string;
  paused?: boolean;
  noBlur?: boolean;
  hasCanvas?: boolean;
  darkSurface?: boolean;
}) {
  const host = useRef<HTMLDivElement>(null);
  const element = useRef<AmLyricsElement | null>(null);
  const appliedTtml = useRef<string | null>(null);
  const deck = usePlayer((s) => s.deck);
  const status = usePlayer((s) => s.status);
  const mixing = usePlayer((s) => s.mixing);
  const liveVideoId = usePlayer((s) => s.nowPlaying?.videoId);
  const videoId = trackId ?? liveVideoId;
  const offsetMs = useLyricsSettings((s) => s.offsetMs);
  const offsetRef = useRef(offsetMs);
  const offsetEpochRef = useRef(0);
  const [elReady, setElReady] = useState(false);
  const [romanization, setRomanization] = useState(false);
  const [translation, setTranslation] = useState(false);
  const isDarkTheme = useIsDarkTheme();
  // Keep light dark-text styling on the light frosted glass panel (`!isDarkTheme`) unless Canvas/fullscreen provides dark backing.
  const isLightPanel = !full && !hasCanvas && !darkSurface && !isDarkTheme;

  // Created by hand, with its TTML set before it's attached: am-lyrics starts
  // loading the moment it connects, and through React the properties arrive
  // a beat later, so its first load went to its own providers with no title
  // and finished after ours, wiping it.
  //
  // Importantly, do not mutate `currentTime` in the same Lit update batch as `ttml`:
  // am-lyrics skips `fetchLyrics()` inside `updated()` whenever `currentTime` also changed.
  useEffect(() => {
    const el = document.createElement('am-lyrics') as AmLyricsElement;
    const initialTtml = ttml;
    appliedTtml.current = initialTtml;
    el.ttml = initialTtml;
    el.interpolate = true;
    el.autoScroll = true;
    el.noBlur = noBlur;
    el.highlightColor = isLightPanel ? '#222225' : '#ffffff';
    el.fontFamily = LYRIC_FONT;
    el.className = 'block min-h-0 flex-1 overflow-hidden';
    el.toggleAttribute('data-full', full);
    el.toggleAttribute('data-light', isLightPanel);
    // Reveal after Lit's first render and sheet injection so the font size doesn't jump.
    if (full) {
      el.style.opacity = '0';
      el.style.transform = 'translate3d(18px, 0, 0)';
    }
    const onLineClick = (event: Event) => {
      const timestamp = (event as CustomEvent<{ timestamp: number }>).detail?.timestamp;
      if (typeof timestamp === 'number') {
        usePlayer.getState().seek(adjustedLyricsSeekTargetSec(timestamp, offsetRef.current));
      }
    };
    el.addEventListener('line-click', onLineClick);
    host.current?.append(el);
    element.current = el;
    const unmounted = new AbortController();
    let revealRaf = 0;
    const syncAndReveal = async () => {
      await Promise.resolve(el.updateComplete);
      await Promise.resolve(el.updateComplete);
      if (unmounted.signal.aborted) return;
      const root = el.shadowRoot;
      if (root) {
        const sheet = getLyricSheet();
        if (!root.adoptedStyleSheets.includes(sheet)) {
          root.adoptedStyleSheets = [...root.adoptedStyleSheets, sheet];
        }
        // The full-screen column fades its top edge, but am-lyrics' toolbar
        // (romanize, translate, download) sits at the top of the same scroller
        // until the lines push it away. The fade grows with the scroll instead,
        // so the toolbar is never under it.
        const scroller = root.querySelector('.lyrics-container');
        const target = host.current;
        if (full && scroller && target) {
          let lastFade = -1;
          const fade = () => {
            const px = Math.min(Math.round(scroller.scrollTop), 80);
            if (px === lastFade) return;
            lastFade = px;
            target.style.setProperty('--lyrics-top-fade', `${px}px`);
          };
          fade();
          scroller.addEventListener('scroll', fade, { passive: true, signal: unmounted.signal });
        }
      }
      if (unmounted.signal.aborted || appliedTtml.current !== initialTtml) return;
      const initialSec = Math.max(0, (getPlayhead()?.sec ?? getAudio()?.currentTime ?? 0) - getAudioOutputDelaySec());
      el.currentTime = adjustedLyricsPositionMs(Math.trunc(initialSec * 1000), offsetRef.current);
      setElReady(true);
      if (full) {
        revealRaf = requestAnimationFrame(() => {
          if (unmounted.signal.aborted) return;
          el.style.transition = 'opacity 0.24s ease-out, transform 0.36s var(--spring-soft)';
          el.style.opacity = '1';
          el.style.transform = 'translate3d(0px, 0px, 0px)';
        });
      }
    };
    void syncAndReveal();
    return () => {
      unmounted.abort();
      cancelAnimationFrame(revealRaf);
      el.removeEventListener('line-click', onLineClick);
      el.remove();
      element.current = null;
      appliedTtml.current = null;
      setElReady(false);
    };
    // Mounted once; a new provider's or track's TTML is handed over below.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const el = element.current;
    if (!el || appliedTtml.current === ttml) return;
    appliedTtml.current = ttml;
    let cancelled = false;
    // Pause time pushes while TTML updates so Lit never sees `ttml` and `currentTime` dirty together.
    setElReady(false);
    el.ttml = ttml;
    void (async () => {
      await Promise.resolve(el.updateComplete);
      await Promise.resolve(el.updateComplete);
      if (cancelled || element.current !== el) return;
      const rawMs = Math.trunc(Math.max(0, (getPlayhead()?.sec ?? getAudio()?.currentTime ?? 0) - getAudioOutputDelaySec()) * 1000);
      const ms = adjustedLyricsPositionMs(rawMs, offsetRef.current);
      // Force _onTimeChanged even when restarting at 0ms from a previous track at 0ms.
      if (el.currentTime === ms) el.currentTime = -1;
      el.currentTime = ms;
      setElReady(true);
    })();
    return () => {
      cancelled = true;
    };
  }, [ttml]);

  useEffect(() => {
    if (element.current) element.current.noBlur = noBlur;
  }, [noBlur]);

  useEffect(() => {
    const el = element.current;
    if (!el) return;
    el.toggleAttribute('data-light', isLightPanel);
    el.highlightColor = isLightPanel ? '#222225' : '#ffffff';
  }, [isLightPanel]);

  useEffect(() => {
    if (offsetRef.current !== offsetMs) {
      offsetRef.current = offsetMs;
      offsetEpochRef.current += 1;
    }
    const el = element.current;
    if (!elReady || paused || !el) return;
    const audio = getAudio();
    if (!audio || (audio.paused && !mixing)) {
      const sec = Math.max(0, (getPlayhead()?.sec ?? audio?.currentTime ?? 0) - getAudioOutputDelaySec());
      el.currentTime = adjustedLyricsPositionMs(Math.trunc(sec * 1000), offsetMs);
    }
  }, [offsetMs, elReady, paused, mixing]);

  useEffect(() => {
    const el = element.current;
    if (!elReady || paused || !el) return;
    const audio = getAudio();
    if (isRemote()) {
      // A phone is playing (BitChord Connect): follow its playhead, run on between its reports.
      const clock = new LyricClock(adjustedLyricsPositionMs((getPlayhead()?.sec ?? 0) * 1000, offsetRef.current));
      let frame = 0;
      const tick = () => {
        const now = performance.now();
        const ms = adjustedLyricsPositionMs(Math.trunc((getPlayhead()?.sec ?? 0) * 1000), offsetRef.current);
        el.currentTime = clock.frame(now, ms, now, offsetEpochRef.current);
        frame = requestAnimationFrame(tick);
      };
      frame = requestAnimationFrame(tick);
      return () => cancelAnimationFrame(frame);
    }
    if (!audio) {
      const held = getPlayhead();
      if (held) el.currentTime = adjustedLyricsPositionMs(Math.trunc(held.sec * 1000), offsetRef.current);
      return;
    }
    if (mixing) {
      // A loop mix plays the song from a deck while its element sits paused:
      // follow the mix's playhead, which loops and moves at the ramped tempo.
      // A loop's wrap (or the handover) is a jump on purpose, not drift to steer out.
      const start = getPlayhead()?.sec ?? audio.currentTime;
      const clock = new LyricClock(adjustedLyricsPositionMs(start * 1000, offsetRef.current));
      let discontinuity = 0;
      let last = start;
      let frame = 0;
      const tick = () => {
        const now = performance.now();
        const sec = getPlayhead()?.sec ?? last;
        if (sec < last - 0.15 || sec > last + 1) discontinuity++;
        last = sec;
        el.currentTime = clock.frame(
          now,
          adjustedLyricsPositionMs(Math.trunc(sec * 1000), offsetRef.current),
          now,
          discontinuity + offsetEpochRef.current,
        );
        frame = requestAnimationFrame(tick);
      };
      frame = requestAnimationFrame(tick);
      return () => cancelAnimationFrame(frame);
    }
    // What is heard: getPlayhead already holds back Karaoke's cut; the output (Bluetooth, mixer) adds its own delay.
    const initialAudibleSec = () => Math.max(0, (getPlayhead()?.sec ?? audio.currentTime) - getAudioOutputDelaySec());
    const clock = new LyricClock(adjustedLyricsPositionMs(initialAudibleSec() * 1000, offsetRef.current));
    let discontinuity = 0;
    let frame = 0;
    let last = initialAudibleSec();
    const tick = () => {
      const now = performance.now();
      const sec = initialAudibleSec();
      if (sec < last - 0.15 || sec > last + 1.2) discontinuity++;
      last = sec;
      // The reading and its stamp are taken together.
      el.currentTime = clock.frame(now, adjustedLyricsPositionMs(Math.trunc(sec * 1000), offsetRef.current), now, discontinuity + offsetEpochRef.current);
      frame = requestAnimationFrame(tick);
    };
    const hold = () => {
      cancelAnimationFrame(frame);
      const ms = adjustedLyricsPositionMs(initialAudibleSec() * 1000, offsetRef.current);
      clock.hold(ms, performance.now());
      el.currentTime = ms;
    };
    const resume = () => {
      cancelAnimationFrame(frame);
      clock.restart();
      frame = requestAnimationFrame(tick);
    };
    const onSeeking = () => {
      discontinuity++;
      if (getPlayhead()?.paused ?? audio.paused) hold();
    };
    audio.addEventListener('seeking', onSeeking);
    audio.addEventListener('seeked', onSeeking);
    audio.addEventListener('pause', hold);
    audio.addEventListener('play', resume);
    if (paused || (getPlayhead()?.paused ?? audio.paused)) hold();
    else resume();
    return () => {
      cancelAnimationFrame(frame);
      audio.removeEventListener('seeking', onSeeking);
      audio.removeEventListener('seeked', onSeeking);
      audio.removeEventListener('pause', hold);
      audio.removeEventListener('play', resume);
    };
  }, [elReady, deck, videoId, ttml, mixing, paused, status]);

  // The library toggles these on itself; read the property back after the call
  // so the buttons stay in step with what the lyrics are actually showing.
  const toggleRomanization = () => {
    const el = element.current;
    if (!el) return;
    void el.toggleRomanization();
    setRomanization(el.showRomanization);
  };
  const toggleTranslation = () => {
    const el = element.current;
    if (!el) return;
    void el.toggleTranslation();
    setTranslation(el.showTranslation);
  };

  // am-lyrics renders and scrolls itself; it only needs the space. Full screen fades it out at the top and bottom.
  return (
    <div className="relative flex min-h-0 flex-1">
      <div
        ref={host}
        className={
          full
            ? 'flex min-h-0 flex-1 [mask-image:linear-gradient(180deg,transparent,#000_var(--lyrics-top-fade,0px),#000_50%,transparent)]'
            : 'flex min-h-0 flex-1'
        }
      />
      {/* A floating glass capsule over the lines, revealed with the provider
          picker on hover; the same control in the side panel and full screen. */}
      <div className="liquid-glass pointer-events-none absolute bottom-4 left-1/2 z-10 flex -translate-x-1/2 items-center gap-1 rounded-pill p-1 opacity-0 scale-[0.98] transition-[opacity,scale] duration-200 ease-out group-hover/panel:pointer-events-auto group-hover/panel:opacity-100 group-hover/panel:scale-100 focus-within:pointer-events-auto focus-within:opacity-100 focus-within:scale-100">
        <button
          type="button"
          className={`grid size-9 place-items-center rounded-pill transition-[background-color,color,scale] active:scale-95 ${
            romanization ? 'bg-quinary text-primary' : 'text-secondary hover:bg-quinary hover:text-primary'
          }`}
          title="Pronounce"
          aria-label="Pronounce"
          aria-pressed={romanization}
          onClick={toggleRomanization}
        >
          <Speech size={17} />
        </button>
        <button
          type="button"
          className={`grid size-9 place-items-center rounded-pill transition-[background-color,color,scale] active:scale-95 ${
            translation ? 'bg-quinary text-primary' : 'text-secondary hover:bg-quinary hover:text-primary'
          }`}
          title="Translate"
          aria-label="Translate"
          aria-pressed={translation}
          onClick={toggleTranslation}
        >
          <Languages size={17} />
        </button>
      </div>
    </div>
  );
}

function useUngranted(): string[] {
  return useSyncExternalStore(onUngrantedChange, () => [...ungrantedOrigins].join(','), () => '')
    .split(',')
    .filter(Boolean);
}

const NO_STATES: Partial<Record<LyricsSourceId, SourceState>> = {};

/** The desktop window controls take the top 44px on Windows and Linux; keep the picker clear of them. */
const PANEL_TOP = desktop?.windowControls && desktop.platform !== 'darwin' ? 'top-11' : 'top-0';

/** The provider picker: which provider these lyrics are from, and the others' answers for this track. */
function ProviderPicker({
  current,
  full,
  videoId: trackId,
  flushTop = false,
  singable,
}: {
  current: LyricsResultSource | null;
  full: boolean;
  videoId?: string;
  flushTop?: boolean;
  singable: boolean;
}) {
  const liveVideoId = usePlayer((s) => s.nowPlaying?.videoId ?? '');
  const videoId = trackId ?? liveVideoId;
  const states = useLyricsUi((s) => s.states[videoId]) ?? NO_STATES;
  const picked = useLyricsUi((s) => s.picked[videoId]);
  const pick = useLyricsUi((s) => s.pick);
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [settings, setSettings] = useState(false);
  const close = useCallback(() => setAnchor(null), []);
  const label = current === 'local' ? 'Local Storage' : current ? sourceById(current)?.label : 'Lyrics';

  return (
    // Shown on hover: in full screen it sits quietly above the lines; in the
    // side panel it takes the old toolbar's place over the top of the lyrics.
    <div
      className={
        full
          ? 'flex items-center justify-between pb-1 opacity-0 transition-opacity duration-200 group-hover/panel:opacity-100 focus-within:opacity-100'
          : `pointer-events-none absolute inset-x-0 ${flushTop ? 'top-2' : PANEL_TOP} z-10 flex justify-center px-4 pt-1.5`
      }
    >
      <div
        className={
          full
            ? 'contents'
            : 'liquid-glass relative flex items-center gap-1 rounded-pill p-1 opacity-0 scale-[0.98] transition-[opacity,scale] duration-200 ease-out group-hover/panel:pointer-events-auto group-hover/panel:opacity-100 group-hover/panel:scale-100 focus-within:pointer-events-auto focus-within:opacity-100 focus-within:scale-100'
        }
      >
        <button
          className="inline-flex h-7 items-center gap-1 rounded-pill px-2.5 type-callout-emphasized text-secondary transition-colors hover:bg-quinary hover:text-primary"
          aria-haspopup="menu"
          onClick={(e) => setAnchor(e.currentTarget)}
        >
          <span>{label}</span>
          <ChevronDown size={14} />
        </button>
        <KaraokeControl singable={singable} />
        <button
          className="grid size-7 place-items-center rounded-pill text-secondary transition-colors hover:bg-quinary hover:text-primary"
          aria-label="Lyric settings"
          onClick={() => setSettings(true)}
        >
          <Settings2 size={16} />
        </button>
        {anchor && (
          <Menu anchor={anchor} placement="below-start" onClose={close} label="Lyrics provider">
            <MenuItem checked={!picked} onSelect={() => (close(), pick(videoId, null))}>
              Best available
            </MenuItem>
            <MenuSeparator />
            <MenuHeader>Providers</MenuHeader>
            {enabledSources().map((id) => {
              const state = states[id];
              return (
                <MenuItem
                  key={id}
                  checked={picked === id}
                  trailing={
                    state === 'pending' ? (
                      <PillLoader size={13} />
                    ) : state === 'found' ? (
                      <Check size={13} />
                    ) : state === 'missing' ? (
                      <Minus size={13} />
                    ) : undefined
                  }
                  onSelect={() => (close(), pick(videoId, id))}
                >
                  {sourceById(id)?.label}
                </MenuItem>
              );
            })}
            <MenuSeparator />
            <MenuItem onSelect={() => (close(), setSettings(true))}>Lyric Settings…</MenuItem>
          </Menu>
        )}
        {settings && <LyricsSettings onClose={() => setSettings(false)} />}
      </div>
    </div>
  );
}

function PermissionNotice({ origins }: { origins: string[] }) {
  const names = origins.map((o) => new URL(o).host.replace(/^www\./, ''));
  return (
    <div className="mx-4 my-1.5 flex items-center gap-2.5 rounded-[10px] bg-quinary px-2.5 py-2 type-callout text-secondary">
      <span>
        {names.slice(0, 2).join(', ')}
        {names.length > 2 ? ` and ${names.length - 2} more` : ''} need the extension’s permission.
      </span>
      <button
        className="flex-none type-callout-emphasized text-key"
        // The notice stays until the extension confirms the grant (checked when this tab comes back).
        onClick={() => void getBridge()?.call('lyrics.requestPermissions', { origins })}
      >
        Allow
      </button>
    </div>
  );
}

/**
 * The track's Spotify Canvas behind the lyrics, dimmed so they stay legible.
 * Muted and looping, it fades in once it can play and pauses with the music.
 *
 * The blur runs on a quarter-size video that is then scaled up 4×: a 3px blur
 * there reads as about 12px on screen for a sixteenth of the pixels, which is
 * what keeps a blurred, playing video cheap. The 5% overscan on each side
 * keeps the soft edges out of view.
 */
function CanvasBackdrop({ url }: { url: string }) {
  const video = useRef<HTMLVideoElement>(null);
  const [ready, setReady] = useState(false);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  useEffect(() => setReady(false), [url]);
  useEffect(() => {
    const el = video.current;
    if (!el || !ready) return;
    if (playing) void el.play().catch(() => undefined);
    else el.pause();
  }, [playing, ready]);
  return (
    <video
      ref={video}
      key={url}
      className="absolute top-[-5%] left-[-5%] -z-1 size-[27.5%] origin-[0_0] scale-400 object-cover opacity-0 blur-[3px] transition-opacity duration-600 [mask-image:linear-gradient(to_bottom,rgb(0_0_0/1),rgb(0_0_0/0.85))] data-ready:opacity-85"
      data-ready={ready || undefined}
      src={url}
      muted
      loop
      playsInline
      preload="auto"
      aria-hidden="true"
      onCanPlay={() => setReady(true)}
      onError={() => setReady(false)}
    />
  );
}

const panel = 'group/panel relative isolate flex min-h-0 flex-1 flex-col overflow-hidden';
// The full-screen player's column (report §7): lines 26px, then 30px from 980px, 36px from 1320px and 42px from 1680px.
const fullSizes =
  '[--bitchord-lyric-size:26px] min-[980px]:[--bitchord-lyric-size:30px] min-[1320px]:[--bitchord-lyric-size:36px] min-[1680px]:[--bitchord-lyric-size:42px]';

type CommittedLyrics = {
  videoId: string;
  result: LyricsResult | null | undefined;
  picked: LyricsSourceId | undefined;
};

/**
 * The lyrics, with their provider picker and empty states: the side panel
 * (report §7), and the right-hand column of the full-screen player, where the
 * lines are larger and the player's mesh stands in for the Canvas.
 */
export function LyricsPanel({
  variant = 'panel',
  deferMs = 0,
  paused = false,
  noBlur = false,
  darkSurface = false,
}: {
  variant?: 'panel' | 'full';
  deferMs?: number;
  paused?: boolean;
  noBlur?: boolean;
  /** Forces dark-glass styling inside the full-screen video overlay regardless of app light mode. */
  darkSurface?: boolean;
}) {
  const lyrics = useLyrics();
  const hasTrack = usePlayer((s) => s.nowPlaying !== null);
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? '');
  const status = usePlayer((s) => s.status);
  // A provider picked by hand that came back with nothing is named in the
  // empty state: the lyrics didn't go missing, this one provider hasn't got them.
  const picked = useLyricsUi((s) => s.picked[videoId]);
  const ungranted = useUngranted();
  const canvas = useCanvas();
  const fontReady = useLyricFont();
  const [mountReady, setMountReady] = useState(deferMs === 0);
  useEffect(() => {
    if (mountReady) return;
    const t = setTimeout(() => setMountReady(true), deferMs);
    return () => clearTimeout(t);
  }, [mountReady, deferMs]);
  const [committed, setCommitted] = useState<CommittedLyrics | null>(() =>
    hasTrack && videoId && status !== 'loading' ? { videoId, result: lyrics.data, picked } : null,
  );
  useEffect(() => {
    if (!hasTrack || !videoId) {
      setCommitted(null);
      return;
    }
    // Hold the previous song's lyrics while the next song is loading so the
    // switch happens together when playback starts.
    if (status === 'loading') return;
    setCommitted((prev) =>
      prev && prev.videoId === videoId && prev.result === lyrics.data && prev.picked === picked
        ? prev
        : { videoId, result: lyrics.data, picked },
    );
  }, [hasTrack, videoId, status, lyrics.data, picked]);

  const holdingPrevious =
    status === 'loading' &&
    committed !== null &&
    committed.videoId !== videoId &&
    Boolean(committed.result);
  const displayVideoId = holdingPrevious ? committed.videoId : videoId;
  const displayResult = holdingPrevious ? committed.result : lyrics.data;
  const displayPicked = holdingPrevious ? committed.picked : picked;
  const waitingForTrackOrLyrics =
    !holdingPrevious &&
    (status === 'loading' ||
      (lyrics.isPending && (lyrics.fetchStatus !== 'idle' || status !== 'error')) ||
      (lyrics.isFetching && !displayResult) ||
      (Boolean(displayResult) && !fontReady));
  const full = variant === 'full';
  // Karaoke is offered, and cuts, only where the playing song's lyrics are timed word by
  // word: not the previous song's, held on screen while this one loads.
  const singable = useMemo(
    () => !holdingPrevious && !!lyrics.data && parseTtml(lyrics.data.ttml).some(isWordSynced),
    [holdingPrevious, lyrics.data],
  );
  useEffect(() => setKaraokeSingable(singable ? videoId : null), [singable, videoId]);
  const isDarkTheme = useIsDarkTheme();
  const isLightPanel = !full && !canvas && !darkSurface && !isDarkTheme;
  const panelThemeClass = full
    ? ''
    : canvas || darkSurface
      ? '[--systemPrimary:#ffffffeb] [--systemSecondary:#ffffffa3] [--labelDivider:#ffffff1f]'
      : isDarkTheme
        ? ''
        : '[--systemPrimary:#222225] [--systemSecondary:#6e6e73] [--labelDivider:#0000001a] [--lyrics-inactive:color-mix(in_srgb,#222225_36%,transparent)]';
  const empty = full
    ? 'flex flex-1 flex-col items-center justify-center gap-2 px-6 text-center type-title-3 text-secondary'
    : 'flex flex-1 flex-col items-center justify-center gap-2 px-6 pb-20 text-center type-[400_12px/16px] text-secondary';
  const emptyTitle = full ? 'type-title-1-emphasized text-primary' : 'type-[600_12px/16px]';

  return (
    <div
      className={full ? `${panel} ${fullSizes}` : `${panel} ${panelThemeClass}`}
      style={full ? { contain: 'layout style' } : undefined}
      data-light-lyrics={isLightPanel ? '' : undefined}
    >
      {canvas && variant === 'panel' && !darkSurface && <CanvasBackdrop url={canvas} />}
      <ProviderPicker
        current={displayResult?.source ?? null}
        full={full}
        videoId={displayVideoId}
        flushTop={darkSurface}
        singable={singable}
      />
      <KaraokeNote singable={singable} />
      {/* Only worth raising when nothing was found: then the hosts behind the extension might have it. */}
      {!holdingPrevious && ungranted.length > 0 && !displayResult && !lyrics.isFetching && (
        <PermissionNotice origins={ungranted} />
      )}
      {!hasTrack ? (
        <div className={empty}>
          <p className={emptyTitle}>No lyrics available</p>
          <p>Play a song to see its lyrics here.</p>
        </div>
      ) : waitingForTrackOrLyrics ? (
        <div className={empty}>
          <PillLoader size={24} />
        </div>
      ) : displayResult ? (
        mountReady ? (
          <LyricsView
            ttml={displayResult.ttml}
            full={full}
            trackId={displayVideoId}
            paused={paused || holdingPrevious}
            noBlur={noBlur}
            hasCanvas={Boolean(canvas)}
            darkSurface={darkSurface}
          />
        ) : (
          <div className="min-h-0 flex-1" />
        )
      ) : displayPicked ? (
        <div className={empty}>
          <p className={emptyTitle}>Not on {sourceById(displayPicked)?.label ?? 'this provider'}</p>
          <p>This provider hasn’t got this song. Pick another, or Best available, in the list above.</p>
        </div>
      ) : (
        <div className={empty}>
          <p className={emptyTitle}>No lyrics available</p>
          <p>None of the lyric providers has this song. Try another in the list above.</p>
        </div>
      )}
    </div>
  );
}
