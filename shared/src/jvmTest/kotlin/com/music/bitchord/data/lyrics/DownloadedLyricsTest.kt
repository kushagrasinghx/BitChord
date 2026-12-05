package com.music.bitchord.data.lyrics

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadedLyricsTest {

    @Test
    fun lyricsAndTranslationSurviveARoundTrip() = runBlocking {
        val directory = Files.createTempDirectory("downloaded-lyrics-test").toFile()
        val previous = DownloadedLyrics.dir
        DownloadedLyrics.dir = directory
        try {
            val source = listOf(
                LyricLine(
                    timeMs = 1_000,
                    text = "hello",
                    words = listOf(
                        LyricWord(
                            startMs = 1_000,
                            endMs = 1_500,
                            text = "hello",
                            syllables = listOf(
                                LyricSyllable(1_000, 1_200, 0, 2),
                                LyricSyllable(1_200, 1_500, 2, 5),
                            ),
                        ),
                    ),
                    background = LyricLine(1_300, "(hi)"),
                ),
                LyricLine(2_000, "world", sungUntilMs = 2_500),
            )
            DownloadedLyrics.saveLyrics(
                videoId = "track",
                source = "LRCLIB",
                plainLrc = "[00:01.00]hello\n[00:02.00]world",
                enhancedLrc = null,
                lines = source,
            )

            assertEquals(source, DownloadedLyrics.lyrics("track"))
            assertEquals("LRCLIB", DownloadedLyrics.read("track")?.source)

            val translated = listOf(LyricLine(1_000, "hola"), LyricLine(2_000, "mundo"))
            DownloadedLyrics.saveTranslation("track", "es", "en", translated, source)

            val stored = assertNotNull(DownloadedLyrics.translation("track", "es", source))
            assertEquals("en", stored.sourceLanguage)
            assertEquals(translated, DownloadedLyrics.toLines(stored.lines))
            // A different lyric sheet must not inherit the old translation.
            assertNull(DownloadedLyrics.translation("track", "es", source.drop(1)))

            DownloadedLyrics.delete("track")
            assertNull(DownloadedLyrics.lyrics("track"))
        } finally {
            DownloadedLyrics.dir = previous
            directory.deleteRecursively()
        }
    }

    @Test
    fun translationIsReadFromTheDownloadStoreBeforeTheNetwork() = runBlocking {
        val directory = Files.createTempDirectory("downloaded-lyrics-test").toFile()
        val server = MockWebServer()
        val previous = DownloadedLyrics.dir
        val previousEndpoint = LyricsTranslation.translationEndpoint
        server.start()
        DownloadedLyrics.dir = directory
        try {
            val source = listOf(LyricLine(0, "hello world"))
            val translated = listOf(LyricLine(0, "hola mundo"))
            DownloadedLyrics.saveLyrics("track", null, null, null, source)
            DownloadedLyrics.saveTranslation("track", "es", "en", translated, source)
            LyricsTranslation.clearMemoryCache()
            LyricsTranslation.translationEndpoint = server.url("/translate").toString()

            val result = assertIs<LyricsTranslation.Result.Translated>(
                LyricsTranslation.translate("track", source, "es"),
            )

            assertTrue(result.fromCache)
            assertEquals("hola mundo", result.lines.single().text)
            assertEquals(0, server.requestCount)
        } finally {
            LyricsTranslation.clearMemoryCache()
            LyricsTranslation.translationEndpoint = previousEndpoint
            DownloadedLyrics.dir = previous
            server.shutdown()
            directory.deleteRecursively()
        }
    }
}
