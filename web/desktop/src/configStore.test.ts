import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';

const root = mkdtempSync(join(tmpdir(), 'bitchord-config-'));
// A file where the Music folder should be, so creating BitChord/config fails
// the way a folder guarded by Controlled folder access does.
const blocked = join(root, 'blocked');
writeFileSync(blocked, '');

vi.mock('electron', () => ({
  app: {
    getPath: () => blocked,
  },
}));

const { configFlush, configGet, configSet } = await import('./configStore');

afterEach(() => {
  rmSync(root, { recursive: true, force: true });
});

describe('configStore', () => {
  it('keeps the setting in memory and doesn’t throw when the folder refuses the write', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    configSet({ volume: 0.5 });
    expect(() => configFlush()).not.toThrow();
    expect(warn).toHaveBeenCalled();
    expect(configGet().volume).toBe(0.5);
  });
});
