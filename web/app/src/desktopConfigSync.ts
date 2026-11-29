import { desktop } from './desktop';
import { usePlayer } from './state/player';
import { useHistorySettings } from './playback/historyReporting';
import { useSpotifySettings } from './data/spotify/canvas';
import { useAppleSettings } from './data/apple/motionArt';

/**
 * Mirrors the web app's settings into the desktop app's config/settings.json
 * (inside the user's Music folder). Runs only in the desktop app.
 */
export function startConfigSync(): (() => void) | undefined {
  if (!desktop?.config) return;

  const cfg = desktop.config;

  const pushPlayer = () => {
    const s = usePlayer.getState();
    void cfg.set({
      player: {
        shuffle: s.shuffle,
        repeat: s.repeat,
        autoplay: s.autoplay,
        volume: s.volume,
        muted: s.muted,
        crossfadeSec: s.crossfadeSec,
        automix: s.automix,
        automixBars: s.automixBars,
        showNerdStats: s.showNerdStats,
        preferMusicOnly: s.preferMusicOnly,
      },
    });
  };
  pushPlayer();
  const unsubPlayer = usePlayer.subscribe(pushPlayer);

  const pushHistory = () => void cfg.set({ history: { share: useHistorySettings.getState().share } });
  pushHistory();
  const unsubHistory = useHistorySettings.subscribe(pushHistory);

  const pushSpotify = () => void cfg.set({ spotify: { canvas: useSpotifySettings.getState().canvas } });
  pushSpotify();
  const unsubSpotify = useSpotifySettings.subscribe(pushSpotify);

  const pushApple = () => {
    const s = useAppleSettings.getState();
    void cfg.set({ apple: { artistArt: s.artistArt, motion: s.motion } });
  };
  pushApple();
  const unsubApple = useAppleSettings.subscribe(pushApple);

  return () => {
    unsubPlayer();
    unsubHistory();
    unsubSpotify();
    unsubApple();
  };
}