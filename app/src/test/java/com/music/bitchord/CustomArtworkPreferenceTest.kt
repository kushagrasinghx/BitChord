package com.music.bitchord

import com.music.bitchord.data.canvas.CanvasSourcePreference
import com.music.bitchord.data.canvas.CustomArtworkEntry
import com.music.bitchord.data.canvas.CustomArtworkKind
import com.music.bitchord.data.canvas.matchesAlbum
import com.music.bitchord.data.canvas.matchesArtist
import com.music.bitchord.data.canvas.matchesSong
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isLocalPlayback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two decisions behind the custom-artwork work that can be tested without
 * an Android context: which tracks count as local playback, and how the
 * per-song Apple-over-Spotify choice is keyed.
 */
class CustomArtworkPreferenceTest {

    private fun song(
        videoId: String = "abc123",
        title: String = "A Song",
        artist: String = "An Artist",
        localUri: String? = null,
        localPath: String? = null,
    ) = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        localUri = localUri,
        localPath = localPath,
    )

    @Test
    fun `a device file is local playback`() {
        assertTrue(song(localUri = "content://media/external/audio/1").isLocalPlayback)
    }

    @Test
    fun `a downloaded file is local playback too`() {
        assertTrue(song(localPath = "/data/user/0/com.music.bitchord/files/1.opus").isLocalPlayback)
    }

    @Test
    fun `a streamed track is not local playback`() {
        assertFalse(song().isLocalPlayback)
    }

    @Test
    fun `the preference key ignores case and punctuation`() {
        assertEquals(
            CanvasSourcePreference.key(song(title = "Song (Live)", artist = "An Artist")),
            CanvasSourcePreference.key(song(title = "song live", artist = "an artist")),
        )
    }

    @Test
    fun `toggling the preference remembers the song`() {
        val target = song(title = "Prefer Apple", artist = "Test Artist")
        CanvasSourcePreference.setPreferred(target, false)
        assertFalse(CanvasSourcePreference.isPreferred(target))

        assertTrue(CanvasSourcePreference.toggle(target))
        assertTrue(CanvasSourcePreference.isPreferred(target))

        CanvasSourcePreference.setPreferred(target, false)
        assertFalse(CanvasSourcePreference.isPreferred(target))
    }

    private fun entry(
        kind: CustomArtworkKind,
        title: String,
        artist: String,
        album: String = "",
    ) = CustomArtworkEntry(
        id = "test",
        kind = kind,
        title = title,
        artist = artist,
        album = album,
        path = "/tmp/artwork",
        mimeType = "video/mp4",
        aspect = 1f,
    )

    @Test
    fun `a song canvas matches punctuation and a shared credit`() {
        val canvas = entry(CustomArtworkKind.SONG_CANVAS, "Song (Live)", "A & B")

        assertTrue(canvas.matchesSong("song live", "A"))
        assertFalse(canvas.matchesSong("another song", "A"))
    }

    @Test
    fun `an album logo matches by album and artist`() {
        val logo = entry(CustomArtworkKind.ALBUM_LOGO, "An Album", "An Artist", album = "An Album")

        assertTrue(logo.matchesAlbum("an album", "An Artist"))
        assertFalse(logo.matchesAlbum("another album", "An Artist"))
    }

    @Test
    fun `an artist signature matches the name alone`() {
        val signature = entry(CustomArtworkKind.ARTIST_SIGNATURE, "An Artist", "")

        assertTrue(signature.matchesArtist("an artist"))
        assertFalse(signature.matchesArtist("someone else"))
    }
}
