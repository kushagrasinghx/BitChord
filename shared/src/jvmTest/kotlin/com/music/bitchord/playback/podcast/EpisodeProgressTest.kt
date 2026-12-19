package com.music.bitchord.playback.podcast

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the cases in podcast-progress.json. The web player (BitChord-PC) runs a
 * copy of the same file, so a rule changed here must change there too.
 */
class EpisodeProgressTest {

    @Serializable
    private data class ResumeCase(val name: String, val progress: EpisodeProgress?, val expected: Long)

    @Serializable
    private data class AdvanceCase(
        val name: String,
        val before: EpisodeProgress?,
        val positionMs: Long,
        val durationMs: Long,
        val after: EpisodeProgress,
    )

    @Serializable
    private data class Cases(val resume: List<ResumeCase>, val advance: List<AdvanceCase>)

    private val cases = Json.decodeFromString<Cases>(File("src/jvmTest/resources/podcast-progress.json").readText())

    @Test
    fun `resume cases`() {
        cases.resume.forEach { assertEquals(it.expected, resumeAtMs(it.progress), it.name) }
    }

    @Test
    fun `advance cases`() {
        cases.advance.forEach {
            assertEquals(it.after, it.before.advance(it.positionMs, it.durationMs, now = 1000), it.name)
        }
    }
}
