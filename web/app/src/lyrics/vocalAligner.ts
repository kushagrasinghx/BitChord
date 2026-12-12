import type { VocalBounds, VoicedRegion } from './syncSynthesis';

const VOCAL_ACTIVE_THRESHOLD = 0.22;
const BRIDGE_GAP_MS = 1400;
const MIN_REGION_MS = 350;
const MIN_ONSET_SPACING_MS = 160;

/**
 * Extracts first/last active vocal timestamps, contiguous voiced regions
 * (skipping instrumental solos/interludes >= 1.4s), and vocal onset peaks
 * from Automix's cached open-unmix vocal mask when available.
 */
export async function getCachedVocalBounds(videoId: string): Promise<VocalBounds | null> {
  if (!videoId || videoId.startsWith('src:')) return null;
  try {
    const { analyzer } = await import('@/playback/automix');
    const analysis = analyzer.get(videoId);
    if (!analysis?.vocals?.length) return null;

    let firstVocalMs: number | undefined;
    let lastVocalMs: number | undefined;
    const rawRegions: VoicedRegion[] = [];
    const vocalOnsetsMs: number[] = [];
    let currentStart: number | null = null;
    let lastActiveMs = -1;
    let prevEnergy = 0;
    let lastOnsetMs = -MIN_ONSET_SPACING_MS;

    for (const win of analysis.vocals) {
      const fps = win.fps || 43.066;
      for (let i = 0; i < win.curve.length; i++) {
        const energy = win.curve[i] ?? 0;
        const ms = Math.round((win.startSec + i / fps) * 1000);
        if (energy >= VOCAL_ACTIVE_THRESHOLD) {
          if (firstVocalMs === undefined || ms < firstVocalMs) firstVocalMs = ms;
          if (lastVocalMs === undefined || ms > lastVocalMs) lastVocalMs = ms;
          if (currentStart === null) {
            currentStart = ms;
          } else if (ms - lastActiveMs > BRIDGE_GAP_MS) {
            if (lastActiveMs - currentStart >= MIN_REGION_MS) {
              rawRegions.push({ startMs: currentStart, endMs: lastActiveMs });
            }
            currentStart = ms;
          }
          lastActiveMs = ms;

          if (energy >= 0.24 && energy - prevEnergy >= 0.08 && ms - lastOnsetMs >= MIN_ONSET_SPACING_MS) {
            vocalOnsetsMs.push(ms);
            lastOnsetMs = ms;
          }
        }
        prevEnergy = energy;
      }
    }

    if (currentStart !== null && lastActiveMs - currentStart >= MIN_REGION_MS) {
      rawRegions.push({ startMs: currentStart, endMs: lastActiveMs });
    }

    if (firstVocalMs === undefined && lastVocalMs === undefined) return null;
    return {
      firstVocalMs,
      lastVocalMs,
      voicedRegions: rawRegions.length ? rawRegions : undefined,
      vocalOnsetsMs: vocalOnsetsMs.length ? vocalOnsetsMs : undefined,
    };
  } catch {
    return null;
  }
}
