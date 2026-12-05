/**
 * Desktop features beyond the web app: the tray, keep-playing-when-closed,
 * global hotkeys, Now Playing notifications, the sleep timer, open at login,
 * and the Mini Player window (mini/mini.html).
 */
import { app, BrowserWindow, globalShortcut, ipcMain, Menu, nativeImage, net, Notification, screen, Tray, type NativeImage } from 'electron';
import { join } from 'node:path';

export interface FeatureSettings {
  /** Closing the window hides it to the tray and playback carries on. */
  closeToTray: boolean;
  /** A banner with the cover when the song changes and BitChord isn't in front. */
  notifications: boolean;
  /** Ctrl+Alt+Space / → / ← / M from any app. */
  globalShortcuts: boolean;
  openAtLogin: boolean;
  /** Wake-up alarm: plays music at a time of day, fading in. */
  alarm: Alarm;
  /** Desktop lyrics text size, in px. */
  lyricsSize: number;
}

export interface Alarm {
  enabled: boolean;
  /** "HH:MM", 24-hour. */
  time: string;
  /** Days it rings, 0 = Sunday; empty means every day. */
  days: number[];
}

export type SleepTimer = { mode: 'off' } | { mode: 'minutes'; until: number } | { mode: 'track' };

export interface Playback {
  playing: boolean;
  hasTrack: boolean;
  title: string;
  artist: string;
  artworkUrl: string;
}

type Action = 'previous' | 'toggle' | 'next' | 'pause';

interface Host {
  window(): BrowserWindow | null;
  media(action: Action): void;
  load(): Promise<Partial<FeatureSettings> | undefined>;
  save(settings: FeatureSettings): void;
  icon: string;
}

const DEFAULTS: FeatureSettings = {
  closeToTray: true,
  notifications: true,
  globalShortcuts: true,
  openAtLogin: false,
  alarm: { enabled: false, time: '07:30', days: [] },
  lyricsSize: 34,
};

let host: Host;
let settings: FeatureSettings = { ...DEFAULTS };
let playback: Playback = { playing: false, hasTrack: false, title: '', artist: '', artworkUrl: '' };
let sleep: SleepTimer = { mode: 'off' };
let sleepTimer: NodeJS.Timeout | undefined;
let tray: Tray | null = null;
let mini: BrowserWindow | null = null;
let lyricsWin: BrowserWindow | null = null;
let lyricsLocked = false;
let lastAlarm = '';
let quitting = false;
let toldAboutTray = false;

export async function initFeatures(h: Host): Promise<void> {
  host = h;
  settings = { ...DEFAULTS, ...((await h.load()) ?? {}) };
  settings.openAtLogin = app.getLoginItemSettings().openAtLogin;
  app.on('before-quit', () => (quitting = true));
  app.on('will-quit', () => globalShortcut.unregisterAll());
  createTray();
  applyShortcuts();

  ipcMain.handle('desktop:features', () => ({ settings, sleep }));
  ipcMain.handle('desktop:setFeatures', (_e, change: Partial<FeatureSettings>) => {
    for (const key of ['closeToTray', 'notifications', 'globalShortcuts', 'openAtLogin'] as const) {
      if (typeof change?.[key] === 'boolean') settings[key] = change[key]!;
    }
    const alarm = change?.alarm;
    if (alarm && typeof alarm === 'object') {
      settings.alarm = {
        enabled: !!alarm.enabled,
        time: /^\d{2}:\d{2}$/.test(alarm.time) ? alarm.time : settings.alarm.time,
        days: Array.isArray(alarm.days) ? alarm.days.filter((d) => Number.isInteger(d) && d >= 0 && d <= 6) : [],
      };
      updateTray();
    }
    app.setLoginItemSettings({ openAtLogin: settings.openAtLogin });
    applyShortcuts();
    host.save(settings);
    return { settings, sleep };
  });
  ipcMain.handle('desktop:sleep', (_e, value: number | 'track' | 0) => {
    setSleep(value);
    return { settings, sleep };
  });
  ipcMain.on('desktop:mini', () => toggleMini());
  ipcMain.on('desktop:lyricsOverlay', () => toggleLyrics());
  ipcMain.on('desktop:lyric', (event, state: unknown) => {
    if (event.sender !== host.window()?.webContents) return;
    lyricsWin?.webContents.send('lyrics:state', { ...(state as object), size: settings.lyricsSize });
  });
  ipcMain.on('lyrics:action', (event, action: string) => {
    if (!lyricsWin || event.sender !== lyricsWin.webContents) return;
    if (action === 'close') lyricsWin.close();
    else if (action === 'lock') setLyricsLocked(true);
    else if (action === 'bigger' || action === 'smaller') {
      settings.lyricsSize = Math.max(20, Math.min(64, settings.lyricsSize + (action === 'bigger' ? 4 : -4)));
      host.save(settings);
      const [w] = lyricsWin.getSize();
      lyricsWin.setSize(w!, Math.round(settings.lyricsSize * 3.6 + 40));
    }
  });
  setInterval(checkAlarm, 15_000);
  ipcMain.on('mini:action', (event, action: string) => {
    if (!mini || event.sender !== mini.webContents) return;
    if (action === 'previous' || action === 'toggle' || action === 'next') host.media(action);
    else if (action === 'expand') {
      showMain();
      mini.close();
    } else if (action === 'close') mini.close();
  });
}

/** Whether closing the main window should hide it rather than quit. */
export function hideOnClose(win: BrowserWindow): boolean {
  if (quitting || !settings.closeToTray) return false;
  win.hide();
  if (!toldAboutTray && Notification.isSupported()) {
    toldAboutTray = true;
    new Notification({
      title: 'BitChord is still playing',
      body: 'It’s in the tray, by the clock. Right-click it to quit.',
      icon: nativeImage.createFromPath(host.icon),
      silent: true,
    }).show();
  }
  return true;
}

export function showMain(): void {
  const win = host.window();
  if (!win) return;
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

// ---- Playback ----------------------------------------------------------------------------

export function onPlayback(next: Playback): void {
  const changedTrack = next.hasTrack && (next.title !== playback.title || next.artist !== playback.artist) && !!playback.title;
  const fresh = next.hasTrack && next.title !== playback.title;
  playback = next;
  updateTray();
  mini?.webContents.send('mini:state', playback);
  if (changedTrack && sleep.mode === 'track') {
    host.media('pause');
    setSleep(0);
  }
  if (fresh && settings.notifications && next.playing) void notify();
}

async function artwork(url: string, size: number): Promise<NativeImage | undefined> {
  if (!/^https:\/\//.test(url)) return undefined;
  try {
    const res = await net.fetch(url);
    if (!res.ok) return undefined;
    return nativeImage.createFromBuffer(Buffer.from(await res.arrayBuffer())).resize({ width: size, height: size, quality: 'best' });
  } catch {
    return undefined;
  }
}

let lastNotified = '';
async function notify(): Promise<void> {
  const win = host.window();
  if (!Notification.isSupported() || (win?.isFocused() && win.isVisible()) || mini?.isVisible()) return;
  const key = `${playback.title}\u0000${playback.artist}`;
  if (key === lastNotified) return;
  lastNotified = key;
  const icon = (await artwork(playback.artworkUrl, 128)) ?? nativeImage.createFromPath(host.icon);
  const n = new Notification({ title: playback.title, body: playback.artist, icon, silent: true });
  n.on('click', showMain);
  n.show();
}

// ---- Sleep timer -------------------------------------------------------------------------

function setSleep(value: number | 'track' | 0): void {
  clearTimeout(sleepTimer);
  if (value === 'track') sleep = { mode: 'track' };
  else if (typeof value === 'number' && value > 0 && value <= 600) {
    const until = Date.now() + value * 60_000;
    sleep = { mode: 'minutes', until };
    sleepTimer = setTimeout(() => {
      host.media('pause');
      sleep = { mode: 'off' };
      updateTray();
    }, value * 60_000);
  } else sleep = { mode: 'off' };
  updateTray();
}

// ---- Tray --------------------------------------------------------------------------------

function createTray(): void {
  const image = nativeImage.createFromPath(host.icon).resize({ width: 32, height: 32, quality: 'best' });
  tray = new Tray(image);
  tray.setToolTip('BitChord');
  tray.on('click', () => {
    const win = host.window();
    if (win?.isVisible() && win.isFocused()) win.hide();
    else showMain();
  });
  updateTray();
}

function updateTray(): void {
  if (!tray) return;
  const now = playback.hasTrack ? `${playback.title} — ${playback.artist}` : 'Nothing playing';
  tray.setToolTip(playback.hasTrack ? `BitChord\n${now}`.slice(0, 127) : 'BitChord');
  const minutes = (m: number) => ({
    label: `${m} minutes`,
    type: 'radio' as const,
    checked: sleep.mode === 'minutes' && Math.round((sleep.until - Date.now()) / 60_000) === m,
    click: () => setSleep(m),
  });
  tray.setContextMenu(
    Menu.buildFromTemplate([
      { label: now.length > 60 ? `${now.slice(0, 59)}…` : now, enabled: false },
      { type: 'separator' },
      { label: playback.playing ? 'Pause' : 'Play', enabled: playback.hasTrack, click: () => host.media('toggle') },
      { label: 'Next', enabled: playback.hasTrack, click: () => host.media('next') },
      { label: 'Previous', enabled: playback.hasTrack, click: () => host.media('previous') },
      { type: 'separator' },
      {
        label: 'Sleep Timer',
        submenu: [
          { label: 'Off', type: 'radio', checked: sleep.mode === 'off', click: () => setSleep(0) },
          minutes(15),
          minutes(30),
          minutes(45),
          minutes(60),
          { label: 'End of This Song', type: 'radio', checked: sleep.mode === 'track', click: () => setSleep('track') },
        ],
      },
      { label: 'Mini Player', click: () => toggleMini() },
      { label: 'Desktop Lyrics', type: 'checkbox', checked: !!lyricsWin, click: () => toggleLyrics() },
      ...(lyricsWin && lyricsLocked ? [{ label: 'Unlock Desktop Lyrics', click: () => setLyricsLocked(false) }] : []),
      {
        label: settings.alarm.enabled ? `Alarm: ${settings.alarm.time}` : 'Alarm: Off',
        click: () => {
          showMain();
          host.window()?.webContents.send('desktop:media', 'open-alarm');
        },
      },
      { label: 'Show BitChord', click: showMain },
      { type: 'separator' },
      {
        label: 'Quit BitChord',
        click: () => {
          quitting = true;
          app.quit();
        },
      },
    ]),
  );
}

// ---- Global hotkeys ------------------------------------------------------------------------

function applyShortcuts(): void {
  globalShortcut.unregisterAll();
  if (!settings.globalShortcuts) return;
  const keys: [string, () => void][] = [
    ['Control+Alt+Space', () => host.media('toggle')],
    ['Control+Alt+Right', () => host.media('next')],
    ['Control+Alt+Left', () => host.media('previous')],
    ['Control+Alt+M', () => toggleMini()],
    ['Control+Alt+L', () => toggleLyrics()],
  ];
  for (const [accelerator, run] of keys) {
    try {
      globalShortcut.register(accelerator, run);
    } catch {
      // Taken by another app: skip it.
    }
  }
}

// ---- Mini Player -------------------------------------------------------------------------

function toggleMini(): void {
  if (mini) {
    mini.close();
    return;
  }
  const area = screen.getPrimaryDisplay().workArea;
  const width = 380;
  const height = 92;
  mini = new BrowserWindow({
    width,
    height,
    x: area.x + area.width - width - 24,
    y: area.y + area.height - height - 24,
    frame: false,
    resizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    show: false,
    title: 'BitChord Mini Player',
    // Acrylic is Windows-only; elsewhere the Mini Player is a solid dark pane.
    backgroundColor: process.platform === 'win32' ? '#00000000' : '#1c1c1e',
    backgroundMaterial: 'acrylic',
    roundedCorners: true,
    webPreferences: {
      preload: join(__dirname, 'mini-preload.js'),
      contextIsolation: true,
      sandbox: true,
    },
  });
  mini.setAlwaysOnTop(true, 'floating');
  void mini.loadFile(join(__dirname, '..', 'mini', 'mini.html'));
  mini.once('ready-to-show', () => {
    mini?.webContents.send('mini:state', playback);
    mini?.showInactive();
  });
  mini.on('closed', () => (mini = null));
}

// ---- Desktop lyrics ------------------------------------------------------------------------

function toggleLyrics(): void {
  if (lyricsWin) {
    lyricsWin.close();
    return;
  }
  const area = screen.getPrimaryDisplay().workArea;
  const width = Math.min(980, area.width - 80);
  const height = Math.round(settings.lyricsSize * 3.6 + 40);
  lyricsWin = new BrowserWindow({
    width,
    height,
    x: area.x + Math.round((area.width - width) / 2),
    y: area.y + area.height - height - 90,
    frame: false,
    transparent: true,
    resizable: true,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    hasShadow: false,
    show: false,
    title: 'BitChord Lyrics',
    webPreferences: { preload: join(__dirname, 'lyrics-preload.js'), contextIsolation: true, sandbox: true },
  });
  lyricsWin.setAlwaysOnTop(true, 'screen-saver');
  void lyricsWin.loadFile(join(__dirname, '..', 'lyrics', 'lyrics.html'));
  lyricsWin.once('ready-to-show', () => {
    lyricsWin?.showInactive();
    lyricsWin?.webContents.send('lyrics:state', { line: '', message: 'Lyrics show here as the song plays', size: settings.lyricsSize });
  });
  lyricsWin.on('closed', () => {
    lyricsWin = null;
    lyricsLocked = false;
    host.window()?.webContents.send('desktop:lyricsActive', false);
    updateTray();
  });
  host.window()?.webContents.send('desktop:lyricsActive', true);
  updateTray();
}

/** Locked, clicks fall through to whatever is underneath; unlock from the tray. */
function setLyricsLocked(locked: boolean): void {
  if (!lyricsWin) return;
  lyricsLocked = locked;
  lyricsWin.setIgnoreMouseEvents(locked, { forward: true });
  lyricsWin.webContents.send('lyrics:locked', locked);
  if (locked && Notification.isSupported()) {
    new Notification({ title: 'Desktop Lyrics locked', body: 'Clicks now pass through. Unlock from the tray icon.', silent: true }).show();
  }
  updateTray();
}

export function lyricsOverlayOpen(): boolean {
  return !!lyricsWin;
}

// ---- Alarm ---------------------------------------------------------------------------------

function checkAlarm(): void {
  const { alarm } = settings;
  if (!alarm.enabled) return;
  const now = new Date();
  const hhmm = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`;
  const key = `${now.toDateString()} ${hhmm}`;
  if (hhmm !== alarm.time || key === lastAlarm) return;
  if (alarm.days.length && !alarm.days.includes(now.getDay())) return;
  lastAlarm = key;
  showMain();
  host.window()?.webContents.send('desktop:media', 'alarm');
  if (Notification.isSupported()) {
    const n = new Notification({ title: 'Good morning', body: `BitChord alarm, ${alarm.time}`, icon: nativeImage.createFromPath(host.icon) });
    n.on('click', showMain);
    n.show();
  }
}
