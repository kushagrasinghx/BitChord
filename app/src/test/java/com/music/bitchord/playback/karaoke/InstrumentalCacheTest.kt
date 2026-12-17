package com.music.bitchord.playback.karaoke

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstrumentalCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private fun buffer(blocks: Int, elapsedMs: Long): KaraokeBuffer {
        val page = java.nio.ShortBuffer.allocate(Instrumental.BLOCK * 2)
        return KaraokeBuffer(Instrumental(Array(blocks) { page }, 0L), elapsedMs)
    }

    @Test fun startsBeforeEndWhenAheadAndWaitsForSlowerInference() {
        assertFalse(buffer(1, 1500).ready(0, 180000, 1f, false))
        assertTrue(buffer(2, 6500).ready(0, 180000, 1f, false))
        assertFalse(buffer(2, 6500).ready(0, 180000, 2f, false))
        assertFalse(buffer(2, 20000).ready(0, 180000, 1f, false))
        assertTrue(buffer(24, 240000).ready(0, 180000, 1f, false))
        assertFalse(buffer(24, 240000).ready(0, -1, 1f, false))
    }

    @Test fun holdsOnForwardSeekOrLowWaterAndRefillsBeforeRestart() {
        val early = buffer(3, 9000)
        assertFalse(early.ready(24000, 180000, 1f, true))
        assertFalse(early.ready(13000, 180000, 1f, true))
        assertTrue(early.ready(12000, 180000, 1f, true))
        assertFalse(early.ready(12000, 180000, 1f, false))
        assertTrue(buffer(5, 15000).ready(12000, 180000, 1f, false))
    }

    @Test fun previewsExposeOnlyFlushedPagesAndNeverCountAsCacheHits() {
        val cache = InstrumentalCache(folder.root)
        val part = java.io.File(folder.root, "pending.tmp")
        val bytes = ByteArray(Instrumental.BLOCK * 4)
        bytes[0] = 45
        bytes[bytes.lastIndex - 1] = 67
        val preview = cache.Preview()
        part.writeBytes(ByteArray(16) + bytes)
        val first = preview.append(Instrumental.BLOCK.toLong(), 17500L)
        assertEquals(17500L, first.startUs)
        assertEquals(45, first.sample(0, 0))
        assertTrue(runCatching { preview.append(2L * Instrumental.BLOCK, 17500L) }.isFailure)
        part.appendBytes(bytes)
        val second = preview.append(2L * Instrumental.BLOCK, 17500L)
        assertEquals(Instrumental.BLOCK, first.frames)
        assertEquals(2 * Instrumental.BLOCK, second.frames)
        assertEquals(67, second.sample(Instrumental.BLOCK - 1, 1))
        assertEquals(45, second.sample(Instrumental.BLOCK, 0))
        assertNull(cache.read("pending"))
    }

    @Test fun changingWeightsNeverReplaysTheOldInstrumental() {
        val cache = InstrumentalCache(folder.root)
        cache.render("id|stream", 1) { it.write(byteArrayOf(1, 0, 0, 0)); 0L }
        val hq5 = instrumentalKey("newWeights", "id", "stream")
        assertNull(cache.read(hq5))
        cache.render(hq5, 1) { it.write(byteArrayOf(2, 0, 0, 0)); 0L }
        assertEquals(2, cache.read(hq5)!!.sample(0, 0))
        assertEquals(1, cache.read("id|stream")!!.sample(0, 0))
        assertNull(cache.read(instrumentalKey("otherWeights", "id", "stream")))
    }

    @Test fun reopeningDoesNotNeedInference() {
        val cache = InstrumentalCache(folder.root)
        cache.render("a", 1) { it.write(byteArrayOf(1,2,3,4)); 17500L }
        val again = InstrumentalCache(folder.root).read("a")!!
        assertEquals(17500L, again.startUs)
        assertEquals(513, again.sample(0, 0))
        assertNull(cache.read("another rendition"))
    }

    @Test fun abortedRenderLeavesNoCacheEntry() {
        val cache = InstrumentalCache(folder.root)
        assertTrue(runCatching { cache.render("a", 1) { it.write(ByteArray(20)); error("cancelled") } }.isFailure)
        assertNull(cache.read("a"))
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    // Seed existing disk entries before a reader maps them. Windows locks mapped
    // files against truncation and deletion until the GC releases the mapping.
    private fun seed(key: String, data: ByteArray): java.io.File {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return java.io.File(folder.root, "$hash.pcm").also { it.writeBytes(data) }
    }

    @Test fun truncatedFilesAreNotReplayed() {
        val cache = InstrumentalCache(folder.root)
        seed("a", ByteBuffer.allocate(20).putLong(2L).putLong(0L).array())
        assertNull(cache.read("a"))
    }

    @Test fun oldestEntryIsEvicted() {
        val cache = InstrumentalCache(folder.root, 42L)
        val oldest = seed("first", ByteBuffer.allocate(20).putLong(1L).putLong(0L).array())
        oldest.setLastModified(1000)
        cache.render("second", 1) { it.write(ByteArray(4)); 0L }
        cache.render("third", 1) { it.write(ByteArray(4)); 0L }
        assertFalse(oldest.exists())
        assertNull(cache.read("first"))
        assertNotNull(cache.read("second"))
        assertNotNull(cache.read("third"))
    }

    @Test fun overlappingWindowsKeepEverySampleInOrder() {
        for (count in listOf(3301, 220500, 220501, 441000, 591235)) {
            val sink = ByteArrayOutputStream()
            val writer = InstrumentalWriter(44100, sink, { it }, { x -> { x } }, {})
            val wave = FloatArray(count) { ((it % 149) - 74) / 100f }
            for (i in wave.indices step 963) {
                val part = wave.copyOfRange(i, minOf(count, i + 963))
                writer.push(part, FloatArray(part.size))
            }
            assertEquals(count.toLong(), writer.finish())
            val data = ByteBuffer.wrap(sink.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in wave.indices) {
                assertEquals(wave[i] * 1.010f, data[2*i] / 32768f, 0.00003f)
                assertEquals(0, data[2*i + 1].toInt())
            }
        }
    }
}
