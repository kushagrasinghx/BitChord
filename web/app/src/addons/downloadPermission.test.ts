import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { AddonConfig } from './store';

const manifest = vi.fn();
const search = vi.fn();
const source: AddonConfig = {
  id: 'a1',
  baseUrl: 'https://addon.example',
  name: 'Lossless Addon',
  enabled: true,
  qualityOptions: [],
  pickedQuality: null,
  bitchordAuth: null,
  downloadsAllowed: null,
} as AddonConfig;

vi.mock('./store', () => ({
  ensureAddonsLoaded: async () => {},
  useAddons: { getState: () => ({ playFromAddons: true }) },
  activeAddons: () => [source],
  addonById: (id: string) => (id === source.id ? source : null),
  addonName: (s: AddonConfig) => s.name,
  clientFor: () => ({ manifest, search, clearCompletedTrackCalls: () => {} }),
  lengthSlackSec: () => 5,
  recordPolicy: () => {},
}));

const { addonStreamFor, streamForKey, trackKey } = await import('./resolve');

const target = { title: 'Let Down', artist: 'Radiohead', album: null, durationSec: 299 };

describe('addons that do not allow downloads', () => {
  beforeEach(() => {
    manifest.mockReset();
    search.mockReset();
  });

  it('are not asked for a copy to save', async () => {
    manifest.mockResolvedValue({ downloadsAllowed: false });
    await expect(addonStreamFor(target, undefined, { forDownload: true })).resolves.toBeNull();
    expect(search).not.toHaveBeenCalled();
  });

  it('refuse a picked addon row with a reason the download can show', async () => {
    manifest.mockResolvedValue({ downloadsAllowed: false });
    await expect(streamForKey(trackKey(source.id, 't1'), { fresh: true, forDownload: true })).rejects.toThrow(
      'Lossless Addon does not allow downloads',
    );
  });

  it('are still searched for playback', async () => {
    manifest.mockResolvedValue({ downloadsAllowed: false });
    search.mockResolvedValue([]);
    await addonStreamFor(target);
    expect(search).toHaveBeenCalled();
  });
});
