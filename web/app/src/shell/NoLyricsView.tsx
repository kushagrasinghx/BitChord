import { Check, ClipboardPaste, ExternalLink, FileUp, Maximize2, Music2, RotateCcw, Search, Sparkles } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { albumHref } from '@/components/music/links';
import { useLyricsOverrides } from '@/lyrics/localOverrides';
import { sourceById, type LyricsSourceId } from '@/lyrics/sources';
import { useLyricsUi } from '@/lyrics/useLyrics';
import { getAudioAnalyser, usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { PageLink, pageLink } from './Lcd';
import { albumPageFor } from './nowPlayingLinks';

const INSTRUMENTAL_RE =
  /(?:\(|\[|\s[-–—]\s)(?:instrumental|inst\.?|karaoke|backing\s*track|no\s*vocals?|off\s*vocal|beat\s*only)(?:\)|\]|$)/i;
const AMBIENT_RE = /\b(?:lo-?fi\s+beats?|beats?\s+to\s+(?:study|relax|sleep)|ambient\s+mix|white\s+noise|rain\s+sounds?)\b/i;

export function isLikelyInstrumental(title: string, artist?: string): boolean {
  if (!title) return false;
  if (INSTRUMENTAL_RE.test(title)) return true;
  if (AMBIENT_RE.test(title)) return true;
  if (artist && /\b(?:karaoke|backing\s*tracks?)\b/i.test(artist)) return true;
  return false;
}

const BAR_COUNT = 22;

function SpectrumBars({ playing, paused, light }: { playing: boolean; paused: boolean; light: boolean }) {
  const barsRef = useRef<(HTMLSpanElement | null)[]>([]);

  useEffect(() => {
    const reset = () => {
      for (let i = 0; i < BAR_COUNT; i++) {
        const el = barsRef.current[i];
        if (el) el.style.transform = 'scaleY(0.18)';
      }
    };
    if (!playing || paused || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      reset();
      return;
    }

    const bins = new Uint8Array(128);
    const smoothed = new Float32Array(BAR_COUNT).fill(0.18);
    let raf = 0;

    const tick = () => {
      const analyser = getAudioAnalyser();
      if (analyser) {
        analyser.getByteFrequencyData(bins);
        for (let i = 0; i < BAR_COUNT; i++) {
          // Focus on musical midrange/bass bins (2..56) with symmetric taper.
          const binIdx = 2 + Math.floor((i / BAR_COUNT) * 44);
          const raw = (bins[binIdx] ?? 0) / 255;
          const arch = 0.7 + 0.3 * Math.sin(((i + 0.5) / BAR_COUNT) * Math.PI);
          const target = Math.max(0.16, Math.min(1, raw * arch * 1.15));
          smoothed[i] = smoothed[i]! * 0.68 + target * 0.32;
          const el = barsRef.current[i];
          if (el) el.style.transform = `scaleY(${smoothed[i]!.toFixed(3)})`;
        }
      }
      raf = requestAnimationFrame(tick);
    };

    raf = requestAnimationFrame(tick);
    return () => {
      cancelAnimationFrame(raf);
      reset();
    };
  }, [playing, paused]);

  return (
    <div
      className="flex h-11 items-end justify-center gap-1"
      aria-hidden="true"
    >
      {Array.from({ length: BAR_COUNT }, (_, i) => (
        <span
          key={i}
          ref={(el) => {
            barsRef.current[i] = el;
          }}
          className={`h-full w-1 origin-bottom rounded-pill transition-transform duration-75 ease-out will-change-transform ${
            light ? 'bg-black/25' : 'bg-white/40'
          }`}
          style={{ transform: 'scaleY(0.18)' }}
        />
      ))}
    </div>
  );
}

type Mode = 'idle' | 'paste' | 'search';

export function NoLyricsView({
  videoId,
  full,
  picked,
  light,
  paused,
}: {
  videoId: string;
  full: boolean;
  picked?: LyricsSourceId;
  light: boolean;
  paused: boolean;
}) {
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const track = usePlayer((s) => {
    const entry = s.queue[s.index]?.track;
    return entry && entry.videoId === s.nowPlaying?.videoId ? entry : null;
  });
  const queryOverride = useLyricsUi((s) => s.queryOverrides[videoId]);
  const pick = useLyricsUi((s) => s.pick);
  const setCustomQuery = useLyricsUi((s) => s.setCustomQuery);
  const clearCustomQuery = useLyricsUi((s) => s.clearCustomQuery);
  const saveCustomLyrics = useLyricsOverrides((s) => s.saveCustomLyrics);
  const setFullScreenPanel = useUi((s) => s.setFullScreenPanel);

  const [mode, setMode] = useState<Mode>('idle');
  const [pasteText, setPasteText] = useState('');
  const [pasteError, setPasteError] = useState('');
  const [qTitle, setQTitle] = useState('');
  const [qArtist, setQArtist] = useState('');
  const fileInputRef = useRef<HTMLInputElement>(null);

  const title = nowPlaying?.title ?? '';
  const artist = nowPlaying?.artist ?? '';
  const durationMs = Math.round((nowPlaying?.durationSec ?? track?.durationSec ?? 0) * 1000);
  const album = track?.album ?? null;
  const instrumental = !picked && isLikelyInstrumental(title, artist);

  useEffect(() => {
    setMode('idle');
    setPasteText('');
    setPasteError('');
  }, [videoId]);

  const openSearch = () => {
    setQTitle(queryOverride?.title || title);
    setQArtist(queryOverride?.artist ?? artist);
    setMode((m) => (m === 'search' ? 'idle' : 'search'));
  };

  const handleSavePaste = () => {
    if (!pasteText.trim()) {
      setPasteError('Paste lyrics or LRC timestamps first.');
      return;
    }
    const ok = saveCustomLyrics(videoId, pasteText, durationMs);
    if (!ok) {
      setPasteError('Could not parse any lyric lines.');
      return;
    }
    setPasteError('');
    setMode('idle');
  };

  const handleFilePick = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    const text = await file.text();
    if (!text.trim()) return;
    setPasteText(text);
    setPasteError('');
  };

  const handleRetrySearch = (e: React.FormEvent) => {
    e.preventDefault();
    if (!qTitle.trim()) return;
    if (picked) pick(videoId, null);
    setCustomQuery(videoId, qTitle, qArtist);
    setMode('idle');
  };

  const handleWebSearch = () => {
    const q = `${qTitle || title} ${qArtist || artist} lyrics`.trim();
    window.open(`https://www.google.com/search?q=${encodeURIComponent(q)}`, '_blank', 'noopener,noreferrer');
  };

  const cardSurface = light
    ? 'border-black/10 bg-black/[0.04] text-[#222225]'
    : 'border-white/14 bg-white/[0.07] text-primary [backdrop-filter:blur(20px)_saturate(1.5)] shadow-[inset_0_1px_0_rgba(255,255,255,0.16),0_12px_32px_rgba(0,0,0,0.28)]';
  const pillBtn = light
    ? 'inline-flex cursor-pointer items-center gap-1.5 rounded-pill border border-black/10 bg-black/[0.05] px-3 py-1.5 type-[500_12px/16px] text-[#222225] transition-colors hover:bg-black/[0.1]'
    : 'inline-flex cursor-pointer items-center gap-1.5 rounded-pill border border-white/14 bg-white/[0.08] px-3 py-1.5 type-[500_12px/16px] text-primary [backdrop-filter:blur(16px)_saturate(1.4)] transition-colors hover:bg-white/[0.16]';
  const inputCls = light
    ? 'w-full rounded-lg border border-black/12 bg-white/80 px-3 py-1.5 type-[400_13px/18px] text-[#222225] placeholder:text-black/40 focus:border-black/30 focus:outline-none'
    : 'w-full rounded-lg border border-white/14 bg-black/25 px-3 py-1.5 type-[400_13px/18px] text-primary placeholder:text-white/40 focus:border-white/35 focus:outline-none';

  return (
    <div
      className={`flex flex-1 flex-col items-center justify-center gap-5 px-6 text-center ${
        full ? 'py-8' : 'pb-16 pt-4'
      }`}
    >
      <SpectrumBars playing={playing} paused={paused} light={light} />

      <div className="flex max-w-md flex-col items-center gap-1.5">
        {instrumental ? (
          <span
            className={`mb-1 inline-flex items-center gap-1.5 rounded-pill px-2.5 py-0.5 type-[600_11px/16px] uppercase tracking-wider ${
              light ? 'bg-black/[0.06] text-black/70' : 'bg-white/12 text-white/85'
            }`}
          >
            <Music2 size={12} />
            Instrumental
          </span>
        ) : null}

        <p className={full ? 'type-title-1-emphasized text-primary' : 'type-[600_14px/18px] text-primary'}>
          {picked
            ? `Not on ${sourceById(picked)?.label ?? 'this provider'}`
            : instrumental
              ? 'Instrumental track'
              : 'No lyrics found'}
        </p>

        <p className={`max-w-sm ${full ? 'type-title-3' : 'type-[400_12px/16px]'} text-secondary`}>
          {picked
            ? 'This provider didn’t have a match. Switch back to Best available, or add your own.'
            : instrumental
              ? 'Sit back and enjoy the mix—or paste lyrics below if this version has vocals.'
              : 'No provider matched this track yet. Paste lyrics, import an .lrc file, or search an alternate title.'}
        </p>

        {album?.name && (
          <div className="mt-1 flex items-center gap-1.5 type-[400_12px/16px] text-tertiary">
            <span>From</span>
            <PageLink
              className={`${pageLink} font-medium text-secondary`}
              href={albumHref(album.id ?? null)}
              resolve={() => albumPageFor(videoId, album, [title, artist].filter(Boolean).join(' '))}
            >
              {album.name}
            </PageLink>
          </div>
        )}
      </div>

      <div className="flex flex-wrap items-center justify-center gap-2">
        {picked && (
          <button
            type="button"
            className={pillBtn}
            onClick={() => pick(videoId, null)}
          >
            <RotateCcw size={13} />
            Best available
          </button>
        )}
        <button
          type="button"
          className={pillBtn}
          aria-expanded={mode === 'paste'}
          onClick={() => setMode((m) => (m === 'paste' ? 'idle' : 'paste'))}
        >
          <ClipboardPaste size={13} />
          Paste / Import .lrc
        </button>
        <button
          type="button"
          className={pillBtn}
          aria-expanded={mode === 'search'}
          onClick={openSearch}
        >
          <Search size={13} />
          Alternate Title
        </button>
        {full && (
          <button
            type="button"
            className={pillBtn}
            onClick={() => setFullScreenPanel(null)}
          >
            <Maximize2 size={13} />
            Center Artwork
          </button>
        )}
      </div>

      {mode === 'paste' && (
        <div className={`w-full max-w-md rounded-2xl border p-3.5 text-left ${cardSurface}`}>
          <div className="mb-2 flex items-center justify-between gap-2">
            <span className="inline-flex items-center gap-1.5 type-[600_12px/16px]">
              <Sparkles size={13} />
              Paste plain text or .lrc
            </span>
            <button
              type="button"
              className={`${pillBtn} !px-2.5 !py-1 !text-[11px]`}
              onClick={() => fileInputRef.current?.click()}
            >
              <FileUp size={12} />
              Load .lrc / .txt
            </button>
            <input
              ref={fileInputRef}
              type="file"
              accept=".lrc,.txt,text/plain"
              className="hidden"
              onChange={(e) => void handleFilePick(e)}
            />
          </div>
          <textarea
            rows={5}
            value={pasteText}
            onChange={(e) => {
              setPasteText(e.target.value);
              if (pasteError) setPasteError('');
            }}
            placeholder={'[00:12.40] Paste LRC lines or plain lyrics...\nPlain text will auto-sync and can be fine-tuned with Tap-to-Sync.'}
            className={`${inputCls} resize-y font-sans`}
          />
          {pasteError && <p className="mt-1.5 type-[500_11px/14px] text-red-400">{pasteError}</p>}
          <div className="mt-2.5 flex items-center justify-end gap-2">
            <button
              type="button"
              className={`${pillBtn} !py-1`}
              onClick={() => setMode('idle')}
            >
              Cancel
            </button>
            <button
              type="button"
              className={`inline-flex cursor-pointer items-center gap-1.5 rounded-pill px-3.5 py-1.5 type-[600_12px/16px] transition-colors ${
                light ? 'bg-[#222225] text-white hover:bg-black' : 'bg-white text-black hover:bg-white/90'
              }`}
              onClick={handleSavePaste}
            >
              <Check size={13} />
              Save &amp; Sync
            </button>
          </div>
        </div>
      )}

      {mode === 'search' && (
        <form
          onSubmit={handleRetrySearch}
          className={`flex w-full max-w-md flex-col gap-2 rounded-2xl border p-3.5 text-left ${cardSurface}`}
        >
          <span className="type-[600_12px/16px]">
            Try native script, romanized spelling, or simplified title
          </span>
          <input
            type="text"
            value={qTitle}
            onChange={(e) => setQTitle(e.target.value)}
            placeholder="Song title (e.g. ভালোবাসাবাসি পাচ্ছেনা)"
            className={inputCls}
          />
          <input
            type="text"
            value={qArtist}
            onChange={(e) => setQArtist(e.target.value)}
            placeholder="Artist name"
            className={inputCls}
          />
          <div className="mt-1 flex flex-wrap items-center justify-between gap-2">
            <button
              type="button"
              className={`${pillBtn} !py-1`}
              onClick={handleWebSearch}
            >
              <ExternalLink size={12} />
              Search Web
            </button>
            <div className="flex items-center gap-2">
              {queryOverride && (
                <button
                  type="button"
                  className={`${pillBtn} !py-1`}
                  onClick={() => {
                    clearCustomQuery(videoId);
                    setMode('idle');
                  }}
                >
                  Reset
                </button>
              )}
              <button
                type="submit"
                className={`inline-flex cursor-pointer items-center gap-1.5 rounded-pill px-3.5 py-1.5 type-[600_12px/16px] transition-colors ${
                  light ? 'bg-[#222225] text-white hover:bg-black' : 'bg-white text-black hover:bg-white/90'
                }`}
              >
                <Search size={12} />
                Search Providers
              </button>
            </div>
          </div>
        </form>
      )}
    </div>
  );
}
