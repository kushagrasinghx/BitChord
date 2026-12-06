<div align="center">

# wavr

### A free, open-source Android music player with its own look

Based on [BitChord](https://github.com/kushagrasinghx/BitChord) by [kushagrasinghx](https://github.com/kushagrasinghx), licensed under GPL-3.0.

<img src="assets/screenshots.svg" alt="wavr splash and onboarding screens" width="420" />

</div>

> [!IMPORTANT]
> wavr is a fork of BitChord and is **not** affiliated with, endorsed by, or connected to BitChord's author, YouTube, Google or Spotify. All credit for the player, the Apple Music style layout and the playback engine belongs to the BitChord project.

## What wavr is

wavr keeps BitChord's layout and playback engine and gives it a new identity: a wave-themed violet and cyan accent, an original icon and splash, a dark aurora onboarding, and branded loading animations. It plays music from YouTube Music and your local library. No ads, no tracking, no account required.

## Features

**Playback (from BitChord)**
- Search, browse and play anything on YouTube Music
- Gapless playback with crossfade, Automix transitions, offline downloads, background playback
- Word-synced lyrics, animated album canvas, sleep timer, equalizer, playback speed
- Local music library

**Accounts (from BitChord)**
- Sign in with Google for personalised content
- Spotify: sign in to browse your playlists and Liked Songs. Tracks are matched to YouTube Music and played from there. wavr does not stream audio from Spotify.
- Last.fm and ListenBrainz scrobbling, Discord Rich Presence

**What wavr changes**
- Own name, icon and animated splash (wave-w draw-in on Android 12 and later)
- Dark aurora onboarding with a violet and cyan glow
- Violet to cyan accent palette
- wavr loading indicators: gradient comet ring and equalizer bars, and violet to cyan shimmer skeletons
- Renamed app, strings, and download folders (`Music/wavr`)

## Install

1. Download the latest APK from the [Releases](https://github.com/tharishaxkrishna-png/wavr/releases) page when one is published. Until then, open **Actions > Build wavr APK**, pick the latest green run and download the `wavr-apk` artifact.
2. Unzip if needed and open the APK on your phone. Allow "Install unknown apps" for your browser or file manager when asked.
3. Requires Android 8.0 or newer.

Debug and CI builds are signed with a throwaway key, so a build from a different key must be installed fresh rather than as an update.

## Build from source

```
git clone https://github.com/tharishaxkrishna-png/wavr
cd wavr
./gradlew assembleProdRelease
```

The wavr rebrand is applied by the `Build wavr APK` workflow (`.github/workflows/build-wavr.yml`) on top of the BitChord source before building. The source tree in this repository is still BitChord's, so read the workflow to see every change wavr makes.

## Credits and license

- [BitChord](https://github.com/kushagrasinghx/BitChord) by kushagrasinghx is the upstream project. See [NOTICE-BITCHORD.md](NOTICE-BITCHORD.md) and the original [LICENSE](LICENSE).
- BitChord also credits Convx, Kyant0/backdrop, am-lyrics, lrc.red, BetterLyrics and others. See its README and `ADDITIONAL.md` in this repository.
- wavr is released under the **GNU General Public License v3.0**, the same as BitChord. Anything you build from this repository must stay under GPL-3.0 and keep these credits.

## Disclaimer

wavr is not affiliated with YouTube, Google or Spotify. Use it at your own discretion and follow the terms of the services you sign in to.
