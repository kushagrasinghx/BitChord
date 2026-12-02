import { describe, expect, it, vi } from 'vitest';

vi.mock('electron', () => ({ app: {}, dialog: {}, net: {}, Notification: {}, shell: {} }));
const { installerPattern, newerInstaller } = await import('./update');

const DOWNLOAD = 'https://github.com/kushagrasinghx/BitChord/releases/download/v1.11/';
// The names CI's electron-builder gives the installers (artifactName in electron-builder.yml).
const FILES = [
  'BitChord-1.11.0-win-x64.exe',
  'BitChord-1.11.0-win-x64.exe.blockmap',
  'BitChord-1.11.0-mac-arm64.dmg',
  'BitChord-1.11.0-mac-x64.dmg',
  'BitChord-1.11.0-linux-x86_64.AppImage',
  'BitChord-1.11.0-linux-amd64.deb',
  'BitChord-v1.11.apk',
];
const release = (tag: string, files = FILES, base = DOWNLOAD) => ({
  tag_name: tag,
  assets: files.map((name) => ({ name, browser_download_url: base + name })),
});
const pick = (platform: NodeJS.Platform, arch: string, appImage = false) => {
  const pattern = installerPattern(platform, arch, appImage)!;
  return FILES.filter((name) => pattern.test(name));
};

describe('installerPattern', () => {
  it("picks each system's own installer, and only that", () => {
    expect(pick('win32', 'x64')).toEqual(['BitChord-1.11.0-win-x64.exe']);
    expect(pick('darwin', 'arm64')).toEqual(['BitChord-1.11.0-mac-arm64.dmg']);
    expect(pick('darwin', 'x64')).toEqual(['BitChord-1.11.0-mac-x64.dmg']);
    expect(pick('linux', 'x64', true)).toEqual(['BitChord-1.11.0-linux-x86_64.AppImage']);
    expect(pick('linux', 'x64', false)).toEqual(['BitChord-1.11.0-linux-amd64.deb']);
  });

  it('has nothing for a system the app is not built for', () => {
    expect(installerPattern('freebsd', 'x64', false)).toBeNull();
  });
});

describe('newerInstaller', () => {
  const windows = installerPattern('win32', 'x64', false)!;

  it("finds a newer release with this system's installer", () => {
    expect(newerInstaller(release('v1.11'), '1.10.0', windows)).toEqual({
      version: '1.11',
      url: `${DOWNLOAD}BitChord-1.11.0-win-x64.exe`,
    });
  });

  it('ignores a release that is not newer', () => {
    expect(newerInstaller(release('v1.10'), '1.10.0', windows)).toBeNull();
    expect(newerInstaller(release('v1.9.2'), '1.10.0', windows)).toBeNull();
  });

  it("waits until the release carries this system's installer", () => {
    expect(newerInstaller(release('v1.11', ['BitChord-v1.11.apk']), '1.10.0', windows)).toBeNull();
  });

  it("only links this repository's downloads", () => {
    expect(newerInstaller(release('v1.11', FILES, 'https://example.com/'), '1.10.0', windows)).toBeNull();
  });

  it('never treats a tag it cannot read as newer', () => {
    expect(newerInstaller(release('v1.11-beta'), '1.10.0', windows)).toBeNull();
    expect(newerInstaller({ assets: [] }, '1.10.0', windows)).toBeNull();
  });
});
