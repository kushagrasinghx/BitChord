# Player UI refresh — validation

## Scope

- Home: theme-aware editorial greeting card with responsive typography.
- Sound effects: themed bottom sheet, grouped presets, existing tempo/pitch controls and reset. Overlay now observes font, light/dark, custom/adaptive accent settings; detached overlays explicitly release their composition. Repeated opening replaces the previous overlay.
- Ambient: removes continuous layout animation, bounds artwork for landscape/tablets, supports scrolling for short viewports, dims brightness temporarily, preserves the prior keep-screen-on flag and system-bar state, restores brightness on exit. Clock updates once per minute instead of every second.
- Player: mesh and legacy backdrops follow sampled Canvas video frames again. A 48-second layer orbit adds stronger motion with video and subtle motion with still artwork. The recorded background layer moves rather than recalculating a fullscreen blur every animation frame; a 6% overscan covers translated edges. Motion pauses with playback, background lifecycle, hidden backdrops and AutoMix, and respects Reduce animation. Track-change and video-palette crossfades remain.
- Startup: removes the synchronous image-loader creation and complete artwork-cache wipe on app-version changes. This preserves the warm disk cache across updates; no quantitative launch-time claim has been measured.
- Lyrics: online chord lookup using public Ultimate Guitar, Chordtela, and Chord Indonesia search/chart pages. Provider searches run concurrently with isolated failures; results retain source labels and source-specific URL validation. Partial provider failures are shown without hiding successful results. Searches using song title and artist when the chord panel is opened, auto-selects only exact title+artist matches, and otherwise asks the user to choose a version. Includes loading/error/empty/retry states, source attribution/link, bounded in-memory chart cache, selection/copy, and ±12-semitone transpose. No chord generation, paid content bypass, audio pitch changes, or timestamp synchronization. A changed provider page format or access restrictions may prevent lookup.

## Automated checks

- `git diff --check`: clean.
- Added provider fixture tests (`OnlineChordsTest`) for search filtering, URL safety, markup conversion, strict matching, empty results, and unavailable pages. Added synthetic HTML fixture tests for both Indonesian providers, chord-line conversion, partial-page failures and provider-specific host checks. Live provider requests cannot be verified here: outbound networking is restricted to the sandbox host allowlist.
- Added `GuitarChordsTest`: roots, extensions, slash bass, flat spellings, negative offsets, octave wrapping, preserving lyric text and section headers.
- Attempted `./gradlew :sharedUi:jvmTest --no-daemon`: blocked before Gradle starts because this sandbox has no Java/JDK. Android SDK is also absent. Tests and APK compilation are **not verified**.

## Required device checks

1. Compile `:app:assembleDebug` and run `:sharedUi:jvmTest` with the project's SDK/JDK setup.
2. Open Sound studio in system/light/dark modes and custom/adaptive accents. Select every preset, adjust pitch/tempo, reset, dismiss by gesture/back, reopen repeatedly; check that only one overlay exists and playback continues.
3. Open ambient with no track, a paused track, and a playing track. Rotate portrait/landscape; test large text. Close with tap/back, background/resume the app; confirm brightness, bars and keep-screen-on return to their original values.
4. Play a track with Canvas for at least one minute in mesh and legacy themes. The background should follow sampled clip colours with stronger slow motion. Switch to still artwork: the gradient should continue a subtle orbit without exposed edges. Pause/resume, background/resume, enable Reduce animation, open fullscreen video and test AutoMix handoffs. Verify drift pauses/resumes smoothly and reduced-motion disables the orbit. Profile GPU/frame timing on a real device; no performance result is asserted.
5. Open lyrics, then Guitar chords with a known song. Verify all three providers against live pages, title/artist search, exact-match selection or version picker, source credits/link, copy, and transpose/reset. Block one provider and confirm results from the other providers remain visible with an unavailable-source notice. Try airplane mode and retry, a nonexistent title, restricted source responses, rapidly switching songs, and closing during requests. Verify cancellation prevents stale results and lyric seeking/translation/share still work. Confirm live provider HTML matches the fixture-tested parser before release.
6. Compare cold/warm launch using Android Macrobenchmark or `am start -W`, especially the first launch after an app update. Confirm cached artwork stays available offline. No measured startup improvement is asserted by this patch.

## Follow-up

Persistent offline chord storage, additional licensed providers, live provider contract checks, device performance measurements, and full visual regression coverage remain separate work. If an artwork decoding format changes in a future release, introduce a targeted cache-key version rather than deleting the entire image cache on every version bump.

### Multi-source integration caveat

The Chordtela and Chord Indonesia adapters use explicit search/article selectors and synthetic parser fixtures. Neither adapter has been validated against live pages in this restricted sandbox; do not interpret fixture coverage as proof of live availability. A challenge, unavailable endpoint, or changed page structure is reported as unavailable rather than producing invented chord text. Chart failure leaves the other source versions available for manual selection. Search does not bypass login, CAPTCHA, or paid content.

## Research follow-up

See [RESEARCH_AND_IMPROVEMENTS.md](RESEARCH_AND_IMPROVEMENTS.md) for pinned external references and the follow-up source audit. Search now emits per-provider progress instead of waiting for every source, with source filters and editable query metadata. Reader text sizing and opt-in auto-scroll are implemented but still need device checks. Auto-scroll is not synchronized to playback. The new PR workflow runs JVM tests on a configured GitHub runner; its presence does not mean checks have passed.
