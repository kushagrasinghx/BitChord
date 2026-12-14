package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.usesDeviceLikes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSongTest {
    private fun song(id: String, uri: String?) = Song(
        videoId = id,
        title = "Song",
        artist = "Artist",
        thumbnailUrl = null,
        localUri = uri,
    )

    @Test
    fun `downloaded and streamed catalogue songs use account identity`() {
        assertFalse(song("abcdefghijk", null).usesDeviceLikes())
        assertFalse(song("abcdefghijk", "content://downloads/1").usesDeviceLikes())
        assertFalse(song("abcdefghijk", "file:///downloads/song.mp3").usesDeviceLikes())
    }

    @Test
    fun `external content and file songs use device identity`() {
        assertTrue(song("content://media/1", "content://media/1").usesDeviceLikes())
        assertTrue(song("file:///music/song.mp3", "file:///music/song.mp3").usesDeviceLikes())
        assertFalse(song("content://media/1", null).usesDeviceLikes())
        assertTrue(song("src:provider::track", "content://downloads/2").usesDeviceLikes())
        assertFalse(song("src:provider::track", null).usesDeviceLikes())
        assertTrue(song("webdav:track", "https://example.test/song.mp3").usesDeviceLikes())
        assertTrue(song("smb:track", "smb://server/share/song.mp3").usesDeviceLikes())
    }

    @Test
    fun `signed out, an in-app download falls back to the device's likes`() {
        val download = song("abcdefghijk", "content://downloads/1")
        assertFalse(download.usesDeviceLikes(signedIn = true))
        assertTrue(download.usesDeviceLikes(signedIn = false))
        assertFalse(song("abcdefghijk", null).usesDeviceLikes(signedIn = false))
        assertTrue(song("content://media/1", "content://media/1").usesDeviceLikes(signedIn = true))
    }
}
