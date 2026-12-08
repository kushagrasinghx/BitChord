# BitChord Desktop: Electron → Tauri 2 + Rust Migration Plan

This document records what the Electron build did, how each piece maps onto
Tauri 2, and what changed. It is the reference for the migration in
`web/desktop` (the Tauri app) and `web/app` (the unchanged web player).

## 1. What the Electron app was

`web/desktop` was a thin native shell around the web player built from
`web/app`. It had no UI of its own. Its responsibilities were:

| Electron piece | Responsibility |
| --- | --- |
| `src/main.ts` | App lifecycle, single instance, `app://bitchord/` protocol serving `renderer/`, the bridge over IPC, header rules, window creation, IPC handlers for settings/downloads/config/playback/thumbar/window controls |
| `src/preload.ts` | `window.bitchordDesktop` (settings, paths, downloads, config, playback, thumbar, window controls, window state) and the `window.postMessage` ↔ IPC relay for the bridge |
| `src/browserShim.ts` | A `browser` global for the extension's TypeScript lib: cookies from the app session, `storage.local` as a JSON file, `tabs`/`scripting` backed by app windows |
| `src/dnr.ts` | `declarativeNetRequest` `modifyHeaders` rules applied through Electron's `webRequest` (YouTube/Spotify/Discord/lyrics impersonation, party Origin removal, lyric CORS) |
| `src/windows.ts` | Sign-in windows for Google, Spotify and Discord sharing the app session; external links to the system browser |
| `src/addons.ts` | Addon auth (P-256 attestation, proofs), sealed source storage, addon fetch, `bitchord-media://` audio proxy |
| `src/tray.ts` | "Close to tray" setting, tray icon and menu |
| `src/thumbar.ts` | Windows taskbar hover buttons (Previous / Play-Pause / Next / shuffle / repeat) |
| `src/memory.ts` | Background throttling and Windows working-set trimming while hidden |
| `src/appPaths.ts`, `configStore.ts`, `playbackStore.ts`, `storage.ts` | Music/BitChord folders, `config/settings.json`, `config/playback.json`, extension `storage.local` JSON |
| `src/downloads.ts` | Saving audio bytes into `Music/BitChord/downloads`, revealing them |

The bridge itself (ping, `yt.*`, `lyrics.*`, `spotify.*`, `discord.*`,
`addon.*`) was implemented by TypeScript shared with the browser extension
(`web/extension/lib`), running in Electron's main process.

## 2. Target architecture (Tauri 2 + Rust)

```
┌─────────────────────────────────────────────────────────────┐
│ Tauri 2 app (Rust)                                          │
│  • window + tray + sign-in windows + single instance        │
│  • loopback HTTP server on 127.0.0.1:<port>                 │
│      – serves web/app/dist (SPA fallback)                   │
│      – /__p/<token>/<url>   proxy with the DNR rules        │
│      – /__ws/<token>/<url>  WebSocket proxy (party server)  │
│      – /__callback/<token>  remote-page → Rust callbacks    │
│  • bridge services (yt, lyrics, spotify, discord, addons)   │
│  • stores: settings.json, playback.json, extension.json,    │
│    desktop.json, addons.json (same paths/formats)           │
└───────────────▲─────────────────────────────────────────────┘
                │ initialization_script (compatibility layer)
┌───────────────┴─────────────────────────────────────────────┐
│ web/app (unchanged React player)                            │
│  window.bitchordDesktop + window.postMessage bridge         │
│  fetch/XHR/WebSocket are redirected to the loopback proxy   │
└─────────────────────────────────────────────────────────────┘
```

Why a loopback proxy instead of Electron's `webRequest`:

- Tauri does not expose per-request header rewriting for requests made by the
  webview. The Electron app relied on it for YouTube/Googlevideo/lyrics
  requests made by the page itself (the `simpleRequestFetch` path) and for
  stripping `Origin` from Listen Together calls.
- The proxy reproduces exactly those rules at the HTTP layer. The page's
  `fetch`/`XHR`/`WebSocket` calls are redirected to a same-origin loopback
  endpoint by an injected compatibility script. Responses stream, `Range`
  works, and CORS is no longer involved because the page and the proxy share
  an origin (`http://127.0.0.1:<port>` in production).
- Requests made by Rust itself (the bridge's `yt.fetch`, Spotify, Discord,
  addons) go straight to `reqwest` and apply the same header rules in Rust;
  they never use the proxy.

Why the frontend stays unchanged:

- `web/app` already detects the desktop app through `window.bitchordDesktop`
  and talks to the bridge through `window.postMessage`. The injected script
  implements both, so the site's code is byte-for-byte the same.
- `bitchord-media://` URLs (addon audio) are rewritten to the proxy by the same
  script, so no Tauri custom protocol is needed and streaming still works.

## 3. Feature map

| Electron feature | Tauri 2 implementation |
| --- | --- |
| `app://bitchord/` static serving | Loopback server serves `web/app/dist` with SPA fallback; production loads `http://127.0.0.1:<port>/` |
| Preload `window.bitchordDesktop` | `initialization_script` builds the same object over Tauri commands |
| Bridge over IPC | `bridge_call` command + `bitchord-bridge:event` events; the init script relays `window.postMessage` |
| `browser.cookies` | `Webview::cookies_for_url` (includes httpOnly cookies) |
| `storage.local` JSON | `FileStorage` in Rust, same file and semantics |
| `declarativeNetRequest` | Ported rule engine in `proxy/rules.rs`; page requests through the proxy, Rust requests apply rules directly |
| Sign-in windows | `WebviewWindowBuilder` windows sharing the webview profile; cookie polling closes them when the session cookie appears |
| Discord token read | Init script in the discord.com window reads `localStorage` through a same-origin iframe and posts it to `/__callback/<token>` |
| `safeStorage` sealed addon sources | OS keychain through the `keyring` crate, with the same `{sealed,data}` JSON shape and a plain fallback |
| `bitchord-media://` proxy | Rewritten to the loopback proxy; no Origin/Referer forwarded |
| Tray + close to tray | `tauri::tray::TrayIconBuilder`, close-request interception |
| Thumbar | Windows `ITaskbarList3` through the `windows` crate (gated to Windows) |
| Memory release | `window.gc()` (exposed through WebView2 flags) + Windows working-set trim on hide |
| Single instance | `tauri-plugin-single-instance` |
| External links | `tauri-plugin-opener` |
| Window controls / state | Tauri window commands (`minimize`, `toggle_maximize`, `close`, `set_fullscreen`, `is_maximized`, `is_fullscreen`) |
| `app.getPath('music')` | `dirs::music_dir()` |
| `app.getPath('userData')` | Electron-compatible path: `%APPDATA%/BitChord`, `~/Library/Application Support/BitChord`, `~/.config/BitChord` |
| Logging | `tauri-plugin-log` |

## 4. Data compatibility

The Rust app reads and writes the same files the Electron app used:

- `Music/BitChord/config/settings.json` — desktop config mirror.
- `Music/BitChord/config/playback.json` — resume state.
- `Music/BitChord/downloads/` — saved tracks.
- Electron `userData`:
  - `bitchord-extension.json` — bridge preferences and Discord account.
  - `bitchord-desktop.json` — `closeToTray`, `trayHintShown`.
  - `bitchord-addons.json` — sealed addon sources and addon auth session.

Because the paths and JSON shapes are preserved, an existing install keeps its
settings and playback state. The one exception is the addon source list: the
Electron build sealed it with Electron's `safeStorage` key, which a Tauri process
cannot read, so addons saved by that build have to be added once again.

## 5. Performance

- Tauri uses the OS webview (WebView2/WKWebView/WebKitGTK) instead of bundling
  Chromium: far lower baseline memory and faster startup.
- The loopback proxy streams responses (`reqwest` → `axum` body stream) instead
  of buffering media; `Range` requests are forwarded.
- The page is same-origin with the proxy, so no CORS preflights and no base64
  IPC for media.
- Rust services use `tokio` and `reqwest` with connection pooling; no blocking
  I/O on the UI thread.
- Background throttling: while hidden, the page is asked to release memory
  (`window.gc()` when exposed) and Windows working sets are trimmed.
- Single-instance and tray keep background activity to the music and the
  Discord gateway only.

## 6. Validation

- `cargo check` / `cargo test` for the Rust backend (including the Windows
  target for the thumbar code).
- `pnpm --filter @bitchord/app build` for the unchanged frontend.
- `pnpm tauri build` produces the platform bundle (requires the OS webview
  dependencies; on Linux `webkit2gtk-4.1`, `gtk3`, `libsoup3`).
- Manual smoke test: startup, navigation, playback, sign-in windows, settings,
  downloads, tray, window controls.

## 7. What is intentionally different

- The app origin is `http://127.0.0.1:<port>` instead of `app://bitchord`. The
  frontend only uses `location.origin` for its own relay, so behaviour is
  unchanged.
- Windows tray balloon hints are replaced by the tray tooltip (Tauri has no
  balloon API); the close-to-tray behaviour itself is identical.
- The page's background throttling is controlled by hiding the window and
  calling `window.gc()` rather than by Electron's `backgroundThrottling`.
