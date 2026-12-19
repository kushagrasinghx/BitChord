package com.music.bitchord.playback.podcast

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the cases in podcast-speed.json. The web player (BitChord-PC) runs a
 * copy of the same file, so a rule changed here must change there too.
 */
class ShowSpeedTest {

    @Serializable
    private data class NextCase(val name: String, val current: Float, val expected: Float)

    @Serializable
    private data class KeyCase(val name: String, val showName: String?, val expected: String?)

    @Serializable
    private data class SpeedForCase(
        val name: String,
        val isPodcast: Boolean,
        val saved: Float?,
        val musicSpeed: Float,
        val inParty: Boolean,
        val expected: Float,
    )

    @Serializable
    private data class Cases(val next: List<NextCase>, val key: List<KeyCase>, val speedFor: List<SpeedForCase>)

    private val cases = Json.decodeFromString<Cases>(File("src/jvmTest/resources/podcast-speed.json").readText())

    @Test
    fun `next speed cases`() {
        cases.next.forEach { assertEquals(it.expected, nextSpeed(it.current), it.name) }
    }

    @Test
    fun `show key cases`() {
        cases.key.forEach { assertEquals(it.expected, showKey(it.showName), it.name) }
    }

    @Test
    fun `speed for cases`() {
        cases.speedFor.forEach {
            assertEquals(it.expected, speedFor(it.isPodcast, it.saved, it.musicSpeed, it.inParty), it.name)
        }
    }
}
