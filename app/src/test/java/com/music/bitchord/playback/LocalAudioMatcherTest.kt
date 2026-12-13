package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalAudioMatcherTest {

    @Test
    fun `findClearerLocalMatch prefers local lossless over lossy stream`() {
        val streamSong = Song(
            videoId = "yt123",
            title = "Midnight City (Official Audio)",
            artist = "M83",
            thumbnailUrl = null,
            durationText = "4:03",
        )
        val localLibrary = listOf(
            Song(
                videoId = "local:1",
                title = "Midnight City",
                artist = "M83",
                thumbnailUrl = null,
                durationText = "4:04",
                localUri = "content://media/external/audio/media/1.flac",
            ),
        )

        val match = LocalAudioMatcher.findClearerLocalMatch(
            target = streamSong,
            targetDurationSec = 243,
            streamBitrateKbps = 128,
            streamIsLossless = false,
            localLibrary = localLibrary,
        )

        assertEquals("local:1", match?.videoId)
    }

    @Test
    fun `findClearerLocalMatch skips when stream is already lossless or duration differs`() {
        val streamSong = Song(
            videoId = "yt123",
            title = "Midnight City",
            artist = "M83",
            thumbnailUrl = null,
            durationText = "4:03",
        )
        val localLibrary = listOf(
            Song(
                videoId = "local:1",
                title = "Midnight City",
                artist = "M83",
                thumbnailUrl = null,
                durationText = "6:30",
                localUri = "content://media/1.flac",
            ),
        )

        assertNull(
            LocalAudioMatcher.findClearerLocalMatch(
                target = streamSong,
                targetDurationSec = 243,
                streamBitrateKbps = 128,
                streamIsLossless = false,
                localLibrary = localLibrary,
            ),
        )
        assertNull(
            LocalAudioMatcher.findClearerLocalMatch(
                target = streamSong,
                targetDurationSec = 243,
                streamBitrateKbps = 900,
                streamIsLossless = true,
                localLibrary = listOf(localLibrary[0].copy(durationText = "4:03")),
            ),
        )
    }
}
