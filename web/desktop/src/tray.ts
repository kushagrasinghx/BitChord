import {
  app,
  BrowserWindow,
  ipcMain,
  Menu,
  nativeImage,
  powerMonitor,
  screen,
  Tray,
  type MenuItemConstructorOptions,
  type Point,
  type Rectangle,
} from 'electron';
import { join } from 'node:path';
import { FileStorage } from './storage';
import { configSet } from './configStore';

/**
 * Closing the window can keep BitChord running in the system tray (the menu
 * bar on macOS), still playing; the tray icon brings it back or quits. On by
 * default; the site's Settings page turns it off (web/app/src/desktop.ts).
 */

export interface DesktopSettings {
  closeToTray: boolean;
  bitPerfectAudio: boolean;
  bitPerfectDeviceId: string | null;
  bitPerfectAutoExternalOnly: boolean;
}

export type TrayRepeatMode = 'off' | 'all' | 'one';

export type TrayPlaybackAction =
  | 'togglePlay'
  | 'previous'
  | 'next'
  | 'toggleShuffle'
  | 'cycleRepeat'
  | 'repeatOff'
  | 'repeatAll'
  | 'repeatOne'
  | 'toggleMute'
  | 'toggleLike'
  | 'startRadio'
  | 'openArtist'
  | 'openSong';

export interface TrayPlaybackState {
  hasTrack: boolean;
  playing: boolean;
  hasNext: boolean;
  shuffle: boolean;
  repeat: TrayRepeatMode;
  muted: boolean;
  canRate: boolean;
  canRadio: boolean;
  radioActive: boolean;
  liked: boolean;
  title: string | null;
  artist: string | null;
  artworkUrl: string | null;
}

const DEFAULT_PLAYBACK: TrayPlaybackState = {
  hasTrack: false,
  playing: false,
  hasNext: false,
  shuffle: false,
  repeat: 'off',
  muted: false,
  canRate: false,
  canRadio: false,
  radioActive: false,
  liked: false,
  title: null,
  artist: null,
  artworkUrl: null,
};

const DEFAULTS: DesktopSettings = {
  closeToTray: true,
  bitPerfectAudio: false,
  bitPerfectDeviceId: null,
  bitPerfectAutoExternalOnly: true,
};
const TRAY_POPUP_WIDTH = 268;
const TRAY_POPUP_DEFAULT_HEIGHT = 290;
const TRAY_POPUP_GAP = 8;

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

// ---- The tray icon & custom glass popup -------------------------------------

let tray: Tray | null = null;
let trayPopup: BrowserWindow | null = null;
let trayPopupReady = false;
let trayIpcInstalled = false;
let popupHeight = TRAY_POPUP_DEFAULT_HEIGHT;
let lastShownAt = 0;
let quitting = false;
let playbackState: TrayPlaybackState = { ...DEFAULT_PLAYBACK };
let trayWindowGetter: (() => BrowserWindow | null) | null = null;
let trayWindowCreator: (() => void) | null = null;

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

function isWindowVisible(window: BrowserWindow | null): boolean {
  return Boolean(window && !window.isDestroyed() && window.isVisible() && !window.isMinimized());
}

function truncateText(text: string, maxLen: number): string {
  const trimmed = text.trim();
  if (trimmed.length <= maxLen) return trimmed;
  return `${trimmed.slice(0, maxLen - 1).trimEnd()}…`;
}

function escapeMenuLabel(text: string): string {
  return text.replaceAll('&', '&&');
}

function cleanText(raw: unknown): string | null {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  return trimmed ? trimmed : null;
}

function cleanArtworkUrl(raw: unknown): string | null {
  const value = cleanText(raw);
  if (!value) return null;
  try {
    const { protocol } = new URL(value);
    return protocol === 'https:' || protocol === 'http:' ? value : null;
  } catch {
    return null;
  }
}

export function normalizeTrayState(raw: unknown): TrayPlaybackState | null {
  if (!raw || typeof raw !== 'object') return null;
  const value = raw as Partial<TrayPlaybackState>;
  const repeat: TrayRepeatMode = value.repeat === 'one' || value.repeat === 'all' ? value.repeat : 'off';
  return {
    hasTrack: Boolean(value.hasTrack),
    playing: Boolean(value.playing),
    hasNext: Boolean(value.hasNext),
    shuffle: Boolean(value.shuffle),
    repeat,
    muted: Boolean(value.muted),
    canRate: Boolean(value.canRate),
    canRadio: Boolean(value.canRadio),
    radioActive: Boolean(value.radioActive),
    liked: Boolean(value.liked),
    title: cleanText(value.title),
    artist: cleanText(value.artist),
    artworkUrl: cleanArtworkUrl(value.artworkUrl),
  };
}

export function sameTrayState(a: TrayPlaybackState, b: TrayPlaybackState): boolean {
  return (
    a.hasTrack === b.hasTrack &&
    a.playing === b.playing &&
    a.hasNext === b.hasNext &&
    a.shuffle === b.shuffle &&
    a.repeat === b.repeat &&
    a.muted === b.muted &&
    a.canRate === b.canRate &&
    a.canRadio === b.canRadio &&
    a.radioActive === b.radioActive &&
    a.liked === b.liked &&
    a.title === b.title &&
    a.artist === b.artist &&
    a.artworkUrl === b.artworkUrl
  );
}

export function formatTrayTooltip(state: TrayPlaybackState): string {
  if (!state.hasTrack || !state.title) return 'BitChord';
  const summary = state.artist ? `${state.title} — ${state.artist}` : state.title;
  return `${truncateText(summary, 96)} • BitChord`;
}

export function computeTrayPopupBounds(
  trayBounds: Rectangle,
  cursorPoint: Point,
  workArea: Rectangle,
  width = TRAY_POPUP_WIDTH,
  height = popupHeight,
): Rectangle {
  const hasTrayBounds = trayBounds.width > 0 && trayBounds.height > 0;
  const anchorX = hasTrayBounds ? trayBounds.x + trayBounds.width / 2 : cursorPoint.x;
  const anchorY = hasTrayBounds ? trayBounds.y + trayBounds.height / 2 : cursorPoint.y;

  const minX = workArea.x + 6;
  const maxX = Math.max(minX, workArea.x + workArea.width - width - 6);
  const x = Math.min(maxX, Math.max(minX, Math.round(anchorX - width / 2)));

  const onTopEdge = anchorY < workArea.y + workArea.height / 2;
  const rawY = onTopEdge
    ? Math.max(workArea.y, hasTrayBounds ? trayBounds.y + trayBounds.height : cursorPoint.y) + TRAY_POPUP_GAP
    : Math.min(workArea.y + workArea.height, hasTrayBounds ? trayBounds.y : cursorPoint.y) - height - TRAY_POPUP_GAP;

  const minY = workArea.y + 4;
  const maxY = Math.max(minY, workArea.y + workArea.height - height - 4);
  const y = Math.min(maxY, Math.max(minY, Math.round(rawY)));

  return { x, y, width, height };
}

export interface TrayMenuCallbacks {
  windowVisible: boolean;
  onAction: (action: TrayPlaybackAction) => void;
  onShow: () => void;
  onHide: () => void;
  onQuit: () => void;
}

export function buildTrayMenuTemplate(
  state: TrayPlaybackState,
  callbacks: TrayMenuCallbacks,
): MenuItemConstructorOptions[] {
  const items: MenuItemConstructorOptions[] = [];

  if (state.hasTrack && state.title) {
    const header = state.artist ? `${state.title} — ${state.artist}` : state.title;
    items.push(
      { label: escapeMenuLabel(truncateText(header, 48)), enabled: false },
      { type: 'separator' },
    );
  }

  items.push(
    { label: state.playing ? 'Pause' : 'Play', enabled: state.hasTrack, click: () => callbacks.onAction('togglePlay') },
    { label: 'Previous', enabled: state.hasTrack, click: () => callbacks.onAction('previous') },
    { label: 'Next', enabled: state.hasNext, click: () => callbacks.onAction('next') },
    { type: 'separator' },
    { label: 'Shuffle', type: 'checkbox', checked: state.shuffle, click: () => callbacks.onAction('toggleShuffle') },
    {
      label: 'Repeat',
      submenu: [
        { label: 'Off', type: 'radio', checked: state.repeat === 'off', click: () => callbacks.onAction('repeatOff') },
        { label: 'Repeat All', type: 'radio', checked: state.repeat === 'all', click: () => callbacks.onAction('repeatAll') },
        { label: 'Repeat One', type: 'radio', checked: state.repeat === 'one', click: () => callbacks.onAction('repeatOne') },
      ],
    },
    { label: state.muted ? 'Unmute' : 'Mute', type: 'checkbox', checked: state.muted, click: () => callbacks.onAction('toggleMute') },
    { type: 'separator' },
    { label: 'Open BitChord', click: callbacks.onShow },
  );

  if (callbacks.windowVisible) {
    items.push({ label: 'Minimize to Tray', click: callbacks.onHide });
  }

  items.push(
    { type: 'separator' },
    { label: 'Quit BitChord', click: callbacks.onQuit },
  );

  return items;
}

function sendTrayAction(action: TrayPlaybackAction): void {
  const win = trayWindowGetter?.();
  if (!win || win.isDestroyed()) return;
  win.webContents.send('bitchord-playback:tray-action', action);
}

function popupPayload() {
  return {
    ...playbackState,
    windowVisible: isWindowVisible(trayWindowGetter?.() ?? null),
  };
}

function pushPopupState(): void {
  if (!trayPopup || trayPopup.isDestroyed() || !trayPopupReady) return;
  trayPopup.webContents.send('bitchord-tray:state', popupPayload());
}

function positionPopup(popup: BrowserWindow): void {
  if (!tray) return;
  const cursor = screen.getCursorScreenPoint();
  const trayBounds = tray.getBounds();
  const display = screen.getDisplayNearestPoint(
    trayBounds.width > 0 && trayBounds.height > 0 ? { x: trayBounds.x, y: trayBounds.y } : cursor,
  );
  popup.setBounds(computeTrayPopupBounds(trayBounds, cursor, display.workArea, TRAY_POPUP_WIDTH, popupHeight));
}

let nextRpcId = 1;
const pendingRpc = new Map<number, { resolve: (value: unknown) => void; timer: ReturnType<typeof setTimeout> }>();

export function resolveTrayRpc(raw: unknown): void {
  if (!raw || typeof raw !== 'object') return;
  const result = raw as { id?: unknown };
  if (typeof result.id !== 'number') return;
  const entry = pendingRpc.get(result.id);
  if (!entry) return;
  pendingRpc.delete(result.id);
  clearTimeout(entry.timer);
  entry.resolve(result);
}

function callMainTrayRpc(payload: { type: 'getPlaylists' } | { type: 'addToPlaylist'; playlistId: string }): Promise<unknown> {
  const win = trayWindowGetter?.();
  if (!win || win.isDestroyed()) {
    return Promise.resolve({ ok: false, playlists: [], error: 'BitChord window is not ready' });
  }
  const id = nextRpcId++;
  return new Promise((resolve) => {
    const timer = setTimeout(() => {
      pendingRpc.delete(id);
      resolve({ ok: false, playlists: [], error: 'Timed out' });
    }, 12_000);
    pendingRpc.set(id, { resolve, timer });
    win.webContents.send('bitchord-playback:tray-rpc', { id, ...payload });
  });
}

function installTrayPopupIpc(): void {
  if (trayIpcInstalled) return;
  trayIpcInstalled = true;

  const isPopup = (event: Electron.IpcMainInvokeEvent | Electron.IpcMainEvent) =>
    Boolean(trayPopup && !trayPopup.isDestroyed() && event.sender === trayPopup.webContents);

  ipcMain.handle('bitchord-tray:get-state', (event) => (isPopup(event) ? popupPayload() : null));

  ipcMain.handle('bitchord-tray:get-playlists', async (event) =>
    isPopup(event) ? callMainTrayRpc({ type: 'getPlaylists' }) : { ok: false, playlists: [] },
  );

  ipcMain.handle('bitchord-tray:add-to-playlist', async (event, playlistId: unknown) => {
    if (!isPopup(event) || typeof playlistId !== 'string' || !playlistId.trim()) {
      return { ok: false, error: 'Invalid playlist' };
    }
    return callMainTrayRpc({ type: 'addToPlaylist', playlistId });
  });

  ipcMain.on('bitchord-tray:resize', (event, height: unknown) => {
    if (!isPopup(event) || typeof height !== 'number' || !Number.isFinite(height)) return;
    const clamped = Math.max(160, Math.min(440, Math.round(height)));
    if (clamped === popupHeight) return;
    popupHeight = clamped;
    if (trayPopup && !trayPopup.isDestroyed()) {
      if (trayPopup.isVisible()) positionPopup(trayPopup);
      else trayPopup.setSize(TRAY_POPUP_WIDTH, popupHeight);
    }
  });

  ipcMain.on('bitchord-tray:dismiss', (event) => {
    if (isPopup(event) && trayPopup && !trayPopup.isDestroyed()) trayPopup.hide();
  });

  ipcMain.on('bitchord-tray:action', (event, action: unknown) => {
    if (!isPopup(event) || typeof action !== 'string') return;
    switch (action) {
      case 'togglePlay':
      case 'previous':
      case 'next':
      case 'toggleShuffle':
      case 'cycleRepeat':
      case 'repeatOff':
      case 'repeatAll':
      case 'repeatOne':
      case 'toggleMute':
      case 'toggleLike':
      case 'startRadio':
        sendTrayAction(action);
        break;
      case 'openArtist':
      case 'openSong':
        trayPopup?.hide();
        if (trayWindowCreator) showWindow(trayWindowGetter?.() ?? null, trayWindowCreator);
        sendTrayAction(action);
        break;
      case 'show':
        trayPopup?.hide();
        if (trayWindowCreator) showWindow(trayWindowGetter?.() ?? null, trayWindowCreator);
        break;
      case 'hide': {
        trayPopup?.hide();
        const win = trayWindowGetter?.();
        if (win && !win.isDestroyed()) win.hide();
        break;
      }
      case 'quit':
        trayPopup?.hide();
        app.quit();
        break;
    }
  });
}

function ensureTrayPopup(): BrowserWindow {
  installTrayPopupIpc();
  if (trayPopup && !trayPopup.isDestroyed()) return trayPopup;

  trayPopupReady = false;
  const popup = new BrowserWindow({
    width: TRAY_POPUP_WIDTH,
    height: popupHeight,
    show: false,
    frame: false,
    transparent: true,
    resizable: false,
    movable: false,
    minimizable: false,
    maximizable: false,
    skipTaskbar: true,
    hasShadow: false,
    backgroundColor: '#00000000',
    webPreferences: {
      preload: join(__dirname, 'trayPreload.cjs'),
      sandbox: true,
      contextIsolation: true,
      nodeIntegration: false,
    },
  });

  popup.setAlwaysOnTop(true, 'pop-up-menu');
  popup.webContents.once('did-finish-load', () => {
    trayPopupReady = true;
    pushPopupState();
  });
  popup.on('blur', () => {
    if (Date.now() - lastShownAt > 140) popup.hide();
  });
  popup.on('hide', () => {
    if (trayPopupReady && !popup.isDestroyed()) popup.webContents.send('bitchord-tray:reset');
  });
  popup.on('close', (event) => {
    if (quitting) return;
    event.preventDefault();
    popup.hide();
  });
  popup.on('closed', () => {
    trayPopup = null;
    trayPopupReady = false;
  });

  void popup.loadFile(join(__dirname, 'tray.html'));
  trayPopup = popup;
  return popup;
}

function toggleTrayPopup(): void {
  const popup = ensureTrayPopup();
  if (popup.isVisible()) {
    popup.hide();
    return;
  }
  pushPopupState();
  positionPopup(popup);
  lastShownAt = Date.now();
  popup.show();
  popup.focus();
}

function refreshTrayMenu(): void {
  if (!tray) return;
  tray.setToolTip(formatTrayTooltip(playbackState));
  pushPopupState();
}

function buildTray(getWindow: () => BrowserWindow | null, create: () => void): Tray {
  trayWindowGetter = getWindow;
  trayWindowCreator = create;
  const icon = new Tray(trayImage());
  tray = icon;
  refreshTrayMenu();
  ensureTrayPopup();

  // Left click restores BitChord on Windows/Linux (or toggles the glass menu on macOS);
  // right click always opens the custom BitChord glass tray menu.
  icon.on('click', () => {
    if (process.platform === 'darwin') {
      toggleTrayPopup();
      return;
    }
    if (trayPopup && !trayPopup.isDestroyed() && trayPopup.isVisible()) trayPopup.hide();
    showWindow(getWindow(), create);
  });
  icon.on('right-click', toggleTrayPopup);
  return icon;
}

function destroyTrayPopup(): void {
  if (!trayPopup || trayPopup.isDestroyed()) return;
  const popup = trayPopup;
  trayPopup = null;
  trayPopupReady = false;
  popup.destroy();
}

function syncTray(getWindow: () => BrowserWindow | null, create: () => void): void {
  trayWindowGetter = getWindow;
  trayWindowCreator = create;
  if (current.closeToTray && !tray) tray = buildTray(getWindow, create);
  if (!current.closeToTray && tray) {
    tray.destroy();
    tray = null;
    destroyTrayPopup();
  }
}

export function updateTrayPlayback(raw: unknown): void {
  const next = normalizeTrayState(raw);
  if (!next || sameTrayState(playbackState, next)) return;
  playbackState = next;
  refreshTrayMenu();
}

export function attachTrayWindow(window: BrowserWindow): void {
  window.on('show', refreshTrayMenu);
  window.on('hide', refreshTrayMenu);
  window.on('minimize', refreshTrayMenu);
  window.on('restore', refreshTrayMenu);
}

/**
 * Reads the settings, puts up the tray icon if they ask for it, and returns
 * the setter the page's Settings toggle calls.
 */
export async function setUpTray(
  getWindow: () => BrowserWindow | null,
  create: () => void,
): Promise<(change: Partial<DesktopSettings>) => Promise<DesktopSettings>> {
  current = await desktopSettings();
  syncTray(getWindow, create);
  return async (change) => {
    current = {
      ...current,
      ...(typeof change.closeToTray === 'boolean' && { closeToTray: change.closeToTray }),
      ...(typeof change.bitPerfectAudio === 'boolean' && { bitPerfectAudio: change.bitPerfectAudio }),
      ...(typeof change.bitPerfectAutoExternalOnly === 'boolean' && {
        bitPerfectAutoExternalOnly: change.bitPerfectAutoExternalOnly,
      }),
      ...('bitPerfectDeviceId' in change && {
        bitPerfectDeviceId:
          typeof change.bitPerfectDeviceId === 'string' && change.bitPerfectDeviceId.trim()
            ? change.bitPerfectDeviceId.trim()
            : null,
      }),
    };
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

// Keep Menu referenced only for optional native menu template builders/tests.
void Menu;
