# Research-backed follow-up audit

Date: 2026-12-12. Scope: this branch's chord search and player changes. This is a source-code review, not a claim of live provider or device validation.

## Sources consulted

1. AndroidX `GraphicsLayerModifier.kt` ([source](https://github.com/androidx/androidx/blob/99ddcf3cc7570a0ebb8c6597747d6bd177e40b86/compose/ui/ui/src/commonMain/kotlin/androidx/compose/ui/graphics/GraphicsLayerModifier.kt)): explicitly documents reading animated state inside the layer block to update layer properties without recomposition/relayout. Crosschecked against `PlayerBackdropMotion.kt`; that approach remains. Actual GPU cost still requires profiling.
2. Kotlin coroutines Flow merge implementation ([source](https://github.com/Kotlin/kotlinx.coroutines/blob/8de702c6c9d4767607f43e6228825c60ae1c6841/kotlinx-coroutines-core/common/src/flow/operators/Merge.kt)) and StateFlow ([source](https://github.com/Kotlin/kotlinx.coroutines/blob/8de702c6c9d4767607f43e6228825c60ae1c6841/kotlinx-coroutines-core/common/src/flow/StateFlow.kt)): informed emitting explicit progress and failure state rather than waiting for a batch of requests. Implementation uses structured `channelFlow` child jobs and a serial `runningFold`; cancellation is rethrown, not turned into a provider error.
3. Android's Now in Android offline-first repository ([source](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/data/src/main/kotlin/com/google/samples/apps/nowinandroid/core/data/repository/OfflineFirstNewsRepository.kt)): demonstrates the separation of local reads and network synchronization. Crosscheck: our chord cache is **memory-only**, not offline-first. Persistent chord storage is deferred, not advertised as implemented.
4. Third-party Chordtela browser extension ([source](https://github.com/odtmusisi19/ChordTelaChangeVew/blob/9689b55a1a243605279af6069d88f9e757767b6c/content.js)): references `.telabox` with nested `pre` elements. This is supporting evidence for an additional parser selector, not an authoritative provider API contract. No external code was executed or copied. Added `.telabox pre` and a regression fixture; live verification is still necessary.

## Findings and changes

| Finding in local source | Change |
| --- | --- |
| `awaitAll` delayed every search result until the slowest provider completed | Incremental search flow emits initial pending state and each provider completion independently |
| Partial source failure had no progress until completion | Pending source labels update while usable results stay selectable; source errors remain separate from chart-load errors |
| Large multi-source lists bury the chord reader | Source filters with counts; collapsible version list once a chart is loaded |
| Messy song metadata cannot be corrected | Editable title/artist query with explicit submit; typing does not fire requests |
| Chordtela parser omitted a container referenced by external implementation | Add `.telabox pre` alongside existing selectors |
| Fixed chart text and manual scrolling are awkward while playing guitar | Adjustable 12–24sp reader; opt-in auto-scroll with three speeds, foreground gating and stop at end. This is a reading aid, **not** lyric/audio synchronization |
| No pull-request checks were reported by `gh pr checks 1` | Add read-only PR/manual workflow for shared data/player JVM tests and report artifacts; no commits, releases or secrets in the workflow |

## Verification

- Added deterministic concurrency tests with deferred gates: fast provider emits before slow ones, failure isolation, cancellation of pending provider jobs.
- Added synthetic `.telabox pre` fixture. Existing URL allowlist, markup and transpose fixtures remain.
- `git diff --check` checked locally.
- Local Gradle execution remains blocked by missing Java/JDK. External provider sites and Gradle/Google dependency hosts are outside this sandbox's outbound allowlist.
- The new CI workflow is a verification path, **not** evidence that tests or builds have already passed. It requires SDK 36/37 and resolvable project dependencies. It runs JVM tests, not APK compilation or device instrumentation.

## Still needs device/live-provider work

- Verify all search endpoints and selectors on live provider responses; distinguish genuine empty results from changed markup/challenges.
- Run unit tests and compile the Android APK before release.
- Check progressive search + rapid query changes, closing/reopening mid-request, source filtering, text resizing and auto-scroll with background/resume.
- Profile startup and frame rendering on representative devices. Do not replace init joins without tracing their dependencies: source registry, downloads, queue restoration and encrypted stores rely on startup ordering.
- Persistent offline chord library and provider licensing/terms review before distributing long-lived downloaded charts.

## Follow-up audit: reliability and lifecycle

Reviewed chord networking, query matching, cache policy, UI effects, ambient window overrides, and startup initialization dependencies. Repository inventory currently contains roughly 600 Kotlin files across the examined source roots; this is **not** a complete line-by-line review of all modules.

- CI run `48957328900` failed in `android-actions/setup-android@v3`; tests were skipped. Job step metadata and annotations were available through the API, but downloading full logs failed due to sandbox networking. Replaced the extra SDK bootstrap with the Ubuntu runner's preinstalled command-line tools, installing SDK 36 for the shared modules. Updated checkout/setup-java/upload-artifact to verified newer major tags after deprecation warnings. The SDK-bootstrap root cause is not claimed to be fully diagnosed.
- Guard every chord network redirect against known HTTPS origins and credential-bearing URLs, not just the original chart link; reject cross-scheme redirects.
- Reuse existing lyrics-query normalization: remove upload packaging and ` - Topic`, but preserve recording variants such as Live/Acoustic. Manual query correction remains available.
- Add bounded process-only caches: 48 provider search entries for 5 minutes, 16 charts for 30 minutes, monotonic expiration, synchronized LRU access. Failed requests are not cached; explicit retries bypass the search cache. This is not persistent offline storage.
- Automatic chart load may try the next exact title/artist match after failure. A manually selected version is not silently replaced. Failed automatic URLs are excluded for that attempt; explicit retry can try again.
- Handle unavailable external-link applications without crashing the chord dialog.
- Ambient clock pauses offscreen and follows the device's 12/24-hour format. Window brightness, keep-screen-on, bar visibility and icon appearance are restored on background/exit and reapplied on resume. Dimming no longer raises an already-low brightness setting. Background tint follows the artwork accent and exit has an explicit accessible button.
- Added cache expiration/LRU tests, redirect-origin tests and query-variant regression cases. Local Gradle tests remain blocked by the missing JDK; a fresh CI result and real device checks are still required.

### Video capture and audio-settings pass

- The original video-reactive patch only consumed Canvas samples. Added an opt-in `MusicVideoWithBackdrop` host hook, retaining the previous host method as fallback. Android's portrait music-video surface now supplies 64px samples every three seconds when a mesh backdrop can use them. Fullscreen/landscape/mini surfaces do not opt in. Samples are scoped to the queue entry and video mode to avoid carrying the previous song's palette.
- Canvas initial/periodic GPU readback now follows the foreground lifecycle, not just the decoder. A shared tested interval policy rejects zero/negative intervals, enforces a 250ms floor, and stops repeated capture for paused, hidden, unrendered or transitioning video. Music-video keep-screen-on is foreground-gated and explicitly cleared on disposal.
- Cycling onboarding palettes now pause offscreen, handle an empty list safely, and bound timer intervals/indices.
- Playback speed and pitch are sanitized both on preference restore and setter: invalid/nonfinite/nonpositive values revert to 1x; finite values match the sound-control range 0.5–2x. This prevents corrupt settings from reaching the logarithmic pitch display or DSP. Added pure shared tests.
- Explicit chord retries now bypass chart cache as well as search cache.
- Follow-up CI run `48957709703` passed SDK setup, then failed the Gradle test step and produced test artifacts. Both log and artifact downloads are blocked by this sandbox's outbound allowlist, so its exact test failure was not accessible. Added bounded, escaped test/build diagnostic annotations and XML artifact uploads for the next run rather than guessing or disabling failing tests.

### Invite compatibility and lyrics availability

CI diagnostics for run `48958027550` exposed a real existing `JamInviteTest` failure: the test accepts the BitChord public origin while the shared parser only accepted the Azmusic origin. Crosschecking `backend/main.go` also showed `bitchord://party` landing links, but Android only registered/parsed `azmusic://party`.

- Accept both explicit web origins in the shared parser, retain the existing canonical share URL, and accept/register both custom schemes on Android. This does not establish domain ownership or assetlinks verification; those are deployment responsibilities.
- Keep host matching strict, reject userinfo/ports and non-ASCII/malformed invite codes, and add regressions rather than weakening/removing the failing test.
- Keep the chord dialog mounted when lyric controls auto-hide. Show chord search in landscape/tablet lyric placeholders too: chord availability must not depend on a lyric provider returning words.
- Added invite regressions in shared common tests and Android unit tests. The current PR workflow runs the shared tests; Android-specific tests and intent resolution still need an Android build/device.

### Verification checkpoint

- GitHub Actions run `48958358231` on commit `d0e4a5b` completed successfully: both shared-data and shared-UI JVM test tasks passed. This supersedes the earlier statement that these tasks had not run. It does **not** establish Android-specific compilation, APK assembly, live provider compatibility or device performance.
- Added a separate Android `compileProdDebugKotlin` CI job to cover the platform bridge, window lifecycle, settings and video readback changes. It uses no release signing credentials and skips watch bundling. This check has not yet completed at this documentation checkpoint.
- Diagnostic annotations retain compiler errors even if test reports also contain failures. Added four locally executed Python unit tests for escaping, mixed compiler/test failures, bounded logs and malformed report handling. Shared Gradle checks now use `--continue` to expose independent failures in the same run.

### Remaining build-environment blockers

Run `48958759479` exposed a confirmed Android SDK constraint: `sdkmanager` returned `Failed to find package 'platforms;android-37'`. Crosscheck of InnerTubeX tag `v0.7.0` ([version catalog at commit 4a2d292](https://github.com/MetrolistGroup/innertubex/blob/4a2d2926145ebadc9ac0a317f54e3f5efc370378/gradle/libs.versions.toml)) confirms it declares compileSdk 37. The app already requires 37. This patch does **not** downgrade SDKs, alter dependency versions without validation, or pretend Android compilation succeeded. The compile check remains visibly blocked until a suitable SDK/dependency environment is available.

The same run failed `:shared:compileKotlinJvm` after the earlier successful JVM run. Its annotation only exposed the failed task name, not the underlying cause. Expanded annotation reporting to include the Gradle failure context and final nested causes, with a fifth local Python regression test; the next run is needed to diagnose the exact cause rather than guess.

Chord and audio-overlay labels now use the app's selected locale, and chord transpose/text-size controls have descriptive screen-reader labels. Device accessibility and actual Android compilation remain pending.

### Search publication, pagination, and EQ input hardening

- Clearing search or switching catalogue invalidates the active request/session; a queued obsolete request is also rejected before publishing cached rows. Typeahead rechecks submission and catalogue after network suspension.
- Continuation failures retain visible rows and stop automatic retries until the explicit retry button is used. Loading state is released in `finally`; repeated/cyclic continuation tokens terminate pagination. Focus requests rerun when the search field becomes visible, and blank submit no longer dismisses input.
- Shared EQ sanitizers neutralize nonfinite balance/gain values, clamp finite values, and preserve frequency positions when a stored CSV band is malformed. Settings loading/writing, manual curves, and processor balance use them.
- Added five common Kotlin regression tests covering publication policy/cursors and EQ bounds, malformed storage, and finite curves. CI run 48960797816 passed the shared/sharedUi JVM job (150589296364, 2m34s), including these tests; this does not constitute Android or device validation. Local Python diagnostics: 5 tests pass; `git diff --check` passes. Existing Android CI blocker remains unavailable SDK platform 37.

### Home UI and recommendation refinement

- Restored the existing personalized Top Picks carousel in the active simplified Home layout (it was previously gated off). No new remote recommendation service or listening-data upload added.
- Recommendation shelves keep provider-personalized sections first, then use exact artist-name matches from local favourite creators as a tie-breaker, followed by existing shelf affinity. Prefer at most two shelves of the same kind before filling remaining slots. Rejected short shelves no longer consume songs that a later valid shelf could display; repeated/unplayable/hidden items are filtered.
- Recent local listening now feeds the quick-access tiles directly. Home mood buttons have clearer section context, 48dp minimum height and button semantics. Quick tiles have roomier rounded artwork and adaptive minimum height.
- Resume card now has a distinct primary play/pause button with localized accessibility labels and a tonal gradient. Home copy follows per-app language. Search/clear/microphone use Material icon buttons with 48dp requested targets, a 52dp standalone field and localized voice-search description (embedded host sizing still controls the top-bar field).
- Four new JVM recommendation tests cover artist ordering, diversity, deduplication/hidden filtering and rejected-short-shelf handling. CI run 48963197089: shared/sharedUi JVM tests passed (job 150596938994, 2m4s), including the four new tests. Android job 150596939186 stopped during SDK setup: unavailable platforms;android-37, before Kotlin compilation. Local Python diagnostic tests: 5 passed; whitespace clean. No screenshot/device validation performed.

### Inline chord reader and deliberate ambient exit

- Replaced the chord dialog with an inline lyric-area reader. ChordPro anchors render above their lyric column in monospaced text; section headings and plain lyric lines remain intact. Provider chord/lyric arrangements are community versions, not falsely timestamp-aligned to the audio or merged onto unrelated lyric-provider lines.
- Added a selected-state Ch chord control alongside Latin/translation controls in portrait, landscape and side-panel layouts; it works without timed lyrics. Latin/translation switches return to the normal lyrics reader. Chord reading keeps portrait controls available and reports scrolling so player gestures can stand down. Version/transpose/font/scroll options remain expandable inside the reader.
- Ambient ignores incidental background taps. Back and the exit button ask for confirmation; cancelling stays in ambient. Entering ambient removes the expanded player immediately before attaching the full-screen overlay. Playback is not stopped.
- Added three chord-layout regression tests (anchors, headings/plain text, slash/instrumental chords plus transpose). CI run 48978527954 passed shared/sharedUi JVM tests (job 150645552918, 2m2s), including all three new layout tests. Android job 150645552728 failed during SDK installation, before compilation, because platforms;android-37 remains unavailable. Five local Python diagnostic tests pass; whitespace clean. No device validation.

### Chord reading polish

- Chord and lyric rows now share collision-aware spacing: adjacent long chord names reserve space in the lyric row rather than silently drifting away from their following word. Tabs expand consistently to four spaces. Section labels and blank lines remain non-chord rows.
- Chord rows use warm gold emphasis while lyrics retain the player's readable foreground. Text stays monospaced and horizontally scrollable as a single aligned sheet. Added reading clearance above floating lyric controls and descriptive speed labels.
- Dragging the reader or leaving the foreground stops automatic scrolling; it does not fight manual reading or unexpectedly resume after returning to the app. Ambient exit has a 48dp minimum height and navigation-bar inset clearance, without weakening exit confirmation.
- Three additional JVM tests cover chord collisions, typed reading rows/blank lines, and tabs. CI run 48979106016 passed shared/sharedUi tests (150647386429, 2m16s). Android job 150647386155 stopped before compilation: platforms;android-37 unavailable. Five local Python diagnostic tests and whitespace checks pass; no Android/device verification claimed.

### Upstream main merge — 06b658585

- Merged `kushagrasinghx/BitChord` main at `06b658585891248bb7dafa117000b22540a96673` (shared ancestor `a085ac6fa7690f017f10ad49a22992c68061cd5f`). Upstream contributes 124 commits, overwhelmingly web/Electron changes.
- Preserved the fork's deliberate deletion of `web/` (1d132967e) and removed legacy Android/check workflows rather than resurrecting partial web sources or desktop-only CI. The existing player-validation workflow remains. Native chord, ambient, home and search changes are retained unchanged.
- Accepted upstream Android addon-auth configuration: `ADDON_AUTH_SERVER` must now be supplied through `local.properties` or the environment. The default is blank, not a baked-in official service URL. Builds warn when absent; attestation refuses with a clear error before attempting an invalid URL. **Addons requiring official verification will not work until an appropriate service URL is configured; other playback is not intentionally disabled.** No service credentials or URL have been invented/configured by this merge.
- Conflict-marker/index/whitespace checks passed; five Python diagnostic tests passed. Android compilation remains unverified locally (no JDK/SDK); previous CI blocker is missing Android SDK platform 37.
