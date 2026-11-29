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

    @Test
    fun `a square cover is left whole`() {
        assertEquals(Triple(0, 0, 544), CarArtwork.squareCrop(544, 544, "https://lh3.googleusercontent.com/a=w544-h544"))
    }

    @Test
    fun `a 16-9 video still is cut to its centre square, not letterboxed`() {
        assertEquals(Triple(280, 0, 720), CarArtwork.squareCrop(1280, 720, "https://i.ytimg.com/vi/abc/maxresdefault.jpg"))
    }

    @Test
    fun `a 4-3 YouTube rendition loses the bars baked into it too`() {
        // sddefault: a 16:9 frame 360 tall between 60px black bars.
        assertEquals(Triple(140, 60, 360), CarArtwork.squareCrop(640, 480, "https://i.ytimg.com/vi/abc/sddefault.jpg"))
    }

    @Test
    fun `the session shows a video still as the provider's square, and reads it back as the original`() {
        val still = "https://i.ytimg.com/vi/abc/hqdefault.jpg"
        val shown = CarArtwork.squareStill(still, "com.dev.bitchord.carart")!!
        assert(shown.startsWith("content://com.dev.bitchord.carart/")) { shown }
        assertEquals(still, CarArtwork.original(shown))
    }

    @Test
    fun `album covers and anything else keep their own URL`() {
        assertNull(CarArtwork.squareStill("https://lh3.googleusercontent.com/a=w544-h544", "x.carart"))
        assertNull(CarArtwork.squareStill("file:///data/x/cover", "x.carart"))
        assertEquals("https://lh3.googleusercontent.com/a", CarArtwork.original("https://lh3.googleusercontent.com/a"))
    }

    @Test
    fun `a non-YouTube 4-3 picture is only squared, nothing more`() {
        assertEquals(Triple(80, 0, 480), CarArtwork.squareCrop(640, 480, "file:///data/x/cover"))
    }
}
