package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarArtworkTest {

    @Test
    fun `remote covers get a stable key that looks them up`() {
        val url = "https://lh3.googleusercontent.com/cover=w544-h544"
        val key = CarArtwork.register(url)!!
        assertEquals(key, CarArtwork.register(url))
        assertEquals(url, CarArtwork.lookup(key))
    }

    @Test
    fun `offline covers are served too, since the car can't read the app's files`() {
        val download = "file:///data/user/0/com.music.bitchord/files/downloads/x/cover"
        assertEquals(download, CarArtwork.lookup(CarArtwork.register(download)!!))
        assertEquals(
            "content://media/external/audio/albumart/1",
            CarArtwork.lookup(CarArtwork.register("content://media/external/audio/albumart/1")!!),
        )
    }

    @Test
    fun `the party invite QR is served like a cover`() {
        val qr = CarArtwork.QR_PREFIX + "https://bitchord.kushagrasingh.in/invite/ABC123"
        assertEquals(qr, CarArtwork.lookup(CarArtwork.register(qr)!!))
    }

    @Test
    fun `artwork the car can already open passes through`() {
        assertNull(CarArtwork.register("android.resource://com.music.bitchord/2131230900"))
        assertNull(CarArtwork.register("content://com.music.bitchord.carart/abc"))
        assertNull(CarArtwork.register("javascript:alert(1)"))
    }

    @Test
    fun `only keys the session handed out are served`() {
        assertNull(CarArtwork.lookup("not-a-key"))
        assertNull(CarArtwork.lookup("https://evil.example/x"))
    }

    @Test
    fun `the oldest covers are forgotten past the cap`() {
        val first = CarArtwork.register("https://i.ytimg.com/vi/first/hq.jpg")!!
        repeat(CarArtwork.MAX_ENTRIES) { CarArtwork.register("https://i.ytimg.com/vi/$it/hq.jpg") }
        assertNull(CarArtwork.lookup(first))
    }
}
