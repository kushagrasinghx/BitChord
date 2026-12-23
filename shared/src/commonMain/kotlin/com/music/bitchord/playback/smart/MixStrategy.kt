/*
 * BitChord: which transition style a pair of songs gets. Strategies are tried
 * in order and the first whose gates pass picks one of its candidate styles
 * (the heaviest; a tie is broken by a hash of the pair, so the same two songs
 * always mix the same way, and different pairs vary). A style that doesn't
 * fit the room left is then swapped for a shorter one.
 *
 * Ported from the desktop player's playback/automix/engine/strategy.ts.
 *
 * Copyright (C) 2026 Kushagra Singh
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 */

package com.music.bitchord.playback.smart

/** What the planner knows about the pair, from both songs' analysis. */
data class PairFacts(
    /** Both songs are analysed. */
    val haveAnalysis: Boolean,
    /** The outgoing song has a usable beat grid at its end. */
    val outGrid: Boolean,
    /** Both grids are usable and the tempi are close enough to stretch the incoming song onto the outgoing one. */
    val beatLocked: Boolean,
    /** Their keys clash on the Camelot wheel (both keys confidently read). */
    val keysClash: Boolean,
    /** Both songs are sung where they would overlap (the vocal mask). */
    val vocalClash: Boolean,
    /** Either song has too loose a pulse for a groove mix: rubato, acoustic, ambient. */
    val soft: Boolean,
    /** The incoming song comes in at full energy. */
    val strongEntry: Boolean,
    /** Seconds of the outgoing song left from the earliest start to its audible end. */
    val runwaySec: Double,
    /** Outgoing bars that fit in that room and under the length cap; 0 without a grid. */
    val barsAvailable: Int,
    val outId: String,
    val inId: String,
)

data class MixDecision(
    /** The style that plays. */
    val style: MixStyle,
    /** The style the strategy picked, before any substitution. */
    val selected: MixStyleId,
    /** The strategy that picked it. */
    val strategy: String,
    /** Why, for the stats line. */
    val why: String,
    /** "short-runway bass-swap → quick-swap" when the pick was swapped. */
    val substitute: String? = null,
)

object MixStrategy {
    /** Less than this left and there is no mix, only a gapless join. */
    const val MIN_RUNWAY_SEC = 1.5

    private class Strategy(
        val name: String,
        val why: String,
        val applies: (PairFacts) -> Boolean,
        val candidates: (PairFacts) -> List<Pair<MixStyleId, Int>>,
    )

    private val STRATEGIES = listOf(
        Strategy(
            name = "groove",
            why = "one tempo, keys and vocals clear",
            applies = { it.beatLocked && !it.soft && !it.keysClash && !it.vocalClash },
            candidates = {
                listOf(
                    MixStyleId.BASS_SWAP to 2,
                    MixStyleId.FILTER_SWEEP to 2,
                    MixStyleId.EARLY_HANDOVER to if (it.strongEntry) 3 else 1,
                )
            },
        ),
        Strategy(
            name = "groove-clash",
            why = "one tempo, but the keys or the vocals clash: kept short",
            applies = { it.beatLocked && !it.soft },
            candidates = {
                listOf(
                    MixStyleId.BEAT_ECHO_OUT to if (it.vocalClash) 2 else 1,
                    MixStyleId.QUICK_SWAP to if (it.vocalClash) 1 else 2,
                )
            },
        ),
        Strategy(
            name = "phrase",
            why = "tempi too far apart to match: placed on the phrase",
            applies = { it.outGrid && !it.soft },
            candidates = {
                if (it.vocalClash || it.keysClash) {
                    listOf(MixStyleId.ECHO_OUT to 2, MixStyleId.FILTER_HANDOVER to 1)
                } else {
                    listOf(MixStyleId.FILTER_HANDOVER to 2, MixStyleId.ECHO_OUT to 1)
                }
            },
        ),
        Strategy(
            name = "soft",
            why = "a loose pulse: no beat mix",
            applies = { it.soft },
            candidates = { listOf(MixStyleId.SOFT_LANDING to 1) },
        ),
    )

    /** djb2 over the UTF-8 bytes of "out:in", as an unsigned 32-bit number. */
    fun pairHash(outId: String, inId: String): Long {
        var h = 5381L
        for (b in "$outId:$inId".encodeToByteArray()) h = ((h shl 5) + h + (b.toLong() and 0xFF)) and 0xFFFFFFFFL
        return h
    }

    private fun pick(candidates: List<Pair<MixStyleId, Int>>, f: PairFacts): MixStyleId {
        val usable = candidates.filter { (id, w) ->
            val style = MixStyles[id]
            w > 0 && (!style.onGrid || style.minBars <= f.barsAvailable)
        }
        if (usable.isEmpty()) return candidates.first().first
        val top = usable.maxOf { it.second }
        val tied = usable.filter { it.second == top }
        return if (tied.size == 1) tied[0].first else tied[(pairHash(f.outId, f.inId) % tied.size).toInt()].first
    }

    fun select(f: PairFacts): MixDecision {
        if (f.runwaySec < MIN_RUNWAY_SEC) {
            return MixDecision(
                MixStyles[MixStyleId.SEAM], MixStyleId.SEAM, "refused",
                "${(f.runwaySec * 10).toInt() / 10.0} s left: gapless",
            )
        }
        if (!f.haveAnalysis) {
            return MixDecision(MixStyles[MixStyleId.CROSSFADE], MixStyleId.CROSSFADE, "fallback", "not analysed in time")
        }
        for (s in STRATEGIES) {
            if (!s.applies(f)) continue
            val selected = pick(s.candidates(f), f)
            var style = MixStyles[selected]
            var substitute: String? = null
            if (style.onGrid && style.minBars > f.barsAvailable) {
                val shorter = if (style.beatMatched && f.barsAvailable >= MixStyles[MixStyleId.QUICK_SWAP].minBars) {
                    MixStyleId.QUICK_SWAP
                } else {
                    MixStyleId.CROSSFADE
                }
                substitute = "short-runway ${selected.id} → ${shorter.id}"
                style = MixStyles[shorter]
            }
            return MixDecision(style, selected, s.name, s.why, substitute)
        }
        return MixDecision(
            MixStyles[MixStyleId.CROSSFADE], MixStyleId.CROSSFADE, "fallback",
            if (f.outGrid) "no strategy fits" else "this song has no beat grid at its end",
        )
    }
}
