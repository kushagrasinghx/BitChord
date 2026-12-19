package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class LatestPublishTest {

    private val posted = ArrayList<Runnable>()
    private val publishes = LatestPublish { posted += it }
    private var ran = 0

    private fun drain() {
        posted.toList().forEach { it.run() }
        posted.clear()
    }

    @Test
    fun aDeferredPublishRunsOnceTheCallbacksAreDone() {
        publishes.later { ran++ }
        assertEquals("not while the callback is still running", 0, ran)
        drain()
        assertEquals(1, ran)
    }

    @Test
    fun aPublishMadeSinceWinsOverADeferredOne() {
        // onIsPlayingChanged defers, then teardown publishes playing = false.
        publishes.later { ran++ }
        publishes.now()
        drain()
        assertEquals("teardown's publish must not be overwritten", 0, ran)
    }

    @Test
    fun onlyTheNewestOfSeveralDeferredPublishesRuns() {
        var which = ""
        publishes.later { which += "first" }
        publishes.later { which += "second" }
        drain()
        assertEquals("second", which)
    }
}
