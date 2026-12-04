package com.music.bitchord.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalTagEditorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `writes and reads ID3v2 tags on MP3 while preserving audio payload`() {
        val mp3 = tmp.newFile("sample.mp3")
        val audioStub = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        mp3.writeBytes(audioStub)

        val tags = AudioTags(title = "Midnight City", artist = "M83", album = "HUWD", year = "2011", genre = "Synthpop")
        assertTrue(LocalTagEditor.writeTags(mp3, tags))

        val read = LocalTagEditor.readTags(mp3)
        assertEquals(tags, read)
        assertTrue(mp3.readBytes().takeLast(audioStub.size) == audioStub.toList())
    }

    @Test
    fun `writes and reads Vorbis comments on FLAC while preserving audio frames`() {
        val flac = tmp.newFile("sample.flac")
        // Minimal valid fLaC stream with 1 STREAMINFO block (type 0, last=1, len=4) + 2 audio bytes
        val stream = byteArrayOf(
            'f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(),
            0x80.toByte(), 0x00, 0x00, 0x04, 1, 2, 3, 4,
            0xAA.toByte(), 0xBB.toByte(),
        )
        flac.writeBytes(stream)

        val tags = AudioTags(title = "Intro", artist = "The xx", album = "xx", year = "2009", genre = "Indie")
        assertTrue(LocalTagEditor.writeTags(flac, tags))

        val read = LocalTagEditor.readTags(flac)
        assertEquals(tags, read)
        val finalBytes = flac.readBytes()
        assertEquals(0xAA.toByte(), finalBytes[finalBytes.size - 2])
        assertEquals(0xBB.toByte(), finalBytes[finalBytes.size - 1])
    }
}
