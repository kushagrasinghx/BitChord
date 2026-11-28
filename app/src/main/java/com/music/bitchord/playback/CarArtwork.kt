package com.music.bitchord.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/**
 * Covers for Android Auto's browse screens, which load artwork only from
 * `content://` and `android.resource://` URIs: a remote cover handed over as
 * `https://` draws as an empty tile.
 *
 * The session swaps each remote cover for a key here, and [CarArtworkProvider]
 * serves only keys the session handed out, so the exported provider is never
 * a way for another app to make BitChord fetch a URL of its choosing.
 */
object CarArtwork {
    const val MAX_ENTRIES = 2_000

    private val urls = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MAX_ENTRIES
    }

    /** The key standing in for a remote [url], or null when it isn't one. */
    fun register(url: String): String? {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        val key = UUID.nameUUIDFromBytes(url.toByteArray()).toString()
        synchronized(urls) { urls[key] = url }
        return key
    }

    fun lookup(key: String): String? = synchronized(urls) { urls[key] }
}

class CarArtworkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        val context = context ?: throw FileNotFoundException(uri.toString())
        val url = uri.lastPathSegment?.let(CarArtwork::lookup) ?: throw FileNotFoundException(uri.toString())
        // Through Coil, so the phone's cached covers and its YouTube/WebDAV
        // handling are reused; the head unit keeps its own copy once drawn.
        val bitmap = runBlocking {
            withTimeoutOrNull(5_000) {
                val request = ImageRequest.Builder(context).data(url).allowHardware(false).build()
                (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
            }
        } ?: throw FileNotFoundException(url)
        // Unlinked once opened: the descriptor stays readable and nothing piles up on disk.
        val file = File.createTempFile("carart", ".jpg", context.cacheDir)
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
