# BitChord Desktop

BitChord for Windows, macOS and Linux: the web player (`web/app`) in a native
window, with the companion extension's work done by Rust. Built with
**Tauri 2**; Electron is no longer used.

The site's code is unchanged. It detects the desktop app through
`window.bitchordDesktop` and talks to the bridge through `window.postMessage`,
exactly as it does with the Firefox extension. A small script, injected by Tauri
before the page's own code runs, provides both and redirects the page's
cross-origin requests to the app's loopback proxy.

## How it works

| Piece | What it does |
|---|---|
| `src-tauri/src/proxy/` | A loopback HTTP server on `127.0.0.1:<port>`. It serves the built web player with an SPA fallback, and `/__p/<token>/<url>` forwards the page's requests with the header rules Electron's `webRequest` used to apply (YouTube/Googlevideo impersonation, lyric CORS, Listen Together's native-client `Origin` removal). Responses stream, so `Range` and media work; `/__ws/<token>/<url>` proxies WebSockets the same way. |
| `src-tauri/src/platform/init.js` | The compatibility layer: `window.bitchordDesktop` (settings, paths, downloads, config, playback, thumbar, window controls), the `window.postMessage` ↔ Tauri command bridge, and the `fetch`/`XHR`/`WebSocket` rewrite to the proxy. |
| `src-tauri/src/bridge.rs` | The bridge's method table (`ping`, `yt.*`, `lyrics.*`, `spotify.*`, `discord.*`, `addon.*`), served over Tauri commands instead of Electron IPC. |
| `src-tauri/src/services/` | YouTube sign-in and fetching, Spotify, Discord rich presence, lyric providers and addon auth, ported from `web/extension/lib`. Cookies are read from the webview's jar through Tauri's cookie API, including httpOnly cookies. |
| `src-tauri/src/platform/` | The main window, sign-in windows, the tray, the Windows taskbar buttons and memory release while hidden. |
| `src-tauri/src/{config_store,playback_store,storage}.rs` | The same `Music/BitChord/config/*.json` and Electron `userData` files as before, so existing settings, addons and playback state carry over. |

The browser extension (`web/extension`) is still built and published for
browsers; the desktop app no longer depends on it.

## Develop

Prerequisites: Node 22+, pnpm (the version in `web/package.json`), Rust stable,
and the OS webview's development packages.

```bash
# 1. Install the workspace
corepack pnpm --dir web install

# 2. Run the app against the Vite dev server (HMR, DevTools)
corepack pnpm --dir web/desktop dev
```

`tauri dev` starts `web/app` on <http://localhost:5173> and opens the Tauri
window against it. The loopback proxy runs alongside it; the page reaches it
cross-origin in development and same-origin in a packaged build.

### Linux system packages

Tauri uses WebKitGTK. On Debian/Ubuntu:

```bash
sudo apt install libwebkit2gtk-4.1-dev libayatana-appindicator3-dev librsvg2-dev \
                 glib-networking build-essential curl wget file libxdo-dev libssl-dev
```

On Fedora: `webkit2gtk4.1-devel libappindicator-gtk3-devel librsvg2-devel`.
On Arch: `webkit2gtk-4.1 libappindicator-gtk3 librsvg`.

## Build

A production build needs the Listen Together server address, as the web build
does. Set it for the build:

```bash
VITE_PARTY_SERVER_URL=https://your-party-server.example \
  corepack pnpm --dir web/desktop build
```

Addons that ask for BitChord verification also need the auth service address at
compile time (`BITCHORD_ADDON_AUTH_URL`); without it those addons report that
this build has no verification service.

The output is in `web/desktop/src-tauri/target/release/bundle/`:

- Windows: `nsis/BitChord_1.10.0_x64-setup.exe`
- macOS: `dmg/BitChord_1.10.0_arm64.dmg` and `x64`
- Linux: `appimage/BitChord_1.10.0_amd64.AppImage` and `deb/BitChord_1.10.0_amd64.deb`

## Tests

```bash
corepack pnpm --dir web/desktop test
```

This runs the compatibility-layer harness (`scripts/test-init.mjs`) and the
Rust unit/integration tests (`cargo test`), which cover the DNR rule engine, the
loopback proxy, Spotify parsing/TOTP, playback state and the taskbar glyphs.

## Data

- `Music/BitChord/` (or `Music/BitChord-Dev` for a debug build): `config/settings.json`,
  `config/playback.json` and `downloads/`.
- Electron's `userData` folder, reused as is: `bitchord-extension.json`,
  `bitchord-desktop.json` and `bitchord-addons.json`.

## What is different from the Electron build

- The page's origin is `http://127.0.0.1:<port>` (same-origin with the proxy)
  instead of `app://bitchord`. The frontend only uses `location.origin` for its
  own relay, so behaviour is unchanged.
- Windows tray balloon hints are replaced by the tray tooltip; close-to-tray
  itself is unchanged.
- Background memory release uses `window.gc()` where the webview exposes it and
  Windows working-set trimming, instead of Electron's `backgroundThrottling`.

## Unsigned builds

The CI workflow does not code-sign. Windows SmartScreen and macOS Gatekeeper
will warn on first launch, as the Electron builds did.
