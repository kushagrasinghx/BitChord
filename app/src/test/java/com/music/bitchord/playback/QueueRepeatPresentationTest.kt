package com.music.bitchord.playback

import androidx.media3.common.Player.REPEAT_MODE_ALL as ALL
import androidx.media3.common.Player.REPEAT_MODE_OFF as OFF
import androidx.media3.common.Player.REPEAT_MODE_ONE as ONE
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueRepeatPresentationTest {
    @Test
    fun `resuming autoplay does not publish repeat one over the still stashed timeline`() {
        assertEquals(ALL, resolveQueueRepeatMode(ALL, ONE, ALL, timelineMatches = true))
        assertEquals(ALL, resolveQueueRepeatMode(ALL, ONE, ONE, timelineMatches = false))
        assertEquals(ONE, resolveQueueRepeatMode(ALL, ONE, ONE, timelineMatches = true))
    }

    @Test
    fun `pausing autoplay waits for the queue and rapid retargets do not replay earlier modes`() {
        assertEquals(OFF, resolveQueueRepeatMode(OFF, ALL, OFF, timelineMatches = true))
        assertEquals(OFF, resolveQueueRepeatMode(OFF, ONE, ALL, timelineMatches = false))
        assertEquals(ONE, resolveQueueRepeatMode(OFF, ONE, ONE, timelineMatches = true))
    }

    @Test
    fun `a genuinely empty queue can settle without a timeline edit`() {
        assertEquals(ONE, resolveQueueRepeatMode(ALL, ONE, ONE, timelineMatches = true))
        assertEquals(OFF, resolveQueueRepeatMode(ONE, OFF, OFF, timelineMatches = true))
        assertEquals(ALL, resolveQueueRepeatMode(OFF, ALL, null, timelineMatches = false))
    }
}
