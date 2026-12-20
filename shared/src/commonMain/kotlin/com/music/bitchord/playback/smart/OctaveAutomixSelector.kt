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

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Octave's strategy selector, `x9.k.a(f): h`.
 *
 * The selector walks a fixed catalog of mixing strategies in order and picks
 * the first one whose gates pass. Every failure degrades to a render style;
 * it never returns null.
 *
 * This is a port of the bytecode, not of the decompiled Java: Octave's
 * fallback Java for this method has reversed branches (notably the
 * `canRack` substitution direction), so the rules below were read from
 * `apktool/smali/x9/k.smali` in the Octave decompilation.
 */
object OctaveAutomixSelector {

    // ------------------------------------------------------------------
    // Genre catalogs (Octave's x9.k static initializer)
    // ------------------------------------------------------------------

    /**
     * Every genre id Octave is willing to mix.
     *
     * The strategy catalog's "full catalog" strategy compares against this
     * list's size, so keep it in sync with the original.
     */
    val allowedGenres: List<Int> = listOf(
        4, 6, 7, 100007, 8, 14, 15, 17, 18, 19, 24, 27, 29, 41, 42, 44, 45, 50, 52, 53,
        1032, 1054, 1096, 1097, 1100, 1116, 1117, 1119, 100000, 1174, 1176, 1177, 1178,
        1185, 1229, 1286, 100018, 100019, 100020, 100033, 100035, 100036, 100039, 100040,
        100041, 100042, 100049, 100050, 100051, 100053, 100054, 100055,
    )

    /** Genres that veto a mix even when another id in the list is allowed. */
    val deniedGenres: List<Int> = listOf(
        3, 5, 11, 1160, 1169, 22, 23, 28, 30, 1003, 1005, 1016, 1290, 1067, 1079, 1081,
        1082, 1083, 1084, 1088, 1090, 1092, 1106, 1107, 1108, 1109, 1110, 1112, 1113,
        1114, 1120, 1125, 1126, 1127, 1128, 1129, 1130, 1131, 1140, 1158, 1163, 1165,
        1166, 1168, 1172, 1180, 1181, 1189, 1191, 1192, 1196, 1197, 1198, 1199, 1200,
        1201, 1202, 1203, 1204, 1205, 1206, 1232, 1243, 1257, 1262, 1271, 1275, 1282,
        1283, 1288, 1291, 1293, 1295, 1296, 1297, 1298, 1299, 1300, 100021, 100022,
        100023, 100029, 100032, 100082, 100083, 100084, 100103, 50000061, 50000063,
    )

    // ------------------------------------------------------------------
    // Style metadata (Octave's x9.e0 and x9.d0 catalogs)
    // ------------------------------------------------------------------

    // Only the metadata the planner reads is carried. Bars and filter flags
    // are from the decompiled style constructors; the d0 rack flags are
    // best-effort because the full FX catalog is not ported yet.
    val style0 = OctaveStyle(0, "Gapless")
    val style1 = OctaveStyle(1, "constant-power cross-fade")
    val style2 = OctaveStyle(2, "constant-power long fade-out short fade-in")
    val style4 = OctaveStyle(4, "Ease-in Ring-out")
    val style5 = OctaveStyle(5, "BM - Short filter high to low", bars = 2, usesFilter = true, usesTempoAutomation = true)
    val style6 = OctaveStyle(6, "Beat-matched long fade-out short fade-in - Same Bar num")
    val style7 = OctaveStyle(7, "Beat-matched long fade-out dynamic fade-in", usesTempoAutomation = true)
    val style8 = OctaveStyle(8, "BM - Filter high to low", bars = 8, usesFilter = true, usesTempoAutomation = true)
    val style9 = OctaveStyle(9, "BM - Filter expansion", bars = 8, usesFilter = true, usesTempoAutomation = true)
    val style12 = OctaveStyle(12, "BM - Long filter high to low", bars = 16, usesFilter = true, usesTempoAutomation = true)
    val style14 = OctaveStyle(14, "No vocal clash one", bars = 10, usesFilter = true, usesTempoAutomation = true)
    val style15 = OctaveStyle(15, "Hiphop - Delay out", bars = 4, usesFilter = true, usesTempoAutomation = true)
    val style16 = OctaveStyle(16, "Pop - Delay out", bars = 4, usesFilter = true, usesTempoAutomation = true)
    val style17 = OctaveStyle(17, "Dance - Repeater", bars = 18, usesFilter = true, usesTempoAutomation = true)
    val style18 = OctaveStyle(18, "Hiphop - Looping", bars = 4, usesFilter = true, usesTempoAutomation = true)
    val style19 = OctaveStyle(19, "Dance - Any Key", bars = 8, usesFilter = true, usesTempoAutomation = true)
    val style20 = OctaveStyle(20, "Pop - Reverb", bars = 4, usesFilter = true, usesTempoAutomation = true)
    val style33 = OctaveStyle(33, "overlap + Reverb")
    val style44 = OctaveStyle(44, "Ease-in Ring-out + Reverb")

    /** Octave's `d0.f28702d`: every renderable style by id. */
    val renderStyles: Map<Int, OctaveStyle> = listOf(
        style0, style1, style2, style4, style5, style6, style7, style8, style9, style12, style14,
        style15, style16, style17, style18, style19, style20, style33, style44,
    ).associateBy { it.id }

    /** Octave's `d0.f28701c`: render substitutions applied when the rack is unavailable. */
    val rackSubstitutions: Map<Int, Int> = mapOf(
        15 to 8, 16 to 8, 18 to 8, 20 to 8,
        17 to 9, 19 to 9,
        33 to 4, 44 to 4,
    )

    // ------------------------------------------------------------------
    // Strategy catalog (Octave's x9.k.f29065d)
    // ------------------------------------------------------------------

    val strategies: List<OctaveStrategy> = listOf(
        OctaveStrategy(
            id = 0,
            algorithm = "beatMatchedDance",
            logName = "Beat-Matched Dance",
            beatMatched = true,
            genreGate = true,
            allowedAny = listOf(17),
            deniedAny = null,
            candidates = listOf(OctaveCandidate(17, 1), OctaveCandidate(19, 1)),
            extraGates = listOf(
                "Not applicable. Danceability insignificant.",
                "Not applicable. Acousticness significant.",
                "Not applicable. Tempos not compatible.",
                "Not applicable. Time signatures not compatible.",
                "Placement early-to-early",
            ),
        ),
        OctaveStrategy(
            id = 1,
            algorithm = "beatMatchedHipHop",
            logName = "Beat-Matched Hip-Hop",
            beatMatched = true,
            genreGate = true,
            allowedAny = listOf(15, 18),
            deniedAny = null,
            candidates = listOf(OctaveCandidate(15, 1), OctaveCandidate(18, 1)),
            extraGates = listOf("tempo/time-signature compatibility"),
        ),
        OctaveStrategy(
            id = 2,
            algorithm = "beatMatchedPop",
            logName = "Beat-Matched Pop",
            beatMatched = true,
            genreGate = true,
            allowedAny = listOf(14),
            deniedAny = null,
            candidates = listOf(OctaveCandidate(16, 1), OctaveCandidate(20, 1)),
            extraGates = listOf("tempo/time-signature compatibility"),
        ),
        OctaveStrategy(
            id = 3,
            algorithm = "beatMatchedFilteredCrossFade",
            logName = "Beat-Matched Filtered Cross-Fade",
            beatMatched = true,
            genreGate = true,
            allowedAny = allowedGenres,
            deniedAny = null,
            candidates = listOf(
                OctaveCandidate(8, 1),
                OctaveCandidate(9, 0),
                OctaveCandidate(12, 2, minStretch = 0.18, minBars = 16),
            ),
            extraGates = listOf(
                "tempo/time-signature compatibility",
                "Tonalities compatible unless melodicness insignificant",
            ),
        ),
        OctaveStrategy(
            id = 4,
            algorithm = "smartCrossFade",
            logName = "Smart Cross-Fade",
            beatMatched = false,
            genreGate = false,
            allowedAny = null,
            deniedAny = null,
            candidates = listOf(
                OctaveCandidate(3, 0),
                OctaveCandidate(33, 0),
                OctaveCandidate(4, 0),
                OctaveCandidate(44, 1),
            ),
            extraGates = listOf("Placement late-to-early", "loudness maps on both sides"),
        ),
        OctaveStrategy(
            id = 5,
            algorithm = "deadAirRemoval",
            logName = "Dead-Air Removal",
            beatMatched = false,
            genreGate = false,
            allowedAny = null,
            deniedAny = listOf(5),
            candidates = listOf(OctaveCandidate(0, 1)),
            extraGates = listOf(
                "outgoing loudness region = end section with fading-out trend",
                "incoming loudness region = start section",
            ),
        ),
        OctaveStrategy(
            id = 6,
            algorithm = "softSkip",
            logName = "Soft Skip",
            beatMatched = false,
            genreGate = false,
            allowedAny = null,
            deniedAny = null,
            candidates = listOf(OctaveCandidate(5, 1)),
            extraGates = listOf("user-initiated skip (name)"),
        ),
        OctaveStrategy(
            id = 7,
            algorithm = "fallbackCrossFade",
            logName = "Fallback Cross-Fade",
            beatMatched = false,
            genreGate = false,
            allowedAny = null,
            deniedAny = null,
            candidates = listOf(OctaveCandidate(1, 1)),
            extraGates = emptyList(),
        ),
    )

    /** Octave's shortest Apple join, in seconds. Below this the selector refuses to mix. */
    const val MIN_RUNWAY_SECONDS = 1.341

    /** The minimum tempo slack a candidate may require, guarded by this epsilon. */
    private const val CANDIDATE_EPSILON = 1e-9

    /**
     * Runs the selector.
     *
     * @return never null: the worst case is a constant-power fallback.
     */
    fun select(args: OctaveArgs): OctaveDecision {
        if (args.secondsAvailable < MIN_RUNWAY_SECONDS) {
            return simpleDecision(
                style = style0,
                selected = 0,
                strategy = "refused",
                why = "timingAccuracy (${formatTwoDecimals(args.secondsAvailable)}s runway, " +
                    "Apple's shortest join was 1.341s)",
            )
        }
        if (!args.haveAnalysis) {
            return simpleDecision(style1, 1, "fallbackCrossFade", "fallbackCrossFade")
        }

        val gate = when {
            args.outGenres.isNullOrEmpty() || args.inGenres.isNullOrEmpty() -> OctaveGate.UNKNOWN
            genreListPasses(args.outGenres) && genreListPasses(args.inGenres) -> OctaveGate.PASS
            else -> OctaveGate.FAIL
        }

        for (strategy in strategies) {
            if (!passesGates(strategy, args, gate)) continue
            val candidate = chooseCandidate(strategy, args)
            return renderDecision(strategy, candidate, args, gate)
        }

        // Nothing passed: keep the gate the catalog computed, unlike k.b.
        return simpleDecision(style1, 1, "fallbackCrossFade", "fallbackCrossFade").copy(gate = gate)
    }

    // ------------------------------------------------------------------
    // Gates
    // ------------------------------------------------------------------

    private fun passesGates(strategy: OctaveStrategy, args: OctaveArgs, gate: OctaveGate): Boolean {
        if (strategy.beatMatched) {
            if (!args.beatLocked) return false
            if (strategy.genreGate && gate == OctaveGate.FAIL) return false
            if (!passesBeatMatchedQualityGates(strategy, args)) return false
        }

        strategy.allowedAny?.let { allowed ->
            if (gate == OctaveGate.UNKNOWN) {
                // With no genre evidence only the strategy that accepts the
                // whole catalog may run.
                if (allowed.size != allowedGenres.size) return false
            } else {
                val out = args.outGenres ?: return false
                val incoming = args.inGenres ?: return false
                if (out.isEmpty() || incoming.isEmpty()) return false
                if (out.none { it in allowed }) return false
                if (incoming.none { it in allowed }) return false
            }
        }

        strategy.deniedAny?.let { denied ->
            if (gate != OctaveGate.UNKNOWN) {
                args.outGenres?.let { if (it.any { id -> id in denied }) return false }
                args.inGenres?.let { if (it.any { id -> id in denied }) return false }
            }
        }

        return when (strategy.algorithm) {
            "smartCrossFade" -> !(args.deadAir && !args.quietHeadSmart)
            "deadAirRemoval" -> args.deadAir
            // Soft Skip needs a user-initiated skip, which this path never has.
            "softSkip" -> false
            else -> true
        }
    }

    /**
     * The danceability/acousticness checks attached to a beat-matched strategy.
     *
     * Only the "Not applicable. Danceability" and "Not applicable.
     * Acousticness" gate strings are interpreted; everything else in
     * [OctaveStrategy.extraGates] is documentation.
     */
    private fun passesBeatMatchedQualityGates(strategy: OctaveStrategy, args: OctaveArgs): Boolean {
        for (gate in strategy.extraGates) {
            if (gate.startsWith("Not applicable. Danceability")) {
                if (isFiniteBelow(args.outDanceability, 0.3)) return false
                if (isFiniteBelow(args.inDanceability, 0.3)) return false
            }
            if (gate.startsWith("Not applicable. Acousticness")) {
                if (isFiniteAtLeast(args.outAcousticness, 0.85)) return false
                if (isFiniteAtLeast(args.inAcousticness, 0.85)) return false
            }
        }
        return true
    }

    /** True only for a non-null, finite value below [threshold]. */
    private fun isFiniteBelow(value: Double?, threshold: Double): Boolean =
        value != null && value.isFinite() && value < threshold

    /** True only for a non-null, finite value at or above [threshold]. */
    private fun isFiniteAtLeast(value: Double?, threshold: Double): Boolean =
        value != null && value.isFinite() && value >= threshold

    /** Octave's `k.c(List)`: a genre list passes when it has an allowed id and no denied one. */
    fun genreListPasses(ids: List<Int>): Boolean {
        if (ids.isEmpty()) return false
        for (id in ids) {
            if (id in allowedGenres) {
                return ids.none { it in deniedGenres }
            }
        }
        return false
    }

    // ------------------------------------------------------------------
    // Candidate choice
    // ------------------------------------------------------------------

    private fun chooseCandidate(strategy: OctaveStrategy, args: OctaveArgs): OctaveCandidate {
        val ratio = args.ratio
        val slack = if (ratio != null && ratio > 0.0) max(ratio, 1.0 / ratio) - 1.0 else 0.0

        var filtered = strategy.candidates.filter { candidate ->
            candidate.weight > 0 &&
                (candidate.minStretch == null || slack >= candidate.minStretch - CANDIDATE_EPSILON) &&
                (candidate.minBars == null || args.barsAvailable >= candidate.minBars)
        }
        // An empty list falls back to the first candidate rather than failing.
        if (filtered.isEmpty()) filtered = listOf(strategy.candidates.first())

        val bestWeight = filtered.maxOf { it.weight }
        val tied = filtered.filter { it.weight == bestWeight }
        if (tied.size == 1) return tied[0]

        val seed = (args.outId ?: "") + ":" + (args.inId ?: "")
        var hash = 5381L
        for (byte in seed.encodeToByteArray()) {
            hash = ((hash shl 5) + hash + (byte.toLong() and 0xffL)) and 0xffffffffL
        }
        return tied[(hash % tied.size).toInt()]
    }

    // ------------------------------------------------------------------
    // Render style + substitutions
    // ------------------------------------------------------------------

    private fun renderDecision(
        strategy: OctaveStrategy,
        candidate: OctaveCandidate,
        args: OctaveArgs,
        gate: OctaveGate,
    ): OctaveDecision {
        var renderId = candidate.id
        if (renderId == 3) renderId = 4

        if (candidate.id != 3 && !args.canRack) {
            rackSubstitutions[renderId]?.let { renderId = it }
        }

        var substitute: String? =
            if (renderId != candidate.id) "render-substitute ${candidate.id} \u2192 $renderId" else null

        var style = renderStyles[renderId]
        if (style == null) {
            style = if (strategy.beatMatched) style8 else style1
            substitute = "render-substitute ${candidate.id} \u2192 ${style.id} (unknown id)"
            renderId = style.id
        }

        if (strategy.beatMatched) {
            if (!args.canFilter && style.usesFilter) {
                style = style7
                substitute = "no-filters $renderId \u2192 ${style.id}"
            } else if (style.bars != null && style.bars >= 8 && args.barsAvailable < 8) {
                style = style5
                substitute = "short-runway $renderId \u2192 ${style.id}"
            }
        }

        return OctaveDecision(
            style = style,
            selected = candidate.id,
            strategy = strategy.algorithm,
            mixes = candidate.id != 0,
            why = strategy.algorithm,
            substitute = substitute,
            gate = gate,
        )
    }

    /** Octave's `k.b(...)`: a decision with no substitute and an unknown gate. */
    private fun simpleDecision(
        style: OctaveStyle,
        selected: Int,
        strategy: String,
        why: String,
    ): OctaveDecision = OctaveDecision(
        style = style,
        selected = selected,
        strategy = strategy,
        mixes = selected != style0.id,
        why = why,
        substitute = null,
        gate = OctaveGate.UNKNOWN,
    )

    /**
     * `String.format("%.2f", value)` without java.lang.String.
     *
     * Only used for the refusal reason, which shows a runway in seconds.
     */
    private fun formatTwoDecimals(value: Double): String {
        val scaled = round(value * 100.0)
        val whole = (scaled / 100.0).toLong()
        val fraction = abs((scaled % 100.0).toLong())
        return "$whole.${fraction.toString().padStart(2, '0')}"
    }
}
