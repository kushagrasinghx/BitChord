# wavr desktop (Mac / Windows)

Desktop build of **wavr**, a GPL-3.0 fork of [BitChord](https://github.com/kushagrasinghx/BitChord) (credit: BitChord authors). The player, lyrics and Now Playing UI are the app's own Android sharedUi code running on Compose Multiplatform. Themes: Obsidian (black + champagne) and Bone (cream).

Branch: `desktop-krishna`. Desktop module: `desktop/`, shared player UI: `sharedUi/`.

## Status: what is real vs untested

REAL (verified on Linux/Xvfb with local files, on the first handoff build):
- App launches and runs stable (60s+ clean, no exceptions).
- Home/Search/Library screens render.
- Playback: position advances, scrubber and synced lyrics track the song (mpv backend).
- Now Playing: glass styling, video mode (16:9) and audio mode.

UNTESTED:
- Installers and CI for them: not set up on this branch yet.
- The newer Now Playing layout (lyrics hidden by default with a toggle) is not on this branch yet and not yet runtime-verified.
- Online streaming could not be verified (sandbox IP blocked); local-file playback was.

## Requirements
- Runtime: **mpv** on PATH (`brew install mpv` / `winget install mpv`). Installers do not bundle mpv.
- Build: JDK 17.

## Build and run
```
./gradlew :desktop:run
./gradlew :desktop:packageDmg   # on a Mac
./gradlew :desktop:packageMsi   # on Windows
```

## Fonts
SF Pro Display OTFs are bundled under `desktop/src/main/resources/fonts/` per the project owner's decision. Without them the theme falls back to the system sans. Newsreader (OFL) is bundled.

## Screenshots
See `captures/` (Linux/Xvfb captures from the first handoff build, local files).

## Credit

Desktop build by Krishna Vijay.
