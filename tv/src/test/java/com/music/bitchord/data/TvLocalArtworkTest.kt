package com.music.bitchord.data

import com.music.bitchord.data.remote.EmbeddedArt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class TvLocalArtworkTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(8 + payload.size)
        out.putInt(8 + payload.size)
        out.put(type.toByteArray(Charsets.US_ASCII))
        out.put(payload)
        return out.array()
    }

    @Test
    fun `extractMp4CoverWithReader extracts covr JPEG even after large mdat offset`() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x11, 0x22, 0x33, 0x44)
        val dataHeader = ByteBuffer.allocate(8 + fakeJpeg.size).apply {
            putInt(13) // JPEG
            putInt(0)  // locale
            put(fakeJpeg)
        }.array()
        val ilst = box("ilst", box("covr", box("data", dataHeader)))
        val metaPayload = ByteArray(4 + ilst.size).apply {
            System.arraycopy(ilst, 0, this, 4, ilst.size)
        }
        val moov = box("moov", box("udta", box("meta", metaPayload)))
        val ftyp = box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(4))

        // Simulate a 25 MB mdat atom preceding moov without allocating 25 MB in memory.
        val mdatSize = 25L * 1024 * 1024
        val mdatHeader = ByteBuffer.allocate(8).apply {
            putInt(mdatSize.toInt())
            put("mdat".toByteArray(Charsets.US_ASCII))
        }.array()
        val moovOffset = ftyp.size.toLong() + mdatSize
        val totalSize = moovOffset + moov.size

        val reader = object : EmbeddedArt.Reader {
            override val size: Long = totalSize
            override fun read(offset: Long, length: Int): ByteArray {
                val out = ByteArrayOutputStream()
                for (i in 0 until length) {
                    val pos = offset + i
                    if (pos >= totalSize) break
                    val b = when {
                        pos < ftyp.size -> ftyp[pos.toInt()]
                        pos < ftyp.size + mdatHeader.size -> mdatHeader[(pos - ftyp.size).toInt()]
                        pos < moovOffset -> 0
                        else -> moov[(pos - moovOffset).toInt()]
                    }
                    out.write(b.toInt())
                }
                return out.toByteArray()
            }
        }

        val extracted = TvLocalArtwork.extractMp4CoverWithReader(reader)
        assertNotNull(extracted)
        assertArrayEquals(fakeJpeg, extracted)
    }
}
