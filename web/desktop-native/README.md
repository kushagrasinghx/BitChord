# BitChord Native (system WebView shell)

An experimental [Native SDK](https://native-sdk.dev) desktop shell for
BitChord on the `native-app` branch: a small Zig host binary rendering
the existing web player (`../app`) in the **system** WebView
(WebKitGTK on Linux, WebView2 on Windows, WKWebView on macOS) — the
intended replacement for the Electron shell in `../desktop`
(same bundle id `in.bitchord.desktop`), chosen for small build size
and low RAM over the Electrobun/CEF port on `feat/desktop-electrobun`.

Why this shape: the package observed on Linux is **55 MB** installed
(4.3 MB stripped host binary + the ~50 MB frontend build), versus
252 MB download / 823 MB extracted for the bundled-CEF Electrobun
build. The remaining weight is the frontend itself (ONNX models +
WASM assets), not the shell. RAM is dominated by the WebView engine
processes (WebKitGTK web/network processes ~298 MB PSS total at idle
on the home screen in the smoke test below) rather than the host
binary; there is no bundled Chromium and no Node/Bun main process.

## Prerequisites

- Node.js 24+ and pnpm (for `../app`)
- **Zig 0.16.x** — the Native SDK 0.11 build graphs target 0.16 APIs;
  0.15 fails to compile them and newer majors may break them
- Native SDK CLI 0.11.1, installed globally:
  `npm install -g @native-sdk/cli`
- Linux: WebKitGTK 6.0 development libraries (`native doctor` checks)
- Windows: the WebView2 Evergreen runtime (preinstalled on current
  Windows 10/11; `native doctor` checks)

Install Zig 0.16.0 however you manage toolchains (e.g. the tarball
from https://ziglang.org/download/0.16.0/ , or `zigup 0.16.0`).
`scripts/native.mjs` refuses other Zig versions with a pointer here
instead of failing mid-compile, and honors `$ZIG` / `$NATIVE_SDK_PATH`
overrides.

## Commands

Everything goes through `scripts/native.mjs`, which resolves the
framework checkout from a global `@native-sdk/cli` install
(`npm root -g`) into `$NATIVE_SDK_PATH` for `build.zig`, checks the
Zig version, and defaults `zig build package` to the host target
(the template defaults to macOS):

```sh
node scripts/native.mjs dev       # Vite dev server (../app) + shell
node scripts/native.mjs run       # build frontend, then run the shell
node scripts/native.mjs build     # host binary only (zig-out/bin/BitChord)
node scripts/native.mjs package   # Linux install tree in zig-out/package/
node scripts/native.mjs test      # zig test (see toolchain note below)
node scripts/native.mjs doctor    # environment + manifest checks
node scripts/native.mjs check     # manifest validation
```

`npm run dev|run|build|package|test|check|doctor` in this directory
are equivalents. The scripts are plain Node `.mjs`; nothing here
needs Bun — Node is the supported path (repo/CI standard, and the
Vite build itself stays on Node; running Vite under Bun's runtime is
not a supported configuration). Bun can execute the wrapper scripts
if you prefer it locally, but it doesn't change the build.

## How the frontend fits

- `app.json` declares the existing player as the frontend:
  `frontend.dist = "frontend/dist"`, so the build stages a copy
  there (the manifest validator rejects dist paths outside the app).
- `build.zig` builds `../app` in place by running its own build
  steps directly under Node (`tsc -p .` then `vite build`, cwd
  `../app`), then `scripts/stage-frontend.mjs` copies `../app/dist`
  into `frontend/dist/` (gitignored). It does not spawn `pnpm`:
  recent pnpm ships a shebang-less shell shim as its bin, which
  Zig's process spawn rejects with `InvalidExe`.
- `VITE_PARTY_SERVER_URL` is required by `../app`'s production
  build; the zig step passes through your environment or falls back
  to `https://party.example.com` (the same placeholder CI uses) so
  local shell builds work. Listen Together needs a real URL from
  `../app/.env.local` or the environment.
- Files over the Native SDK bundler's **16 MiB per-file cap**
  (`assets.zig` reads each asset whole with a 16 MiB limit) are
  staged to `frontend/dist-large/` and copied into the finished
  package by `scripts/postpackage-large-assets.mjs`. Without this,
  packaging the 23 MiB beat-tracking ONNX model fails the whole
  package with a bare `StreamTooLong`. Upstream fix welcome.
- Dev loop: `native dev` starts Vite from `app.json`'s dev command
  (Vite's bin invoked directly under Node with root `../app`, port
  5173 — not via pnpm, whose shebang-less shim Zig's spawn rejects)
  and the shell loads it via `NATIVE_SDK_FRONTEND_URL`
  (`frontend.sourceFromEnv` in `src/main.zig`); packaged builds serve
  the staged assets from `zero://app`. The asset root is resolved
  exe-relative at startup (`resolveAssetsRoot` in `src/main.zig`):
  the Linux host canonicalizes a relative root against the cwd only,
  so launching a packaged build from any other directory would
  otherwise look for `frontend/dist` there and show a file-not-found
  error page.

## Toolchain quirks handled here

- **Zig version**: see Prerequisites. `minimum_zig_version = "0.16.0"`
  in `build.zig.zon`.
- **ELF linker**: Zig 0.16's self-hosted linker rejects the
  `R_X86_64_PC64` relocations in current glibc `crt1.o` `.sframe`
  sections, failing Debug links on recent toolchains. `build.zig`
  forces `use_lld` on both executables (Debug exe links again).
  Forcing it on the *test* compile makes `zig test -flld` segfault,
  so tests on affected systems run as
  `node scripts/native.mjs test -Doptimize=ReleaseFast`.
- **Stripped release binary**: `package_app_mod.strip = true`
  (module-level in Zig 0.16) — 18 MiB unstripped → 3.5 MiB shipped.
- **SDK path**: no absolute machine path is baked in; resolve via
  `-Dnative-sdk-path=`, `$NATIVE_SDK_PATH`, or the wrapper script.

## Verified (Linux, this machine)

- `native validate` / `doctor` / `check`: manifest valid, system
  WebView (WebKitGTK 6.0) available.
- `node scripts/native.mjs test -Doptimize=ReleaseFast`: pass.
- `node scripts/native.mjs package`: 55 MB install tree
  (`bin/BitChord` 4.3 MB stripped + `resources/frontend/dist/`
  including both ONNX models, `share/applications`, icons).
- Packaged binary smoke run: stays alive, window "BitChord"
  1280×820, frames published; process tree PSS ≈ 298 MB at idle
  (WebKitGTK web + network processes dominate).
- Automation build (`-Dautomation=true`): `ready=true`, focused
  WebView on `zero://app`, source kind `assets`.
- Bridge stores (automation round-trips, sandboxed data dir):
  settings default/set/get persisted, config merge persisted with
  the `desktop` mirror, playback set/get/saveNow persisted with
  invalid-state rejection, `paths.root` = data dir. Files land in
  `<data>/config/` (`settings.json`, `bitchord-desktop.json`,
  `playback.json`), mirroring Electron's stores.
- Loopback proxy (live curl against dev and packaged builds):
  `/__bitchord-ping`, OPTIONS preflight, `/media/` passthrough with
  Range (206 + `Content-Range` preserved), `/yt/` passthrough,
  `/party/` POST forwarding. Oversized-host and unknown routes are
  refused (400/404). Upstream responses are decompressed
  transparently and requested as identity: forwarding gzip bytes
  labeled identity corrupted text formats (youtubei.js could not
  extract the player id from a gzipped `iframe_api`, leaving Home
  on skeleton loaders forever).
- Addon host (automation round-trips, sandboxed data dir):
  loadSources null → saveSources → loadSources round-trip with the
  plaintext absent from `bitchord-addons.json` at rest (sealed,
  verified by offline AES-GCM decrypt); checkAuth/auth-fetch refuse
  `unauthenticated` with no verification service configured;
  anonymous addon.fetch returns upstream status/body. Lyrics:
  permission denied → request → granted → fetch 200 against
  lrclib.net; unlisted origins refused `forbidden`. Downloads:
  begin/chunk/commit writes the expected cleaned, numbered files
  under `~/Music/BitChord/downloads`; bad extensions refuse;
  abort removes the temp file.
- `yt.fetch` (bridge): anonymous fetch served host-side; the ping
  result claims the `yt`, `addon` and `lyrics` capabilities (the page
  gates music queries on `yt`). Signed-in auth (`yt.auth`) remains unsupported
  until the extension host lands, so requests browse anonymously.
- Dev loop: `node scripts/native.mjs dev` serves Vite on
  `http://127.0.0.1:5173/` and the shell loads it
  (`source kind=url`, automation `ready=true`).
- JS bridge foundation: `bitchord.ping` and `bitchord.appInfo`
  handlers in `src/main.zig` (exact-origin policy:
  `zero://app`, `zero://inline` for automation, dev URL) round-trip
  via `native automate bridge`; unknown commands are
  default-denied. The page exposes inert detection helpers
  (`config.nativeShell`, `nativeBridgeInvoke`/`nativeAppInfo` in
  `web/app/src/desktop.ts`) that change no behavior yet.

## Electron-parity status

Done: system-WebView shell loading the real player (dev + packaged),
JSON file stores behind the bridge (`bitchord.settings.*`,
`bitchord.config.*`, `bitchord.playback.*`, `bitchord.paths.root`,
`bitchord.ping`, `bitchord.appInfo`), the page-side `DesktopApi`
adapter in `web/app/src/desktop.ts` (downloads stream over chunked
begin/chunk/commit bridge calls into `~/Music/BitChord/downloads`,
mirroring Electron's naming/validation), the extension-bridge relay
to `bitchord.bridgeCall` serving anonymous `yt.fetch`, the addon
host (`addon.fetch` with the 401-BitChord auth loop,
`addon.checkAuth`, `addon.loadSources`/`saveSources` with sources
sealed at rest, and the P-256 attestation flow against the
build-time `-Daddon-auth-url` service — empty disables auth exactly
like Electron builds without `BITCHORD_ADDON_AUTH_URL`), lyrics
(`lyrics.fetch` with the known-origin allowlist and persisted
grants, Apple amp-api header rule), and the HTTP loopback proxy
(`/yt/`, `/media/`, `/party/`) with the page routing
origin-sensitive traffic through it. Party **WebSockets connect
directly** (the proxy is HTTP-only), so the party server sees a
browser Origin for the socket while HTTP calls arrive origin-less
as from a native app. `.github/workflows/native.yml` builds and
uploads the Linux package in CI.

Not ported (SDK limits, degraded honestly rather than faked):

1. Signed-in browser accounts: `yt.auth*`, `spotify.*`,
   `discord.*`. Electron reads session cookies (SAPISID, sp_dc,
   Discord tokens via page scripting) through its extension host;
   the Native hosts expose no cookie-store or JS-eval seam to Zig
   bridge handlers, and the ping therefore doesn't claim
   `yt.auth`/`spotify`/`discord` — the page shows those features
   unavailable and browses YouTube anonymously via the proxy.
2. Window chrome: the window is frameless (`titlebar: "chromeless"`)
   with app-drawn minimize/maximize/close buttons in the header,
   wired to the host's real minimize/close verbs; the SDK has no
   maximize verb, so on Linux the toggle goes through GTK directly
   (macOS/Windows get minimize + close only). Header drag starts a
   platform window move best-effort (the SDK's drag channel is
   canvas-first; Alt+drag always works). Fullscreen stays DOM
   fullscreen (the SDK has no window-fullscreen verb for the page
   either). Tray is unsupported on Linux in Native SDK (close = quit
   there; `closeToTray` is stored but not honored on Linux).
3. Distribution beyond CI artifacts: installers and code signing
   are manual steps per platform (macOS signing/notarization is
   the only tooled path; Windows packages as a directory, Linux as
   an install tree), and the SDK's native update feed is macOS-only.

Native SDK 0.11.x is experimental and pre-1.0; capabilities vary by
platform — see https://native-sdk.dev/docs/platform-support before
relying on any of the above.
