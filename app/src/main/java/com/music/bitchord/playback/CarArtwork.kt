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
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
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

    // Per process, so another app can't hash a thumbnail URL itself and ask the
    // exported provider whether the driver browsed it. Keys already die with the process.
    private val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }

    // shortcut: keys live in memory, so a cover the head unit cached stops resolving after the
    // process dies until that folder is browsed again; persist them if that shows up as blank art.
    private val urls = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MAX_ENTRIES
    }

    /**
     * The key standing in for a cover the car can't open itself, or null when it can.
     * That includes local covers: a download's `file://` art and MediaStore's
     * `content://` album art are this app's to read, not the head unit's.
     */
    fun register(url: String): String? {
        val readable = url.startsWith("android.resource://") || url.contains(".carart/")
        if (readable || !(url.startsWith("http://") || url.startsWith("https://") ||
                url.startsWith("file://") || url.startsWith("content://"))
        ) return null
        val key = UUID.nameUUIDFromBytes(salt + url.toByteArray()).toString()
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
                // The size the session already asks remote covers at; a download's cover is full-size.
                val request = ImageRequest.Builder(context).data(url).size(NOTIFICATION_ART_PX).allowHardware(false).build()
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
