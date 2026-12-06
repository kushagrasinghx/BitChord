import { useState } from 'react';
import { useTrackCuts } from '@/data/music/queries';
import { usePlayer } from '@/state/player';
import { setVideoEnabled, useCanShowVideo, useVideo } from '@/state/video';

const pill =
  'inline-flex h-7 items-center rounded-[8px] bg-white/10 p-0.5 [backdrop-filter:saturate(1.8)_blur(18px)]';
const segment =
  'grid h-6 place-items-center rounded-[6px] px-2.5 type-[600_11px/14px] tracking-[0.02em] transition-[background-color,color] duration-150 disabled:opacity-60';
const activeSegment = 'bg-white/22 text-white';
const inactiveSegment = 'text-white/65 hover:text-white';

/**
 * Switches between the audio track / album artwork and the music video in the
 * full-screen player.
 *
 * When YouTube Music pairs the track with both a studio song cut (ATV) and a
 * music video cut (OMV/UGC), switching changes the playing cut so synced lyrics
 * stay aligned with the studio audio. When a video has no song counterpart, it
 * toggles video playback on/off so the listener can still keep the album cover.
 */
export function MediaModeSwitch({ videoId, className = '' }: { videoId: string; className?: string }) {
  const { data: cuts } = useTrackCuts(videoId);
  const canShowVideo = useCanShowVideo(videoId);
  const videoEnabled = useVideo((s) => s.enabled);
  const [switching, setSwitching] = useState(false);

  const hasBothCuts = !!(cuts?.song && cuts?.video && cuts.song.videoId !== cuts.video.videoId);
  if (!hasBothCuts && !canShowVideo) return null;

  if (hasBothCuts) {
    const song = cuts.song!;
    const video = cuts.video!;
    const isVideoCut = videoId === video.videoId;
    const videoActive = isVideoCut && videoEnabled;
    const songActive = !isVideoCut;

    const pickSong = () => {
      if (!isVideoCut || switching) return;
      setSwitching(true);
      void usePlayer
        .getState()
        .switchTrackCut(song)
        .finally(() => setSwitching(false));
    };

    const pickVideo = () => {
      if (switching) return;
      if (!videoEnabled) setVideoEnabled(true);
      if (isVideoCut) return;
      setSwitching(true);
      void usePlayer
        .getState()
        .switchTrackCut(video)
        .finally(() => setSwitching(false));
    };

    return (
      <div className={`${pill} ${className}`} role="group" aria-label="Playback version">
        <button
          type="button"
          className={`${segment} ${songActive ? activeSegment : inactiveSegment}`}
          aria-pressed={songActive}
          disabled={switching}
          onClick={pickSong}
        >
          Song
        </button>
        <button
          type="button"
          className={`${segment} ${videoActive ? activeSegment : inactiveSegment}`}
          aria-pressed={videoActive}
          disabled={switching}
          onClick={pickVideo}
        >
          Video
        </button>
      </div>
    );
  }

  return (
    <div className={`${pill} ${className}`} role="group" aria-label="Video display">
      <button
        type="button"
        className={`${segment} ${!videoEnabled ? activeSegment : inactiveSegment}`}
        aria-pressed={!videoEnabled}
        onClick={() => setVideoEnabled(false)}
      >
        Cover
      </button>
      <button
        type="button"
        className={`${segment} ${videoEnabled ? activeSegment : inactiveSegment}`}
        aria-pressed={videoEnabled}
        onClick={() => setVideoEnabled(true)}
      >
        Video
      </button>
    </div>
  );
}
