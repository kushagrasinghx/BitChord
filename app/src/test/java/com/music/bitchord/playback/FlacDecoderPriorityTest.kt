package com.music.bitchord.playback

import com.music.bitchord.data.settings.OutputPcmMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlacDecoderPriorityTest {

    private val inproc = "c2.android.inproc.flac.decoder"
    private val platform = "c2.android.flac.decoder"
    private val google = "OMX.google.flac.decoder"
    private val samsung = "c2.sec.flac.decoder"
    private val samsungOmx = "OMX.SEC.FLAC.Decoder"

    @Test
    fun kindOfNamesEveryKnownDecoder() {
        assertEquals(FlacDecoders.Kind.INPROC, FlacDecoders.kindOf(inproc))
        assertEquals(FlacDecoders.Kind.PLATFORM, FlacDecoders.kindOf(platform))
        assertEquals(FlacDecoders.Kind.GOOGLE, FlacDecoders.kindOf(google))
        assertEquals(FlacDecoders.Kind.SAMSUNG, FlacDecoders.kindOf(samsung))
        assertEquals(FlacDecoders.Kind.SAMSUNG, FlacDecoders.kindOf(samsungOmx))
        assertEquals(FlacDecoders.Kind.UNKNOWN, FlacDecoders.kindOf("c2.qti.flac.decoder"))
    }

    @Test
    fun samsungStaysOutOfTheDefaultSet() {
        val enabled = FlacDecoders.defaultEnabled(listOf(inproc, platform, google, samsung, samsungOmx))
        assertEquals(setOf(inproc, platform, google), enabled)
    }

    @Test
    fun priorityOrderDecidesWhoPlaysFirst() {
        val candidates = listOf(platform, inproc, google)
        val ordered = FlacDecoders.applyPriority(
            candidates,
            order = listOf(google, platform, inproc),
            enabled = candidates.toSet(),
        ) { it }
        assertEquals(listOf(google, platform, inproc), ordered)
    }

    @Test
    fun untickedDecodersAreSkipped() {
        val ordered = FlacDecoders.applyPriority(
            listOf(platform, inproc, google),
            order = listOf(inproc, platform, google),
            enabled = setOf(platform),
        ) { it }
        assertEquals(listOf(platform), ordered)
    }

    @Test
    fun samsungCanBeOptedBackIn() {
        val ordered = FlacDecoders.applyPriority(
            listOf(platform, samsung),
            order = listOf(samsung, platform),
            enabled = setOf(platform, samsung),
        ) { it }
        assertEquals(listOf(samsung, platform), ordered)
    }

    @Test
    fun candidatesNeverNamedKeepSystemOrderBehindRankedOnes() {
        val ordered = FlacDecoders.applyPriority(
            listOf(inproc, platform, "c2.qti.flac.decoder"),
            order = listOf(platform, inproc),
            enabled = setOf(inproc, platform, "c2.qti.flac.decoder"),
        ) { it }
        assertEquals(listOf(platform, inproc, "c2.qti.flac.decoder"), ordered)
    }

    @Test
    fun preferenceMatchingIgnoresCase() {
        val ordered = FlacDecoders.applyPriority(
            listOf("OMX.SEC.FLAC.Decoder", platform),
            order = listOf("omx.sec.flac.decoder", platform),
            enabled = setOf("omx.sec.flac.decoder", platform),
        ) { it }
        assertEquals(listOf("OMX.SEC.FLAC.Decoder", platform), ordered)
    }

    @Test
    fun emptyPreferenceFallsBackToTheCandidatesUntouched() {
        val candidates = listOf(platform, samsung)
        assertTrue(FlacDecoders.applyPriority(candidates, order = listOf(inproc), enabled = setOf(inproc)) { it } == candidates)
        assertTrue(FlacDecoders.applyPriority<String>(emptyList(), order = listOf(platform), enabled = setOf(platform)) { it }.isEmpty())
    }

    @Test
    fun floatGuardSkipsSamsungWhenFloatRequested() {
        val ordered = listOf(samsung, platform, inproc)
        assertEquals(
            listOf(platform, inproc),
            FlacDecoders.applyFloatGuard(ordered, OutputPcmMode.FLOAT_32) { it },
        )
    }

    @Test
    fun floatGuardKeepsSamsungOnSixteenBit() {
        val ordered = listOf(samsung, platform)
        assertTrue(FlacDecoders.applyFloatGuard(ordered, OutputPcmMode.PCM_16) { it } == ordered)
    }

    @Test
    fun floatGuardFallsThroughToFfmpegWhenSamsungIsAllThereIs() {
        assertTrue(
            FlacDecoders.applyFloatGuard(listOf(samsung), OutputPcmMode.FLOAT_32) { it }.isEmpty(),
        )
    }

    @Test
    fun defaultOrderMovesInprocFirst() {
        val entries = listOf(platform, samsung, google).map { FlacDecoders.Entry(it, FlacDecoders.kindOf(it)) }
        // No in-process decoder on this list: order stands.
        assertEquals(listOf(platform, samsung, google), FlacDecoders.defaultOrder(entries).map { it.name })
        val withInproc = (entries + FlacDecoders.Entry(inproc, FlacDecoders.Kind.INPROC)).shuffled()
        assertEquals(inproc, FlacDecoders.defaultOrder(withInproc).first().name)
    }
}
