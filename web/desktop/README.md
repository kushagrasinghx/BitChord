# BitChord Desktop

The BitChord web player (`web/app`) as a Windows desktop app, built with Electron.

The web player normally needs the BitChord browser extension to talk to YouTube, Spotify and Discord. This app doesn't. It runs the extension's own code (`web/extension/lib`, `entrypoints/background.ts`) in Electron's main process, on top of a small `browser.*` shim. The page finds it through its usual "page relay" bridge, so `web/app` needs no changes.

| File | What it does |
|---|---|
| `src/main.ts` | The window, the `bitchord://app` protocol that serves `web/app/dist`, the bridge IPC, and sign-in windows |
| `src/shim.ts` | `browser.storage / cookies / declarativeNetRequest / tabs / scripting / permissions` implemented on Electron |
| `src/preload.ts` | Relays the page's bridge messages to the main process and back |
| `build.mjs` | Bundles everything with esbuild |

## Build

From `web/` (Node 22+):

```bash
corepack pnpm install
cd app && VITE_PARTY_SERVER_URL=https://your-party-server npx vite build   # the web player
cd ../desktop && npm install
npm start        # run it
npm run dist     # release/BitChord Setup x.y.z.exe and BitChord-x.y.z-portable.exe
```

`VITE_PARTY_SERVER_URL` is the "Listen Together" server. Without a real one, Listen Together needs a custom server entered in the app.

## Sign-in

Google, Spotify and Discord sign-in open in windows inside the app, which share the app's cookie jar. A sign-in window closes itself once it reaches `music.youtube.com` or `open.spotify.com`. Other links open in your default browser.
