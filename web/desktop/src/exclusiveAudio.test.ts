import { describe, expect, it } from 'vitest';
import {
  detectExclusiveCapabilities,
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

    expect(resolveExclusiveTargetDevice([internalSpeakers], null, false).device?.id).toBe('spk-internal');
    expect(resolveExclusiveTargetDevice([internalSpeakers, usbDac], 'usb-dac', true).device?.id).toBe('usb-dac');
    expect(resolveExclusiveTargetDevice([internalSpeakers], 'missing-dac', true)).toEqual({
      device: null,
      reason: 'Selected external DAC / audio device is disconnected',
    });
  });

  it('auto-detects native platform audio backends for Windows, macOS, and Linux', () => {
    expect(detectExclusiveCapabilities('win32', true)).toEqual({
      platform: 'win32',
      osName: 'Windows',
      backend: 'wasapi',
      backendLabel: 'WASAPI Exclusive',
      decoderLabel: 'Windows Media Foundation (Native)',
      supported: true,
    });

    expect(detectExclusiveCapabilities('darwin', true)).toEqual({
      platform: 'darwin',
      osName: 'macOS',
      backend: 'coreaudio',
      backendLabel: 'Core Audio Hog Mode',
      decoderLabel: 'Core Audio / AudioToolbox (Native)',
      supported: true,
    });

    expect(detectExclusiveCapabilities('linux', true)).toEqual({
      platform: 'linux',
      osName: 'Linux',
      backend: 'alsa',
      backendLabel: 'ALSA Direct PCM',
      decoderLabel: 'ALSA Hardware PCM / FFmpeg',
      supported: true,
    });

    expect(detectExclusiveCapabilities('freebsd', false).supported).toBe(false);
  });
});
