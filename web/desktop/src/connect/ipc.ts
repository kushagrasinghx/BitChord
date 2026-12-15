import { ipcMain, type BrowserWindow } from 'electron';
import type { ConnectEvent, DeviceForm, SessionMessage } from '@bitchord/shared/connect';
import { ConnectManager } from './manager';

type FromPage = (event: { sender: Electron.WebContents; senderFrame?: Electron.WebFrameMain | null }) => boolean;

/** The page's door to BitChord Connect (preload.ts's `bitchordDesktop.connect`). */
export function serveConnect(window: () => BrowserWindow | null, fromPage: FromPage): ConnectManager {
  const manager = new ConnectManager((event: ConnectEvent) => {
    const contents = window()?.webContents;
    if (contents && !contents.isDestroyed()) contents.send('bitchord-connect:event', event);
  });

  ipcMain.handle('bitchord-connect:snapshot', (event) => (fromPage(event) ? manager.snapshot() : null));
  ipcMain.handle('bitchord-connect:set', (event, change: unknown) => {
    if (!fromPage(event) || !change || typeof change !== 'object') return null;
    const c = change as { enabled?: unknown; name?: unknown; form?: unknown };
    manager.set({
      enabled: typeof c.enabled === 'boolean' ? c.enabled : undefined,
      name: typeof c.name === 'string' || c.name === null ? (c.name as string | null) : undefined,
      form: c.form === 'laptop' || c.form === 'desktop' ? (c.form as DeviceForm) : undefined,
    });
    return manager.snapshot();
  });
  ipcMain.handle('bitchord-connect:pair', (event, id: unknown) => {
    if (fromPage(event) && typeof id === 'string') void manager.pair(id);
  });
  ipcMain.handle('bitchord-connect:cancel-pairing', (event) => {
    if (fromPage(event)) manager.cancelPairing();
  });
  ipcMain.handle('bitchord-connect:forget', (event, id: unknown) => {
    if (fromPage(event) && typeof id === 'string') manager.forget(id);
  });
  ipcMain.handle('bitchord-connect:rescan', (event) => {
    if (fromPage(event)) manager.rescan();
  });
  ipcMain.handle('bitchord-connect:send', (event, id: unknown, message: unknown) => {
    if (!fromPage(event) || typeof id !== 'string' || !message || typeof message !== 'object') return false;
    return manager.send(id, message as SessionMessage);
  });

  manager.start();
  return manager;
}
