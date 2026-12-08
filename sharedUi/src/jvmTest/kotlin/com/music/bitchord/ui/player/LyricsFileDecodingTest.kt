package com.music.bitchord.ui.player

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricsFileDecodingTest {

    @Test
    fun decodesUtf8AndStripsBom() {
        val raw = "\uFEFF[00:01.00]Hello world"
        val decoded = readLyricsStream(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)), 1024)
        assertEquals("[00:01.00]Hello world", decoded)
    }

    @Test
    fun decodesUtf16WithBom() {
        val payload = "[00:01.00]Unicode".toByteArray(Charsets.UTF_16LE)
        val withBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + payload
        val decoded = decodeLyricsBytes(withBom)
        assertEquals("[00:01.00]Unicode", decoded)
    }

    @Test
    fun rejectsBinaryAndOversizedFiles() {
        val binary = byteArrayOf(0x49, 0x44, 0x33, 0x00, 0x01, 0x02)
        assertNull(decodeLyricsBytes(binary))

        val large = "x".repeat(200).toByteArray(Charsets.UTF_8)
        assertNull(readLyricsStream(ByteArrayInputStream(large), maxBytes = 100))
    }
}
