package com.music.bitchord

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.bitchord.playback.PlaybackService
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android Auto's queue list is fed by the platform session's queue, and a resent queue
 * redraws that list from the top. A driver reported the queue jumping back to the top
 * after scrolling, during ordinary playback, so this connects the way the car does
 * (the framework's legacy browser and controller), plays a queue, and counts what the
 * car would be sent while nobody touches anything.
 */
@RunWith(AndroidJUnit4::class)
class AutoQueueChurnTest {

    private var browser: MediaBrowser? = null
    private var controller: MediaController? = null
    private val main = Handler(Looper.getMainLooper())

    @After
    fun tearDown() {
        main.post {
            controller?.transportControls?.pause()
            browser?.disconnect()
        }
    }

    @Test
    fun steadyPlaybackDoesNotResendTheQueue() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val connected = CountDownLatch(1)
        main.post {
            browser = MediaBrowser(
                context,
                ComponentName(context, PlaybackService::class.java),
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() = connected.countDown()
                },
                null,
            ).also { it.connect() }
        }
        assertTrue("browser never connected", connected.await(15, TimeUnit.SECONDS))

        val queueChanges = AtomicInteger()
        val metadataChanges = AtomicInteger()
        val playing = CountDownLatch(1)
        val callback = object : MediaController.Callback() {
            override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) {
                Log.i(TAG, "queue resent: ${queue?.size} items")
                queueChanges.incrementAndGet()
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                val fields = metadata?.keySet()?.sorted()?.joinToString { key ->
                    "$key=${metadata.getText(key) ?: metadata.getLong(key)}"
                }
                Log.i(TAG, "metadata: $fields")
                metadataChanges.incrementAndGet()
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                if (state?.state == PlaybackState.STATE_PLAYING) playing.countDown()
            }
        }
        main.post {
            controller = MediaController(context, browser!!.sessionToken).also {
                it.registerCallback(callback, main)
                // What a voice "play music" or a tab tap sends: a whole queue to play.
                it.transportControls.playFromMediaId("quick_picks", null)
            }
        }
        assertTrue("playback never started", playing.await(30, TimeUnit.SECONDS))

        // Let the queue settle (the first resend after starting is expected), then watch.
        Thread.sleep(5_000)
        queueChanges.set(0)
        metadataChanges.set(0)
        Thread.sleep(30_000)

        Log.i(TAG, "in 30 s of steady playback: ${queueChanges.get()} queue resends, ${metadataChanges.get()} metadata updates")
        assertTrue(
            "the queue was resent ${queueChanges.get()} times with nothing changed; Android Auto redraws its list from the top each time",
            queueChanges.get() == 0,
        )
    }

    private companion object {
        const val TAG = "AutoQueueChurn"
    }
}
