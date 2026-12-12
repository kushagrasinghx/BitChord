package com.music.bitchord

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import com.music.bitchord.data.sources.AtmosOutput
import com.music.bitchord.playback.AudioRouting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Atmos capability row has to answer two different questions without
 * conflating them: whether this phone can render Atmos, and whether the route
 * the music is on can carry it. A generic Spatializer is neither.
 */
class AtmosOutputTest {

    private fun decide(
        decoder: Boolean = false,
        dolbyEffect: Boolean = false,
        kind: AudioRouting.Kind = AudioRouting.Kind.PHONE,
        encodings: Set<Int> = emptySet(),
        spatializer: AtmosOutput.SpatializerState = AtmosOutput.SpatializerState(),
    ) = AtmosOutput.decide(
        decoder = decoder,
        dolbyEffect = dolbyEffect,
        routeKind = kind,
        routeName = "test",
        encodings = encodings,
        spatializer = spatializer,
    )

    @Test
    fun `a local decoder keeps Atmos available on a normal output route`() {
        val state = decide(decoder = true, encodings = setOf(AudioFormat.ENCODING_PCM_16BIT))

        assertTrue(state.supported)
        assertTrue(state.deviceSupportsAtmos)
        assertFalse(state.outputSupportsAtmos)
        assertEquals(AtmosOutput.Unsupported.NONE, state.unsupported)
    }

    @Test
    fun `an Atmos passthrough output is enough without a local decoder`() {
        val state = decide(
            kind = AudioRouting.Kind.HDMI,
            encodings = setOf(AudioFormat.ENCODING_E_AC3_JOC),
        )

        assertFalse(state.decoder)
        assertTrue(state.outputSupportsAtmos)
        assertTrue(state.supported)
        assertEquals(setOf(AudioFormat.ENCODING_E_AC3_JOC), state.route.encodings)
    }

    @Test
    fun `plain E-AC-3 does not count as Atmos`() {
        val state = decide(
            kind = AudioRouting.Kind.HDMI,
            encodings = setOf(AudioFormat.ENCODING_E_AC3),
        )

        assertTrue(state.route.supportsEac3)
        assertFalse(state.outputSupportsAtmos)
        assertFalse(state.supported)
    }

    @Test
    fun `generic spatializer support is not Dolby Atmos`() {
        val spatializer = AtmosOutput.SpatializerState(
            deviceSupportsSpatialization = true,
            available = true,
            enabled = true,
            canSpatializeFivePointOne = true,
        )
        val state = decide(
            kind = AudioRouting.Kind.PHONE,
            encodings = setOf(AudioFormat.ENCODING_PCM_16BIT),
            spatializer = spatializer,
        )

        assertTrue(state.spatializer.available)
        assertTrue(state.spatializer.canSpatializeFivePointOne)
        assertFalse(state.outputSupportsAtmos)
        assertFalse(state.supported)
    }

    @Test
    fun `a vendor Dolby effect is a device capability`() {
        val state = decide(dolbyEffect = true, encodings = setOf(AudioFormat.ENCODING_PCM_16BIT))

        assertTrue(state.deviceSupportsAtmos)
        assertTrue(state.supported)
    }

    @Test
    fun `Dolby MAT, TrueHD and AC-4 can carry Atmos`() {
        val atmosEncodings = listOf(
            AudioFormat.ENCODING_DOLBY_MAT,
            AudioFormat.ENCODING_DOLBY_TRUEHD,
            AudioFormat.ENCODING_AC4,
        )
        atmosEncodings.forEach { encoding ->
            val state = decide(
                kind = AudioRouting.Kind.HDMI,
                encodings = setOf(encoding),
            )
            assertTrue("encoding $encoding should carry Atmos", state.outputSupportsAtmos)
        }
    }

    @Test
    fun `the route is reported alongside the decision`() {
        val state = decide(kind = AudioRouting.Kind.BLUETOOTH, encodings = emptySet())

        assertEquals(AudioRouting.Kind.BLUETOOTH, state.route.kind)
        assertEquals("test", state.route.name)
        assertFalse(state.supported)
    }

    @Test
    fun `HDMI eARC is classified as HDMI`() {
        assertEquals(AudioRouting.Kind.HDMI, AudioRouting.kindOf(AudioDeviceInfo.TYPE_HDMI_EARC))
    }
}
