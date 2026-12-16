import { describe, expect, it } from 'vitest';
import { isBitPerfectBypassActive, type ExclusiveOutputDevice } from './desktop';

const internalSpeakers: ExclusiveOutputDevice = {
  id: 'spk',
  name: 'Speakers (Realtek(R) Audio)',
  kind: 'speakers',
  enumerator: 'INTELAUDIO',
  isDefault: true,
  isExternal: false,
  defaultSampleRateHz: 48000,
  defaultChannels: 2,
  defaultBitDepth: 32,
};

const bluetoothHeadphones: ExclusiveOutputDevice = {
  id: 'bt',
  name: 'WH-1000XM5 (Stereo)',
  kind: 'headphones',
  enumerator: 'BTHENUM',
  isDefault: true,
  isExternal: false,
  isBluetooth: true,
  defaultSampleRateHz: 48000,
  defaultChannels: 2,
  defaultBitDepth: 16,
};

const usbDac: ExclusiveOutputDevice = {
  id: 'dac',
  name: 'Speakers (Topping DX3 Pro+)',
  kind: 'speakers',
  enumerator: 'USB',
  isDefault: false,
  isExternal: true,
  defaultSampleRateHz: 96000,
  defaultChannels: 2,
  defaultBitDepth: 32,
};

describe('isBitPerfectBypassActive', () => {
  it('greys out Crossfade/Automix only when Bit-Perfect is enabled with an external output available or active', () => {
    // Bit-Perfect off -> never bypassed
    expect(
      isBitPerfectBypassActive({
        bitPerfectAudio: false,
        supported: true,
        exclusiveActive: false,
        deviceId: null,
        devices: [internalSpeakers, usbDac],
      }),
    ).toBe(false);

    // Bit-Perfect on with only internal/Bluetooth outputs -> not bypassed (OS mixer still active)
    expect(
      isBitPerfectBypassActive({
        bitPerfectAudio: true,
        supported: true,
        exclusiveActive: false,
        deviceId: null,
        devices: [internalSpeakers, bluetoothHeadphones],
      }),
    ).toBe(false);

    // Bit-Perfect on + external DAC connected -> bypassed (grey out Crossfade/Automix)
    expect(
      isBitPerfectBypassActive({
        bitPerfectAudio: true,
        supported: true,
        exclusiveActive: false,
        deviceId: null,
        devices: [internalSpeakers, usbDac],
      }),
    ).toBe(true);

    // Explicit DAC disconnected while selected -> not bypassed until reconnected
    expect(
      isBitPerfectBypassActive({
        bitPerfectAudio: true,
        supported: true,
        exclusiveActive: false,
        deviceId: 'dac',
        devices: [internalSpeakers],
      }),
    ).toBe(false);

    // Active exclusive hardware session -> always bypassed
    expect(
      isBitPerfectBypassActive({
        bitPerfectAudio: true,
        supported: true,
        exclusiveActive: true,
        deviceId: null,
        devices: [],
      }),
    ).toBe(true);
  });
});
