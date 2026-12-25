package com.music.bitchord.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.music.bitchord.data.sources.tidal.TidalDashStore
import java.io.IOException

/**
 * Serves Tidal's in-memory DASH manifests to Media3 without a local socket.
 *
 * Only `tidal-dash://manifest/<hash>.mpd` is handled; every other URI is
 * delegated to the downstream factory unchanged. The manifest itself names
 * absolute CDN URLs for its initialization and media segments, so those
 * segment reads still go out through the ordinary OkHttp data source.
 */
@UnstableApi
class TidalManifestDataSource : BaseDataSource(/* isNetwork = */ false) {

    private var bytes: ByteArray? = null
    private var position = 0
    private var endPosition = 0
    private var openedUri: Uri? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val data = TidalDashStore.manifestBytes(dataSpec.uri.toString())
            ?: throw IOException("Tidal manifest is no longer available")
        val start = dataSpec.position
        if (start < 0 || start > data.size.toLong()) {
            throw IOException("Invalid position for Tidal manifest: $start")
        }
        val available = data.size - start.toInt()
        val length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            available.toLong()
        } else {
            minOf(available.toLong(), dataSpec.length)
        }
        transferInitializing(dataSpec)
        bytes = data
        position = start.toInt()
        endPosition = position + length.toInt()
        openedUri = dataSpec.uri
        opened = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened) throw IOException("Tidal manifest source is not open")
        val data = bytes ?: return C.RESULT_END_OF_INPUT
        if (position >= endPosition) return C.RESULT_END_OF_INPUT
        val count = minOf(length, endPosition - position)
        System.arraycopy(data, position, buffer, offset, count)
        position += count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        bytes = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    /** Routes `tidal-dash` to [TidalManifestDataSource] and everything else to [downstream]. */
    class RoutingFactory(private val downstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = RoutingDataSource(downstream.createDataSource())

        private class RoutingDataSource(private val inner: DataSource) : DataSource {
            private val manifest = TidalManifestDataSource()
            private var active: DataSource = inner

            override fun addTransferListener(transferListener: TransferListener) {
                inner.addTransferListener(transferListener)
                manifest.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                active = if (dataSpec.uri.scheme == TidalDashStore.SCHEME) manifest else inner
                return active.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                active.read(buffer, offset, length)

            override fun getUri(): Uri? = active.uri

            override fun close() = active.close()
        }
    }
}
