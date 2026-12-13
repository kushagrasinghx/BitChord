package com.music.bitchord.data.canvas

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * The four kinds of artwork a listener can supply themselves.
 *
 * Canvases are videos; signatures and album logos are still images. They are
 * kept in one list so Settings can manage them together, but they are looked up
 * by different keys: a song canvas by title and artist, an album canvas or logo
 * by album and artist, a signature by artist alone.
 */
enum class CustomArtworkKind {
    SONG_CANVAS,
    ALBUM_CANVAS,
    ARTIST_SIGNATURE,
    ALBUM_LOGO;

    val isVideo: Boolean get() = this == SONG_CANVAS || this == ALBUM_CANVAS
    val isSignature: Boolean get() = this == ARTIST_SIGNATURE
}

/** One attachment, and where its copied file lives. */
data class CustomArtworkEntry(
    val id: String,
    val kind: CustomArtworkKind,
    /** Song title, album title, or artist name depending on [kind]. */
    val title: String,
    val artist: String,
    /** Album title for the album-keyed kinds, else blank. */
    val album: String,
    val path: String,
    val mimeType: String,
    /** Width over height, read from the image; 1 for a video. */
    val aspect: Float,
) {
    val fileUri: String get() = Uri.fromFile(File(path)).toString()

    /** Lowercase extension-like format, e.g. "png" or "svg". */
    val format: String
        get() = when (val subtype = mimeType.substringAfter('/', "").lowercase(Locale.ROOT)) {
            "svg+xml" -> "svg"
            else -> subtype
        }

    fun toCanvasArtwork(): CanvasArtwork = CanvasArtwork(
        url = fileUri,
        title = title,
        artist = artist,
        album = album.takeIf { it.isNotBlank() },
        source = CanvasSource.CUSTOM,
    )

    fun toArtistSignature(): ArtistSignature = ArtistSignature(
        imageUrl = fileUri,
        aspect = aspect.coerceIn(0.1f, 12f),
        format = format,
    )
}

/**
 * Artwork the listener attached themselves, copied out of the document picker
 * and kept in app storage.
 *
 * Kept apart from [CanvasRepository] on purpose. A provider answer is a guess
 * that has to be checked against the track; this is not a guess — the listener
 * said which song or album it belongs to — so it is looked up first and wins.
 * The matching is still name-based rather than id-based, because the same
 * album arrives under a different browse id from a search, a library and a
 * download, and a custom canvas should follow the release, not one of them.
 *
 * Files are copied rather than referenced: a `content://` grant from the
 * picker is not guaranteed to outlive the process, and Auto Backup would not
 * carry a file the app never owned.
 */
object CustomArtworkStore {

    private const val TAG = "CustomArtwork"
    private const val DIR_NAME = "custom-artwork"
    private const val INDEX_NAME = "index.json"
    private const val MAX_VIDEO_BYTES = 150L * 1024 * 1024
    private const val MAX_IMAGE_BYTES = 25L * 1024 * 1024

    private val lock = Any()
    private var appContext: Context? = null
    private var indexFile: File? = null

    private val _entries = MutableStateFlow<List<CustomArtworkEntry>>(emptyList())
    val entries: StateFlow<List<CustomArtworkEntry>> = _entries.asStateFlow()

    /** Ticks whenever an attachment is added or removed, so caches can re-read. */
    private val _updates = MutableStateFlow(0)
    val updates: StateFlow<Int> = _updates.asStateFlow()

    fun init(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            appContext = ctx
            val dir = File(ctx.filesDir, DIR_NAME).apply { mkdirs() }
            indexFile = File(dir, INDEX_NAME)
            _entries.value = readIndex(indexFile!!)
        }
    }

    /** The canvas chosen for [song], or for its album when only that has one. */
    fun canvasFor(song: Song): CustomArtworkEntry? =
        songCanvas(song) ?: song.albumName?.let { albumCanvas(it, song.artist) }

    fun songCanvas(song: Song): CustomArtworkEntry? =
        first { it.kind == CustomArtworkKind.SONG_CANVAS && it.matchesSong(song.title, song.artist) }

    fun albumCanvas(album: String, artist: String): CustomArtworkEntry? =
        first { it.kind == CustomArtworkKind.ALBUM_CANVAS && it.matchesAlbum(album, artist) }

    fun artistSignature(artist: String): CustomArtworkEntry? =
        first { it.kind == CustomArtworkKind.ARTIST_SIGNATURE && it.matchesArtist(artist) }

    fun albumLogo(album: String, artist: String): CustomArtworkEntry? =
        first { it.kind == CustomArtworkKind.ALBUM_LOGO && it.matchesAlbum(album, artist) }

    /**
     * Copies [source] into app storage and records it, replacing any earlier
     * attachment with the same kind and names.
     *
     * Runs on IO because a canvas can be a few dozen megabytes. The failure is
     * returned rather than thrown: the editor puts its message under the form.
     */
    suspend fun add(
        kind: CustomArtworkKind,
        songTitle: String,
        artist: String,
        album: String,
        source: Uri,
    ): Result<CustomArtworkEntry> = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext Result.failure(IllegalStateException("Artwork store is not ready"))
        val credit = artist.trim()
        val title = if (kind == CustomArtworkKind.ARTIST_SIGNATURE) credit else songTitle.trim()
        val release = album.trim()
        if (kind != CustomArtworkKind.ARTIST_SIGNATURE && (title.isEmpty() || credit.isEmpty())) {
            return@withContext Result.failure(IllegalArgumentException("Title and artist are required"))
        }
        if (kind == CustomArtworkKind.ARTIST_SIGNATURE && credit.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Artist is required"))
        }
        if ((kind == CustomArtworkKind.ALBUM_CANVAS || kind == CustomArtworkKind.ALBUM_LOGO) && release.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Album is required"))
        }

        val displayName = displayName(ctx, source)
        val declared = ctx.contentResolver.getType(source)
        val guessed = mimeFromName(displayName)
        val mime = when {
            declared != null && (declared.startsWith("video/") || declared.startsWith("image/")) -> declared
            guessed != null -> guessed
            else -> declared.orEmpty()
        }
        if (kind.isVideo && !mime.startsWith("video/")) {
            return@withContext Result.failure(IllegalArgumentException("Choose a video file"))
        }
        if (!kind.isVideo && !mime.startsWith("image/")) {
            return@withContext Result.failure(IllegalArgumentException("Choose an image file"))
        }

        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?: displayName?.substringAfterLast('.', "")?.takeIf { it.length in 1..8 }
            ?: if (kind.isVideo) "mp4" else "png"
        val id = UUID.randomUUID().toString()
        val target = File(File(ctx.filesDir, DIR_NAME).apply { mkdirs() }, "$id.$extension")
        val limit = if (kind.isVideo) MAX_VIDEO_BYTES else MAX_IMAGE_BYTES
        val copied = runCatching {
            ctx.contentResolver.openInputStream(source)?.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > limit) throw ArtworkTooLargeException()
                        output.write(buffer, 0, read)
                    }
                }
            } ?: error("Could not open the chosen file")
        }
        copied.exceptionOrNull()?.let { failure ->
            target.delete()
            val message = if (failure is ArtworkTooLargeException) {
                "That file is too large. Choose one under ${if (kind.isVideo) "150 MB" else "25 MB"}."
            } else {
                failure.message ?: "Could not copy the chosen file"
            }
            return@withContext Result.failure(IllegalStateException(message))
        }

        val entry = CustomArtworkEntry(
            id = id,
            kind = kind,
            title = title,
            artist = if (kind.isSignature) "" else credit,
            album = release,
            path = target.absolutePath,
            mimeType = mime,
            aspect = if (kind.isVideo) 1f else imageAspect(target, mime, kind),
        )
        synchronized(lock) {
            val replaced = _entries.value.filter { existing ->
                existing.kind == kind && when (kind) {
                    CustomArtworkKind.SONG_CANVAS -> existing.matchesSong(title, credit)
                    CustomArtworkKind.ALBUM_CANVAS,
                    CustomArtworkKind.ALBUM_LOGO,
                    -> existing.matchesAlbum(title, credit)
                    CustomArtworkKind.ARTIST_SIGNATURE -> existing.matchesArtist(credit)
                }
            }
            replaced.forEach { File(it.path).delete() }
            val next = _entries.value.filterNot { it in replaced } + entry
            _entries.value = next
            writeIndex(next)
        }
        _updates.value++
        Result.success(entry)
    }

    fun remove(id: String) {
        synchronized(lock) {
            val entry = _entries.value.firstOrNull { it.id == id } ?: return
            File(entry.path).delete()
            val next = _entries.value.filterNot { it.id == id }
            _entries.value = next
            writeIndex(next)
        }
        _updates.value++
    }

    private fun first(predicate: (CustomArtworkEntry) -> Boolean): CustomArtworkEntry? =
        entries.value.firstOrNull(predicate)

    private fun readIndex(file: File): List<CustomArtworkEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val root = JSONObject(file.readText())
            val array = root.optJSONArray("entries") ?: return emptyList()
            buildList {
                for (i in 0 until array.length()) {
                    val json = array.optJSONObject(i) ?: continue
                    val entry = parseEntry(json) ?: continue
                    if (File(entry.path).isFile) add(entry)
                }
            }
        }.getOrElse {
            Log.d(TAG, "could not read the index: ${it.message}")
            emptyList()
        }
    }

    private fun parseEntry(json: JSONObject): CustomArtworkEntry? = runCatching {
        CustomArtworkEntry(
            id = json.getString("id"),
            kind = CustomArtworkKind.valueOf(json.getString("kind")),
            title = json.optString("title"),
            artist = json.optString("artist"),
            album = json.optString("album"),
            path = json.getString("path"),
            mimeType = json.optString("mimeType"),
            aspect = json.optDouble("aspect", 1.0).toFloat(),
        )
    }.getOrNull()

    private fun writeIndex(entries: List<CustomArtworkEntry>) {
        val file = indexFile ?: return
        runCatching {
            val array = JSONArray()
            entries.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("kind", entry.kind.name)
                        .put("title", entry.title)
                        .put("artist", entry.artist)
                        .put("album", entry.album)
                        .put("path", entry.path)
                        .put("mimeType", entry.mimeType)
                        .put("aspect", entry.aspect.toDouble()),
                )
            }
            val target = JSONObject().put("entries", array).toString()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(target)
            if (!temp.renameTo(file)) {
                file.writeText(target)
                temp.delete()
            }
        }.onFailure { Log.d(TAG, "could not write the index: ${it.message}") }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    private fun mimeFromName(name: String?): String? {
        val extension = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            ?: return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    }

    private fun imageAspect(file: File, mime: String, kind: CustomArtworkKind): Float {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth > 0 && options.outHeight > 0) {
            return options.outWidth.toFloat() / options.outHeight
        }
        return if (kind.isSignature && mime == "image/svg+xml") 2.5f else 1f
    }

    private class ArtworkTooLargeException : Exception()
}

/**
 * Whether a stored song canvas belongs to [title]/[artist].
 *
 * Kept outside the store so the rule can be tested without Android's file
 * system: the title must fold to the same text, and the credits must name at
 * least one artist in common (so "A & B" still matches a canvas filed under
 * "A").
 */
internal fun CustomArtworkEntry.matchesSong(title: String, artist: String): Boolean =
    sameText(this.title, title) && artistMatches(this.artist, artist)

/**
 * Whether a stored album canvas or logo belongs to [album]/[artist].
 *
 * [CustomArtworkEntry.album] is authoritative; [title] is the fallback for an
 * entry written before the field existed.
 */
internal fun CustomArtworkEntry.matchesAlbum(album: String, artist: String): Boolean =
    sameText(this.album.ifBlank { title }, album) && artistMatches(this.artist, artist)

/** A handwritten signature is keyed by the artist's name alone. */
internal fun CustomArtworkEntry.matchesArtist(artist: String): Boolean =
    sameText(title, artist)

private fun sameText(a: String, b: String): Boolean {
    val left = a.normalizeForMatch()
    return left.isNotEmpty() && left == b.normalizeForMatch()
}

private fun artistMatches(entry: String, credit: String): Boolean {
    if (entry.isBlank() || credit.isBlank()) return entry.isBlank() && credit.isBlank()
    if (entry.normalizeForMatch() == credit.normalizeForMatch()) return true
    val stored = splitArtists(entry)
    val wanted = splitArtists(credit)
    return stored.isNotEmpty() && wanted.isNotEmpty() && stored.any { it in wanted }
}
