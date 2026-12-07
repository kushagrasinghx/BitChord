package com.music.bitchord.data.innertube

import com.music.bitchord.data.YtMusicRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddToPlaylistMembershipTest {
    private fun parse(body: String) = InnertubeParser.parseAddToPlaylistMembership(Json.parseToJsonElement(body).jsonObject)

    @Test
    fun `only explicit answers resolve rows in a partial dialog`() {
        val membership = parse(
            """
            {"contents":[{"addToPlaylistRenderer":{"playlists":[
              {"playlistAddToOptionRenderer":{"playlistId":"VLPLpresent","containsSelectedVideos":"ALL"}},
              {"playlistAddToOptionRenderer":{"playlistId":"PLabsent","containsSelectedVideos":"NONE"}},
              {"playlistAddToOptionRenderer":{"playlistId":"PLtrue","containsSelectedVideos":true}},
              {"playlistAddToOptionRenderer":{"playlistId":"PLfalse","containsSelectedVideos":false}},
              {"playlistAddToOptionRenderer":{"playlistId":"PLunknown","containsSelectedVideos":"SOME"}},
              {"playlistAddToOptionRenderer":{"playlistId":"PLmalformed","containsSelectedVideos":"false"}},
              {"playlistAddToOptionRenderer":{"playlistId":"PLmissing"}}
            ]}}]}
            """.trimIndent(),
        )
        assertEquals(mapOf("PLpresent" to true, "PLabsent" to false, "PLtrue" to true, "PLfalse" to false), membership)
    }

    @Test
    fun `conflicting answers and failed or renderer-free envelopes resolve nothing`() {
        val conflict = """{"items":[{"playlistAddToOptionRenderer":{"playlistId":"VLPL1","containsSelectedVideos":"ALL"}},{"playlistAddToOptionRenderer":{"playlistId":"PL1","containsSelectedVideos":"NONE"}}]}"""
        val failed = """{"error":{"code":403},"playlistAddToOptionRenderer":{"playlistId":"PL1","containsSelectedVideos":"NONE"}}"""
        assertEquals(emptyMap(), parse(conflict))
        assertEquals(emptyMap(), parse(failed))
        assertEquals(emptyMap(), parse("""{"contents":[]}"""))
    }

    @Test
    fun `only YouTube video IDs are accepted for membership lookup`() {
        assertTrue(YtMusicRepository.supportsPlaylistMembership("abcdefghijk"))
        assertFalse(YtMusicRepository.supportsPlaylistMembership("content://media/external/audio/media/1"))
        assertFalse(YtMusicRepository.supportsPlaylistMembership("file:///Music/song.mp3"))
        assertFalse(YtMusicRepository.supportsPlaylistMembership("local:12345"))
    }
}
