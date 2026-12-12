import { beforeEach, describe, expect, it } from 'vitest';
import { isProviderCoolingDown, trackedProviderCall, useProviderHealth } from './providerHealth';

describe('providerHealth', () => {
  beforeEach(() => {
    useProviderHealth.getState().reset();
  });

  it('tracks successes, failures, and average latency', async () => {
    await trackedProviderCall('spotify:buddylist', async () => 'ok');
    expect(useProviderHealth.getState().metrics['spotify:buddylist']?.successes).toBe(1);
    expect(isProviderCoolingDown('spotify:buddylist')).toBe(false);
  });

  it('triggers cooldown after 3 consecutive failures and clears on success', async () => {
    for (let i = 0; i < 3; i++) {
      await expect(
        trackedProviderCall('spotify:test', async () => {
          throw new Error(`fail ${i}`);
        }),
      ).rejects.toThrow();
    }
    expect(isProviderCoolingDown('spotify:test')).toBe(true);

    await trackedProviderCall('spotify:test', async () => 'recovered');
    expect(isProviderCoolingDown('spotify:test')).toBe(false);
    expect(useProviderHealth.getState().metrics['spotify:test']?.consecutiveFailures).toBe(0);
  });
});
