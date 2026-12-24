package com.music.bitchord.playback

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end on-device coverage: a real [ExoPlayer] plays a real WAV through
 * the production [SmartTrackBuffer.DataSourceFactory], with only the upstream
 * [DataSource] and the stream bytes replaced by an in-memory link.
 *
 * Runs on hardware (`./gradlew :app:connectedDevDebugAndroidTest`); the JVM
 * suite cannot start ExoPlayer's looper and renderers. What it proves that the
 * JVM tests cannot: that Media3's extractor, seek map and player actually use
 * the byte offsets this data source serves, for forward/backward seeks, for an
 * offline continuation, for an offline seek inside buffered bytes, and for a
 * reconnect that resumes the copy.
 */
@RunWith(AndroidJUnit4::class)
class SmartBufferPlayerIntegrationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var link: PlayerLink
    private lateinit var payload: ByteArray
    private var player: ExoPlayer? = null

    private val playbackUri = "bitchord://watch?v=player-integration"

    @Before
    fun setUp() {
        context = instrumentation.targetContext
        directory = File(context.cacheDir, "smart_buffer_player_test").apply { deleteRecursively() }
        SmartTrackBuffer.prepare(directory)
        payload = wav(seconds = 60)
        link = PlayerLink(payload)
    }

    @After
    fun tearDown() {
        player?.let { live -> onMain { live.release() } }
        player = null
        SmartTrackBuffer.release()
        directory.deleteRecursively()
    }

    @Test(timeout = 120_000)
    fun seeksInBothDirectionsAndKeepsPlayingOfflineFromACompleteCopy() = runBlocking {
        SmartTrackBuffer.recordResolvedStream(playbackUri, STREAM_URL, emptyMap())
        SmartTrackBuffer.download(
            mediaId = "player-integration",
            playbackUri = playbackUri,
            stream = SmartTrackBuffer.Stream(STREAM_URL),
            fetcher = WholeFetcher(payload),
            retryDelayMs = 1L,
        )
        assertTrue(SmartTrackBuffer.hasCopy("player-integration"))
        startPlayer()

        awaitPlaying()
        seekTo(10_000L)
        awaitPositionNear(10_000L)
        seekTo(1_000L)
        awaitPositionNear(1_000L)

        // Everything is local now: no upstream open may happen while offline.
        val upstreamBefore = link.upstreamOpens.get()
        link.offline.set(true)
        seekTo(30_000L)
        awaitPositionNear(30_000L)
        seekTo(5_000L)
        awaitPositionNear(5_000L)
        Thread.sleep(1_000)
        assertNull("offline playback must not error", onMain { player!!.playerError })
        assertEquals("a complete copy needs no upstream", upstreamBefore, link.upstreamOpens.get())
        assertTrue("a complete copy is still reported whole", SmartTrackBuffer.hasCopy("player-integration"))
    }

    @Test(timeout = 120_000)
    fun keepsPlayingAndSeekingOfflineWithinAPartialPrefixThenResumesOnReconnect() = runBlocking {
        SmartTrackBuffer.recordResolvedStream(playbackUri, STREAM_URL, emptyMap())
        val fetcher = GatedFetcher(payload, pauseAfter = 400_000, offline = link.offline)
        val job = launch(Dispatchers.IO) {
            SmartTrackBuffer.download(
                "player-integration",
                playbackUri,
                SmartTrackBuffer.Stream(STREAM_URL),
                fetcher,
                retryDelayMs = 1L,
                retryWindowMs = 20_000L,
            )
        }
        fetcher.reached.await()
        startPlayer()
        awaitPlaying()

        link.offline.set(true)
        fetcher.resume.complete(Unit)
        // ExoPlayer's own buffer plus the downloaded prefix must keep the
        // position moving and the player free of errors for a while.
        val before = onMain { player!!.currentPosition }
        Thread.sleep(1_500)
        val after = onMain { player!!.currentPosition }
        assertTrue("position advanced offline ($before -> $after)", after > before)
        assertNull("offline continuation must not error", onMain { player!!.playerError })

        // A seek inside the verified prefix is served from disk offline.
        seekTo(1_000L)
        awaitPositionNear(1_000L)
        assertNull(onMain { player!!.playerError })

        // Reconnecting lets the same copy resume and finish.
        link.offline.set(false)
        fetcher.resume.complete(Unit)
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (!SmartTrackBuffer.hasCopy("player-integration") && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(100)
        }
        assertTrue("the resumed copy is whole", SmartTrackBuffer.hasCopy("player-integration"))
        job.cancel()
        job.join()
    }

    // ── player plumbing ───────────────────────────────────────────────────

    private fun startPlayer() {
        onMain {
            val dataSourceFactory = SmartTrackBuffer.DataSourceFactory(link.upstreamFactory)
            val exo = ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .setLoadControl(
                    DefaultLoadControl.Builder()
                        .setBufferDurationsMs(5_000, 15_000, 500, 1_000)
                        .build(),
                )
                .build()
            player = exo
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(playbackUri)))
            exo.prepare()
            exo.play()
        }
    }

    private fun awaitPlaying() {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            val state = onMain { player!!.playbackState to player!!.playerError }
            if (state.first == Player.STATE_READY) return
            if (state.second != null) throw AssertionError("player failed: ${state.second}", state.second)
            Thread.sleep(50)
        }
        throw AssertionError("player never became ready")
    }

    private fun seekTo(positionMs: Long) = onMain { player!!.seekTo(positionMs) }

    /** Waits for the playhead to land at [target] and move on from there. */
    private fun awaitPositionNear(target: Long, slack: Long = 4_000L) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            val error = onMain { player!!.playerError }
            if (error != null) throw AssertionError("player failed near $target", error)
            val position = onMain { player!!.currentPosition }
            if (position in target until target + slack) return
            Thread.sleep(25)
        }
        throw AssertionError("position never reached $target")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Any? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    // ── the link and the copy ────────────────────────────────────────────

    private class PlayerLink(private val payload: ByteArray) {
        val offline = AtomicBoolean(false)
        val upstreamOpens = AtomicLong()

        val upstreamFactory: DataSource.Factory = DataSource.Factory { Upstream() }

        private inner class Upstream : DataSource {
            private var position = 0
            private var limit = 0
            private var uri: Uri? = null

            override fun addTransferListener(transferListener: TransferListener) = Unit

            override fun open(dataSpec: DataSpec): Long {
                if (offline.get()) throw IOException("network unavailable")
                val start = dataSpec.position.toInt().coerceIn(0, payload.size)
                val end = if (dataSpec.length < 0) {
                    payload.size
                } else {
                    minOf(payload.size.toLong(), start + dataSpec.length).toInt()
                }
                position = start
                limit = end
                uri = dataSpec.uri
                upstreamOpens.incrementAndGet()
                return (end - start).toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (offline.get()) throw IOException("network unavailable")
                if (position >= limit) return -1
                val take = minOf(length, limit - position)
                System.arraycopy(payload, position, buffer, offset, take)
                position += take
                return take
            }

            override fun getUri(): Uri? = uri

            override fun close() = Unit
        }
    }

    /** Writes the whole track at once, like a provider that answers in one GET. */
    private class WholeFetcher(private val bytes: ByteArray) : SmartBufferFetcher(OkHttpClient()) {
        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            destination.writeBytes(bytes)
            onProgress(bytes.size.toLong(), bytes.size.toLong())
            return bytes.size.toLong()
        }
    }

    /** Writes a prefix, waits, then continues; fails while [PlayerLink] is offline. */
    private class GatedFetcher(
        private val bytes: ByteArray,
        private val pauseAfter: Int,
        private val offline: AtomicBoolean,
    ) : SmartBufferFetcher(OkHttpClient()) {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        override suspend fun fetch(
            url: String,
            headers: Map<String, String>,
            destination: File,
            totalHint: Long?,
            onRefusal: (Int) -> Unit,
            onProgress: (written: Long, total: Long) -> Unit,
            isHolding: () -> Boolean,
        ): Long {
            var written = destination.length().toInt()
            while (written < bytes.size) {
                if (offline.get()) throw IOException("network unavailable")
                if (written >= pauseAfter && !reached.isCompleted) {
                    reached.complete(Unit)
                    resume.await()
                }
                val take = minOf(16 * 1024, bytes.size - written)
                java.io.FileOutputStream(destination, true).use { it.write(bytes, written, take) }
                written += take
                onProgress(written.toLong(), bytes.size.toLong())
            }
            return written.toLong()
        }
    }

    private companion object {
        const val STREAM_URL = "https://player.example/audio.wav"

        /** A real, seekable 8kHz mono 16-bit PCM WAV of [seconds] seconds. */
        fun wav(seconds: Int): ByteArray {
            val sampleRate = 8_000
            val dataBytes = sampleRate * 2 * seconds
            val out = ByteArray(44 + dataBytes)
            fun writeAscii(at: Int, text: String) {
                text.forEachIndexed { index, c -> out[at + index] = c.code.toByte() }
            }
            fun writeInt(at: Int, value: Int) {
                out[at] = (value and 0xFF).toByte()
                out[at + 1] = ((value shr 8) and 0xFF).toByte()
                out[at + 2] = ((value shr 16) and 0xFF).toByte()
                out[at + 3] = ((value shr 24) and 0xFF).toByte()
            }
            fun writeShort(at: Int, value: Int) {
                out[at] = (value and 0xFF).toByte()
                out[at + 1] = ((value shr 8) and 0xFF).toByte()
            }
            writeAscii(0, "RIFF")
            writeInt(4, 36 + dataBytes)
            writeAscii(8, "WAVE")
            writeAscii(12, "fmt ")
            writeInt(16, 16)
            writeShort(20, 1)
            writeShort(22, 1)
            writeInt(24, sampleRate)
            writeInt(28, sampleRate * 2)
            writeShort(32, 2)
            writeShort(34, 16)
            writeAscii(36, "data")
            writeInt(40, dataBytes)
            for (index in 0 until dataBytes) {
                out[44 + index] = (index % 251).toByte()
            }
            return out
        }
    }
}
