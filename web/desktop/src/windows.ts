import { app, BrowserWindow, session, shell } from 'electron';

/**
 * The app's built-in browser: sign-in windows for Google (YouTube Music),
 * Spotify and Discord. They share the app's session, so the cookies a
 * sign-in leaves behind are the ones the bridge reads (browserShim.ts), and
 * they never reach the page.
 */

/** Hosts a sign-in opens inside the app; every other link goes to the system browser. */
const IN_APP_HOSTS = [
  /(^|\.)google\.com$/,
  /(^|\.)youtube\.com$/,
  /(^|\.)gstatic\.com$/,
  /^accounts\.spotify\.com$/,
  /^open\.spotify\.com$/,
  /^(www\.)?spotify\.com$/,
  /^(www\.)?discord\.com$/,
];

export function opensInApp(url: string): boolean {
  try {
    const { protocol, hostname } = new URL(url);
    return protocol === 'https:' && IN_APP_HOSTS.some((host) => host.test(hostname));
  } catch {
    return false;
  }
}

export function openExternally(url: string): void {
  try {
    const { protocol } = new URL(url);
    if (protocol === 'https:' || protocol === 'http:' || protocol === 'mailto:') void shell.openExternal(url);
  } catch {
    // Not a URL: nothing to open.
  }
}

/**
 * When a sign-in has finished: the window lands back on the service with its
 * session cookie set, and closes itself.
 */
const FINISHED: { start: RegExp; landed: RegExp; cookie: { url: string; name: string } }[] = [
  {
    start: /^https:\/\/accounts\.google\.com\//,
    landed: /^https:\/\/(music|www)\.youtube\.com\//,
    cookie: { url: 'https://music.youtube.com/', name: 'SAPISID' },
  },
  {
    start: /^https:\/\/accounts\.spotify\.com\//,
    landed: /^https:\/\/open\.spotify\.com\//,
    cookie: { url: 'https://open.spotify.com/', name: 'sp_dc' },
  },
];

const windows = new Map<number, BrowserWindow>();

/**
 * Electron's own user agent, read as this module loads: main.ts imports it
 * before giving everything else Chrome's (app.userAgentFallback).
 */
const electronUserAgent = app.userAgentFallback;

/**
 * Google's sign-in says "This browser or app may not be secure" to a window
 * that claims to be Chrome while its client hints and page say Chromium in an
 * app. Electron's own user agent agrees with them, and Google accepts it.
 */
const isGoogle = (url: string) => {
  try {
    return /(^|\.)google\.com$/.test(new URL(url).hostname);
  } catch {
    return false;
  }
};

export function openBrowserWindow(url: string, parent?: BrowserWindow | null): BrowserWindow {
  const win = new BrowserWindow({
    width: 520,
    height: 760,
    title: 'BitChord',
    autoHideMenuBar: true,
    // A modal/child window is easier for Google to flag as an embedded
    // browser; keep it an independent top-level window.
    ...(parent && !parent.isDestroyed() ? { parent } : {}),
    webPreferences: {
      session: session.defaultSession,
      sandbox: true,
      contextIsolation: true,
      nodeIntegration: false,
    },
  });
  if (electronUserAgent && isGoogle(url)) win.webContents.setUserAgent(electronUserAgent);
  const id = win.webContents.id;
  windows.set(id, win);
  win.on('closed', () => windows.delete(id));

  // Popups inside a sign-in (Google's account chooser, "Continue with…") stay in this window.
  win.webContents.setWindowOpenHandler(({ url: next }) => {
    if (opensInApp(next)) void win.loadURL(next);
    else openExternally(next);
    return { action: 'deny' };
  });

  const finish = FINISHED.find((f) => f.start.test(url));
  if (finish) {
    win.webContents.on('did-navigate', async (_event, landedOn) => {
      if (!finish.landed.test(landedOn)) return;
      const [cookie] = await session.defaultSession.cookies.get(finish.cookie).catch(() => []);
      if (cookie && !win.isDestroyed()) win.close();
    });
  }

  // Make the window look like a regular Chrome browser to Google's
  // "is this browser secure" check (navigator.webdriver, missing chrome
  // object, empty plugin list are the usual Electron tells).
  win.webContents.on('dom-ready', () => {
    if (win.isDestroyed()) return;
    const spoof = () => {
      if (win.isDestroyed()) return;
      void win.webContents
        .executeJavaScript(
          `Object.defineProperty(navigator, 'webdriver', { get: () => undefined });
           window.chrome = { runtime: {}, loadTimes: function(){}, csi: function(){}, app: {} };
           Object.defineProperty(navigator, 'plugins', { get: () => [1,2,3,4,5] });
           Object.defineProperty(navigator, 'languages', { get: () => ['en-US','en'] });
           Object.defineProperty(navigator, 'platform', { get: () => 'Win32' });
           try { delete window.process; delete window.require; delete window.electron; } catch (e) {}
           const uaData = {
             brands: [{ brand: 'Chromium', version: '130' }, { brand: 'Not A Brand', version: '99' }],
             mobile: false,
             platform: 'Windows',
             getHighEntropyValues: async () => ({ platform: 'Windows', platformVersion: '10.0.0', architecture: 'x86', model: '', uaFullVersion: '130.0.0.0' }),
             toJSON: () => ({ brands: [{ brand: 'Chromium', version: '130' }, { brand: 'Not A Brand', version: '99' }], mobile: false, platform: 'Windows' }),
           };
           try { Object.defineProperty(navigator, 'userAgentData', { get: () => uaData }); } catch (e) {}`,
          true,
        )
        .catch(() => {});
    };
    win.webContents.on('dom-ready', spoof);
    win.webContents.on('did-navigate', spoof);
    win.webContents.on('did-finish-load', spoof);
  });

  void win.loadURL(url);
  return win;
}

export function browserWindows(): { id: number; url: string }[] {
  return [...windows.entries()]
    .filter(([, win]) => !win.isDestroyed())
    .map(([id, win]) => ({ id, url: win.webContents.getURL() }));
}

export function closeBrowserWindow(id: number): void {
  const win = windows.get(id);
  if (win && !win.isDestroyed()) win.close();
}
EOF
