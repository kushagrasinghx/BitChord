package com.music.bitchord.data.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class CacheLimitClampTest {

    @Test
    fun `allows cache limits down to 64 MB`() {
        assertEquals(64L * 1024 * 1024, AppSettings.clampCacheLimit(64L * 1024 * 1024))
        assertEquals(128L * 1024 * 1024, AppSettings.clampCacheLimit(128L * 1024 * 1024))
        assertEquals(256L * 1024 * 1024, AppSettings.clampCacheLimit(256L * 1024 * 1024))
        assertEquals(AppSettings.MIN_CACHE_LIMIT_BYTES, AppSettings.clampCacheLimit(10L * 1024 * 1024))
    }

    @Test
    fun `maps values past max to unlimited`() {
        assertEquals(
            AppSettings.UNLIMITED_CACHE_LIMIT_BYTES,
            AppSettings.clampCacheLimit(AppSettings.MAX_CACHE_LIMIT_BYTES + 1L),
        )
    }
}
