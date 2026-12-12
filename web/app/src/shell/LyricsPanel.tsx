// Registers <am-lyrics>.
import '@uimaxbai/am-lyrics/am-lyrics.js';
import { Check, ChevronDown, Download, ImageDown, Languages, MicOff, Minus, RotateCcw, Settings2, Speech, Timer } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { PillLoader } from '@/components/PillLoader';
import { useCanvas } from '@/data/spotify/canvas';
import { desktop } from '@/desktop';
import { getBridge } from '@/extension/bridge';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { sizedArtwork } from '@/lib/artwork';
import { LyricClock } from '@/lyrics/clock';
import { onUngrantedChange, ungrantedOrigins } from '@/lyrics/http';
import { exportLrc, useLyricsOverrides, type TappedLine } from '@/lyrics/localOverrides';
import { isGap, type LyricLine } from '@/lyrics/model';
import { detectLyricsBucket, rankEnabledSources } from '@/lyrics/providerRanker';
import type { LyricsResult, LyricsSyncMode, SourceState } from '@/lyrics/repository';
import { enabledSources, useLyricsSettings } from '@/lyrics/settings';
import { sourceById, type LyricsSourceId } from '@/lyrics/sources';
import { hasIndicScript, romanizeLines } from '@/lyrics/transliterate';
import { mergeTranslatedLines, translateLines } from '@/lyrics/translation';
import { writeTtml } from '@/lyrics/ttml';
import { useLyrics, useLyricsUi } from '@/lyrics/useLyrics';
import { useIsDarkTheme } from '@/lib/usePageTint';
import { getAudio, getPlayhead, usePlayer } from '@/state/player';
import { toast } from '@/state/toast';
import { LyricsSettings } from './LyricsSettings';
import { NoLyricsView } from './NoLyricsView';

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
const HIDE_FOOTER =
  '.lyrics-footer { visibility: hidden !important; pointer-events: none !important; }' +
  ' .lyrics-container { padding-bottom: 84px !important; }';

/**
 * The side panel and the full-screen player carry the pronounce and translate
 * controls in their own footer, so am-lyrics' header (and its download menu)
 * is hidden there.
 */
const HIDE_HEADER =
  '.lyrics-header { visibility: hidden !important; pointer-events: none !important; }';

/** The phone's lyric typeface (@font-face in styles/global.css), then Indic/CJK system faces. */
const LYRIC_FONT =
  "'BitChord SF Pro Display', 'DM Sans', 'Kohinoor Devanagari', 'Kohinoor Bangla', 'PingFang SC', 'Apple SD Gothic Neo', system-ui, sans-serif";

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
  ' --lyrics-scroll-padding-top: 24%; --am-lyrics-inline-padding: 0px; }';

/**
 * am-lyrics, exactly as it is, fed our TTML and a steered clock (prompt §10.2).
 * The clock reads the media time each frame, stamps the reading with when it
 * was taken, and is told about every seek and track change: the "lyric clock
 * dates readings by sample time" lesson. No React state per frame: the time is
 * written straight onto the element.
 */
function syncBadgeText(mode?: LyricsSyncMode): string | null {
  switch (mode) {
    case 'synthesized-word':
      return 'Word-est.';
    case 'aligned-plain':
      return 'Auto-synced';
    case 'user-tapped':
      return 'Custom';
    case 'plain':
      return 'Unsynced';
    default:
      return null;
  }
}

function LyricsView({
  ttml,
  lines,
  syncMode,
  full,
  trackId,
  paused = false,
  noBlur = false,
  hasCanvas = false,
  darkSurface = false,
  canRomanize = false,
  romanized = false,
  onToggleRomanize,
  translated = false,
  translating = false,
  onToggleTranslate,
}: {
  ttml: string;
  lines?: readonly LyricLine[];
  syncMode?: LyricsSyncMode;
  full: boolean;
  trackId?: string;
  paused?: boolean;
  noBlur?: boolean;
  hasCanvas?: boolean;
  darkSurface?: boolean;
  canRomanize?: boolean;
  romanized?: boolean;
  onToggleRomanize?: () => void;
  translated?: boolean;
  translating?: boolean;
  onToggleTranslate?: () => void;
}) {
  const host = useRef<HTMLDivElement>(null);
  const element = useRef<AmLyricsElement | null>(null);
  const appliedTtml = useRef<string | null>(null);
  const deck = usePlayer((s) => s.deck);
  const status = usePlayer((s) => s.status);
  const mixing = usePlayer((s) => s.mixing);
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const liveVideoId = nowPlaying?.videoId;
  const vocalReduction = usePlayer((s) => s.vocalReduction);
  const setVocalReduction = usePlayer.getState().setVocalReduction;
  const videoId = trackId ?? liveVideoId;
  const [elReady, setElReady] = useState(false);
  const [romanization, setRomanization] = useState(false);
  const [translation, setTranslation] = useState(false);
  const [syncOpen, setSyncOpen] = useState(false);
  const [tapping, setTapping] = useState(false);
  const [tapped, setTapped] = useState<TappedLine[]>([]);
  const offsetMs = useLyricsOverrides((s) => (videoId ? (s.offsets[videoId] ?? 0) : 0));
  const hasTapped = useLyricsOverrides((s) => Boolean(videoId && s.tapped[videoId]));
  const nudgeOffset = useLyricsOverrides((s) => s.nudgeOffset);
  const setOffset = useLyricsOverrides((s) => s.setOffset);
  const saveTappedLines = useLyricsOverrides((s) => s.saveTappedLines);
  const clearOverride = useLyricsOverrides((s) => s.clearOverride);
  const plainLines = useMemo(() => (lines ?? []).filter((l) => !isGap(l) && l.text.trim()), [lines]);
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
      if (typeof timestamp === 'number') usePlayer.getState().seek(timestamp / 1000);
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
      const initialSec = getPlayhead()?.sec ?? getAudio()?.currentTime ?? 0;
      el.currentTime = Math.trunc(initialSec * 1000);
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
      const ms = Math.trunc((getPlayhead()?.sec ?? getAudio()?.currentTime ?? 0) * 1000);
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
    const el = element.current;
    if (!elReady || paused || !el) return;
    const audio = getAudio();
    if (!audio) {
      const held = getPlayhead();
      if (held) el.currentTime = Math.trunc(held.sec * 1000);
      return;
    }
    if (mixing) {
      // A loop mix plays the song from a deck while its element sits paused:
      // follow the mix's playhead, which loops and moves at the ramped tempo.
      // A loop's wrap (or the handover) is a jump on purpose, not drift to steer out.
      const start = getPlayhead()?.sec ?? audio.currentTime;
      const clock = new LyricClock(start * 1000);
      let discontinuity = 0;
      let last = start;
      let frame = 0;
      const tick = () => {
        const now = performance.now();
        const sec = getPlayhead()?.sec ?? last;
        if (sec < last - 0.15 || sec > last + 1) discontinuity++;
        last = sec;
        el.currentTime = clock.frame(now, Math.trunc(sec * 1000), now, discontinuity);
        frame = requestAnimationFrame(tick);
      };
      frame = requestAnimationFrame(tick);
      return () => cancelAnimationFrame(frame);
    }
    const clock = new LyricClock(audio.currentTime * 1000);
    let discontinuity = 0;
    let frame = 0;
    const tick = () => {
      const now = performance.now();
      // The reading and its stamp are taken together.
      el.currentTime = clock.frame(now, Math.trunc(audio.currentTime * 1000), now, discontinuity);
      frame = requestAnimationFrame(tick);
    };
    const hold = () => {
      cancelAnimationFrame(frame);
      const ms = audio.currentTime * 1000;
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
      if (audio.paused) hold();
    };
    audio.addEventListener('seeking', onSeeking);
    audio.addEventListener('seeked', onSeeking);
    audio.addEventListener('pause', hold);
    audio.addEventListener('play', resume);
    if (audio.paused) hold();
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

  useEffect(() => {
    setTapping(false);
    setTapped([]);
  }, [videoId]);

  const stampNextLine = useCallback(() => {
    if (tapped.length >= plainLines.length) return;
    const targetLine = plainLines[tapped.length];
    if (!targetLine) return;
    const ms = Math.max(0, Math.round((getPlayhead()?.sec ?? getAudio()?.currentTime ?? 0) * 1000));
    setTapped((prev) => [...prev, { timeMs: ms, text: targetLine.text }]);
  }, [plainLines, tapped.length]);

  useEffect(() => {
    if (!tapping) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.code === 'Space') {
        e.preventDefault();
        e.stopPropagation();
        stampNextLine();
      } else if (e.code === 'Escape') {
        e.preventDefault();
        setTapping(false);
        setTapped([]);
      }
    };
    window.addEventListener('keydown', onKeyDown, true);
    return () => window.removeEventListener('keydown', onKeyDown, true);
  }, [tapping, stampNextLine]);

  const handleExportLrc = useCallback(() => {
    if (!lines?.length) {
      toast('No lyric lines to export');
      return;
    }
    const content = exportLrc(lines, { title: nowPlaying?.title, artist: nowPlaying?.artist });
    const blob = new Blob([content], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const safeTitle = (nowPlaying?.title ?? 'lyrics').replace(/[\\/:*?"<>|]/g, '').trim() || 'lyrics';
    a.href = url;
    a.download = `${safeTitle}.lrc`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 5000);
    toast('LRC file downloaded');
  }, [lines, nowPlaying?.artist, nowPlaying?.title]);

  const handleSaveLyricCard = useCallback(async () => {
    const root = element.current?.shadowRoot;
    const allLines = root ? Array.from(root.querySelectorAll<HTMLElement>('.lyrics-line:not(.lyrics-gap)')) : [];
    const activeIdx = allLines.findIndex(
      (n) => n.classList.contains('active') || n.classList.contains('lyrics-activest') || n.classList.contains('pre-active'),
    );
    const picked =
      activeIdx >= 0
        ? allLines.slice(activeIdx, activeIdx + 3)
        : allLines.slice(0, 2);
    const quoteLines = picked
      .map((n) => n.textContent?.replace(/\s+/g, ' ').trim() ?? '')
      .filter(Boolean);
    if (!quoteLines.length) {
      toast('No lyric lines visible yet');
      return;
    }

    const canvas = document.createElement('canvas');
    const W = 1080;
    const H = 1350;
    canvas.width = W;
    canvas.height = H;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    // Rich dark background gradient
    const bg = ctx.createLinearGradient(0, 0, W, H);
    bg.addColorStop(0, '#161822');
    bg.addColorStop(0.55, '#1d1b29');
    bg.addColorStop(1, '#0b0c10');
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, W, H);

    // Optional blurred artwork backdrop + crisp cover thumbnail
    let loadedArt: HTMLImageElement | null = null;
    if (nowPlaying?.artworkUrl) {
      loadedArt = await new Promise<HTMLImageElement | null>((resolve) => {
        const img = new Image();
        img.crossOrigin = 'anonymous';
        const t = setTimeout(() => resolve(null), 1500);
        img.onload = () => {
          clearTimeout(t);
          resolve(img);
        };
        img.onerror = () => {
          clearTimeout(t);
          resolve(null);
        };
        img.src = sizedArtwork(nowPlaying.artworkUrl!, 512);
      });
    }

    if (loadedArt) {
      ctx.save();
      ctx.globalAlpha = 0.28;
      ctx.filter = 'blur(56px) saturate(1.6)';
      ctx.drawImage(loadedArt, -80, -80, W + 160, H + 160);
      ctx.restore();

      const scrim = ctx.createLinearGradient(0, 0, 0, H);
      scrim.addColorStop(0, 'rgba(10,11,16,0.45)');
      scrim.addColorStop(1, 'rgba(10,11,16,0.82)');
      ctx.fillStyle = scrim;
      ctx.fillRect(0, 0, W, H);
    }

    const pad = 88;
    // Header: artwork + track/artist
    if (loadedArt) {
      ctx.save();
      ctx.beginPath();
      ctx.roundRect(pad, pad, 112, 112, 18);
      ctx.clip();
      ctx.drawImage(loadedArt, pad, pad, 112, 112);
      ctx.restore();
    }
    const textX = loadedArt ? pad + 140 : pad;
    ctx.fillStyle = 'rgba(255,255,255,0.96)';
    ctx.font = '700 34px "BitChord SF Pro Display", system-ui, sans-serif';
    ctx.fillText((nowPlaying?.title ?? 'BitChord').slice(0, 34), textX, pad + 48);
    ctx.fillStyle = 'rgba(255,255,255,0.68)';
    ctx.font = '500 26px "BitChord SF Pro Display", system-ui, sans-serif';
    ctx.fillText((nowPlaying?.artist ?? '').slice(0, 40), textX, pad + 88);

    // Quote lines wrapped nicely in the center
    ctx.fillStyle = '#ffffff';
    ctx.font = '700 54px "BitChord SF Pro Display", system-ui, sans-serif';
    const maxW = W - pad * 2;
    const wrapped: string[] = [];
    for (const line of quoteLines) {
      const words = line.split(' ');
      let cur = '';
      for (const w of words) {
        const test = cur ? `${cur} ${w}` : w;
        if (ctx.measureText(test).width > maxW && cur) {
          wrapped.push(cur);
          cur = w;
        } else {
          cur = test;
        }
      }
      if (cur) wrapped.push(cur);
      wrapped.push('');
    }
    while (wrapped.length && wrapped[wrapped.length - 1] === '') wrapped.pop();

    const lineHeight = 72;
    const blockH = wrapped.length * lineHeight;
    let y = Math.max(pad + 220, (H - blockH) / 2 + 40);
    for (const l of wrapped) {
      if (l) ctx.fillText(l, pad, y);
      y += l ? lineHeight : 28;
    }

    // Subtle watermark
    ctx.fillStyle = 'rgba(255,255,255,0.45)';
    ctx.font = '600 24px "BitChord SF Pro Display", system-ui, sans-serif';
    ctx.fillText('BitChord', pad, H - pad);

    canvas.toBlob((blob) => {
      if (!blob) return;
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      const safeTitle = (nowPlaying?.title ?? 'lyrics').replace(/[\\/:*?"<>|]/g, '').trim() || 'lyrics';
      a.href = url;
      a.download = `${safeTitle} - Lyric Card.png`;
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 5000);
      toast('Lyric card saved');
    }, 'image/png');
  }, [nowPlaying]);

  // am-lyrics renders and scrolls itself; it only needs the space. Full screen fades it out at the top and bottom.
  return (
    <div className="relative flex min-h-0 flex-1">
      <div
        ref={host}
        className={
          full
            ? 'flex min-h-0 flex-1 [mask-image:linear-gradient(180deg,transparent_0%,#000_var(--lyrics-top-fade,0px),#000_76%,transparent_100%)]'
            : 'flex min-h-0 flex-1 [mask-image:linear-gradient(180deg,#000_0%,#000_82%,transparent_100%)]'
        }
      />
      {/* Timing & Tap-to-Sync popover bar above the floating capsule */}
      {syncOpen && (
        <div className="liquid-glass absolute bottom-16 left-1/2 z-20 flex max-w-[92%] -translate-x-1/2 flex-wrap items-center justify-center gap-1 rounded-[16px] px-2.5 py-1.5 type-caption-1 text-primary shadow-lg">
          {tapping ? (
            <>
              <span className="max-w-44 truncate px-1 text-secondary">
                {tapped.length < plainLines.length
                  ? `${tapped.length + 1}/${plainLines.length}: ${plainLines[tapped.length]?.text}`
                  : `All ${plainLines.length} lines stamped`}
              </span>
              <button
                type="button"
                disabled={tapped.length >= plainLines.length}
                className="rounded-pill bg-key px-2.5 py-1 font-semibold text-white transition-opacity disabled:opacity-40"
                onClick={stampNextLine}
              >
                Tap (Space)
              </button>
              <button
                type="button"
                disabled={tapped.length === 0}
                className="rounded-pill px-2 py-1 text-secondary hover:bg-quinary hover:text-primary disabled:opacity-40"
                onClick={() => setTapped((prev) => prev.slice(0, -1))}
              >
                Undo
              </button>
              <button
                type="button"
                disabled={tapped.length === 0}
                className="rounded-pill bg-quinary px-2.5 py-1 font-medium text-primary hover:opacity-90 disabled:opacity-40"
                onClick={() => {
                  if (videoId && tapped.length) {
                    saveTappedLines(videoId, tapped);
                    toast('Custom lyric timing saved');
                  }
                  setTapping(false);
                  setTapped([]);
                }}
              >
                Save
              </button>
              <button
                type="button"
                className="rounded-pill px-2 py-1 text-secondary hover:bg-quinary hover:text-primary"
                onClick={() => {
                  setTapping(false);
                  setTapped([]);
                }}
              >
                Cancel
              </button>
            </>
          ) : (
            <>
              <button
                type="button"
                className="rounded-pill px-1.5 py-1 text-secondary hover:bg-quinary hover:text-primary"
                title="Earlier 250ms"
                onClick={() => videoId && nudgeOffset(videoId, -250)}
              >
                -250ms
              </button>
              <button
                type="button"
                className="rounded-pill px-1.5 py-1 text-secondary hover:bg-quinary hover:text-primary"
                title="Earlier 100ms"
                onClick={() => videoId && nudgeOffset(videoId, -100)}
              >
                -100ms
              </button>
              <button
                type="button"
                className="min-w-12 rounded-pill bg-quinary px-2 py-1 text-center font-medium tabular-nums text-primary"
                title="Reset offset to 0ms"
                onClick={() => videoId && setOffset(videoId, 0)}
              >
                {offsetMs > 0 ? `+${offsetMs}ms` : `${offsetMs}ms`}
              </button>
              <button
                type="button"
                className="rounded-pill px-1.5 py-1 text-secondary hover:bg-quinary hover:text-primary"
                title="Later 100ms"
                onClick={() => videoId && nudgeOffset(videoId, 100)}
              >
                +100ms
              </button>
              <button
                type="button"
                className="rounded-pill px-1.5 py-1 text-secondary hover:bg-quinary hover:text-primary"
                title="Later 250ms"
                onClick={() => videoId && nudgeOffset(videoId, 250)}
              >
                +250ms
              </button>
              {plainLines.length > 0 && (
                <button
                  type="button"
                  className="rounded-pill bg-quinary px-2 py-1 font-medium text-primary hover:opacity-90"
                  onClick={() => {
                    setTapped([]);
                    setTapping(true);
                  }}
                >
                  Tap-to-Sync
                </button>
              )}
              <button
                type="button"
                className="grid size-7 place-items-center rounded-pill text-secondary hover:bg-quinary hover:text-primary"
                title="Download .lrc"
                aria-label="Download .lrc"
                onClick={handleExportLrc}
              >
                <Download size={14} />
              </button>
              {(offsetMs !== 0 || hasTapped) && (
                <button
                  type="button"
                  className="grid size-7 place-items-center rounded-pill text-secondary hover:bg-quinary hover:text-primary"
                  title="Reset custom timing"
                  aria-label="Reset custom timing"
                  onClick={() => {
                    if (videoId) {
                      clearOverride(videoId);
                      toast('Reset to provider timing');
                    }
                  }}
                >
                  <RotateCcw size={14} />
                </button>
              )}
            </>
          )}
        </div>
      )}
      {/* A floating glass capsule over the lines, revealed with the provider
          picker on hover; the same control in the side panel and full screen. */}
      <div
        className={`liquid-glass pointer-events-none absolute bottom-3 left-1/2 z-10 flex max-w-[calc(100%-16px)] -translate-x-1/2 items-center overflow-x-auto rounded-pill p-1 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden opacity-0 scale-[0.98] transition-[opacity,scale] duration-200 ease-out group-hover/panel:pointer-events-auto group-hover/panel:opacity-100 group-hover/panel:scale-100 focus-within:pointer-events-auto focus-within:opacity-100 focus-within:scale-100 ${
          full ? 'gap-1' : 'gap-0.5'
        }`}
      >
        <button
          type="button"
          className={`grid ${full ? 'size-9' : 'size-8 shrink-0'} place-items-center rounded-pill transition-[background-color,color,scale] active:scale-95 ${
            romanization ? 'bg-quinary text-primary' : 'text-secondary hover:bg-quinary hover:text-primary'
          }`}
          title="Pronounce"
          aria-label="Pronounce"
          aria-pressed={romanization}
          onClick={toggleRomanization}
        >
          <Speech size={full ? 17 : 15} />
        </button>
        <button
          type="button"
          className={`grid ${full ? 'size-9' : 'size-8 shrink-0'} place-items-center rounded-pill transition-[background-color,color,scale] active:scale-95 ${
            translated ? 'bg-key/20 text-key' : translation ? 'bg-quinary text-primary' : 'text-secondary hover:bg-quinary hover:text-primary'
          }`}
          title={translating ? 'Translating…' : 'Translate lyrics'}
          aria-label="Translate"
          aria-pressed={translated || translation}
          onClick={() => (onToggleTranslate ? onToggleTranslate() : toggleTranslation())}
        >
          {translating ? <PillLoader size={15} /> : <Languages size={full ? 17 : 15} />}
        </button>
        {canRomanize && (
          <button
            type="button"
            className={`inline-flex ${full ? 'h-9 px-2.5' : 'h-8 shrink-0 px-2'} items-center gap-1 rounded-pill type-caption-1 font-medium transition-[background-color,color,scale] active:scale-95 ${
              romanized ? 'bg-key/20 text-key' : 'text-secondary hover:bg-quinary hover:text-primary'
            }`}
            title="Romanize Indic script lyrics"
            aria-label="Romanize"
            aria-pressed={romanized}
            onClick={onToggleRomanize}
          >
            <Languages size={full ? 15 : 14} />
            <span>Romanize</span>
          </button>
        )}
        <button
          type="button"
          className={`grid ${full ? 'size-9' : 'size-8 shrink-0'} place-items-center rounded-pill transition-[background-color,color,scale] active:scale-95 ${
            vocalReduction > 0 ? 'bg-quinary text-primary' : 'text-secondary hover:bg-quinary hover:text-primary'
          }`}
          title="Sing mode (vocal remover)"
          aria-label="Sing mode (vocal remover)"
          aria-pressed={vocalReduction > 0}
          onClick={() => setVocalReduction(vocalReduction > 0 ? 0 : 0.85)}
        >
          <MicOff size={full ? 17 : 15} />
        </button>
        {vocalReduction > 0 && (
          <input
            type="range"
            min={0.2}
            max={1}
            step={0.05}
            value={vocalReduction}
            aria-label="Vocal reduction strength"
            onChange={(e) => setVocalReduction(Number(e.target.value))}
            className="mx-1 h-1.5 w-14 shrink-0 cursor-pointer accent-key"
          />
        )}
        <button
          type="button"
          className={`grid ${full ? 'size-9' : 'size-8 shrink-0'} place-items-center rounded-pill transition-[background-color,color,scale] active:scale-95 ${
            syncOpen || offsetMs !== 0 || hasTapped
              ? 'bg-quinary text-primary'
              : 'text-secondary hover:bg-quinary hover:text-primary'
          }`}
          title={syncMode ? `Timing & sync (${syncBadgeText(syncMode) ?? 'Native'})` : 'Timing & sync'}
          aria-label="Timing & sync"
          aria-pressed={syncOpen}
          onClick={() => setSyncOpen((v) => !v)}
        >
          <Timer size={full ? 17 : 15} />
        </button>
        <button
          type="button"
          className={`grid ${full ? 'size-9' : 'size-8 shrink-0'} place-items-center rounded-pill text-secondary transition-[background-color,color,scale] hover:bg-quinary hover:text-primary active:scale-95`}
          title="Download .lrc"
          aria-label="Download .lrc"
          onClick={handleExportLrc}
        >
          <Download size={full ? 17 : 15} />
        </button>
        <button
          type="button"
          className={`grid ${full ? 'size-9' : 'size-8 shrink-0'} place-items-center rounded-pill text-secondary transition-[background-color,color,scale] hover:bg-quinary hover:text-primary active:scale-95`}
          title="Save Lyric Card PNG"
          aria-label="Save Lyric Card PNG"
          onClick={() => void handleSaveLyricCard()}
        >
          <ImageDown size={full ? 17 : 15} />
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
  syncMode,
  full,
  videoId: trackId,
  flushTop = false,
}: {
  current: LyricsSourceId | null;
  syncMode?: LyricsSyncMode;
  full: boolean;
  videoId?: string;
  flushTop?: boolean;
}) {
  const liveVideoId = usePlayer((s) => s.nowPlaying?.videoId ?? '');
  const nowTitle = usePlayer((s) => s.nowPlaying?.title ?? '');
  const nowArtist = usePlayer((s) => s.nowPlaying?.artist ?? '');
  const autoRerank = useLyricsSettings((s) => s.autoRerank);
  const videoId = trackId ?? liveVideoId;
  const states = useLyricsUi((s) => s.states[videoId]) ?? NO_STATES;
  const picked = useLyricsUi((s) => s.picked[videoId]);
  const pick = useLyricsUi((s) => s.pick);
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [settings, setSettings] = useState(false);
  const close = useCallback(() => setAnchor(null), []);
  const label = current ? sourceById(current)?.label : 'Lyrics';
  const badge = syncBadgeText(syncMode);
  const providersList = useMemo(() => {
    const enabled = enabledSources();
    return autoRerank ? rankEnabledSources(enabled, detectLyricsBucket(nowTitle, nowArtist)) : enabled;
  }, [autoRerank, nowArtist, nowTitle]);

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
          {badge && (
            <span className="rounded-pill bg-quinary px-1.5 py-0.5 text-[10px] font-medium leading-none text-secondary">
              {badge}
            </span>
          )}
          <ChevronDown size={14} />
        </button>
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
            {providersList.map((id) => {
              const state = states[id];
              return (
                <MenuItem
                  key={id}
                  checked={picked === id}
                  trailing={
                    state === 'pending' ? (
                      <PillLoader size={13} />
                    ) : state === 'word' ? (
                      <span className="rounded-pill bg-key/18 px-1.5 py-0.5 text-[10px] font-semibold leading-none text-key">
                        Word
                      </span>
                    ) : state === 'line' ? (
                      <span className="rounded-pill bg-quinary px-1.5 py-0.5 text-[10px] font-medium leading-none text-secondary">
                        Line
                      </span>
                    ) : state === 'plain' ? (
                      <span className="rounded-pill bg-quinary px-1.5 py-0.5 text-[10px] font-medium leading-none text-tertiary">
                        Plain
                      </span>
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

  const canRomanize = Boolean(displayResult && hasIndicScript(displayResult.lines));
  const translationLang = useLyricsSettings((s) => s.translationLang);
  const autoTranslate = useLyricsSettings((s) => s.autoTranslate);
  const [romanize, setRomanize] = useState(false);
  const [translate, setTranslate] = useState(autoTranslate);
  const [translating, setTranslating] = useState(false);
  const [translatedTexts, setTranslatedTexts] = useState<string[] | null>(null);

  useEffect(() => {
    setRomanize(false);
    setTranslatedTexts(null);
    setTranslate(autoTranslate);
  }, [displayVideoId, autoTranslate]);

  useEffect(() => {
    if (!translate || !displayResult?.lines.length) {
      setTranslating(false);
      return;
    }
    const ac = new AbortController();
    setTranslating(true);
    void translateLines(displayResult.lines, translationLang, ac.signal)
      .then((res) => {
        if (!ac.signal.aborted) setTranslatedTexts(res);
      })
      .catch((err) => {
        if (ac.signal.aborted) return;
        setTranslate(false);
        toast(err instanceof Error ? err.message : 'Translation failed');
      })
      .finally(() => {
        if (!ac.signal.aborted) setTranslating(false);
      });
    return () => ac.abort();
  }, [translate, displayResult, translationLang]);

  const effectiveLines = useMemo(() => {
    if (!displayResult) return undefined;
    let lines = romanize && canRomanize ? romanizeLines(displayResult.lines) : displayResult.lines;
    if (translate && translatedTexts) {
      lines = mergeTranslatedLines(lines, translatedTexts, 'bilingual');
    }
    return lines;
  }, [canRomanize, displayResult, romanize, translate, translatedTexts]);

  const effectiveTtml = useMemo(() => {
    if (!displayResult) return '';
    const modified = (romanize && canRomanize) || (translate && Boolean(translatedTexts));
    return modified && effectiveLines ? writeTtml(effectiveLines) : displayResult.ttml;
  }, [canRomanize, displayResult, effectiveLines, romanize, translate, translatedTexts]);

  return (
    <div
      className={full ? `${panel} ${fullSizes}` : `${panel} ${panelThemeClass}`}
      style={full ? { contain: 'layout style' } : undefined}
      data-light-lyrics={isLightPanel ? '' : undefined}
    >
      {canvas && variant === 'panel' && !darkSurface && <CanvasBackdrop url={canvas} />}
      <ProviderPicker
        current={displayResult?.source ?? null}
        syncMode={displayResult?.syncMode}
        full={full}
        videoId={displayVideoId}
        flushTop={darkSurface}
      />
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
            ttml={effectiveTtml}
            lines={effectiveLines}
            syncMode={displayResult.syncMode}
            full={full}
            trackId={displayVideoId}
            paused={paused || holdingPrevious}
            noBlur={noBlur}
            hasCanvas={Boolean(canvas)}
            darkSurface={darkSurface}
            canRomanize={canRomanize}
            romanized={romanize}
            onToggleRomanize={() => setRomanize((v) => !v)}
            translated={translate}
            translating={translating}
            onToggleTranslate={() => setTranslate((v) => !v)}
          />
        ) : (
          <div className="min-h-0 flex-1" />
        )
      ) : (
        <NoLyricsView
          videoId={displayVideoId}
          full={full}
          picked={displayPicked}
          light={isLightPanel}
          paused={paused || holdingPrevious}
        />
      )}
    </div>
  );
}
