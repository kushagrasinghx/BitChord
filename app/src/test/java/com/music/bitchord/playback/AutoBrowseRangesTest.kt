package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoBrowseRangesTest {
    private fun browse(range: IntRange, bytes: (Int) -> Long): List<IntRange> =
        autoBrowseRangeItems(range, { it..it }, { bytes(it.first) }, { it })

    @Test
    fun all543TracksAreReachableInOrderWithTheirOriginalIndices() {
        val sizes: (Int) -> Long = { if (it % 3 == 0) 2400L else 400L }
        fun tracks(range: IntRange): List<Int> = browse(range, sizes).flatMap {
            if (it.first == it.last) listOf(it.first) else tracks(it)
        }
        assertEquals((0 until 543).toList(), tracks(0 until 543))
        assertEquals(listOf(0..271, 272..542), browse(0 until 543, sizes))
    }

    @Test
    fun smallResponsesStayFlatAndTheLastTrackIsSelectable() {
        assertEquals((510..542).map { it..it }, browse(510..542) { 900L })
        assertEquals(emptyList<IntRange>(), browse(0 until 0) { 900L })
    }
}
