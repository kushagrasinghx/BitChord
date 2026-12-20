# Octave AutoMix / Song Transitions — Decompiled Implementation Notes

This document describes how **song transitions** work in the decompiled Octave Android app (`Octave.apk`) so the behavior can be ported to BitChord's `ported-automix` Android branch.

The implementation is split across four layers:

1. **Settings / UI** — choosing Off / Crossfade / AutoMix, mixing style, same-album behavior, and crossfade length.
2. **Planner** — computing a transition plan from track analyses + playback state.
3. **Strategy selector** — choosing which internal render style/effect preset to use, with genre/danceability/acousticness gates and substitutions.
4. **Playback engine** — converting the plan into `FadeOpts` (`t2`) and running the two-deck blend (`t3.r` → `g3`), plus fallback paths.

> ### Decompilation caveat (important)
> `source/` is the JADX fallback-decompiled Java tree. `x9/k.java` and `x9/k9.java` contain **mangled/reversed control flow** from failed decompilation of obfuscated methods. The authoritative behavior for those two classes is the bytecode in:
> - `apktool/smali/x9/k.smali` — strategy selector `k.a(f): h`
> - `apktool/smali/x9/k9.smali` — planner `k9.f(e9): g9`
>
> Smali field names are the raw short names (`i/j/k/l` on `y9/j5`, `a/b/c/d…` on model classes); the Java files show the surviving names (`f31604i`, etc.). Where this document gives a smali-derived rule and the Java fallback disagrees, **trust the smali rule**.

---

## 1. Key files and symbols

| Area | File(s) | Important symbols |
|---|---|---|
| Settings model | `source/y9/j5.java` | `f31604i` (`autoMix`), `f31606j` (`automixSameAlbum`), `f31608k` (`automixStyle`), `f31610l` (`crossfadeMode`), `f31600g` (`crossfade` seconds), `f31602h` (`gapless`); accessors `e()`, `g()`, `h()` |
| Settings persistence | `source/y9/s5.java` | JSON keys `"autoMix"`, `"automixSameAlbum"`, `"automixStyle"`, `"crossfade"`; validation of style strings |
| Style mode parsing | `source/x9/u0.java`, `v0.java` | `AUTOMATIC`, `APPLE`, `LEGACY`; `u0.a(String)` |
| Crossfade mode parsing | `source/x9/c1.java`, `d1.java` | `AUTOMATIC`, `MANUAL`, `OFF`; `c1.a(modeStr, seconds)` |
| Transition mode enums | `source/x9/l9.java`, `f9.java` | UI mode: `OFF`, `CROSSFADE`, `AUTOMIX`; plan kind: `SEAM`, `CROSSFADE`, `AUTOMIX` |
| State / availability | `source/x9/n9.java`, `q2.java`, `m9.java`, `p9.java`, `v4.java`, `v6.java` | `n9` snapshot; `q2`→`m9` mapping; `p9` unavailability reason + messages |
| Planner input | `source/x9/e9.java` (`Inputs`) | outgoing/incoming analysis, timing, style, passthrough, seek, IDs, preview |
| Planner | `source/x9/k9.java` + `apktool/smali/x9/k9.smali` | `f(Inputs): Plan?`, helpers `a`–`e`, constants `f29109a`, `f29110b` |
| Planner args | `source/x9/f.java` (`Args`) | all gates passed to strategy selector |
| Plan | `source/x9/g9.java` (`Plan`) | fade/bass swap/ratio/offset/filter/pll/kind/style/bars/BPM/laws/decision/fireAt |
| Strategy router | `source/x9/k.java` + `apktool/smali/x9/k.smali` | `a(Args): Decision`, `b(...)`, `c(List)`; catalog `f29065d` |
| Strategy/decision models | `x9/j.java` (`Strategy`), `x9/g.java` (`Candidate`), `x9/h.java` (`Decision`), `x9/i.java` (`Gate`) | selection + substitution logging |
| Catalog constants | `x9/k.java`, smali `x9/k.smali` | `f29062a` allowed genre IDs, `f29063b`, `f29064c`, `f29065d` strategies |
| Style catalogs | `source/x9/e0.java`, `d0.java`, `c0.java` | styles (effects), render map, substitution map, DSL helpers |
| Effect DSL | `x9/s.java` (params), `x9/x.java` (FX params), `x9/m.java`, `v.java`, `r.java`, `w.java`, curve types (`l`, `n`, `o`, `p`, `t0`, `x0`, `u`, `d9`, `u2`) | parameter automation + FX sends + filter curve |
| Fade opts | `source/x9/t2.java` (`FadeOpts`) | hand-off from plan/engine to transition runner |
| Orchestration | `source/x9/w6.java` | `m(...)` around line 2336, `s(...)` at 5298, `O(...)`, diagnostics, fallback logic |
| Blend execution | `source/x9/t3.java` | `r(String, float, boolean, t2)` at line 1928; staging, gain curves, engine start |
| Blend coroutine / fallback | `source/x9/g3.java`, `f3.java` | `g3.invokeSuspend` at 134; `f3.run()` |
| UI | `source/u9/t00.java`, `source/t9/ad.java`, `source/t9/v7.java`, `source/u9/k10.java` | settings rows, QuietSheet selector, "AutoMixing"/"Crossfading" labels, option lists |
| Analysis model | `source/x9/x8.java` | `TrackAnalysis` fields incl. BPM, phase, confidence, key/Camelot, energy, bars, sections, deadAir, loudOnset, genreIds, danceability, acousticness |

Existing repository context lives in `README.md`; this file is intentionally standalone.

---

## 2. End-to-end flow

```
Settings (y9.j5 / y9.s5)
   │  autoMix, automixSameAlbum, automixStyle, crossfade seconds, crossfadeMode string
   ▼
w6.s(wireless, outgoingAnalysis) ──► base fade seconds + bassSwap flag
w6.m(...)                         ──► assembles e9.Inputs
   │   - chooses mode: AUTOMIX > CROSSFADE > OFF
   │   - checks p9 availability (Sing / Party / Live / Hi-Res)
   │   - checks same-album suppression (automixSameAlbum)
   │   - skips when there is no next track or the computed base fade is <= 0
   ▼
k9.f(Inputs) ──► Plan? (null = no blend / seam / refusal)
   │  advanced path (bassSwap true): tempo/key/energy/seam/entry laws; calls k.a(Args)
   │  simplified path (bassSwap false): base fade only, empty decision
   ▼
k.a(Args) ──► Decision (catalog render style + substitutions + gate)
   │  if Plan.kind == SEAM → no blend
   ▼
t2 FadeOpts built from Plan
   ▼
t3.r(cueId, fadeSeconds, bassSwap, FadeOpts)
   │  stages decks/player, builds gain/pll curves, apple-plan envelopes
   ▼
g3 coroutine blend loop (or f3 posted fallback)
```

---

## 3. Settings, persistence, and parsing

### 3.1 Model fields (`y9.j5`)

| Java field (source) | Smali name | Persisted key | Meaning |
|---|---|---|---|
| `f31604i` | `i` | `"autoMix"` | Master AutoMix switch. `true` selects **AutoMix** mode; `false` uses crossfade mode parsing. |
| `f31606j` | `j` | `"automixSameAlbum"` | Allow mixing inside the same album. Default/off behavior protects artist segues. |
| `f31608k` | `k` | `"automixStyle"` | Planner style string: `"automatic"` / `"apple"` / `"legacy"` (validated; normally lowercase). |
| `f31610l` | `l` | `"crossfadeMode"` (preferences key; see `y9.c`/`y9.l2`; j5 debug label) | Crossfade length mode string: `"automatic"`, `"manual"`, `"off"` (or null/empty → derived). |
| `f31600g` | `g` | `"crossfade"` | Crossfade seconds integer (UI slider 1..12; also used as manual length). |
| `f31602h` | `h` | `"gapless"` | Gapless flag; affects zero-fade fallback (`0.4 s` when transitions are unavailable or Off and gapless is on, else `0`). |

`j5` accessors:
- `e()` returns `f31604i` (`autoMix`)
- `g()` returns `f31606j` (`automixSameAlbum`)
- `h()` returns `f31608k` (`automixStyle`)
- `k()` returns `f31600g` (`crossfade` seconds)
- `t()` returns `f31602h` (`gapless`)

### 3.2 Persistence (`y9.s5`)

Write block (`s5` ~line 95–100):
```text
"crossfade"              <- f31600g            (int)
"autoMix"                <- f31604i            (boolean)
"automixSameAlbum"       <- f31606j            (boolean)
"automixStyle"           <- f31608k            (string)
```
Other adjacent keys in the same writer: `"gapless"`, `"normalize"`, `"autoSkipStalled"`, etc. `crossfadeMode` is not in this JSON writer; it is read/written through the preferences key `"crossfadeMode"` (`y9.c.f31241e0`, consumed by `y9.l2`).

Read block (fallback source ~line 1409 onward):
- `"automixStyle"`: if value differs from current and is not in `{"automatic", "apple", "legacy"}`, it is **ignored** (validation list).
- `"automixSameAlbum"`: boolean applied if changed.
- `"autoMix"`: boolean applied via `j5` mutator.
- `"crossfade"`: float/int seconds applied if changed.

Because persistence is strict on style tokens, keep the canonical lowercase strings if importing/exporting Octave settings into BitChord. Defaults from `j5`'s no-arg constructor: `automixStyle = "automatic"`, `crossfadeMode = ""` (empty, so `c1.a` derives from the crossfade seconds), `crossfade = 0`, `autoMix = false`, `automixSameAlbum = false`.

### 3.3 Mode resolution precedence

Given `autoMix` and crossfade settings, playback code resolves the effective transition mode (`l9`):

1. If `autoMix == true` → **`AUTOMIX`**.
2. Else parse `c1.a(f31610l, f31600g)`:
   - recognized string `"off"` → `OFF`
   - `"manual"` → `MANUAL`
   - `"automatic"` → `AUTOMATIC`
   - unknown/null → `f31600g > 0 ? MANUAL : OFF`
3. If parsed mode is `OFF` → **`OFF`**, else → **`CROSSFADE`**.

The settings UI uses the same rule when deciding which selector index (`0=Off, 1=Crossfade, 2=AutoMix`) and which length UI to show:
- `autoMix == true` → index 2
- else `crossfade > 0` (or the passed 1-second fallback flag) → index 1
- else → index 0

### 3.4 Mixing style parsing (`x9.u0.a`)

```text
if str != null: lower = str.toLowerCase(Locale.ROOT)
if lower == "apple" -> v0.APPLE
if lower == "legacy" -> v0.LEGACY
else -> v0.AUTOMATIC
```
Selector mapping (`u9.t00`, `s00`):
- `AUTOMATIC` → index 0, label **"Automatic"**
- `APPLE` → index 1, label **"Apple"**
- `LEGACY` → index 2, label **"Octave"**

Strings displayed for each style:
- **Automatic**: `"Uses Apple's planner whenever Apple's analysis exists for the song, and Octave's otherwise."`
- **Apple**: `"Apple Music's planner — eight-bar beat-matched blends that run out through the song's own ending, from Apple's authored analysis."`
- **Octave**: `"Octave's original DJ blend — shorter four-bar phrases, section-aware exits and the bass swap."`

---

## 4. UI and user-facing behavior

### 4.1 Settings rows (`u9.t00`)

The **Audio** settings section contains song-transition controls:

1. **Mode row** — title `"Song Transitions"` with option list `["Off", "Crossfade", "AutoMix"]`. The selector index is `2` when `autoMix` is on, else `1` when `crossfade > 0` (or the fallback flag is set), else `0`.
   - Description when **Off**: `"No crossfade between songs (gapless still removes silence)."`
   - Description when **Crossfade**: `"Equal-power blend — the current song fades out as the next fades in over <n>s."` (formatted with `f31600g`)
   - Description when **AutoMix**: `"DJ-style transitions — longer beat-length blends with a bass swap, matched loudness and trimmed silence."`
2. **Crossfade Length row** (only shown when the mode is Crossfade, index 1):
   - Options: `["Automatic", "Manual"]`; index 0 when `c1.a(crossfadeMode, crossfade) == AUTOMATIC`, else 1.
   - Automatic description: `"Set automatically from what's playing — four bars of the outgoing song."`
   - Manual description: `"The same crossfade length for all songs."`
   - When Manual, a slider appears labelled `"Length"` with range **1..12 seconds** (value `crossfade` clamped to at least 1, display `"<n> s"`, slider `1f..12f`).
3. **Mixing Style row** (only shown when the mode index is AutoMix, 2):
   - Options: `["Automatic", "Apple", "Octave"]`
   - Descriptions above (§3.4).
4. **Mix Within the Same Album** switch:
   - Title: `"Mix Within the Same Album"`
   - Description: `"Off (default) preserves the artist's intended segue between adjacent album tracks — a plain gapless seam instead of a DJ blend. Turn on to mix everywhere."`
5. Adjacent unrelated rows in the same section: Sound Check, EQ, Logarithmic Volume; not part of AutoMix.

### 4.2 Song Transitions QuietSheet (`t9.ad`, case 0)

- Sheet title: `"Song Transitions"`
- Header image/animation from current `n9.p9` (`x9.wb.a(p9.a(), …)`), when an availability issue exists.
- Iterates all `x9.l9` values in enum order (`OFF`, `CROSSFADE`, `AUTOMIX`) and renders a selectable row:
  - `OFF` → label `"Off"`
  - `CROSSFADE` → label `"Crossfade"`
  - `AUTOMIX` → label `"AutoMix"`
- The selected row is the active `x9.mode` in `n9` state (`n9.f29262a`). Selecting a row triggers a callback (`p9.e1`) that updates the underlying settings: Off disables both AutoMix and crossfade, Crossfade disables AutoMix and sets a crossfade length, AutoMix enables the AutoMix switch.

`t9.v7` renders the now-playing mix indicator:
- `"AutoMixing"` while an AutoMix transition is active
- `"Crossfading"` while a crossfade is active
- the label sits inside a clickable progress indicator (`np-mix`).

### 4.3 Availability gating (`x9.v6`, `x9.p9`)

`v6` reads a `v4` snapshot (mode, phase, crossfade label) and `u6` mapping of `q2` (`NONE`, `MIXING`, `CROSSFADING`) to phase `m9`:
- `q2.NONE` → `m9.IDLE`
- `q2.MIXING` → `m9.MIXING`
- `q2.CROSSFADING` → `m9.CROSSFADING`

Unavailability is determined in this priority order:
1. Sing active ⇒ `p9.SING` (token `"sing"`)
2. Listening party active ⇒ `p9.PARTY` (token `"party"`)
3. Livestream active ⇒ `p9.LIVE` (token `"live"`)
4. Output sample rate > 48000 ⇒ `p9.HI_RES` (token `"hires"`)

`p9.a()` message:
- LIVESTREAM: `"Song transitions aren’t available for livestreamed audio."`
- else: `"Song transitions aren’t currently available. To use song transitions, <action>."` where action is:
  - SING: `"turn off Sing"`
  - PARTY: `"leave your listening party"`
  - HI_RES: `"change audio quality from Hi-Res Lossless"`

Rendered status/context labels in `v6`:
- If unavailable and mode != OFF: context label is one of:
  - `"Unavailable while Sing is on"`
  - `"Unavailable in a listening party"`
  - `"Unavailable at Hi-Res Lossless"`
  - `"Unavailable for livestreams"`
- Else:
  - `CROSSFADE`: `"Crossfade · " + crossfadeLabel`
  - `AUTOMIX`: `"AutoMix"` or `"AutoMix · from " + label` (if label non-blank)
  - `OFF`: `""` (empty)
- If unavailable (`p9 != null`), the title depends on the active mode: `OFF` → `"Song Transitions Unavailable"`, `CROSSFADE` → `"Crossfade Unavailable"`, `AUTOMIX` → `"AutoMix Unavailable"`. When available, title is null.

`n9` state object fields (`TransitionUi`):
- `f29262a` `mode`: active `l9`
- `f29263b` `phase`: `m9`
- `f29264c` `unavailable`: `p9` or null
- `f29265d` `context`: strip label (`"AutoMix"`, `"AutoMix · from …"`, `"Crossfade · …"`, unavailable label, or empty)
- `f29266e` `title`: unavailable title or null
- `f29267f` `message`: `p9.a()` text or null

### 4.4 Playback-side guard (`w6.m`)

Before planning, `w6.m`:
- exits if the active player is not playing, the deck is already mixing, or the queue has no next entry
- gets `p9 availability = E0()`
- resolves effective mode from settings
- if unavailable and mode != OFF, logs once per track:
  `"TRANSITIONS UNAVAILABLE <token> track=<id> — gapless seam, no blend (seam=<seconds>s)"`
  and continues with the gapless hint (`0.4 s` when gapless is on, else `0`), which yields a `SEAM` plan or no plan rather than a blend
- skips if `baseFadeSeconds <= 0`
- sets `selfLoop = (repeat mode == ONE)`
- skips when `sameAlbum && !automixSameAlbum` (compares `outgoing.album.id` / `incoming.album.id`, both non-null and equal)
- `incomingReady = w6.F()` (deck readiness)
- collect outgoing/incoming analyses and deck state, then call `k9.f`.

Important: `w6.s(...)` computes both `baseSeconds` and `bassSwap` from settings + route wireless state + outgoing analysis:

| Condition | `baseSeconds` (float) | `bassSwap` (boolean) |
|---|---|---|
| Unavailable (`E0() != null`) | `gapless ? 0.4 : 0.0` | `false` |
| AutoMix, wired (`wireless == false`) | `crossfade > 0 ? clamp(crossfade, 6, 12) : 8.0` | `true` |
| AutoMix, wireless | `crossfade > 0 ? min(crossfade, 4) : 4.0` | `false` |
| Crossfade mode OFF | `gapless ? 0.4 : 0.0` | `false` |
| Crossfade MANUAL | `clamp(crossfade, 1, 12)`; if wireless, `min(4, value)` | `false` |
| Crossfade AUTOMATIC | use outgoing `barLength` when `> 0.2`; else `240 / bpm` when BPM `> 0`; else default fade `6.0`. Otherwise `fade = clamp(4 * secondsPerBar, 1.0, 12.0)`. If wireless, `min(4, fade)` | `false` |

This means on wireless routes, AutoMix shortens blends to ≤4 s and disables the bass swap; the planner also receives `bassSwap=false` (see below). "Wireless" is determined by the routed audio-device types in `x9.n7.a()` (`x9.t0.f29457e = {7, 8, 23, 25, 26, 27, 30}`); `x9.o2` stores the result in the volatile `f29280e` flag and logs `ROUTE wireless=...` when it changes.

---

## 5. Data contracts

### 5.1 `x9.e9.Inputs` (planner input)

| Field | Type | Meaning |
|---|---|---|
| `a` | `x8` | outgoing track analysis |
| `b` | `x8` | incoming track analysis |
| `c` | `Double` | outgoing BPM feature (nullable fallback) |
| `d` | `Double` | incoming BPM feature |
| `e` | `double` | outgoing playback position in seconds |
| `f` | `double` | outgoing duration in seconds |
| `g` | `double` | base fade seconds hint from `w6.s`; also decides `SEAM` vs `CROSSFADE` when `h` is false (`> 0.5` → `CROSSFADE`) |
| `h` | `boolean` | bassSwap (true for wired AutoMix); doubles as the planner's advanced-path switch: true enables tempo/strategy planning and forces `kind = AUTOMIX` |
| `i` | `boolean` | selfLoop (`repeatMode == ONE`) |
| `j` | `boolean` | incomingReady |
| `k` | `float` | active output level (`t3.w().T`); below `0.018` the planner treats the output as quiet and, when no outgoing analysis exists, subtracts 3 s of runway |
| `l` | `v0` | configured planner style (`AUTOMATIC`/`APPLE`/`LEGACY`) |
| `m` | `boolean` | outgoing passthrough |
| `n` | `boolean` | incoming passthrough |
| `o` | `Double` | seek target seconds; only used by the late/seek guards when `h` (bassSwap) is true, and only when it matches the outgoing track ID |
| `p` | `String` | outgoing track ID |
| `q` | `String` | incoming track ID |
| `r` | `boolean` | preview flag |

`toString()` also documents constants not stored in fields: `canFilter=true`, `userSkip=false`, `allowRack=true`, `supportsSmart=true`.

### 5.2 `x9.f.Args` (planner → strategy selector)

| Field | Type | Meaning |
|---|---|---|
| `a` | `boolean` | `beatLocked` (beat match available/locked) |
| `b` | `boolean` | `keysClash` |
| `c` | `boolean` | `canFilter` |
| `d` | `boolean` | `canRack` |
| `e` | `int` | `barsAvailable` |
| `f` | `boolean` | `deadAir` |
| `g` | `boolean` | `haveAnalysis` |
| `h` | `double` | `secondsAvailable` (runway ≈ time before end) |
| `i` | `List` | outgoing genre IDs |
| `j` | `List` | incoming genre IDs |
| `k` | `Double` | tempo ratio (nullable) |
| `l` | `String` | outgoing track ID |
| `m` | `String` | incoming track ID |
| `n` | `boolean` | `quietHeadSmart` |
| `o` | `Double` | outgoing danceability |
| `p` | `Double` | incoming danceability |
| `q` | `Double` | outgoing acousticness |
| `r` | `Double` | incoming acousticness |

Also note `f.toString()` shows `isAutoMix=true`, `userSkip=false`, `supportsSmart=true` as constants of this path.

### 5.3 `x9.g9.Plan` (planner output)

| Field | Type | Meaning |
|---|---|---|
| `a` | `float` | `fadeSeconds` |
| `b` | `boolean` | `bassSwap` |
| `c` | `Float` | `beatmatchRatio` |
| `d` | `long` | `startOffsetMs` |
| `e` | `boolean` | `filterOut` |
| `f` | `d9` | `pll` (PLL tuning params) |
| `g` | `f9` | `kind` (`SEAM`, `CROSSFADE`, `AUTOMIX`) |
| `h` | `v0` | `plannerStyle` (non-null `APPLE`/`LEGACY`; never `AUTOMATIC`) |
| `i` | `boolean` | `usedSectionCue` |
| `j` | `c0` | `appleStyle` (render style/effect preset; nullable, e.g. for many non-Apple plans) |
| `k` | `double` | `outBarSeconds` |
| `l` | `double` | `outBpm` |
| `m` | `double` | `inBpm` |
| `n` | `i9` | `seamLaw` (`BEAT_MATCHED`, `AUTHORED`, `JOIN`, `SMART`, `UNLOCKED`, `PASSTHROUGH`) |
| `o` | `c9` | `entryLaw` (`MIX_IN`, `SMART_EARLY`, `JOIN`, `SALIENT`, `PHRASE_HEAD`) |
| `p` | `boolean` | `passthroughBlend` |
| `q` | `h` | `decision` (strategy/render choice; null on the simplified non-bass-swap path) |
| `r` | `double` | `fireAtSec` |

### 5.4 `x9.h.Decision`

| Field | Type | Meaning |
|---|---|---|
| `a` | `c0` | rendered style/effect preset actually to execute |
| `b` | `int` | selected candidate/style ID (original, before render substitutions) |
| `c` | `String` | winning strategy/algorithm tag |
| `d` | `boolean` | `mixes` — true if selected style ID != 0 (Gapless) |
| `e` | `String` | `why` (reason; for a normal win the same tag as `c`, otherwise a refusal/fallback message) |
| `f` | `String` | `substitute` diagnostic (`render-substitute X → Y`, `no-filters …`, `short-runway …`, etc.) |
| `g` | `i` | genre gate result (`PASS`, `FAIL`, `UNKNOWN`) |

### 5.5 `x9.t2.FadeOpts` (plan → engine)

| Field | Type | Meaning |
|---|---|---|
| `a` | `boolean` | `bassSwap` |
| `b` | `Float` | `beatmatchRatio` |
| `c` | `long` | `startOffsetMs` |
| `d` | `boolean` | `filterOut` |
| `e` | `u2` | `pll` params |
| `f` | `x0` | `curves` |
| `g` | `u` | `applePlan` (optional Apple-style preset wrapper; `new u(style, fadeSeconds)`, nullable) |
| `h` | `double` | `outBarSeconds` |
| `i` | `double` | `outBpm` |
| `j` | `double` | `inBpm` |
| `k` | `boolean` | `isMix` (`kind == AUTOMIX`) |
| `l` | `boolean` | `isCrossfade` (`kind == CROSSFADE`) |

### 5.6 Track analysis fields used by planning (`x9.x8`)

`x8` is `TrackAnalysis` with fields including:
- `f29758a` `bpm`
- `f29759b` `beatPhase`
- `f29760c` `beatConfidence`
- `f29761d` `keyRoot`, `f29762e` `isMinor`, `f29763f` `camelot`
- `f29764g` `leadIn`, `f29765h` `audibleEnd`, `f29766i` `energy`
- `f29767j` `downbeatPhase`, `f29768k` `barLength`, `f29769l` `phraseBars`, `f29770m` `phrasePhase`, `f29771n` `mixInPoint`
- `f29772o` `sections`, `f29773p` `salientPoint`, `f29774q` `src` (e.g. `"apple"`)
- `f29775r` `fadeToBlack`, `f29776s` `bars`, `f29777t` `phrases`, `f29778u` `phraseScores`
- `f29779v` `deadAirStart`, `f29780w` `loudOnset`, `f29781x` `leadInPeakDb`
- `f29782y` `genreIds`, `f29783z` `danceability`, `A` `acousticness`

Times are seconds unless noted; `barLength`/BPM features drive phase alignment and stretch calculations.

---

## 6. Planner (`x9.k9`)

`k9.f(e9 inputs)` returns `g9?` (null when the planner refuses or cannot fit a transition). Decompiled Java `source/x9/k9.java` gets the shape right, but the exact branch direction for several gates was verified in `apktool/smali/x9/k9.smali`.

### 6.1 Helpers

- **`a(List sections, double position, double fallback)`** — section-energy lookup. Scans `x9.a` intervals `[f28418a start, next start)` and returns `f28419b` energy for the containing interval. If no interval contains the position, returns the first section's energy when the list is non-empty, else `fallback`.
- **`b(x8 analysis, double limit, double fallback)`** — bounded analysis metric based on `analysis.fadeToBlack` (`f29775r`): returns `fallback` when analysis is null or the value is null/non-finite/`<= 0`; otherwise returns `min(fadeToBlack, limit)` when `limit` is non-null, finite and `> 0`, else `fadeToBlack`.
- **`c(x8 analysis, double position)`** — bar-grid quantization: requires `barLength` (`f29768k`) `> 0.2`, a non-null `downbeatPhase` (`f29767j`) and a finite `position`; computes `floor((position + 1e-6 - downbeat) / barLength)`; returns null when that is negative, else `bars * barLength + downbeat`. Returns nullable `Double`.
- **`d(double fallback, Double bpmFeature)`** — tempo loop length: when `bpmFeature` is non-null and `> 0`, returns `clamp(960 / bpmFeature, 6, 12)` seconds; otherwise returns `fallback`.
- **`e(List outSections, double outPos, List inSections, double inPos, double outAnchor, double inAnchor, double outSection, double inSection)`** — energy/position scoring helper:
  - `0.6 * (1 - abs(outEnergy - inEnergy))`
  - `- 0.25 * min(1, abs(outPos - outAnchor) / 15)`
  - `- 0.15 * min(1, abs(inPos - inAnchor) / 15)`
  Used to rank candidate seam/entry positions against outgoing/incoming structure.

### 6.2 Constants

| Constant | Value | Meaning |
|---|---|---|
| `f29109a` | `(1.16, 0.8620689655172414)` | Normal tempo-ratio accept window `[1/1.16, 1.16]` (ratio bounds pair) |
| `f29110b` | `(1.21, 0.8264462809917356)` | Wider tempo window used when min beat confidence > `0.35` |
| Beat confidence threshold | `0.35` | selects `f29110b` when the smaller of the outgoing/incoming beat confidences exceeds this |
| Min runway (strategy refusal) | `1.341` s | Apple's shortest join; below this `k.a` refuses |
| Default Apple bar count | `8` bars | multiplies authored `barLength` in the Apple-style window (clamped to `[4, 18]` s) |
| Phrase length default | `8` bars | used when analysis `phraseBars` (`f29769l`) is null; LEGACY additionally snaps to phrase boundaries |
| Quantization step | `0.2` s (with `1e-6` epsilon) | bar/section snap/gate checks |
| Various threshold probes | `0.05`, `0.08`, `0.4`, `0.75`, `3.0`, `6.0`, `9.0`, `15.0`, `18.0`, `20.0` | runway/energy/position guards (see below) |
| Fade cap | `min(20.0, 0.25 * durationSec)` | prevents a blend longer than a quarter of the track and 20 s |
| Section matching window | `15.0` s | normalizes section/position distances in `k9.e` |
| Seek guard | `seekTarget + 10.5 - 1e-6` | compared with the planned fire time; see step 4 of §6.3 |
| Active-level cutoff | `0.018` | when no outgoing analysis and the active output level is below this, the planner subtracts 3 s from usable runway |

### 6.3 Planner flow (smali-verified)

1. **Basic validation**
   - Reject (return null) when `durationSec` is non-finite (`abs(duration) > Double.MAX_VALUE`) or not `> 0`.
   - Compute `remaining = durationSec - positionSec`. Reject unless `abs(remaining) <= Double.MAX_VALUE` (that is, `remaining` is finite) and `remaining > 0.08`. There is no requirement to be near the end of the track at this stage.
   - Compute `fadeLimit = min(20.0, duration * 0.25)`.

2. **Style selection (`plannerStyle`)**
   - If `inputs.h` (`bassSwap`) is false → uses `v0.LEGACY` and takes the simplified plan path (no tempo/strategy planning; see step 6).
   - If true: take `inputs.l` style:
     - if `AUTOMATIC`: resolve to `APPLE` when outgoing analysis `src == "apple"`, else `LEGACY`.
     - `APPLE`/`LEGACY` unchanged.
   - Note: despite the `v0` enum having three values, `Plan.plannerStyle` ends up `APPLE` or `LEGACY`; `AUTOMATIC` is resolved during planning.

3. **Tempo/feature extraction**
   - Extract outgoing/incoming BPM features from inputs `c/d` falling back to analysis BPM (`f29758a`), parse string metadata via `t0.r` when needed.
   - Determine beat ambiguity and tempo compatibility.
   - Acceptable ratio bounds: use wide `f29110b` if the smaller of the outgoing/incoming beat confidences is `> 0.35`, else narrow `f29109a`. When a ratio is valid, halve it while it exceeds `1.4142` and double it while it is below `0.7071`, then accept it only inside the selected `[lower, upper]` bounds; otherwise `beatmatchRatio` is null.
   - Compute the outgoing/incoming bar window: for Apple style, when authored `barLength` (`f29768k`) is non-null and `> 0`, use `8 * barLength` clamped to `[4, 18]` seconds; otherwise use the tempo loop length `960 / bpm` clamped to `[6, 12]` seconds.
   - Compute key compatibility (Camelot code) and detect `keysClash`; key distance and major/minor match feed weights (`1.0`, `0.85`, `0.8`, `0.55`, `0.45`, `0.3`) when evaluating candidates.

4. **Runway / beat-lock / seam selection**
   - Determine available seconds until outgoing end (`secondsAvailable`) accounting for dead-air/fade-to-black/loud onset features.
   - For Apple style, the bar window is `8 * barLength` (when authored and `> 0`, clamped `[4,18]` s) else the tempo loop `960 / bpm` (clamped `[6,12]` s). For LEGACY, use phrase logic with `phraseBars` (default `8`) and `phrasePhase`, and section cues for exit selection.
   - Compute seam point `fireAtSec` (quantized to bar/section grid, 0.2 s resolution/epsilon) and entry point (incoming bar/phrase head).
   - Select entry law (`c9`): `MIX_IN`, `SMART_EARLY`, `JOIN`, `SALIENT`, `PHRASE_HEAD` based on analysis points/phrase alignment.
   - Select seam law (`i9`): `BEAT_MATCHED`, `AUTHORED`, `JOIN`, `SMART`, `UNLOCKED`, `PASSTHROUGH` based on analysis, Apple authored cues, passthrough, etc.
   - Enforce late/unsalvageable guards when `bassSwap` is true and a seek target (`inputs.o`) is set and finite:
     - If `durationSec - seekTargetSec < 10.0` → `TOO_LATE_IN_SONG` sentinel.
     - Else if `seekTargetSec < fireAtSec` and `fireAtSec < seekTargetSec + 10.5 - 1e-6` → `PLANNER_FAILED_TO_PRODUCE_TRANSITION` sentinel.
     - Both result in a `null` return (seam fallback upstream).

5. **Feature args + strategy call**
   - Build `x9.f.Args` with:
     - `beatLocked` from the tempo/beat analysis (`args.a`)
     - `keysClash` (`args.b`)
     - `canFilter` (`args.c`)
     - `canRack` (`args.d`; the `d0.f28701c` substitution map applies when this is false)
     - `barsAvailable` (`args.e`)
     - `deadAir` (`args.f`)
     - `haveAnalysis` (`args.g`)
     - `secondsAvailable` / runway (`args.h`)
     - outgoing/incoming genre IDs (`args.i`/`args.j`), ratio (`args.k`), track IDs (`args.l`/`args.m`), `quietHeadSmart` (`args.n`)
     - out/in danceability (`args.o`/`args.p`) and acousticness (`args.q`/`args.r`)
   - Call `x9.k.a(args)` → `Decision`.

6. **Final plan construction**
   - When `bassSwap` is true, the advanced path runs `k.a` and computes the final blend from the decision, style, bar length, runway and tempo. When `bassSwap` is false, a simplified path skips the strategy call: it uses the base fade, no beatmatch ratio, no offset, no PLL, no apple style and an empty decision.
   - The final fade is floored at `0.4` s and bounded by the computed runway/fade limits; a non-preview plan with too little remaining window can be forced to `0`, and a final guard rejects the plan if the remaining window after the blend position is not finite or is `<= 0.08` s.
   - `kind`:
     - `AUTOMIX` when `inputs.h` (`bassSwap`) is true;
     - otherwise `CROSSFADE` when `inputs.g` (`baseSeconds`) `> 0.5`, else `SEAM`.
   - `startOffsetMs` is `(long)(1000 * offsetSeconds)` when `bassSwap` is true, clamped to `>= 0`, and `0` on the simplified path. `filterOut` is false on the simplified path and a planner-computed boolean on the advanced path.
   - Constructs and returns `g9(...)` with fade, bass swap (copied from `inputs.h`), ratio, offset, filter, PLL, kind, planner style, cue flag, apple style, bar seconds, out/in BPM, seam law, entry law, passthrough blend, decision and `fireAtSec` (the final firing time). `pll` and `appleStyle` may be null.

7. **Null/refusal semantics**
   - `k9.f` returns `null` for invalid duration, non-finite/too-short remaining time, late-in-song, failure to fit the planned window, or other unmatched conditions. `x9.e` enum (`TOO_LATE_IN_SONG`, `PLANNER_FAILED_TO_PRODUCE_TRANSITION`) marks those internal failure branches (they are not returned to callers).
   - Callers (`w6.m`) treat null as “no usable plan” and fall back to gapless/queue-end handling.

### 6.4 `k9.f` diagnostics

`w6.m` logs a single structured line to tag `"OctaveMix"` after planning (source ~2592, smali-derived fields):
```text
arm=<bool> outBpm=<bpm>@<conf>/bar=<barSeconds> inBpm=<bpm>@<conf>/bar=<barSeconds>
catalogBpm=<out>/<in> fade=<sec> swap=<bool> ratio=<ratio> skip=<ms> filter=<bool>
pll=<bool> apple=<bool> bars=<n> selected=<candidateId> strategy=<tag> gate=<PASS|FAIL|UNKNOWN>
substitute=<str> style=<v0> kind=<f9> cue=<bool> seam=<i9> entry=<c9> pass=<bool>
deadAir=<double> ftb=<double> loudOnset=<double> seek=<double> sink=...
```
Other `"OctaveMix"` lines in this area: `"ATMOS FILL"`, `"ATMOS route"`, `"STALL"`, `"ERROR"`, `"RATE episode"`, `"INTENT"`, `"REPEAT-ONE hand-off"`, `"TRANSITIONS UNAVAILABLE ..."`, `"ROUTE wireless=..."`, and `"PRECUE ask ... fireAt=%.2f lead=%.2fs seam=... entryLaw=..."`. The blend runner adds `"BLEND"`, `"BLEND from the top"`, `"BLEND re-stage"`, `"HOLD"`, `"HOLD end"`, `"RATE"`, `"CACHE"`, `"CHAIN"`, `"FOCUS"`, `"STAGE"`, `"ENGINE"` and `"TIMEOUT -> plain crossfade"`.

---

## 7. Strategy selector (`x9.k.a`) — smali-authoritative

`k.a(f args)` returns an `x9.h.Decision`. It never returns null; failures downgrade to fallback styles.

### 7.1 Genre gate (`x9.i`)

```text
if outGenres == null || outGenres.isEmpty() || inGenres == null || inGenres.isEmpty():
    gate = UNKNOWN
else if c(outGenres) && c(inGenres):
    gate = PASS
else:
    gate = FAIL
```

`k.c(list)` (callers pass non-null lists):
```text
for id in list:
    if allowedGenres (f29063b) contains id:
        if any id in list is in deniedGenres (f29064c): return false
        return true
return false
```
(`f29062a` is the full catalog of allowed genre IDs; `f29063b` = allowed set, `f29064c` = denied set. The exact genre ID catalogs are the two long lists in `x9/k.java` static initializer, cross-check `k.smali`.)

### 7.2 Early exits before catalog

1. **Too little runway**
   - if `args.h` (`secondsAvailable` / runway) `< 1.341`:
   - return `Decision(style = e0.d "Gapless", selected = 0, strategy = "refused", mixes = false, why = String.format("timingAccuracy (%.2fs runway, Apple's shortest join was 1.341s)", runway), substitute = null, gate = UNKNOWN)`.
   - Uses `k.b(style, 0, "refused", why)` helper.
2. **No analysis**
   - if `!args.g` (`haveAnalysis`):
   - return `Decision(style = e0.e "constant-power cross-fade", selected = 1, strategy = "fallbackCrossFade", mixes = true, why = "fallbackCrossFade", substitute = null, gate = UNKNOWN)`.

### 7.3 Strategy catalog (`f29065d`)

`x9.j` fields (`Strategy`): `id` (int), `algorithm` (short tag used in logs), `logName` (display/log name), `beatMatched`, `genreGate`, `allowedAny`, `deniedAny`, `candidates`, `extraGates`.

| id | algorithm (tag) | log name | beatMatched | genreGate | allowedAny | deniedAny | candidates (id, weight, minStretch?, minBars?) | extra gates |
|---|---|---|---|---|---|---|---|---|
| 0 | `beatMatchedDance` | `Beat-Matched Dance` | true | true | `[17]` | null | `(17,1)`, `(19,1)` | danceability/acousticness checks (plus tempo/time-signature/placement metadata) |
| 1 | `beatMatchedHipHop` | `Beat-Matched Hip-Hop` | true | true | `[15,18]` | null | `(15,1)`, `(18,1)` | tempo/time-signature metadata |
| 2 | `beatMatchedPop` | `Beat-Matched Pop` | true | true | `[14]` | null | `(16,1)`, `(20,1)` | tempo/time-signature metadata |
| 3 | `beatMatchedFilteredCrossFade` | `Beat-Matched Filtered Cross-Fade` | true | true | full catalog `f29062a` | null | `(8,1)`, `(9,0)`, `(12,2,minStretch=0.18,minBars=16)` | tempo/time-signature + tonalities metadata |
| 4 | `smartCrossFade` | `Smart Cross-Fade` | false | false | null | null | `(3,0)`, `(33,0)`, `(4,0)`, `(44,1)` | placement/loudness metadata |
| 5 | `deadAirRemoval` | `Dead-Air Removal` | false | false | null | `[5]` | `(0,1)` | loudness-region metadata |
| 6 | `softSkip` | `Soft Skip` | false | false | null | null | `(5,1)` | user-skip metadata |
| 7 | `fallbackCrossFade` | `Fallback Cross-Fade` | false | false | null | null | `(1,1)` | none |

The `extraGates` field is metadata: `k.a` only interprets entries whose text starts with `"Not applicable. Danceability"` or `"Not applicable. Acousticness"` (see §7.4). Only strategy 0's list contains those prefixes:

(Smali constants for IDs/weights/extra gates are in `k.smali` around lines 994–1360; candidate IDs are style IDs from `e0`/`d0`.)

### 7.4 Per-strategy gates

For each strategy `j` in catalog order:

1. **Beat-matched gate**
   - If `j.beatMatched` is true and `args.a` (`beatLocked`) is false → reject.
2. **Genre gate**
   - If `j.genreGate` is true and gate == `FAIL` → reject.
3. **Allowed genres** (`j.allowedAny != null`):
   - If gate == `UNKNOWN`: strategy passes only if `allowedAny.size() == f29062a.size()` (only strategy 3, full catalog).
   - Else (gate known): both outgoing and incoming genre lists must be non-null, non-empty, and each must contain at least one ID from `allowedAny`.
4. **Denied genres** (`j.deniedAny != null`):
   - When gate is known: reject if either track's genre list contains a denied ID.
   - (Only strategy 5 uses `[5]`.)
5. **Beat-matched extra-gate scan** (runs only when `j.beatMatched == true` and `beatLocked` passed):
   - Iterates `j.extraGates`. Only two prefixes are interpreted:
     - `"Not applicable. Danceability…"`: for each of `args.o` (out) / `args.p` (in) danceability that is non-null and finite, reject if the value is **< 0.3**. Null or non-finite values pass.
     - `"Not applicable. Acousticness…"`: for each of `args.q` (out) / `args.r` (in) acousticness that is non-null and finite, reject if the value is **>= 0.85**. Null or non-finite values pass.
   - Other gate strings in the catalog (`"Not applicable. Time signatures not compatible."`, `"Not applicable. Tempos not compatible."`, `"Placement early-to-early"`, `"tempo/time-signature compatibility"`, `"Tonalities compatible unless melodicness insignificant"`, loudness-region and user-skip metadata) are not evaluated by `k.a`; they are descriptive metadata. Only strategy 0 carries the danceability/acousticness prefixes.
6. **Algorithm-specific post-gates** (from smali, keyed by strategy tag):
   - `smartCrossFade`: reject if `deadAir == true && !quietHeadSmart`; otherwise continue.
   - `deadAirRemoval`: continue only when `deadAir == true`; reject otherwise.
   - `softSkip`: always rejected in this planner path (there is no user-initiated-skip branch here; `Args` hard-codes `userSkip=false`).
   - Any other tag continues to candidate selection.

### 7.5 Candidate selection

For a passing strategy with candidates list:

1. Compute `slack` from ratio:
   - if `ratio` is non-null and `> 0`: `max(ratio, 1/ratio) - 1`.
2. Filter candidates:
   - weight must be `> 0`;
   - if `candidate.minStretch != null`: require `slack >= minStretch - 1e-9` (equivalently stretch within allowed slack);
   - if `candidate.minBars != null`: require `barsAvailable >= minBars`.
3. If filter empties the list, **use the first candidate** (fallback).
4. Otherwise select the candidate with **highest weight**.
5. Tie-break among equal highest weights:
   - If only one, take it.
   - Else compute djb2-style hash of `outId + ":" + inId`:
     - start `h = 5381` (`0x1505`)
     - for each UTF-8 byte `b`: `h = ((h << 5) + h + (b & 0xff)) & 0xffffffff`
   - pick `tiedList.get(h % tiedList.size())`.

Selected candidate ID becomes `Decision.b` (the selected style ID) before render substitutions. The winning strategy's `algorithm` tag becomes `Decision.c`, and for a normal win `Decision.e` (`why`) is the same tag.

### 7.6 Render lookup & substitutions

1. Special hard substitution: if selected candidate ID `== 3`, set render ID to `4` and record `render-substitute 3 → 4`.
2. If `canRack == false` (`args.d == false`), apply the compatibility map `d0.f28701c`:
   ```text
   15 -> 8
   16 -> 8
   18 -> 8
   20 -> 8
   17 -> 9
   19 -> 9
   33 -> 4
   44 -> 4
   ```
   Smali confirmation: the map lookup happens in the `if-nez v4, :cond_31` path where `v4 = args.d`; i.e. it is applied when `canRack` is **false**. (`source/x9/k.java` fallback logic has this branch direction reversed/mangled — do not copy it literally.) The map is only consulted when the selected candidate ID is not 3; if it contains the ID, the render ID becomes the mapped value and the substitution string is `"render-substitute <selected> → <mapped>"`. If the ID is absent (or `canRack` is true), the render ID stays the selected ID.
3. Look up the render ID in `d0.f28702d` (LinkedHashMap of all `c0` presets). If missing:
   - if `beatMatched`: fallback style `e0.h` (ID 8, `"BM - Filter high to low"`);
   - else: fallback style `e0.e` (ID 1, `"constant-power cross-fade"`);
   - substitute string `"render-substitute <selected> → <fallback id> (unknown id)"`, and the render ID becomes the fallback ID.
4. Post-render guard, only when `beatMatched == true`:
   - If `!canFilter` and the rendered style uses filters (`c0.b()` — checks outgoing/incoming automation for `LP_CUTOFF`/`HP_CUTOFF`, or rack automation for `FILTER_A_ON`/`FILTER_B_ON`):
     - substitute the style with `e0.f` (ID 7, `"Beat-matched long fade-out dynamic fade-in"`);
     - substitute string `"no-filters <previous render id> → 7"`;
     - skip the short-runway check below.
   - Else if the rendered style's `bars` field (`c0.c`) is non-null, `>= 8`, and `barsAvailable < 8`:
     - substitute the style with `e0.g` (ID 5, `"BM - Short filter high to low"`);
     - substitute string `"short-runway <previous render id> → 5"`.
   - `e0` field IDs, verified from `apktool/smali/x9/e0.smali`: `e0.d` = 0 (`"Gapless"`), `e0.e` = 1 (`"constant-power cross-fade"`), `e0.f` = 7 (`"Beat-matched long fade-out dynamic fade-in"`), `e0.g` = 5 (`"BM - Short filter high to low"`), `e0.h` = 8 (`"BM - Filter high to low"`).
5. `Decision.mixes = (selected != 0)`.
6. If no strategy passes all gates:
   - return `Decision(style = e0.e "constant-power cross-fade", selected = 1, strategy = "fallbackCrossFade", mixes = true, why = "fallbackCrossFade", substitute = null, gate = gate)`.

`k.b(style, selected, strategy, why)` helper creates a decision with no substitute and gate `UNKNOWN`, and `mixes = selected != 0` (used by the runway refusal and no-analysis fallback). The final no-strategy fallback preserves the computed genre gate instead of using `k.b`'s `UNKNOWN`.

---

## 8. Style / effect catalog

### 8.1 `e0` base styles (`c0` records)

`c0` fields:
- `f28567a` id (int)
- `f28568b` name (display string)
- `f28569c` bars requirement (`Integer`, nullable; the post-render “short runway” guard triggers only when it is `>= 8` and `barsAvailable < 8`)
- `f28570d` outgoing automation (`List<r>`)
- `f28571e` incoming automation (`List<r>`)
- `f28572f` rack outgoing (`List<w>` FX chains)
- `f28573g` rack incoming (`List<w>`)
- helper `b()` → true if any automation uses `LP_CUTOFF`/`HP_CUTOFF` or rack uses `FILTER_A_ON`/`FILTER_B_ON` (filtered style)

Base styles in `e0` (`f28741i` list order: 0, 1, 2, 4, 6, 7, 5, 8, 9, 14, 12):

| ID | Name | Bars field | Notes |
|---|---|---|---|
| 0 | `"Gapless"` | null | No blend; outgoing gain fades 1→0, incoming stays at 1. Treated as non-mixing (`selected == 0`) |
| 1 | `"constant-power cross-fade"` | null | Equal-power gain curve; default fallback |
| 2 | `"constant-power long fade-out short fade-in"` | null | Long fade-out / short fade-in |
| 4 | `"Ease-in Ring-out"` | null | `smartCrossFade` candidate |
| 5 | `"BM - Short filter high to low"` | `2` | `softSkip` candidate and short-runway substitution; uses TS_RATE + LP/HP automation |
| 6 | `"Beat-matched long fade-out short fade-in - Same Bar num"` | null | |
| 7 | `"Beat-matched long fade-out dynamic fade-in"` | null | `e0.f`; no-filter substitution for beat-matched styles |
| 8 | `"BM - Filter high to low"` | `8` | Default beat-matched fallback (`e0.h`) |
| 9 | `"BM - Filter expansion"` | `8` | |
| 12 | `"BM - Long filter high to low"` | `16` | Requires `barsAvailable >= 16` via `minBars` |
| 14 | `"No vocal clash one"` | `10` | |

### 8.2 `d0` extended styles

`d0` reuses `e0` helpers and adds:

| ID | Name | Bars field | Notes |
|---|---|---|---|
| 15 | `"Hiphop - Delay out"` | `4` | Uses delay FX rack |
| 16 | `"Pop - Delay out"` | `4` | Uses delay FX rack |
| 17 | `"Dance - Repeater"` | `18` | Uses filter/repeater FX |
| 18 | `"Hiphop - Looping"` | `4` | Repeater/gain/tempo automation |
| 19 | `"Dance - Any Key"` | `8` | Heavy FX rack (delay/phaser/reverb etc. per DSL) |
| 20 | `"Pop - Reverb"` | `4` | Reverb FX rack |
| 33 | `"overlap + Reverb"` | null | Inserted into render map; candidate 33 for smartCrossFade |
| 44 | `"Ease-in Ring-out + Reverb"` | null | Inserted; candidate 44 for smartCrossFade |

`d0.f28702d` = render map of all `e0` base styles + `d0` extras.
`d0.f28701c` = compatibility substitution map listed in §7.6.

### 8.3 Effect DSL overview

- **`s` (parameter enum)** — the 7 core automation targets: `OUT_GAIN`, `PLAYER_GAIN`, `TS_RATE`, `LP_CUTOFF`, `HP_CUTOFF`, `LP_RESO`, `HP_RESO`.
- **`x` (FX parameter enum)** — rack/FX parameters such as `SEND_MIXER_GAIN`, `FILTER_A_*`/`FILTER_B_*`, `REPEATER_*`, `REVERB_*`, `DELAY_*`, `GATER_*`, `FLANGER_*`, `PHASER_*`, `BEATS_PER_MINUTE`, `LFO_PHASE_SYNC`; combined in `v`/`w` chains.
- **`m`** — a single automation segment: param `s`, start/end values, optional curve/easing descriptor (`t0`), timing range (`l` start, `l` end).
- **`r`** — automation track group (`List<m>`, start/end curve refs `l`).
- **`l`** — `ATime(relative, offset)`: a relative time factor plus offset used to place automation segments; `e0.f28734b = 0.0`, `f28735c = 1.0`; `d0`'s `f28799a/f28700b` are 0/1 helpers.
- **`t0` curve/easing implementations** — abstract curve function; concrete `n` (ease-in power), `o` (ease-out power), `p` (linear), plus exponential/logarithmic variants; used for gain/filter transitions.
- **`u2`** — PLL / tempo-follow params extracted from `d9` (plan `pll`) into `t2`.
- **`x0`** — combined curve program (`curves`) passed into `t2` (built from DSL lists).
- **`d9`** — planner PLL parameters (`f28729a`..`f28732d`) serialized to `u2`.
- **`u`** — Apple-style wrapper constructed as `new u(style, fadeSeconds)` when Plan has `appleStyle != null`; becomes `t2.g` (`applePlan`).
- **`w` / `v`** — rack automation (`List<v>`, start/end) and FX parameter target (`x`, start/end, curve).

Porting note: the catalog values are data-heavy (hundreds of curve points). The pragmatic port is to serialize the `c0` catalog as data (JSON/Kotlin DSL) and implement a generic automation interpreter compatible with `t2` keys (`OUT_GAIN`, `PLAYER_GAIN`, `TS_RATE`, filter cutoffs, `SEND_MIXER_GAIN`, etc.), rather than hand-transcribing every constructor call.

---

## 9. Playback integration and blend execution

### 9.1 Plan → `FadeOpts` (`x9.t2`)

In `w6.m` after `k9.f(inputs)` returns a non-null plan:
- If `plan.kind == SEAM` → returns/queues gapless seam (no blend).
- Otherwise builds a fresh `t2`:
  - `bassSwap = plan.bassSwap`
  - `beatmatchRatio = plan.beatmatchRatio`
  - `startOffsetMs = plan.startOffsetMs`
  - `filterOut = plan.filterOut`
  - `pll = plan.pll != null ? new u2(plan.pll...) : null`
  - `applePlan = plan.appleStyle != null ? new u(plan.appleStyle, plan.fadeSeconds) : null`
  - `curves = applePlan != null ? applePlan : (plan.kind == CROSSFADE ? z0.f29818f : z0.f29819g)` (the Apple wrapper implements `x0`; otherwise the default crossfade or equal-power curve program is used)
  - `outBarSeconds = plan.outBarSeconds`, `outBpm = plan.outBpm`, `inBpm = plan.inBpm`
  - `isMix = (plan.kind == AUTOMIX)`
  - `isCrossfade = (plan.kind == CROSSFADE)`
- Calls `w6.O(true, fadeSeconds, bassSwap, t2)`.

`w6.m` also has a pre-cue path when a plan exists: it calls `k9.f(e9.a(inputs, 0.0, 1048575))` to read the plan's `fireAtSec`, then `k9.f(e9.a(inputs, fireAt + 0.001, 1048559))` to ask where the incoming track should be staged, logging `PRECUE ask ... fireAt=... lead=...`. `e9.a` marks the derived inputs as `preview = true`. The pre-cue only proceeds when the outgoing queue entry is known, the next track matches, the remaining time is at most 120 s, and at least 1 s has passed since the last attempt; it also requires the computed lead (`fireAt - position`) to be at most 10 s and `fireAt` to be after the current position.

### 9.2 Queue/skip/end behavior in `w6.O(...)`

`O(boolean ..., float fadeSeconds, boolean bassSwap, t2 opts)` is the transition arming entry point. It handles:
- skip / next / repeat-one / queue-end modes:
  - `STOP`
  - `PARK`
  - `EXTEND`
  - `WRAP`
- builds a default/empty `t2` for cases with no planner output (`new t2(4094, 0, false)` style calls in the fallback source; the bitmask constructor fills unset fields with defaults).
- queue end: if no plan, uses a fallback ~45 s window (`fadeSeconds + 45.0` in `w6.m` around L326) and decides whether to park/extend/wrap based on queue state and last-track identity.

Look for exact `O` logic in `source/x9/w6.java` (`O(` / `g9 r41 = k9.f` region around 2450–2960) and validate against smali if porting edge cases.

### 9.3 `t3.r(...)` transition runner

Signature: `t3.r(String cueId, float fadeSeconds, boolean bassSwap, t2 opts)` (`source/x9/t3.java:1928`; reached from `w6.O(...)` → `K(...)` → the `m5` staging coroutine, and from other staging paths; smali call sites include `x9/m5.smali:1153` and `x9/i7.smali:1597`).

Responsibilities (smali/source verified):
1. **Deck staging** — choose active/passive decks (`A`/`B`), prepare incoming player, manage `g3`/engine references.
2. **Swap player** — stage/route player output as needed.
3. **Lead-in / from-top logic** — determine whether transition starts from the top, mid-song, or requires re-stage.
4. **Curve construction** — build gain / PLL tempo curves from `t2` (`beatmatchRatio`, `applePlan`/envelopes, `curves`), apply filter-out when `filterOut`.
5. **Start blend** — create/launch `g3` coroutine.

Logs on `"OctaveMix"`: `"BLEND"`, `"BLEND from the top"`, `"BLEND re-stage"`, `"HOLD"`, `"HOLD end"`, `"RATE"`, `"CACHE"`, `"CHAIN"`, `"FOCUS"`, `"STAGE"`, `"ENGINE"`, and `"TIMEOUT -> plain crossfade"`.

### 9.4 `g3` blend coroutine / `f3` fallback

- `g3` (`public final class g3 extends ka.i implements sa.e`, `invokeSuspend` at line 134) runs the actual blend loop across the transition window:
  - positions each side with `t0.s(posMs, fromMs, toMs)` and normalizes curve progress with `vb.j0.b(t, 0, 1)` before sampling the style's automation
  - evaluates automation curves for gain (`OUT_GAIN` × `PLAYER_GAIN`), tempo (`TS_RATE`), filters (`LP_CUTOFF`/`HP_CUTOFF`, resonance), and FX rack sends
  - applies per-deck playback/gain/tempo calls and drives the PLL grid when `pll` is present
  - handles cancellation/cleanup and handoff to incoming track
- `f3` (`Runnable`) is the posted fallback blend path (`t3` posts it when it cannot run the coroutine path); it re-stages the decks and starts the blend.
- Logs at blend boundaries include `"out"`/`"inn"` markers, `"OctaveMix"` progress/error entries.

---

## 10. Porting checklist for BitChord `ported-automix` (Android)

The following is a concrete porting plan that preserves Octave's planner semantics while fitting a normal Kotlin/Android codebase.

### 10.1 Where this lands in the current BitChord port

The `ported-automix` branch already carries an Automix implementation whose planner is Orchard-derived, so the Octave port is mostly a mapping exercise. Current surface on the branch (as of v1.11.1):

| Octave concept | BitChord symbol today |
|---|---|
| `e9.Inputs` | arguments of `planTransition(...)` / `planWsolaTransition(...)` in `shared/.../playback/smart/TransitionPlanner.kt`, plus `TransitionTrackInfo` |
| `g9.Plan` | `TransitionPlan` (`transitionStart`, `transitionEnd`, `fadeSeconds`, `incomingCueTime`, `incomingHandoffTime`, `incomingPlaybackRate`, `outgoingPlaybackRate`, `transitionStyle`, `bassSwapFraction`, `filterSweep`, `filterVariant`, `outgoingBpm`, `incomingBpm`, `beatSeconds`, `phaseLock`, `echoSeconds`, `policyReasons`) |
| `k9.f` planner | `planTransition` (and `planWsolaTransition` for the loop path); internal helpers `phraseBarPlan`, `adaptiveOverlap`, `mixPlan`, `clampToMixWindow` |
| `f.Args` + `k.a` strategy catalog | `TransitionStyle` + `TransitionPolicy.assessTransitionTier` → `TransitionPolicyVerdict(TransitionTier.PLAIN_CROSSFADE / DJ_ASSISTED / BEATMATCHED)` |
| `h.Decision` | the selected `TransitionStyle`/`FilterTransitionVariant` carried on `TransitionPlan`, with `reason` and `policyReasons` |
| `e0`/`d0` style catalog | `TransitionStyle` (`EQUAL_POWER`, `GAPLESS`, `DJ_BLEND`, `DJ_FILTER`) + `TransitionFilterProcessor` (app) / `TransitionFilter` (jvmShared) |
| `t2.FadeOpts` | `TransitionPlan` timing/rate fields consumed by `CrossfadeController` |
| `t3.r` + `g3` runner | `app/.../playback/CrossfadeController.kt` (`begin`, `driveFade`, `handOff`, `considerSmartTransition`) and `TransitionFilterProcessor` |
| Settings `autoMix` / `crossfade` | `AppSettings.smartFadeEnabled` (`smart_fade_enabled`) / `AppSettings.crossfadeSeconds` (`crossfade_seconds`) |
| UI state / diagnostics | `AppSettings.smartMixInProgress`, `smartMixBlend`, `smartMixView`, `smartTransitionWindow`, `automixDetail` |

New Octave-derived code should stay on the pure-JVM side where possible:

```text
shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/
  TransitionPlanner.kt        // existing planner; add Octave k9.f-derived path or reconcile
  TransitionPolicy.kt         // existing confidence tiers
  OctaveAutomixModels.kt      // (new) Inputs/Args/Plan/Decision if not mapped onto existing types
  OctaveStrategySelector.kt   // (new) port of k.a
app/src/main/java/com/music/bitchord/playback/
  CrossfadeController.kt      // existing executor
  TransitionFilterProcessor.kt// existing filter rendering
  smart/AutomixModels.kt      // existing ONNX model download
```

Keep **pure planner code** platform-free (no Android imports) so golden tests can run on JVM.

### 10.2 Settings/schema port

- Persist the same keys or provide migration mapping:
  - `autoMix: Boolean` → closest existing BitChord key: `smart_fade_enabled` (`AppSettings.smartFadeEnabled`)
  - `automixSameAlbum: Boolean` (default `false`) → no existing key; add one (BitChord currently uses `albumSequential` at plan time)
  - `automixStyle: "automatic" | "apple" | "legacy"` (default `"automatic"`; reject others on read) → no existing key
  - `crossfade: Int` (Octave default `0`; the manual slider is 1..12; AutoMix defaults to an 8 s base when unset) → `crossfade_seconds` (`AppSettings.crossfadeSeconds`)
  - `crossfadeMode: "automatic" | "manual" | "off"` (only used when `autoMix == false`) → no existing key; BitChord's `smartFadeEnabled` currently expresses the same split
  - `gapless: Boolean` → BitChord has no gapless setting here; passing `albumSequential = true` is the sole path that earns a `GAPLESS` handoff
- Reimplement parsers exactly:
  - `parseStyle(s)` lowercases; `"apple"→APPLE`, `"legacy"→LEGACY`, else `AUTOMATIC`.
  - `parseCrossfadeMode(s, seconds)` lowercases; `"automatic"→AUTOMATIC`, `"manual"→MANUAL`, `"off"→OFF`, else `seconds > 0 ? MANUAL : OFF`.
- Mode resolution precedence: `autoMix == true` wins over crossfade settings.

### 10.3 Planner parity requirements

Port these exact behaviors (with unit tests):
1. **Validation/runway bounds** from §6.3: non-finite/non-positive duration → null; non-finite or `<= 0.08 s` remaining time → null; fade cap `min(20, 0.25*duration)`.
2. **Style resolution**: `AUTOMATIC` resolves to `APPLE` only when outgoing analysis `src == "apple"` and style resolution path is active, else `LEGACY`; preserve `plannerStyle` on Plan.
3. **Tempo window**: `f29109a` vs `f29110b` based on min beat confidence `> 0.35`; stretch bounds `1.4142` / `0.7071`; loop length `clamp(960/bpm, 6, 12)`.
4. **Bar/beat quantization**: 0.2 s grid with `1e-6` epsilon; authored `barLength` > 0.2 preference; Apple `8 * barLength` window vs LEGACY phrase snapping (`phraseBars` default 8); `usedSectionCue` flag.
5. **Laws**: seam (`i9`) and entry (`c9`) decisions must use the same defaults/thresholds. If full fidelity is too large for phase 1, keep enums and mapping tables in place so planner outputs remain compatible.
6. **Strategy selector**: copy §7 exactly. Especially:
   - genre gate from IDs; `allowedAny`/`deniedAny` rules; all 8 rows and candidate tuples;
   - `1.341` s refusal and `haveAnalysis` fallback;
   - candidate filter + "fall back to first candidate if empty";
   - tie-break byte hash (`djb2`, seed 5381, `outId:inId`, unsigned 32-bit);
   - `canRack == false` substitution map; `id == 3 → 4` hard substitution;
   - post-render `no-filters` and `short-runway` substitutions;
   - `Decision.b` keeps the **pre-substitution** candidate ID; `Decision.a` is the rendered style.
7. **Failure handling**: planner returns null; UI/engine falls back to seam / fallback `t2` path rather than throwing.
8. **Wireless route**: wireless AutoMix uses fade ≤ 4 s and `bassSwap=false` as produced by `w6.s`; forward that in `Inputs.h` and `Inputs.g`.

### 10.4 Style/effect port strategy

- Extract `e0` + `d0` `c0` records into a data resource (e.g. JSON) or generated Kotlin data — do not hand-transcribe manually where avoidable.
- Recreate the DSL evaluator with equivalent parameter semantics:
  - outgoing/incoming tracks each have automation lists (`r`) plus FX rack chains (`w`/`v`);
  - evaluator maps normalized progress to parameter values using curve descriptors (`l`/`t0`);
  - audio engine applies parameter keys: `OUT_GAIN`, `PLAYER_GAIN`, `SEND_MIXER_GAIN`, `TS_RATE`, `LP_CUTOFF`, `HP_CUTOFF`, `LP_RESO`, `HP_RESO`, FX rack keys.
- Phase 1 can implement core styles 0, 1, 2, 4, 5, 6, 7, 8, 9, 12, 14 and fall back correctly when complex racks are missing; phase 2 adds `d0` extras 15/16/17/18/19/20/33/44 and full reverb/delay/repeater/flanger racks.
- Preserve style IDs and names; they appear in substitution logs and decision `selected`.

### 10.5 Engine handoff contract

Implement a BitChord equivalent of `t2.FadeOpts` and `t3.r` entry. On the current branch the closest model is `TransitionPlan`; add fields only for what Octave carries and it lacks (PLL grids, the Apple-plan envelope, explicit `isMix`/`isCrossfade`):
```kotlin
data class FadeOpts(
    val bassSwap: Boolean,
    val beatmatchRatio: Float?,
    val startOffsetMs: Long,
    val filterOut: Boolean,
    val pll: PllParams?,
    val curves: CurveProgram,
    val applePlan: ApplePlanPreset?,
    val outBarSeconds: Double,
    val outBpm: Double,
    val inBpm: Double,
    val isMix: Boolean,
    val isCrossfade: Boolean,
)
```
Runner responsibilities to preserve:
- stage outgoing/incoming decks and swap player route as needed
- honor `startOffsetMs`, `beatmatchRatio`, BPM/bar fields
- drive gain, tempo rate, filter, and FX parameters over normalized transition progress
- if `kind == SEAM` skip blend; if no plan, invoke queue-end fallback logic (park/extend/wrap semantics can be adapted to BitChord's player, but keep the `fade + 45 s` guard idea if matching Octave)

### 10.6 UI port

- Use the exact strings in §4 for settings and sheet to keep parity:
  - sheet title `"Song Transitions"`
  - rows `"Off"`, `"Crossfade"`, `"AutoMix"`
  - settings dots/descriptions and `"Crossfade Length"`, `"Mix Within the Same Album"`/`"Length"`
  - availability messages and strip labels (`"AutoMix · from …"`, `"Crossfade · …"`, unavailable variants)
- Reproduce availability priority: Sing > party > live > Hi-Res (`sampleRate > 48000`).
- Show unavailability sheet header/message from `p9.a()`.
- State snapshot equivalents: active mode (`OFF`/`CROSSFADE`/`AUTOMIX`), phase (`IDLE`/`MIXING`/`CROSSFADING`), availability, label, title.
- Keep `AutoMixing`/`Crossfading` status labels consistent.

### 10.7 Logging / diagnostics

Port the `"OctaveMix"` log lines from `w6.m` (or a BitChord tag) including the structured arm line:
```text
arm=… outBpm=…@…/bar=… inBpm=…@…/bar=… catalogBpm=…/… fade=… swap=…
ratio=… skip=… filter=… pll=… apple=… bars=… selected=… strategy=… gate=…
substitute=… style=… kind=… cue=… seam=… entry=… pass=… deadAir=… ftb=…
loudOnset=… seek=… sink=…
```
This line is invaluable for validating a port against Octave captures.

### 10.8 Validation plan (golden tests)

Create pure JVM tests for the ported planner and strategy selector (e.g., `OctaveAutomixPlanner` / `OctaveStrategySelector`):
1. **Strategy selector table-driven tests** covering:
   - runway `< 1.341` → refused decision with formatted message
   - `haveAnalysis == false` → constant-power fallback
   - each of the 8 strategies: allowed/denied genres, beatLocked requirement, extra gates
   - candidate weight tie hash determinism for sample IDs
   - minStretch/minBars filtering and empty-list fallback
   - `canRack == false` substitution direction (e.g., 15→8, 17→9, 33→4, 44→4)
   - post-render no-filters and short-runway substitutions
2. **Planner tests** with synthetic `TrackAnalysis` fixtures:
   - invalid duration and remaining-time (`<= 0.08 s`) refusal
   - style `AUTOMATIC` + outgoing `src=="apple"` → `APPLE`, otherwise `LEGACY`
   - tempo bounds narrow vs wide at confidence `0.35`
   - fade cap `min(20, 0.25*duration)`
   - `fireAt` late guards returning null
   - wireless fade cap and bass swap suppression from `w6.s` equivalent
3. **Settings parser tests** for every string case (mixed case, unknown, empty, null).
4. **Engine integration test** using fake deck/clock to verify normalized progress clamps and curve endpoints (0→1) for simple styles 1/2/4/8.

### 10.9 Known traps

- **Smali is ground truth** for `k.a` and `k9.f`; the Java fallback files misorder/reverse conditions (notably `canRack` substitution direction).
- **`canRack` direction**: `d0.f28701c` applies when `canRack == false`, not true.
- **`selected` vs rendered style**: `Decision.b` is original candidate ID, `Decision.a` is rendered/substituted style object; `mixes` uses original ID != 0.
- **Automatic style**: not a third runtime style; resolves to `APPLE` only for Apple-analyzed outgoing tracks, else `LEGACY`.
- **Wireless route behavior**: AutoMix is shortened (≤4 s) and bass swap off; base fade/flag are computed before planner input. With `bassSwap == false`, `k9.f` takes its simplified path and labels the plan `CROSSFADE` (or `SEAM` when the base fade is `<= 0.5 s`), so the UI can still say AutoMix while the planner produces a plain crossfade.
- **Same-album suppression**: `automixSameAlbum == false` + equal non-null album IDs → no blend (seam), even in AutoMix mode.
- **Availability overrides**: Sing/party/live/Hi-Res blocks transitions and must suppress both blending and UI enablement with the exact messages.
- **Queue-end / null plan**: planner returning null is normal; follow `w6.m` fallback and queue-end behavior rather than surfacing an error.
- **Style 3**: the render ID is forced to 4 (`Decision.b` keeps the selected candidate ID 3, `Decision.a` is style 4). The substitution is logged as `render-substitute 3 → 4`; `mixes` uses the original selected ID, so it remains true.
- **`max`/`min` and epsilon semantics**: maintain `1e-6` epsilon in bar quantization and `>= threshold - 1e-9` in candidate filtering to match boundary behavior.
- **Extra-gate metadata is not generic**: only the `"Not applicable. Danceability"` and `"Not applicable. Acousticness"` prefixes are interpreted, and only strategy 0 carries them.

---

## 11. Quick reference: exact strings & constants

### Strings
- Settings titles: `"Song Transitions"`, `"Crossfade Length"`, `"Length"`, `"Mixing Style"`, `"Mix Within the Same Album"`
- Mode options: `"Off"`, `"Crossfade"`, `"AutoMix"`
- Length options: `"Automatic"`, `"Manual"`
- Style options: `"Automatic"`, `"Apple"`, `"Octave"`
- Mode descriptions:
  - `"No crossfade between songs (gapless still removes silence)."`
  - `"DJ-style transitions — longer beat-length blends with a bass swap, matched loudness and trimmed silence."`
  - `"Equal-power blend — the current song fades out as the next fades in over <n>s."`
- Crossfade descriptions:
  - `"Set automatically from what's playing — four bars of the outgoing song."`
  - `"The same crossfade length for all songs."`
- Style descriptions (see §3.4)
- Same-album description (see §4.1)
- Status labels: `"AutoMixing"`, `"Crossfading"`, `"AutoMix"`, `"AutoMix · from "`, `"Crossfade · "`
- Unavailable labels: `"Unavailable while Sing is on"`, `"Unavailable in a listening party"`, `"Unavailable at Hi-Res Lossless"`, `"Unavailable for livestreams"`
- Unavailable titles: `"Song Transitions Unavailable"`, `"Crossfade Unavailable"`, `"AutoMix Unavailable"`
- Availability messages: see §4.3
- Refusal/fallback reasons: `"refused"`, `"fallbackCrossFade"`, `"timingAccuracy (%.2fs runway, Apple's shortest join was 1.341s)"`, `"render-substitute <from> → <to>"`, `"render-substitute <from> → <to> (unknown id)"`, `"no-filters <from> → <to>"`, `"short-runway <from> → <to>"`
- Strategy tags/algorithms: see §7.3
- Style names: see §8.1/§8.2

### Key numeric constants
- `1.341` s minimum runway
- `0.35` beat-confidence threshold for wide tempo window
- `1.16 / 0.8620689655172414` narrow ratio bounds
- `1.21 / 0.8264462809917356` wide ratio bounds
- `1.4142 / 0.7071` stretch clamp factors
- `min(20.0, 0.25 * duration)` fade cap
- `0.2` s quantization step, `1e-6` epsilon, `1e-9` candidate slack epsilon
- `960 / bpm` loop length clamped `[6, 12]` s
- `0.3` danceability minimum and `0.85` acousticness maximum, applied only when the corresponding extra-gate prefix is present (strategy 0)
- `1..12` s manual crossfade slider; default AutoMix base 8 s wired / ≤4 s wireless
- `45000` ms (45 s) queue-end fallback window
- hash seed `5381` (`0x1505`), 32-bit mask
- style 3 → 4 hard substitution; compatibility map values in §7.6
- `0.5` s base-fade threshold for `SEAM` vs `CROSSFADE` (when `bassSwap` is false)

### Reference line anchors
Useful starting points when cross-checking:
- `apktool/smali/x9/k9.smali`: clinit constants (lines 16–34), `f(e9)` starts at line 389, strategy call at line 1577, late/seek guards lines ~4075–4178, kind selection lines ~4311–4332, final `g9` construction at line 4373.
- `apktool/smali/x9/k.smali`: `a(f)` starts at line 1379 (catalog clinit lines 17–1377; runway refusal ~1402–1430; no-analysis fallback ~1432–1445; strategy loop ~1496–2520; candidate filtering/hash ~2014–2324; render substitutions ~2326–2508; final fallback ~2522–2557).
- `source/x9/k9.java`: helper methods lines 26 (`a`), 67 (`b`), 99 (`c`), 133 (`d`), 153 (`e`), main `f` line 182.
- `source/x9/w6.java`: `m` line 2336, `k9.f` call 2457, arm log around 2592, pre-cue calls around 2838 and 2845, `s()` line 5298.
- `source/x9/t3.java`: `r(...)` line 1928.
- `source/x9/g3.java`: `invokeSuspend` line 134.
- `source/y9/j5.java`: fields around 88–106; `s5.java`: write block ~95–100; read/validation ~1409+.

---

*End of AUTOMIX.md*
