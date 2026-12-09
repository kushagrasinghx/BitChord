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

### Validation performed while completing the migration

- `cargo test --release`: 17/17 pass (rule engine, loopback proxy serving the
  SPA and proxying a remote request, Spotify parsing/TOTP/secrets,
  `yt.auth` cookie and SAPISID-hash shape, session-cookie recognition).
- `scripts/test-init.mjs` (the compatibility-layer harness): desktop API,
  bridge relay, fetch/XHR/WebSocket rewriting all pass.
- `web/app`'s suite: 255 tests in 35 files, all pass (the frontend is
  unchanged; these run against the same code the app ships).
- `pnpm tauri build`: the optimized binary (LTO, `opt-level = "s"`, stripped;
  ~9 MB) plus the `.deb` and `.rpm` bundles. The AppImage step was exercised up
  to linuxdeploy, which needs a standard `/usr` GTK layout (it builds in CI on
  GitHub runners; this sandbox had no root for the system packages).
- Headless end-to-end run (Xvfb + a real WebKitGTK session): the app started,
  the webview loaded the built player through the loopback proxy (root and
  deep routes 200, hashed assets 200), the bridge pinged, and the Home feed
  rendered real YouTube Music content through `yt.fetch` — with the frontend
  build byte-for-byte the one `web/app` produces.

## 7. Fixes applied while completing the migration

1. **The page's commands were rejected by Tauri's IPC access control.** Tauri
   classifies `http://127.0.0.1:<port>` — the origin the app serves the player
   on — as a *remote* URL, and every invoke from a remote origin needs an
   explicit capability grant. `bridge_call` (the bridge) and every window
   command were therefore denied, and the page showed "Get the Extension"
   instead of its content. Two changes fix it, both in `src-tauri`:
   - `build.rs` registers the app's commands in the application ACL manifest
     (`AppManifest::new().commands(&[…])`), which generates
     `allow-<command>` permissions for them.
   - `capabilities/default.json` adds `"remote": { "urls": ["http://127.0.0.1:*",
     "http://localhost:*"] }` (the loopback origins the app itself creates) and
     lists those `allow-<command>` permissions alongside the existing
     `core:*`/`opener`/`log` ones. Sign-in windows are not covered by the
     capability (it names `windows: ["main"]`), so they still cannot invoke
     anything.
2. **User-agent parity.** Electron presented Chromium's user agent to the site,
   the bridge's requests and the proxy (`app.userAgentFallback`,
   `chromeUserAgent()`). The main window now sets the same Chrome UA
   (`services/http.rs::chrome_user_agent`), and the two Rust HTTP clients send
   it by default; sign-in windows keep the webview's own agent, as Electron's
   did.
3. **Tauri's IPC fetch was being proxied on Windows.** Tauri invokes commands
   with `fetch`: on macOS, Linux and iOS over the custom `ipc://localhost`
   scheme, on Windows and Android over `http://ipc.localhost/<cmd>` — an
   ordinary *http* URL. The compatibility layer redirects the page's
   cross-origin http(s) requests to the loopback proxy, so on Windows it
   caught the IPC fetch too (`http://ipc.localhost` is cross-origin) and the
   proxy answered 502 for it. Every invoke then failed — the bridge ping never
   got a reply, the site showed "Get the Extension", and Home, Search and
   Browse stayed empty (all content waits on the bridge). macOS and Linux
   were unaffected, which is why the Linux smoke test passed. `proxyTarget`
   now leaves every `*.localhost` host alone (Tauri's IPC, assets and other
   custom-protocol hosts); plain `localhost` with an explicit port is still
   proxied. `scripts/test-init.mjs` covers both forms.
4. **Google sign-in opened the system browser instead of the app's window.**
   The opener plugin's injected script intercepts clicks on every
   `target="_blank"` link and opens it with the OS — which sent
   accounts.google.com to Chrome, where signing in does nothing for the app.
   The plugin is now built with `open_js_links_on_click(false)`, and the
   compatibility layer routes new windows itself: `window.open` and
   `target="_blank"`/modifier clicks invoke `open_url`, which opens sign-in
   hosts in the app's own window and everything else externally, exactly as
   Electron's `setWindowOpenHandler` did. The webview's own
   `on_new_window`/`on_navigation` remain as the backstop. Sign-in popups
   (Google's account chooser) load in the same window, as Electron's did.
5. **Plain addon files didn't play ("not found").** Shaka plays a plain file
   by assigning it to the audio element's `src` (src= mode), which the patched
   `fetch` never sees — and no webview can load `bitchord-media://`. The
   compatibility layer now rewrites media-element `src` values (and
   `setAttribute('src')`) to the proxy's `/__m/` route. HLS/DASH manifests
   keep flowing through the patched fetch, where Shaka resolves relative
   segment URLs against the original `bitchord-media://` address. The `/__m/`
   route now forwards only `Range`/`If-Range`/`Accept` and the app's own
   User-Agent (as Electron's protocol did — media CDNs fingerprint
   browser-ish requests), answers media preflights with `GET, HEAD` +
   `Range`, and serves nothing but GET/HEAD.
6. **Discord sign-in never delivered its token.** The discord.com window's
   script POSTed the token to `/__callback` as `application/json` from an
   https page: the browser preflighted first, the proxy had no OPTIONS
   answer, and the fetch failed silently. The script now sets the window
   title (`BC:<token>`, read by `on_document_title_changed`) and posts
   no-cors with a simple content type; `/__callback` also answers preflights,
   with `Access-Control-Allow-Private-Network`. The account check retries
   three times, as the extension's polling did.
7. **Every `discord.state` push said `gateway: "off"`.** `set_status` held the
   service mutex while `announce` tried to `try_lock` it; the fallback always
   reported "off". Status changes are now read under the lock and announced
   outside it.
8. **Addon auth sent the wrong platform string.** `std::env::consts::OS`
   ("windows"/"macos"/"linux") went into the attestation and the fetch
   User-Agent where Electron sent `process.platform` ("win32"/"darwin"/"
   linux"); a service that validates the platform would refuse every desktop.
   `platform::process_platform()` reports the Electron strings, also to the
   frontend's `window.bitchordDesktop.platform`.
9. **Smaller parity gaps closed:** the cookie watcher now watches all six
   YouTube session cookies (a sign-out can rotate `SID` alone), plus Spotify's
   `sp_dc`; `spotify.setConnected` broadcasts `spotify.authState` again;
   minimized windows release memory (Electron's 'minimize' hook); the taskbar
   buttons are re-applied when the window comes back or the theme switches;
   the tray picks its icon for the screen density and shows the first-hide
   hint; the main window's close takes the Discord presence down and closes
   sign-in windows on every platform; the `.deb` declares its webview
   dependencies; macOS builds are ad-hoc signed; the NSIS installer removes
   the old Compose MSI (`installer-hooks.nsh`); `bitchord-addons.json` keeps
   Electron's `clockOffset` key; an `outdated_app` refusal backs off for 30
   seconds instead of 15 minutes; `downloads.reveal` no longer rejects names
   containing `..`; a zero `savedAt` is replaced as Electron did; and the
   desktop workflow builds on pushes and pull requests again.

## 8. What is intentionally different

- The app origin is `http://127.0.0.1:<port>` instead of `app://bitchord`. The
  frontend only uses `location.origin` for its own relay, so behaviour is
  unchanged.
- Windows tray balloon hints are replaced by the tray tooltip (Tauri has no
  balloon API); the close-to-tray behaviour itself is identical.
- The page's background throttling is controlled by hiding the window and
  calling `window.gc()` rather than by Electron's `backgroundThrottling`.
