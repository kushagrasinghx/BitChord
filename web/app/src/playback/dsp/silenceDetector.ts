/**
 * Real-time silence detector with hysteresis for Skip Silence.
 * Computes RMS energy in dBFS from time-domain audio samples and enters
 * skip mode only after sustained silence, exiting immediately on audio return.
 */

export const SILENCE_ENTER_DBFS = -52;
export const SILENCE_EXIT_DBFS = -46;
export const SILENCE_HOLD_MS = 350;
export const SILENCE_SKIP_RATE = 3.0;

export function computeRmsDbfs(samples: ArrayLike<number>): number {
  const n = samples.length;
  if (n === 0) return -120;
  let sumSq = 0;
  for (let i = 0; i < n; i++) {
    const v = samples[i] ?? 0;
    sumSq += v * v;
  }
  const rms = Math.sqrt(sumSq / n);
  if (rms <= 1e-6) return -120;
  return 20 * Math.log10(rms);
}

export class SilenceDetector {
  private silentSinceMs: number | null = null;
  private skipping = false;

  get isSkipping(): boolean {
    return this.skipping;
  }

  reset(): void {
    this.silentSinceMs = null;
    this.skipping = false;
  }

  /** Updates state from a frame of time-domain samples at `nowMs`. Returns true if skipping. */
  update(samples: ArrayLike<number>, nowMs: number): boolean {
    const db = computeRmsDbfs(samples);
    if (this.skipping) {
      if (db >= SILENCE_EXIT_DBFS) {
        this.skipping = false;
        this.silentSinceMs = null;
      }
      return this.skipping;
    }

    if (db < SILENCE_ENTER_DBFS) {
      if (this.silentSinceMs === null) {
        this.silentSinceMs = nowMs;
      } else if (nowMs - this.silentSinceMs >= SILENCE_HOLD_MS) {
        this.skipping = true;
      }
    } else {
      this.silentSinceMs = null;
    }
    return this.skipping;
  }
}
