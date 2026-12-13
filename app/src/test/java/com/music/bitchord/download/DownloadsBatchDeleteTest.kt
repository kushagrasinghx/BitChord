package com.music.bitchord.download

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadsBatchDeleteTest {

    @Test
    fun `pruneIds removes only selected videoIds and preserves remaining entries`() {
        val saved = mapOf(
            "v1" to "file:///music/1.m4a",
            "v2" to "file:///music/2.m4a",
            "v3" to "file:///music/3.m4a",
        )
        val result = Downloads.pruneIds(saved, setOf("v1", "v3", "missing"))
        assertEquals(mapOf("v2" to "file:///music/2.m4a"), result)
    }
}
