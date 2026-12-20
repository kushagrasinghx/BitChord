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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OctaveAutomixSelectorTest {

    private fun args(
        beatLocked: Boolean = false,
        keysClash: Boolean = false,
        canFilter: Boolean = true,
        canRack: Boolean = true,
        barsAvailable: Int = 8,
        deadAir: Boolean = false,
        haveAnalysis: Boolean = true,
        secondsAvailable: Double = 10.0,
        outGenres: List<Int>? = null,
        inGenres: List<Int>? = null,
        ratio: Double? = null,
        outId: String? = "a",
        inId: String? = "c",
        quietHeadSmart: Boolean = false,
        outDanceability: Double? = null,
        inDanceability: Double? = null,
        outAcousticness: Double? = null,
        inAcousticness: Double? = null,
    ) = OctaveArgs(
        beatLocked = beatLocked,
        keysClash = keysClash,
        canFilter = canFilter,
        canRack = canRack,
        barsAvailable = barsAvailable,
        deadAir = deadAir,
        haveAnalysis = haveAnalysis,
        secondsAvailable = secondsAvailable,
        outGenres = outGenres,
        inGenres = inGenres,
        ratio = ratio,
        outId = outId,
        inId = inId,
        quietHeadSmart = quietHeadSmart,
        outDanceability = outDanceability,
        inDanceability = inDanceability,
        outAcousticness = outAcousticness,
        inAcousticness = inAcousticness,
    )

    @Test
    fun runwayBelowAppleShortestJoinRefuses() {
        val decision = OctaveAutomixSelector.select(args(secondsAvailable = 1.0))
        assertEquals(0, decision.style.id)
        assertEquals(0, decision.selected)
        assertEquals("refused", decision.strategy)
        assertFalse(decision.mixes)
        assertEquals(OctaveGate.UNKNOWN, decision.gate)
        assertTrue(decision.why.startsWith("timingAccuracy (1.00s runway"))
    }

    @Test
    fun missingAnalysisFallsBackToConstantPower() {
        val decision = OctaveAutomixSelector.select(args(haveAnalysis = false))
        assertEquals(1, decision.style.id)
        assertEquals(1, decision.selected)
        assertEquals("fallbackCrossFade", decision.strategy)
        assertTrue(decision.mixes)
        assertEquals(OctaveGate.UNKNOWN, decision.gate)
    }

    @Test
    fun withoutGenresOnlyTheFullCatalogStrategyRuns() {
        val decision = OctaveAutomixSelector.select(args(beatLocked = true))
        assertEquals("beatMatchedFilteredCrossFade", decision.strategy)
        assertEquals(8, decision.selected)
        assertEquals(8, decision.style.id)
        assertEquals(OctaveGate.UNKNOWN, decision.gate)
    }

    @Test
    fun danceGenresPickTheDanceStrategy() {
        val decision = OctaveAutomixSelector.select(
            args(
                beatLocked = true,
                outGenres = listOf(17),
                inGenres = listOf(17),
                outId = "a",
                inId = "b",
            ),
        )
        assertEquals("beatMatchedDance", decision.strategy)
        assertEquals(17, decision.selected)
        assertEquals(17, decision.style.id)
        assertEquals(OctaveGate.PASS, decision.gate)
    }

    @Test
    fun lowDanceabilitySkipsDanceStrategy() {
        val decision = OctaveAutomixSelector.select(
            args(
                beatLocked = true,
                outGenres = listOf(17),
                inGenres = listOf(17),
                outDanceability = 0.1,
            ),
        )
        assertEquals("beatMatchedFilteredCrossFade", decision.strategy)
        assertEquals(8, decision.selected)
    }

    @Test
    fun highAcousticnessSkipsDanceStrategy() {
        val decision = OctaveAutomixSelector.select(
            args(
                beatLocked = true,
                outGenres = listOf(17),
                inGenres = listOf(17),
                inAcousticness = 0.9,
            ),
        )
        assertEquals("beatMatchedFilteredCrossFade", decision.strategy)
        assertEquals(8, decision.selected)
    }

    @Test
    fun deadAirWithoutQuietHeadUsesGaplessRemoval() {
        val decision = OctaveAutomixSelector.select(
            args(deadAir = true, quietHeadSmart = false),
        )
        assertEquals("deadAirRemoval", decision.strategy)
        assertEquals(0, decision.selected)
        assertEquals(0, decision.style.id)
        assertFalse(decision.mixes)
    }

    @Test
    fun deniedGenreSkipsDeadAirRemoval() {
        val decision = OctaveAutomixSelector.select(
            args(
                deadAir = true,
                quietHeadSmart = false,
                outGenres = listOf(5),
                inGenres = listOf(5),
            ),
        )
        assertEquals("fallbackCrossFade", decision.strategy)
        assertEquals(1, decision.style.id)
        assertEquals(OctaveGate.FAIL, decision.gate)
    }

    @Test
    fun rackSubstitutionOnlyWhenRackIsUnavailable() {
        val withRack = OctaveAutomixSelector.select(
            args(beatLocked = true, outGenres = listOf(15), inGenres = listOf(15), canRack = true),
        )
        assertEquals("beatMatchedHipHop", withRack.strategy)
        assertEquals(18, withRack.selected)
        assertEquals(18, withRack.style.id)
        assertEquals(null, withRack.substitute)

        val withoutRack = OctaveAutomixSelector.select(
            args(beatLocked = true, outGenres = listOf(15), inGenres = listOf(15), canRack = false),
        )
        assertEquals(18, withoutRack.selected)
        assertEquals(8, withoutRack.style.id)
        assertEquals("render-substitute 18 \u2192 8", withoutRack.substitute)
    }

    @Test
    fun minBarsAndStretchPickTheLongFilter() {
        val decision = OctaveAutomixSelector.select(
            args(beatLocked = true, ratio = 1.25, barsAvailable = 16),
        )
        assertEquals(12, decision.selected)
        assertEquals(12, decision.style.id)
    }

    @Test
    fun shortRunwaySkipsToTheShortFilter() {
        val decision = OctaveAutomixSelector.select(
            args(beatLocked = true, barsAvailable = 0),
        )
        assertEquals(8, decision.selected)
        assertEquals(5, decision.style.id)
        assertEquals("short-runway 8 \u2192 5", decision.substitute)
    }

    @Test
    fun noFiltersSubstitutesTheDynamicFade() {
        val decision = OctaveAutomixSelector.select(
            args(beatLocked = true, canFilter = false),
        )
        assertEquals(8, decision.selected)
        assertEquals(7, decision.style.id)
        assertEquals("no-filters 8 \u2192 7", decision.substitute)
    }

    @Test
    fun tiedCandidatesAreChosenByThePairHash() {
        // djb2("a:c") is odd, djb2("a:b") is even, over the tied [17, 19].
        val odd = OctaveAutomixSelector.select(
            args(beatLocked = true, outGenres = listOf(17), inGenres = listOf(17), outId = "a", inId = "c"),
        )
        assertEquals(19, odd.selected)

        val even = OctaveAutomixSelector.select(
            args(beatLocked = true, outGenres = listOf(17), inGenres = listOf(17), outId = "a", inId = "b"),
        )
        assertEquals(17, even.selected)
    }

    @Test
    fun genreListRules() {
        assertFalse(OctaveAutomixSelector.genreListPasses(emptyList()))
        assertTrue(OctaveAutomixSelector.genreListPasses(listOf(17)))
        assertFalse(OctaveAutomixSelector.genreListPasses(listOf(3)))
        assertFalse(OctaveAutomixSelector.genreListPasses(listOf(17, 3)))
        assertFalse(OctaveAutomixSelector.genreListPasses(listOf(4, 5)))
    }
}
