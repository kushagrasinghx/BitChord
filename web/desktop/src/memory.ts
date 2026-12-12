import { app, type BrowserWindow } from 'electron';
import { execFile } from 'node:child_process';
import { join } from 'node:path';

/**
 * While the window is minimised or in the tray, nobody sees the page, so it
 * goes to the background as a browser tab would: it stops drawing and decoding
 * the video preview, and the music plays on (the player's fades run on timers
 * for this, web/app/src/state/player.ts). The command-line switches in
 * main.ts still keep the process at full priority and its timers at full
 * pace, so Automix's analysis isn't slowed. On Windows, the memory the app
 * then isn't using goes back to the system.
 *
 * Measured on Windows 11, Task Manager's memory summed over the app's
 * processes, two minutes after minimising: idle on Settings, 138 MB → 20–30 MB;
 * playing, 238 MB → 110–160 MB, at half the CPU (5.6% → 2.6% of a core).
 */
export function releaseMemoryWhileHidden(window: BrowserWindow): void {
  const away = () => {
    window.webContents.setBackgroundThrottling(true);
    trimWorkingSets();
    if (
      process.platform !== 'win32' &&
      !window.isDestroyed?.() &&
      typeof window.webContents.executeJavaScript === 'function'
    ) {
      void window.webContents.executeJavaScript('typeof window.gc === "function" && window.gc()').catch(() => {});
    }
  };
  const back = () => window.webContents.setBackgroundThrottling(false);
  window.on('minimize', away);
  window.on('hide', away);
  window.on('restore', back);
  window.on('show', back);
}

/**
 * Asks Windows to trim the app's processes' working sets. Setting a process's
 * maximum working set (to the soft default it already has) makes Windows page
 * out what's over it; the process takes back what it touches again, so
 * playback keeps what it needs and the rest stays free for other apps. Electron
 * has no API for this, and PowerShell needs nothing added to the app (~0.2 s).
 */
function trimWorkingSets(): void {
  if (process.platform !== 'win32') return;
  const pids = app.getAppMetrics().map(({ pid }) => pid);
  if (pids.length === 0) return;
  const script = `foreach ($id in ${pids.join(',')}) { $p = Get-Process -Id $id -ErrorAction SilentlyContinue; if ($p) { $p.MaxWorkingSet = $p.MaxWorkingSet } }`;
  // By full path: a bare name is looked up in the working directory and PATH first.
  const powershell = join(process.env.SystemRoot ?? 'C:\\Windows', 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe');
  execFile(powershell, ['-NoProfile', '-NonInteractive', '-Command', script], { windowsHide: true }, (error) => {
    if (error) console.warn('BitChord: trimming memory failed', error);
  });
}
