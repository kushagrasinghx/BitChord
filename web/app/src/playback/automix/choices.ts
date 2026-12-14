/** Blend lengths offered, in bars (0 = Auto Smart; 4–32 = max bars). Kept apart so Settings doesn't load the engine. */
export const AUTOMIX_BARS = [0, 4, 8, 16, 32] as const;

export const AUTOMIX_BLEND_OPTIONS = [
  { value: 0, label: 'Auto (Smart)' },
  { value: 4, label: 'Quick (~8s · 4 bars)' },
  { value: 8, label: 'Balanced (~16s · 8 bars)' },
  { value: 16, label: 'DJ Mix · Recommended (~32s · 16 bars)' },
  { value: 32, label: 'Extended Club (~64s · 32 bars)' },
] as const;
