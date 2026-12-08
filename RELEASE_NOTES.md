# wavr desktop PRERELEASE 1.0.10: Fix 7 + fix8 (UNTESTED, compile-checked in CI only)

Prerelease for testing only. Not the recommended Windows download; build 25 (1.0.7) stays the current one. Nothing here has been run on a real Windows PC.

Includes everything in desktop-build-27 (Fix 7: play crash fix, mpv pipe fix, crash log, equal-power crossfade with midpoint handoff, Settings update button, reCover still cover, cover 404 fallback), plus:
- Cover and lyrics prefetch: halfway through a song, the next track's cover and lyrics are loaded in the background, so the song change shows them right away instead of a few seconds later.
- AutoPlay: when the queue ends and the radio lookup finds nothing, it retries once and then shows "AutoPlay could not find similar songs" instead of stopping silently.
- Left out on purpose: animated album covers on Home (their lookup uses Tidal's unofficial API, which wavr does not use on desktop).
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
