package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortLivedCacheTest {

    private var clock = 0L
    private val cache = ShortLivedCache<String, String>(ttlMs = 60_000, maxEntries = 2, now = { clock })

    @Test
    fun aValueIsServedUntilItsTimeIsUp() {
        cache.put("a", "page")
        clock = 59_999
        assertEquals("page", cache.get("a"))
        clock = 60_000
        assertNull("expired at the TTL", cache.get("a"))
    }

    @Test
    fun theLeastRecentlyUsedGoesWhenFull() {
        cache.put("a", "1")
        cache.put("b", "2")
        cache.get("a") // a is now the most recent
        cache.put("c", "3")
        assertNull("b was the least recently used", cache.get("b"))
        assertEquals("1", cache.get("a"))
        assertEquals("3", cache.get("c"))
    }

    @Test
    fun aMissIsNull() {
        assertNull(cache.get("nothing"))
    }
}
