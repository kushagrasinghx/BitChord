package com.music.bitchord.playback.karaoke

import java.io.Closeable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The producer decodes, resamples and encodes block N+1 while the worker runs
 * ORT and the inverse transform for N. The writer drains N before submitting N+2.
 * Each side owns its own FFT scratch. Never close/recycle an active native session. */
internal class MdxPipeline(
    private val engine: InstrumentalEngine,
    private val checkActive: () -> Unit,
) : Closeable {
    private val fft = MdxSpectrum()
    private val buffers = Array(2) { mdxBuffer() }
    private var next = 0
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "HQ5-inference") }
    @Volatile private var closing = false

    fun submit(samples: Array<FloatArray>): () -> Array<FloatArray> {
        checkActive()
        val input = buffers[next]
        next = 1 - next
        fft.encode(samples, input)
        val future = worker.submit<Array<FloatArray>> {
            checkActive()
            if (closing) throw java.util.concurrent.CancellationException()
            engine.run(samples, input)
        }
        return {
            try { future.get() } catch (e: ExecutionException) { throw e.cause ?: e }
        }
    }

    override fun close() {
        closing = true
        worker.shutdown()
        var interrupted = false
        while (!worker.isTerminated) {
            try { worker.awaitTermination(1, TimeUnit.SECONDS) }
            catch (_: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }
}

/** At most one idle native session. Access is serialized with calibration and playback. */
internal class WarmMdx {
    private var cached: InstrumentalEngine? = null
    private var key: Pair<String, MdxMode>? = null

    fun clear() {
        val existing = cached
        cached = null
        key = null
        tryBackend({ existing?.close() }) { }
    }

    fun acquire(path: String, mode: MdxMode, create: () -> InstrumentalEngine): InstrumentalEngine {
        val wanted = path to mode
        if (wanted != key) clear()
        val engine = cached ?: create().also { cached = it; key = wanted }
        return object : InstrumentalEngine {
            override fun run(stereo: Array<FloatArray>, encoded: java.nio.FloatBuffer?) =
                try { engine.run(stereo, encoded) }
                catch (e: Throwable) { clear(); throw e }
            override fun close() = Unit
        }
    }
}
