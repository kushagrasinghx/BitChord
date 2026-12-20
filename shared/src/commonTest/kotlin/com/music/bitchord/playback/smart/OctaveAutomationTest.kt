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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OctaveAutomationTest {

    private val probes = listOf(0.0, 0.5, 1.0)

    @Test
    fun everyStyleEvaluatesFinitelyAtThreePoints() {
        assertEquals(19, OCTAVE_STYLE_CATALOG.size)
        for (style in OCTAVE_STYLE_CATALOG.values) {
            for (progress in probes) {
                for (incoming in listOf(false, true)) {
                    val v = style.valuesAt(progress, fadeSeconds = 8.0, incoming = incoming)
                    val values = listOf(
                        v.outGain, v.playerGain, v.tempoRate, v.lowPassHz,
                        v.highPassHz, v.lowResonance, v.highResonance,
                    )
                    assertTrue(
                        values.all { it.isFinite() },
                        "style ${style.id} at $progress incoming=$incoming produced $v",
                    )
                    assertTrue(v.outGain in 0.0..2.0, "style ${style.id} gain ${v.outGain}")
                    assertTrue(v.lowPassHz in 10.0..24000.0, "style ${style.id} lp ${v.lowPassHz}")
                    assertTrue(v.highPassHz in 0.0..24000.0, "style ${style.id} hp ${v.highPassHz}")
                }
            }
        }
    }

    @Test
    fun constantPowerGainFallsFromOneToZero() {
        val style = OCTAVE_STYLE_CATALOG.getValue(1)
        assertEquals(1.0, style.valuesAt(0.0, 8.0, incoming = false).outGain, 1e-9)
        // EaseIn(0.5) at 0.5 is 1 - 0.5^0.5 = 0.2929, so the gain is 0.7071.
        assertEquals(0.7071067811865476, style.valuesAt(0.5, 8.0, incoming = false).outGain, 1e-9)
        assertEquals(0.0, style.valuesAt(1.0, 8.0, incoming = false).outGain, 1e-9)
    }

    @Test
    fun gaplessFadesTheOutgoingSideOnlyAtTheEnd() {
        val style = OCTAVE_STYLE_CATALOG.getValue(0)
        assertEquals(1.0, style.valuesAt(0.0, 8.0, incoming = false).outGain, 1e-9)
        assertEquals(1.0, style.valuesAt(0.5, 8.0, incoming = false).outGain, 1e-9)
        assertEquals(0.0, style.valuesAt(1.0, 8.0, incoming = false).outGain, 1e-9)
        for (progress in probes) {
            assertEquals(1.0, style.valuesAt(progress, 8.0, incoming = true).outGain, 1e-9)
        }
    }

    @Test
    fun filterStyleClosesTheLowPassAcrossTheBlend() {
        val style = OCTAVE_STYLE_CATALOG.getValue(8)
        assertEquals(20000.0, style.valuesAt(0.0, 8.0, incoming = false).lowPassHz, 1e-6)
        assertEquals(200.0, style.valuesAt(1.0, 8.0, incoming = false).lowPassHz, 1e-6)
        val middle = style.valuesAt(0.5, 8.0, incoming = false).lowPassHz
        assertTrue(middle in 200.0..20000.0, "midpoint cutoff $middle")
    }

    @Test
    fun everyStyleRackEvaluatesFinitelyAtThreePoints() {
        for (style in OCTAVE_STYLE_CATALOG.values) {
            for (progress in probes) {
                for (incoming in listOf(false, true)) {
                    val rack = style.rackValuesAt(progress, fadeSeconds = 8.0, incoming = incoming)
                    assertTrue(
                        rack.values.all { it.isFinite() },
                        "style ${style.id} rack at $progress incoming=$incoming: $rack",
                    )
                }
            }
        }
        assertTrue(OCTAVE_STYLE_CATALOG.getValue(17).rackOutgoing.isNotEmpty())
        assertTrue(OCTAVE_STYLE_CATALOG.getValue(1).rackOutgoing.isEmpty())
    }

    @Test
    fun rackDelayValuesAreCarried() {
        val rack = OCTAVE_STYLE_CATALOG.getValue(15).rackValuesAt(0.5, 8.0, incoming = false)
        for (key in listOf("FX_DELAY_TIME", "FX_DELAY_FEEDBACK", "FX_DELAY_DRY_WET", "FX_MIXER_WET")) {
            assertTrue(rack.containsKey(key), "missing $key in ${rack.keys}")
        }
        // The repeater style carries its own GATER/REPEATER program.
        val repeater = OCTAVE_STYLE_CATALOG.getValue(17).rackValuesAt(0.5, 8.0, incoming = false)
        assertTrue(repeater.keys.any { it.startsWith("REPEATER_") }, "keys=${repeater.keys}")
    }

    @Test
    fun rackFilterIsFoldedIntoTheEffectiveCutoffs() {
        val style = OCTAVE_STYLE_CATALOG.getValue(17)
        val rack = style.rackValuesAt(1.0, 8.0, incoming = false)
        // Filter B is the closing low-pass, down to 20 Hz by the end.
        assertEquals(20.0, rack.getValue("FILTER_B_CUTOFF"), 1e-6)
        val effective = style.effectiveValuesAt(1.0, 8.0, incoming = false)
        assertTrue(effective.lowPassHz <= 20.0, "lp=${effective.lowPassHz}")
    }

    @Test
    fun everyRackParameterIsClassified() {
        val support = OCTAVE_STYLE_CATALOG.values.flatMap { it.rackSupport().entries }
        assertTrue(support.isNotEmpty())
        val rendered = support.filter { it.value == OctaveRackSupport.RENDERED }.map { it.key }.toSet()
        val folded = support.filter { it.value == OctaveRackSupport.FOLDED_INTO_FILTERS }.map { it.key }.toSet()
        val dataOnly = support.filter { it.value == OctaveRackSupport.DATA_ONLY }.map { it.key }.toSet()

        // The three buckets do not overlap.
        assertEquals(emptySet(), rendered intersect folded)
        assertEquals(emptySet(), rendered intersect dataOnly)
        assertEquals(emptySet(), folded intersect dataOnly)

        // The effects the app's DSP implements are classified as rendered
        // wherever the catalog actually automates them.
        for (param in listOf("REVERB_ON", "REPEATER_ON", "GATER_ON", "FLANGER_ON")) {
            assertTrue(param in rendered, "$param should be rendered")
        }
        // The phaser is implemented even though no extracted style drives it.
        assertTrue("PHASER_ON" in RENDERED_RACK_PARAMETERS)
        // Filters go through the LP/HP fold, not the rack stage.
        assertTrue(folded.all { it.startsWith("FILTER_") })
        // Anything unclassified would silently be neither heard nor documented.
        assertTrue(
            dataOnly.all { it !in RENDERED_RACK_PARAMETERS },
            "documented gaps must not claim to be rendered: $dataOnly",
        )
        // Each documented gap is a parameter BitChord's processor has no
        // control for; anything else appearing here is a regression.
        assertEquals(DOCUMENTED_UNSUPPORTED_RACK_PARAMETERS.keys, dataOnly)
        assertTrue(DOCUMENTED_UNSUPPORTED_RACK_PARAMETERS.values.all { it.isNotBlank() })
    }

    @Test
    fun catalogCoversEveryStyleTheSelectorCanRender() {
        for (style in OctaveAutomixSelector.renderStyles.values) {
            assertNotNull(OCTAVE_STYLE_CATALOG[style.id], "missing automation for style ${style.id}")
        }
    }

    @Test
    fun selectorMetadataMatchesTheAutomation() {
        for ((id, style) in OctaveAutomixSelector.renderStyles) {
            val data = OCTAVE_STYLE_CATALOG[id] ?: continue
            assertEquals(data.bars, style.bars, "bar requirement for style $id")
            assertEquals(data.usesFilterAutomation, style.usesFilter, "filter use for style $id")
            assertEquals(data.usesTempoAutomation, style.usesTempoAutomation, "tempo use for style $id")
        }
    }
}
