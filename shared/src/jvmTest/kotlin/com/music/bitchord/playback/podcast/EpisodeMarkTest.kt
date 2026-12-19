package com.music.bitchord.playback.podcast

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the cases in podcast-progress-ui.json. The web player (BitChord-PC) runs
 * a copy of the same file, so a rule changed here must change there too.
 */
class EpisodeMarkTest {

    @Serializable
    private data class Expected(val kind: String, val fraction: Float? = null, val leftMs: Long? = null)

    @Serializable
    private data class MarkCase(val name: String, val progress: EpisodeProgress?, val expected: Expected)

    @Serializable
    private data class MarkPlayedCase(val name: String, val before: EpisodeProgress?, val after: EpisodeProgress)

    @Serializable
    private data class Cases(val mark: List<MarkCase>, val markPlayed: List<MarkPlayedCase>)

    private val cases = Json.decodeFromString<Cases>(File("src/jvmTest/resources/podcast-progress-ui.json").readText())

    @Test
    fun `episode mark cases`() {
        cases.mark.forEach {
            val want = when (it.expected.kind) {
                "none" -> EpisodeMark.None
                "played" -> EpisodeMark.Played
                else -> EpisodeMark.Started(it.expected.fraction!!, it.expected.leftMs!!)
            }
            assertEquals(want, episodeMark(it.progress), it.name)
        }
    }

    @Test
    fun `mark played cases`() {
        cases.markPlayed.forEach { assertEquals(it.after, it.before.markedPlayed(now = 7), it.name) }
    }
}
