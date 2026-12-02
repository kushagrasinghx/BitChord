import { useEffect, useRef } from 'react';
import { fetchLastPlayedFromYouTube } from '@/data/music/api';
import type { Track } from '@/data/music/types';
import { desktop, type SavedPlayback } from '@/desktop';
import { useYtAuth, ytAuthSnapshot } from '@/extension/useYtAuth';
import type { QueueSource } from '@/playback/queue/timeline';
import { trackLog } from '@/playback/trackLog';
import { getAudio, getPlayhead, restoreLastPlayback, usePlayer } from '@/state/player';

const SAVE_INTERVAL_MS = 5_000;
const ROUNDING_TOLERANCE_SEC = 5;
const RESYNC_MIN_INTERVAL_MS = 5_000;
/** Rewind a resumed timestamp by a few seconds so playback picks up slightly before where it stopped. */
export const RESUME_REWIND_SEC = 4;

export function rewindResumePosition(positionSec: number): number {
  if (!Number.isFinite(positionSec) || positionSec <= 0) return 0;
  return Math.max(0, positionSec - RESUME_REWIND_SEC);
}

export interface ResumeChoice {
  track: Track;
  positionSec: number;
  source?: QueueSource | null;
}

/**
 * Picks what to restore when the user is signed in to YouTube:
 * - Uses YouTube's last played track on that account and YouTube's timespan.
 * - If YouTube didn't return a timespan (0s) for the same track that was just
 *   saved locally in config/playback.json (or is within rounding tolerance of
 *   the local timestamp), keeps the more exact local timestamp.
 * - Falls back to local config/playback.json if YouTube history has no track.
 */
export function chooseSignedInResume(
  ytResult: { track: Track; positionSec: number } | null,
  localSaved: SavedPlayback | null,
  activeAccountId: string | null,
): ResumeChoice | null {
  const localMatchesAccount =
    localSaved !== null && (localSaved.accountId === activeAccountId || localSaved.accountId === null);

  if (ytResult) {
    const sameTrack = localMatchesAccount && localSaved.track.videoId === ytResult.track.videoId;
    let positionSec = ytResult.positionSec;
    if (sameTrack && localSaved.positionSec > 0) {
      if (positionSec <= 0 || Math.abs(positionSec - localSaved.positionSec) <= ROUNDING_TOLERANCE_SEC) {
        positionSec = localSaved.positionSec;
      }
    }
    return {
      track: {
        ...ytResult.track,
        durationSec: ytResult.track.durationSec ?? (sameTrack ? localSaved.track.durationSec : null),
        thumbnail: ytResult.track.thumbnail ?? (sameTrack ? localSaved.track.thumbnail : null),
      },
      positionSec,
      source: sameTrack ? localSaved.source : { title: 'Recently Played', type: 'other' },
    };
  }

  if (localMatchesAccount) {
    return {
      track: localSaved.track,
      positionSec: localSaved.positionSec,
      source: localSaved.source,
    };
  }

  return null;
}

function capturePlaybackSnapshot(): SavedPlayback | null {
  const { queue, index, nowPlaying } = usePlayer.getState();
  if (!nowPlaying) return null;
  const entry = queue[index];
  const baseTrack = entry?.track.videoId === nowPlaying.videoId ? entry.track : null;
  const track: Track = baseTrack
    ? {
        ...baseTrack,
        title: baseTrack.title || nowPlaying.title,
        thumbnail: baseTrack.thumbnail ?? nowPlaying.artworkUrl,
        durationSec: baseTrack.durationSec ?? (nowPlaying.durationSec > 0 ? nowPlaying.durationSec : null),
      }
    : {
        videoId: nowPlaying.videoId,
        title: nowPlaying.title,
        artists: nowPlaying.artist ? [{ name: nowPlaying.artist, id: null }] : [],
        album: null,
        durationSec: nowPlaying.durationSec > 0 ? nowPlaying.durationSec : null,
        explicit: false,
        thumbnail: nowPlaying.artworkUrl,
        index: null,
        plays: null,
      };
  const playhead = getPlayhead();
  const positionSec = playhead ? Math.max(0, playhead.sec) : 0;
  const durationSec = nowPlaying.durationSec > 0 ? nowPlaying.durationSec : (track.durationSec ?? 0);
  const auth = ytAuthSnapshot();
  const accountId = auth.signedIn && auth.active ? auth.active.id : 'anonymous';
  return {
    accountId,
    track,
    positionSec,
    durationSec,
    source: entry?.source ?? null,
    savedAt: Date.now(),
  };
}

/**
 * Desktop-only playback persistence:
 * 1. Saves the playing/paused track and its timestamp to config/playback.json
 *    during playback and immediately before close.
 * 2. On launch (and when bringing an idle/paused window back from the tray or
 *    background), restores from YouTube history (plus timespan) when signed in,
 *    or from config/playback.json when signed out (or offline).
 */
export function useDesktopPlaybackSync(): void {
  const authStatus = useYtAuth();
  const authReady = authStatus.state !== 'checking';
  const signedIn = authStatus.state === 'ready' && authStatus.auth.signedIn;
  const activeId = signedIn ? (authStatus.auth.active?.id ?? null) : null;

  const restoredKeyRef = useRef<string | null>(null);
  const restoredVideoRef = useRef<string | null>(null);
  const restoringRef = useRef(false);
  const lastYtVideoRef = useRef<string | null>(null);
  const lastYtSyncAtRef = useRef<number>(0);
  const userInteractedRef = useRef(false);

  // Save playback state to config/playback.json while playing and on window close.
  useEffect(() => {
    const playbackApi = desktop?.playback;
    if (!playbackApi) return;

    const push = () => {
      if (!userInteractedRef.current) return;
      const snapshot = capturePlaybackSnapshot();
      if (snapshot) void playbackApi.set(snapshot);
    };
    const saveNow = () => {
      if (!userInteractedRef.current) return;
      const snapshot = capturePlaybackSnapshot();
      if (snapshot) playbackApi.saveNow(snapshot);
    };

    let boundAudio: HTMLAudioElement | null = null;
    const bindAudioSeek = () => {
      const audio = getAudio();
      if (audio === boundAudio) return;
      boundAudio?.removeEventListener('seeked', push);
      boundAudio = audio;
      boundAudio?.addEventListener('seeked', push);
    };
    bindAudioSeek();

    const unsub = usePlayer.subscribe((state, prev) => {
      bindAudioSeek();
      if (restoringRef.current) return;
      if (
        state.status === 'playing' ||
        state.status === 'loading' ||
        state.deck !== prev.deck ||
        (state.nowPlaying && state.nowPlaying.videoId !== restoredVideoRef.current)
      ) {
        userInteractedRef.current = true;
      }
      if (
        state.nowPlaying?.videoId !== prev.nowPlaying?.videoId ||
        state.status !== prev.status ||
        state.deck !== prev.deck
      ) {
        push();
      }
    });

    const timer = setInterval(() => {
      if (usePlayer.getState().status === 'playing') push();
    }, SAVE_INTERVAL_MS);

    const onHide = () => {
      if (document.visibilityState === 'hidden') saveNow();
    };
    window.addEventListener('beforeunload', saveNow);
    window.addEventListener('pagehide', saveNow);
    document.addEventListener('visibilitychange', onHide);

    return () => {
      saveNow();
      unsub();
      boundAudio?.removeEventListener('seeked', push);
      clearInterval(timer);
      window.removeEventListener('beforeunload', saveNow);
      window.removeEventListener('pagehide', saveNow);
      document.removeEventListener('visibilitychange', onHide);
    };
  }, []);

  // Restore last played song and timespan when the app opens, signs in, or returns from tray/background.
  useEffect(() => {
    const playbackApi = desktop?.playback;
    if (!playbackApi || !authReady) return;

    const key = signedIn ? `yt:${activeId ?? 'unknown'}` : 'local';
    let cancelled = false;

    const applyRestore = (choice: ResumeChoice, replace: boolean) => {
      const previousRestored = restoredVideoRef.current;
      // Set before restoreLastPlayback so the synchronous Zustand subscriber
      // recognises this update as a restore, not user-initiated playback.
      restoredVideoRef.current = choice.track.videoId;
      restoringRef.current = true;
      try {
        const rewoundPosition = rewindResumePosition(choice.positionSec);
        if (!restoreLastPlayback({ ...choice, positionSec: rewoundPosition, replace })) {
          restoredVideoRef.current = previousRestored;
          return false;
        }
        return true;
      } finally {
        restoringRef.current = false;
      }
    };

    const syncFromYouTube = async (isInitial: boolean) => {
      const now = Date.now();
      if (!isInitial && now - lastYtSyncAtRef.current < RESYNC_MIN_INTERVAL_MS) return;
      lastYtSyncAtRef.current = now;

      const [localSaved, ytResult] = await Promise.all([
        playbackApi.get().catch(() => null),
        fetchLastPlayedFromYouTube().catch((error: unknown) => {
          trackLog.w(`resume: failed reading YouTube history: ${String(error)}`);
          return null;
        }),
      ]);
      if (cancelled) return;

      const player = usePlayer.getState();
      if (player.status === 'playing' || player.status === 'loading') return;

      if (isInitial) {
        if (userInteractedRef.current || (player.nowPlaying !== null && restoredVideoRef.current === null)) return;
        const choice = chooseSignedInResume(ytResult, localSaved, activeId);
        if (ytResult) lastYtVideoRef.current = ytResult.track.videoId;
        restoredKeyRef.current = key;
        if (choice) {
          const replace = restoredVideoRef.current !== null && !userInteractedRef.current;
          applyRestore(choice, replace);
        }
        return;
      }

      // Window re-shown / focused while idle or paused: if YouTube's latest song
      // changed (played on phone / another device), sync to the new song.
      if (!ytResult) return;
      const previousYtVideo = lastYtVideoRef.current;
      lastYtVideoRef.current = ytResult.track.videoId;

      const currentVideoId = player.nowPlaying?.videoId ?? null;
      const ytChanged = previousYtVideo !== null && ytResult.track.videoId !== previousYtVideo;
      if (currentVideoId === null || (ytChanged && ytResult.track.videoId !== currentVideoId)) {
        applyRestore(
          {
            track: ytResult.track,
            positionSec: ytResult.positionSec,
            source: { title: 'Recently Played', type: 'other' },
          },
          currentVideoId !== null,
        );
      }
    };

    if (restoredKeyRef.current !== key) {
      if (signedIn) {
        void syncFromYouTube(true);
      } else {
        void (async () => {
          const localSaved = await playbackApi.get().catch(() => null);
          if (cancelled) return;
          restoredKeyRef.current = key;
          const player = usePlayer.getState();
          if (userInteractedRef.current || player.nowPlaying !== null) return;
          if (localSaved) {
            applyRestore(
              {
                track: localSaved.track,
                positionSec: localSaved.positionSec,
                source: localSaved.source,
              },
              false,
            );
          }
        })();
      }
    }

    if (!signedIn) {
      return () => {
        cancelled = true;
      };
    }

    const onReturn = () => {
      if (document.visibilityState === 'visible') void syncFromYouTube(false);
    };
    window.addEventListener('focus', onReturn);
    document.addEventListener('visibilitychange', onReturn);

    return () => {
      cancelled = true;
      window.removeEventListener('focus', onReturn);
      document.removeEventListener('visibilitychange', onReturn);
    };
  }, [authReady, signedIn, activeId]);
}
