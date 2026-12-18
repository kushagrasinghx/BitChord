package com.music.bitchord.data.discord

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscordArtworkTest {

    @After
    fun tearDown() = DiscordArtwork.clear()

    @Test
    fun publicHttpsArtworkIsPreserved() {
        val url = "https://lh3.googleusercontent.com/cover=w480-h480"
        assertEquals(url, DiscordArtwork.forSong(url))
        assertEquals("http://covers.example/cover.jpg", DiscordArtwork.forSong("http://covers.example/cover.jpg"))
    }

    @Test
    fun oldYouTubeRenditionUsesTheExistingThumbnailFallback() {
        assertEquals(
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            DiscordArtwork.forSong("https://i.ytimg.com/vi/abc/maxresdefault.jpg"),
        )
    }

    @Test
    fun localEmbeddedAndFolderArtworkAreOmittedWithoutAHostedCopy() {
        assertNull(
            DiscordArtwork.forSong(
                "content://media/external/audio/media/42/albumart",
                "content://media/external/audio/media/42",
            ),
        )
        assertNull(
            DiscordArtwork.forSong(
                "file:///storage/music/cover.jpg",
                "file:///storage/music/song.flac",
            ),
        )
    }

    @Test
    fun registeredPublicCopyResolvesLocalAndCustomArtwork() {
        val artKey = "content://media/external/audio/media/42"
        val hostedUrl = "https://covers.example/42.jpg"
        DiscordArtwork.remember(artKey, hostedUrl)

        assertEquals(hostedUrl, DiscordArtwork.forSong("content://media/external/audio/media/42/albumart", artKey))
        assertEquals(hostedUrl, DiscordArtwork.forSong(null, artKey))

        val customCoverKey = "file:///storage/music/custom-cover.png"
        DiscordArtwork.remember(customCoverKey, "https://covers.example/custom.png")
        assertEquals("https://covers.example/custom.png", DiscordArtwork.forSong(customCoverKey))
    }

    @Test
    fun invalidArtworkUrlsAndSchemesAreOmitted() {
        listOf(
            "file:///storage/music/cover.jpg",
            "content://media/external/audio/media/42/albumart",
            "ftp://covers.example/cover.jpg",
            "https://",
            "https:///missing-host.jpg",
            "https://bad host/cover.jpg",
            "https://user:pass@covers.example/cover.jpg",
            "https://localhost/cover.jpg",
            "https://device.local/cover.jpg",
        ).forEach { assertNull("Expected unsafe artwork to be rejected: $it", DiscordArtwork.forSong(it)) }
    }

    @Test
    fun invalidHostedCopiesAreRejectedAndNullUnregisters() {
        DiscordArtwork.remember("track-key", "file:///storage/music/cover.jpg")
        assertNull(DiscordArtwork.forSong(null, "track-key"))

        DiscordArtwork.remember("track-key", "https://covers.example/cover.jpg")
        assertEquals("https://covers.example/cover.jpg", DiscordArtwork.forSong(null, "track-key"))
        DiscordArtwork.remember("track-key", null)
        assertNull(DiscordArtwork.forSong(null, "track-key"))
    }

    @Test
    fun missingArtworkProducesNoAsset() {
        assertNull(DiscordArtwork.forSong(null))
        assertNull(DiscordArtwork.forSong("   "))
    }
}
