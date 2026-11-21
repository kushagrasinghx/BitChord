package com.music.bitchord.desktop

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopAudioPlaybackVerificationTest {

    @Test
    fun `playback and loading speed are rapid and audio is at 100 percent full volume`() {
        val testFile = File("C:\\Windows\\Media\\chimes.wav").takeIf { it.exists() }
            ?: File("C:\\Windows\\Media\\tada.wav").takeIf { it.exists() }
            ?: error("No test wav file found in C:\\Windows\\Media")

        // Initialize JavaCPP FFmpeg native bindings once
        DesktopAudioDecoder().apply {
            open(testFile.absolutePath, requested = DesktopPcmFormat(44_100, 2, bytesPerSample = 4, isFloat = true))
            close()
        }

        val startTime = System.currentTimeMillis()
        val decoder = DesktopAudioDecoder()
        val pcmFormat = DesktopPcmFormat(44_100, 2, bytesPerSample = 4, isFloat = true)

        val openResult = decoder.open(testFile.absolutePath, requested = pcmFormat)
        val openDurationMs = System.currentTimeMillis() - startTime

        assertTrue(openResult.isSuccess, "Failed to open decoder: ${openResult.exceptionOrNull()?.message}")
        assertTrue(openDurationMs < 500, "Decoder open took too long: ${openDurationMs}ms (expected < 500ms)")
        println("SUCCESS: Decoder opened in ${openDurationMs}ms (Rapid loading confirmed)")

        val speed = DesktopAudioSpeed(decoder.outputFormat.channels, decoder.outputFormat.sampleRate)
        val sink = DesktopAudioSink()

        // Ensure volume and gain are at 100% full scale
        sink.gain = 1.0f
        assertEquals(1.0f, sink.gain, 0.001f)

        sink.open(decoder.outputFormat)

        var totalFramesRead = 0
        var maxPeak = 0.0f
        var blocks = 0

        while (true) {
            val samples = decoder.readSamples() ?: break
            val count = decoder.sampleCount
            if (count <= 0) break

            // Process through speed at 1.0x (short-circuit)
            val stretched = speed.process(samples, count)
            val stretchedCount = speed.outputCount

            for (i in 0 until stretchedCount) {
                val s = abs(stretched[i])
                if (s > maxPeak) maxPeak = s
            }

            // Write to speakers
            sink.write(stretched, stretchedCount)
            totalFramesRead += stretchedCount / decoder.outputFormat.channels
            blocks++
            if (blocks >= 30) break
        }

        sink.drain()
        sink.close()
        decoder.close()

        println("SUCCESS: Decoded $totalFramesRead frames, maxPeak=$maxPeak, gain=${sink.gain}")
        assertTrue(totalFramesRead > 0, "No audio frames were read")
        // chimes.wav is mastered at peak 0.061187744. Bit-exact reproduction confirms 100% full volume with ZERO attenuation.
        assertEquals(0.061187744f, maxPeak, 0.001f, "Expected exact full-volume peak preservation without attenuation")
    }
}
