package com.music.bitchord.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.documentfile.provider.DocumentFile
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import java.io.File
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.text.Normalizer
import java.util.Locale

/**
 * Where a downloaded track goes, and how it gets there.
 *
 * The destination is the device's own Music folder, in a `BitVinyl`
 * subfolder — somewhere the file manager lists, other players can open, and a
 * user can back up or delete without going through this app. That choice is
 * what makes this class necessary at all: an app-private directory would be
 * four lines of [File], but a shared one crosses the scoped-storage line and
 * the two sides of that line have nothing in common.
 *
 * It goes through the audio collection rather than Downloads because that is
 * where audio belongs and where every other player on the device looks. What
 * first ruled Downloads out was narrower and is worth keeping on the record:
 * the files were `.webm` then — a container extension Android's own mime table
 * ties to video regardless of what MIME type this class declares for it — and a
 * Gallery app crawling Downloads for video-looking files does not care what a
 * column says otherwise. Nothing writes `.webm` any more (see [storable] and
 * `StreamResolver.resolveForDownload`), so that particular trap is behind us;
 * the conclusion it led to is still the right one.
 *
 *  - **API 29+** goes through [MediaStore]. There is no filesystem path to
 *    write to; the store mints a row, hands back a content uri, and the file
 *    exists at a location it chooses. `IS_PENDING` keeps the row invisible to
 *    everything else until the bytes are all there, so a cancelled download is
 *    never a half-file somebody can find and play.
 *  - **API 26–28** is a real path and a runtime permission. The file is written
 *    beside its final name with a `.part` suffix and renamed on completion,
 *    which is the same guarantee `IS_PENDING` gives for free above, and the
 *    media scanner is told afterwards or the file stays invisible to everything
 *    that reads the index rather than the disk.
 *
 * Neither side writes tags — this class only ever copies the bytes the server
 * on the other end sent. [MediaTagger] rewrites the finished file afterwards to
 * add them; the filename below is what every downloaded track carries
 * regardless of whether that rewrite finds a layout it recognises.
 */
object DownloadStore {

    private const val TAG = "BitVinyl"
    private const val IO_BUFFER_SIZE = 256 * 1024

    /** The subfolder of Music that everything lands in. */
    const val FOLDER = "BitVinyl"
    const val LEGACY_FOLDER = "BitChord"

    private val relativePath = "${Environment.DIRECTORY_MUSIC}/$FOLDER"
    private val legacyRelativePath = "${Environment.DIRECTORY_MUSIC}/$LEGACY_FOLDER"

    private val reservationLock = Any()
    private val activeReservations = HashSet<String>()

    /**
     * Whether saving needs `WRITE_EXTERNAL_STORAGE` asked for at runtime.
     *
     * Only below API 29. From there on the app writes through the media store,
     * which grants access to rows it created and needs no permission for them —
     * and the permission it would ask for isn't grantable anyway.
     *
     * Every version check in this file is written out inline rather than
     * routed through this, deliberately: lint reads an inline `SDK_INT`
     * comparison as a guard around the API-29 calls beside it and does not
     * read a boolean property the same way, so hiding the check behind a name
     * costs a `NewApi` error on the release build.
     */
    fun needsLegacyPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    // ---- Naming -------------------------------------------------------------

    /**
     * What the file is called: `Title - Artist.ext`.
     *
     * The artist is part of every name rather than a fallback, which is what
     * keeps two recordings that happen to share a title from being filed as
     * one. [fileNameCandidates] is what a download actually asks for: the same
     * name first, then a release-qualified and finally an identity-qualified
     * version, each only reached when the previous one is already taken by a
     * different recording.
     */
    fun fileNameFor(song: Song, extension: String): String =
        fileNameCandidates(song, extension).first().name

    /** Which of the progressively more specific names a candidate is. */
    internal enum class NameKind { BASE, ALBUM, VIDEO_ID }

    internal class FileNameCandidate(val name: String, val kind: NameKind)

    /**
     * Every acceptable name for [song], least specific first.
     *
     * - [NameKind.BASE] is the readable one: `Title - Artist.ext`.
     * - [NameKind.ALBUM] adds the release, for the same artist with two
     *   different recordings of one title.
     * - [NameKind.VIDEO_ID] appends the stable source id, the final fallback
     *   when title, artist and release still collide (two different uploads,
     *   a live and a studio cut, or a re-upload).
     *
     * The suffix is only part of the name when it is reached, so the ordinary
     * case stays a name a person can read rather than an opaque hash.
     */
    internal fun fileNameCandidates(song: Song, extension: String): List<FileNameCandidate> {
        val title = sanitise(song.title)
        val artist = sanitise(primaryArtist(song))
        val album = sanitise(song.albumName.orEmpty())
        val id = sanitise(song.videoId)
        val base = when {
            title.isNotEmpty() && artist.isNotEmpty() -> "$title - $artist"
            title.isNotEmpty() -> title
            artist.isNotEmpty() -> artist
            else -> id.ifEmpty { "download" }
        }
        val candidates = buildList {
            add(FileNameCandidate(composeName(base, "", extension), NameKind.BASE))
            if (album.isNotEmpty()) {
                add(FileNameCandidate(composeName(base, "($album)", extension), NameKind.ALBUM))
            }
            if (id.isNotEmpty() && id != base) {
                add(FileNameCandidate(composeName(base, "[$id]", extension), NameKind.VIDEO_ID))
            }
        }
        return candidates.distinctBy { it.name }
    }

    /**
     * The name to use when every candidate is taken and there is no source id
     * left to distinguish them — `Title - Artist (2).ext`.
     *
     * Only reachable for a row with an empty id, but a download that can't be
     * named must not fall through to overwriting something.
     */
    internal fun disambiguatedName(stem: String, extension: String, number: Int): String =
        composeName(stem, "($number)", extension)

    /**
     * The artist a file is filed under.
     *
     * Prefer the first credited artist the row named separately; fall back to
     * the byline when the row had no per-artist links. The full byline is kept
     * for display and tagged metadata — this is only the filename's one name.
     */
    private fun primaryArtist(song: Song): String =
        song.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: song.artist

    /**
     * Build a filename from a stem and an optional qualifier, clipping the
     * readable part rather than the qualifier.
     *
     * Length is counted in UTF-8 bytes because that is what a filesystem and
     * MediaStore enforce. Counting characters let 120 CJK characters become a
     * 360-byte name that the store silently refused or truncated.
     */
    private fun composeName(stem: String, qualifier: String, extension: String): String {
        val ext = extension.lowercase(Locale.ROOT)
            .replace(NOT_EXTENSION, "")
            .ifEmpty { "bin" }
        val suffix = qualifier.takeIf { it.isNotBlank() }
            ?.let { clipUtf8(" ${sanitise(it)}", MAX_FILENAME_BYTES / 2) }
            .orEmpty()
        val suffixBytes = suffix.toByteArray(Charsets.UTF_8).size
        val extensionBytes = ext.toByteArray(Charsets.UTF_8).size + 1
        val stemBudget = (MAX_FILENAME_BYTES - extensionBytes - suffixBytes).coerceAtLeast(1)
        val readable = clipUtf8(stem, stemBudget)
            .trimEnd()
            .trimEnd('.')
            .ifEmpty { "download" }
        val name = "$readable$suffix.$ext"
        return avoidReservedName(name)
    }

    /** As much of [text] as fits in [maxBytes] UTF-8 bytes, without splitting a code point. */
    private fun clipUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        var end = text.length
        while (end > 0) {
            end--
            if (end > 0 &&
                text[end].isLowSurrogate() &&
                text[end - 1].isHighSurrogate()
            ) {
                end--
            }
            val candidate = text.substring(0, end)
            if (candidate.toByteArray(Charsets.UTF_8).size <= maxBytes) return candidate
        }
        return ""
    }

    /**
     * Everything a FAT32 volume, the media store or a shell would each object
     * to for its own reasons, plus the invisible formatting characters that
     * make two names look identical while being different files.
     *
     * ZWNJ and ZWJ are deliberately preserved: they are invisible but
     * orthographic in several scripts, so stripping them would change a real
     * title rather than just tidy a filename.
     */
    private fun sanitise(raw: String): String = Normalizer.normalize(raw, Normalizer.Form.NFC)
        .replace(INVISIBLE, "")
        .replace(ILLEGAL, " ")
        .replace(WHITESPACE, " ")
        .trim()
        .trim('.')

    private val ILLEGAL = Regex("""[\\/:*?"<>|\x00-\x1F\x7F]""")
    private val INVISIBLE = Regex("""[\u00AD\u061C\u200B\u200E\u200F\u202A-\u202E\u2060-\u2064\u2066-\u206F\uFEFF]""")
    private val WHITESPACE = Regex("""\s+""")
    private val NOT_EXTENSION = Regex("""[^a-z0-9]""")
    private val RESERVED = Regex("""(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)""")

    /** Long enough for anything real, short of the 255-byte filename ceiling. */
    private const val MAX_FILENAME_BYTES = 180

    private fun avoidReservedName(name: String): String =
        if (RESERVED.containsMatchIn(name)) "_$name" else name

    /** What a file of some codec is called and what the store is told it is. */
    class Storable(val extension: String, val mimeType: String)

    /**
     * How to file a track of [codec], or null if this device won't have it.
     *
     * A source that can serve lossless does not thereby serve something Android
     * will keep: the media store's audio collection accepts a closed list of
     * MIME types, and one it doesn't recognise is refused outright at [begin] —
     * which is a download that cannot start rather than one that sounds worse
     * than hoped.
     *
     * Only asked of manifests now, whose segments [ManifestFile] joins into one
     * of these. A plain file is named for what its opening bytes are — see
     * [Downloader.Container] — because a codec label alone can't tell raw ADTS
     * from AAC-in-MP4, and this table used to send every addon `aac` and `mp3`
     * to YouTube for want of an entry.
     *
     * Kept as a table rather than derived from the codec string because two of
     * these are not the identity mapping they look like. WAV's registered type
     * is `audio/x-wav` on Android, and ALAC ships inside an MP4 container, so an
     * ALAC file is an `.m4a` as far as both the store and [Mp4Tagger] are
     * concerned — the tagger works on the box tree and never asks what the
     * samples inside are.
     */
    fun storable(codec: String?): Storable? = when (codec?.lowercase(Locale.ROOT)?.trim()) {
        "flac", "x-flac" -> Storable("flac", "audio/flac")
        "wav", "x-wav", "wave" -> Storable("wav", "audio/x-wav")
        "alac", "m4a", "mp4", "eac3-joc", "ec3-joc", "dolby-atmos" -> Storable("m4a", "audio/mp4")
        else -> null
    }

    // ---- Lookup -------------------------------------------------------------

    /**
     * The uri of a file already saved under this name, or null.
     *
     * Worth asking before every download because the media store does not
     * refuse a duplicate — it silently renames it to `… (1)`, and a user who
     * taps download twice gets two copies rather than being told they already
     * have one.
     */
    fun existing(context: Context, name: String): Uri? {
        val customFolder = AppSettings.downloadFolderUri.value
        if (customFolder.isNotBlank()) {
            val treeUri = Uri.parse(customFolder)
            // 1. Direct filesystem check (instant, 0ms)
            resolveFilePath(treeUri, name)?.let { path ->
                val file = File(path)
                if (file.exists() && file.length() > 0L) {
                    val actualName = runCatching { file.canonicalFile.name }.getOrDefault(name)
                    return findDocumentFast(context, treeUri, actualName) ?: Uri.fromFile(file)
                }
            }
            // 2. Fast targeted SAF document query (1ms, avoids scanning directory)
            findDocumentFast(context, treeUri, name)?.let { return it }

            // 3. Fallback to a SAF document scan. Exact lookup above is enough
            // on external storage, but a provider may have kept a different
            // case or Unicode normalization for the same name, and creating the
            // requested name would then collide on a volume that folds them.
            val treeDir = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
            if (treeDir != null && treeDir.exists()) {
                val files = runCatching { treeDir.listFiles() }.getOrNull().orEmpty()
                val exact = files.firstOrNull { it.name == name && it.exists() }
                if (exact != null) return exact.uri
                val folded = files.firstOrNull { sameFileName(it.name, name) && it.exists() }
                if (folded != null) return folded.uri
            }
            return null
        }

        return if (!AppSettings.exportDownloads.value) {
            findMatchingFile(File(context.filesDir, "downloads"), name)?.let(Uri::fromFile)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaStoreEntry(context, name)
        } else {
            (findMatchingFile(legacyDir(), name) ?: findMatchingFile(legacyBitChordDir(), name))?.let(Uri::fromFile)
        }
    }

    /**
     * Find a file in [directory] matching [name] exactly first, then by
     * NFC-normalized case-insensitive comparison.
     */
    internal fun findMatchingFile(directory: File, name: String): File? {
        if (!directory.isDirectory) return null
        val exact = File(directory, name)
        if (exact.exists()) return exact
        return directory.listFiles()?.firstOrNull { sameFileName(it.name, name) }
    }

    /**
     * Whether a store's display name is [expected] as far as the volume is
     * concerned.
     *
     * Android's media store and the shared volume under it treat names as
     * case-insensitive. `Knockin' On Heaven's Door` and `Knockin' on Heaven's
     * Door` are one name there, and asking for the second silently gets a
     * `(1)` row rather than the file already holding the first. Looking only
     * for an exact match therefore missed the file that made the name taken,
     * and the collision-free naming below never got its turn.
     */
    internal fun sameFileName(actual: String?, expected: String): Boolean {
        if (actual.isNullOrEmpty()) return false
        return Normalizer.normalize(actual, Normalizer.Form.NFC)
            .equals(Normalizer.normalize(expected, Normalizer.Form.NFC), ignoreCase = true)
    }

    internal class MediaStoreRow(
        val id: Long,
        val displayName: String?,
        val relativePath: String?,
    )

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreEntry(context: Context, name: String): Uri? = runCatching {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
            ),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("%$FOLDER%", "%$LEGACY_FOLDER%"),
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val rows = generateSequence {
                if (!cursor.moveToNext()) null
                else MediaStoreRow(
                    id = cursor.getLong(idColumn),
                    displayName = cursor.getString(nameColumn),
                    relativePath = cursor.getString(pathColumn),
                )
            }
            val matchedId = selectMatchingMediaStoreRowId(
                rows = rows,
                requestedName = name,
                currentRelativePath = relativePath,
                legacyRelativePath = legacyRelativePath,
            ) ?: return@use null
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.buildUpon()
                .appendPath(matchedId.toString())
                .build()
        }
    }.onFailure { Log.w(TAG, "media store lookup failed for $name: ${it.message}") }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val column = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            if (column < 0 || cursor.isNull(column)) null else cursor.getString(column)
        }
    }.getOrNull()

    // ---- Reading a file's identity -----------------------------------------

    /** What a file says about itself, for telling two same-named files apart. */
    class AudioTags(
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long?,
    )

    /**
     * Tags read back off a finished file, or null when this format/provider
     * has none to read.
     *
     * Used only to resolve an ambiguity. A HLS package has no tag container,
     * an old file may predate tagging, and a provider may refuse the read;
     * all three are "unknown", never "mismatch".
     */
    fun tagsOf(context: Context, uri: Uri): AudioTags? = runCatching {
        // An offline HLS/DASH package is a directory-like playlist, not audio
        // MediaMetadataRetriever can open.
        if (uri.lastPathSegment == "playlist.m3u8") return null
        val retriever = MediaMetadataRetriever()
        try {
            if (uri.scheme == "file") {
                val path = uri.path ?: return null
                retriever.setDataSource(path)
            } else {
                retriever.setDataSource(context, uri)
            }
            AudioTags(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull(),
            )
        } finally {
            retriever.release()
        }
    }.getOrNull()

    /**
     * Whether [tags] positively identify a *different* recording than [song].
     *
     * Deliberately only says no on evidence. A missing tag is not evidence,
     * and a provider that can't read the file is not evidence either.
     *
     * [considerDuration] is true when deciding whether a same-named file may be
     * adopted, where a length difference is useful evidence of a different cut.
     * It is false when checking a file the app itself recorded for this id: the
     * record is stronger evidence than a duration read back from a container,
     * and catalogue durations and a video's audio often differ by more than the
     * tolerance. Length alone must not invalidate an existing download.
     */
    fun tagsConflict(tags: AudioTags, song: Song, considerDuration: Boolean = true): Boolean {
        val title = normalizeIdentityText(tags.title)
        if (title.isNotEmpty() && title != normalizeIdentityText(song.title)) return true

        val artist = normalizeIdentityText(tags.artist)
        if (artist.isNotEmpty() && !artistsCompatible(artist, normalizeIdentityText(song.artist))) {
            return true
        }

        val album = normalizeIdentityText(tags.album)
        val expectedAlbum = normalizeIdentityText(song.albumName)
        if (album.isNotEmpty() && expectedAlbum.isNotEmpty() && album != expectedAlbum) return true

        return considerDuration && !durationCompatible(tags.durationMs, song.durationMillis())
    }

    /**
     * Whether [tags] positively confirm the recording: title and artist were
     * both tagged and both match, and album/duration do not disagree.
     *
     * Stronger than [tagsConflict], for the case where a file was found by
     * name alone and there is no record saying it belongs to this song.
     */
    fun tagsConfirm(tags: AudioTags, song: Song): Boolean {
        val title = normalizeIdentityText(tags.title)
        val artist = normalizeIdentityText(tags.artist)
        if (title.isEmpty() || artist.isEmpty()) return false
        if (title != normalizeIdentityText(song.title)) return false
        if (!artistsCompatible(artist, normalizeIdentityText(song.artist))) return false

        val album = normalizeIdentityText(tags.album)
        val expectedAlbum = normalizeIdentityText(song.albumName)
        if (album != expectedAlbum) return false

        return durationCompatible(tags.durationMs, song.durationMillis())
    }

    /**
     * Tags and duration are both optional. When both sides know a duration,
     * ten seconds (or ten percent, whichever is larger) is enough to tell a
     * different cut from a truncated read.
     */
    private fun durationCompatible(actualMs: Long?, expectedMs: Long): Boolean {
        if (actualMs == null || actualMs <= 0 || expectedMs <= 0) return true
        val tolerance = maxOf(10_000L, expectedMs / 10)
        return kotlin.math.abs(actualMs - expectedMs) <= tolerance
    }

    /** The extension of [uri] as the filesystem/provider spells it, lowercased. */
    fun extensionOf(context: Context, uri: Uri): String? {
        val name = displayName(context, uri) ?: return null
        return name.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() }
    }

    fun displayName(context: Context, uri: Uri): String? {
        uri.path?.takeIf { uri.scheme == "file" }?.let { path ->
            return File(path).name.takeIf { it.isNotEmpty() }
        }
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index < 0 || cursor.isNull(index)) null else cursor.getString(index)
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    /**
     * Whether [uri] still names a file that is there.
     *
     * The record of what has been downloaded is kept by this app, but the files
     * are not this app's to keep: they sit in a folder built for the user to
     * manage, and one deleted from a file manager leaves the record behind
     * claiming a download that no longer exists. Cheap to ask, and the answer
     * is what stops the menu offering to delete nothing.
     */
    fun exists(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") return uri.path?.let { File(it).exists() } == true
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)

    fun hasContent(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            return uri.path?.let { path -> File(path).let { it.isFile && it.length() > 0L } } == true
        }
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            if (pfd.statSize > 0L) return@use true
            if (pfd.statSize == 0L) return@use false
            context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true
        } == true
    }.getOrDefault(false)

    fun delete(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            uri.path?.let { path ->
                val file = File(path)
                if (file.name == "playlist.m3u8" && file.parentFile?.parentFile?.name == "offline-hls") {
                    file.parentFile?.deleteRecursively() == true
                } else file.delete()
            } == true
        } else {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        }
    }.onFailure { Log.w(TAG, "could not delete $uri: ${it.message}") }.getOrDefault(false)

    // ---- Writing ------------------------------------------------------------

    /**
     * A destination that exists but is not yet a file anyone else can see.
     *
     * Every path out of here is either [commit] or [abort]; there is no third
     * option, because the thing being protected against is a partial file
     * surviving a failure and looking like a whole one.
     */
    /**
     * The provider gave the reservation a different name because something
     * already held the requested one — for example MediaStore's `(1)` suffix
     * for a name that differed only by case. The empty reservation has been
     * removed; the caller should try a more specific candidate.
     */
    class DestinationTaken(val target: String) :
        IllegalStateException("The name $target was taken while it was being reserved")

    class Pending internal constructor(
        private val context: Context,
        val uri: Uri,
        val name: String,
        /** Set on legacy or SAF staging paths: the `.part` file being written. */
        private val part: File?,
        /** Set on legacy path only: what [part] is renamed to. */
        private val target: File?,
        /** Set on custom SAF folder path: the destination DocumentFile directory and MIME type. */
        private val safTreeDir: DocumentFile? = null,
        private val mimeType: String? = null,
        private val reservationKey: String? = null,
    ) {
        /** The bytes being built, whether this is a MediaStore row, a legacy `.part` file, or a SAF staging file. */
        val tagUri: Uri get() = part?.let(Uri::fromFile) ?: uri

        fun openStream(): OutputStream =
            part?.outputStream()
                ?: context.contentResolver.openOutputStream(uri)
                ?: error("Could not open $name for writing")

        /** @return the uri the finished file can be reached at. */
        fun commit(): Uri {
            try {
                val dir = safTreeDir
                val stagingFile = part
                if (dir != null && stagingFile != null) {
                    if (!stagingFile.exists() || stagingFile.length() == 0L) {
                        error("Download file was empty or missing: $name")
                    }
                    // The name was chosen under the download lock and did not exist
                    // then. Never delete a same-named document here: if one has
                    // appeared since, it belongs to somebody else, and `createFile`
                    // will give this download a new document rather than overwrite
                    // the other one. Losing the race costs a suffix, not a file.
                    val doc = dir.createFile(mimeType ?: "audio/mpeg", name)
                        ?: error("Could not create $name in selected folder")

                    val totalExpected = stagingFile.length()
                    val written = runCatching {
                        stagingFile.inputStream().buffered(IO_BUFFER_SIZE).use { input ->
                            context.contentResolver.openOutputStream(doc.uri, "wt")?.buffered(IO_BUFFER_SIZE)?.use { output ->
                                input.copyTo(output, bufferSize = IO_BUFFER_SIZE)
                            } ?: error("Could not open $name for writing in selected folder")
                        }
                    }.getOrElse { ex ->
                        doc.delete()
                        throw ex
                    }

                    if (written != totalExpected) {
                        doc.delete()
                        error("Write incomplete: wrote $written of $totalExpected bytes to $name")
                    }
                    stagingFile.delete()

                    // Trigger MediaScanner scan if a filesystem path can be resolved
                    resolveFilePath(dir.uri, doc.name ?: name)?.let { path ->
                        MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf(mimeType ?: "audio/mpeg"), null)
                    }

                    return doc.uri
                }

                if (part != null && target != null) {
                    // A non-replacing move, not `renameTo`: on POSIX a rename
                    // silently replaces the destination, which is exactly how two
                    // concurrent downloads of same-named recordings used to lose
                    // one of the two. If something appeared under the name after it
                    // was reserved, fail this attempt rather than destroy it.
                    try {
                        Files.move(part.toPath(), target.toPath())
                    } catch (alreadyThere: FileAlreadyExistsException) {
                        error("A file named $name is already there; not overwriting it")
                    } catch (failure: java.nio.file.FileSystemException) {
                        error("Could not finish writing $name: ${failure.message}")
                    }
                    // Nothing indexes a file that simply appeared; without this it
                    // is on disk and invisible to every app that lists media.
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(target.absolutePath),
                        null,
                        null,
                    )
                    return Uri.fromFile(target)
                }
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
                return uri
            } finally {
                releaseReservation(reservationKey)
            }
        }

        fun abort() {
            try {
                part?.delete()
                if (part == null && safTreeDir == null) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
            } finally {
                releaseReservation(reservationKey)
            }
        }
    }

    internal fun destinationReservationKey(scope: String, name: String): String =
        "$scope:${Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)}"

    private fun currentStorageScope(): String {
        val customFolder = AppSettings.downloadFolderUri.value
        return when {
            customFolder.isNotBlank() -> "saf:$customFolder"
            !AppSettings.exportDownloads.value -> "private"
            else -> "public"
        }
    }

    internal fun tryReserveName(key: String): Boolean = synchronized(reservationLock) {
        activeReservations.add(key)
    }

    internal fun releaseReservation(key: String?) {
        if (key == null) return
        synchronized(reservationLock) {
            activeReservations.remove(key)
        }
    }

    /**
     * Reserve [name] and return somewhere to write it.
     *
     * @throws IllegalStateException if the folder or the store row can't be
     *   made — a failure worth surfacing, since every one of them means the
     *   download cannot start rather than that it might not finish.
     */
    fun begin(context: Context, name: String, mimeType: String): Pending {
        val key = destinationReservationKey(currentStorageScope(), name)
        if (!tryReserveName(key)) {
            throw DestinationTaken(name)
        }
        try {
            val customFolder = AppSettings.downloadFolderUri.value
            if (customFolder.isNotBlank()) {
                val treeUri = Uri.parse(customFolder)
                val hasPerm = runCatching {
                    context.contentResolver.persistedUriPermissions.any {
                        it.uri == treeUri && it.isWritePermission
                    }
                }.getOrDefault(false)
                val treeDir = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
                if (!hasPerm || treeDir == null || !treeDir.exists() || !treeDir.canWrite()) {
                    error("Selected download folder is unavailable or permission was revoked. Please select a valid folder in Settings.")
                }
                val stagingDir = File(context.cacheDir, "download_staging").apply { mkdirs() }
                // Unique per download. Two workers starting at the same instant
                // must not write into one `.part` file just because they chose the
                // same final name.
                val part = File.createTempFile(".bitvinyl-", ".part", stagingDir)
                return Pending(
                    context = context,
                    uri = treeUri,
                    name = name,
                    part = part,
                    target = null,
                    safTreeDir = treeDir,
                    mimeType = mimeType,
                    reservationKey = key,
                )
            }

            if (!AppSettings.exportDownloads.value) {
                val target = privateFile(context, name)
                val folder = target.parentFile ?: error("No download folder")
                if (!folder.exists() && !folder.mkdirs()) error("Could not create ${folder.path}")
                val part = File.createTempFile(".bitvinyl-", ".part", folder)
                return Pending(
                    context = context,
                    uri = Uri.fromFile(target),
                    name = name,
                    part = part,
                    target = target,
                    reservationKey = key,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                // A MIME type the audio collection doesn't recognise is not a null
                // return but an IllegalArgumentException thrown from inside the
                // resolver, several frames away from anything that names the
                // download it belongs to. Every type written here came from
                // [storable] or from the stream resolver, so landing in this branch
                // means one of those two is wrong about this device — worth saying
                // in those words the first time it happens again.
                val uri = runCatching {
                    context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                }.getOrElse { cause ->
                    Log.w(TAG, "the media store refused $mimeType for $name: ${cause.message}")
                    error("Android won't store ${name.substringAfterLast('.', mimeType)} files in Music")
                } ?: error("Could not create $name in Music")
                // The store is the authority on the name it finally used. It
                // silently suffixes a row rather than failing when the name is
                // already held under its own comparison, so a reservation that
                // doesn't carry the requested name is a collision the lookup above
                // missed. Drop the empty row and let the caller ask for a more
                // specific name; publishing that suffix would hide the recording
                // behind a number instead of its own release or id.
                val actual = mediaStoreDisplayName(context, uri)
                if (mediaStoreAssignedDifferentName(actual, name)) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                    throw DestinationTaken(name)
                }
                return Pending(context, uri, name, part = null, target = null, reservationKey = key)
            }

            val target = legacyFile(name)
            val folder = target.parentFile ?: error("No Music folder on this device")
            if (!folder.exists() && !folder.mkdirs()) error("Could not create ${folder.path}")
            val part = File.createTempFile(".bitvinyl-", ".part", folder)
            return Pending(context, Uri.fromFile(target), name, part = part, target = target, reservationKey = key)
        } catch (failure: Throwable) {
            releaseReservation(key)
            throw failure
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyDir() =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER)

    @Suppress("DEPRECATION")
    private fun legacyBitChordDir() =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), LEGACY_FOLDER)

    private fun legacyFile(name: String) = File(legacyDir(), name)

    private fun privateFile(context: Context, name: String) =
        File(File(context.filesDir, "downloads"), name)

    fun isFolderAccessible(context: Context, treeUriString: String): Boolean {
        if (treeUriString.isBlank()) return true
        return runCatching {
            val uri = Uri.parse(treeUriString)
            val hasPerm = context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isWritePermission
            }
            val dir = DocumentFile.fromTreeUri(context, uri)
            hasPerm && dir != null && dir.exists() && dir.canWrite()
        }.getOrDefault(false)
    }

    fun folderLabel(context: Context, treeUriString: String): String {
        if (treeUriString.isBlank()) {
            return if (AppSettings.exportDownloads.value) {
                "${Environment.DIRECTORY_MUSIC}/$FOLDER"
            } else {
                "Private storage"
            }
        }
        val niceLabel = LocalMediaRepository.selectedFolderLabel(treeUriString)
        if (!niceLabel.isNullOrBlank()) return niceLabel

        val docName = runCatching {
            DocumentFile.fromTreeUri(context, Uri.parse(treeUriString))?.name
        }.getOrNull()
        if (!docName.isNullOrBlank()) return docName

        return treeUriString
    }

    fun resolveFilePath(treeUri: Uri, name: String): String? = runCatching {
        val selected = LocalMediaRepository.selectedFolder(treeUri.toString())
        if (selected != null) {
            File(selected.absolutePath, name).absolutePath
        } else {
            null
        }
    }.getOrNull()

    /**
     * Fast targeted document lookup without scanning the entire directory.
     * Works with ExternalStorageProvider and standard document providers.
     */
    fun findDocumentFast(context: Context, treeUri: Uri, name: String): Uri? = runCatching {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri) ?: return null
        val childDocId = if (treeDocId.endsWith('/') || treeDocId.endsWith(':')) "$treeDocId$name" else "$treeDocId/$name"
        val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
        context.contentResolver.query(
            childUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val displayName = if (nameCol >= 0 && !cursor.isNull(nameCol)) cursor.getString(nameCol) else null
            if (displayName == null || sameFileName(displayName, name)) childUri else null
        }
    }.getOrNull()
}

internal fun mediaStoreAssignedDifferentName(actualDisplayName: String?, requestedName: String): Boolean =
    actualDisplayName != null && !DownloadStore.sameFileName(actualDisplayName, requestedName)

internal fun normalizeRelativePath(value: String?): String =
    Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFC)
        .replace('\\', '/')
        .trim('/')
        .lowercase(Locale.ROOT)

internal fun selectMatchingMediaStoreRowId(
    rows: Sequence<DownloadStore.MediaStoreRow>,
    requestedName: String,
    currentRelativePath: String = "Music/${DownloadStore.FOLDER}",
    legacyRelativePath: String = "Music/${DownloadStore.LEGACY_FOLDER}",
): Long? {
    val currentKey = normalizeRelativePath(currentRelativePath)
    val legacyKey = normalizeRelativePath(legacyRelativePath)
    var currentFolded: Long? = null
    var legacyExact: Long? = null
    var legacyFolded: Long? = null

    for (row in rows) {
        val rel = normalizeRelativePath(row.relativePath)
        val inCurrent = rel == currentKey
        val inLegacy = rel == legacyKey
        if (!inCurrent && !inLegacy) continue
        val displayName = row.displayName ?: continue
        val exact = displayName == requestedName
        if (!exact && !DownloadStore.sameFileName(displayName, requestedName)) continue
        if (inCurrent) {
            if (exact) return row.id
            if (currentFolded == null) currentFolded = row.id
        } else if (inLegacy) {
            if (exact && legacyExact == null) legacyExact = row.id
            if (legacyFolded == null) legacyFolded = row.id
        }
    }
    return currentFolded ?: legacyExact ?: legacyFolded
}

/**
 * A comparison key for titles, artists and albums.
 *
 * Case, compatibility form and runs of whitespace are not identity; nothing
 * else is removed. In particular punctuation and the words that separate a
 * live take from a studio one are kept, because they are exactly what this is
 * used to tell apart.
 */
internal fun normalizeIdentityText(value: String?): String =
    Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFC)
        .lowercase(Locale.ROOT)
        .replace(Regex("""\s+"""), " ")
        .trim()

/**
 * Whether two artist credits name the same act.
 *
 * A full byline wins. Falling back to the first credit lets "Simon" match
 * "Simon & Garfunkel" and "A feat. B" match "A", which is how the same artist
 * is spelled across rows; two genuinely different names still disagree.
 */
internal fun artistsCompatible(left: String, right: String): Boolean {
    if (left == right) return true
    if (left.isEmpty() || right.isEmpty()) return false
    return primaryArtistKey(left) == primaryArtistKey(right)
}

private fun primaryArtistKey(value: String): String =
    value.split(Regex("""\s*(?:,|&|feat\.?|ft\.?|with)\s*"""), limit = 2)
        .firstOrNull()
        .orEmpty()
        .trim()
