package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `a cover the head unit asks for 15 times at once is loaded once`() = runBlocking {
        // Each request held a binder thread through its own fetch, decode and encode.
        val loads = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val requests = List(15) {
            async(Dispatchers.Default) {
                CarArtwork.loadOnce("same-key") {
                    loads.incrementAndGet()
                    gate.await()
                    byteArrayOf(1, 2, 3)
                }
            }
        }
        delay(200)
        gate.complete(Unit)
        val served = requests.awaitAll()
        assertEquals(1, loads.get())
        assertTrue(served.all { it.contentEquals(byteArrayOf(1, 2, 3)) })
    }

    @Test
    fun `a cover asked for again later is loaded again, not served stale`() = runBlocking {
        val loads = AtomicInteger()
        repeat(2) { CarArtwork.loadOnce("later-key") { loads.incrementAndGet(); byteArrayOf(9) } }
        assertEquals(2, loads.get())
    }

    @Test
    fun `a failed load fails every waiter and the next request tries again`() = runBlocking {
        val failed = runCatching { CarArtwork.loadOnce("failing-key") { null } }.getOrNull()
        assertNull(failed)
        assertEquals(7, CarArtwork.loadOnce("failing-key") { byteArrayOf(7) }!!.single().toInt())
    }

    @Test
    fun `a key from an earlier run still finds its cover`() {
        // The Google app's "For you" card keeps rows, covers included, across BitChord restarts.
        val saved = ByteArray(32) { it.toByte() }
        CarArtwork.useSigningKey(saved)
        val key = CarArtwork.register("https://lh3.googleusercontent.com/earlier=w544-h544")!!
        CarArtwork.useSigningKey(saved.copyOf()) // a new run, reading the same saved key
        assertEquals("https://lh3.googleusercontent.com/earlier=w544-h544", CarArtwork.lookup(key))
    }

    @Test
    fun `a key signed on another install is refused`() {
        CarArtwork.useSigningKey(ByteArray(32) { 1 })
        val key = CarArtwork.register("https://lh3.googleusercontent.com/mine=w544-h544")!!
        CarArtwork.useSigningKey(ByteArray(32) { 2 })
        assertNull(CarArtwork.lookup(key))
    }

    @Test
    fun `a key whose url was swapped is refused, so the provider only fetches urls it handed out`() {
        CarArtwork.useSigningKey(ByteArray(32) { 3 })
        val real = CarArtwork.register("https://lh3.googleusercontent.com/real=w544-h544")!!
        val other = CarArtwork.register("https://evil.example/track.png")!!
        assertNull(CarArtwork.lookup(other.substringBefore('.') + "." + real.substringAfter('.')))
    }
}
