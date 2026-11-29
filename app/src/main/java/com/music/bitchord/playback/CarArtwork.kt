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
import coil3.size.Scale
import coil3.toBitmap
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.artworkAt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    const val MAX_SIZE_PX = 1_024

    /** The size covers are fetched at: the player's own size, or the car's hint when that is larger. */
    @Volatile var sizePx: Int = NOTIFICATION_ART_PX

    /** `qr:<text>`: a QR code of the text, drawn by the provider (the party's invite on the car screen). */
    const val QR_PREFIX = "qr:"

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
                url.startsWith("file://") || url.startsWith("content://") || url.startsWith(QR_PREFIX))
        ) return null
        val key = UUID.nameUUIDFromBytes(salt + url.toByteArray()).toString()
        synchronized(urls) { urls[key] = url }
        return key
    }

    fun lookup(key: String): String? = synchronized(urls) { urls[key] }

    private val loading = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()

    /**
     * [load]'s result for [key], loaded once however many ask while it runs: the head unit asks
     * for each cover about 15 times at once, and each request held a binder thread through its
     * own fetch, decode and encode. Nothing is kept after; Coil's caches serve a later request.
     */
    suspend fun loadOnce(key: String, load: suspend () -> ByteArray?): ByteArray? {
        val mine = CompletableDeferred<ByteArray?>()
        loading.putIfAbsent(key, mine)?.let { return it.await() }
        try {
            return load().also { mine.complete(it) }
        } finally {
            // A load that failed or timed out leaves the others with nothing, not an exception.
            mine.complete(null)
            loading.remove(key, mine)
        }
    }

    /** A YouTube video's still (`/vi/<id>/…`), as opposed to an album cover. */
    private val VIDEO_STILL = Regex("""ytimg\.com/vi(_webp)?/""")

    fun isVideoStill(url: String) = VIDEO_STILL.containsMatchIn(url)

    /**
     * The square this provider cuts a video still to, for the session to show in its place;
     * null for anything else. The car's player and queue load the session's artwork URI
     * themselves, so this is the only way a still reaches them square.
     */
    fun squareStill(url: String, authority: String): String? =
        if (isVideoStill(url)) register(url)?.let { "content://$authority/$it" } else null

    /** [squareStill]'s inverse, for the app's own controllers: the URL a square stands in for. */
    fun original(url: String): String =
        if (url.startsWith("content://") && url.contains(".carart/")) lookup(url.substringAfterLast('/')) ?: url else url

    /**
     * The square, as (x, y, side), a cover is cut to. A car's tiles are always square,
     * and a music video's still fitted whole into one sits between black bars, where the
     * phone crops it. YouTube's 4:3 renditions already carry a 16:9 frame between bars
     * of their own, so a still is cut to that frame's height.
     */
    fun squareCrop(width: Int, height: Int, url: String): Triple<Int, Int, Int> {
        val frame = if (isVideoStill(url)) minOf(height, width * 9 / 16) else height
        val side = minOf(width, frame)
        return Triple((width - side) / 2, (height - side) / 2, side)
    }
}

class CarArtworkProvider : ContentProvider() {
    override fun onCreate() = true

    private val loads = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        val context = context ?: throw FileNotFoundException(uri.toString())
        val key = uri.lastPathSegment
        val url = key?.let(CarArtwork::lookup) ?: throw FileNotFoundException(uri.toString())
        if (url.startsWith(CarArtwork.QR_PREFIX)) {
            // PNG, not JPEG: compression artefacts on module edges cost scans.
            return writeOnce(context, qrBitmap(url.removePrefix(CarArtwork.QR_PREFIX), NOTIFICATION_ART_PX).encoded(Bitmap.CompressFormat.PNG))
        }
        // A pipe, handed back at once and filled when the cover is ready: the head unit asks for
        // each cover about 15 times at once, and waiting out a slow fetch here held a binder
        // thread per request, enough to hold back the car's play and skip behind them.
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        loads.launch {
            try {
                val bytes = withTimeoutOrNull(5_000) { CarArtwork.loadOnce(key) { cover(context, url) } }
                if (bytes == null) write.closeWithError("no cover for $key")
                else ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) }
            } catch (e: Exception) {
                // Includes the head unit closing its end first; either way the reader gets an error.
                runCatching { write.closeWithError(e.toString()) }
            }
        }
        return read
    }

    /** [url]'s cover as the car's square JPEG, or null when it can't be fetched. */
    private suspend fun cover(context: android.content.Context, url: String): ByteArray? {
        // Through Coil, so the phone's cached covers and its YouTube/WebDAV
        // handling are reused; the head unit keeps its own copy once drawn.
        // The car's own size (a download's cover is full-size otherwise).
        // A still the session handed over is the queue's own small rendition; the car's is larger.
        val source = if (CarArtwork.isVideoStill(url)) url.artworkAt(CarArtwork.sizePx) ?: url else url
        // FILL, not the default FIT: the square is cut from the shorter side, so that side
        // has to reach the car's size. Fitted, a 16:9 still came out 544x306 and its square
        // 306px, scaled up nearly twice over by the car's player.
        val request = ImageRequest.Builder(context).data(source).size(CarArtwork.sizePx)
            .scale(Scale.FILL).allowHardware(false).build()
        val bitmap = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap() ?: return null
        val (x, y, side) = CarArtwork.squareCrop(bitmap.width, bitmap.height, url)
        val square = if (side == bitmap.width && side == bitmap.height) bitmap else Bitmap.createBitmap(bitmap, x, y, side, side)
        return square.encoded(Bitmap.CompressFormat.JPEG)
    }

    private fun Bitmap.encoded(format: Bitmap.CompressFormat): ByteArray =
        ByteArrayOutputStream().also { compress(format, 90, it) }.toByteArray()

    /** Unlinked once opened: the descriptor stays readable and nothing piles up on disk. */
    private fun writeOnce(context: android.content.Context, bytes: ByteArray): ParcelFileDescriptor {
        val file = File.createTempFile("carart", null, context.cacheDir)
        try {
            file.writeBytes(bytes)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    /** Black modules on white with a two-module quiet zone, scaled to whole pixels per module. */
    private fun qrBitmap(text: String, sizePx: Int): Bitmap {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            text,
            com.google.zxing.BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(
                com.google.zxing.EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L,
                com.google.zxing.EncodeHintType.MARGIN to 2,
            ),
        )
        val scale = (sizePx / matrix.width).coerceAtLeast(1)
        val size = matrix.width * scale
        val pixels = IntArray(size * size) { i ->
            if (matrix.get((i % size) / scale, (i / size) / scale)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    override fun getType(uri: Uri) = "image/*"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
