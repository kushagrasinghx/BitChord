package com.music.bitchord.playback

import androidx.test.platform.app.InstrumentationRegistry
import com.music.bitchord.playback.smart.AutomixModels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class KaraokeRenderTest {
    @Test fun rendersStereoAcrossAWindowBoundary() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        AutomixModels.install(context)
        val model = AutomixModels.KARAOKE_UVR
        assertTrue("Download karaoke model", AutomixModels.ensureDownloaded(model))
        val rate = 44100
        val frames = 16 * rate
        val pcm = java.io.File.createTempFile("sing-test", ".pcm", context.cacheDir)
        try {
            pcm.outputStream().buffered().use { out ->
                repeat(frames) { i ->
                    for (hz in listOf(220, 330)) {
                        val sample = (8192 * sin(i * (2 * Math.PI * hz / rate))).toInt()
                        out.write(sample)
                        out.write(sample shr 8)
                    }
                }
            }
            KaraokeSeparator(AutomixModels.path(model), 2).use { separator ->
                val stem = requireNotNull(separator.separateFile(pcm, frames, rate.toDouble()))
                assertEquals(frames * 2, stem.interleaved.size)
                assertTrue(stem.interleaved.all { it.isFinite() })
                assertTrue(stem.interleaved.any { kotlin.math.abs(it) > 0.001f })
            }
        } finally {
            pcm.delete()
        }
        Unit
    }
}
