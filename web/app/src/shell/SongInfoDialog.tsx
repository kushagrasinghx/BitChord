import { Copy } from 'lucide-react';
import { useEffect } from 'react';
import { createPortal } from 'react-dom';
import { create } from 'zustand';
import { formatDuration } from '@/components/music/links';
import type { Track } from '@/data/music/types';
import { getAudioPipelineRuntime, usePlayer } from '@/state/player';
import { copyText } from '@/state/toast';
import { describeStream } from './NerdStats';

function formatSpectralLabel(status: string | undefined): string | null {
  switch (status) {
    case 'verified':
      return 'Verified Lossless (>16 kHz spectrum)';
    case 'upsampled':
      return 'Possible Transcode (Sharp >16 kHz roll-off)';
    case 'checking':
      return 'Analyzing spectrum…';
    case 'lossy':
      return 'Lossy Stream';
    default:
      return null;
  }
}

/** The phone's Song Info sheet: what's known about one track, and its stream while it plays. */
interface SongInfoState {
  track: Track | null;
}

const useSongInfo = create<SongInfoState>()(() => ({ track: null }));

export function openSongInfo(track: Track): void {
  useSongInfo.setState({ track });
}

const close = () => useSongInfo.setState({ track: null });

/** Mounted once in AppShell. */
export function SongInfoDialog() {
  const track = useSongInfo((s) => s.track);
  const nowPlaying = usePlayer((s) => s.nowPlaying);

  useEffect(() => {
    if (!track) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.preventDefault();
      e.stopPropagation();
      close();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [track]);

  if (!track) return null;

  const playing =
    nowPlaying && (nowPlaying.videoId === track.videoId || nowPlaying.aliasVideoIds?.includes(track.videoId))
      ? nowPlaying
      : null;
  const isAddonSource = track.videoId.startsWith('src:');
  const rows: [string, string | null, boolean?][] = [
    ['Title', track.title],
    ['Artists', track.artists.map((a) => a.name).join(', ') || null],
    ['Album', track.album?.name ?? null],
    ['Duration', track.durationSec || playing?.durationSec ? formatDuration(track.durationSec ?? playing!.durationSec) : null],
    ['Plays', track.plays],
    ['Explicit', track.explicit ? 'Yes' : null],
    [isAddonSource ? 'Source ID' : 'Video ID', track.videoId, true],
    ['Playing ID', playing && playing.videoId !== track.videoId ? playing.videoId : null, true],
    ['Stream', playing ? describeStream(playing) : null],
    ['Format', playing?.format ?? null],
    ['Spectral', playing ? formatSpectralLabel(getAudioPipelineRuntime().spectralStatus) : null],
    ['Loudness', playing?.loudnessDb != null ? `${playing.loudnessDb.toFixed(1)} dB` : null],
  ];

  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid place-items-center p-4">
      {/* The screen's dim and blur sit beside the card, not around it: an ancestor with a
          backdrop-filter would become the card's backdrop root, leaving the card nothing to blur. */}
      <div
        className="absolute inset-0 animate-fade bg-black/32 backdrop-blur-[10px] backdrop-saturate-[120%]"
        onPointerDown={close}
        aria-hidden="true"
      />
      <div
        className="relative flex w-[min(380px,calc(100vw-32px))] animate-zoom flex-col overflow-hidden rounded-[26px] border border-white/22 bg-[rgba(24,24,28,0.58)] bg-[linear-gradient(180deg,rgba(255,255,255,0.10)_0%,rgba(255,255,255,0.02)_38%,rgba(0,0,0,0.06)_100%)] text-white shadow-[inset_0_0.5px_0_rgba(255,255,255,0.35),0_24px_64px_rgba(0,0,0,0.52)] [backdrop-filter:blur(28px)_saturate(180%)]"
        role="dialog"
        aria-modal="true"
        aria-labelledby="song-info-title"
      >
        <h2 id="song-info-title" className="px-5 pt-4 pb-3 text-center text-[17px] leading-[22px] font-bold tracking-[-0.01em]">
          Song Info
        </h2>
        <dl className="max-h-[min(460px,calc(100vh-160px))] overflow-y-auto px-5 pb-2 [scrollbar-width:none]">
          {rows
            .filter(([, value]) => value)
            .map(([label, value, copyable]) => (
              <div key={label} className="flex items-start gap-3 border-t border-white/10 py-2.5 first:border-t-0">
                <dt className="w-[84px] shrink-0 text-[13px] leading-[18px] text-white/60">{label}</dt>
                <dd className="min-w-0 flex-1 text-[13px] leading-[18px] break-words text-white select-text">{value}</dd>
                {copyable ? (
                  <button
                    className="-my-1 shrink-0 rounded-full p-1.5 text-white/70 hover:bg-white/12 hover:text-white"
                    aria-label={`Copy ${label}`}
                    onClick={() => void copyText(value!, `${label} copied`)}
                  >
                    <Copy size={14} />
                  </button>
                ) : null}
              </div>
            ))}
        </dl>
        <div className="border-t border-white/12 p-2">
          <button
            className="w-full rounded-[18px] py-2.5 text-[15px] font-semibold text-white hover:bg-white/10"
            onClick={close}
          >
            Done
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
