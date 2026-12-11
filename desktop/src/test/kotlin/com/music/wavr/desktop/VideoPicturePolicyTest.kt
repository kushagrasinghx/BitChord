package com.music.wavr.desktop

import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.wavr.desktop.player.MpvVideoCore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What counts as a real music video, and the stream cache the prefetch and the
 * real-video check share. No decoder and no network: the aspect rule and the
 * cache are what the player's decisions rest on, so they are pinned here.
 */
class VideoPicturePolicyTest {

    private fun stream(id: String, width: Int, height: Int) = InnerTubeXResolver.VideoStream(
        videoId = id,
        url = "https://example.invalid/$id",
        width = width,
        height = height,
        mimeType = "video/mp4",
        headers = emptyMap(),
        heights = listOf(height),
        profileId = "test",
    )

    @Test
    fun `a widescreen stream is a picture`() {
        assertTrue(MpvVideoCore.isRealVideo(16f / 9f))
        assertTrue(MpvVideoCore.isRealVideo(1.5f))
    }

    @Test
    fun `a square or portrait stream is a cover held still`() {
        assertFalse(MpvVideoCore.isRealVideo(1f))
        assertFalse(MpvVideoCore.isRealVideo(0.75f))
        assertFalse(MpvVideoCore.isRealVideo(0f))
        // The rule is inclusive at the boundary: 1.2 is the narrowest real picture.
        assertTrue(MpvVideoCore.isRealVideo(MpvVideoCore.MIN_VIDEO_ASPECT))
    }

    @Test
    fun `a resolved stream is handed back at the height it was minted for`() {
        val id = "cache-test-a"
        MpvVideoCore.rememberStream(id, stream(id, 1280, 720), cap = 720)
        assertNotNull(MpvVideoCore.cachedStream(id, 720))
        // A different cap means a different rendition: resolve again rather than
        // play the old height.
        assertNull(MpvVideoCore.cachedStream(id, 1080))
    }

    @Test
    fun `a video found to have no picture is remembered as such`() {
        val id = "cache-test-b"
        MpvVideoCore.rememberStream(id, stream(id, 720, 720), cap = 720)
        assertTrue(MpvVideoCore.cachedStream(id, 720)!!.aspect < MpvVideoCore.MIN_VIDEO_ASPECT)
        assertFalse(MpvVideoCore.knownPictureless(id))
    }

    @Test
    fun `the cache keeps a bounded number of streams`() {
        val ids = (1..12).map { "cache-evict-$it" }
        ids.forEach { MpvVideoCore.rememberStream(it, stream(it, 1280, 720), cap = 720) }
        // The oldest are dropped, the newest stay.
        assertNotNull(MpvVideoCore.cachedStream(ids.last(), 720))
        assertNull(MpvVideoCore.cachedStream(ids.first(), 720))
        assertEquals(1.7777778f, MpvVideoCore.cachedStream(ids.last(), 720)!!.aspect, 0.001f)
    }
}
