package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoplayVersionsTest {
    private fun song(title: String, artist: String = "Radiohead") =
        Song(videoId = title + artist, title = title, artist = artist, thumbnailUrl = null)

    @Test
    fun prefersAudioAndKeepsGroupOrder() {
        val original = song("Creep")
        val other = song("No Surprises")
        val batch = listOf(
            song("Creep (Live)"), other, song("Creep [한글자막]"),
            song("Creep - Remix"), song("Creep anything here"), original,
        )
        assertEquals(listOf(original, other), groupAutoplayVersions(emptyList(), batch))
        val video = original.copy(isVideo = true, videoId = "video")
        val audio = song("Creep (Audio)")
        assertEquals(listOf(audio), groupAutoplayVersions(emptyList(), listOf(video, audio)))
    }

    @Test
    fun respectsArtistAndWordBoundaries() {
        val keep = listOf(song("Creeping"), song("Creep", "Other"), song("Creep", ""))
        val batch = keep + song("Radiohead - Creep (Acoustic)", "Radiohead - Topic")
        assertEquals(keep, groupAutoplayVersions(listOf(song("Creep")), batch))
    }

    @Test
    fun groupsUnknownLabelsWithoutAnOriginal() {
        val first = song("곡명 (공연)")
        assertEquals(listOf(first), groupAutoplayVersions(emptyList(), listOf(first, song("곡명 — 다른 버전"))))
    }
}
