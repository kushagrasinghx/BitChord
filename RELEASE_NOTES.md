# wavr desktop PRERELEASE: Fix 7 for the play crash (UNTESTED, may fix the play crash on Krishna's PC)

This is a prerelease for testing only. It is not the recommended Windows download; build 25 (1.0.7) stays the current one. None of this has been run on a real Windows PC (compile-checked in CI only).

What it changes on top of build 25:
- Play crash: the shared pages (Now Playing queue) threw "AppUi.install was not called" on desktop; a desktop host now answers (downloaded marks and library sort are real, swipe-to-play-next and pinned playlists are stubs).
- mpv pipe: the Windows named pipe is read through kernel32 PeekNamedPipe/ReadFile, so a blocked read can no longer freeze the player thread on loadfile.
- Crash log: a plain-text log at %APPDATA%\wavr\logs\wavr.log with uncaught exceptions and play-path steps. It stays on the PC, nothing is uploaded.
- Crossfade: equal-power curve, and the track handoff happens at the midpoint of the blend.
- Settings: a "Download and install update" button next to "Check for updates". It uses the same updater as before: it reads the releases of flamex111/wavr on GitHub, checks the .sha256 file published with the same release, then starts the installer. The updater counts prereleases, so existing installs are offered this build.
- Now Playing: the reCover theme shows the still cover instead of the looping clip.
- Left out on purpose: animated album covers on Home. Their lookup uses Tidal's unofficial API (and Apple and community indexes), which wavr does not use on desktop, so that part of the submitted patch was removed.
- Version 1.0.9. Unsigned, so SmartScreen may warn. mpv is bundled as before.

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
