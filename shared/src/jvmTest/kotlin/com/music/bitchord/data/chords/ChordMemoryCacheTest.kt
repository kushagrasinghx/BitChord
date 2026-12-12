package com.music.azmusic.data.chords

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

class ChordMemoryCacheTest {
    @Test fun expiresUsingMonotonicAge() {
        var now = 100L
        val cache = ChordMemoryCache<String, String>(2, 50) { now }
        cache.put("a", "chart")
        now = 149
        assertEquals("chart", cache["a"])
        now = 150
        assertNull(cache["a"])
    }
    @Test fun capacityEvictsLeastRecentlyUsedEntry() {
        val cache = ChordMemoryCache<String, String>(2, 1000) { 0L }
        cache.put("a", "A")
        cache.put("b", "B")
        assertEquals("A", cache["a"])
        cache.put("c", "C")
        assertNull(cache["b"])
        assertEquals("A", cache["a"])
        assertEquals("C", cache["c"])
    }
    @Test fun overwriteRefreshesEntryAge() {
        var now = 0L
        val cache = ChordMemoryCache<String, String>(1, 100) { now }
        cache.put("key", "old")
        now = 99
        cache.put("key", "new")
        now = 100
        assertEquals("new", cache["key"])
        now = 199
        assertNull(cache["key"])
    }
    @Test fun rejectsUnboundedOrNonpositiveConfiguration() {
        assertFailsWith<IllegalArgumentException> { ChordMemoryCache<String, String>(0, 100) }
        assertFailsWith<IllegalArgumentException> { ChordMemoryCache<String, String>(1, 0) }
    }
}
