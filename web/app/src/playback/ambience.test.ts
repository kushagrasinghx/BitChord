import { describe, expect, it } from 'vitest';
import { AMBIENCE_SOUNDS, formatFocusCountdown, generateNoiseSamples, useFocusAmbience } from './ambience';

describe('ambience & focus timer', () => {
  it('formats countdowns cleanly in MM:SS', () => {
    expect(formatFocusCountdown(25 * 60_000)).toBe('25:00');
    expect(formatFocusCountdown(61_000)).toBe('01:01');
    expect(formatFocusCountdown(0)).toBe('00:00');
  });

  it('generates bounded noise samples for each ambient soundscape', () => {
    for (const s of AMBIENCE_SOUNDS) {
      if (s.id === 'off') continue;
      const samples = generateNoiseSamples(s.id, 1024);
      expect(samples.length).toBe(1024);
      let maxAbs = 0;
      for (const v of samples) maxAbs = Math.max(maxAbs, Math.abs(v));
      expect(maxAbs).toBeGreaterThan(0);
      expect(maxAbs).toBeLessThan(2);
    }
  });

  it('updates focus timer state cleanly', () => {
    const store = useFocusAmbience.getState();
    store.startPomodoro(15);
    expect(useFocusAmbience.getState().pomodoroPhase).toBe('focus');
    expect(useFocusAmbience.getState().pomodoroEndsAt).not.toBeNull();
    store.stopPomodoro();
    expect(useFocusAmbience.getState().pomodoroPhase).toBe('idle');
    expect(useFocusAmbience.getState().pomodoroEndsAt).toBeNull();
  });
});
