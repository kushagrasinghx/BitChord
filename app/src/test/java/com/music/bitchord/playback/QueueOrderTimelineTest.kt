package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueOrderTimelineTest {

    /**
     * Three windows whose *shuffled* order is 2, 0, 1 — standing in for
     * ExoPlayer's unused random shuffle order while the app's own shuffle
     * (which reorders the queue itself) is reported as on.
     */
    private class ShuffledTimeline : Timeline() {
        private val shuffled = intArrayOf(2, 0, 1)

        override fun getWindowCount() = 3
        override fun getPeriodCount() = 3

        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
            window.set(
                windowIndex, MediaItem.Builder().setMediaId("w$windowIndex").build(), null,
                C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, false, false, null,
                0L, C.TIME_UNSET, windowIndex, windowIndex, 0L,
            )

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            period.set(periodIndex, periodIndex, periodIndex, C.TIME_UNSET, 0L)

        override fun getIndexOfPeriod(uid: Any) = (uid as? Int) ?: C.INDEX_UNSET
        override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex

        override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
            if (!shuffleModeEnabled) return super.getNextWindowIndex(windowIndex, repeatMode, false)
            val at = shuffled.indexOf(windowIndex)
            return if (at + 1 < shuffled.size) shuffled[at + 1] else C.INDEX_UNSET
        }

        override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
            if (!shuffleModeEnabled) return super.getPreviousWindowIndex(windowIndex, repeatMode, false)
            val at = shuffled.indexOf(windowIndex)
            return if (at > 0) shuffled[at - 1] else C.INDEX_UNSET
        }

        override fun getFirstWindowIndex(shuffleModeEnabled: Boolean) = if (shuffleModeEnabled) shuffled.first() else 0
        override fun getLastWindowIndex(shuffleModeEnabled: Boolean) = if (shuffleModeEnabled) shuffled.last() else 2
    }

    @Test
    fun `next and previous follow the queue order even with shuffle reported on`() {
        val raw = ShuffledTimeline()
        // The raw timeline would say window 2 has a next (0) and window 1 has none.
        assertEquals(0, raw.getNextWindowIndex(2, Player.REPEAT_MODE_OFF, true))
        assertEquals(C.INDEX_UNSET, raw.getNextWindowIndex(1, Player.REPEAT_MODE_OFF, true))

        val ordered = QueueOrderTimeline(raw)
        assertEquals(2, ordered.getNextWindowIndex(1, Player.REPEAT_MODE_OFF, true))
        assertEquals(C.INDEX_UNSET, ordered.getNextWindowIndex(2, Player.REPEAT_MODE_OFF, true))
        assertEquals(0, ordered.getPreviousWindowIndex(1, Player.REPEAT_MODE_OFF, true))
        assertEquals(0, ordered.getFirstWindowIndex(true))
        assertEquals(2, ordered.getLastWindowIndex(true))
        assertEquals(0, ordered.getNextWindowIndex(2, Player.REPEAT_MODE_ALL, true))
    }

    @Test
    fun `remote duration override projects duration and seekability for active window only`() {
        val raw = ShuffledTimeline()
        val withDuration = QueueOrderTimeline(raw, overrideWindowIndex = 1, overrideDurationMs = 213_000L)
        val window = Timeline.Window()
        val period = Timeline.Period()

        withDuration.getWindow(1, window)
        assertEquals(213_000L, window.durationMs)
        assertTrue(window.isSeekable)
        assertFalse(window.isPlaceholder)

        withDuration.getPeriod(1, period)
        assertEquals(213_000_000L, period.durationUs)
        assertFalse(period.isPlaceholder)

        // Unselected windows remain untouched.
        withDuration.getWindow(0, window)
        assertEquals(C.TIME_UNSET, window.durationUs)
        assertFalse(window.isSeekable)

        // Updating the overridden duration produces a non-equal timeline so SimpleBasePlayer notifies controllers.
        val updatedDuration = QueueOrderTimeline(raw, overrideWindowIndex = 1, overrideDurationMs = 180_000L)
        assertNotEquals(withDuration, updatedDuration)
    }

    @Test
    fun `controllers see each window's metadata as the session shows it`() {
        val shown = QueueOrderTimeline(ShuffledTimeline(), artwork = { it.buildUpon().setTitle("shown").build() })
        val window = shown.getWindow(1, Timeline.Window())
        assertEquals("w1", window.mediaItem.mediaId)
        assertEquals("shown", window.mediaItem.mediaMetadata.title)
    }

    /** Three tracks; [prepared] holds those whose streams ExoPlayer has loaded (real duration). */
    private class LoadingTimeline(
        private val prepared: Set<Int>,
        /** ExoPlayer's first step on loading a track: its placeholder stops being dynamic and loses its id. */
        private val settling: Set<Int> = emptySet(),
    ) : Timeline() {
        override fun getWindowCount() = 3
        override fun getPeriodCount() = 3

        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
            val ready = windowIndex in prepared
            return window.set(
                windowIndex, MediaItem.Builder().setMediaId("w$windowIndex").build(), null,
                C.TIME_UNSET, C.TIME_UNSET, C.TIME_UNSET, ready, !ready && windowIndex !in settling, null,
                0L, if (ready) 180_000_000L else C.TIME_UNSET, windowIndex, windowIndex, 0L,
            ).also { it.isPlaceholder = !ready }
        }

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            period.set(
                if (periodIndex in prepared || periodIndex in settling) null else 0, periodIndex, periodIndex,
                if (periodIndex in prepared) 180_000_000L else C.TIME_UNSET, 0L,
            ).also { it.isPlaceholder = periodIndex !in prepared }

        override fun getIndexOfPeriod(uid: Any) = (uid as? Int) ?: C.INDEX_UNSET
        override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
    }

    @Test
    fun `loading a track ahead of the playing one changes nothing a controller sees`() {
        // Android Auto redraws its queue from the top whenever the session's timeline changes.
        val before = QueueOrderTimeline(LoadingTimeline(prepared = setOf(0)), current = 0)
        val nextLoaded = QueueOrderTimeline(LoadingTimeline(prepared = setOf(0, 1)), current = 0)
        assertEquals(before, nextLoaded)
    }

    @Test
    fun `a track settling ahead of the playing one changes nothing either`() {
        val before = QueueOrderTimeline(LoadingTimeline(prepared = setOf(0)), current = 0)
        assertEquals(before, QueueOrderTimeline(LoadingTimeline(prepared = setOf(0), settling = setOf(1)), current = 0))
    }

    @Test
    fun `the playing track changes the timeline once, when its duration is known`() {
        val placeholder = QueueOrderTimeline(LoadingTimeline(prepared = emptySet()), current = 0)
        val settling = QueueOrderTimeline(LoadingTimeline(prepared = emptySet(), settling = setOf(0)), current = 0)
        val loaded = QueueOrderTimeline(LoadingTimeline(prepared = setOf(0)), current = 0)
        assertEquals(placeholder, settling)
        assert(placeholder != loaded)
    }

    @Test
    fun `the playing track still reports its real duration`() {
        val shown = QueueOrderTimeline(LoadingTimeline(prepared = setOf(0, 1)), current = 1)
        assertEquals(180_000_000L, shown.getWindow(1, Timeline.Window()).durationUs)
        assertEquals(180_000_000L, shown.getPeriod(1, Timeline.Period()).durationUs)
        assertEquals(C.TIME_UNSET, shown.getWindow(2, Timeline.Window()).durationUs)
    }
}
