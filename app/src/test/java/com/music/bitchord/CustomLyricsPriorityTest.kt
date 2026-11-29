package com.music.bitchord

import com.music.bitchord.data.lyrics.CustomLyricsStore
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.ui.InitialLyricsChoice
import com.music.bitchord.ui.resolveInitialLyricsChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class CustomLyricsPriorityTest {

    private lateinit var tempDir: java.io.File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("bitchord-priority-test").toFile()
        CustomLyricsStore.storageDir = tempDir
    }

    @After
    fun tearDown() {
        CustomLyricsStore.storageDir = null
        tempDir.deleteRecursively()
    }

    @Test
    fun `saved custom lyrics take priority even before duration arrives or when online sources are disabled`() {
        assertEquals(
            InitialLyricsChoice.CUSTOM,
            resolveInitialLyricsChoice(
                hasCustomLyrics = true,
                hasOnlineSources = false,
                hasLocalFile = false,
                durationMs = 0L,
            ),
        )
        assertEquals(
            InitialLyricsChoice.CUSTOM,
            resolveInitialLyricsChoice(
                hasCustomLyrics = true,
                hasOnlineSources = true,
                hasLocalFile = true,
                durationMs = 180_000L,
            ),
        )
    }

    @Test
    fun `without custom lyrics automatic rules preserve duration gate and disabled sources`() {
        assertEquals(
            InitialLyricsChoice.WAIT_FOR_DURATION,
            resolveInitialLyricsChoice(
                hasCustomLyrics = false,
                hasOnlineSources = true,
                hasLocalFile = false,
                durationMs = 0L,
            ),
        )
        assertEquals(
            InitialLyricsChoice.DISABLED,
            resolveInitialLyricsChoice(
                hasCustomLyrics = false,
                hasOnlineSources = false,
                hasLocalFile = false,
                durationMs = 180_000L,
            ),
        )
        assertEquals(
            InitialLyricsChoice.AUTOMATIC,
            resolveInitialLyricsChoice(
                hasCustomLyrics = false,
                hasOnlineSources = true,
                hasLocalFile = false,
                durationMs = 180_000L,
            ),
        )
    }

    @Test
    fun `custom lyrics shadow online lookup until deleted`() {
        val videoId = "track_priority_1"
        val customLrc = "[00:01.00]<00:01.00>Custom <00:01.50>line"
        val onlineFallback = LyricsRepository.Result(
            source = LyricsSource.LRCLIB,
            lines = listOf(LyricLine(1_000L, "Online line")),
        )

        var onlineCalls = 0
        fun resolve(): List<LyricLine>? {
            val custom = CustomLyricsStore.getParsed(videoId)
            if (custom != null) return custom
            onlineCalls++
            return onlineFallback.lines
        }

        assertNotNull(CustomLyricsStore.save(videoId, customLrc))
        val first = resolve()
        assertNotNull(first)
        assertEquals(0, onlineCalls)
        assertTrue(first!!.any { it.isWordSynced && it.text == "Custom line" })

        assertTrue(CustomLyricsStore.delete(videoId))
        assertFalse(CustomLyricsStore.hasCustomLyrics(videoId))
        assertNull(CustomLyricsStore.getParsed(videoId))

        val afterDelete = resolve()
        assertEquals(1, onlineCalls)
        assertEquals(listOf("Online line"), afterDelete?.map { it.text })
    }
}
