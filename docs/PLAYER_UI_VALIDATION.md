# Player UI refresh — validation

## Scope

- Home: theme-aware editorial greeting card with responsive typography.
- Sound effects: themed bottom sheet, grouped presets, existing tempo/pitch controls and reset. Overlay now observes font, light/dark, custom/adaptive accent settings; detached overlays explicitly release their composition. Repeated opening replaces the previous overlay.
- Ambient: removes continuous layout animation, bounds artwork for landscape/tablets, supports scrolling for short viewports, dims brightness temporarily, preserves the prior keep-screen-on flag and system-bar state, restores brightness on exit. Clock updates once per minute instead of every second.
- Player: mesh and legacy backdrops use the still sleeve rather than sampled Canvas video palettes. Non-continuous legacy gradients no longer drift on entry/track changes. Track-change crossfades and AutoMix handoffs remain.
- Startup: removes the synchronous image-loader creation and complete artwork-cache wipe on app-version changes. This preserves the warm disk cache across updates; no quantitative launch-time claim has been measured.
- Lyrics: online chord lookup using public Ultimate Guitar search/chart pages. Searches using song title and artist when the chord panel is opened, auto-selects only exact title+artist matches, and otherwise asks the user to choose a version. Includes loading/error/empty/retry states, source attribution/link, bounded in-memory chart cache, selection/copy, and ±12-semitone transpose. No chord generation, paid content bypass, audio pitch changes, or timestamp synchronization. A changed provider page format or access restrictions may prevent lookup.

## Automated checks

- `git diff --check`: clean.
- Added provider fixture tests (`OnlineChordsTest`) for search filtering, URL safety, markup conversion, strict matching, empty results, and unavailable pages. Live provider requests cannot be verified here: outbound networking is restricted to the sandbox host allowlist.
- Added `GuitarChordsTest`: roots, extensions, slash bass, flat spellings, negative offsets, octave wrapping, preserving lyric text and section headers.
- Attempted `./gradlew :sharedUi:jvmTest --no-daemon`: blocked before Gradle starts because this sandbox has no Java/JDK. Android SDK is also absent. Tests and APK compilation are **not verified**.

## Required device checks

1. Compile `:app:assembleDebug` and run `:sharedUi:jvmTest` with the project's SDK/JDK setup.
2. Open Sound studio in system/light/dark modes and custom/adaptive accents. Select every preset, adjust pitch/tempo, reset, dismiss by gesture/back, reopen repeatedly; check that only one overlay exists and playback continues.
3. Open ambient with no track, a paused track, and a playing track. Rotate portrait/landscape; test large text. Close with tap/back, background/resume the app; confirm brightness, bars and keep-screen-on return to their original values.
4. Play a track with Canvas for at least one minute in mesh and legacy themes. The background should not follow the clip's palette or drift. Skip tracks and test AutoMix separately for expected crossfades.
5. Open lyrics, then Guitar chords with a known song. Verify title/artist search, exact-match selection or version picker, source credits/link, copy, and transpose/reset. Try airplane mode and retry, a nonexistent title, restricted source responses, rapidly switching songs, and closing during requests. Verify cancellation prevents stale results and lyric seeking/translation/share still work. Confirm live provider HTML matches the fixture-tested parser before release.
6. Compare cold/warm launch using Android Macrobenchmark or `am start -W`, especially the first launch after an app update. Confirm cached artwork stays available offline. No measured startup improvement is asserted by this patch.

## Follow-up

Persistent offline chord storage, additional licensed providers, live provider contract checks, device performance measurements, and full visual regression coverage remain separate work. If an artwork decoding format changes in a future release, introduce a targeted cache-key version rather than deleting the entire image cache on every version bump.
