# Player UI refresh — validation

## Scope

- Home: theme-aware editorial greeting card with responsive typography.
- Sound effects: themed bottom sheet, grouped presets, existing tempo/pitch controls and reset. Overlay now observes font, light/dark, custom/adaptive accent settings; detached overlays explicitly release their composition. Repeated opening replaces the previous overlay.
- Ambient: removes continuous layout animation, bounds artwork for landscape/tablets, supports scrolling for short viewports, dims brightness temporarily, preserves the prior keep-screen-on flag and system-bar state, restores brightness on exit. Clock updates once per minute instead of every second.
- Player: mesh and legacy backdrops use the still sleeve rather than sampled Canvas video palettes. Non-continuous legacy gradients no longer drift on entry/track changes. Track-change crossfades and AutoMix handoffs remain.
- Startup: removes the synchronous image-loader creation and complete artwork-cache wipe on app-version changes. This preserves the warm disk cache across updates; no quantitative launch-time claim has been measured.
- Lyrics: manual, offline ChordPro notebook with preview, text selection/copy and ±12-semitone transpose, including slash bass notes. Does not invent chords, query a chord provider, alter audio pitch, or auto-sync chords. Notes are session state, not a permanent library; the UI explicitly warns users to keep a copy before switching songs.

## Automated checks

- `git diff --check`: clean.
- Added `GuitarChordsTest`: roots, extensions, slash bass, flat spellings, negative offsets, octave wrapping, preserving lyric text and section headers.
- Attempted `./gradlew :sharedUi:jvmTest --no-daemon`: blocked before Gradle starts because this sandbox has no Java/JDK. Android SDK is also absent. Tests and APK compilation are **not verified**.

## Required device checks

1. Compile `:app:assembleDebug` and run `:sharedUi:jvmTest` with the project's SDK/JDK setup.
2. Open Sound studio in system/light/dark modes and custom/adaptive accents. Select every preset, adjust pitch/tempo, reset, dismiss by gesture/back, reopen repeatedly; check that only one overlay exists and playback continues.
3. Open ambient with no track, a paused track, and a playing track. Rotate portrait/landscape; test large text. Close with tap/back, background/resume the app; confirm brightness, bars and keep-screen-on return to their original values.
4. Play a track with Canvas for at least one minute in mesh and legacy themes. The background should not follow the clip's palette or drift. Skip tracks and test AutoMix separately for expected crossfades.
5. Open lyrics, then Guitar chords. Paste `[C]Hello [Am7]world [G/B]`; Preview, +2 should show `[D]Hello [Bm7]world [A/C#]`. Reset restores the original chart. Copy notes before changing tracks. Confirm lyric seeking, auto-follow, translation and share selection still work.
6. Compare cold/warm launch using Android Macrobenchmark or `am start -W`, especially the first launch after an app update. Confirm cached artwork stays available offline. No measured startup improvement is asserted by this patch.

## Follow-up

Permanent per-track chord storage, licensed/attributed automatic chord providers, device performance measurements, and full visual regression coverage remain separate work. If an artwork decoding format changes in a future release, introduce a targeted cache-key version rather than deleting the entire image cache on every version bump.
