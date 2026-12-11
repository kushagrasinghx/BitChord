package com.music.bitchord.data.lyrics

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LyricsTranslationPersistenceTest {
    @Test
    fun translatedLyricsAreReadFromDiskAfterMemoryCacheIsCleared() = runBlocking {
        val server = MockWebServer()
        val directory = Files.createTempDirectory("lyrics-translation-test").toFile()
        val previousDirectory = LyricsTranslation.cacheDir
        val previousLegacyDirectory = LyricsTranslation.legacyCacheDir
        val previousEndpoint = LyricsTranslation.translationEndpoint
        server.start()
        try {
            LyricsTranslation.cacheDir = directory
            LyricsTranslation.legacyCacheDir = null
            LyricsTranslation.translationEndpoint = server.url("/translate").toString()
            LyricsTranslation.clearMemoryCache()
            server.enqueue(
                MockResponse().setBody("""[[["hola","hello world",null,null]],null,"en"]"""),
            )

            val source = listOf(LyricLine(timeMs = 0, text = "hello world"))
            val first = assertIs<LyricsTranslation.Result.Translated>(
                LyricsTranslation.translate("persistent-test-track", source, "es"),
            )
            assertFalse(first.fromCache)
            assertEquals("hola", first.lines.single().text)

            LyricsTranslation.clearMemoryCache()
            val second = assertIs<LyricsTranslation.Result.Translated>(
                LyricsTranslation.translate("persistent-test-track", source, "es"),
            )

            assertTrue(second.fromCache)
            assertEquals(first.lines, second.lines)
            assertEquals(1, server.requestCount)
        } finally {
            LyricsTranslation.clearMemoryCache()
            LyricsTranslation.cacheDir = previousDirectory
            LyricsTranslation.legacyCacheDir = previousLegacyDirectory
            LyricsTranslation.translationEndpoint = previousEndpoint
            server.shutdown()
            directory.deleteRecursively()
        }
    }
}
