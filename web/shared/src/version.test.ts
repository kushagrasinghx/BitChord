import { describe, expect, it } from 'vitest';
import { compareVersions } from './version';

describe('compareVersions', () => {
  it('compares number by number, not as text', () => {
    expect(compareVersions('1.10', '1.9.2')).toBe(1);
    expect(compareVersions('1.9', '1.10.0')).toBe(-1);
    expect(compareVersions('1.11', '1.10.0')).toBe(1);
  });

  it('treats missing parts as zero', () => {
    expect(compareVersions('1.10', '1.10.0')).toBe(0);
  });

  it('never calls a version it cannot read newer', () => {
    expect(compareVersions('1.11-beta', '1.10.0')).not.toBe(1);
  });
});
