import { artworkAtPixels } from '@/lib/artwork';
import { getPlayhead, usePlayer } from '@/state/player';

/**
 * Windows' media flyout (by the volume and on the lock screen), media keys
 * and Bluetooth headset buttons, through the Media Session API: the cover,
 * title and artist, play/pause/skip/seek, and the position.
 */
export function startMediaSession(): () => void {
  if (!('mediaSession' in navigator)) return () => {};
  const ms = navigator.mediaSession;
  const p = () => usePlayer.getState();
  const handlers: [MediaSessionAction, MediaSessionActionHandler][] = [
    ['play', () => p().status !== 'playing' && p().togglePlay()],
    ['pause', () => p().status === 'playing' && p().togglePlay()],
    ['nexttrack', () => p().next()],
    ['previoustrack', () => p().previous()],
    ['seekto', (d) => d.seekTime !== undefined && p().seek(d.seekTime)],
    ['seekforward', (d) => p().seek((getPlayhead()?.sec ?? 0) + (d.seekOffset ?? 10))],
    ['seekbackward', (d) => p().seek(Math.max(0, (getPlayhead()?.sec ?? 0) - (d.seekOffset ?? 10)))],
  ];
  for (const [action, handler] of handlers) {
    try {
      ms.setActionHandler(action, handler);
    } catch {
      // Not supported here.
    }
  }
  let lastId = '';
  const update = () => {
    const { nowPlaying, status, queue, index } = p();
    if (!nowPlaying) {
      ms.metadata = null;
      ms.playbackState = 'none';
      lastId = '';
      return;
    }
    if (nowPlaying.videoId !== lastId || ms.metadata?.title !== nowPlaying.title) {
      lastId = nowPlaying.videoId;
      const art = nowPlaying.artworkUrl;
      ms.metadata = new MediaMetadata({
        title: nowPlaying.title,
        artist: nowPlaying.artist,
        album: queue[index]?.track.album?.name ?? '',
        artwork: art ? [256, 512].map((px) => ({ src: artworkAtPixels(art, px), sizes: `${px}x${px}`, type: 'image/jpeg' })) : [],
      });
    }
    ms.playbackState = status === 'playing' || status === 'buffering' ? 'playing' : 'paused';
  };
  update();
  const off = usePlayer.subscribe(update);
  const position = setInterval(() => {
    const head = getPlayhead();
    const duration = p().nowPlaying?.durationSec ?? 0;
    if (!head || !duration || head.sec > duration) return;
    try {
      ms.setPositionState({ duration, position: head.sec, playbackRate: 1 });
    } catch {
      // A duration that's still 0.
    }
  }, 1000);
  return () => {
    off();
    clearInterval(position);
  };
}
