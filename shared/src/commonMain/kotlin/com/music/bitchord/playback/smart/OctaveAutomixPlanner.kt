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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Octave's AutoMix planner, `x9.k9.f(e9): g9?`.
 *
 * The planner turns a pair of analysed tracks plus the current playhead into a
 * concrete transition: where the outgoing song leaves, where the incoming one
 * is cued, how long the blend runs, how much to stretch it, and which filtered
 * style renders it. It returns null when no transition fits.
 *
 * ### Fidelity
 *
 * The numeric constants, guards and helper functions below are taken from the
 * Octave decompilation and have been checked against the smali where the
 * fallback Java was unreliable (`k9.smali`). The deep section-scoring
 * heuristics that rank phrase and mix-out candidates are a structured
 * reimplementation of the documented behaviour rather than a branch-for-branch
 * transliteration of the obfuscated bytecode; they are isolated in
 * [chooseIncomingEntry] and [chooseOutgoingSeam] so they can be refined from
 * the original instruction listing without touching the rest.
 *
 * The planner is pure: no Android, no clocks, no I/O.
 *
 * ### Register trace and known divergences
 *
 * An offline register-machine trace of `k9.f` (a small Dalvik interpreter run
 * over the smali) pins the head target expression
 * `r78 = r2 ?: (r41 - r11*r33)`:
 *
 * - `v41` is the duration/end bound: `move-wide/from16 v41, v9` with `v9`
 *   holding `200.0` for a 200 s track.
 * - `v33` is `1.0` (`move-wide/from16 v33, v61`).
 * - `v11` is the h9 window length (`v11 = v31`, and `v31 = h9.b - h9.a`).
 *
 * So the target is `end - window`, which is exactly what this port starts
 * from before applying the phrase/section rules.
 *
 * The remaining divergence is the **incoming cue offset**: the trace shows
 * `startOffsetMs` derived from `v16` (`v80 = v16`, `v16 = v1`), an incoming
 * bar alignment computed from `t0.k(mixIn + 0.001, inDownbeat, inBarLength)`
 * wrapped onto the incoming grid. This port reproduces the alignment shape but
 * not its last constant, so the cue can differ by part of a bar.
 *
 * The renderer's DSP is likewise BitChord's own approximation of Octave's FX
 * rack: the automation data is exact, the effect algorithms are not.
 */
object OctaveAutomixPlanner {

    /** Octave's `canFilter` constant on this path. */
    const val CAN_FILTER = true

    /** Octave's `canRack` constant on this path. */
    const val CAN_RACK = true

    /** Normal tempo-ratio window, `k9.f29109a`. */
    val NORMAL_BOUNDS = OctaveTempoBounds(upper = 1.16, lower = 0.8620689655172414)

    /** Wider window used when beat confidence is good, `k9.f29110b`. */
    val CONFIDENT_BOUNDS = OctaveTempoBounds(upper = 1.21, lower = 0.8264462809917356)

    /** Beat confidence above which the wider tempo window applies. */
    const val WIDE_TEMPO_CONFIDENCE = 0.35

    /** The stretch clamp, in both directions. */
    const val MAX_STRETCH = 1.4142
    const val MIN_STRETCH = 0.7071

    private const val EPSILON = 1e-6
    private const val BAR_EPSILON = 0.2
    private const val FADE_FLOOR = 0.4

    /** The shortest usable remaining window, in seconds. */
    const val MIN_REMAINING = 0.08

    /**
     * Runs the planner.
     *
     * @return the plan, or null when the track is too short, the playhead is
     * past the usable end, or the seek guards refuse.
     */
    fun plan(inputs: OctaveInputs): OctavePlan? {
        val duration = inputs.durationSec
        if (!duration.isFinite() || duration <= 0.0) return null

        val out = inputs.out
        val incoming = inputs.incoming
        val position = inputs.positionSec
        val fadeLimit = min(20.0, duration * 0.25)

        // Where the outgoing song really ends: a long silent tail is skipped,
        // but only when it is worth skipping and within the fade window.
        val appleJoinSpan = if (out?.src == "apple") 0.5 else 4.0
        val silentTail = if (out != null) duration - out.audibleEnd else 0.0
        val endBound = if (
            out != null && silentTail > appleJoinSpan && silentTail <= fadeLimit
        ) {
            out.audibleEnd
        } else {
            duration
        }

        val remaining = duration - position
        if (!remaining.isFinite() || remaining <= MIN_REMAINING) return null

        val passthrough = inputs.outPassthrough || inputs.inPassthrough
        val plannerStyle = resolveStyle(inputs, out)

        return if (inputs.bassSwap) {
            advancedPlan(inputs, out, incoming, endBound, fadeLimit, passthrough, plannerStyle)
        } else {
            simplePlan(inputs, endBound, plannerStyle)
        }
    }

    /** `k9.f` L4d–Lb6: AUTOMATIC is APPLE for Apple-analysed outgoing tracks, LEGACY otherwise. */
    private fun resolveStyle(inputs: OctaveInputs, out: OctaveTrackAnalysis?): OctaveAutomixStyle {
        if (!inputs.bassSwap) return OctaveAutomixStyle.LEGACY
        return when (inputs.automixStyle) {
            OctaveAutomixStyle.AUTOMATIC ->
                if (out?.src == "apple") OctaveAutomixStyle.APPLE else OctaveAutomixStyle.LEGACY
            else -> inputs.automixStyle
        }
    }

    /**
     * The non-bass-swap path: a plain fade sized from [OctaveInputs.baseSeconds].
     *
     * It skips tempo and strategy planning entirely, exactly like the original,
     * and labels itself CROSSFADE (or SEAM for very short fades).
     */
    private fun simplePlan(
        inputs: OctaveInputs,
        endBound: Double,
        plannerStyle: OctaveAutomixStyle,
    ): OctavePlan? {
        val fadeLimit = min(20.0, inputs.durationSec * 0.25)
        if (!(endBound - inputs.baseSeconds).isFinite() || endBound - inputs.baseSeconds <= MIN_REMAINING) {
            return null
        }

        val fade = inputs.baseSeconds.coerceAtMost(fadeLimit).coerceAtLeast(min(FADE_FLOOR, fadeLimit))
        val fireAt = max(0.0, endBound - fade)
        if (fireAt < MIN_REMAINING) return null

        return OctavePlan(
            fadeSeconds = fade.toFloat(),
            bassSwap = inputs.bassSwap,
            beatmatchRatio = null,
            startOffsetMs = 0L,
            filterOut = false,
            pll = null,
            kind = if (inputs.baseSeconds > 0.5) OctaveTransitionKind.CROSSFADE else OctaveTransitionKind.SEAM,
            plannerStyle = plannerStyle,
            usedSectionCue = false,
            appleStyle = null,
            outBarSeconds = inputs.out?.barLength ?: 0.0,
            outBpm = inputs.out?.bpm ?: 0.0,
            inBpm = inputs.incoming?.bpm ?: 0.0,
            seamLaw = OctaveSeamLaw.BEAT_MATCHED,
            entryLaw = OctaveEntryLaw.MIX_IN,
            passthroughBlend = inputs.outPassthrough || inputs.inPassthrough,
            decision = null,
            fireAtSec = fireAt,
        )
    }

    /**
     * The bass-swap path: full tempo, phrase and strategy planning.
     */
    private fun advancedPlan(
        inputs: OctaveInputs,
        out: OctaveTrackAnalysis?,
        incoming: OctaveTrackAnalysis?,
        endBound: Double,
        fadeLimit: Double,
        passthrough: Boolean,
        plannerStyle: OctaveAutomixStyle,
    ): OctavePlan? {
        val position = inputs.positionSec
        val duration = inputs.durationSec

        val outBpm = out?.bpm?.takeIf { it > 0 } ?: inputs.outBpmFeature
        val inBpm = incoming?.bpm?.takeIf { it > 0 } ?: inputs.inBpmFeature

        // Apple plans in authored bars (8 of them, clamped); Octave's own
        // grid is a four-beat loop derived from the tempo.
        val barSeconds = if (plannerStyle == OctaveAutomixStyle.LEGACY) {
            tempoLoop(inputs.baseSeconds, outBpm)
        } else {
            out?.barLength?.takeIf { it > 0 }?.let { clamp(8 * it, 4.0, 18.0) }
                ?: tempoLoop(inputs.baseSeconds, outBpm)
        }

        val minConfidence = min(out?.beatConfidence ?: 0.0, incoming?.beatConfidence ?: 0.0)
        val bounds = if (minConfidence > WIDE_TEMPO_CONFIDENCE) CONFIDENT_BOUNDS else NORMAL_BOUNDS
        val foldedRatio = foldTempoRatio(
            if (outBpm != null && inBpm != null && outBpm > 0 && inBpm > 0) outBpm / inBpm else null,
        )
        val beatmatchRatio = foldedRatio?.takeIf { it in bounds.lower..bounds.upper }

        val keysClash = camelotWeight(out?.camelot, incoming?.camelot) < 0.3
        val ratioForSizing = if (passthrough) null else beatmatchRatio

        // k9.f L299–L2c0, branch for branch: a clashing key with no tempo ratio
        // (and no passthrough) is pulled into 6..9 s; otherwise a missing ratio
        // caps at 3 s, a key clash at 4 s, and a clean matched pair keeps the
        // whole bar window (which is what makes slow or Apple-style mixes
        // long).
        var mixWindow = barSeconds
        if (ratioForSizing == null && keysClash && !passthrough) {
            mixWindow = mixWindow.coerceIn(6.0, 9.0)
        } else if (ratioForSizing == null) {
            mixWindow = min(mixWindow, 3.0)
        } else if (keysClash) {
            mixWindow = min(mixWindow, 4.0)
        }

        val availableSeconds = max(0.0, endBound - position)
        val barsAvailable = barsAvailable(out, incoming, availableSeconds)

        val haveAnalysis = out != null && incoming != null
        val beatLocked = beatmatchRatio != null && haveAnalysis

        val seam = chooseOutgoingSeam(out, duration, endBound, mixWindow, plannerStyle)

        val deadAir = out?.deadAirStart?.let { it > 0.0 } == true
        val quietHeadSmart = (incoming?.loudOnset ?: 0.0) > 7.0

        val args = OctaveArgs(
            beatLocked = beatLocked,
            keysClash = keysClash,
            canFilter = CAN_FILTER,
            canRack = CAN_RACK,
            barsAvailable = barsAvailable,
            deadAir = deadAir,
            haveAnalysis = haveAnalysis,
            secondsAvailable = availableSeconds,
            outGenres = out?.genreIds,
            inGenres = incoming?.genreIds,
            ratio = beatmatchRatio,
            outId = inputs.outId,
            inId = inputs.inId,
            quietHeadSmart = quietHeadSmart,
            outDanceability = out?.danceability,
            inDanceability = incoming?.danceability,
            outAcousticness = out?.acousticness,
            inAcousticness = incoming?.acousticness,
        )
        val decision = OctaveAutomixSelector.select(args)
        val beatMatched = decision.strategy.startsWith("beatMatched")

        // k9.smali L1883–L2030: after the strategy verdict, a Smart Cross-Fade
        // re-anchors on the bar grid, and a pair with neither a tempo ratio nor
        // a bar count is "unlocked" and capped to a short fade.
        val refinedBase = refineSeamForDecision(
            decision = decision,
            out = out,
            duration = duration,
            window = mixWindow,
            preliminary = seam,
            ratio = beatmatchRatio,
            barsAvailable = barsAvailable,
            haveAnalysis = haveAnalysis,
        )

        // k9.smali L5ac–L6c4: with a tempo ratio and a bar-counting style,
        // search the outgoing bars for a phrase-aligned window ending at the
        // fade point. A window starting past 0.75 s and spanning more than
        // half a second becomes an authored exit with its own fade.
        val phaseFactor = tempoPhaseFactor(beatmatchRatio, decision.style)
        val phrase = phraseWindow(
            out = out,
            fadePoint = boundedFadeToBlack(out, duration, 0.0),
            barCount = decision.style.bars ?: 0,
        )?.takeIf { it.start >= 0.75 && it.end > it.start + 0.5 }
        val refined = if (phrase != null) {
            SeamChoice(phrase.end, OctaveSeamLaw.AUTHORED, true)
        } else {
            refinedBase
        }

        // k9.smali L1163–L8d8: the chosen seam law picks how the incoming
        // side is placed (AUTHORED -> salient/phrase, SMART -> loud onset,
        // JOIN -> quiet head), then the beat grid refines it.
        val entryByLaw = entryForSeamLaw(
            law = refined.law,
            incoming = incoming,
            ratio = beatmatchRatio,
            span = mixWindow,
        ) ?: chooseIncomingEntry(incoming, out, position, plannerStyle)
        var entry = refineEntryWithJoinGrid(
            entry = entryByLaw,
            out = out,
            incoming = incoming,
            position = position,
        )

        var fade = mixWindow
        var appleStyle: OctaveStyle? = null
        if (plannerStyle == OctaveAutomixStyle.APPLE && beatMatched) {
            val bars = decision.style.bars
            val candidate = if (bars != null && bars > 0) {
                clamp(bars * barSeconds, 3.0, 24.0)
            } else {
                fade
            }
            // k9.smali L4335–L4352: only keep the authored style when the
            // blend is a real fraction of the maximum and nothing is passed
            // through.
            if (!passthrough && candidate >= 0.6 * fadeLimit) {
                fade = candidate
                appleStyle = decision.style
            }
        }
        if (phrase != null) {
            fade = (phrase.end - phrase.start) / phaseFactor
        }
        if (refined.law == OctaveSeamLaw.UNLOCKED) {
            fade = min(fade, 2.61)
        }

        // The blend has to end before the outgoing track's usable end.
        var fireAt = max(0.0, endBound - fade)
        fireAt = min(fireAt, max(0.0, endBound - MIN_REMAINING))
        fireAt = min(fireAt, refined.position)

        // k9.smali Lc93–Lcb2: with no outgoing analysis and a near-silent
        // output, three seconds of the window are given back.
        if (out == null && inputs.activeLevel < 0.018f) {
            fireAt = max(0.0, fireAt - 3.0)
        }

        // k9.smali Lb50–Lbe3: Octave's own grid re-ranks the exit/entry pair
        // against nearby section starts when the score improves by 0.05.
        refineSeamBySectionEnergy(
            out = out,
            incoming = incoming,
            fireAt = fireAt,
            entry = entry.position,
            duration = duration,
        )?.let { window ->
            fireAt = window.fireAt
            entry = entry.copy(position = window.entry)
        }

        val window = finalizeWindow(
            fireAt = fireAt,
            fade = fade,
            position = position,
            endBound = endBound,
            preview = inputs.preview,
            selfLoop = inputs.selfLoop,
            incomingReady = inputs.incomingReady,
            fadeLimit = fadeLimit,
            phaseFactor = phaseFactor,
        ) ?: return null
        fireAt = window.fireAt
        fade = window.fadeSeconds.toDouble()

        // Seek guards, straight from k9.smali: nothing is planned when the
        // listener is about to jump into the last ten seconds, or when the
        // jump lands after the planned blend begins.
        val seek = inputs.seekTargetSec
        if (seek != null && seek.isFinite()) {
            if (duration - seek < 10.0) return null
            if (seek < fireAt && fireAt < seek + 10.5 - EPSILON) return null
        }

        val outBar = out?.barLength ?: 0.0
        val inBar = incoming?.barLength ?: 0.0
        val outDownbeat = out?.downbeatPhase
        val inDownbeat = incoming?.downbeatPhase
        val outBarMs = (outBar * 1000).toLong()
        val inBarMs = (inBar * 1000).toLong()
        val pll = if (outDownbeat != null && inDownbeat != null && outBarMs > 0 && inBarMs > 0) {
            OctavePllGrid(
                outDownbeatMs = (outDownbeat * 1000).toLong(),
                outBarMs = outBarMs,
                inDownbeatMs = (inDownbeat * 1000).toLong(),
                inBarMs = inBarMs,
            )
        } else {
            null
        }

        return OctavePlan(
            fadeSeconds = fade.toFloat(),
            bassSwap = inputs.bassSwap,
            beatmatchRatio = beatmatchRatio?.toFloat(),
            startOffsetMs = max(0L, (entry.position * 1000.0).toLong()),
            filterOut = decision.style.usesFilter,
            pll = pll,
            kind = if (inputs.bassSwap) OctaveTransitionKind.AUTOMIX else OctaveTransitionKind.CROSSFADE,
            plannerStyle = plannerStyle,
            usedSectionCue = refined.usedSectionCue,
            appleStyle = appleStyle,
            outBarSeconds = out?.barLength ?: 0.0,
            outBpm = out?.bpm ?: 0.0,
            inBpm = incoming?.bpm ?: 0.0,
            // k9.smali L4257: a passthrough blend is labelled as one.
            seamLaw = if (passthrough) OctaveSeamLaw.PASSTHROUGH else refined.law,
            entryLaw = entry.law,
            passthroughBlend = passthrough,
            decision = decision,
            fireAtSec = fireAt,
        )
    }

    // ------------------------------------------------------------------
    // Helpers (Octave's k9.a–k9.e)
    // ------------------------------------------------------------------

    /**
     * `k9.a`: the energy of the section containing [position].
     *
     * Sections are `[start, nextStart)`; when none contains the position the
     * first section's energy is used, and [fallback] when there are none.
     */
    fun sectionEnergy(sections: List<OctaveSection>?, position: Double, fallback: Double): Double {
        if (sections != null) {
            for (index in sections.indices) {
                val start = sections[index].start
                val end = if (index + 1 < sections.size) sections[index + 1].start else Double.POSITIVE_INFINITY
                if (position >= start && position < end) return sections[index].energy
            }
            if (sections.isNotEmpty()) return sections[0].energy
        }
        return fallback
    }

    /**
     * `k9.b`: the fade-to-black bound, clamped by [limit].
     *
     * Null, non-finite or non-positive analysis values fall back to [fallback].
     */
    fun boundedFadeToBlack(analysis: OctaveTrackAnalysis?, limit: Double, fallback: Double): Double {
        val value = analysis?.fadeToBlack
        if (value == null || !value.isFinite() || value <= 0.0) return fallback
        return if (limit.isFinite() && limit > 0.0) min(value, limit) else value
    }

    /**
     * `k9.c`: snaps [position] onto the analysis's downbeat grid.
     *
     * Returns null when the grid is unusable (no bar length above 0.2 s, no
     * downbeat) or when the position lies before the first downbeat.
     */
    fun quantizeToBar(analysis: OctaveTrackAnalysis?, position: Double): Double? {
        if (analysis == null) return null
        val barLength = analysis.barLength ?: return null
        if (barLength <= BAR_EPSILON || !position.isFinite()) return null
        val downbeat = analysis.downbeatPhase ?: return null
        val bars = floor((position + EPSILON - downbeat) / barLength)
        if (bars < 0) return null
        return bars * barLength + downbeat
    }

    /**
     * `k9.d`: a tempo loop length in seconds, `960 / bpm`, clamped to 6..12.
     *
     * Falls back to [fallback] when the tempo is missing or non-positive.
     */
    fun tempoLoop(fallback: Double, bpm: Double?): Double {
        if (bpm == null || bpm <= 0.0) return fallback
        return (960.0 / bpm).coerceIn(6.0, 12.0)
    }

    /**
     * `k9.e`: ranks a candidate seam/entry pair.
     *
     * 60% for matching energies, minus up to 25% and 15% for distance from
     * the anchors, each distance flattened at 15 seconds.
     */
    fun sectionScore(
        outSections: List<OctaveSection>?,
        outPosition: Double,
        inSections: List<OctaveSection>?,
        inPosition: Double,
        outAnchor: Double,
        inAnchor: Double,
        outSection: Double,
        inSection: Double,
    ): Double {
        val outEnergy = sectionEnergy(outSections, outPosition, outSection)
        val inEnergy = sectionEnergy(inSections, inPosition, inSection)
        val energyMatch = 1.0 - abs(outEnergy - inEnergy)
        val outDistance = min(1.0, abs(outPosition - outAnchor) / 15.0)
        val inDistance = min(1.0, abs(inPosition - inAnchor) / 15.0)
        return 0.6 * energyMatch - 0.25 * outDistance - 0.15 * inDistance
    }

    /** The guarded fade window the planner finally returns. */
    internal data class FinalWindow(val fireAt: Double, val fadeSeconds: Float)

    /**
     * The final window guard, `k9.smali` L4180–L4260.
     *
     * A real (non-preview) plan may not be requested before its firing point;
     * a preview may, and is evaluated as if the playhead were already there.
     * The blend must leave more than [MIN_REMAINING] seconds of track, and its
     * length is capped by what is left. Finally, with no staged incoming deck
     * (and outside repeat-one) only an end seam is allowed: more than 0.2 s
     * left is refused, less forces a zero-length fade.
     */
    internal fun finalizeWindow(
        fireAt: Double,
        fade: Double,
        position: Double,
        endBound: Double,
        preview: Boolean,
        selfLoop: Boolean,
        incomingReady: Boolean,
        fadeLimit: Double,
        phaseFactor: Double,
    ): FinalWindow? {
        if (!preview && position < fireAt) return null
        val start = if (preview) max(position, fireAt) else position
        val remaining = endBound - start
        if (!remaining.isFinite() || remaining <= MIN_REMAINING) return null

        var result = min(min(fade, fadeLimit), remaining - 0.05)
        result = max(FADE_FLOOR, result)
        if (!preview && !selfLoop && !incomingReady) {
            if (remaining > 0.2) return null
            result = 0.0
        }
        return FinalWindow(fireAt, result.toFloat())
    }

    /** A re-ranked exit/entry pair, in outgoing-track seconds. */
    internal data class SectionWindow(val fireAt: Double, val entry: Double)

    /**
     * `k9.f` Lb50–Lbe3: Octave's section-energy re-ranking.
     *
     * For the LEGACY grid it collects outgoing and incoming section starts
     * within 15 s of the current pair (skipping the last half-second, the
     * first second, and incoming sections before `leadIn - 2 s`), scores every
     * pair with [sectionScore], and accepts the best only if it beats the
     * current pair by at least 0.05.
     */
    internal fun refineSeamBySectionEnergy(
        out: OctaveTrackAnalysis?,
        incoming: OctaveTrackAnalysis?,
        fireAt: Double,
        entry: Double,
        duration: Double,
    ): SectionWindow? {
        if (out == null || incoming == null) return null
        val outSections = out.sections ?: return null
        val inSections = incoming.sections ?: return null

        fun nearby(sections: List<OctaveSection>, anchor: Double, minimum: Double): List<Double> {
            val result = mutableListOf(anchor)
            for (section in sections) {
                val distance = abs(section.start - anchor)
                if (distance > 15.0) continue
                if (section.start > duration - 0.5) continue
                if (distance < 1.0) continue
                if (section.start < minimum) continue
                result.add(section.start)
            }
            return result
        }

        val outCandidates = nearby(outSections, fireAt, Double.NEGATIVE_INFINITY)
        val inCandidates = nearby(inSections, entry, max(0.0, incoming.leadIn - 2.0))
        val initial = sectionScore(
            outSections, fireAt, inSections, entry, fireAt, entry, fireAt, entry,
        )
        var best = initial
        var bestOut = fireAt
        var bestIn = entry
        for (candidateOut in outCandidates) {
            for (candidateIn in inCandidates) {
                if (candidateOut == fireAt && candidateIn == entry) continue
                val score = sectionScore(
                    outSections, candidateOut,
                    inSections, candidateIn,
                    fireAt, entry,
                    candidateOut, candidateIn,
                )
                if (score > best) {
                    best = score
                    bestOut = candidateOut
                    bestIn = candidateIn
                }
            }
        }
        if (bestOut == fireAt && bestIn == entry) return null
        if (best < initial + 0.05) return null
        return SectionWindow(bestOut, bestIn)
    }

    // ------------------------------------------------------------------
    // Tempo and key
    // ------------------------------------------------------------------

    /**
     * Folds a tempo ratio into the octave around 1 by halving/doubling, so a
     * 174-vs-87 pair still beat-matches.
     */
    fun foldTempoRatio(ratio: Double?): Double? {
        if (ratio == null || !ratio.isFinite() || ratio <= 0.0) return null
        var value = ratio
        while (value > MAX_STRETCH) value /= 2.0
        while (value < MIN_STRETCH) value *= 2.0
        return value
    }

    /**
     * The harmonic weight between two Camelot codes, matching Octave's
     * `t0.r`-based comparison: identical key and ring = 1.0, same number =
     * 0.85, one step = 0.8/0.55 (same/different ring), two steps = 0.45/0.3.
     */
    fun camelotWeight(outKey: String?, inKey: String?): Double {
        val out = parseCamelot(outKey) ?: return 0.3
        val incoming = parseCamelot(inKey) ?: return 0.3
        if (out.number == incoming.number && out.minor == incoming.minor) return 1.0
        if (out.number == incoming.number) return 0.85
        val rawDistance = abs(out.number - incoming.number)
        val distance = min(rawDistance, 12 - rawDistance)
        return when {
            distance == 1 && out.minor == incoming.minor -> 0.8
            distance == 1 -> 0.55
            distance == 2 && out.minor == incoming.minor -> 0.45
            else -> 0.3
        }
    }

    private data class Camelot(val number: Int, val minor: Boolean)

    private fun parseCamelot(code: String?): Camelot? {
        if (code.isNullOrBlank()) return null
        val trimmed = code.trim().uppercase()
        val ring = trimmed.last()
        if (ring != 'A' && ring != 'B') return null
        val number = trimmed.dropLast(1).toIntOrNull() ?: return null
        if (number !in 1..12) return null
        return Camelot(number, minor = ring == 'A')
    }

    // ------------------------------------------------------------------
    // Seam and entry selection
    // ------------------------------------------------------------------

    internal data class EntryChoice(val position: Double, val law: OctaveEntryLaw)
    internal data class SeamChoice(val position: Double, val law: OctaveSeamLaw, val usedSectionCue: Boolean)

    /** `t0.s`: the fraction of the way through a repeating span. */
    private fun phaseFraction(position: Double, from: Double, span: Double): Double {
        if (span <= 0.0) return 0.0
        var delta = (position - from) % span
        if (delta < 0.0) delta += span
        return delta / span
    }

    /** `t0.k`: the first grid line at or after [value]. */
    private fun ceilToGrid(value: Double, from: Double, span: Double): Double =
        if (span <= 0.0) value
        else max(0.0, kotlin.math.ceil((value - from) / span)) * span + from

    /**
     * Where the incoming track is cued in.
     *
     * Apple style phase-aligns the incoming bar to the next outgoing downbeat
     * (`k9.f` L94d–L979): the entry is the first incoming bar line at or
     * after the mix-in point, pulled back by the time left in the outgoing
     * bar, then wrapped forward by whole incoming bars until it is no earlier
     * than the mix-in point. Octave's own grid snaps the mix-in to the nearest
     * phrase head instead.
     */
    internal fun chooseIncomingEntry(
        incoming: OctaveTrackAnalysis?,
        outgoing: OctaveTrackAnalysis?,
        position: Double,
        style: OctaveAutomixStyle,
    ): EntryChoice {
        if (incoming == null) return EntryChoice(0.0, OctaveEntryLaw.MIX_IN)
        val mixIn = incoming.mixInPoint?.takeIf { it > 0.0 } ?: incoming.leadIn
        if (style == OctaveAutomixStyle.APPLE) {
            val outBar = outgoing?.barLength ?: 0.0
            val outDownbeat = outgoing?.downbeatPhase
            val inBar = incoming.barLength ?: 0.0
            val inDownbeat = incoming.downbeatPhase
            if (outBar > BAR_EPSILON && outDownbeat != null && inBar > BAR_EPSILON && inDownbeat != null) {
                val toNextOutDownbeat = (1.0 - phaseFraction(position, outDownbeat, outBar)) * outBar
                var entry = ceilToGrid(mixIn + 0.001, inDownbeat, inBar) - toNextOutDownbeat
                while (entry < mixIn - 0.001) entry += inBar
                return EntryChoice(max(0.0, entry), OctaveEntryLaw.MIX_IN)
            }
            return EntryChoice(max(0.0, mixIn), OctaveEntryLaw.MIX_IN)
        }

        val bar = incoming.barLength?.takeIf { it > BAR_EPSILON }
            ?: ((60.0 / incoming.bpm) * 4.0).takeIf { incoming.bpm > 0 }
            ?: return EntryChoice(max(0.0, mixIn), OctaveEntryLaw.MIX_IN)
        val phraseBars = incoming.phraseBars ?: 8
        val phase = incoming.phrasePhase ?: incoming.downbeatPhase ?: 0.0
        val phrase = phraseBars * bar
        if (phrase <= 0) return EntryChoice(max(0.0, mixIn), OctaveEntryLaw.MIX_IN)
        val snapped = phase + floor((mixIn - phase) / phrase + 0.5) * phrase
        return if (snapped in 0.0..mixIn) {
            EntryChoice(snapped, OctaveEntryLaw.PHRASE_HEAD)
        } else {
            EntryChoice(max(0.0, mixIn), OctaveEntryLaw.MIX_IN)
        }
    }

    /**
     * The incoming placement chosen by the seam law, `k9.f` L1163.
     *
     * The original switches on the seam law's ordinal: `JOIN` reads the quiet
     * head, `SMART` the loud onset, `AUTHORED` the salient/phrase window.
     * Null for the other laws, which keep whatever entry the style produced.
     */
    internal fun entryForSeamLaw(
        law: OctaveSeamLaw,
        incoming: OctaveTrackAnalysis?,
        ratio: Double?,
        span: Double,
    ): EntryChoice? = when (law) {
        OctaveSeamLaw.JOIN -> quietHeadJoinEntry(incoming)
        OctaveSeamLaw.SMART -> smartEarlyEntry(incoming)
        OctaveSeamLaw.AUTHORED -> salientPhraseEntry(incoming, ratio, span)
        else -> null
    }

    /**
     * `x8.a`: whether [point] sits on a trusted phrase boundary.
     *
     * A phrase within 0.06 s counts, unless its stored score says the phrase
     * is weak (800 or more).
     */
    internal fun analysisPointOnPhrase(analysis: OctaveTrackAnalysis, point: Double): Boolean {
        val phrases = analysis.phrases ?: return false
        val scores = analysis.phraseScores
        phrases.forEachIndexed { index, phrase ->
            if (abs(phrase - point) <= 0.06) {
                return scores == null || index >= scores.size || scores[index] < 800
            }
        }
        return false
    }

    /**
     * `k9.f` L723–L810: the salient/phrase entry ranking for an authored seam.
     *
     * The search window is `((ratio ?: 1) + 1) * span / 2`. A salient point is
     * preferred when it is on a trusted phrase, inside `(0, 55]`, and at least
     * the window plus 0.01 s past the head; otherwise the first trusted phrase
     * head inside `[window - 0.01, window + 55]` wins, and finally the plain
     * mix-in point.
     */
    internal fun salientPhraseEntry(
        incoming: OctaveTrackAnalysis?,
        ratio: Double?,
        span: Double,
    ): EntryChoice {
        if (incoming == null) return EntryChoice(0.0, OctaveEntryLaw.MIX_IN)
        val mixIn = max(0.0, incoming.mixInPoint ?: incoming.leadIn)
        val window = ((ratio ?: 1.0) + 1.0) * span / 2.0
        if (!window.isFinite() || window <= 0.0) return EntryChoice(mixIn, OctaveEntryLaw.MIX_IN)

        val leadIn = incoming.leadIn
        val salient = incoming.salientPoint
        val phrases = incoming.phrases
        val salientOk = phrases == null ||
            (salient != null && analysisPointOnPhrase(incoming, salient))
        if (salient != null && salient.isFinite() && salient > 0.0 && salient <= 55.0 &&
            salientOk && salient > window + leadIn + 0.01
        ) {
            return EntryChoice(max(leadIn, salient - window), OctaveEntryLaw.SALIENT)
        }
        if (phrases != null) {
            val found = phrases.firstOrNull { phrase ->
                analysisPointOnPhrase(incoming, phrase) &&
                    phrase - window >= leadIn - 0.01 &&
                    phrase - window <= 55.0
            }
            if (found != null) {
                return EntryChoice(max(leadIn, found - window), OctaveEntryLaw.PHRASE_HEAD)
            }
        }
        return EntryChoice(mixIn, OctaveEntryLaw.MIX_IN)
    }

    /**
     * `k9.f` L893–L8d8: the quiet-head JOIN entry.
     *
     * A head peaking at or below -40 dBFS with a real lead-in is cued at most
     * three seconds in; anything else leaves the entry alone.
     */
    internal fun quietHeadJoinEntry(incoming: OctaveTrackAnalysis?): EntryChoice? {
        if (incoming == null) return null
        val peak = incoming.leadInPeakDb ?: return null
        if (!peak.isFinite() || peak > -40.0) return null
        if (incoming.leadIn <= 0.05) return null
        return EntryChoice(min(incoming.leadIn, 3.0), OctaveEntryLaw.JOIN)
    }

    /**
     * `k9.f` L81b–L887: the loud-onset SMART_EARLY entry.
     *
     * When the incoming track's loud onset is known and bar-quantizable, cue
     * at the later of the mix-in point and that onset, so the incoming track
     * arrives just as it gets loud. Null when there is no usable onset.
     */
    internal fun smartEarlyEntry(incoming: OctaveTrackAnalysis?): EntryChoice? {
        if (incoming == null) return null
        val mixIn = max(0.0, incoming.mixInPoint ?: incoming.leadIn)
        val loud = incoming.loudOnset ?: return null
        if (!loud.isFinite() || loud <= 0.0 || loud > 55.0) return null
        val quantized = quantizeToBar(incoming, loud) ?: return null
        if (quantized <= 0.5) return null
        return EntryChoice(max(mixIn, quantized), OctaveEntryLaw.SMART_EARLY)
    }

    /**
     * `k9.f` L984–L9dd: the beat-grid JOIN entry.
     *
     * With both tempi and both beat confidences above 0.15, the incoming
     * track's first beat at or after its entry point is pulled back by the
     * time left in the outgoing beat, then wrapped forward by whole incoming
     * beats until it is no earlier than that entry. An entry already chosen
     * from authored phrase data is left alone.
     *
     * The original anchors this on the incoming track's lead-in, which cues
     * the song at its very beginning no matter where the planner said it
     * should be mixed in. BitChord anchors on [EntryChoice.position] instead
     * (falling back to the lead-in when no entry was found), so the beat grid
     * still aligns the incoming downbeat to the outgoing one but the blend
     * enters at the analyzed mix-in point rather than restarting the track.
     */
    internal fun refineEntryWithJoinGrid(
        entry: EntryChoice,
        out: OctaveTrackAnalysis?,
        incoming: OctaveTrackAnalysis?,
        position: Double,
    ): EntryChoice {
        // Authored placements already sit on the phrase grid.
        if (entry.law == OctaveEntryLaw.PHRASE_HEAD || entry.law == OctaveEntryLaw.SALIENT) return entry
        if (out == null || incoming == null) return entry
        if (out.bpm <= 0.0 || incoming.bpm <= 0.0) return entry
        if (out.beatConfidence <= 0.15 || incoming.beatConfidence <= 0.15) return entry

        val outBeat = 60.0 / out.bpm
        val inBeat = 60.0 / incoming.bpm
        val phase = phaseFraction(position, out.beatPhase, outBeat)
        val anchor = entry.position.takeIf { it > 0.0 } ?: incoming.leadIn
        var joined = ceilToGrid(anchor + 0.001, incoming.beatPhase, inBeat) -
            (1.0 - phase) * outBeat
        while (joined < anchor - 0.001) joined += inBeat
        return EntryChoice(max(0.0, joined), OctaveEntryLaw.JOIN)
    }

    /**
     * Where the outgoing track leaves.
     *
     * Apple style uses the authored exit evidence (`k9.f` L46f–L50a): the
     * seam sits 1.34 s to 4.86 s before the end, anchored on the dead-air
     * start or the half-second-quantized fade-to-black. Without that evidence
     * it falls back to the outgoing downbeat grid. Octave's own style snaps to
     * the phrase grid (`k9.f` Lc46–Lc85), allowing a snap only within two bars
     * of the quantized target.
     */
    internal fun chooseOutgoingSeam(
        out: OctaveTrackAnalysis?,
        duration: Double,
        endBound: Double,
        window: Double,
        style: OctaveAutomixStyle,
    ): SeamChoice {
        var target = max(0.0, endBound - window)
        // The original starts from BEAT_MATCHED and only moves off it when a
        // window is found; no outgoing analysis leaves it there.
        if (out == null) return SeamChoice(target, OctaveSeamLaw.BEAT_MATCHED, false)

        if (style == OctaveAutomixStyle.APPLE) {
            val deadAir = out.deadAirStart
            val fadeToBlack = out.fadeToBlack
            val exit = when {
                deadAir != null && deadAir.isFinite() && deadAir > 0.0 && deadAir < duration -> deadAir
                fadeToBlack != null && fadeToBlack.isFinite() && fadeToBlack > 0.0 ->
                    max(0.0, min(kotlin.math.round(fadeToBlack * 2.0) / 2.0, duration))
                else -> null
            }
            if (exit != null) {
                val gap = clamp(max(1.34, duration - exit), 1.34, 4.86)
                val seam = max(0.0, duration - gap)
                return SeamChoice(
                    min(seam, max(0.0, endBound - MIN_REMAINING)),
                    OctaveSeamLaw.JOIN,
                    false,
                )
            }
            val quantized = quantizeToBar(out, target)
            if (quantized != null && quantized <= endBound - MIN_REMAINING) {
                target = quantized
            } else {
                // k9.smali L553–L57f: with no bar to land on, the window is
                // clamped to 3.66..7.29 s before the end.
                target = max(0.0, duration - window.coerceIn(3.66, 7.29))
            }
            return SeamChoice(
                min(target, max(0.0, endBound - MIN_REMAINING)),
                OctaveSeamLaw.SMART,
                false,
            )
        }

        val bar = out.barLength?.takeIf { it > BAR_EPSILON }
        val downbeat = out.downbeatPhase
        if (bar != null && downbeat != null) {
            val quantized = floor((target - downbeat) / bar) * bar + downbeat
            val phraseBars = out.phraseBars ?: 8
            val phrasePhase = out.phrasePhase ?: downbeat
            if (phraseBars > 0) {
                val phraseLength = phraseBars * bar
                val index = max(0.0, floor((quantized - phrasePhase) / phraseLength))
                val snapped = index * phraseLength + phrasePhase
                val distance = abs(snapped - quantized)
                if (distance <= 2.0 * bar + 0.05 && snapped >= 0.0 && snapped <= endBound - 0.5) {
                    target = snapped
                }
            }
        }
        return SeamChoice(
            min(target, max(0.0, endBound - MIN_REMAINING)),
            OctaveSeamLaw.BEAT_MATCHED,
            false,
        )
    }

    /**
     * The tempo-phase factor from `k9.smali` L5ac: `(1 / ratio + 1) / 2` when
     * a ratio exists and the style retimes, else 1.
     */
    internal fun tempoPhaseFactor(ratio: Double?, style: OctaveStyle?): Double {
        if (ratio == null || ratio <= 0.0 || style?.usesTempoAutomation != true) return 1.0
        return (1.0 / ratio + 1.0) / 2.0
    }

    /** A phrase-aligned window of [span] bars, in outgoing-track seconds. */
    internal data class PhraseWindow(val start: Double, val end: Double, val phraseBackoff: Int)

    /**
     * Octave's phrase-window search, `k9.smali` L5cb–L6c4.
     *
     * Takes the last outgoing bar at or before [fadePoint], walks [barCount]
     * bars back, and then pulls the start back up to three bars further to land
     * on a phrase boundary (within 0.03 s) when the analysis has phrases.
     *
     * Returns null without a bar list, a positive bar count, or enough bars.
     */
    internal fun phraseWindow(
        out: OctaveTrackAnalysis?,
        fadePoint: Double,
        barCount: Int,
    ): PhraseWindow? {
        if (out == null || barCount <= 0 || !fadePoint.isFinite()) return null
        val bars = out.bars ?: return null
        if (bars.size <= barCount) return null

        var lastBar = -1
        for (index in bars.indices.reversed()) {
            if (bars[index] <= fadePoint + EPSILON) {
                lastBar = index
                break
            }
        }
        if (lastBar < barCount) return null

        val target = lastBar - barCount
        var startIndex = target
        val phrases = out.phrases
        if (!phrases.isNullOrEmpty()) {
            var back = 0
            while (true) {
                val candidate = target - back
                if (candidate < 0) break
                val bar = bars[candidate]
                if (phrases.any { abs(it - bar) < 0.03 }) {
                    startIndex = candidate
                    break
                }
                if (back == 3) break
                back++
            }
        }
        return PhraseWindow(bars[startIndex], bars[startIndex + barCount], target - startIndex)
    }

    /**
     * The post-verdict seam refinement, `k9.smali` L1883–L2030.
     *
     * A Smart Cross-Fade re-anchors on the outgoing bar grid: the quantized
     * fade-to-black when it lands inside `(0.5, duration - window)`, otherwise
     * a seam 3.66–7.29 s before the end. A pair with neither a tempo ratio nor
     * a bar count is "unlocked" and keeps a short fade. Everything else keeps
     * the preliminary seam.
     */
    private fun refineSeamForDecision(
        decision: OctaveDecision,
        out: OctaveTrackAnalysis?,
        duration: Double,
        window: Double,
        preliminary: SeamChoice,
        ratio: Double?,
        barsAvailable: Int,
        haveAnalysis: Boolean,
    ): SeamChoice {
        if (decision.strategy == "smartCrossFade") {
            val exit = boundedFadeToBlack(out, duration, 0.0)
            val quantized = quantizeToBar(out, exit)
            return if (quantized != null && quantized > 0.5 && quantized < duration - window) {
                SeamChoice(quantized, OctaveSeamLaw.SMART, false)
            } else {
                SeamChoice(
                    max(0.0, duration - window.coerceIn(3.66, 7.29)),
                    OctaveSeamLaw.SMART,
                    false,
                )
            }
        }
        // "Unlocked" needs a pair to lock onto: with no analysis there is no
        // beat grid to lose, and the final window alone sizes the fade.
        if (ratio == null && barsAvailable == 0 && haveAnalysis) {
            return preliminary.copy(law = OctaveSeamLaw.UNLOCKED)
        }
        return preliminary
    }

    /**
     * How many outgoing bars fit before the mix has to end.
     *
     * Matches `k9.f`: at most 24 seconds of runway after the outgoing lead-in
     * and the incoming track's head, divided by the outgoing bar length. No
     * bar length means no bar count.
     */
    private fun barsAvailable(
        out: OctaveTrackAnalysis?,
        incoming: OctaveTrackAnalysis?,
        availableSeconds: Double,
    ): Int {
        val bar = out?.barLength?.takeIf { it > BAR_EPSILON } ?: return 0
        var runway = max(0.0, availableSeconds - (out.leadIn))
        if (incoming != null) {
            val incomingStart = max(0.0, incoming.mixInPoint ?: incoming.leadIn)
            val incomingRoom = max(0.0, incoming.audibleEnd - incomingStart)
            runway = min(runway, incomingRoom)
        }
        runway = min(runway, 24.0)
        return (runway / bar).toInt()
    }

    private fun clamp(value: Double, minValue: Double, maxValue: Double): Double =
        max(minValue, min(maxValue, value))
}

/** A tempo-ratio acceptance window: [lower] .. [upper]. */
data class OctaveTempoBounds(val upper: Double, val lower: Double)
