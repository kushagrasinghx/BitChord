/*
 * BitChord: Automix's transition styles, as data. Each style is a set of lanes
 * (gain, the three EQ bands, the filter cutoffs, the echo send) for the
 * outgoing and the incoming track, each lane a few keyframes over the blend's
 * 0..1 progress. One renderer plays any of them (CrossfadeController), so a new
 * style is a new entry here, not new playback code.
 *
 * Ported from the desktop player's playback/automix/engine/styles.ts, so the
 * phone and the desktop mix a pair the same way.
 *
 * Copyright (C) 2026 Kushagra Singh
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 */

package com.music.bitchord.playback.smart

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

enum class MixStyleId(val id: String) {
    SEAM("seam"),
    CROSSFADE("crossfade"),
    SOFT_LANDING("soft-landing"),
    FILTER_HANDOVER("filter-handover"),
    ECHO_OUT("echo-out"),
    BASS_SWAP("bass-swap"),
    FILTER_SWEEP("filter-sweep"),
    EARLY_HANDOVER("early-handover"),
    QUICK_SWAP("quick-swap"),
    BEAT_ECHO_OUT("beat-echo-out"),
    ;

    companion object {
        fun of(id: String): MixStyleId? = entries.firstOrNull { it.id == id }
    }
}

/**
 * What a lane drives: the fader (0..1), the EQ bands (dB), the high-pass and
 * low-pass cutoffs (Hz), the echo send (0..1).
 */
enum class MixLane { GAIN, LOW, MID, HIGH, HP, LP, ECHO }

/** How a lane travels from the previous key to this one. */
enum class MixEase { LINEAR, IN, OUT, COS, SIN }

/** One keyframe: [value] at blend progress [at] (0..1), reached from the key before along [ease]. */
data class MixKey(val at: Double, val value: Double, val ease: MixEase = MixEase.LINEAR)

data class MixStyle(
    val id: MixStyleId,
    /** What the stats line calls it. */
    val name: String,
    /** Needs both songs on one tempo: the incoming track is stretched onto the outgoing one. */
    val beatMatched: Boolean,
    /** Placed on the outgoing song's bars (needs its beat grid at the end), beat-matched or not. */
    val onGrid: Boolean,
    /** The blend's length in outgoing bars (on-grid styles), at most; shortened to fit. */
    val bars: Int?,
    /** The fewest bars it still works in; below it the planner substitutes a shorter style. */
    val minBars: Int,
    /** The blend's length in seconds for off-grid styles. */
    val seconds: Double?,
    /** Where in the blend (0..1) the incoming song starts playing (0 = at the blend's start). */
    val inStartsAt: Double,
    /** Where the bass changes hands (0..1), for the mix view; null when it doesn't. */
    val bassSwapAt: Double?,
    val out: Map<MixLane, List<MixKey>>,
    val into: Map<MixLane, List<MixKey>>,
) {
    /** True when the style moves a filter. */
    val usesFilters: Boolean
        get() = MixLane.HP in out || MixLane.LP in out || MixLane.HP in into || MixLane.LP in into

    /** True when the outgoing side goes out through the echo. */
    val echoes: Boolean get() = MixLane.ECHO in out

    /** Where the outgoing echo send closes again, after which only its repeats ring; null without an echo. */
    val echoEndsAt: Double? get() = out[MixLane.ECHO]?.lastOrNull()?.at
}

object MixStyles {
    const val KILL = -12.0
    const val SOFT_KILL = -9.0
    const val OPEN_LOW = 20.0
    const val OPEN_HIGH = 20000.0

    private fun k(at: Double, value: Double, ease: MixEase = MixEase.LINEAR) = MixKey(at, value, ease)

    /** Equal-power gain cross over the whole blend. */
    private val equalOut = listOf(k(0.0, 1.0), k(1.0, 0.0, MixEase.COS))
    private val equalIn = listOf(k(0.0, 0.0), k(1.0, 1.0, MixEase.SIN))

    /** The bass changes hands over [width] of the blend, centred on [at]. */
    private fun bassSwapOut(at: Double, width: Double, depth: Double = KILL) =
        listOf(k(0.0, 0.0), k(at - width / 2, 0.0), k(at + width / 2, depth))

    private fun bassSwapIn(at: Double, width: Double, depth: Double = KILL) =
        listOf(k(0.0, depth), k(at - width / 2, depth), k(at + width / 2, 0.0))

    val ALL: Map<MixStyleId, MixStyle> = listOf(
        // A gapless join: the next song starts as this one's sound ends.
        MixStyle(
            id = MixStyleId.SEAM, name = "gapless", beatMatched = false, onGrid = false,
            bars = null, minBars = 0, seconds = 0.08, inStartsAt = 0.0, bassSwapAt = null,
            out = mapOf(MixLane.GAIN to listOf(k(0.0, 1.0), k(1.0, 0.0))),
            into = mapOf(MixLane.GAIN to listOf(k(0.0, 0.0), k(1.0, 1.0))),
        ),
        MixStyle(
            id = MixStyleId.CROSSFADE, name = "crossfade", beatMatched = false, onGrid = false,
            bars = null, minBars = 0, seconds = 8.0, inStartsAt = 0.0, bassSwapAt = null,
            out = mapOf(MixLane.GAIN to equalOut),
            into = mapOf(MixLane.GAIN to equalIn),
        ),
        // For quiet, rubato or acoustic songs: this one rings out as it would on
        // its own, the next one eases in under it and takes its lows only at the end.
        MixStyle(
            id = MixStyleId.SOFT_LANDING, name = "soft landing", beatMatched = false, onGrid = false,
            bars = null, minBars = 0, seconds = 10.0, inStartsAt = 0.0, bassSwapAt = null,
            out = mapOf(MixLane.GAIN to listOf(k(0.0, 1.0), k(0.6, 0.75), k(1.0, 0.0, MixEase.COS))),
            into = mapOf(
                MixLane.GAIN to listOf(k(0.0, 0.0), k(1.0, 1.0, MixEase.IN)),
                MixLane.LOW to listOf(k(0.0, -6.0), k(0.7, -6.0), k(1.0, 0.0)),
            ),
        ),
        // Two tempi that can't be matched: placed on this song's phrase, it drains
        // out through a rising high-pass while the next opens from a low-pass.
        MixStyle(
            id = MixStyleId.FILTER_HANDOVER, name = "filter handover", beatMatched = false, onGrid = true,
            bars = 8, minBars = 2, seconds = null, inStartsAt = 0.0, bassSwapAt = 0.5,
            out = mapOf(
                MixLane.GAIN to equalOut,
                MixLane.HP to listOf(k(0.0, OPEN_LOW), k(1.0, 1800.0)),
                MixLane.LOW to bassSwapOut(0.5, 0.125),
            ),
            into = mapOf(
                MixLane.GAIN to equalIn,
                MixLane.LP to listOf(k(0.0, 350.0), k(1.0, OPEN_HIGH)),
                MixLane.LOW to bassSwapIn(0.5, 0.125),
            ),
        ),
        // This song's last beats go into the echo and it thins and fades away
        // under it; the next song starts on its own downbeat, at its own tempo,
        // while the echo rings. It eases down from a quarter in, and the two
        // overlap only once the outgoing is thin (high-passed) and quieter: a
        // hold at full level to the midpoint and then half a second to silence
        // was heard as a loud moment and a cliff.
        MixStyle(
            id = MixStyleId.ECHO_OUT, name = "echo out", beatMatched = false, onGrid = true,
            bars = 4, minBars = 2, seconds = null, inStartsAt = 0.4, bassSwapAt = null,
            out = mapOf(
                MixLane.ECHO to listOf(k(0.0, 0.0), k(0.25, 0.0), k(0.45, 0.8), k(0.65, 0.0)),
                MixLane.GAIN to listOf(k(0.0, 1.0), k(0.25, 1.0), k(0.45, 0.7), k(0.65, 0.0, MixEase.COS)),
                MixLane.HP to listOf(k(0.0, OPEN_LOW), k(0.25, OPEN_LOW), k(0.45, 400.0, MixEase.IN)),
            ),
            into = mapOf(
                MixLane.GAIN to listOf(k(0.0, 0.0), k(0.4, 0.0), k(0.7, 1.0, MixEase.SIN)),
                MixLane.LOW to listOf(k(0.0, KILL), k(0.6, KILL), k(0.8, 0.0)),
            ),
        ),
        // The classic: a long equal-power blend on one tempo, the bass swapped halfway.
        MixStyle(
            id = MixStyleId.BASS_SWAP, name = "bass swap", beatMatched = true, onGrid = true,
            bars = 16, minBars = 8, seconds = null, inStartsAt = 0.0, bassSwapAt = 0.5,
            out = mapOf(
                MixLane.GAIN to equalOut,
                MixLane.LOW to bassSwapOut(0.5, 0.0625),
                MixLane.HIGH to listOf(k(0.0, 0.0), k(1.0, -8.0)),
            ),
            into = mapOf(
                MixLane.GAIN to equalIn,
                MixLane.LOW to bassSwapIn(0.5, 0.0625),
                MixLane.HIGH to listOf(k(0.0, -8.0), k(1.0, 0.0)),
            ),
        ),
        // On one tempo: the next song comes up through an opening low-pass in the
        // first half, this one leaves through a rising high-pass in the second.
        MixStyle(
            id = MixStyleId.FILTER_SWEEP, name = "filter sweep", beatMatched = true, onGrid = true,
            bars = 8, minBars = 8, seconds = null, inStartsAt = 0.0, bassSwapAt = 0.5,
            out = mapOf(
                MixLane.GAIN to listOf(k(0.0, 1.0), k(0.5, 0.9), k(1.0, 0.0, MixEase.COS)),
                MixLane.HP to listOf(k(0.0, OPEN_LOW), k(0.5, OPEN_LOW), k(1.0, 1800.0, MixEase.IN)),
                MixLane.LOW to bassSwapOut(0.5, 0.125),
            ),
            into = mapOf(
                MixLane.GAIN to listOf(k(0.0, 0.0), k(0.5, 0.85, MixEase.SIN), k(1.0, 1.0)),
                MixLane.LP to listOf(k(0.0, 400.0), k(0.6, OPEN_HIGH, MixEase.OUT)),
                MixLane.LOW to bassSwapIn(0.5, 0.125),
            ),
        ),
        // On one tempo, for an incoming song that starts strong: it takes over in
        // the first third and this one's tail fades out under it.
        MixStyle(
            id = MixStyleId.EARLY_HANDOVER, name = "early handover", beatMatched = true, onGrid = true,
            bars = 8, minBars = 8, seconds = null, inStartsAt = 0.0, bassSwapAt = 0.3,
            out = mapOf(
                MixLane.GAIN to listOf(k(0.0, 1.0), k(0.3, 0.8), k(1.0, 0.0, MixEase.COS)),
                MixLane.LOW to bassSwapOut(0.3, 0.125),
                MixLane.HIGH to listOf(k(0.0, 0.0), k(1.0, -10.0)),
            ),
            into = mapOf(
                MixLane.GAIN to listOf(k(0.0, 0.0), k(0.3, 1.0, MixEase.SIN)),
                MixLane.LOW to bassSwapIn(0.3, 0.125),
            ),
        ),
        // On one tempo, short: for little room, or two vocals that mustn't overlap long.
        MixStyle(
            id = MixStyleId.QUICK_SWAP, name = "quick swap", beatMatched = true, onGrid = true,
            bars = 4, minBars = 1, seconds = null, inStartsAt = 0.0, bassSwapAt = 0.5,
            out = mapOf(
                MixLane.GAIN to equalOut,
                MixLane.LOW to bassSwapOut(0.5, 0.2, SOFT_KILL),
                MixLane.MID to listOf(k(0.0, 0.0), k(1.0, -6.0)),
            ),
            into = mapOf(
                MixLane.GAIN to equalIn,
                MixLane.LOW to bassSwapIn(0.5, 0.2, SOFT_KILL),
            ),
        ),
        // On one tempo: this song's last beats go into the echo, in time with the
        // next one, which drops in under the echo with its bass.
        MixStyle(
            id = MixStyleId.BEAT_ECHO_OUT, name = "echo out on the beat", beatMatched = true, onGrid = true,
            bars = 4, minBars = 2, seconds = null, inStartsAt = 0.0, bassSwapAt = 0.5,
            out = mapOf(
                MixLane.ECHO to listOf(k(0.0, 0.0), k(0.3, 0.0), k(0.5, 0.75), k(0.6, 0.0)),
                MixLane.GAIN to listOf(k(0.0, 1.0), k(0.5, 1.0), k(0.6, 0.0, MixEase.IN)),
                MixLane.HP to listOf(k(0.0, OPEN_LOW), k(0.3, OPEN_LOW), k(0.55, 500.0, MixEase.IN)),
            ),
            into = mapOf(
                MixLane.GAIN to listOf(k(0.0, 0.0), k(0.4, 0.3), k(0.6, 1.0, MixEase.SIN)),
                MixLane.LOW to listOf(k(0.0, KILL), k(0.45, KILL), k(0.55, 0.0)),
            ),
        ),
    ).associateBy { it.id }

    operator fun get(id: MixStyleId): MixStyle = ALL.getValue(id)

    /** A lane's resting value, where a style doesn't name it. */
    fun rest(lane: MixLane): Double = when (lane) {
        MixLane.GAIN -> 1.0
        MixLane.LOW, MixLane.MID, MixLane.HIGH -> 0.0
        MixLane.HP -> OPEN_LOW
        MixLane.LP -> OPEN_HIGH
        MixLane.ECHO -> 0.0
    }

    private fun shape(ease: MixEase, u: Double): Double = when (ease) {
        MixEase.IN -> u * u
        MixEase.OUT -> 1 - (1 - u) * (1 - u)
        MixEase.SIN -> sin(u * PI / 2)
        MixEase.COS -> 1 - cos(u * PI / 2)
        MixEase.LINEAR -> u
    }

    /**
     * A lane's value at blend progress [x] (0..1); before its first key it holds
     * that key, after its last, the last. Filter cutoffs travel in references, not
     * hertz: a linear sweep would sit near the top and then fall off a cliff.
     */
    fun laneValue(lane: MixLane, keys: List<MixKey>?, x: Double): Double {
        if (keys.isNullOrEmpty()) return rest(lane)
        if (x <= keys[0].at) return keys[0].value
        for (i in 1 until keys.size) {
            val a = keys[i - 1]
            val b = keys[i]
            if (x > b.at) continue
            val span = b.at - a.at
            val u = if (span > 0) shape(b.ease, (x - a.at) / span) else 1.0
            if (lane == MixLane.HP || lane == MixLane.LP) return exp(ln(a.value) + (ln(b.value) - ln(a.value)) * u)
            return a.value + (b.value - a.value) * u
        }
        return keys.last().value
    }

    /** [style]'s outgoing (or incoming) [lane] at [x]. */
    fun value(style: MixStyle, outgoing: Boolean, lane: MixLane, x: Double): Double =
        laneValue(lane, (if (outgoing) style.out else style.into)[lane], x)
}
