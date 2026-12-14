/**
 * Equal-Power Crossfade curves for switching seamlessly between two synchronized sources:
 *   u(t) = clamp((t - t0) / T, 0, 1)
 *   G_A(t) = cos((pi / 2) * u(t))
 *   G_B(t) = sin((pi / 2) * u(t))
 */
export interface EqualPowerGains {
  u: number;
  gainA: number;
  gainB: number;
}

export function equalPowerCrossfade(t: number, t0: number, durationSec: number): EqualPowerGains {
  const raw = durationSec > 0 ? (t - t0) / durationSec : 1;
  const u = Math.min(1, Math.max(0, Number.isFinite(raw) ? raw : 1));
  if (u <= 0) return { u: 0, gainA: 1, gainB: 0 };
  if (u >= 1) return { u: 1, gainA: 0, gainB: 1 };
  const theta = (Math.PI / 2) * u;
  return {
    u,
    gainA: Math.cos(theta),
    gainB: Math.sin(theta),
  };
}
