package com.music.bitchord.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Device-local artwork for playlists and albums, independent of their metadata. */
internal object PlaylistCoverStore {
    private const val SIZE = 512
    private const val MAX_DECODE_SIDE = 4096
    private val lock = Mutex()
    private var storage: CollectionCoverStorage? = null
    private val _covers = MutableStateFlow<Map<CollectionCoverKey, CollectionCover>>(emptyMap())
    val covers = _covers.asStateFlow()
    private val _albumAliases = MutableStateFlow<Map<CollectionCoverKey, CollectionCoverKey>>(emptyMap())
    val albumAliases = _albumAliases.asStateFlow()

    suspend fun recordAlbumAlias(context: Context, catalogId: String, playlistId: String) {
        val (catalog, backing) = CollectionCoverKey.albumAlias(catalogId, playlistId) ?: return
        withContext(Dispatchers.IO) {
            lock.withLock {
                val disk = storage(context)
                if (_albumAliases.value[catalog] == backing) return@withLock
                try {
                    // The latest edit wins even if it preceded metadata that proved the alias.
                    val previous = _covers.value[catalog]
                    val existing = _covers.value[backing]
                    if (previous?.readable == true && previous.file.isFile &&
                        (existing?.readable != true || disk.isNewerOrSame(catalog, backing))
                    ) {
                        val migrated = disk.write(backing) { out -> previous.file.inputStream().use { it.copyTo(out) } }
                        _covers.update { it + (backing to migrated) }
                    }
                    disk.writeAlias(catalog, backing)
                    _albumAliases.update { it + (catalog to backing) }
                    if (previous != null) {
                        disk.remove(catalog)
                        _covers.update { it - catalog }
                    }
                } catch (failure: IOException) {
                    refreshAfterFailure(disk, catalog)
                    refreshAfterFailure(disk, backing)
                    _albumAliases.value = disk.readAliases()
                    throw failure
                }
            }
        }
    }

    fun resolveKey(key: CollectionCoverKey): CollectionCoverKey = _albumAliases.value[key] ?: key

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock { storage(context) }
        Unit
    }

    @Suppress("DEPRECATION") // WEBP is the lossy encoder before API 30.
    suspend fun set(context: Context, key: CollectionCoverKey, uri: Uri) = withContext(Dispatchers.IO) {
        lock.withLock {
            val disk = storage(context)
            val destination = resolveKey(key)
            val decoded = if (Build.VERSION.SDK_INT >= 28) decode(context, uri) else decodeLegacy(context, uri)
            try {
                val edge = minOf(decoded.width, decoded.height)
                val square = Bitmap.createBitmap(decoded, (decoded.width - edge) / 2, (decoded.height - edge) / 2, edge, edge)
                try {
                    val scaled = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
                    try {
                        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY
                        else Bitmap.CompressFormat.WEBP
                        try {
                            val cover = disk.write(destination) { check(scaled.compress(format, 80, it)) }
                            _covers.update { it + (destination to cover) }
                        } catch (failure: IOException) {
                            refreshAfterFailure(disk, destination)
                            throw failure
                        }
                    } finally {
                        if (scaled !== square) scaled.recycle()
                    }
                } finally {
                    if (square !== decoded) square.recycle()
                }
            } finally {
                decoded.recycle()
            }
        }
    }

    suspend fun remove(context: Context, key: CollectionCoverKey) = withContext(Dispatchers.IO) {
        lock.withLock {
            val disk = storage(context)
            val destination = resolveKey(key)
            try {
                disk.remove(destination)
                _covers.update { it - destination }
            } catch (failure: IOException) {
                refreshAfterFailure(disk, destination)
                throw failure
            }
        }
    }

    // Suppress only the failed revision so visible surfaces fall back without retry loops.
    fun markUnreadable(key: CollectionCoverKey, cover: CollectionCover) {
        _covers.update { if (it[key] == cover) it + (key to cover.copy(readable = false)) else it }
    }

    // A directory fsync can fail after the rename/unlink is already visible.
    // Read the pointer back without pruning the still-recoverable previous revision.
    private fun refreshAfterFailure(disk: CollectionCoverStorage, key: CollectionCoverKey) {
        val current = try { disk.current(key) } catch (_: IOException) { return }
        _covers.update { covers ->
            when {
                current == null -> covers - key
                covers[key]?.revision == current.revision && covers[key]?.readable == false -> covers
                else -> covers + (key to current)
            }
        }
    }

    private fun storage(context: Context): CollectionCoverStorage = storage ?: run {
        // Explicitly device-local: do not include the overrides in Android Auto Backup.
        CollectionCoverStorage(File(context.noBackupFilesDir, "collection_covers"), ::syncDirectory).also {
            _covers.value = it.readAll()
            _albumAliases.value = it.readAliases()
            storage = it
        }
    }

    private fun syncDirectory(directory: File) {
        try {
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        } catch (failure: ErrnoException) {
            throw IOException("Could not sync collection cover directory", failure)
        }
    }

    @RequiresApi(28)
    private fun decode(context: Context, uri: Uri): Bitmap = ImageDecoder.decodeBitmap(
        ImageDecoder.createSource(context.contentResolver, uri),
    ) { decoder, info, _ ->
        val (width, height) = info.size.run { width to height }
        val scale = minOf(1.0, SIZE.toDouble() / minOf(width, height), MAX_DECODE_SIDE.toDouble() / maxOf(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val edge = minOf(w, h)
        val left = (w - edge) / 2
        val top = (h - edge) / 2
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(w, h)
        decoder.setCrop(Rect(left, top, left + edge, top + edge))
    }

    private fun decodeLegacy(context: Context, uri: Uri): Bitmap {
        fun open() = checkNotNull(context.contentResolver.openInputStream(uri))
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, options) }
        check(options.outWidth > 0 && options.outHeight > 0)
        val shortSide = minOf(options.outWidth, options.outHeight)
        val longSide = maxOf(options.outWidth, options.outHeight)
        var sample = 1
        while (shortSide / sample >= SIZE * 2 || longSide / sample > MAX_DECODE_SIDE) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return checkNotNull(open().use { BitmapFactory.decodeStream(it, null, options) })
    }
}
