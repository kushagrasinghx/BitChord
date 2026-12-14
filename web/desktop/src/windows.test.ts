import { describe, expect, it, vi } from 'vitest';

const ELECTRON_UA = vi.hoisted(
  () =>
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) BitChord/1.10.0 Chrome/156.0.8078.109 Electron/45.5.0 Safari/537.36',
);
let nextId = 1;
vi.mock('electron', () => ({
  BrowserWindow: class {
    userAgent: string | null = null;
    webContents = {
      id: nextId++,
      setUserAgent: (userAgent: string) => (this.userAgent = userAgent),
      setWindowOpenHandler: () => {},
      on: () => {},
    };
    on() {}
    isDestroyed() {
      return false;
    }
    loadURL() {
      return Promise.resolve();
    }
  },
  app: { userAgentFallback: ELECTRON_UA },
  session: { defaultSession: {} },
  shell: {},
}));
const { openBrowserWindow } = await import('./windows');
const userAgentOf = (url: string) => (openBrowserWindow(url) as unknown as { userAgent: string | null }).userAgent;

describe('openBrowserWindow', () => {
  it("gives Google's sign-in Electron's own user agent", () => {
    expect(userAgentOf('https://accounts.google.com/ServiceLogin?continue=https://music.youtube.com/')).toBe(ELECTRON_UA);
  });

  it("leaves other sign-ins on the app's Chrome user agent", () => {
    expect(userAgentOf('https://accounts.spotify.com/login')).toBeNull();
    expect(userAgentOf('https://discord.com/login')).toBeNull();
  });
});
