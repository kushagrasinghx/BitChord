import { describe, expect, it, vi } from 'vitest';
import { relayBridge } from './client';

type Listener = (event: { source: unknown; origin: string; data: unknown }) => void;

/** A duck-typed Window that answers relay requests like a host would. */
function fakeTarget(origin: string, eventOrigin: string = origin) {
  const listeners = new Set<Listener>();
  const target = {
    location: { origin },
    addEventListener: (_type: string, fn: Listener) => listeners.add(fn),
    removeEventListener: (_type: string, fn: Listener) => listeners.delete(fn),
    postMessage: vi.fn((data: { id: string }) => {
      queueMicrotask(() => {
        const response = {
          channel: 'bitchord-bridge',
          protocol: 1,
          direction: 'to-page',
          id: data.id,
          ok: true,
          result: { version: '1.10.0', protocol: 1, browser: 'chromium', capabilities: ['yt'] },
        };
        listeners.forEach((fn) => fn({ source: target, origin: eventOrigin, data: response }));
      });
    }),
  };
  return target;
}

describe('relayBridge', () => {
  it('posts to the exact origin on tuple-origin pages', async () => {
    const target = fakeTarget('https://music.youtube.com');
    const bridge = relayBridge(target as unknown as Window);
    const info = await bridge.call('ping', {});
    expect(info.capabilities).toEqual(['yt']);
    expect(target.postMessage).toHaveBeenCalledWith(expect.anything(), 'https://music.youtube.com');
  });

  it('posts to "*" on opaque origins (custom schemes serialize as "null")', async () => {
    const target = fakeTarget('null');
    const bridge = relayBridge(target as unknown as Window);
    const info = await bridge.call('ping', {});
    expect(info.capabilities).toEqual(['yt']);
    expect(target.postMessage).toHaveBeenCalledWith(expect.anything(), '*');
  });

  it('accepts replies whose event origin is "" on opaque-origin pages', async () => {
    // WebKitGTK reports MessageEvent.origin as "" for opaque origins
    // while location.origin serializes as "null".
    const target = fakeTarget('null', '');
    const bridge = relayBridge(target as unknown as Window);
    const info = await bridge.call('ping', {});
    expect(info.capabilities).toEqual(['yt']);
  });
});
