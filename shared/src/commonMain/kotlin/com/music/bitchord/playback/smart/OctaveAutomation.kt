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

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Octave's style-automation model and evaluator.
 *
 * A style is a pair of automation programs. Each program is a list of
 * instructions, each instruction a list of parameter automations with their
 * own time window. Times are relative: an automation's window is a fraction
 * of its instruction's span (plus an offset), and an instruction's window is
 * a fraction of the whole fade (plus an offset). That is Octave's `ATime`
 * (`x9.l`) applied at two levels, exactly as its `t0.h` flattens it.
 *
 * Evaluation mirrors Octave's `t0.C`: a track is a sorted list of segments;
 * before the first segment the first `from` holds, inside a segment the
 * automation's curve interpolates `from`→`to`, and between segments the last
 * `to` holds.
 */

/** The seven core parameters Octave automates directly on a deck. */
enum class OctaveParam { OUT_GAIN, PLAYER_GAIN, TS_RATE, LP_CUTOFF, HP_CUTOFF, LP_RESO, HP_RESO }

/** A normalized 0..1 shaping curve. */
sealed interface OctaveCurve {
    /** `x9.p`: identity. */
    data object Linear : OctaveCurve

    /** `x9.n`: `1 - (1 - t)^power`. */
    data class EaseIn(val power: Double) : OctaveCurve

    /** `x9.o`: `t^power`. */
    data class EaseOut(val power: Double) : OctaveCurve

    /**
     * `x9.y`: the tempo-aware curve used by rack parameters only.
     * `0` maps BPM to seconds, `1` is identity, `2` additionally divides by a
     * reference. Core parameters never use it.
     */
    data class Y(val index: Int) : OctaveCurve

    /** `x9.z`: a constant. */
    data class Const(val value: Double) : OctaveCurve
}

/** `ATime(relative, offset)`: a fraction of a span plus a fixed offset. */
data class OctaveTime(val relative: Double, val offset: Double) {
    fun at(span: Double): Double = relative * span + offset
}

/** One core parameter automation inside an instruction. */
data class OctaveAutomation(
    val param: OctaveParam,
    val from: Double,
    val to: Double,
    val curve: OctaveCurve,
    val start: OctaveTime,
    val end: OctaveTime,
)

/** One instruction: a group of core automations over a shared time window. */
data class OctaveInstruction(
    val automations: List<OctaveAutomation>,
    val start: OctaveTime,
    val end: OctaveTime,
)

/** One FX-rack parameter automation inside a rack instruction. */
data class OctaveRackAutomation(
    val param: String,
    val from: OctaveCurve,
    val to: OctaveCurve,
    val curve: OctaveCurve,
    val start: OctaveTime,
    val end: OctaveTime,
)

/** One rack instruction: a group of FX automations over a shared time window. */
data class OctaveRackInstruction(
    val automations: List<OctaveRackAutomation>,
    val start: OctaveTime,
    val end: OctaveTime,
)

/** A full render style: both sides' automation plus both sides' FX racks. */
data class OctaveStyleData(
    val id: Int,
    val name: String,
    val bars: Int?,
    val outgoing: List<OctaveInstruction>,
    val incoming: List<OctaveInstruction>,
    val rackOutgoing: List<OctaveRackInstruction>,
    val rackIncoming: List<OctaveRackInstruction>,
)

/** The core parameter values one side of a style reaches at one progress. */
data class OctaveSideValues(
    val outGain: Double = 1.0,
    val playerGain: Double = 1.0,
    val tempoRate: Double = 1.0,
    val lowPassHz: Double = 22000.0,
    val highPassHz: Double = 10.0,
    val lowResonance: Double = 0.0,
    val highResonance: Double = 0.0,
)

/**
 * The rack parameters BitChord's processor cannot render, each with the
 * reason. It is empty now: every catalog parameter has a DSP path. The map
 * stays as the explicit contract [rackSupport] is tested against, so a future
 * gap has to be declared here rather than silently ignored.
 */
val DOCUMENTED_UNSUPPORTED_RACK_PARAMETERS: Map<String, String> = emptyMap()

/** How BitChord's renderer can use one Octave rack parameter. */
enum class OctaveRackSupport {
    /** Applied by the audio processor's DSP. */
    RENDERED,

    /** Applied through the core LP/HP filter values, not the rack stage. */
    FOLDED_INTO_FILTERS,

    /** Carried as data: BitChord has no matching effect yet. */
    DATA_ONLY,
}

/**
 * The parameters BitChord's `TransitionFilterProcessor.applyRack` drives.
 *
 * Kept as data in the shared module so a test can prove which rack parameters
 * are audible and which are documented gaps.
 */
val RENDERED_RACK_PARAMETERS: Set<String> = setOf(
    "GATER_ON", "GATER_RATE", "GATER_DEPTH", "GATER_PW", "GATER_NOISE_LEVEL", "GATER_NOISE_CUTOFF",
    "REPEATER_ON", "REPEATER_RATE", "REPEATER_MIX",
    "FLANGER_ON", "FLANGER_RATE", "FLANGER_MIX", "FLANGER_FEEDBACK", "FLANGER_DEPTH", "FLANGER_CENTER",
    "PHASER_ON", "PHASER_RATE", "PHASER_FEEDBACK", "PHASER_MIX", "LFO_PHASE_SYNC",
    "REVERB_ON", "REVERB_TIME", "REVERB_SEND", "REVERB_DRY", "REVERB_WET", "FX_REVERB_DRY_WET",
    "FX_REVERB_HF_DECAY", "FX_REVERB_LF_DECAY", "FX_REVERB_MIN_DELAY",
    "FX_DELAY_TIME", "FX_DELAY_FEEDBACK", "FX_DELAY_LP_CUTOFF", "FX_DELAY_DRY_WET",
    "FX_MIXER_WET", "FX_MIXER_DRY", "SEND_MIXER_GAIN",
    "BEATS_PER_MINUTE", "DELAY_ON", "DELAY_RATE", "DELAY_LEVEL", "DELAY_FEEDBACK",
)

/**
 * Classifies every rack parameter this style's programs mention.
 *
 * `FILTER_*` parameters feed [effectiveValuesAt]'s LP/HP fold rather than the
 * rack stage; anything else not in [RENDERED_RACK_PARAMETERS] is a documented
 * gap, carried exactly but not heard.
 */
fun OctaveStyleData.rackSupport(): Map<String, OctaveRackSupport> {
    val parameters = (rackOutgoing + rackIncoming)
        .flatMap { it.automations }
        .map { it.param }
        .toSet()
    return parameters.associateWith { parameter ->
        when {
            parameter.startsWith("FILTER_") -> OctaveRackSupport.FOLDED_INTO_FILTERS
            parameter in RENDERED_RACK_PARAMETERS -> OctaveRackSupport.RENDERED
            else -> OctaveRackSupport.DATA_ONLY
        }
    }
}

/** Whether either side's core program drives a low- or high-pass cutoff. */
val OctaveStyleData.usesFilterAutomation: Boolean
    get() {
        val core = (outgoing + incoming).flatMap { it.automations }
        if (core.any { it.param == OctaveParam.LP_CUTOFF || it.param == OctaveParam.HP_CUTOFF }) return true
        val rack = (rackOutgoing + rackIncoming).flatMap { it.automations }
        return rack.any { it.param == "FILTER_A_ON" || it.param == "FILTER_B_ON" }
    }

/** Whether either side's core program automates the tempo rate away from 1. */
val OctaveStyleData.usesTempoAutomation: Boolean
    get() = (outgoing + incoming)
        .flatMap { it.automations }
        .any { it.param == OctaveParam.TS_RATE && (it.from != 1.0 || it.to != 1.0) }

private data class OctaveSegment(
    val start: Double,
    val end: Double,
    val from: Double,
    val to: Double,
    val curve: OctaveCurve,
)

private data class OctaveRackSegment(
    val start: Double,
    val end: Double,
    val from: OctaveCurve,
    val to: OctaveCurve,
    val curve: OctaveCurve,
)

/**
 * Evaluates one side of this style at [progress] (0..1) across [fadeSeconds].
 *
 * @param incoming true for the incoming side's program, false for outgoing.
 */
fun OctaveStyleData.valuesAt(
    progress: Double,
    fadeSeconds: Double,
    incoming: Boolean,
): OctaveSideValues {
    val fade = max(0.05, fadeSeconds)
    val instructions = if (incoming) this.incoming else outgoing
    val time = progress.coerceIn(0.0, 1.0) * fade

    val tracks = HashMap<OctaveParam, MutableList<OctaveSegment>>()
    for (instruction in instructions) {
        val instructionStart = instruction.start.at(fade)
        val instructionSpan = max(0.0, instruction.end.at(fade) - instructionStart)
        for (automation in instruction.automations) {
            val start = automation.start.at(instructionSpan) + instructionStart
            val end = max(automation.end.at(instructionSpan) + instructionStart, start)
            tracks.getOrPut(automation.param) { mutableListOf() }
                .add(OctaveSegment(start, end, automation.from, automation.to, automation.curve))
        }
    }

    fun track(param: OctaveParam, neutral: Double): Double {
        val segments = tracks[param]?.sortedBy { it.start } ?: return neutral
        return sample(segments, time, neutral)
    }

    return OctaveSideValues(
        outGain = track(OctaveParam.OUT_GAIN, 1.0),
        playerGain = track(OctaveParam.PLAYER_GAIN, 1.0),
        tempoRate = track(OctaveParam.TS_RATE, 1.0),
        lowPassHz = track(OctaveParam.LP_CUTOFF, 22000.0),
        highPassHz = track(OctaveParam.HP_CUTOFF, 10.0),
        lowResonance = track(OctaveParam.LP_RESO, 0.0),
        highResonance = track(OctaveParam.HP_RESO, 0.0),
    )
}

/**
 * Evaluates one side's FX-rack program at [progress], keyed by the rack
 * parameter name (`FILTER_A_CUTOFF`, `DELAY_ON`, `REVERB_SEND`, …).
 *
 * Uses the same `t0.h`/`t0.C` flattening as [valuesAt]. Rack curves are mostly
 * constants; the tempo curves (`Y`) are resolved as tempo mappings where the
 * original did, and as identity otherwise.
 */
fun OctaveStyleData.rackValuesAt(
    progress: Double,
    fadeSeconds: Double,
    incoming: Boolean,
): Map<String, Double> {
    val fade = max(0.05, fadeSeconds)
    val instructions = if (incoming) rackIncoming else rackOutgoing
    val time = progress.coerceIn(0.0, 1.0) * fade

    val tracks = HashMap<String, MutableList<OctaveRackSegment>>()
    for (instruction in instructions) {
        val instructionStart = instruction.start.at(fade)
        val instructionSpan = max(0.0, instruction.end.at(fade) - instructionStart)
        for (automation in instruction.automations) {
            val start = automation.start.at(instructionSpan) + instructionStart
            val end = max(automation.end.at(instructionSpan) + instructionStart, start)
            tracks.getOrPut(automation.param) { mutableListOf() }
                .add(OctaveRackSegment(start, end, automation.from, automation.to, automation.curve))
        }
    }
    return tracks.mapValues { (_, segments) -> sampleRack(segments.sortedBy { it.start }, time) }
}

/**
 * The core values with the rack's filter switches folded in.
 *
 * A rack filter that is on contributes its cutoff to the low-pass stage when
 * its type is `0` and to the high-pass stage when it is `1` (the mapping the
 * catalog's values imply: the closing filters carry type 0, the opening ones
 * type 1). The other rack effects are carried as data: BitChord's processor
 * has no reverb, repeater, gater or flanger to drive yet.
 */
fun OctaveStyleData.effectiveValuesAt(
    progress: Double,
    fadeSeconds: Double,
    incoming: Boolean,
): OctaveSideValues {
    val core = valuesAt(progress, fadeSeconds, incoming)
    val rack = rackValuesAt(progress, fadeSeconds, incoming)
    var lowPass = core.lowPassHz
    var highPass = core.highPassHz

    fun fold(onKey: String, cutoffKey: String, typeKey: String) {
        if ((rack[onKey] ?: 0.0) <= 0.5) return
        val cutoff = rack[cutoffKey] ?: return
        if ((rack[typeKey] ?: 0.0) >= 0.5) {
            highPass = max(highPass, cutoff)
        } else {
            lowPass = min(lowPass, cutoff)
        }
    }
    fold("FILTER_A_ON", "FILTER_A_CUTOFF", "FILTER_A_TYPE")
    fold("FILTER_B_ON", "FILTER_B_CUTOFF", "FILTER_B_TYPE")

    return core.copy(
        lowPassHz = lowPass.coerceAtLeast(10.0),
        highPassHz = highPass.coerceAtMost(24000.0),
    )
}

private fun rackEndpoint(curve: OctaveCurve, t: Double): Double = when (curve) {
    is OctaveCurve.Const -> curve.value
    is OctaveCurve.Y -> when (curve.index) {
        0, 2 -> if (t > 0.0) 60.0 / t else 0.5
        else -> t
    }
    else -> curveValue(curve, t)
}

/** Octave's `t0.C` over one rack parameter's sorted segments. */
private fun sampleRack(segments: List<OctaveRackSegment>, time: Double): Double {
    if (segments.isEmpty()) return 0.0
    var current = rackEndpoint(segments.first().from, time)
    if (time <= segments.first().start) return current
    for (segment in segments) {
        if (time < segment.start) break
        if (time < segment.end) {
            val span = segment.end - segment.start
            val local = if (span > 0.0) (time - segment.start) / span else 1.0
            val from = rackEndpoint(segment.from, local)
            val to = rackEndpoint(segment.to, local)
            return curveValue(segment.curve, local) * (to - from) + from
        }
        current = rackEndpoint(segment.to, time)
    }
    return current
}

/** Octave's `t0.C` over one parameter's sorted segments. */
private fun sample(segments: List<OctaveSegment>, time: Double, neutral: Double): Double {
    if (segments.isEmpty()) return neutral
    var current = segments.first().from
    if (time <= segments.first().start) return current
    for (segment in segments) {
        if (time < segment.start) break
        if (time < segment.end) {
            val span = segment.end - segment.start
            val local = if (span > 0.0) (time - segment.start) / span else 1.0
            return curveValue(segment.curve, local) * (segment.to - segment.from) + segment.from
        }
        current = segment.to
    }
    return current
}

/**
 * Samples a curve at [t].
 *
 * `Y` has no normalized form (it is a tempo mapping, used only by rack
 * parameters), so it evaluates as identity here; rack values are carried as
 * data until the FX rack itself is ported.
 */
private fun curveValue(curve: OctaveCurve, t: Double): Double = when (curve) {
    OctaveCurve.Linear -> t
    is OctaveCurve.EaseIn -> 1.0 - (1.0 - t).pow(curve.power)
    is OctaveCurve.EaseOut -> t.pow(curve.power)
    is OctaveCurve.Y -> t
    is OctaveCurve.Const -> curve.value
}
