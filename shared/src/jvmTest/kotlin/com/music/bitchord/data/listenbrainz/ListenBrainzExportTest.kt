package com.music.bitchord.data.listenbrainz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ListenBrainzExportTest {

    @Test
    fun exportLineAcceptsFloatListenedAt() {
        val line = """{"inserted_at":1714564800.0,"listened_at":1714564800.0,"track_metadata":{"track_name":"Creep","artist_name":"Radiohead","release_name":"Pablo Honey","additional_info":{"duration_ms":238000.0,"recording_mbid":"b5c1f2f0-0000-0000-0000-000000000000"},"mbid_mapping":{"recording_mbid":"b5c1f2f0-0000-0000-0000-000000000000"}}}"""

        val listen = assertNotNull(ListenBrainzExport.parseListenLine(line))

        assertEquals(1714564800L, listen.listenedAt)
        assertEquals("Creep", listen.title)
        assertEquals("Radiohead", listen.artist)
        assertEquals("Pablo Honey", listen.album)
        assertEquals(238000L, listen.durationMs)
        assertEquals("b5c1f2f0-0000-0000-0000-000000000000", listen.recordingMbid)
    }

    @Test
    fun exportLineStillAcceptsIntegerListenedAt() {
        val line = """{"listened_at":1714564800,"track_metadata":{"track_name":"Creep","artist_name":"Radiohead"}}"""

        val listen = assertNotNull(ListenBrainzExport.parseListenLine(line))

        assertEquals(1714564800L, listen.listenedAt)
        assertEquals("Creep", listen.title)
    }
}
