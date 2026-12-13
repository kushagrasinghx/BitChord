package com.music.bitchord

import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.WatchTarget
import com.music.bitchord.ui.artistRadioTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which station an artist page's Radio button asks for.
 *
 * The page's own Mix is what the header offered; the song-seeded fallback only
 * exists for pages that never carried one, so it must not win over a real
 * target when both are present.
 */
class ArtistRadioTargetTest {

    private fun page(
        radio: WatchTarget? = null,
        songs: UiState<List<Song>> = UiState.Success(emptyList()),
    ) = DetailPage(
        browseId = "UC_artist",
        title = "An Artist",
        subtitle = "An Artist",
        thumbnailUrl = null,
        songs = songs,
        type = BrowseType.ARTIST,
        radio = radio,
    )

    private fun song(videoId: String) = Song(
        videoId = videoId,
        title = "Track $videoId",
        artist = "An Artist",
        thumbnailUrl = null,
    )

    @Test
    fun `the header mix is used when the page carries one`() {
        val mix = WatchTarget(playlistId = "RDEMmix", videoId = "seed", params = "params")

        assertEquals(mix, page(radio = mix, songs = UiState.Success(listOf(song("other")))).artistRadioTarget())
    }

    @Test
    fun `a page without a header mix falls back to its first track`() {
        val first = song("first")

        assertEquals(
            WatchTarget(playlistId = "RDAMVMfirst", videoId = "first"),
            page(songs = UiState.Success(listOf(first, song("second")))).artistRadioTarget(),
        )
    }

    @Test
    fun `a page with neither has no station to start`() {
        assertNull(page(songs = UiState.Loading).artistRadioTarget())
        assertNull(page(songs = UiState.Success(emptyList())).artistRadioTarget())
    }
}
