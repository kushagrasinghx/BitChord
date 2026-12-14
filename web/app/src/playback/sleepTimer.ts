import { create } from 'zustand';
import { getPlayhead, pauseForSleep, setSleepGain, setStopAfterTrack, usePlayer } from '@/state/player';
import { trackLog } from '@/playback/trackLog';

/**
 * The phone's sleep timer (SleepTimer.kt): pause after so many minutes, or at
 * the end of the playing song, optionally fading the last 30 seconds out.
 * The fade rides on the player's volume (setSleepGain), so the volume slider
 * stays where the listener left it and comes back once playback has paused.
 */

/** SleepTimer.FADE_OUT_DURATION_MS. */
export const SLEEP_FADE_MS = 30_000;
export const SLEEP_PRESETS = [5, 15, 30, 45, 60] as const;
export const CUSTOM_MIN = 5;
export const CUSTOM_MAX = 240;
export const CUSTOM_STEP = 5;

const PREFS_KEY = 'bitchord:sleep-timer';
const TICK_MS = 250;

interface SleepTimerState {
  /** When the timer pauses playback (epoch ms), or null. */
  endsAt: number | null;
  /** Pausing at the end of the playing song instead. */
  afterTrack: boolean;
  /** AppSettings.sleepTimerFadeOut: on by default, as on the phone. */
  fadeOut: boolean;
  /** The Custom row's last length, in minutes. */
  customMinutes: number;
}

function loadPrefs(): Pick<SleepTimerState, 'fadeOut' | 'customMinutes'> {
  try {
    const saved = JSON.parse(localStorage.getItem(PREFS_KEY) ?? '{}') as Partial<SleepTimerState>;
    return {
      fadeOut: saved.fadeOut ?? true,
      customMinutes: typeof saved.customMinutes === 'number' ? clampCustom(saved.customMinutes) : 90,
    };
  } catch {
    return { fadeOut: true, customMinutes: 90 };
  }
}

function savePrefs() {
  const { fadeOut, customMinutes } = useSleepTimer.getState();
  localStorage.setItem(PREFS_KEY, JSON.stringify({ fadeOut, customMinutes }));
}

export const clampCustom = (minutes: number) =>
  Math.min(CUSTOM_MAX, Math.max(CUSTOM_MIN, Math.round(minutes / CUSTOM_STEP) * CUSTOM_STEP));

export const useSleepTimer = create<SleepTimerState>()(() => ({ endsAt: null, afterTrack: false, ...loadPrefs() }));

let ticker: ReturnType<typeof setInterval> | null = null;

function run() {
  if (ticker) clearInterval(ticker);
  ticker = setInterval(tick, TICK_MS);
  tick();
}

/** An equal-power curve: the fade sounds even rather than dropping away at the end. */
const fadeGain = (remainingMs: number) =>
  remainingMs >= SLEEP_FADE_MS ? 1 : Math.sin((Math.max(0, remainingMs) / SLEEP_FADE_MS) * (Math.PI / 2));

function tick() {
  const { endsAt, afterTrack, fadeOut } = useSleepTimer.getState();
  if (endsAt !== null) {
    const remaining = endsAt - Date.now();
    if (remaining <= 0) {
      trackLog.i('sleep timer: pausing');
      pauseForSleep();
      finish();
      return;
    }
    setSleepGain(fadeOut ? fadeGain(remaining) : 1);
    return;
  }
  if (afterTrack) {
    const head = getPlayhead();
    const duration = usePlayer.getState().nowPlaying?.durationSec ?? 0;
    if (!fadeOut || !head || !duration) {
      setSleepGain(1);
      return;
    }
    setSleepGain(fadeGain((duration - head.sec) * 1000));
    return;
  }
  finish();
}

/** Clears the timer; the fade lifts once the pause has landed, so the next play is at full volume. */
function finish() {
  if (ticker) clearInterval(ticker);
  ticker = null;
  setStopAfterTrack(null);
  useSleepTimer.setState({ endsAt: null, afterTrack: false });
  setTimeout(() => {
    if (!useSleepTimer.getState().endsAt && !useSleepTimer.getState().afterTrack) setSleepGain(1);
  }, 400);
}

export function startSleepTimer(minutes: number): void {
  setStopAfterTrack(null);
  useSleepTimer.setState({ endsAt: Date.now() + minutes * 60_000, afterTrack: false });
  trackLog.i(`sleep timer: ${minutes} min`);
  run();
}

export function sleepAfterThisSong(): void {
  useSleepTimer.setState({ endsAt: null, afterTrack: true });
  setStopAfterTrack(() => {
    trackLog.i('sleep timer: stopped after the song');
    finish();
  });
  trackLog.i('sleep timer: after this song');
  run();
}

export function cancelSleepTimer(): void {
  if (ticker) clearInterval(ticker);
  ticker = null;
  setStopAfterTrack(null);
  useSleepTimer.setState({ endsAt: null, afterTrack: false });
  setSleepGain(1);
}

export function setSleepFadeOut(on: boolean): void {
  useSleepTimer.setState({ fadeOut: on });
  savePrefs();
  if (!on) setSleepGain(1);
}

export function setCustomMinutes(minutes: number): void {
  useSleepTimer.setState({ customMinutes: clampCustom(minutes) });
  savePrefs();
}

/** "1 h 30 min", "45 min". */
export function sleepDuration(minutes: number): string {
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  if (!h) return `${m} min`;
  return m ? `${h} h ${m} min` : h === 1 ? '1 hour' : `${h} hours`;
}

/** "12:04" left, for the menu's row while a timer runs. */
export function formatCountdown(ms: number): string {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const mm = h ? String(m).padStart(2, '0') : String(m);
  return `${h ? `${h}:` : ''}${mm}:${String(s).padStart(2, '0')}`;
}
