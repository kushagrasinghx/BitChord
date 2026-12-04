import { describe, expect, it } from 'vitest';
import { EQ_BANDS_HZ, EQ_PRESETS, parseAutoEqProfile } from './dsp';

describe('parseAutoEqProfile', () => {
  it('parses EqualizerAPO AutoEQ preamp and PK/LSC/HSC filters', () => {
    const sample = `
# AutoEQ profile for Sennheiser HD 650
Preamp: -6.4 dB
Filter 1: ON LSC Fc 105 Hz Gain 5.8 dB Q 0.70
Filter 2: ON PK Fc 240 Hz Gain -2.3 dB Q 1.41
Filter 3: OFF PK Fc 1000 Hz Gain 3.0 dB Q 2.00
Filter 4: ON HSC Fc 8000 Hz Gain -1.5 dB Q 0.71
`;
    const profile = parseAutoEqProfile(sample, 'HD 650');
    expect(profile.name).toBe('HD 650');
    expect(profile.preampDb).toBe(-6.4);
    expect(profile.filters).toHaveLength(4);
    expect(profile.filters[0]).toEqual({
      enabled: true,
      type: 'lowshelf',
      frequency: 105,
      gain: 5.8,
      q: 0.7,
    });
    expect(profile.filters[1]?.type).toBe('peaking');
    expect(profile.filters[2]?.enabled).toBe(false);
    expect(profile.filters[3]?.type).toBe('highshelf');
  });

  it('clamps out-of-range gain, frequency, and Q values', () => {
    const profile = parseAutoEqProfile('Preamp: -40 dB\nFilter 1: ON PK Fc 50000 Hz Gain 99 dB Q 50');
    expect(profile.preampDb).toBe(-18);
    expect(profile.filters[0]?.frequency).toBe(20000);
    expect(profile.filters[0]?.gain).toBe(18);
    expect(profile.filters[0]?.q).toBe(18);
  });

  it('has 10 bands for every built-in preset', () => {
    for (const gains of Object.values(EQ_PRESETS)) {
      expect(gains).toHaveLength(EQ_BANDS_HZ.length);
    }
  });
});
