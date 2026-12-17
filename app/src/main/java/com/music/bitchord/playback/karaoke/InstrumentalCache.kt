package com.music.bitchord.playback.karaoke

import java.io.File
import java.io.RandomAccessFile
import java.io.OutputStream
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** An immutable snapshot of committed stereo PCM. A completed cache hit has one mapping. */
class Instrumental private constructor(
    private val blocks: Array<ShortBuffer>,
    val startUs: Long,
    val frames: Int,
    val partial: Boolean,
) {
    constructor(samples: ShortBuffer, startUs: Long) : this(arrayOf(samples), startUs, samples.limit() / 2, false)
    internal constructor(blocks: Array<ShortBuffer>, startUs: Long) :
        this(blocks, startUs, blocks.size * BLOCK, true)

    fun sample(frame: Int, channel: Int): Int {
        val page = if (partial) frame / BLOCK else 0
        return blocks[page][(frame - page * BLOCK) * 2 + channel].toInt()
    }

    internal companion object { const val BLOCK = 5 * 44100 }
}

/** Measure completed windows, excluding cold shader compilation after the first one.
 * Follow slowdowns faster than speedups and budget for short scheduling stalls. */
internal class BufferPace {
    private var previous = 0L
    private var average = 0.0
    private var jitter = 0.0
    private var count = 0

    fun observe(track: Instrumental, elapsedMs: Long): KaraokeBuffer {
        val interval = (elapsedMs - previous).coerceAtLeast(1L).toDouble()
        previous = elapsedMs
        count++
        if (count <= 2) average = interval
        else {
            val delta = interval - average
            jitter = 0.75 * jitter + 0.25 * kotlin.math.abs(delta)
            average += delta * (if (delta > 0) 0.65 else 0.25)
        }
        return KaraokeBuffer(track, elapsedMs, average, jitter)
    }
}

internal class KaraokeBuffer(
    val track: Instrumental,
    elapsedMs: Long,
    private val blockMs: Double = elapsedMs.toDouble() / (track.frames / Instrumental.BLOCK).coerceAtLeast(1),
    private val jitter: Double = 0.0,
) {
    fun ready(positionMs: Long, durationMs: Long, speed: Float, playing: Boolean): Boolean {
        val rendered = track.frames * 1000L / 44100
        val end = rendered + track.startUs / 1000
        val rate = speed.coerceAtLeast(0.1f).toDouble()
        val ahead = (end - positionMs) / rate
        val reserve = (2200.0 + jitter).coerceAtMost(5000.0)
        if (playing) return ahead >= reserve
        if (rendered < 10000 || durationMs <= 0) return false
        val remaining = (durationMs - end).coerceAtLeast(0)
        // The last partial block still costs one full prediction.
        val blocks = (remaining + 4999) / 5000
        val predicted = blockMs * 1.04 + jitter * 0.5
        val deficit = (blocks * predicted - remaining / rate).coerceAtLeast(0.0)
        val headroom = maxOf(8000.0, reserve + predicted + deficit)
        return ahead >= headroom
    }
}

// HQ 4 used "id|rendition". Share its eviction budget, never its audio.
internal fun instrumentalKey(modelHash: String, id: String, rendition: String) = "$modelHash|$id|$rendition"

internal class InstrumentalCache(private val dir: File, private val budget: Long = 512L * 1024 * 1024) {
    private val part = File(dir, "pending.tmp")

    /** Single writer, call after output.flush(). Map only newly committed five-second
     * pages. No copying old audio or file access on the player thread. */
    inner class Preview {
        private val pages = ArrayList<ShortBuffer>()

        fun append(frames: Long, startUs: Long): Instrumental {
            check(frames == (pages.size + 1L) * Instrumental.BLOCK)
            RandomAccessFile(part, "r").use { file ->
                check(file.length() >= 16 + frames * 4)
                val size = Instrumental.BLOCK * 4L
                val page = file.channel.map(FileChannel.MapMode.READ_ONLY, 16 + pages.size * size, size)
                pages.add(page.load().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer())
            }
            return Instrumental(pages.toTypedArray(), startUs)
        }
    }

    private fun file(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.pcm")
    }

    fun read(key: String): Instrumental? {
        val f = file(key)
        if (!f.isFile) return null
        return runCatching {
            RandomAccessFile(f, "r").use { input ->
                val frames = input.readLong()
                val startUs = input.readLong()
                check(frames in 1..(budget / 4) && f.length() == 16 + frames * 4)
                val mapping = input.channel.map(FileChannel.MapMode.READ_ONLY, 16, frames * 4)
                mapping.load()
                f.setLastModified(System.currentTimeMillis())
                Instrumental(mapping.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(), startUs)
            }
        }.getOrNull()
    }

    /** Single writer. A failed or cancelled render never becomes a cache hit. */
    fun render(key: String, expectedFrames: Long, write: (OutputStream) -> Long): Instrumental {
        check(dir.isDirectory || dir.mkdirs())
        val target = file(key)
        try {
            check(expectedFrames <= (budget - 16) / 4) { "Track exceeds cache capacity" }
            val startUs = part.outputStream().buffered(65536).use { output ->
                output.write(ByteArray(16))
                write(output)
            }
            val frames = (part.length() - 16) / 4
            check(frames > 0 && part.length() <= budget && frames + 44100 >= expectedFrames) { "Incomplete track" }
            RandomAccessFile(part, "rw").use { it.writeLong(frames); it.writeLong(startUs) }
            check(part.renameTo(target))
            val old = dir.listFiles().orEmpty().filter { it != target && it.extension == "pcm" }
            var size = old.sumOf { it.length() } + target.length()
            for (entry in old.sortedBy { it.lastModified() }) {
                if (size <= budget) break
                val bytes = entry.length()
                if (entry.delete()) size -= bytes
            }
            return checkNotNull(read(key))
        } finally {
            part.delete()
        }
    }
}
