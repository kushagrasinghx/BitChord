package com.music.bitchord.data.lyrics

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomLyricsTest {

    private lateinit var tempDir: java.io.File

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("bitchord-custom-lyrics-test").toFile()
        CustomLyricsStore.storageDir = tempDir
    }

    @AfterTest
    fun tearDown() {
        CustomLyricsStore.storageDir = null
        tempDir.deleteRecursively()
    }

    @Test
    fun parsesPlainTextAndSkipsMetadataTags() {
        val raw = """
            [ti:Sample Song]
            [ar:Sample Artist]
            
            First line
            Second line
        """.trimIndent()

        val parsed = CustomLyrics.parseWithFormat(raw)
        assertNotNull(parsed)
        assertEquals(CustomLyricsFormat.PLAIN, parsed.format)
        assertEquals(2, parsed.lineCount)
        assertEquals(listOf("First line", "Second line"), parsed.lines.map { it.text })
        assertTrue(parsed.lines.all { it.timeMs == 0L && !it.isWordSynced })
    }

    @Test
    fun parsesStandardLrcWithTimestampsAndBom() {
        val raw = "\uFEFF[ti:Track]\n[00:02.50]Line one\n[00:06.750]Line two\n[00:10.00][00:20.00]Chorus"

        val parsed = CustomLyrics.parseWithFormat(raw)
        assertNotNull(parsed)
        assertEquals(CustomLyricsFormat.LINE_SYNCED, parsed.format)
        val sung = parsed.lines.filterNot { it.isGap }
        assertEquals(listOf("Line one", "Line two", "Chorus", "Chorus"), sung.map { it.text })
        assertEquals(listOf(2_500L, 6_750L, 10_000L, 20_000L), sung.map { it.timeMs })
        assertTrue(sung.none { it.isWordSynced })
    }

    @Test
    fun parsesEnhancedLrcWithoutTrailingCloseStamp() {
        val raw = """
            [00:06.63]<00:06.92>Hold <00:07.64>me <00:08.50>close
            [00:10.00]<00:10.10>Never <00:10.80>let <00:11.40>go
        """.trimIndent()

        val parsed = CustomLyrics.parseWithFormat(raw)
        assertNotNull(parsed)
        assertEquals(CustomLyricsFormat.WORD_SYNCED, parsed.format)
        val sung = parsed.lines.filterNot { it.isGap }
        assertEquals(2, sung.size)
        assertEquals("Hold me close", sung[0].text)
        assertTrue(sung[0].isWordSynced)
        assertEquals(listOf("Hold", "me", "close"), sung[0].words.map { it.text })
        assertEquals(listOf(6_920L, 7_640L, 8_500L), sung[0].words.map { it.startMs })
        assertEquals(10_000L, sung[0].words.last().endMs)
    }

    @Test
    fun parsesEnhancedLrcWithClosingStampAndSyllables() {
        val raw = "[00:30.18]<00:30.189>long <00:31.839>e<00:31.996>nough<00:32.529>"

        val parsed = CustomLyrics.parseWithFormat(raw)
        assertNotNull(parsed)
        assertEquals(CustomLyricsFormat.WORD_SYNCED, parsed.format)
        val line = parsed.lines.single { !it.isGap }
        assertEquals("long enough", line.text)
        assertEquals(listOf("long", "enough"), line.words.map { it.text })
        assertEquals(2, line.words[1].syllables.size)
        assertEquals(32_529L, line.words[1].endMs)
    }

    @Test
    fun rejectsBlankAndMetadataOnlyInput() {
        assertNull(CustomLyrics.parse(""))
        assertNull(CustomLyrics.parse("   \n\t  "))
        assertNull(CustomLyrics.parse("[ti:Only Header]\n[ar:Nobody]"))
    }

    @Test
    fun persistsPerSongAcrossCacheClearsAndDeletesCleanly() {
        val trackA = "dQw4w9WgXcQ"
        val trackB = "local:file:///storage/emulated/0/Music/track:01.flac"
        val lrcA = "[00:01.00]<00:01.00>Hello <00:01.50>world"
        val lrcB = "[00:02.00]Another song"

        assertFalse(CustomLyricsStore.hasCustomLyrics(trackA))
        assertNotNull(CustomLyricsStore.save(trackA, lrcA))
        assertNotNull(CustomLyricsStore.save(trackB, lrcB))
        assertTrue(CustomLyricsStore.hasCustomLyrics(trackA))
        assertTrue(CustomLyricsStore.hasCustomLyrics(trackB))

        // Clearing the in-memory cache forces reads back from disk.
        CustomLyricsStore.clearCache()
        assertEquals(lrcA, CustomLyricsStore.getRaw(trackA))
        assertEquals(lrcB, CustomLyricsStore.getRaw(trackB))
        val parsedA = CustomLyricsStore.getParsed(trackA)
        assertNotNull(parsedA)
        assertTrue(parsedA.any { it.isWordSynced })

        // Overwrite trackA and verify updated text persists.
        val updatedA = "Plain replacement"
        assertNotNull(CustomLyricsStore.save(trackA, updatedA))
        CustomLyricsStore.clearCache()
        assertEquals(updatedA, CustomLyricsStore.getRaw(trackA))

        // Delete trackA without affecting trackB.
        assertTrue(CustomLyricsStore.delete(trackA))
        CustomLyricsStore.clearCache()
        assertFalse(CustomLyricsStore.hasCustomLyrics(trackA))
        assertNull(CustomLyricsStore.getRaw(trackA))
        assertEquals(lrcB, CustomLyricsStore.getRaw(trackB))
    }

    @Test
    fun rejectsOversizedInputWithoutWriting() {
        val huge = "a".repeat(CustomLyrics.MAX_BYTES + 64)
        assertNull(CustomLyricsStore.save("hugeTrack", huge))
        assertFalse(CustomLyricsStore.hasCustomLyrics("hugeTrack"))
    }

    @Test
    fun formatsProviderLyricsForEditingPreservingTimingMode() {
        val wordSynced = listOf(
            LyricLine(0L, ""),
            LyricLine(
                timeMs = 6_630L,
                text = "Hold me close",
                words = listOf(
                    LyricWord(6_920L, 7_640L, "Hold"),
                    LyricWord(7_640L, 8_500L, "me"),
                    LyricWord(8_500L, 9_100L, "close"),
                ),
            ),
        )
        val formattedWord = CustomLyrics.formatForEditing(wordSynced)
        assertFalse(formattedWord.startsWith("[00:00.00]"))
        val reparsedWord = CustomLyrics.parseWithFormat(formattedWord)
        assertNotNull(reparsedWord)
        assertEquals(CustomLyricsFormat.WORD_SYNCED, reparsedWord.format)
        assertEquals("Hold me close", reparsedWord.lines.single { !it.isGap }.text)

        val lineSynced = listOf(
            LyricLine(0L, ""),
            LyricLine(5_000L, "First line"),
            LyricLine(9_500L, "Second line"),
        )
        val formattedLine = CustomLyrics.formatForEditing(lineSynced)
        val reparsedLine = CustomLyrics.parseWithFormat(formattedLine)
        assertNotNull(reparsedLine)
        assertEquals(CustomLyricsFormat.LINE_SYNCED, reparsedLine.format)
        assertEquals(listOf("First line", "Second line"), reparsedLine.lines.filterNot { it.isGap }.map { it.text })

        val plain = listOf(LyricLine(0L, "Line A"), LyricLine(0L, "Line B"))
        val formattedPlain = CustomLyrics.formatForEditing(plain)
        assertEquals("Line A\nLine B", formattedPlain)
    }

    @Test
    fun detectsWhetherPreFilledProviderLyricsWereActuallyEdited() {
        val initial = "[00:06.63]<00:06.92>Hold <00:07.64>me <00:08.50>close"
        assertFalse(CustomLyrics.hasMeaningfulEdit(initial, initial))
        assertFalse(CustomLyrics.hasMeaningfulEdit(initial, "  $initial\r\n"))
        assertTrue(
            CustomLyrics.hasMeaningfulEdit(
                initial,
                "[00:06.63]<00:06.92>Hold <00:07.64>me <00:08.50>tight",
            ),
        )
    }

    @Test
    fun warmIndexReflectsSavedAndDeletedTracks() {
        assertNotNull(CustomLyricsStore.save("indexedA", "[00:01.00]Line"))
        CustomLyricsStore.clearCache()
        CustomLyricsStore.warmIndex()

        assertTrue(CustomLyricsStore.hasCustomLyrics("indexedA"))
        assertFalse(CustomLyricsStore.hasCustomLyrics("indexedB"))

        assertNotNull(CustomLyricsStore.save("indexedB", "Plain text"))
        assertTrue(CustomLyricsStore.hasCustomLyrics("indexedB"))

        assertTrue(CustomLyricsStore.delete("indexedA"))
        assertFalse(CustomLyricsStore.hasCustomLyrics("indexedA"))
    }
}
