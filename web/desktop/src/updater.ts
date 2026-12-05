/**
 * Auto-update from GitHub Releases. The repository is set in package.json
 * ("bitchordUpdates": { "repo": "owner/name" }); each release carries the
 * Windows installer (BitChord-Installer-<version>.exe) and the Linux
 * AppImage. BitChord checks at start and every six hours, downloads a newer
 * installer in the background, and runs it when you choose Restart.
 */
import { app, ipcMain, net, Notification, shell, type BrowserWindow } from 'electron';
import { createWriteStream, existsSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { spawn } from 'node:child_process';

export type UpdateState =
  | { state: 'unconfigured' }
  | { state: 'idle' | 'checking' | 'current'; checkedAt?: number }
  | { state: 'downloading'; version: string; progress: number }
  | { state: 'ready'; version: string; notes: string }
  | { state: 'available'; version: string; notes: string; url: string }
  | { state: 'failed'; message: string };

let status: UpdateState = { state: 'idle' };
let installer: string | null = null;
let win: () => BrowserWindow | null = () => null;

function repo(): string | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const pkg = require(join(app.getAppPath(), 'package.json')) as { bitchordUpdates?: { repo?: string } };
    const r = pkg.bitchordUpdates?.repo?.trim();
    return r && /^[\w.-]+\/[\w.-]+$/.test(r) ? r : null;
  } catch {
    return null;
  }
}

const newer = (a: string, b: string) => {
  const pa = a.replace(/^v/, '').split('.').map(Number);
  const pb = b.replace(/^v/, '').split('.').map(Number);
  for (let i = 0; i < 3; i++) if ((pa[i] ?? 0) !== (pb[i] ?? 0)) return (pa[i] ?? 0) > (pb[i] ?? 0);
  return false;
};

function set(next: UpdateState): void {
  status = next;
  win()?.webContents.send('desktop:update', status);
}

export async function checkForUpdates(manual = false): Promise<UpdateState> {
  const r = repo();
  if (!r) {
    set({ state: 'unconfigured' });
    return status;
  }
  if (status.state === 'downloading' || status.state === 'ready') return status;
  set({ state: 'checking' });
  try {
    const res = await net.fetch(`https://api.github.com/repos/${r}/releases/latest`, { headers: { Accept: 'application/vnd.github+json' } });
    if (!res.ok) throw new Error(`GitHub answered ${res.status}`);
    const rel = (await res.json()) as { tag_name: string; body?: string; html_url: string; assets: { name: string; browser_download_url: string; size: number }[] };
    const version = rel.tag_name.replace(/^v/, '');
    if (!newer(version, app.getVersion())) {
      set({ state: 'current', checkedAt: Date.now() });
      return status;
    }
    const notes = (rel.body ?? '').slice(0, 2000);
    const wanted = process.platform === 'win32' ? /Installer.*\.exe$/i : /\.AppImage$/i;
    const asset = rel.assets.find((a) => wanted.test(a.name));
    if (!asset || process.platform !== 'win32') {
      // Linux (and a release without a Windows installer): point at the release page.
      set({ state: 'available', version, notes, url: rel.html_url });
      if (manual) void shell.openExternal(rel.html_url);
      return status;
    }
    await downloadInstaller(asset.browser_download_url, asset.size, version, notes);
    return status;
  } catch (error) {
    set({ state: 'failed', message: error instanceof Error ? error.message : String(error) });
    return status;
  }
}

async function downloadInstaller(url: string, size: number, version: string, notes: string): Promise<void> {
  const dir = join(app.getPath('temp'), 'BitChord Update');
  mkdirSync(dir, { recursive: true });
  const file = join(dir, `BitChord-Installer-${version}.exe`);
  set({ state: 'downloading', version, progress: 0 });
  if (!existsSync(file)) {
    const res = await net.fetch(url);
    if (!res.ok || !res.body) throw new Error(`download failed (${res.status})`);
    const out = createWriteStream(file);
    const reader = res.body.getReader();
    let got = 0;
    let lastSent = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      got += value.byteLength;
      if (!out.write(value)) await new Promise((r) => out.once('drain', r));
      if (Date.now() - lastSent > 400) {
        lastSent = Date.now();
        set({ state: 'downloading', version, progress: size ? got / size : 0 });
      }
    }
    await new Promise<void>((r) => out.end(r));
    if (size && got !== size) throw new Error('the download was incomplete');
  }
  installer = file;
  set({ state: 'ready', version, notes });
  if (Notification.isSupported()) {
    new Notification({ title: `BitChord ${version} is ready`, body: 'Restart BitChord to update.', silent: true }).show();
  }
}

/** Runs the downloaded installer and quits, so it can replace the app. */
export function installUpdate(): void {
  if (!installer || !existsSync(installer)) return;
  spawn(installer, [], { detached: true, stdio: 'ignore' }).unref();
  app.quit();
}

export function initUpdater(getWindow: () => BrowserWindow | null): void {
  win = getWindow;
  ipcMain.handle('desktop:updateState', () => status);
  ipcMain.handle('desktop:checkUpdates', () => checkForUpdates(true));
  ipcMain.on('desktop:installUpdate', () => installUpdate());
  if (!app.isPackaged) return;
  setTimeout(() => void checkForUpdates(), 30_000);
  setInterval(() => void checkForUpdates(), 6 * 3600_000);
}
