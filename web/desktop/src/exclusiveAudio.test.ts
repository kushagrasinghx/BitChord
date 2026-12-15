import { describe, expect, it } from 'vitest';
import {
  detectExclusiveCapabilities,
  isBitPerfectEligibleDevice,
  isBluetoothAudioDevice,
  pickAutoExternalDevice,
  resolveExclusiveTargetDevice,
  type ExclusiveOutputDevice,
} from './exclusiveAudio';

const internalSpeakers: ExclusiveOutputDevice = {
  id: 'spk-internal',
  name: 'Speakers (Realtek(R) Audio)',
  kind: 'speakers',
  enumerator: 'INTELAUDIO',
  isDefault: true,
  isExternal: false,
  defaultSampleRateHz: 48000,
  defaultChannels: 2,
  defaultBitDepth: 32,
};

const externalHeadphones: ExclusiveOutputDevice = {
  id: 'hp-ext',
  name: 'Headphones (Realtek(R) Audio)',
  kind: 'headphones',
  enumerator: 'INTELAUDIO',
  isDefault: false,
  isExternal: true,
  defaultSampleRateHz: 48000,
  defaultChannels: 2,
  defaultBitDepth: 32,
};

const usbDac: ExclusiveOutputDevice = {
  id: 'usb-dac',
  name: 'Speakers (Topping DX3 Pro+)',
  kind: 'speakers',
  enumerator: 'USB',
  isDefault: false,
  isExternal: true,
  defaultSampleRateHz: 96000,
  defaultChannels: 2,
  defaultBitDepth: 32,
};

describe('exclusiveAudio device selection', () => {
  it('prefers the default external output when it is default, otherwise prefers USB external DACs', () => {
    expect(pickAutoExternalDevice([internalSpeakers])).toBeNull();
    expect(pickAutoExternalDevice([internalSpeakers, externalHeadphones, usbDac])?.id).toBe('usb-dac');

    const defaultUsb = { ...usbDac, isDefault: true };
    const defaultHp = { ...externalHeadphones, isDefault: true };
    expect(pickAutoExternalDevice([defaultHp, usbDac])?.id).toBe('hp-ext');
    expect(pickAutoExternalDevice([externalHeadphones, defaultUsb])?.id).toBe('usb-dac');
  });

  it('respects autoExternalOnly gating and explicit device selection', () => {
    expect(resolveExclusiveTargetDevice([internalSpeakers], null, true)).toEqual({
      device: null,
      reason: 'No external speaker or USB DAC connected',
    });

    expect(resolveExclusiveTargetDevice([internalSpeakers], null, false)).toEqual({
      device: null,
      reason: 'Bit-Perfect output is not available on built-in speakers',
    });
    expect(resolveExclusiveTargetDevice([internalSpeakers, usbDac], 'spk-internal', false)).toEqual({
      device: null,
      reason: 'Bit-Perfect output is not available on built-in speakers',
    });
    expect(isBitPerfectEligibleDevice(internalSpeakers)).toBe(false);
    expect(isBitPerfectEligibleDevice(usbDac)).toBe(true);
    expect(resolveExclusiveTargetDevice([internalSpeakers, usbDac], 'usb-dac', true).device?.id).toBe('usb-dac');
    expect(resolveExclusiveTargetDevice([internalSpeakers], 'missing-dac', true)).toEqual({
      device: null,
      reason: 'Selected external DAC / audio device is disconnected',
    });
  });

  it('blocks Bluetooth audio devices from Bit-Perfect in all selection modes', () => {
    const btHeadphones: ExclusiveOutputDevice = {
      id: 'bt-hp',
      name: 'WH-1000XM5 (Stereo)',
      kind: 'headphones',
      enumerator: 'BTHENUM',
      isDefault: true,
      isExternal: true, // Even if OS misclassified formFactor=Headphones, Bluetooth check must block it.
      defaultSampleRateHz: 48000,
      defaultChannels: 2,
      defaultBitDepth: 16,
    };
    const btExplicit: ExclusiveOutputDevice = {
      ...btHeadphones,
      id: 'bt-flag',
      name: 'AirPods Pro',
      enumerator: 'Bluetooth',
      isExternal: false,
      isBluetooth: true,
    };

    const nonDefaultSpeakers = { ...internalSpeakers, isDefault: false };
    expect(isBluetoothAudioDevice(btHeadphones)).toBe(true);
    expect(isBluetoothAudioDevice(btExplicit)).toBe(true);
    expect(isBluetoothAudioDevice(usbDac)).toBe(false);

    expect(pickAutoExternalDevice([nonDefaultSpeakers, btHeadphones])).toBeNull();
    expect(resolveExclusiveTargetDevice([nonDefaultSpeakers, btHeadphones], null, true)).toEqual({
      device: null,
      reason: 'Bit-Perfect output is not available on Bluetooth devices',
    });
    expect(resolveExclusiveTargetDevice([nonDefaultSpeakers, btHeadphones], null, false)).toEqual({
      device: null,
      reason: 'Bit-Perfect output is not available on Bluetooth devices',
    });
    expect(resolveExclusiveTargetDevice([nonDefaultSpeakers, btHeadphones, usbDac], 'bt-hp', false)).toEqual({
      device: null,
      reason: 'Bit-Perfect output is not available on Bluetooth devices',
    });
    expect(resolveExclusiveTargetDevice([internalSpeakers, btHeadphones, usbDac], null, true).device?.id).toBe('usb-dac');
  });

  it('offers WASAPI Exclusive on Windows only', () => {
    expect(detectExclusiveCapabilities('win32', true)).toEqual({
      platform: 'win32',
      osName: 'Windows',
      backend: 'wasapi',
      backendLabel: 'WASAPI Exclusive',
      decoderLabel: 'Windows Media Foundation (Native)',
      supported: true,
    });

    // Windows-only: macOS and Linux never report a backend, even with a stray addon on disk.
    for (const platform of ['darwin', 'linux'] as const) {
      const caps = detectExclusiveCapabilities(platform, true);
      expect(caps.backend).toBe('none');
      expect(caps.supported).toBe(false);
    }

    expect(detectExclusiveCapabilities('freebsd', false).supported).toBe(false);
  });
});
