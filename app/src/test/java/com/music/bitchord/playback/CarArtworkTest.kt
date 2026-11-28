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
    fun `local artwork passes through untouched`() {
        assertNull(CarArtwork.register("content://media/external/audio/albumart/1"))
        assertNull(CarArtwork.register("file:///sdcard/cover.jpg"))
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
