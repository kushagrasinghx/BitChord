/**
 * Numeric dot-separated comparison: 1 when `a` is newer, -1 when older, 0 when
 * the same ("1.10" and "1.10.0" are). Anything that isn't numbers ("1.10-beta")
 * compares as NaN, so `=== 1` never takes it for newer.
 */
export function compareVersions(a: string, b: string): number {
  const left = a.split('.').map(Number);
  const right = b.split('.').map(Number);
  for (let i = 0; i < Math.max(left.length, right.length); i++) {
    const diff = (left[i] ?? 0) - (right[i] ?? 0);
    if (diff !== 0) return Math.sign(diff);
  }
  return 0;
}
