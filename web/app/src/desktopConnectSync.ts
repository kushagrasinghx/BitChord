import { useEffect } from 'react';
import {
  REPEAT_ALL,
  REPEAT_OFF,
  REPEAT_ONE,
  resolveJumpTarget,
  validateUpcomingWindowEdit,
  type ConnectCommand,
  type ConnectPlaybackReport,
  type ConnectRepeatMode,
  type ConnectTrack,
  type PublishedWindow,
} from '@bitchord/shared/connect';
import type { Track } from '@/data/music/types';
import { desktop } from '@/desktop';
import { artworkAtPixels } from '@/lib/artwork';
import { controlsLocked } from '@/party/useParty';
import type { QueueEntry } from '@/playback/queue/timeline';
import { connectPlayer, getAudio, getPlayhead, usePlayer, type NowPlaying, type RepeatMode } from '@/state/player';

const PUBLISH_TICK_MS = 1000;

export function toConnectRepeat(mode: RepeatMode): ConnectRepeatMode {
  if (mode === 'one') return REPEAT_ONE;
  if (mode === 'all') return REPEAT_ALL;
  return REPEAT_OFF;
}

export function fromConnectRepeat(mode: ConnectRepeatMode): RepeatMode {
  if (mode === REPEAT_ONE) return 'one';
  if (mode === REPEAT_ALL) return 'all';
  return 'off';
}

export function entryToConnectTrack(entry: QueueEntry): ConnectTrack {
  const { track, tier } = entry;
  return {
    videoId: track.videoId,
    title: track.title,
    artist: track.artists.map((a) => a.name).join(', '),
    albumName: track.album?.name ?? null,
    thumbnailUrl: track.thumbnail ? artworkAtPixels(track.thumbnail, 400) : null,
    durationMs: track.durationSec && track.durationSec > 0 ? Math.round(track.durationSec * 1000) : null,
    isVideo: false,
    fromAutoplay: tier === 'autoplay',
  };
}

export function nowPlayingToConnectTrack(
  nowPlaying: NowPlaying,
  activeEntry: QueueEntry | undefined,
  durationMs: number,
): ConnectTrack {
  const thumb = activeEntry?.track.thumbnail ?? nowPlaying.artworkUrl;
  return {
    videoId: nowPlaying.videoId,
    title: nowPlaying.title || activeEntry?.track.title || '',
    artist: nowPlaying.artist || (activeEntry ? activeEntry.track.artists.map((a) => a.name).join(', ') : ''),
    albumName: activeEntry?.track.album?.name ?? null,
    thumbnailUrl: thumb ? artworkAtPixels(thumb, 400) : null,
    durationMs: durationMs > 0 ? durationMs : null,
    isVideo: false,
    fromAutoplay: activeEntry?.tier === 'autoplay',
  };
}

export function connectTrackToTrack(wire: ConnectTrack): Track {
  const artists = wire.artist
    .split(',')
    .map((s) => s.trim())
    .filter((s) => s.length > 0)
    .map((name) => ({ name, id: null }));
  const albumName = wire.albumName?.trim() || null;
  const durationSec = wire.durationMs && wire.durationMs > 0 ? Math.round(wire.durationMs / 1000) : null;
  return {
    videoId: wire.videoId,
    title: wire.title,
    artists,
    album: albumName ? { name: albumName, id: null } : null,
    durationSec,
    explicit: false,
    thumbnail: wire.thumbnailUrl?.trim() || null,
    index: null,
    plays: null,
  };
}

export function captureConnectPlaybackReport(): ConnectPlaybackReport {
  const state = usePlayer.getState();
  const audio = getAudio();
  const playhead = getPlayhead();
  const activeEntry = state.index >= 0 ? state.queue[state.index] : undefined;

  const audioDurationSec = audio && Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : 0;
  const metaDurationSec =
    state.nowPlaying && state.nowPlaying.durationSec > 0
      ? state.nowPlaying.durationSec
      : (activeEntry?.track.durationSec ?? 0);
  const durationSec = audioDurationSec || metaDurationSec;
  const durationMs = durationSec > 0 ? Math.round(durationSec * 1000) : 0;

  const rawPosSec = playhead ? Math.max(0, playhead.sec) : 0;
  const positionMs = durationMs > 0 ? Math.min(Math.round(rawPosSec * 1000), durationMs) : Math.round(rawPosSec * 1000);

  const currentTrack = state.nowPlaying
    ? nowPlayingToConnectTrack(state.nowPlaying, activeEntry, durationMs)
    : activeEntry
      ? entryToConnectTrack(activeEntry)
      : null;

  return {
    tracks: state.queue.map(entryToConnectTrack),
    queueIndex: state.index,
    currentTrack,
    isPlaying: state.status === 'playing',
    isLoading: state.status === 'loading',
    buffering: state.status === 'buffering',
    positionMs,
    durationMs,
    volume: state.muted ? 0 : Math.min(1, Math.max(0, state.volume)),
    repeatMode: toConnectRepeat(state.repeat),
    shuffle: state.shuffle,
  };
}

export function applyConnectCommand(
  command: ConnectCommand,
  publishedWindow: PublishedWindow | null,
  callbacks: { forceResync: () => void; invalidateWindow: () => void },
): void {
  const player = usePlayer.getState();
  const locked = controlsLocked();
  switch (command.action) {
    case 'play':
      connectPlayer.play();
      break;
    case 'pause':
      connectPlayer.pause();
      break;
    case 'togglePlayPause':
      if (player.status === 'loading' || player.status === 'buffering') {
        connectPlayer.pause();
      } else {
        player.togglePlay();
      }
      break;
    case 'stop':
      if (locked) connectPlayer.pause();
      else connectPlayer.stop();
      break;
    case 'seek':
      if (locked) return;
      player.seek(Math.max(0, command.positionMs) / 1000);
      break;
    case 'next':
      if (locked) return;
      player.next();
      break;
    case 'previous':
      if (locked) return;
      player.previous();
      break;
    case 'setVolume':
      player.setVolume(Math.min(1, Math.max(0, command.volume)));
      break;
    case 'setRepeat':
      if (locked) return;
      connectPlayer.setRepeat(fromConnectRepeat(command.repeatMode));
      break;
    case 'setShuffle':
      if (locked) return;
      connectPlayer.setShuffle(command.shuffle);
      break;
    case 'loadQueue': {
      if (locked || command.tracks.length === 0) return;
      const tracks = command.tracks.map(connectTrackToTrack);
      const tiers = command.tracks.map((t) => (t.fromAutoplay ? ('autoplay' as const) : ('context' as const)));
      callbacks.invalidateWindow();
      void connectPlayer.loadQueue(
        tracks,
        tiers,
        command.index,
        Math.max(0, command.positionMs) / 1000,
        command.play,
        command.repeatMode !== undefined ? fromConnectRepeat(command.repeatMode) : undefined,
      );
      break;
    }
    case 'updateUpcoming': {
      if (locked) return;
      const liveIds = player.queue.map((e) => e.track.videoId);
      const bounds = validateUpcomingWindowEdit(liveIds, player.index, publishedWindow, command.windowRev);
      if (!bounds) {
        callbacks.forceResync();
        return;
      }
      const tracks = command.tracks.map(connectTrackToTrack);
      const tiers = command.tracks.map((t) => (t.fromAutoplay ? ('autoplay' as const) : ('user' as const)));
      callbacks.invalidateWindow();
      connectPlayer.replaceUpcomingSlice(bounds.replaceStart, bounds.replaceEnd, tracks, tiers);
      break;
    }
    case 'jumpTo': {
      if (locked) return;
      const liveIds = player.queue.map((e) => e.track.videoId);
      const targetIndex = resolveJumpTarget(liveIds, publishedWindow, command.videoId, command.index);
      if (targetIndex === null) {
        callbacks.forceResync();
        return;
      }
      void connectPlayer.jumpToIndex(targetIndex, Math.max(0, command.positionMs) / 1000, command.play);
      break;
    }
  }
}

/**
 * Desktop-only LAN Connect bridge: publishes live playback/queue state to Electron's
 * ConnectHost and executes incoming remote commands from paired BitChord Android devices.
 */
export function useDesktopConnectSync(): void {
  useEffect(() => {
    const connectApi = desktop?.connect;
    if (!connectApi) return;

    const publish = () => {
      connectApi.publish(captureConnectPlaybackReport());
    };

    let boundAudio: HTMLAudioElement | null = null;
    const bindAudio = () => {
      const audio = getAudio();
      if (audio === boundAudio) return;
      if (boundAudio) {
        boundAudio.removeEventListener('seeked', publish);
        boundAudio.removeEventListener('durationchange', publish);
        boundAudio.removeEventListener('playing', publish);
        boundAudio.removeEventListener('pause', publish);
        boundAudio.removeEventListener('waiting', publish);
      }
      boundAudio = audio;
      if (boundAudio) {
        boundAudio.addEventListener('seeked', publish);
        boundAudio.addEventListener('durationchange', publish);
        boundAudio.addEventListener('playing', publish);
        boundAudio.addEventListener('pause', publish);
        boundAudio.addEventListener('waiting', publish);
      }
    };

    bindAudio();
    publish();

    const unsubPlayer = usePlayer.subscribe((state, prev) => {
      bindAudio();
      if (
        state.nowPlaying !== prev.nowPlaying ||
        state.status !== prev.status ||
        state.index !== prev.index ||
        state.queue !== prev.queue ||
        state.volume !== prev.volume ||
        state.muted !== prev.muted ||
        state.repeat !== prev.repeat ||
        state.shuffle !== prev.shuffle ||
        state.deck !== prev.deck
      ) {
        publish();
      }
    });

    const unsubCommand = connectApi.onCommand(({ command, window: publishedWindow }) => {
      applyConnectCommand(command, publishedWindow, {
        forceResync: () => connectApi.forceResync(),
        invalidateWindow: () => connectApi.invalidateWindow(),
      });
      publish();
    });

    const timer = window.setInterval(() => {
      const s = usePlayer.getState();
      if (s.status === 'playing' || s.status === 'buffering' || s.status === 'loading') {
        publish();
      }
    }, PUBLISH_TICK_MS);

    return () => {
      unsubPlayer();
      unsubCommand();
      window.clearInterval(timer);
      if (boundAudio) {
        boundAudio.removeEventListener('seeked', publish);
        boundAudio.removeEventListener('durationchange', publish);
        boundAudio.removeEventListener('playing', publish);
        boundAudio.removeEventListener('pause', publish);
        boundAudio.removeEventListener('waiting', publish);
      }
    };
  }, []);
}
