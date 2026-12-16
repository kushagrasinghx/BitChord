import { desktop } from './desktop';
import { usePlayer } from './state/player';
import { useHistorySettings } from './playback/historyReporting';
import { useSpotifySettings } from './data/spotify/canvas';
import { isMotionQuality, useAppleSettings } from './data/apple/motionArt';
import { useArtistSignatureSettings } from './data/artistSignature';
import { orderedSources, type LyricsSourceId } from './lyrics/sources';
import { useLyricsSettings } from './lyrics/settings';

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
        syncSong: s.syncSong,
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
    void cfg.set({ apple: { artistArt: s.artistArt, motion: s.motion, motionQuality: s.motionQuality } });
  };
  const unsubApple = useAppleSettings.subscribe(pushApple);

  const pushSignature = () => {
    const s = useArtistSignatureSettings.getState();
    void cfg.set({ signature: { enabled: s.enabled, apiUrl: s.apiUrl } });
  };
  const pushLyrics = () => {
    const s = useLyricsSettings.getState();
    void cfg.set({
      lyrics: {
        order: s.order,
        disabled: s.disabled,
        preferSyllables: s.preferSyllables,
        offsetMs: s.offsetMs,
      },
    });
  };
  let cancelled = false;
  void cfg
    .get()
    .then((saved) => {
      if (cancelled) return;
      const apple = saved?.apple;
      if (apple && typeof apple === 'object') {
        const entry = apple as { artistArt?: unknown; motion?: unknown; motionQuality?: unknown };
        useAppleSettings.getState().hydrate({
          ...(typeof entry.artistArt === 'boolean' && { artistArt: entry.artistArt }),
          ...(typeof entry.motion === 'boolean' && { motion: entry.motion }),
          ...(isMotionQuality(entry.motionQuality) && { motionQuality: entry.motionQuality }),
        });
      } else {
        pushApple();
      }
      const sig = saved?.signature;
      if (sig && typeof sig === 'object') {
        const entry = sig as { enabled?: unknown; apiUrl?: unknown };
        useArtistSignatureSettings.getState().hydrate({
          ...(typeof entry.enabled === 'boolean' && { enabled: entry.enabled }),
          ...(typeof entry.apiUrl === 'string' && { apiUrl: entry.apiUrl }),
        });
      } else {
        pushSignature();
      }
      const lyrics = saved?.lyrics;
      if (lyrics && typeof lyrics === 'object') {
        const entry = lyrics as { order?: unknown; disabled?: unknown; preferSyllables?: unknown; offsetMs?: unknown };
        useLyricsSettings.getState().hydrate({
          ...(Array.isArray(entry.order) && {
            order: orderedSources(entry.order.filter((id): id is LyricsSourceId => typeof id === 'string')),
          }),
          ...(Array.isArray(entry.disabled) && {
            disabled: entry.disabled.filter((id): id is LyricsSourceId => typeof id === 'string'),
          }),
          ...(typeof entry.preferSyllables === 'boolean' && { preferSyllables: entry.preferSyllables }),
          ...(typeof entry.offsetMs === 'number' && Number.isFinite(entry.offsetMs) && { offsetMs: entry.offsetMs }),
        });
      } else {
        pushLyrics();
      }
    })
    .catch(() => {
      pushApple();
      pushSignature();
      pushLyrics();
    });
  const unsubSignature = useArtistSignatureSettings.subscribe(pushSignature);
  const unsubLyrics = useLyricsSettings.subscribe(pushLyrics);

  return () => {
    cancelled = true;
    unsubPlayer();
    unsubHistory();
    unsubSpotify();
    unsubApple();
    unsubSignature();
    unsubLyrics();
  };
}