import { app, dialog, net, Notification, shell } from 'electron';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { compareVersions } from '@bitchord/shared';

/**
 * Tells the user when a newer BitChord desktop app is out, as the phone app
 * does (AppUpdateChecker.kt): GitHub's latest release, counted only once it
 * carries this system's installer, which .github/workflows/desktop.yml
 * attaches after the release is published. Clicking the notification
 * downloads that installer; installing it over this one keeps the user's
 * sign-ins and settings.
 */

const LATEST = 'https://api.github.com/repos/kushagrasinghx/BitChord/releases/latest';
/** Only this repository's own downloads go into the notification. */
const DOWNLOADS = 'https://github.com/kushagrasinghx/BitChord/releases/download/';
/** The app can run for days; it checks at launch and then this often. */
const EVERY_MS = 12 * 60 * 60 * 1000;

export interface Release {
  tag_name?: string;
  assets?: { name?: string; browser_download_url?: string }[];
}

/**
 * This system's installer among a release's files, as electron-builder.yml's
 * artifactName names them (BitChord-1.11.0-win-x64.exe, -mac-arm64.dmg,
 * -linux-x86_64.AppImage, -linux-amd64.deb). On Linux, the same kind of
 * package as the one running.
 */
export function installerPattern(platform: NodeJS.Platform, arch: string, appImage: boolean): RegExp | null {
  if (platform === 'win32') return /-win-.+\.exe$/;
  if (platform === 'darwin') return new RegExp(`-mac-${arch}\\.dmg$`);
  if (platform === 'linux') return appImage ? /-linux-.+\.AppImage$/ : /-linux-.+\.deb$/;
  return null;
}

/** The release's version and installer link, when it's newer than [current] and carries this repository's [installer]. */
export function newerInstaller(release: Release, current: string, installer: RegExp): { version: string; url: string } | null {
  const version = release.tag_name?.replace(/^v/, '');
  if (!version || compareVersions(version, current) !== 1) return null;
  const url = release.assets?.find(
    ({ name, browser_download_url: href }) => name && installer.test(name) && href?.startsWith(DOWNLOADS),
  )?.browser_download_url;
  return url ? { version, url } : null;
}

export function checkForUpdates(): void {
  // Offline, rate-limited or no release yet: it tries again next time.
  const run = () => check().catch(() => {});
  void run();
  setInterval(run, EVERY_MS);
}

async function check(): Promise<void> {
  const installer = installerPattern(process.platform, process.arch, !!process.env.APPIMAGE);
  if (!installer) return;
  // GitHub refuses requests without a User-Agent; a generic one, nothing about the user.
  const response = await net.fetch(LATEST, {
    headers: { 'User-Agent': 'BitChord-Desktop', Accept: 'application/vnd.github+json' },
  });
  if (!response.ok) return;
  const found = newerInstaller((await response.json()) as Release, app.getVersion(), installer);
  if (!found) return;
  const { version, url } = found;

  // Once per version, not at every launch.
  const marker = join(app.getPath('userData'), 'update-notified');
  if (readText(marker) === version) return;
  writeFileSync(marker, version);
  tell(version, url);
}

function readText(file: string): string | null {
  try {
    return readFileSync(file, 'utf8');
  } catch {
    return null;
  }
}

/** Held so the notification, and its click handler, aren't garbage collected while it's on screen. */
let shown: Notification | null = null;

/**
 * A system notification; or a dialog where there's none to show (some Linux
 * desktops) or Windows won't deliver it (the user turned BitChord's, or all,
 * notifications off), so the update isn't missed.
 */
function tell(version: string, url: string): void {
  const title = `BitChord ${version} is available`;
  const body = 'Download the update. Installing it keeps your sign-ins and settings.';
  const download = () => void shell.openExternal(url);
  const ask = () =>
    void dialog
      .showMessageBox({ type: 'info', title: 'BitChord', message: title, detail: body, buttons: ['Download', 'Later'], defaultId: 0, cancelId: 1 })
      .then(({ response }) => response === 0 && download());
  if (!Notification.isSupported()) return ask();
  shown = new Notification({ title, body });
  shown.on('click', download);
  shown.on('failed', ask);
  shown.show();
}
