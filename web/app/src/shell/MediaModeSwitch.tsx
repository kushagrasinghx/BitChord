import { useState } from 'react';
import type { TrackCutHint } from '@/data/music/api';
import { useTrackCuts } from '@/data/music/queries';
import { usePlayer } from '@/state/player';
import { isVideoAllowed, setVideoEnabled, setVideoOverride, useCanShowVideo, useVideo } from '@/state/video';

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
export function MediaModeSwitch({
  videoId,
  hint,
  className = '',
}: {
  videoId: string;
  hint?: TrackCutHint;
  className?: string;
}) {
  const { data: cuts } = useTrackCuts(videoId, hint);
  const canShowVideo = useCanShowVideo(videoId);
  const videoEnabled = useVideo((s) => s.enabled);
  const suppressAutoVideo = useVideo((s) => s.suppressAutoVideo);
  const overrideVideoId = useVideo((s) => s.overrideVideoId);
  const [switching, setSwitching] = useState(false);

  const hasBothCuts = !!(cuts?.song && cuts?.video && cuts.song.videoId !== cuts.video.videoId);
  if (!hasBothCuts && !canShowVideo) return null;

  const videoOn = isVideoAllowed(videoId, { enabled: videoEnabled, suppressAutoVideo, overrideVideoId });

  if (hasBothCuts) {
    const song = cuts.song!;
    const video = cuts.video!;
    const isVideoCut = videoId === video.videoId;
    const videoActive = isVideoCut && videoOn;
    const songActive = !isVideoCut;

    const pickSong = () => {
      if (!isVideoCut || switching) return;
      setVideoOverride(null);
      setSwitching(true);
      void usePlayer
        .getState()
        .switchTrackCut(song)
        .finally(() => setSwitching(false));
    };

    const pickVideo = () => {
      if (switching) return;
      if (suppressAutoVideo || !videoEnabled) setVideoOverride(video.videoId);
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

  const pickCover = () => {
    setVideoOverride(null);
    if (!suppressAutoVideo) setVideoEnabled(false);
  };

  const pickVideo = () => {
    if (suppressAutoVideo) setVideoOverride(videoId);
    else setVideoEnabled(true);
  };

  return (
    <div className={`${pill} ${className}`} role="group" aria-label="Video display">
      <button
        type="button"
        className={`${segment} ${!videoOn ? activeSegment : inactiveSegment}`}
        aria-pressed={!videoOn}
        onClick={pickCover}
      >
        Cover
      </button>
      <button
        type="button"
        className={`${segment} ${videoOn ? activeSegment : inactiveSegment}`}
        aria-pressed={videoOn}
        onClick={pickVideo}
      >
        Video
      </button>
    </div>
  );
}
