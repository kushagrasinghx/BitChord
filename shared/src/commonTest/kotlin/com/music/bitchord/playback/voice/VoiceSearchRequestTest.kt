package com.music.bitchord.playback.voice

import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceSearchRequestTest {

    private fun browse(id: String, type: BrowseType) =
        SearchResult.Browse(BrowseItem(id, "Title", "Subtitle", null, type))

    private fun song(id: String) = SearchResult.Track(
        Song(videoId = id, title = "Song", artist = "Artist", thumbnailUrl = null),
    )

    @Test
    fun `free form query keeps the spoken words`() {
        val request = VoiceSearchRequest.from(emptyMap(), "play blinding lights")
        assertEquals(VoiceSearchRequest.Focus.ANY, request.focus)
        assertEquals("play blinding lights", request.searchQuery)
        assertFalse(request.isEmpty)
    }

    @Test
    fun `song focus joins title and artist`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.focus" to "vnd.android.cursor.item/audio",
                "android.intent.extra.title" to "Blinding Lights",
                "android.intent.extra.artist" to "The Weeknd",
            ),
            query = "blinding lights",
        )
        assertEquals(VoiceSearchRequest.Focus.SONG, request.focus)
        assertEquals("Blinding Lights The Weeknd", request.searchQuery)
    }

    @Test
    fun `artist focus uses only the artist name`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.focus" to "vnd.android.cursor.item/artist",
                "android.intent.extra.artist" to "Radiohead",
            ),
        )
        assertEquals(VoiceSearchRequest.Focus.ARTIST, request.focus)
        assertEquals("Radiohead", request.searchQuery)
    }

    @Test
    fun `album focus keeps album and artist`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.focus" to "vnd.android.cursor.item/album",
                "android.intent.extra.album" to "After Hours",
                "android.intent.extra.artist" to "The Weeknd",
            ),
        )
        assertEquals(VoiceSearchRequest.Focus.ALBUM, request.focus)
        assertEquals("After Hours The Weeknd", request.searchQuery)
    }

    @Test
    fun `playlist focus uses the playlist name`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.focus" to "vnd.android.cursor.item/playlist",
                "android.intent.extra.playlist" to "Late Night Drive",
            ),
        )
        assertEquals(VoiceSearchRequest.Focus.PLAYLIST, request.focus)
        assertEquals("Late Night Drive", request.searchQuery)
    }

    @Test
    fun `recognized focus with no matching name falls back to the query`() {
        val request = VoiceSearchRequest.from(
            mapOf("android.intent.extra.focus" to "vnd.android.cursor.item/album"),
            query = "After Hours",
        )
        assertEquals(VoiceSearchRequest.Focus.ALBUM, request.focus)
        assertEquals("After Hours", request.searchQuery)
    }

    @Test
    fun `unsupported focus falls back to unstructured search`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.focus" to "vnd.android.cursor.item/genre",
                "android.intent.extra.artist" to "Radiohead",
            ),
            query = "alternative rock",
        )
        assertEquals(VoiceSearchRequest.Focus.ANY, request.focus)
        assertEquals("alternative rock", request.searchQuery)
    }

    @Test
    fun `legacy keys and short focus values still work`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.media.focus" to "song",
                "android.intent.extra.media.title" to "Blinding Lights",
                "android.intent.extra.media.artist" to "The Weeknd",
            ),
        )
        assertEquals(VoiceSearchRequest.Focus.SONG, request.focus)
        assertEquals("Blinding Lights The Weeknd", request.searchQuery)
    }

    @Test
    fun `standard values take precedence and blank values allow a legacy fallback`() {
        val request = VoiceSearchRequest.from(
            mapOf(
                "android.intent.extra.focus" to "vnd.android.cursor.item/album",
                "android.intent.extra.media.focus" to "playlist",
                "android.intent.extra.album" to "After Hours",
                "android.intent.extra.media.album" to "Dawn FM",
                "android.intent.extra.artist" to "  ",
                "android.intent.extra.media.artist" to "The Weeknd",
            ),
        )
        assertEquals(VoiceSearchRequest.Focus.ALBUM, request.focus)
        assertEquals("After Hours The Weeknd", request.searchQuery)
    }

    @Test
    fun `query is read out of extras when no argument is passed`() {
        val request = VoiceSearchRequest.from(mapOf("query" to "  daft punk  "))
        assertEquals("daft punk", request.searchQuery)
    }

    @Test
    fun `nothing said is empty`() {
        assertTrue(VoiceSearchRequest.from(emptyMap(), "   ").isEmpty)
        assertTrue(VoiceSearchRequest.from(mapOf("android.intent.extra.artist" to "  ")).isEmpty)
    }

    @Test
    fun `album focus picks the album page`() {
        val request = VoiceSearchRequest(album = "After Hours", focus = VoiceSearchRequest.Focus.ALBUM)
        val picked = request.pickBrowse(
            listOf(browse("UC123", BrowseType.ARTIST), browse("MPREb_after", BrowseType.ALBUM), song("v1")),
        )
        assertEquals("MPREb_after", picked?.browseId)
    }

    @Test
    fun `artist focus falls back to a channel id`() {
        val request = VoiceSearchRequest(artist = "Radiohead", focus = VoiceSearchRequest.Focus.ARTIST)
        // A parser that typed the row loosely still resolves to the artist.
        val picked = request.pickBrowse(listOf(browse("UCradiohead", BrowseType.OTHER)))
        assertEquals("UCradiohead", picked?.browseId)
    }

    @Test
    fun `playlist focus picks a playlist page`() {
        val request = VoiceSearchRequest(playlist = "Drive", focus = VoiceSearchRequest.Focus.PLAYLIST)
        val picked = request.pickBrowse(listOf(browse("VLPLdrive", BrowseType.PLAYLIST), browse("MPREb_x", BrowseType.ALBUM)))
        assertEquals("VLPLdrive", picked?.browseId)
    }

    @Test
    fun `song focus never picks a page`() {
        val request = VoiceSearchRequest(title = "Creep", focus = VoiceSearchRequest.Focus.SONG)
        assertNull(request.pickBrowse(listOf(browse("MPREb_x", BrowseType.ALBUM))))
    }

    @Test
    fun `focus with no matching collection returns null`() {
        val request = VoiceSearchRequest(album = "Nothing Here", focus = VoiceSearchRequest.Focus.ALBUM)
        assertNull(request.pickBrowse(listOf(song("v1"), song("v2"))))
    }
}
