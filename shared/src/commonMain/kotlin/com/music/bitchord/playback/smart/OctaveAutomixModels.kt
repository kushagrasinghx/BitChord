/*
 * Copyright (C) 2026 BitChord contributors
 *
 * This file is part of BitChord.
 *
 * BitChord is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 *
 * BitChord is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with BitChord. If not, see <https://www.gnu.org/licenses/>.
 */

package com.music.bitchord.playback.smart

/**
 * The Octave AutoMix data model.
 *
 * These types mirror the contracts between Octave's planner (`k9.f`), its
 * strategy selector (`k.a`) and the playback engine (`t2`/`t3`). They are
 * kept free of Android and Media3 types so the whole planner can run on a
 * plain JVM in tests.
 *
 * Field letters in comments refer to the raw smali fields of the original
 * classes (`x9.e9`, `x9.f`, `x9.g9`, `x9.h`, `x9.j`, `x9.g`); Octave is
 * obfuscated and the decompiled Java names are unstable, so the letters are
 * the stable contract.
 */

/** How the planner is told to choose its analysis source. */
enum class OctaveAutomixStyle {
    /** Apple's authored analysis when the outgoing track has it, Octave's otherwise. */
    AUTOMATIC,

    /** Apple Music's authored analysis and eight-bar planning. */
    APPLE,

    /** Octave's own four-bar/phrase planning. */
    LEGACY,
}

/** Where the outgoing side leaves the song. */
enum class OctaveSeamLaw {
    BEAT_MATCHED,
    AUTHORED,
    JOIN,
    SMART,
    UNLOCKED,
    PASSTHROUGH,
}

/** Where the incoming side is cued in. */
enum class OctaveEntryLaw {
    MIX_IN,
    SMART_EARLY,
    JOIN,
    SALIENT,
    PHRASE_HEAD,
}

/** The genre gate result carried on a decision. */
enum class OctaveGate { PASS, FAIL, UNKNOWN }

/** What the planner decided the transition is. */
enum class OctaveTransitionKind { SEAM, CROSSFADE, AUTOMIX }

/** One analysed section: it starts at [start] seconds and has [energy]. */
data class OctaveSection(val start: Double, val energy: Double)

/**
 * The planner-relevant subset of Octave's `x9.x8.TrackAnalysis`.
 *
 * Everything is optional or defaulted: the strategy selector and planner are
 * written to degrade on missing evidence, exactly like the original.
 */
data class OctaveTrackAnalysis(
    /** `a` */
    val bpm: Double = 0.0,
    /** `b` */
    val beatPhase: Double = 0.0,
    /** `c` */
    val beatConfidence: Double = 0.0,
    /** `d` */
    val keyRoot: Int? = null,
    /** `e` */
    val isMinor: Boolean? = null,
    /** `f` Camelot code, e.g. "8B". */
    val camelot: String? = null,
    /** `g` */
    val leadIn: Double = 0.0,
    /** `h` */
    val audibleEnd: Double = 0.0,
    /** `i` */
    val energy: Double = 0.0,
    /** `j` */
    val downbeatPhase: Double? = null,
    /** `k` */
    val barLength: Double? = null,
    /** `l` */
    val phraseBars: Int? = null,
    /** `m` */
    val phrasePhase: Double? = null,
    /** `n` */
    val mixInPoint: Double? = null,
    /** `o` */
    val sections: List<OctaveSection>? = null,
    /** `p` */
    val salientPoint: Double? = null,
    /** `q` "apple" when the analysis came from Apple Music. */
    val src: String? = null,
    /** `r` */
    val fadeToBlack: Double? = null,
    /** `s` */
    val bars: List<Double>? = null,
    /** `t` */
    val phrases: List<Double>? = null,
    /** `u` */
    val phraseScores: List<Int>? = null,
    /** `v` */
    val deadAirStart: Double? = null,
    /** `w` */
    val loudOnset: Double? = null,
    /** `x` */
    val leadInPeakDb: Double? = null,
    /** `y` */
    val genreIds: List<Int>? = null,
    /** `z` */
    val danceability: Double? = null,
    /** `A` */
    val acousticness: Double? = null,
)

/**
 * The full planner input, Octave's `x9.e9.Inputs`.
 *
 * [positionSec] and [durationSec] are the outgoing track's playhead and
 * duration; [baseSeconds] is the fade hint from the route/settings layer and
 * [bassSwap] both requests the bass swap and switches the planner into its
 * advanced path.
 */
data class OctaveInputs(
    /** `a` */
    val out: OctaveTrackAnalysis?,
    /** `b` */
    val incoming: OctaveTrackAnalysis?,
    /** `c` */
    val outBpmFeature: Double? = null,
    /** `d` */
    val inBpmFeature: Double? = null,
    /** `e` */
    val positionSec: Double,
    /** `f` */
    val durationSec: Double,
    /** `g` */
    val baseSeconds: Double,
    /** `h` */
    val bassSwap: Boolean,
    /** `i` */
    val selfLoop: Boolean,
    /** `j` */
    val incomingReady: Boolean,
    /** `k` */
    val activeLevel: Float,
    /** `l` */
    val automixStyle: OctaveAutomixStyle = OctaveAutomixStyle.AUTOMATIC,
    /** `m` */
    val outPassthrough: Boolean = false,
    /** `n` */
    val inPassthrough: Boolean = false,
    /** `o` */
    val seekTargetSec: Double? = null,
    /** `p` */
    val outId: String? = null,
    /** `q` */
    val inId: String? = null,
    /** `r` */
    val preview: Boolean = false,
)

/**
 * What the planner hands to the strategy selector, Octave's `x9.f.Args`.
 *
 * The toString of the original documents three constants that are not
 * fields: `isAutoMix=true`, `userSkip=false` and `supportsSmart=true`.
 */
data class OctaveArgs(
    /** `a` */
    val beatLocked: Boolean,
    /** `b` */
    val keysClash: Boolean,
    /** `c` */
    val canFilter: Boolean,
    /** `d` */
    val canRack: Boolean,
    /** `e` */
    val barsAvailable: Int,
    /** `f` */
    val deadAir: Boolean,
    /** `g` */
    val haveAnalysis: Boolean,
    /** `h` */
    val secondsAvailable: Double,
    /** `i` */
    val outGenres: List<Int>?,
    /** `j` */
    val inGenres: List<Int>?,
    /** `k` */
    val ratio: Double?,
    /** `l` */
    val outId: String?,
    /** `m` */
    val inId: String?,
    /** `n` */
    val quietHeadSmart: Boolean,
    /** `o` */
    val outDanceability: Double?,
    /** `p` */
    val inDanceability: Double?,
    /** `q` */
    val outAcousticness: Double?,
    /** `r` */
    val inAcousticness: Double?,
)

/**
 * One entry of a strategy's candidate list, Octave's `x9.g.Candidate`.
 *
 * [weight] decides between candidates; [minStretch] (tempo slack) and
 * [minBars] (available bars) can exclude one first.
 */
data class OctaveCandidate(
    /** `a` render style id */
    val id: Int,
    /** `b` */
    val weight: Int,
    /** `c` */
    val minStretch: Double? = null,
    /** `d` */
    val minBars: Int? = null,
)

/**
 * One row of Octave's strategy catalog, `x9.j.Strategy`.
 *
 * [extraGates] is metadata; only entries starting with
 * "Not applicable. Danceability" or "Not applicable. Acousticness" are
 * interpreted by the selector.
 */
data class OctaveStrategy(
    /** `a` */
    val id: Int,
    /** `b` short tag used in logs and as the decision's strategy */
    val algorithm: String,
    /** `c` */
    val logName: String,
    /** `d` */
    val beatMatched: Boolean,
    /** `e` */
    val genreGate: Boolean,
    /** `f` */
    val allowedAny: List<Int>?,
    /** `g` */
    val deniedAny: List<Int>?,
    /** `h` */
    val candidates: List<OctaveCandidate>,
    /** `i` */
    val extraGates: List<String>,
)

/**
 * A render style, Octave's `x9.c0.Style`.
 *
 * Only the metadata the planner reads is kept: [bars] is the style's bar
 * requirement (the post-render short-runway guard), [usesFilter] mirrors
 * `c0.b()` and [usesTempoAutomation] mirrors `c0.a()`.
 */
data class OctaveStyle(
    /** `a` */
    val id: Int,
    /** `b` */
    val name: String,
    /** `c` */
    val bars: Int? = null,
    /** `d`/`e`/`f`/`g`: whether the style drives LP/HP cutoff or filter rack switches. */
    val usesFilter: Boolean = false,
    /** Whether the style automates `TS_RATE` away from 1. */
    val usesTempoAutomation: Boolean = false,
)

/**
 * Octave's `x9.h.Decision`: what the strategy selector chose.
 *
 * [style] is the rendered style after substitutions; [selected] is the
 * original candidate id; [strategy] and [why] are the winning tag (usually
 * equal); [substitute] is the diagnostic trail, if any.
 */
data class OctaveDecision(
    /** `a` */
    val style: OctaveStyle,
    /** `b` */
    val selected: Int,
    /** `c` */
    val strategy: String,
    /** `d` */
    val mixes: Boolean,
    /** `e` */
    val why: String,
    /** `f` */
    val substitute: String?,
    /** `g` */
    val gate: OctaveGate,
)

/**
 * The PLL grid handed to the engine, Octave's `x9.d9.Grids`.
 * All values are milliseconds.
 */
data class OctavePllGrid(
    /** `a` */
    val outDownbeatMs: Long,
    /** `b` */
    val outBarMs: Long,
    /** `c` */
    val inDownbeatMs: Long,
    /** `d` */
    val inBarMs: Long,
)

/**
 * The planner's output, Octave's `x9.g9.Plan`.
 *
 * [appleStyle] is the rendered style when Apple-style planning was used;
 * [decision] is the strategy verdict (null on the simplified path).
 */
data class OctavePlan(
    /** `a` */
    val fadeSeconds: Float,
    /** `b` */
    val bassSwap: Boolean,
    /** `c` */
    val beatmatchRatio: Float?,
    /** `d` */
    val startOffsetMs: Long,
    /** `e` */
    val filterOut: Boolean,
    /** `f` */
    val pll: OctavePllGrid?,
    /** `g` */
    val kind: OctaveTransitionKind,
    /** `h` */
    val plannerStyle: OctaveAutomixStyle,
    /** `i` */
    val usedSectionCue: Boolean,
    /** `j` */
    val appleStyle: OctaveStyle?,
    /** `k` */
    val outBarSeconds: Double,
    /** `l` */
    val outBpm: Double,
    /** `m` */
    val inBpm: Double,
    /** `n` */
    val seamLaw: OctaveSeamLaw,
    /** `o` */
    val entryLaw: OctaveEntryLaw,
    /** `p` */
    val passthroughBlend: Boolean,
    /** `q` */
    val decision: OctaveDecision?,
    /** `r` */
    val fireAtSec: Double,
)
