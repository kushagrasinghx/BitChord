# wavr desktop PRERELEASE: Fix 7 to Fix 11 (UNTESTED, compile-checked in CI only)

Prerelease for testing only. Not the recommended Windows download; build 25 (1.0.7) stays the current one. Nothing here has been run on a real Windows PC.

Fix 9 (mpv IPC), on top of Fix 7 and Fix 8:
- The player now retries the connection to mpv for up to 15 seconds instead of giving up early.
- A real connect failure is logged instead of being swallowed.
- Compile-checked only. Whether it fixes the Windows playback problem is untested.

Fix 10 (fallback audio):
- If mpv cannot start or its pipe never connects, playback switches to a built-in JavaFX audio backend (OpenJFX 21.0.4 from Maven Central) so songs still play.
- The installer grows by about 15-20 MB.
- The fallback has no EQ (speed, volume, seek, mute and crossfade are mapped). Never run on a real PC.

Fix 11 (FFmpeg primary audio):
- Audio now decodes in-process with FFmpeg 7.1.1 (bytedeco/JavaCPP 1.5.12, from Maven Central) instead of the external mpv process. mpv stays for video.
- Includes EQ, speed (pitch kept) and a disposable on-disk audio span cache. No new processes.
- Installer grows by about 26 MB (FFmpeg natives). Code ported from BitChord-Desktop-Revived (GPL-3.0), so check licensing before wide release.
- Never run on a real PC. Compile-checked in CI only.

Includes everything in the previous Fix 7 + Fix 8 prerelease (cover and lyrics prefetch, AutoPlay retry, crash log, mpv pipe fix, crossfade handoff).
- Updater note: the in-app updater counts prereleases, so existing installs are offered this build.
- Unsigned, so SmartScreen may warn. mpv is bundled as before.

---

# wavr desktop: bundle 3 (unsigned build)

Adds, all opt-in unless noted: 30 lyrics themes + Settings picker, app-wide glass look (Obsidian/Bone), EQ + playback extras, scrobbling (ListenBrainz, Last.fm), Discord Rich Presence (wavr app id 1579825880635670591), Listen Together tab, downloads with offline synced lyrics, Taste Evaluation tab, SponsorBlock, UI zoom, tray/notifications/mini player, Windows media keys/SMTC/autostart/keep-awake/Mica, hover + SAVED list polish, per-theme crossfade length (mixing stays ON by default).

Default home, default lyrics look, app icon (kris's current one) and installer size are unchanged.

## UNTESTED (compile-verified only; never run)
- Windows-only: media keys + hotkeys, SMTC overlay, autostart, keep-awake, Mica, tray, notifications.
- Live network features: Listen Together against the relay, Discord, Last.fm (needs the user's own API key), ListenBrainz, SponsorBlock, downloads + offline playback.
- Audio results: EQ, speed, normalise, per-theme crossfade length (applied to mpv, never heard).
- Zoom, mini player, tray menu (not screenshot-checked); Spinning Record animation.
- Listen Together syncs track/position only (no shared queue).

## Added on the wavr side before release
- Discord presence: shows the new song right away on track change, no clear while the next track buffers (pause clears after 4 s), re-sent once the duration is known, status line shows the song, "Visit wavr" button. Compile-checked in CI only, never run against Discord.
