package com.music.bitchord

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.DynamicLruCacheEvictor
import com.music.bitchord.playback.sortCachedSongsForOffline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet

@UnstableApi
class OfflineBackupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Minimal in-memory [Cache] double for exercising [DynamicLruCacheEvictor]
     * on the JVM without requiring Android framework SQLite.
     */
    private class FakeCache(private val evictor: DynamicLruCacheEvictor) : Cache {
        private val spansByKey = linkedMapOf<String, TreeSet<CacheSpan>>()
        private var currentBytes = 0L

        fun putSpan(key: String, position: Long, length: Long, timestamp: Long): CacheSpan {
            val span = CacheSpan(key, position, length, timestamp, File("/tmp/$key-$position"))
            evictor.onStartFile(this, key, position, length)
            spansByKey.getOrPut(key) { TreeSet() }.add(span)
            currentBytes += length
            evictor.onSpanAdded(this, span)
            return span
        }

        fun touchSpan(oldSpan: CacheSpan, newTimestamp: Long): CacheSpan {
            val updated = CacheSpan(oldSpan.key, oldSpan.position, oldSpan.length, newTimestamp, oldSpan.file)
            spansByKey[oldSpan.key]?.apply {
                remove(oldSpan)
                add(updated)
            }
            evictor.onSpanTouched(this, oldSpan, updated)
            return updated
        }

        override fun removeSpan(span: CacheSpan) {
            val removed = spansByKey[span.key]?.remove(span) == true
            if (removed) {
                currentBytes -= span.length
                if (spansByKey[span.key]?.isEmpty() == true) {
                    spansByKey.remove(span.key)
                }
                evictor.onSpanRemoved(this, span)
            }
        }

        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> =
            TreeSet(spansByKey[key].orEmpty())

        override fun getKeys(): MutableSet<String> = spansByKey.keys.toMutableSet()
        override fun getCacheSpace(): Long = currentBytes
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = getCachedSpans(key)
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = File("/tmp/$key")
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            spansByKey[key]?.toList()?.forEach(::removeSpan)
        }
        override fun isCached(key: String, position: Long, length: Long): Boolean =
            spansByKey[key]?.any { it.position <= position && it.position + it.length >= position + length } == true
        override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata =
            androidx.media3.datasource.cache.DefaultContentMetadata.EMPTY
    }

    @Test
    fun `dynamic lru evictor evicts oldest spans when byte cap is exceeded`() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 250L,
            headBytes = 0L, // disable head protection to test pure LRU ordering
            headBudgetBytes = 0L,
        )
        val cache = FakeCache(evictor)

        cache.putSpan("track1", position = 0L, length = 100L, timestamp = 100L)
        cache.putSpan("track2", position = 0L, length = 100L, timestamp = 200L)
        // Touch track1 so track2 becomes the least recently used.
        val t1 = cache.getCachedSpans("track1").first()
        cache.touchSpan(t1, newTimestamp = 300L)

        // Adding 120 bytes exceeds 250 -> track2 (timestamp 200) must be evicted.
        cache.putSpan("track3", position = 0L, length = 120L, timestamp = 400L)

        assertTrue(cache.keys.contains("track1"))
        assertFalse(cache.keys.contains("track2"))
        assertTrue(cache.keys.contains("track3"))
        assertEquals(220L, cache.cacheSpace)
    }

    @Test
    fun `dynamic lru evictor protects heads until budget then releases oldest under pressure`() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 250L,
            headBytes = 50L,
            headBudgetBytes = 100L,
        )
        val cache = FakeCache(evictor)

        // Head span for track1 (100 bytes, protected) and tail span for track1 (100 bytes, LRU).
        cache.putSpan("track1", position = 0L, length = 100L, timestamp = 100L)
        cache.putSpan("track1", position = 100L, length = 100L, timestamp = 200L)

        // New tail span for track2 (100 bytes) pushes total to 300 > 250.
        // Track1's tail (100 bytes) is evicted while its protected head remains.
        cache.putSpan("track2", position = 100L, length = 100L, timestamp = 300L)
        assertEquals(200L, cache.cacheSpace)
        assertTrue(cache.isCached("track1", 0L, 100L))
        assertFalse(cache.isCached("track1", 100L, 100L))

        // Lowering maxBytes to 100L evicts non-head track2 first while keeping track1's protected head.
        evictor.maxBytes = 100L
        evictor.applyNow(cache)
        assertEquals(100L, cache.cacheSpace)
        assertTrue(cache.isCached("track1", 0L, 100L))
        assertFalse(cache.isCached("track2", 100L, 100L))

        // Lowering maxBytes below the protected head size releases and evicts the protected head too.
        evictor.maxBytes = 50L
        evictor.applyNow(cache)
        assertEquals(0L, cache.cacheSpace)
        assertFalse(cache.isCached("track1", 0L, 100L))
    }

    @Test
    fun `sortCachedSongsForOffline orders by lastUsedMs descending then playCount descending`() {
        fun song(id: String) = Song(
            videoId = id,
            title = id,
            artist = "Artist",
            thumbnailUrl = null,
            fromAutoplay = false,
        )
        val a = AudioCache.CachedSong(
            song = song("a"),
            origin = AudioCache.Origin.YOUTUBE,
            bytes = 1024L,
            lastUsedMs = 1_000L,
            complete = true,
            playCount = 10,
        )
        val b = AudioCache.CachedSong(
            song = song("b"),
            origin = AudioCache.Origin.YOUTUBE,
            bytes = 1024L,
            lastUsedMs = 2_000L,
            complete = true,
            playCount = 1,
        )
        val c = AudioCache.CachedSong(
            song = song("c"),
            origin = AudioCache.Origin.JIOSAAVN,
            bytes = 2048L,
            lastUsedMs = 2_000L,
            complete = true,
            playCount = 5,
        )

        val sorted = sortCachedSongsForOffline(listOf(a, b, c))
        assertEquals(listOf("c", "b", "a"), sorted.map { it.song.videoId })
    }
}
