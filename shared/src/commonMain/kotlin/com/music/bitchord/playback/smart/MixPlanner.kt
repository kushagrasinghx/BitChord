/*
 * BitChord: plans the mix between two songs from their analysis (Beat This!'s
 * head and tail grids, the open-unmix vocal mask, energy, key, audible
 * bounds). It reads the pair ([PairFacts]), lets [MixStrategy] pick a style,
 * and times it: where the outgoing song leaves, where the incoming one comes
 * in, how long, at what rate. Pure: no audio here, so the controller, the seek
 * bar's marker and the mix view all plan the same mix.
 *
 * Ported from the desktop player's playback/automix/engine/planner.ts, so the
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

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A constant beat grid, in one song's own seconds. */
data class MixGrid(
    val beatSec: Double,
    val downbeatSec: Double,
    val bpm: Double,
    /** 0..1: Beat This!'s 0.35-0.95 scale mapped so 0.55 (beat-matchable) lands at 0.33. */
    val confidence: Double,
) {
    val barSec: Double get() = beatSec * BEATS_PER_BAR
    val phraseSec: Double get() = beatSec * BEATS_PER_PHRASE

    fun phraseAtOrBefore(t: Double) = downbeatSec + floor((t - downbeatSec) / phraseSec) * phraseSec
    fun phraseAtOrAfter(t: Double) = downbeatSec + ceil((t - downbeatSec) / phraseSec) * phraseSec
    fun downbeatAtOrAfter(t: Double) = downbeatSec + ceil((t - downbeatSec) / barSec) * barSec

    companion object {
        const val BEATS_PER_BAR = 4
        const val BEATS_PER_PHRASE = 32 // 8 bars
    }
}

data class MixPlanInput(
    /** The outgoing song's analysis; an unusable one plans as a song with no grid. */
    val out: TrackAnalysis,
    /** The incoming song's analysis, or an unusable one. */
    val into: TrackAnalysis,
    val outId: String,
    val inId: String,
    /** Both songs' lengths as their players know them, in seconds (0 when unknown). */
    val outDurationSec: Double,
    val inDurationSec: Double,
    /** The earliest outgoing position a blend can start at. */
    val earliestOutSec: Double,
    /** The listener's longest blend, in bars. */
    val maxBars: Int = 16,
    /** Set to make this join gapless whatever the analysis says (the same album, a late seek). */
    val seamReason: String? = null,
)

data class MixPlan(
    val style: MixStyle,
    val decision: MixDecision,
    val facts: PairFacts,
    /** Outgoing position at the blend's start. */
    val mixOutSec: Double,
    /** Incoming position when it starts playing. */
    val mixInSec: Double,
    /** Seconds into the blend the incoming song starts. */
    val inStartDelaySec: Double,
    /** Blend length, in outgoing seconds. */
    val durationSec: Double,
    /** The incoming song's rate through the blend. */
    val rate: Double,
    /** Outgoing bars the blend spans, for a grid style. */
    val bars: Int?,
    /** The outgoing beat in seconds, for a grid style. */
    val beatSec: Double?,
    val bassSwapAt: Double?,
    val outBpm: Double,
    val inBpm: Double,
) {
    /** "bass swap by groove: one tempo, keys and vocals clear", for the log and the stats line. */
    val describe: String
        get() = "${style.name} by ${decision.strategy}: ${decision.why}" +
            (decision.substitute?.let { " ($it)" } ?: "")
}

object MixPlanner {
    /** Below this a beat-lock is more likely confidently wrong than right: a clean crossfade beats a bad beatmatch. */
    const val MIN_GRID_CONFIDENCE = 0.2

    /** No blend runs longer than this, nor a quarter of the outgoing song. */
    private const val FADE_CAP_SEC = 20.0
    private const val FADE_CAP_SHARE = 0.25

    /** Quieter than this under a song's loudest moment is silence, as on the desktop. */
    private const val SILENCE_DB = 45.0

    /** How near a track's start (or end) a level curve has to reach to say where its sound starts (or ends). */
    private const val LEVEL_EDGE_SEC = 0.25

    /**
     * No blend starts before this share of the outgoing song: a mix belongs in
     * its last quarter. The analyzer's outro can fall mid-song, at any drop in
     * energy, and anchored there the blend ran in the middle of the track.
     */
    const val LAST_PART_SHARE = 0.75

    /** A blend ends this far before the outgoing song's audible end. */
    private const val END_GUARD_SEC = 0.3

    /** Blend lengths, in bars, a grid blend is rounded down to. */
    private val BAR_STEPS = intArrayOf(16, 8, 4, 2, 1)

    /** The phone's key confidence from which a key is believed (its analyzer's own trust line). */
    private const val KEY_CONFIDENT = 0.25

    /** A stretch the vocal mask calls sung this much of is sung. */
    private const val SUNG_SHARE = 0.3

    /** A vocal-mask frame above this is sung. */
    private const val VOCAL_ACTIVE = 0.25

    /** Beat This!'s confidence (0.35-0.95, beat-matchable from 0.55) under which a song is too loose for a groove mix. */
    private const val SOFT_BEAT_CONFIDENCE = 0.5

    /** An incoming song at this share of its peak energy where it comes in starts strong. */
    private const val STRONG_ENTRY = 0.8

    /** How far a scored exit may move from its natural point, in phrases. */
    private const val SEARCH_PHRASES = 2

    /** Distances are scored over this many seconds. */
    private const val SCORE_SPAN_SEC = 15.0

    /** The incoming song never starts this close to its own mix-out. */
    private const val IN_TAIL_GUARD_SEC = 15.0

    /** The tempo gap a beatmatch may close: the next song slowed at most 10%, sped up at most 25%. */
    private const val MAX_SLOW_DOWN = 0.1
    private const val MAX_SPEED_UP = 0.25

    /** How far the incoming song may be stretched; [rate] is outgoing BPM over incoming BPM. */
    fun stretchAllowed(rate: Double): Boolean =
        if (rate >= 1) rate - 1 <= MAX_SPEED_UP else 1 - rate <= MAX_SLOW_DOWN

    /** Confidence-scaled blend length: long overlaps on a shaky grid are mush, so weaker grids get shorter blends. */
    fun effectiveBlendBars(requestedBars: Int, fromConfidence: Double, toConfidence: Double): Int {
        val conf = min(fromConfidence, toConfidence)
        if (conf >= 0.6) return requestedBars
        if (conf >= 0.45) return min(requestedBars, 8)
        return min(requestedBars, 4)
    }

    /** Folds half and double time so the stretch stays near 1 (64 vs 128 BPM still beat-locks). */
    private fun foldRate(raw: Double): Double =
        listOf(raw, raw / 2, raw * 2).minByOrNull { abs(it - 1) }!!

    private fun mapConfidence(raw: Double) = ((raw - 0.35) / 0.6).coerceIn(0.0, 1.0)

    private fun gridOf(side: BeatSide?): MixGrid? {
        if (side == null || side.bpm <= 0) return null
        val downbeat = side.downbeats.firstOrNull() ?: side.beats.firstOrNull() ?: return null
        return MixGrid(60.0 / side.bpm, downbeat, side.bpm, mapConfidence(side.confidence))
    }

    /** The whole-track grid, for an analysis with no model side there. */
    private fun wholeGrid(a: TrackAnalysis): MixGrid? {
        if (a.bpm <= 0 || a.beatInterval <= 0) return null
        val downbeat = a.downbeats.firstOrNull() ?: a.firstBeat
        return MixGrid(a.beatInterval, downbeat, 60.0 / a.beatInterval, mapConfidence(a.beatConfidence))
    }

    /** The grid a song is mixed out on (its end) or in on (its opening). */
    fun gridFor(a: TrackAnalysis, outgoing: Boolean): MixGrid? {
        if (!a.isUsable) return null
        return gridOf(if (outgoing) a.tailBeats else a.headBeats) ?: wholeGrid(a)
    }

    private fun usableGrid(a: TrackAnalysis, outgoing: Boolean): MixGrid? =
        gridFor(a, outgoing)?.takeIf { it.confidence >= MIN_GRID_CONFIDENCE }

    /** The song's energy (0-1 of its peak) at [t], over 16-beat windows as the desktop's curve. */
    private fun energyAt(a: TrackAnalysis, grid: MixGrid?, t: Double): Double {
        val curve = a.energyCurve
        if (curve.isEmpty()) return 0.5
        val window = grid?.let { it.beatSec * 16 } ?: 4.0
        fun windowAt(k: Int): Double? {
            val from = k * window
            val to = from + window
            var sum = 0.0
            var n = 0
            for (s in curve) if (s.time >= from && s.time < to) {
                sum += s.energy
                n++
            }
            return if (n > 0) sum / n else null
        }
        val last = (curve.last().time / window).toInt()
        val peak = (0..last).mapNotNull(::windowAt).maxOrNull()?.takeIf { it > 0 } ?: return 0.5
        val k = floor(t / window).toInt().coerceIn(0, last)
        val here = windowAt(k) ?: curve.minByOrNull { abs(it.time - t) }!!.energy
        return (here / peak).coerceIn(0.0, 1.0)
    }

    /**
     * Where a song's sound really starts, as the desktop measures it: its first
     * moment within [SILENCE_DB] of its loudest, off the stored level curves.
     * Only real silence is skipped — a soft intro is part of the song, and the
     * analyzer's own audible start (where the music turns sustained and loud)
     * cut those off. Null when no level curve covers the opening.
     */
    fun soundStart(a: TrackAnalysis): Double? {
        val floor = silenceFloor(a) ?: return null
        val head = a.levelWindows.firstOrNull { it.startTime <= LEVEL_EDGE_SEC } ?: return null
        val first = head.values.indexOfFirst { it > 0f && it >= floor }
        if (first < 0) return null
        return head.startTime + first / head.frameRate
    }

    /** Where a song's sound really ends: its last moment within [SILENCE_DB] of its loudest. Null without a curve over the end. */
    fun soundEnd(a: TrackAnalysis, durationSec: Double): Double? {
        val floor = silenceFloor(a) ?: return null
        val tail = a.levelWindows.lastOrNull { it.endTime >= durationSec - LEVEL_EDGE_SEC } ?: return null
        val last = tail.values.indexOfLast { it > 0f && it >= floor }
        if (last < 0) return null
        return min(durationSec, tail.startTime + (last + 1) / tail.frameRate)
    }

    /** The level ([levelFromRms] scale, 60 dB to 1) [SILENCE_DB] under the song's loudest frame. */
    private fun silenceFloor(a: TrackAnalysis): Double? {
        val peak = a.levelWindows.maxOfOrNull { w -> w.values.maxOrNull()?.toDouble() ?: 0.0 } ?: return null
        if (peak <= 0) return null
        return peak - SILENCE_DB / 60.0
    }

    /** Share of [from, to) the vocal mask calls sung, or null where its windows cover under 80% of it. */
    fun sungShare(windows: List<CurveWindow>, from: Double, to: Double): Double? {
        if (windows.isEmpty() || !(to > from)) return null
        var sung = 0
        var n = 0
        var covered = 0.0
        for (w in windows) {
            val a = max(0, ceil((from - w.startTime) * w.frameRate).toInt())
            val b = min(w.values.size, floor((to - w.startTime) * w.frameRate).toInt())
            for (i in a until b) {
                n++
                if (w.values[i] > VOCAL_ACTIVE) sung++
            }
            if (b > a) covered += (b - a) / w.frameRate
        }
        return if (n > 0 && covered >= (to - from) * 0.8) sung.toDouble() / n else null
    }

    private val PITCH = mapOf(
        "C" to 0, "C♯" to 1, "C#" to 1, "D♭" to 1, "Db" to 1, "D" to 2, "D♯" to 3, "D#" to 3, "E♭" to 3, "Eb" to 3,
        "E" to 4, "F" to 5, "F♯" to 6, "F#" to 6, "G♭" to 6, "Gb" to 6, "G" to 7, "G♯" to 8, "G#" to 8,
        "A♭" to 8, "Ab" to 8, "A" to 9, "A♯" to 10, "A#" to 10, "B♭" to 10, "Bb" to 10, "B" to 11,
    )

    /** "A minor" → 8A on the Camelot wheel, as (number, minor); null for anything else. */
    fun camelot(key: String): Pair<Int, Boolean>? {
        val parts = key.trim().split(' ')
        val pitch = PITCH[parts.firstOrNull()] ?: return null
        val minor = when (parts.getOrNull(1)?.lowercase()) {
            "minor" -> true
            "major" -> false
            else -> return null
        }
        val major = if (minor) (pitch + 3) % 12 else pitch
        return ((7 * major + 7) % 12 + 1) to minor
    }

    /** The desktop's Camelot score: 3 same key, 2.5 a step or the relative, 1 two steps, 0 a clash. */
    fun camelotScore(from: Pair<Int, Boolean>, to: Pair<Int, Boolean>): Double {
        fun dist(a: Int, b: Int) = min((a - b + 12) % 12, (b - a + 12) % 12)
        if (from.second == to.second) {
            return when (dist(from.first, to.first)) {
                0 -> 3.0
                1 -> 2.5
                2 -> 1.0
                else -> 0.0
            }
        }
        return if (dist(from.first, to.first) == 0) 2.5 else 0.0
    }

    /**
     * Never start the incoming song at or past its own mix-out window (short
     * songs, long quiet intros), which would chain straight into the next one.
     */
    fun clampMixIn(mixIn: Double, into: TrackAnalysis, blendInputSec: Double, durationSec: Double): Double {
        val safe = max(0.0, mixIn)
        if (durationSec <= 0) return safe
        val outro = into.outroStartTime.takeIf { it > 0 && it <= durationSec } ?: durationSec
        return min(safe, max(0.0, outro - blendInputSec - IN_TAIL_GUARD_SEC))
    }

    fun plan(input: MixPlanInput): MixPlan {
        val out = input.out
        val into = input.into
        val haveAnalysis = out.isUsable && into.isUsable
        val outDur = input.outDurationSec.takeIf { it > 0 } ?: out.duration
        val inDur = input.inDurationSec.takeIf { it > 0 } ?: into.duration
        val audibleEnd = min(
            outDur,
            (if (out.isUsable) soundEnd(out, outDur) else null)
                ?: out.contentEndTime.takeIf { out.isUsable && it > 1 }
                ?: outDur,
        )
        val inStart = if (into.isUsable) max(0.0, soundStart(into) ?: into.audibleStartTime ?: 0.0) else 0.0
        // The last quarter, but never past the sound itself on a song with a long silent tail.
        val lastPart = min(LAST_PART_SHARE * outDur, max(0.0, audibleEnd - END_GUARD_SEC))
        val earliest = max(max(0.0, input.earliestOutSec), lastPart)
        val fadeCap = min(FADE_CAP_SEC, FADE_CAP_SHARE * outDur)
        val runwaySec = max(0.0, audibleEnd - END_GUARD_SEC - earliest)

        val outGrid = usableGrid(out, outgoing = true)
        val inGrid = if (haveAnalysis) usableGrid(into, outgoing = false) else null
        var rate = 1.0
        var beatLocked = false
        if (outGrid != null && inGrid != null) {
            rate = foldRate(outGrid.bpm / inGrid.bpm)
            beatLocked = stretchAllowed(rate)
        }
        val barsAvailable = outGrid?.let { floor(min(runwaySec, fadeCap) / it.barSec).toInt() } ?: 0

        // The natural stretches an 8-bar blend would cover, for the facts below.
        val probeOut = outGrid?.let { naturalExit(out, it, audibleEnd, 8 * it.barSec, lastPart) } ?: max(0.0, audibleEnd - 10)
        val probeOutEnd = outGrid?.let { probeOut + 8 * it.barSec } ?: audibleEnd
        val probeIn = inGrid?.let { naturalEntry(into, it, 8 * it.barSec) } ?: inStart
        val probeInEnd = probeIn + (inGrid?.let { 8 * it.barSec } ?: 10.0)

        val outSung = sungShare(out.vocalWindows, probeOut, probeOutEnd) ?: 0.0
        val inSung = if (haveAnalysis) sungShare(into.vocalWindows, probeIn, probeInEnd) ?: 0.0 else 0.0
        val outConf = out.tailBeats?.confidence
        val inConf = if (haveAnalysis) into.headBeats?.confidence else null
        val outKey = camelot(out.key)
        val inKey = camelot(into.key)
        val facts = PairFacts(
            haveAnalysis = haveAnalysis,
            outGrid = outGrid != null,
            beatLocked = beatLocked,
            keysClash = haveAnalysis && outKey != null && inKey != null &&
                out.keyConfidence >= KEY_CONFIDENT && into.keyConfidence >= KEY_CONFIDENT &&
                camelotScore(outKey, inKey) == 0.0,
            vocalClash = outSung > SUNG_SHARE && inSung > SUNG_SHARE,
            soft = haveAnalysis && (
                (outConf != null && outConf < SOFT_BEAT_CONFIDENCE) || (inConf != null && inConf < SOFT_BEAT_CONFIDENCE)
                ),
            strongEntry = haveAnalysis && energyAt(into, inGrid, probeIn) >= STRONG_ENTRY,
            runwaySec = runwaySec,
            barsAvailable = barsAvailable,
            outId = input.outId,
            inId = input.inId,
        )

        var decision = input.seamReason?.let {
            MixDecision(MixStyles[MixStyleId.SEAM], MixStyleId.SEAM, "seam", it)
        } ?: MixStrategy.select(facts)
        val outBpm = outGrid?.bpm ?: 0.0
        val inBpm = inGrid?.bpm ?: 0.0

        // --- a gapless join: the next song starts as this one's sound ends ---
        if (decision.style.id == MixStyleId.SEAM) {
            val dur = decision.style.seconds!!
            return MixPlan(
                style = decision.style, decision = decision, facts = facts,
                mixOutSec = max(earliest, audibleEnd - dur),
                mixInSec = clampMixIn(inStart, into, dur, inDur),
                inStartDelaySec = 0.0, durationSec = dur, rate = 1.0,
                bars = null, beatSec = null, bassSwapAt = null, outBpm = outBpm, inBpm = inBpm,
            )
        }

        // --- a grid style: on the outgoing song's bars ---
        if (decision.style.onGrid && outGrid != null) {
            val style = decision.style
            var cap = minOf(style.bars ?: 8, input.maxBars, barsAvailable)
            if (style.beatMatched) cap = min(cap, effectiveBlendBars(cap, outGrid.confidence, inGrid?.confidence ?: 0.0))
            var bars = BAR_STEPS.firstOrNull { it <= cap } ?: 0
            var blendIn = bars * outGrid.barSec

            // exits: the natural one first, then whole phrases around it that still fit
            val anchor = naturalExit(out, outGrid, audibleEnd, blendIn, lastPart)
            val latest = audibleEnd - END_GUARD_SEC - blendIn
            var exits = listOf(0, -1, 1, -2, 2)
                .filter { abs(it) <= SEARCH_PHRASES }
                .map { anchor + it * outGrid.phraseSec }
                .filter { it >= 0 && it >= earliest - 1e-6 && it <= latest + 1e-6 }
            if (exits.isEmpty()) {
                // past the natural point: the next downbeat, the blend shortened to the bars still left
                val x = outGrid.downbeatAtOrAfter(earliest)
                val room = audibleEnd - END_GUARD_SEC - x
                bars = BAR_STEPS.firstOrNull { it <= min(bars, floor(room / outGrid.barSec).toInt()) } ?: 0
                blendIn = bars * outGrid.barSec
                exits = if (bars > 0) listOf(x) else emptyList()
            }
            if (bars > 0 && exits.isNotEmpty()) {
                val durationSec = blendIn
                val inSpan = if (style.beatMatched) durationSec * rate else durationSec * (1 - style.inStartsAt)
                // entries: beat-matched, the phrase before the incoming song's full energy (and phrases
                // around it); otherwise its first downbeat, at its own tempo
                val inAnchor: Double
                val entries: List<Double>
                if (style.beatMatched && inGrid != null) {
                    inAnchor = naturalEntry(into, inGrid, inSpan)
                    entries = (listOf(0, -1, 1).map { inAnchor + it * inGrid.phraseSec } + inGrid.downbeatSec)
                        .filter { it >= inGrid.downbeatSec - 1e-6 }
                        .distinct()
                } else {
                    inAnchor = inGrid?.downbeatSec ?: inStart
                    entries = listOf(inAnchor)
                }

                var bestX = exits[0]
                var bestY = entries[0]
                var bestScore = Double.NEGATIVE_INFINITY
                for (x in exits) {
                    val vOut = sungShare(out.vocalWindows, x, x + blendIn) ?: 0.0
                    for (y in entries) {
                        val vIn = if (haveAnalysis) sungShare(into.vocalWindows, y, y + inSpan) ?: 0.0 else 0.0
                        val score =
                            0.6 * (1 - abs(energyAt(out, outGrid, x) - energyAt(into, inGrid, y))) -
                                0.25 * min(1.0, abs(x - anchor) / SCORE_SPAN_SEC) -
                                0.15 * min(1.0, abs(y - inAnchor) / SCORE_SPAN_SEC) -
                                0.4 * vOut * vIn
                        if (score > bestScore + 1e-9) {
                            bestX = x
                            bestY = y
                            bestScore = score
                        }
                    }
                }

                var mixIn = bestY
                val clamped = clampMixIn(mixIn, into, inSpan, inDur)
                mixIn = if (clamped < mixIn && inGrid != null) {
                    // pulled earlier for a short song: back by whole phrases (or bars), so the beats keep their phase
                    val over = mixIn - clamped
                    val byPhrase = mixIn - ceil(over / inGrid.phraseSec) * inGrid.phraseSec
                    val byBar = mixIn - ceil(over / inGrid.barSec) * inGrid.barSec
                    if (byPhrase >= 0) byPhrase else if (byBar >= 0) byBar else clamped
                } else {
                    clamped
                }

                return MixPlan(
                    style = style, decision = decision, facts = facts,
                    mixOutSec = bestX, mixInSec = mixIn,
                    inStartDelaySec = style.inStartsAt * durationSec,
                    durationSec = durationSec,
                    rate = if (style.beatMatched) rate else 1.0,
                    bars = bars, beatSec = outGrid.beatSec, bassSwapAt = style.bassSwapAt,
                    outBpm = outBpm, inBpm = inBpm,
                )
            }
            // no bar fits: a short crossfade instead
            decision = decision.copy(style = MixStyles[MixStyleId.CROSSFADE], substitute = "no-room ${style.id.id} → crossfade")
        }

        // --- an off-grid style: a time-based blend into the audible end ---
        val style = if (decision.style.onGrid) MixStyles[MixStyleId.CROSSFADE] else decision.style
        if (style != decision.style) {
            decision = decision.copy(style = style, substitute = "no-grid ${decision.style.id.id} → crossfade")
        }
        val durationSec = max(0.5, minOf(style.seconds ?: 8.0, fadeCap, runwaySec))
        return MixPlan(
            style = style, decision = decision, facts = facts,
            mixOutSec = max(earliest, audibleEnd - END_GUARD_SEC - durationSec),
            mixInSec = clampMixIn(inStart, into, durationSec, inDur),
            inStartDelaySec = style.inStartsAt * durationSec,
            durationSec = durationSec, rate = 1.0,
            bars = null, beatSec = null, bassSwapAt = style.bassSwapAt, outBpm = outBpm, inBpm = inBpm,
        )
    }

    /**
     * The outgoing song's natural exit: the phrase that ends a blend of [blendIn] seconds at its outro, inside its sound.
     * An outro found before [lastPart] is a mid-song dip, not the end: the blend then rides into the sound's end instead.
     */
    private fun naturalExit(out: TrackAnalysis, g: MixGrid, audibleEnd: Double, blendIn: Double, lastPart: Double): Double {
        val outro = min(out.outroStartTime.takeIf { it >= lastPart } ?: audibleEnd, audibleEnd)
        return max(0.0, min(g.phraseAtOrBefore(outro - blendIn), g.phraseAtOrBefore(audibleEnd - blendIn - g.barSec)))
    }

    /** The incoming song's natural entry: [inSpan] before the phrase where it reaches full energy, never before its first downbeat. */
    private fun naturalEntry(into: TrackAnalysis, g: MixGrid, inSpan: Double): Double {
        val fullEnergy = g.phraseAtOrAfter(max(into.introEndTime, g.downbeatSec))
        return max(g.downbeatSec, fullEnergy - inSpan)
    }

    /**
     * The plan as the controller's [TransitionPlan], which the seek bar's
     * marker, the mix view and the arming all read. The incoming cue is where
     * it starts *playing*; [TransitionPlan.inStartFraction] says how far into
     * the blend that is.
     */
    fun toTransitionPlan(plan: MixPlan): TransitionPlan {
        val style = plan.style
        val end = plan.mixOutSec + plan.durationSec
        val echo = plan.beatSec?.takeIf { style.echoes && it > 0 }?.let { beat ->
            var delay = beat
            while (delay > MAX_ECHO_SECONDS) delay /= 2
            delay
        } ?: 0.0
        return TransitionPlan(
            markerVisible = style.id != MixStyleId.SEAM,
            reason = plan.describe,
            transitionStart = plan.mixOutSec,
            transitionEnd = end,
            fadeSeconds = plan.durationSec,
            transitionStyle = when {
                style.id == MixStyleId.SEAM -> TransitionStyle.GAPLESS
                style.beatMatched -> TransitionStyle.DJ_BLEND
                style.onGrid -> TransitionStyle.DJ_FILTER
                else -> TransitionStyle.EQUAL_POWER
            },
            incomingCueTime = plan.mixInSec,
            incomingPlaybackRate = plan.rate,
            outgoingPlaybackRate = 1.0,
            transitionBeats = (plan.bars ?: 0) * MixGrid.BEATS_PER_BAR,
            bassSwap = plan.bassSwapAt != null,
            beatSeconds = plan.beatSec ?: 0.0,
            echoSeconds = echo,
            policyReasons = listOfNotNull(plan.decision.strategy, plan.decision.why, plan.decision.substitute),
            mixStyle = style.id.id,
            mixStyleName = style.name,
            inStartFraction = style.inStartsAt,
        )
    }
}
