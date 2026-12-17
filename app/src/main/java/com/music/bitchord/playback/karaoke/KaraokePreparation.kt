package com.music.bitchord.playback.karaoke

import android.content.Context
import android.net.Uri
import android.util.Log
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.smart.AudioDecoder
import com.music.bitchord.playback.smart.AutomixModels
import com.music.bitchord.playback.smart.LocalAudioSource
import com.music.bitchord.playback.smart.MelSpectrogram
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.roundToLong

/** One user-requested preparation at a time. Cache hits need neither a network nor a model. */
class KaraokePreparation(context: Context) {
    data class Item(val id: String, val uri: Uri, val durationMs: Long)
    class Task(val item: Item) {
        @Volatile var music: Instrumental? = null
        @Volatile internal var buffer: KaraokeBuffer? = null
        @Volatile var failed = false
        @Volatile var progress = -1
    }
    private val cache = InstrumentalCache(File(context.cacheDir, "karaoke-mdx-v1"))
    private val resolver = context.applicationContext.contentResolver
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var task: Task? = null

    fun prepare(item: Item): Task {
        task?.takeIf { it.item.id == item.id && it.item.uri == item.uri }?.let { return it }
        stop()
        val current = Task(item)
        task = current
        job = scope.launch {
            try {
                KaraokeAcceleration.serial.withLock {
                    try { prepareTrack(current) } finally { KaraokeAcceleration.trackFinished() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("KaraokeMDX", "Preparation failed", e)
                current.failed = true
            }
        }
        return current
    }

    fun stop() {
        job?.cancel()
        job = null
        task = null
    }

    private suspend fun prepareTrack(task: Task) {
        val ctx = currentCoroutineContext()
        val (id, uri, durationMs) = task.item
        val local = LocalAudioSource.isLocal(uri)
        val rendition = if (local) {
            val file = if (uri.scheme == "file") uri.path?.let { File(it) } else null
            val stat = resolver.openFileDescriptor(uri, "r")?.use {
                runCatching { android.system.Os.fstat(it.fileDescriptor) }.getOrNull()
            }
            "$uri|${file?.length() ?: stat?.st_size}|${file?.lastModified() ?: stat?.st_mtime}"
        } else AudioCache.cacheKeyOf(uri)
        val key = instrumentalKey(AutomixModels.MDX.sha256, id, rendition)
        cache.read(key)?.let { task.music = it; return }
        AutomixModels.downloadKaraoke()
        task.progress = 0
        if (!local) {
            // Complete the exact rendition in Media3's cache before decoding it.
            var attempts = 0
            while (!AudioCache.isFullyCached(uri)) {
                ctx.ensureActive()
                val length = AudioCache.contentLengthOf(uri)
                val from = AudioCache.cachedPrefixBytes(uri)
                if (length > from) AudioCache.warmRange(uri, from, length - from)
                if (AudioCache.isFullyCached(uri)) break
                if (AudioCache.cachedPrefixBytes(uri) > from) attempts = 0
                check(++attempts < 45) { "Could not cache the complete source" }
                delay(750)
            }
            check(rendition == AudioCache.cacheKeyOf(uri)) { "Audio rendition changed" }
        }
        task.progress = -2
        val modelPath = KaraokeAcceleration.modelPath()
        ctx.ensureActive()
        val expected = (durationMs.coerceAtLeast(0) * 44.1).roundToLong()
        KaraokeAcceleration.engine(modelPath) { mode ->
            task.progress = when (mode) {
                MdxMode.CPU -> -3
                MdxMode.GPU -> -4
                MdxMode.GPU_FP16 -> -6
                MdxMode.NNAPI -> -5
                else -> -2
            }
        }.use { mdx ->
            task.progress = 1
            MdxPipeline(mdx) { ctx.ensureActive() }.use { pipeline ->
                task.music = cache.render(key, expected) { output ->
                    val source = if (local) LocalAudioSource.open(resolver, uri) else AudioCache.mediaDataSource(uri)
                    checkNotNull(source).use { audio ->
                        var writer: InstrumentalWriter? = null
                        val preview = cache.Preview()
                        val pace = BufferPace()
                        val started = android.os.SystemClock.elapsedRealtime()
                        val start = AudioDecoder.streamKaraoke(audio, { !ctx.isActive }) { left, right, rate, firstUs ->
                            val sink = writer ?: InstrumentalWriter(rate, output,
                                convert = { if (rate == 44100) it else
                                    checkNotNull(MelSpectrogram.resample(it, rate.toDouble(), 44100.0)) },
                                submit = pipeline::submit,
                                progress = {
                                    ctx.ensureActive()
                                    check(it < 134217724L) { "Track exceeds cache capacity" }
                                    if (it % Instrumental.BLOCK == 0L && it < expected) {
                                        output.flush()
                                        val snapshot = preview.append(it, firstUs)
                                        task.buffer = pace.observe(snapshot, android.os.SystemClock.elapsedRealtime() - started)
                                    }
                                    if (expected > 0) task.progress = (100 * it / expected).toInt().coerceIn(1, 99)
                                },
                            ).also { writer = it }
                            sink.push(left, right)
                        }
                        ctx.ensureActive()
                        checkNotNull(start) { "Cannot decode track" }
                        checkNotNull(writer).finish()
                        ctx.ensureActive()
                        (start * 1_000_000).roundToLong()
                    }
                }
            }
        }
        task.buffer = null
    }
}
