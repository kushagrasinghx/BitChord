import { create } from 'zustand';
import { onTrackEnded, usePlayer } from '@/state/player';

/** Preset timer durations in minutes. */
export const SLEEP_TIMER_PRESETS = [15, 30, 45, 60, 90] as const;
export type SleepTimerPreset = (typeof SLEEP_TIMER_PRESETS)[number];

interface SleepTimerState {
  mode: null | 'end-of-track' | 'timed';
  preset: SleepTimerPreset | 'end-of-track' | null;
  /** Wall-clock ms when playback pauses (timed mode). */
  fireAt: number | null;
  /** Remaining seconds while a timed countdown is active. */
  remainingSec: number | null;

  set: (preset: SleepTimerPreset | 'end-of-track') => void;
  cancel: () => void;
}

let tickId: ReturnType<typeof setInterval> | null = null;
let unsubPlayer: (() => void) | null = null;
let unsubEnded: (() => void) | null = null;

function clearInternals() {
  if (tickId !== null) {
    clearInterval(tickId);
    tickId = null;
  }
  if (unsubPlayer) {
    unsubPlayer();
    unsubPlayer = null;
  }
  if (unsubEnded) {
    unsubEnded();
    unsubEnded = null;
  }
}

export const useSleepTimer = create<SleepTimerState>()((set, get) => ({
  mode: null,
  preset: null,
  fireAt: null,
  remainingSec: null,

  set(preset) {
    clearInternals();

    if (preset === 'end-of-track') {
      set({ mode: 'end-of-track', preset, fireAt: null, remainingSec: null });

      const stopAndCancel = () => {
        usePlayer.getState().pause();
        get().cancel();
      };

      // Fires at the natural end of the current track (including repeat-one).
      unsubEnded = onTrackEnded(stopAndCancel);

      // Fires if crossfade, AutoMix, or manual skip advances before `ended`.
      const initial = usePlayer.getState();
      let trackedEntryId = initial.queue[initial.index]?.entryId ?? null;
      let trackedVideoId = initial.nowPlaying?.videoId ?? null;

      unsubPlayer = usePlayer.subscribe((state) => {
        const currentEntryId = state.queue[state.index]?.entryId ?? null;
        const currentVideoId = state.nowPlaying?.videoId ?? null;

        // If started while idle, latch onto the first track instead of firing immediately.
        if (trackedEntryId === null && trackedVideoId === null) {
          trackedEntryId = currentEntryId;
          trackedVideoId = currentVideoId;
          return;
        }

        const moved =
          trackedEntryId !== null
            ? currentEntryId !== null && currentEntryId !== trackedEntryId
            : currentVideoId !== null && currentVideoId !== trackedVideoId;

        if (moved) stopAndCancel();
      });
      return;
    }

    const fireAt = Date.now() + preset * 60 * 1000;
    set({ mode: 'timed', preset, fireAt, remainingSec: preset * 60 });

    tickId = setInterval(() => {
      const target = get().fireAt;
      if (target === null) return;
      const remaining = Math.max(0, Math.ceil((target - Date.now()) / 1000));
      if (remaining <= 0) {
        usePlayer.getState().pause();
        get().cancel();
      } else {
        set({ remainingSec: remaining });
      }
    }, 1000);
  },

  cancel() {
    clearInternals();
    set({ mode: null, preset: null, fireAt: null, remainingSec: null });
  },
}));
