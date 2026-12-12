// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { config } from '@/config';
import { routePartyUrl } from '@/party/listenTogether';
import { createNativeDesktopApi, nativeAppInfo, nativeBridgeInvoke } from './desktop';

const zeroWindow = window as unknown as { zero?: { invoke: (command: string, payload: unknown) => Promise<unknown> } };

afterEach(() => {
  delete zeroWindow.zero;
  vi.restoreAllMocks();
});

describe('nativeBridgeInvoke', () => {
  it('is null outside the Native shell (no window.zero)', () => {
    expect(nativeBridgeInvoke('bitchord.ping')).toBeNull();
    expect(nativeAppInfo()).toBeNull();
  });

  it('resolves with the unwrapped bridge result', async () => {
    const invoke = vi.fn(async (command: string, payload: unknown) => {
      expect(command).toBe('bitchord.appInfo');
      expect(payload).toBeNull();
      return { name: 'BitChord', version: '1.10.0', id: 'in.bitchord.desktop', webEngine: 'system', platform: 'linux' };
    });
    zeroWindow.zero = { invoke };
    await expect(nativeAppInfo()).resolves.toEqual({
      name: 'BitChord',
      version: '1.10.0',
      id: 'in.bitchord.desktop',
      webEngine: 'system',
      platform: 'linux',
    });
    expect(invoke).toHaveBeenCalledTimes(1);
  });

  it('propagates bridge rejections', async () => {
    zeroWindow.zero = { invoke: () => Promise.reject(new Error('permission_denied')) };
    await expect(nativeBridgeInvoke('bitchord.ping')).rejects.toThrow('permission_denied');
  });
});

describe('createNativeDesktopApi', () => {
  it('routes settings/config/playback/paths to bitchord.* commands', async () => {
    const invoke = vi.fn(async (command: string, payload: unknown) => {
      switch (command) {
        case 'bitchord.settings.get':
          return { closeToTray: true };
        case 'bitchord.settings.set':
          return { closeToTray: false };
        case 'bitchord.config.get':
          return { theme: 'dark' };
        case 'bitchord.config.set':
          return { theme: 'light' };
        case 'bitchord.playback.get':
          return null;
        case 'bitchord.playback.set':
          return payload;
        case 'bitchord.paths.root':
          return '/data/in.bitchord.desktop';
        default:
          return { ok: true };
      }
    });
    const api = createNativeDesktopApi(invoke);

    expect(typeof api.platform).toBe('string');
    await expect(api.settings.get()).resolves.toEqual({ closeToTray: true });
    await expect(api.settings.set({ closeToTray: false })).resolves.toEqual({ closeToTray: false });
    expect(invoke).toHaveBeenCalledWith('bitchord.settings.set', { closeToTray: false });
    await expect(api.config!.get()).resolves.toEqual({ theme: 'dark' });
    await expect(api.config!.set({ theme: 'light' })).resolves.toEqual({ theme: 'light' });
    await expect(api.playback!.get()).resolves.toBeNull();
    await expect(api.paths!.root()).resolves.toBe('/data/in.bitchord.desktop');

    // saveNow is fire-and-forget (void), like Electron's send.
    const state = { videoId: 'x' };
    api.playback!.saveNow(state as never);
    expect(invoke).toHaveBeenCalledWith('bitchord.playback.saveNow', state);
  });

  it('refuses downloads honestly until chunked transfer lands', async () => {
    const api = createNativeDesktopApi(() => Promise.reject(new Error('must not be called')));
    await expect(api.downloads!.save('track', 'mp3', new Uint8Array([1, 2]))).resolves.toBeNull();
    await expect(api.downloads!.reveal('/somewhere/track.mp3')).resolves.toBe(false);
  });
});

describe('routePartyUrl', () => {
  const mutableConfig = config as unknown as { nativeProxyBase: string | null };

  afterEach(() => {
    mutableConfig.nativeProxyBase = null;
  });

  it('is the identity outside the Native shell', () => {
    expect(mutableConfig.nativeProxyBase).toBeNull();
    expect(routePartyUrl('https://party.example.com/api/parties/AB12CD/preview?x=1')).toBe(
      'https://party.example.com/api/parties/AB12CD/preview?x=1',
    );
  });

  it('routes through the loopback proxy in the Native shell', () => {
    mutableConfig.nativeProxyBase = 'http://127.0.0.1:48151';
    expect(routePartyUrl('https://party.example.com/api/parties/AB12CD/preview?x=1')).toBe(
      'http://127.0.0.1:48151/party/party.example.com/api/parties/AB12CD/preview?x=1',
    );
    expect(routePartyUrl('https://party.example.com/')).toBe('http://127.0.0.1:48151/party/party.example.com');
  });
});
