package com.music.bitchord.playback.podcast

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the cases in podcast-continue.json. The web player (BitChord-PC) runs
 * a copy of the same file, so a rule changed here must change there too.
 */
class ContinueListeningTest {

    @Serializable
    private data class ContinueCase(val name: String, val limit: Int, val all: Map<String, EpisodeProgress>, val expected: List<String>)

    @Serializable
    private data class AdvanceCase(
        val name: String,
        val before: EpisodeProgress?,
        val positionMs: Long,
        val durationMs: Long,
        val now: Long,
        val after: EpisodeProgress,
    )

    @Serializable
    private data class Cases(@SerialName("continue") val shelf: List<ContinueCase>, val advance: List<AdvanceCase>)

    private val cases = Json.decodeFromString<Cases>(File("src/jvmTest/resources/podcast-continue.json").readText())

    @Test
    fun `continue listening cases`() {
        cases.shelf.forEach { assertEquals(it.expected, continueListening(it.all, it.limit).map { (id, _) -> id }, it.name) }
    }

    @Test
    fun `advance keeps the snapshot`() {
        cases.advance.forEach { assertEquals(it.after, it.before.advance(it.positionMs, it.durationMs, it.now), it.name) }
    }

    @Test
    fun `the default limit is 20`() {
        val all = (1..25).associate { "e$it" to EpisodeProgress(900_000, 3_600_000, false, it.toLong(), title = "E$it") }
        assertEquals(20, continueListening(all).size)
    }
}
