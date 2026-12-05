import { useEffect } from 'react';
import { artworkAtPixels } from '@/lib/artwork';
import { desktop } from '@/lib/desktop';
import { usePlayer } from '@/state/player';
import { ringAlarm } from './alarm';

/**
 * The taskbar thumbnail's previous / play-pause / next buttons (main.ts,
 * setThumbarButtons): their clicks drive the player, and the player's state
 * keeps their icons, and the window title, current.
 */
export function useDesktopMedia(): void {
  useEffect(() => {
    if (!desktop) return;
    const off = desktop.onMedia((action) => {
      const player = usePlayer.getState();
      if (action === 'alarm') return void ringAlarm();
      if (action === 'open-alarm') return void (location.hash = '', window.history.pushState({}, '', '/settings'), dispatchEvent(new PopStateEvent('popstate')));
      if (action === 'pause') {
        if (player.status === 'playing' || player.status === 'buffering') player.togglePlay();
      } else if (action === 'toggle') player.togglePlay();
      else if (action === 'next') player.next();
      else player.previous();
    });
    const report = () => {
      const s = usePlayer.getState();
      desktop?.reportPlayback({
        playing: s.status === 'playing' || s.status === 'buffering' || s.status === 'loading',
        hasTrack: !!s.nowPlaying,
        title: s.nowPlaying?.title ?? '',
        artist: s.nowPlaying?.artist ?? '',
        artworkUrl: s.nowPlaying?.artworkUrl ? artworkAtPixels(s.nowPlaying.artworkUrl, 256) : '',
      });
    };
    report();
    const unsubscribe = usePlayer.subscribe(report);
    return () => {
      off();
      unsubscribe();
    };
  }, []);
}
