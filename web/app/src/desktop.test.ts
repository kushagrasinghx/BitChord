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

  it('streams downloads over begin/chunk/commit and returns the saved path', async () => {
    const calls: Array<[string, unknown]> = [];
    const invoke = vi.fn(async (command: string, payload: unknown) => {
      calls.push([command, payload]);
      switch (command) {
        case 'bitchord.downloads.begin':
          return { id: 'dl1' };
        case 'bitchord.downloads.chunk':
          return { ok: true };
        case 'bitchord.downloads.commit':
          return '/home/u/Music/BitChord/downloads/My Song.mp3';
        case 'bitchord.downloads.reveal':
          return true;
        default:
          return { ok: true };
      }
    });
    const api = createNativeDesktopApi(invoke);
    const bytes = new TextEncoder().encode('hello world');
    await expect(api.downloads!.save('My Song', 'mp3', bytes)).resolves.toBe('/home/u/Music/BitChord/downloads/My Song.mp3');
    expect(calls.map(([c]) => c)).toEqual(['bitchord.downloads.begin', 'bitchord.downloads.chunk', 'bitchord.downloads.commit']);
    const chunkPayload = calls[1]![1] as { id: string; dataBase64: string };
    expect(chunkPayload.id).toBe('dl1');
    expect(atob(chunkPayload.dataBase64)).toBe('hello world');
    await expect(api.downloads!.reveal('/home/u/Music/BitChord/downloads/My Song.mp3')).resolves.toBe(true);
  });

  it('aborts and refuses when a chunk is refused', async () => {
    const commands: string[] = [];
    const invoke = vi.fn(async (command: string) => {
      commands.push(command);
      if (command === 'bitchord.downloads.begin') return { id: 'dl2' };
      if (command === 'bitchord.downloads.chunk') return { ok: false };
      return { ok: true };
    });
    const api = createNativeDesktopApi(invoke);
    await expect(api.downloads!.save('My Song', 'mp3', new Uint8Array([1]))).resolves.toBeNull();
    expect(commands).toEqual(['bitchord.downloads.begin', 'bitchord.downloads.chunk', 'bitchord.downloads.abort']);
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
