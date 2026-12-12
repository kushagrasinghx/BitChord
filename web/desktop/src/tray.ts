import { app, Menu, nativeImage, powerMonitor, Tray, type BrowserWindow, type MenuItemConstructorOptions } from 'electron';
import { join } from 'node:path';
import { FileStorage } from './storage';
import { configSet } from './configStore';
import {
  normalizeThumbarState,
  sameThumbarState,
  type ThumbarAction,
  type ThumbarPlaybackState,
} from './thumbar';

/**
 * Closing the window can keep BitChord running in the system tray (the menu
 * bar on macOS), still playing; the tray icon brings it back or quits. On by
 * default; the site's Settings page turns it off (web/app/src/desktop.ts).
 */

export interface DesktopSettings {
  closeToTray: boolean;
}

const DEFAULTS: DesktopSettings = { closeToTray: true };

let store: FileStorage | null = null;
function settingsStore(): FileStorage {
  store ??= new FileStorage(join(app.getPath('userData'), 'bitchord-desktop.json'));
  return store;
}

export async function desktopSettings(): Promise<DesktopSettings> {
  const stored = (await settingsStore().get('settings')).settings as Partial<DesktopSettings> | undefined;
  return { ...DEFAULTS, ...stored };
}

let current: DesktopSettings = { ...DEFAULTS };
/** The settings as last read, for the window's close handler (which can't wait). */
export const settingsNow = () => current;

export function flushDesktopSettings(): void {
  store?.flush();
}

// ---- The tray icon & macOS Dock playback menu --------------------------------

let tray: Tray | null = null;
let quitting = false;
let playbackState: ThumbarPlaybackState = {
  hasTrack: false,
  playing: false,
  hasNext: false,
  shuffle: false,
  repeat: 'off',
};
let activeGetWindow: (() => BrowserWindow | null) | null = null;
let activeCreateWindow: (() => void) | null = null;

/** Set once the app is really quitting, so the close handler lets the window go. */
export const isQuitting = () => quitting;
const letGo = () => {
  quitting = true;
};
app.on('before-quit', letGo);
// A hidden window that refused to close would hold up shutting down or logging off.
app.whenReady().then(() => powerMonitor.on('shutdown', letGo));
export const onSessionEnd = letGo;

/** tray.png, with tray@2x.png and tray@3x.png picked up for high-density screens. */
const trayImage = () => nativeImage.createFromPath(join(__dirname, '..', 'build', 'tray.png'));

function showWindow(window: BrowserWindow | null, create: () => void): void {
  if (!window || window.isDestroyed()) return create();
  if (window.isMinimized()) window.restore();
  window.show();
  window.focus();
}

function sendPlaybackAction(getWindow: () => BrowserWindow | null, action: ThumbarAction): void {
  const win = getWindow();
  if (!win || win.isDestroyed()) return;
  win.webContents.send('bitchord-playback:thumbar-action', action);
}

function playbackMenuItems(getWindow: () => BrowserWindow | null): MenuItemConstructorOptions[] {
  const repeatLabel =
    playbackState.repeat === 'one' ? 'Repeat: One' : playbackState.repeat === 'all' ? 'Repeat: All' : 'Repeat: Off';
  return [
    {
      label: playbackState.playing ? 'Pause' : 'Play',
      enabled: playbackState.hasTrack,
      click: () => sendPlaybackAction(getWindow, 'togglePlay'),
    },
    {
      label: 'Previous',
      enabled: playbackState.hasTrack,
      click: () => sendPlaybackAction(getWindow, 'previous'),
    },
    {
      label: 'Next',
      enabled: playbackState.hasNext,
      click: () => sendPlaybackAction(getWindow, 'next'),
    },
    { type: 'separator' },
    {
      label: playbackState.shuffle ? 'Shuffle: On' : 'Shuffle: Off',
      click: () => sendPlaybackAction(getWindow, 'toggleShuffle'),
    },
    {
      label: repeatLabel,
      click: () => sendPlaybackAction(getWindow, 'cycleRepeat'),
    },
  ];
}

function buildTrayMenu(getWindow: () => BrowserWindow | null, create: () => void): Menu {
  return Menu.buildFromTemplate([
    { label: 'Show BitChord', click: () => showWindow(getWindow(), create) },
    ...(process.platform === 'darwin'
      ? [{ type: 'separator' as const }, ...playbackMenuItems(getWindow)]
      : []),
    { type: 'separator' },
    { label: 'Quit BitChord', click: () => app.quit() },
  ]);
}

function syncMacDockMenu(getWindow: () => BrowserWindow | null): void {
  if (process.platform !== 'darwin' || !app.dock) return;
  app.dock.setMenu(Menu.buildFromTemplate(playbackMenuItems(getWindow)));
}

function buildTray(getWindow: () => BrowserWindow | null, create: () => void): Tray {
  const icon = new Tray(trayImage());
  icon.setToolTip('BitChord');
  icon.setContextMenu(buildTrayMenu(getWindow, create));
  // Windows and most Linux trays: a click brings the window back. (macOS opens the menu.)
  icon.on('click', () => showWindow(getWindow(), create));
  return icon;
}

function syncTray(getWindow: () => BrowserWindow | null, create: () => void): void {
  if (current.closeToTray && !tray) tray = buildTray(getWindow, create);
  if (!current.closeToTray && tray) {
    tray.destroy();
    tray = null;
  }
}

export function updateTrayPlayback(raw: unknown): void {
  if (process.platform !== 'darwin') return;
  const next = normalizeThumbarState(raw);
  if (!next || sameThumbarState(playbackState, next)) return;
  playbackState = next;
  if (tray && activeGetWindow && activeCreateWindow) {
    tray.setToolTip(next.playing ? 'BitChord — Playing' : next.hasTrack ? 'BitChord — Paused' : 'BitChord');
    tray.setContextMenu(buildTrayMenu(activeGetWindow, activeCreateWindow));
  }
  if (activeGetWindow) syncMacDockMenu(activeGetWindow);
}

/**
 * Reads the settings, puts up the tray icon if they ask for it, and returns
 * the setter the page's Settings toggle calls.
 */
export async function setUpTray(
  getWindow: () => BrowserWindow | null,
  create: () => void,
): Promise<(change: Partial<DesktopSettings>) => Promise<DesktopSettings>> {
  activeGetWindow = getWindow;
  activeCreateWindow = create;
  current = await desktopSettings();
  syncTray(getWindow, create);
  syncMacDockMenu(getWindow);
  return async (change) => {
    current = { ...current, ...(typeof change.closeToTray === 'boolean' && { closeToTray: change.closeToTray }) };
    await settingsStore().set({ settings: current });
    configSet({ desktop: current });
    syncTray(getWindow, create);
    return current;
  };
}

/**
 * The window's close: hidden instead when the tray keeps the app running.
 * The first time, Windows says where it went.
 */
export function closeToTray(window: BrowserWindow, event: Electron.Event): void {
  if (quitting || !current.closeToTray || !tray) return;
  event.preventDefault();
  window.hide();
  void (async () => {
    const seen = (await settingsStore().get('trayHintShown')).trayHintShown === true;
    if (seen || process.platform !== 'win32' || !tray) return;
    tray.displayBalloon({
      iconType: 'info',
      title: 'BitChord is still running',
      content: 'Music keeps playing. Click the tray icon to bring BitChord back, or right-click it to quit.',
    });
    await settingsStore().set({ trayHintShown: true });
  })();
}
