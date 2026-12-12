import { Users } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useFriends } from '@/friends/friendsStore';
import {
  BackwardIcon,
  ForwardIcon,
  LyricsActiveIcon,
  LyricsIcon,
  PlayPauseIcon,
  RepeatIcon,
  RepeatOneIcon,
  ShuffleIcon,
  UpNextIcon,
} from '@/components/icons/Transport';
import { FavoriteButton } from '@/components/music/FavoriteButton';
import { PillLoader } from '@/components/PillLoader';
import { TrackMenu } from '@/components/music/TrackMenu';
import { highestArtwork } from '@/lib/artwork';
import { meshPalette } from '@/lib/meshPalette';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { preloadFullScreenPlayer } from './fullScreenLoader';
import { Lcd } from './Lcd';
import { warmMeshBackdrop } from './MeshBackdrop';
import { fadeForVolume, VOLUME_LEAVE_GRACE_MS, VolumeControl } from './VolumeControl';

const control = 'grid place-items-center rounded-[6px] transition-colors disabled:opacity-40';
// Shuffle and repeat: secondary, and white/primary when active (never red key colour).
const toggle = `${control} size-7 text-secondary hover:text-primary aria-pressed:bg-quinary aria-pressed:text-primary`;
const transport = `${control} size-7 text-primary`;
const action =
  'grid h-7 w-6 place-items-center rounded-[6px] text-secondary transition-colors hover:text-primary aria-pressed:bg-quinary aria-pressed:text-primary';
// The actions the volume level slides in over: they fade out while it's open.
const fading = `${action} ${fadeForVolume}`;

/** The floating glass player pill (report §1). */
export function PlayerBar() {
  const sidePanel = useUi((s) => s.sidePanel);
  const toggleSidePanel = useUi((s) => s.toggleSidePanel);
  const fullScreenPhase = useUi((s) => s.fullScreenPhase);
  const setFullScreen = useUi((s) => s.setFullScreen);
  const hasTrack = usePlayer((s) => s.nowPlaying !== null);
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? null);
  const artworkUrl = usePlayer((s) => s.nowPlaying?.artworkUrl ?? null);
  // The queue's entry for what's playing: the track menu needs the full track.
  const track = usePlayer((s) => {
    const entry = s.queue[s.index]?.track;
    return entry && entry.videoId === s.nowPlaying?.videoId ? entry : null;
  });
  const playing = usePlayer((s) => s.status === 'playing');
  const loading = usePlayer((s) => s.status === 'loading' || s.status === 'buffering');
  const hasNext = usePlayer((s) => s.index + 1 < s.queue.length || s.repeat !== 'off' || (s.autoplay && s.index >= 0));
  const shuffle = usePlayer((s) => s.shuffle);
  const repeat = usePlayer((s) => s.repeat);
  const prevPulse = usePlayer((s) => s.prevPulse);
  const nextPulse = usePlayer((s) => s.nextPulse);
  const { togglePlay, next, previous, toggleShuffle, cycleRepeat } = usePlayer.getState();
  const friendsLive = useFriends((s) => s.friends.some((f) => f.isPlaying) || s.spotifyFriends.some((f) => f.isPlaying));
  const volumeRevealToken = useUi((s) => s.volumeRevealToken);
  const [volumeOpen, setVolumeOpen] = useState(false);
  const [shufflePulse, setShufflePulse] = useState(0);
  const [repeatPulse, setRepeatPulse] = useState(0);
  const [catching, setCatching] = useState(false);
  const [hidden, setHidden] = useState(false);
  const [contentHidden, setContentHidden] = useState(false);
  const [pressed, setPressed] = useState(false);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const volumeHideTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const revealRafRef = useRef<number>(0);

  useEffect(() => {
    if (!volumeRevealToken) return;
    setVolumeOpen(true);
    if (volumeHideTimerRef.current) clearTimeout(volumeHideTimerRef.current);
    volumeHideTimerRef.current = setTimeout(() => {
      volumeHideTimerRef.current = null;
      setVolumeOpen(false);
    }, 1400);
  }, [volumeRevealToken]);

  useEffect(() => () => {
    if (volumeHideTimerRef.current) clearTimeout(volumeHideTimerRef.current);
  }, []);

  const warmFullScreenAssets = () => {
    if (!hasTrack) return;
    void preloadFullScreenPlayer();
    warmMeshBackdrop(artworkUrl);
    if (!artworkUrl) return;
    void meshPalette(artworkUrl)
      .then(() => warmMeshBackdrop(artworkUrl))
      .catch(() => undefined);
    const img = new Image();
    img.referrerPolicy = 'no-referrer';
    img.decoding = 'async';
    img.src = highestArtwork(artworkUrl);
    void img.decode().catch(() => undefined);
  };

  // Defer heavy 1200px decode + WebGL shader pre-warm until full-screen is open/opening or the pill is hovered.
  useEffect(() => {
    if (!hasTrack || fullScreenPhase === 'closed') return;
    warmFullScreenAssets();
  }, [hasTrack, artworkUrl, fullScreenPhase]);

  // Hide the pill while the full-screen overlay covers it, then reveal it as the close morph lands.
  useEffect(() => {
    if (timerRef.current) {
      clearTimeout(timerRef.current);
      timerRef.current = null;
    }
    cancelAnimationFrame(revealRafRef.current);

    if (fullScreenPhase === 'opening') {
      setCatching(false);
      setContentHidden(true);
    } else if (fullScreenPhase === 'open') {
      setCatching(false);
      setContentHidden(true);
      setHidden(true);
    } else if (fullScreenPhase === 'closing') {
      setContentHidden(true);
      timerRef.current = setTimeout(() => {
        setHidden(false);
        setCatching(true);
        revealRafRef.current = requestAnimationFrame(() => {
          setContentHidden(false);
        });
      }, 280);
    } else if (fullScreenPhase === 'closed') {
      setHidden(false);
      setContentHidden(false);
    }
    return () => {
      if (timerRef.current) clearTimeout(timerRef.current);
      cancelAnimationFrame(revealRafRef.current);
    };
  }, [fullScreenPhase]);

  return (
    // The side panel overlays the page; shift the pill left via transform on wide screens.
    <div
      className="pointer-events-none absolute right-0 bottom-(--player-bottom-offset) left-(--web-navigation-width) z-[calc(var(--z-web-chrome)-1)] flex justify-center px-5 duration-(--duration-panel) ease-panel min-[1280px]:transition-transform min-[1280px]:will-change-transform min-[1280px]:data-[panel-open=true]:-translate-x-[calc(var(--side-panel-width)/2)] max-[1279px]:transition-[padding-inline-end] max-[1279px]:data-[panel-open=true]:pe-[calc(var(--side-panel-width)+20px)] max-sm:hidden"
      data-panel-open={sidePanel !== null}
    >
      {/* Untransformed wrapper so FullScreenPlayer always measures the resting pill bounds. */}
      <div data-player-pill className="@container/pill relative h-(--player-pill-height) w-[min(700px,100%)] rounded-pill">
        <div
          data-pill-catching={catching || undefined}
          onAnimationEnd={() => setCatching(false)}
          className={`glass-pill group/pill relative size-full rounded-pill border border-white/[0.1] px-3 @[560px]/pill:px-4 shadow-[0_12px_36px_rgb(0_0_0/0.42)] ${
            hidden ? 'pointer-events-none invisible' : 'pointer-events-auto visible'
          } ${hasTrack ? 'cursor-pointer' : ''}`}
          style={{
            transform: pressed && !hidden && !catching ? 'scale(0.986)' : undefined,
            transition: 'transform 0.24s var(--spring-soft)',
          }}
          role="region"
          aria-label="Player"
          onPointerEnter={warmFullScreenAssets}
          onFocus={warmFullScreenAssets}
          onPointerDown={(e) => {
            if (!hasTrack) return;
            if ((e.target as HTMLElement).closest('button, a, input, [data-scrubber]')) return;
            setPressed(true);
          }}
          onPointerUp={() => setPressed(false)}
          onPointerCancel={() => setPressed(false)}
          onPointerLeave={() => setPressed(false)}
          onClick={(e) => {
            if (!hasTrack) return;
            if ((e.target as HTMLElement).closest('button, a, input, [data-scrubber]')) return;
            setPressed(false);
            setFullScreen(true);
          }}
        >
          <div
            className="grid size-full grid-cols-[auto_minmax(0,1fr)_auto] items-center gap-1.5 @[560px]/pill:gap-2"
            style={{
              opacity: contentHidden ? 0 : 1,
              transition: contentHidden ? 'opacity 0.08s ease-out' : 'opacity 0.2s ease-out',
            }}
          >
        <div data-pill-transport className="flex shrink-0 items-center gap-0.5 @[560px]/pill:gap-1.5">
          <button
            className={`${toggle} hidden @[460px]/pill:grid`}
            aria-label="Shuffle"
            aria-pressed={shuffle}
            onClick={() => (setShufflePulse((n) => n + 1), toggleShuffle())}
          >
            <ShuffleIcon size={28} pulse={shufflePulse} />
          </button>
          <div className="flex items-center gap-0.5 @[560px]/pill:gap-1.5">
            <button
              className={transport}
              disabled={!hasTrack}
              aria-label="Previous"
              onClick={previous}
            >
              <BackwardIcon size={26} pulse={prevPulse} />
            </button>
            <button className={transport} disabled={!hasTrack} aria-label={loading ? 'Loading' : playing ? 'Pause' : 'Play'} onClick={togglePlay}>
              {loading ? <PillLoader size={22} /> : <PlayPauseIcon playing={playing} size={28} />}
            </button>
            <button
              className={transport}
              disabled={!hasTrack || !hasNext}
              aria-label="Next"
              onClick={next}
            >
              <ForwardIcon size={26} pulse={nextPulse} />
            </button>
          </div>
          <button
            className={`${toggle} hidden @[460px]/pill:grid`}
            aria-label={repeat === 'one' ? 'Repeat one' : repeat === 'all' ? 'Repeat all' : 'Repeat'}
            aria-pressed={repeat !== 'off'}
            onClick={() => (setRepeatPulse((n) => n + 1), cycleRepeat())}
          >
            {repeat === 'one' ? <RepeatOneIcon size={28} pulse={repeatPulse} /> : <RepeatIcon size={28} pulse={repeatPulse} />}
          </button>
        </div>

        <div className="h-full min-w-0 overflow-hidden px-1.5 @[560px]/pill:px-3">
          <Lcd />
        </div>

        <div
          className="group/actions relative flex shrink-0 items-center justify-end gap-1 @[560px]/pill:gap-[9px]"
          data-volume-open={volumeOpen || undefined}
          // A moment's grace: the level sits a few pixels from the speaker, and the
          // pointer crossing that gap (or overshooting the bar) shouldn't close it.
          onPointerEnter={() => {
            if (volumeHideTimerRef.current) {
              clearTimeout(volumeHideTimerRef.current);
              volumeHideTimerRef.current = null;
            }
          }}
          onPointerLeave={() => {
            if (volumeHideTimerRef.current) clearTimeout(volumeHideTimerRef.current);
            volumeHideTimerRef.current = setTimeout(() => {
              volumeHideTimerRef.current = null;
              setVolumeOpen(false);
            }, VOLUME_LEAVE_GRACE_MS);
          }}
          onBlur={(e) => {
            if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setVolumeOpen(false);
          }}
        >
          <FavoriteButton videoId={videoId} className={fading} />
          {track && <TrackMenu track={track} className={fading} placement="above-end" variant="now-playing" />}
          {/* Always here: the panel itself says whether this track has lyrics, and from where. */}
          <button className={fading} aria-label="Lyrics" aria-pressed={sidePanel === 'lyrics'} onClick={() => toggleSidePanel('lyrics')}>
            {sidePanel === 'lyrics' ? <LyricsActiveIcon size={18} /> : <LyricsIcon size={18} />}
          </button>
          <button
            className={fading}
            aria-label="Up Next"
            aria-pressed={sidePanel === 'up-next'}
            onClick={() => toggleSidePanel('up-next')}
          >
            <UpNextIcon size={18} />
          </button>
          <button
            className={`${fading} relative`}
            aria-label="Friends Listening"
            aria-pressed={sidePanel === 'friends'}
            onClick={() => toggleSidePanel('friends')}
          >
            <Users size={16} />
            {friendsLive && (
              <span className="absolute top-1 right-0.5 size-1.5 rounded-full bg-emerald-400" />
            )}
          </button>
          <VolumeControl
            open={volumeOpen}
            onOpen={() => {
              if (volumeHideTimerRef.current) {
                clearTimeout(volumeHideTimerRef.current);
                volumeHideTimerRef.current = null;
              }
              setVolumeOpen(true);
            }}
            className={action}
          />
        </div>
          </div>
        </div>
      </div>
    </div>
  );
}
