package com.music.bitchord.playback.podcast

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the cases in podcast-skip.json. The web player (BitChord-PC) runs a
 * copy of the same file, so a rule changed here must change there too.
 */
class PodcastSkipTest {

    @Serializable
    private data class SkipCase(val name: String, val positionMs: Long, val durationMs: Long, val deltaMs: Long, val expected: Long)

    @Serializable
    private data class Cases(val skip: List<SkipCase>)

    private val cases = Json.decodeFromString<Cases>(File("src/jvmTest/resources/podcast-skip.json").readText())

    @Test
    fun `skip cases`() {
        cases.skip.forEach { assertEquals(it.expected, skipTargetMs(it.positionMs, it.durationMs, it.deltaMs), it.name) }
    }

    @Test
    fun `amounts`() {
        assertEquals(15_000L, SKIP_BACK_MS)
        assertEquals(30_000L, SKIP_FORWARD_MS)
    }
}
