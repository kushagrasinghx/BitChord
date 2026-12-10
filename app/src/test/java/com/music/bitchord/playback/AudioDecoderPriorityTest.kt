package com.music.bitchord.playback

import com.music.bitchord.data.settings.OutputPcmMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDecoderPriorityTest {

    private val flac = AudioDecoders.Format.FLAC
    private val aac = AudioDecoders.Format.AAC

    private val inproc = "c2.android.inproc.flac.decoder"
    private val platform = "c2.android.flac.decoder"
    private val google = "OMX.google.flac.decoder"
    private val samsung = "c2.sec.flac.decoder"
    private val samsungOmx = "OMX.SEC.FLAC.Decoder"

    @Test
    fun formatForNamesAllFourMimes() {
        assertEquals(flac, AudioDecoders.formatFor("audio/flac"))
        assertEquals(aac, AudioDecoders.formatFor("audio/mp4a-latm"))
        assertEquals(AudioDecoders.Format.OPUS, AudioDecoders.formatFor("audio/opus"))
        assertEquals(AudioDecoders.Format.MP3, AudioDecoders.formatFor("audio/mpeg"))
        assertNull(AudioDecoders.formatFor("audio/eac3"))
    }

    @Test
    fun kindOfNamesEveryKnownDecoder() {
        assertEquals(AudioDecoders.Kind.INPROC, AudioDecoders.kindOf(flac, inproc))
        assertEquals(AudioDecoders.Kind.PLATFORM, AudioDecoders.kindOf(flac, platform))
        assertEquals(AudioDecoders.Kind.GOOGLE, AudioDecoders.kindOf(flac, google))
        assertEquals(AudioDecoders.Kind.SAMSUNG, AudioDecoders.kindOf(flac, samsung))
        assertEquals(AudioDecoders.Kind.SAMSUNG, AudioDecoders.kindOf(flac, samsungOmx))
        assertEquals(AudioDecoders.Kind.UNKNOWN, AudioDecoders.kindOf(flac, "c2.qti.flac.decoder"))
    }

    @Test
    fun vorbisHasAListButNoInprocDecoder() {
        val vorbis = AudioDecoders.Format.VORBIS
        assertEquals(vorbis, AudioDecoders.formatFor("audio/vorbis"))
        assertEquals(
            AudioDecoders.Kind.PLATFORM,
            AudioDecoders.kindOf(vorbis, "c2.android.vorbis.decoder"),
        )
        assertEquals(
            AudioDecoders.Kind.GOOGLE,
            AudioDecoders.kindOf(vorbis, "OMX.google.vorbis.decoder"),
        )
        // No system ships an in-process Vorbis decoder: the name is unknown
        // rather than first.
        assertEquals(
            AudioDecoders.Kind.UNKNOWN,
            AudioDecoders.kindOf(vorbis, "c2.android.inproc.vorbis.decoder"),
        )
        val entries = listOf("OMX.google.vorbis.decoder", "c2.android.vorbis.decoder")
            .map { AudioDecoders.Entry(it, AudioDecoders.kindOf(vorbis, it)) }
        assertEquals(
            listOf("OMX.google.vorbis.decoder", "c2.android.vorbis.decoder"),
            AudioDecoders.defaultOrder(vorbis, entries).map { it.name },
        )
    }

    @Test
    fun kindOfFollowsTheFormat() {
        assertEquals(
            AudioDecoders.Kind.INPROC,
            AudioDecoders.kindOf(aac, "c2.android.inproc.aac.decoder"),
        )
        assertEquals(
            AudioDecoders.Kind.PLATFORM,
            AudioDecoders.kindOf(aac, "c2.android.aac.decoder"),
        )
        assertEquals(
            AudioDecoders.Kind.GOOGLE,
            AudioDecoders.kindOf(aac, "OMX.google.aac.decoder"),
        )
        // A FLAC name under the AAC format is not a decoder of it.
        assertEquals(AudioDecoders.Kind.UNKNOWN, AudioDecoders.kindOf(aac, platform))
    }

    @Test
    fun samsungStaysOutOfTheDefaultSet() {
        val enabled = AudioDecoders.defaultEnabled(listOf(inproc, platform, google, samsung, samsungOmx))
        assertEquals(setOf(inproc, platform, google), enabled)
    }

    @Test
    fun priorityOrderDecidesWhoPlaysFirst() {
        val ordered = AudioDecoders.applyPriority(
            listOf(platform, inproc, google),
            order = listOf(google, platform, inproc),
            enabled = setOf(platform, inproc, google),
        ) { it }
        assertEquals(listOf(google, platform, inproc), ordered)
    }

    @Test
    fun untickedDecodersAreSkipped() {
        val ordered = AudioDecoders.applyPriority(
            listOf(platform, inproc, google),
            order = listOf(inproc, platform, google),
            enabled = setOf(platform),
        ) { it }
        assertEquals(listOf(platform), ordered)
    }

    @Test
    fun samsungCanBeOptedBackIn() {
        val ordered = AudioDecoders.applyPriority(
            listOf(platform, samsung),
            order = listOf(samsung, platform),
            enabled = setOf(platform, samsung),
        ) { it }
        assertEquals(listOf(samsung, platform), ordered)
    }

    @Test
    fun candidatesNeverNamedKeepSystemOrderBehindRankedOnes() {
        val ordered = AudioDecoders.applyPriority(
            listOf(inproc, platform, "c2.qti.flac.decoder"),
            order = listOf(platform, inproc),
            enabled = setOf(inproc, platform, "c2.qti.flac.decoder"),
        ) { it }
        assertEquals(listOf(platform, inproc, "c2.qti.flac.decoder"), ordered)
    }

    @Test
    fun preferenceMatchingIgnoresCase() {
        val ordered = AudioDecoders.applyPriority(
            listOf("OMX.SEC.FLAC.Decoder", platform),
            order = listOf("omx.sec.flac.decoder", platform),
            enabled = setOf("omx.sec.flac.decoder", platform),
        ) { it }
        assertEquals(listOf("OMX.SEC.FLAC.Decoder", platform), ordered)
    }

    @Test
    fun emptyPreferenceFallsBackToTheCandidatesUntouched() {
        val candidates = listOf(platform, samsung)
        assertTrue(AudioDecoders.applyPriority(candidates, order = listOf(inproc), enabled = setOf(inproc)) { it } == candidates)
        assertTrue(AudioDecoders.applyPriority<String>(emptyList(), order = listOf(platform), enabled = setOf(platform)) { it }.isEmpty())
    }

    @Test
    fun defaultOrderMovesInprocFirst() {
        val entries = listOf(platform, samsung, google).map { AudioDecoders.Entry(it, AudioDecoders.kindOf(flac, it)) }
        // No in-process decoder on this list: order stands.
        assertEquals(listOf(platform, samsung, google), AudioDecoders.defaultOrder(flac, entries).map { it.name })
        val withInproc = (entries + AudioDecoders.Entry(inproc, AudioDecoders.Kind.INPROC)).shuffled()
        assertEquals(inproc, AudioDecoders.defaultOrder(flac, withInproc).first().name)
    }

    @Test
    fun defaultOrderIsPerFormat() {
        val entries = listOf("c2.android.aac.decoder", "c2.android.inproc.aac.decoder")
            .map { AudioDecoders.Entry(it, AudioDecoders.kindOf(aac, it)) }
        assertEquals(
            "c2.android.inproc.aac.decoder",
            AudioDecoders.defaultOrder(aac, entries).first().name,
        )
    }

    @Test
    fun floatGuardSkipsSamsungWhenFloatRequested() {
        val ordered = listOf(samsung, platform, inproc)
        assertEquals(
            listOf(platform, inproc),
            AudioDecoders.applyFloatGuard(flac, ordered, OutputPcmMode.FLOAT_32) { it },
        )
    }

    @Test
    fun floatGuardKeepsSamsungOnSixteenBit() {
        val ordered = listOf(samsung, platform)
        assertTrue(AudioDecoders.applyFloatGuard(flac, ordered, OutputPcmMode.PCM_16) { it } == ordered)
    }

    @Test
    fun floatGuardFallsThroughToFfmpegWhenSamsungIsAllThereIs() {
        assertTrue(
            AudioDecoders.applyFloatGuard(flac, listOf(samsung), OutputPcmMode.FLOAT_32) { it }.isEmpty(),
        )
    }

    @Test
    fun floatGuardLeavesOtherFormatsAlone() {
        val ordered = listOf("c2.sec.aac.decoder", "c2.android.aac.decoder")
        assertTrue(AudioDecoders.applyFloatGuard(aac, ordered, OutputPcmMode.FLOAT_32) { it } == ordered)
    }
}
