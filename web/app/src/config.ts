/** Build-time configuration, from Vite's `VITE_*` environment variables. */
const nativeShell = typeof window !== 'undefined' && !!(window as { zero?: unknown }).zero;

export const config = {
  /** Pinned in development by the manifest `key` (web/extension/wxt.config.ts). */
  chromiumExtensionId: import.meta.env.VITE_EXTENSION_ID_CHROMIUM || DEV_EXTENSION_ID,
  /** The extension packages (web/extension: `pnpm package` copies them into public/downloads). */
  extensionChromeUrl: import.meta.env.VITE_EXTENSION_CHROME_URL || '/downloads/bitchord-extension-chrome.zip',
  extensionFirefoxUrl: import.meta.env.VITE_EXTENSION_FIREFOX_URL || '/downloads/bitchord-extension-firefox.zip',
  /** The version the zips above hold, for the "update available" notice. */
  extensionManifestUrl: import.meta.env.VITE_EXTENSION_MANIFEST_URL || '/downloads/extension.json',
  androidAppUrl: import.meta.env.VITE_ANDROID_APP_URL || 'https://github.com/kushagrasinghx/BitChord/releases/latest',
  /** BitChord's Listen Together server. vite.config.ts refuses a production build without it. */
  partyServerUrl: import.meta.env.VITE_PARTY_SERVER_URL ?? '',
  /**
   * Running in a desktop shell: Electron (web/desktop), whose preload sets
   * `bitchordDesktop`, or the Native SDK shell (web/desktop-native), whose
   * host injects `window.zero`. The app is its own bridge in both, so
   * nothing asks for the extension.
   */
  desktop:
    typeof window !== 'undefined' &&
    (!!(window as { bitchordDesktop?: unknown }).bitchordDesktop || nativeShell),
  /**
   * Running in the Native SDK shell (web/desktop-native), whose host
   * injects `window.zero` (the JS bridge).
   */
  nativeShell,
  /**
   * The Native shell's loopback proxy (web/desktop-native/src/proxy.zig):
   * origin-sensitive traffic (YouTube, addon media, Listen Together HTTP)
   * routes through it so the host can strip/forge Origin. Null elsewhere.
   */
  nativeProxyBase: nativeShell ? 'http://127.0.0.1:48151' : null,
} as const;
