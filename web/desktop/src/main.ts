/**
 * BitChord Desktop: the web player (web/app) in an Electron window, with the
 * companion extension's background (web/extension) running in this process
 * on top of a `browser.*` shim (shim.ts). The page finds it through its
 * normal "page relay" transport (preload.ts), so web/app needs no changes.
 */
import { app, BrowserWindow, ipcMain, Menu, nativeImage, nativeTheme, protocol, session, shell, type Session, type WebContents } from 'electron';
import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize, sep } from 'node:path';
// Registers the extension's background through the shim's defineBackground.
import '../../extension/entrypoints/background';
import { browserSignIn, cancelSignIn, listBrowsers, signInBrowserName, signOut, type Service } from './browserSignIn';
import { DiscordRpc } from './discordRpc';
import { hideOnClose, initFeatures, onPlayback } from './features';
import { initUpdater } from './updater';
import { initShim, openAuthWindow, RUNTIME_ID, browser } from './shim';

const SCHEME = 'bitchord';
const APP_ORIGIN = `${SCHEME}://app`;
const EVENTS_PORT = 'bitchord-events';

protocol.registerSchemesAsPrivileged([
  {
    scheme: SCHEME,
    privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true, codeCache: true },
  },
]);

if (!app.requestSingleInstanceLock()) app.quit();

const webRoot = app.isPackaged ? join(process.resourcesPath, 'web') : join(__dirname, '..', '..', 'app', 'dist');

const MIME: Record<string, string> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.wasm': 'application/wasm',
  '.onnx': 'application/octet-stream',
  '.woff2': 'font/woff2',
  '.zip': 'application/zip',
  '.txt': 'text/plain; charset=utf-8',
};

/** Serves web/app/dist at bitchord://app, falling back to index.html for the router's paths. */
async function serve(request: Request): Promise<Response> {
  const { pathname } = new URL(request.url);
  let file = normalize(join(webRoot, decodeURIComponent(pathname)));
  if (!file.startsWith(normalize(webRoot + sep)) && file !== normalize(webRoot)) return new Response('Forbidden', { status: 403 });
  // A missing file with an extension (a download, a chunk) is a 404, never the page renamed.
  if (!existsSync(file) && extname(file)) return new Response('Not found', { status: 404 });
  if (!existsSync(file) || pathname === '/' || !extname(file)) file = join(webRoot, 'index.html');
  try {
    const body = await readFile(file);
    return new Response(body, { headers: { 'content-type': MIME[extname(file).toLowerCase()] ?? 'application/octet-stream' } });
  } catch {
    return new Response('Not found', { status: 404 });
  }
}

let mainWindow: BrowserWindow | null = null;

/** Which sign-in a URL starts, if any. */
function serviceOf(url: string): Service | null {
  let host = '';
  try {
    host = new URL(url).hostname;
  } catch {
    return null;
  }
  if (host === 'accounts.google.com' || host === 'music.youtube.com') return 'google';
  if (host === 'accounts.spotify.com') return 'spotify';
  return null;
}

/** Sign-ins go to the default browser (browserSignIn.ts); every other link opens there too. */
function openUrl(url: string): void {
  const service = serviceOf(url);
  if (service) return void startSignIn(service);
  try {
    if (/^https?:$/.test(new URL(url).protocol)) void shell.openExternal(url);
  } catch {
    // Not a URL.
  }
}

let appSession: Session | null = null;

let lastSignIn: { service: Service; state: 'working' | 'done' | 'failed'; message: string; browser?: string } | null = null;

function signInStatus(service: Service, state: 'working' | 'done' | 'failed', message: string, browser?: string): void {
  lastSignIn = { service, state, message, browser };
  if (mainWindow && !mainWindow.isDestroyed()) mainWindow.webContents.send('desktop:signin', lastSignIn);
}

async function startSignIn(service: Service, browserExe?: string): Promise<void> {
  const ses = appSession!;
  if (!browserExe && !(await signInBrowserName())) {
    // No browser BitChord can drive: the old in-app window still works.
    inAppSignIn(service);
    return;
  }
  signInStatus(service, 'working', 'Starting…');
  const result = await browserSignIn(service, ses, (message, browser) => signInStatus(service, 'working', message, browser), browserExe).catch(
    (error: unknown) => ({ ok: false, message: error instanceof Error ? error.message : String(error), browser: undefined }),
  );
  signInStatus(service, result.ok ? 'done' : 'failed', result.message, result.browser);
  if (result.ok && mainWindow) {
    if (mainWindow.isMinimized()) mainWindow.restore();
    mainWindow.show();
    mainWindow.focus();
  }
}

function inAppSignIn(service: Service): void {
  openAuthWindow(
    service === 'google'
      ? 'https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/'
      : 'https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F',
    { parent: mainWindow, closeOn: service === 'google' ? /^https:\/\/music\.youtube\.com\// : /^https:\/\/open\.spotify\.com\// },
  );
}

// ---- Taskbar thumbnail buttons (previous / play-pause / next), as Spotify has --------------

/** A 32×32 white glyph drawn from polygons, supersampled 4× for smooth edges. */
function glyph(polys: [number, number][][]): Electron.NativeImage {
  const size = 32;
  const buf = Buffer.alloc(size * size * 4);
  const inside = (x: number, y: number, poly: [number, number][]) => {
    let hit = false;
    for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
      const [xi, yi] = poly[i]!;
      const [xj, yj] = poly[j]!;
      if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) hit = !hit;
    }
    return hit;
  };
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      let cover = 0;
      for (let sy = 0; sy < 4; sy++)
        for (let sx = 0; sx < 4; sx++) if (polys.some((p) => inside(x + (sx + 0.5) / 4, y + (sy + 0.5) / 4, p))) cover++;
      const a = Math.round((cover / 16) * 255);
      const i = (y * size + x) * 4;
      buf[i] = buf[i + 1] = buf[i + 2] = 255;
      buf[i + 3] = a;
    }
  }
  return nativeImage.createFromBitmap(buf, { width: size, height: size });
}

const rect = (x: number, y: number, w: number, h: number): [number, number][] => [
  [x, y],
  [x + w, y],
  [x + w, y + h],
  [x, y + h],
];

let icons: Record<'prev' | 'play' | 'pause' | 'next', Electron.NativeImage> | null = null;
function thumbIcons() {
  icons ??= {
    play: glyph([[[10, 7], [25, 16], [10, 25]]]),
    pause: glyph([rect(9, 7, 5, 18), rect(18, 7, 5, 18)]),
    prev: glyph([rect(7, 8, 3, 16), [[24, 8], [11, 16], [24, 24]]]),
    next: glyph([rect(22, 8, 3, 16), [[8, 8], [21, 16], [8, 24]]]),
  };
  return icons;
}

let playback = { playing: false, hasTrack: false, title: '', artist: '', artworkUrl: '' };

function updateThumbar(): void {
  const win = mainWindow;
  if (!win || win.isDestroyed() || process.platform !== 'win32') return;
  const i = thumbIcons();
  const send = (action: string) => win.webContents.send('desktop:media', action);
  const off = playback.hasTrack ? [] : (['disabled'] as const);
  win.setThumbarButtons([
    { tooltip: 'Previous', icon: i.prev, flags: [...off], click: () => send('previous') },
    { tooltip: playback.playing ? 'Pause' : 'Play', icon: playback.playing ? i.pause : i.play, flags: [...off], click: () => send('toggle') },
    { tooltip: 'Next', icon: i.next, flags: [...off], click: () => send('next') },
  ]);
  win.setTitle(playback.hasTrack ? `${playback.title} • ${playback.artist}` : 'BitChord');
}

// ---- Desktop preferences (window material, zoom, theme) ---------------------------------

type Material = 'none' | 'mica' | 'acrylic' | 'tabbed';
interface DesktopPrefs {
  material: Material;
  zoom: number;
  theme: 'system' | 'light' | 'dark';
}
const PREFS_KEY = 'desktop.prefs';
let prefs: DesktopPrefs = { material: 'none', zoom: 1, theme: 'system' };

const TITLE_BAR_HEIGHT = 40;

function applyPrefs(win: BrowserWindow | null): void {
  nativeTheme.themeSource = prefs.theme;
  if (!win || win.isDestroyed()) return;
  if (process.platform === 'win32' || process.platform === 'linux') {
    win.setTitleBarOverlay({
      color: '#00000000',
      symbolColor: nativeTheme.shouldUseDarkColors ? '#ffffff' : '#1d1d1f',
      height: Math.round(TITLE_BAR_HEIGHT * prefs.zoom),
    });
  }
  if (process.platform === 'win32') {
    win.setBackgroundMaterial(prefs.material);
    win.setBackgroundColor(prefs.material === 'none' ? (nativeTheme.shouldUseDarkColors ? '#1f1f1f' : '#ffffff') : '#00000000');
  }
  win.webContents.setZoomFactor(prefs.zoom);
}

function createWindow(ses: Session): BrowserWindow {
  const win = new BrowserWindow({
    width: 1320,
    height: 860,
    minWidth: 820,
    minHeight: 560,
    title: 'BitChord',
    backgroundColor: '#1f1f1f',
    autoHideMenuBar: true,
    icon: join(__dirname, '..', 'build', 'icon.png'),
    // The app draws its own title bar; Windows keeps its caption buttons on top of it.
    titleBarStyle: 'hidden',
    titleBarOverlay: { color: '#00000000', symbolColor: '#ffffff', height: TITLE_BAR_HEIGHT },
    show: false,
    webPreferences: {
      session: ses,
      preload: join(__dirname, 'preload.js'),
      contextIsolation: true,
      sandbox: true,
      // Playback keeps its timers and audio graph running while minimised.
      backgroundThrottling: false,
    },
  });
  win.once('ready-to-show', () => win.show());
  nativeTheme.on('updated', () => applyPrefs(win));
  win.webContents.on('did-finish-load', () => {
    applyPrefs(win);
    updateThumbar();
  });
  // Thumbnail buttons are dropped when Explorer restarts or the window is re-shown.
  // Windows re-reads the exe's icon when a hidden window comes back: give it ours again.
  const appIcon = nativeImage.createFromPath(join(__dirname, '..', 'build', 'icon.png'));
  win.on('show', () => {
    if (!appIcon.isEmpty()) win.setIcon(appIcon);
    updateThumbar();
  });
  // Keep playing in the tray when closed (Settings › Desktop).
  win.on('close', (event) => {
    if (hideOnClose(win)) event.preventDefault();
  });
  win.on('restore', updateThumbar);
  applyPrefs(win);
  win.webContents.setWindowOpenHandler(({ url }) => {
    openUrl(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (event, url) => {
    if (!url.startsWith(APP_ORIGIN)) {
      event.preventDefault();
      openUrl(url);
    }
  });
  void win.loadURL(`${APP_ORIGIN}/`);
  return win;
}

// ---- The bridge: page ↔ the extension's background ------------------------------------

interface Port {
  name: string;
  sender: { id: string; origin: string; url: string };
  postMessage(message: unknown): void;
  disconnect(): void;
  onDisconnect: { addListener(l: () => void): void };
  onMessage: { addListener(l: (m: unknown) => void): void };
}

const ports = new Map<number, Port>();

function senderOf(wc: WebContents) {
  return { id: RUNTIME_ID, origin: APP_ORIGIN, url: wc.getURL() };
}

function isAppWindow(wc: WebContents): boolean {
  return !!mainWindow && !mainWindow.isDestroyed() && wc === mainWindow.webContents && wc.getURL().startsWith(APP_ORIGIN);
}

function openPort(wc: WebContents): void {
  ports.get(wc.id)?.disconnect();
  const disconnectListeners = new Set<() => void>();
  let open = true;
  const port: Port = {
    name: EVENTS_PORT,
    sender: senderOf(wc),
    postMessage(message) {
      if (!open || wc.isDestroyed()) throw new Error('Port closed');
      wc.send('bridge:event', message);
    },
    disconnect() {
      if (!open) return;
      open = false;
      ports.delete(wc.id);
      for (const l of disconnectListeners) l();
    },
    onDisconnect: { addListener: (l) => void disconnectListeners.add(l) },
    onMessage: { addListener: () => {} },
  };
  ports.set(wc.id, port);
  wc.once('destroyed', () => port.disconnect());
  for (const listener of browser.runtime.onConnect.listeners) listener(port);
}

interface BridgeRequestLike {
  id: string;
  method: string;
  params: any;
}

const ok = (id: string, result: unknown) => ({ channel: 'bitchord-bridge', protocol: 1, direction: 'to-page', id, ok: true, result });

let discord: DiscordRpc | null = null;

/** Discord goes to the local Discord app (discordRpc.ts) rather than the extension's token gateway. */
function discordCall(request: BridgeRequestLike) {
  if (!discord || typeof request?.method !== 'string' || !request.method.startsWith('discord.')) return null;
  switch (request.method) {
    case 'discord.state':
      return ok(request.id, discord.state());
    case 'discord.connect':
      discord.connectNow();
      return ok(request.id, {});
    case 'discord.disconnect':
      return ok(request.id, discord.setEnabled(false));
    case 'discord.setEnabled':
      return ok(request.id, discord.setEnabled(request.params?.enabled === true));
    case 'discord.presence':
      discord.setPresence(request.params?.track ?? null, request.params?.options);
      return ok(request.id, {});
    default:
      return null;
  }
}

function broadcastEvent(event: unknown): void {
  for (const port of ports.values()) {
    try {
      port.postMessage(event);
    } catch {
      // Closed.
    }
  }
}

function installDesktopApi(): void {
  ipcMain.handle('desktop:info', async () => ({
    version: app.getVersion(),
    platform: process.platform,
    signInBrowser: await signInBrowserName(),
    materials: process.platform === 'win32',
    titleBar: { height: TITLE_BAR_HEIGHT, controlsOnRight: process.platform !== 'darwin' },
    prefs,
  }));
  ipcMain.handle('desktop:setPrefs', async (event, change: Partial<DesktopPrefs>) => {
    if (!isAppWindow(event.sender)) return prefs;
    prefs = {
      material: ['none', 'mica', 'acrylic', 'tabbed'].includes(change.material as string) ? (change.material as Material) : prefs.material,
      zoom: typeof change.zoom === 'number' ? Math.min(1.5, Math.max(0.7, change.zoom)) : prefs.zoom,
      theme: ['system', 'light', 'dark'].includes(change.theme as string) ? (change.theme as DesktopPrefs['theme']) : prefs.theme,
    };
    await browser.storage.local.set({ [PREFS_KEY]: prefs });
    applyPrefs(mainWindow);
    return prefs;
  });
  ipcMain.handle('desktop:signIn', async (event, service: Service, browserExe?: string) => {
    if (!isAppWindow(event.sender) || (service !== 'google' && service !== 'spotify')) return;
    if (browserExe === 'in-app') return inAppSignIn(service);
    const allowed = browserExe ? (await listBrowsers()).some((b) => b.id === browserExe) : true;
    void startSignIn(service, allowed ? browserExe : undefined);
  });
  ipcMain.handle('desktop:cancelSignIn', (event) => {
    if (isAppWindow(event.sender)) return cancelSignIn();
  });
  ipcMain.handle('desktop:signOut', async (event, service: Service) => {
    if (!isAppWindow(event.sender) || (service !== 'google' && service !== 'spotify')) return;
    await signOut(service, appSession!);
  });
  ipcMain.handle('desktop:browsers', () => listBrowsers());
  ipcMain.handle('desktop:lastSignIn', () => lastSignIn);
  ipcMain.on('desktop:playback', (event, state: typeof playback) => {
    if (!isAppWindow(event.sender)) return;
    const next = {
      playing: !!state?.playing,
      hasTrack: !!state?.hasTrack,
      title: String(state?.title ?? '').slice(0, 120),
      artist: String(state?.artist ?? '').slice(0, 120),
      artworkUrl: /^https:\/\//.test(String(state?.artworkUrl ?? '')) ? String(state.artworkUrl).slice(0, 1000) : '',
    };
    if (JSON.stringify(next) === JSON.stringify(playback)) return;
    playback = next;
    updateThumbar();
    onPlayback(playback);
  });
  ipcMain.on('desktop:window', (event, action: string) => {
    if (!isAppWindow(event.sender) || !mainWindow) return;
    if (action === 'minimize') mainWindow.minimize();
    else if (action === 'close') mainWindow.close();
    else if (action === 'fullscreen') mainWindow.setFullScreen(!mainWindow.isFullScreen());
    else if (action === 'maximize') mainWindow.isMaximized() ? mainWindow.unmaximize() : mainWindow.maximize();
  });
}

function installBridge(): void {
  ipcMain.handle('bridge:call', (event, request: unknown) => {
    if (!isAppWindow(event.sender)) return null;
    const local = discordCall(request as BridgeRequestLike);
    if (local) return local;
    return new Promise((resolve) => {
      let pending = false;
      for (const listener of browser.runtime.onMessage.listeners) {
        if (listener(request, senderOf(event.sender), resolve) === true) pending = true;
      }
      if (!pending) resolve(null);
    });
  });
  ipcMain.on('bridge:connect', (event) => {
    if (isAppWindow(event.sender)) openPort(event.sender);
  });
}

// ---- Startup ----------------------------------------------------------------------------

app.on('second-instance', () => {
  if (!mainWindow) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
});

const APP_ID = 'in.bitchord.desktop';
// BitChord's own identity on the taskbar, in notifications and for its jump list,
// rather than the Electron runtime's.
if (process.platform === 'win32') app.setAppUserModelId(APP_ID);

/** Gives the installer's Start-menu shortcut the same identity, so notifications show under BitChord. */
function claimShortcut(): void {
  if (process.platform !== 'win32' || !app.isPackaged) return;
  const link = join(app.getPath('appData'), 'Microsoft', 'Windows', 'Start Menu', 'Programs', 'BitChord.lnk');
  if (!existsSync(link)) return;
  try {
    const current = shell.readShortcutLink(link);
    if (current.appUserModelId === APP_ID) return;
    shell.writeShortcutLink(link, 'update', { appUserModelId: APP_ID });
  } catch {
    // Not ours to change: fine.
  }
}

app.whenReady().then(async () => {
  Menu.setApplicationMenu(null);
  claimShortcut();

  const ses = session.fromPartition('persist:bitchord');
  appSession = ses;
  // A plain Chrome user agent: Google and Spotify sign-in refuse ones that name Electron.
  const ua = `Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${process.versions.chrome} Safari/537.36`;
  app.userAgentFallback = ua;
  ses.setUserAgent(ua);
  ses.protocol.handle(SCHEME, serve);

  const firstRun = !existsSync(join(app.getPath('userData'), 'extension-storage.json'));
  initShim({
    session: ses,
    appWindow: () => mainWindow,
    firstRun,
    async extensionPage() {
      // The extension's own pages only ask for permissions, which the desktop app already has.
    },
    openTab(url) {
      const service = serviceOf(url);
      if (!service) return false;
      void startSignIn(service);
      return true;
    },
  });
  installBridge();
  installDesktopApi();
  const stored = (await browser.storage.local.get([PREFS_KEY, 'desktop.discord.enabled'])) as Record<string, any>;
  prefs = { ...prefs, ...(stored[PREFS_KEY] ?? {}) };
  discord = new DiscordRpc(
    stored['desktop.discord.enabled'] ?? false,
    (data) => broadcastEvent({ event: 'discord.state', data }),
    (on) => void browser.storage.local.set({ 'desktop.discord.enabled': on }),
  );
  mainWindow = createWindow(ses);
  mainWindow.on('closed', () => (mainWindow = null));
  initUpdater(() => mainWindow);
  await initFeatures({
    window: () => mainWindow,
    media: (action) => mainWindow?.webContents.send('desktop:media', action),
    load: async () => ((await browser.storage.local.get('desktop.features')) as Record<string, any>)['desktop.features'],
    save: (value) => void browser.storage.local.set({ 'desktop.features': value }),
    icon: join(__dirname, '..', 'build', 'icon.png'),
  });

  app.on('activate', () => {
    if (!mainWindow) mainWindow = createWindow(ses);
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
