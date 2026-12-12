import { create } from 'zustand';

export interface ProviderMetric {
  provider: string;
  calls: number;
  successes: number;
  failures: number;
  consecutiveFailures: number;
  avgLatencyMs: number;
  lastLatencyMs: number;
  lastError: string | null;
  lastUpdatedAt: number;
  cooldownUntilMs: number;
}

interface ProviderHealthState {
  metrics: Record<string, ProviderMetric>;
  record: (provider: string, ok: boolean, latencyMs: number, error?: string | null) => void;
  reset: () => void;
}

const COOLDOWN_THRESHOLD = 3;
const COOLDOWN_MS = 30_000;

export const useProviderHealth = create<ProviderHealthState>()((set) => ({
  metrics: {},

  record: (provider, ok, latencyMs, error = null) =>
    set((state) => {
      const prev = state.metrics[provider];
      const calls = (prev?.calls ?? 0) + 1;
      const successes = (prev?.successes ?? 0) + (ok ? 1 : 0);
      const failures = (prev?.failures ?? 0) + (ok ? 0 : 1);
      const consecutiveFailures = ok ? 0 : (prev?.consecutiveFailures ?? 0) + 1;
      const clampedLatency = Math.max(0, Math.round(latencyMs));
      const avgLatencyMs = prev
        ? Math.round((prev.avgLatencyMs * prev.calls + clampedLatency) / calls)
        : clampedLatency;
      const cooldownUntilMs =
        !ok && consecutiveFailures >= COOLDOWN_THRESHOLD ? Date.now() + COOLDOWN_MS : ok ? 0 : (prev?.cooldownUntilMs ?? 0);

      return {
        metrics: {
          ...state.metrics,
          [provider]: {
            provider,
            calls,
            successes,
            failures,
            consecutiveFailures,
            avgLatencyMs,
            lastLatencyMs: clampedLatency,
            lastError: ok ? null : (error ?? prev?.lastError ?? 'Request failed'),
            lastUpdatedAt: Date.now(),
            cooldownUntilMs,
          },
        },
      };
    }),

  reset: () => set({ metrics: {} }),
}));

export function isProviderCoolingDown(provider: string, now = Date.now()): boolean {
  const metric = useProviderHealth.getState().metrics[provider];
  return Boolean(metric && metric.cooldownUntilMs > now);
}

export async function trackedProviderCall<T>(provider: string, fn: () => Promise<T>): Promise<T> {
  const start = performance.now();
  try {
    const result = await fn();
    useProviderHealth.getState().record(provider, true, performance.now() - start);
    return result;
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    useProviderHealth.getState().record(provider, false, performance.now() - start, message);
    throw err;
  }
}
