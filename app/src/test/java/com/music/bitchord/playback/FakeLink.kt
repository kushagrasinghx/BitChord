package com.music.bitchord.playback

import android.net.TestUri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * One byte stream both sides of Smart Track Buffering read: the player's own
 * upstream DataSource and the copy's range fetcher. Flipping [offline] is the
 * airplane switch: every open or read after it fails like a dead connection,
 * without any socket being kept alive behind the test's back.
 */
internal class FakeLink(private val payload: ByteArray) {

    val offline = AtomicBoolean(false)
    val upstreamOpens = AtomicLong()
    val upstreamBytes = AtomicLong()

    fun failIfOffline() {
        if (offline.get()) throw IOException("network unavailable")
    }

    fun slice(position: Long, length: Long): Pair<Int, Int> {
        if (position < 0 || position >= payload.size) return payload.size to 0
        val end = if (length < 0) payload.size.toLong() else minOf(payload.size.toLong(), position + length)
        return position.toInt() to (end - position).coerceAtLeast(0L).toInt()
    }

    /** The player's upstream: a real Media3 [DataSource] over [payload]. */
    inner class Upstream : DataSource {
        private var position = 0
        private var limit = 0
        private var opened = false
        private var uri: TestUri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            failIfOffline()
            val (start, count) = slice(dataSpec.position, dataSpec.length)
            position = start
            limit = start + count
            opened = true
            uri = dataSpec.uri as TestUri
            upstreamOpens.incrementAndGet()
            return count.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            failIfOffline()
            if (!opened) throw IOException("not open")
            if (position >= limit) return -1
            val take = minOf(length, limit - position)
            System.arraycopy(payload, position, buffer, offset, take)
            position += take
            upstreamBytes.addAndGet(take.toLong())
            return take
        }

        override fun getUri(): TestUri? = uri

        override fun close() {
            opened = false
        }
    }

    val upstreamFactory: DataSource.Factory = DataSource.Factory { Upstream() }

    private val fileLock = Any()

    /**
     * Writes [bytes] starting at [position] into [destination], as the copy
     * job would, and returns the new length. Fails while offline.
     */
    fun appendTo(destination: File, bytes: ByteArray, position: Long): Long {
        failIfOffline()
        synchronized(fileLock) {
            RandomAccessFile(destination, "rw").use { file ->
                if (file.length() != position) throw IOException("file at ${file.length()}, expected $position")
                file.seek(position)
                file.write(bytes)
                return file.length()
            }
        }
    }
}
