package com.music.bitchord.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.remote.EmbeddedArt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Extracts and caches embedded album artwork for local audio files (especially
 * `.m4a` / `.mp4` Dolby Atmos files on Android TV internal or USB storage).
 *
 * Uses Android's [MediaMetadataRetriever] first and falls back to a direct
 * MP4/M4A `moov -> udta -> meta -> ilst -> covr` seek walk (which skips past
 * multi-megabyte `mdat` boxes without byte-cap failures) and [EmbeddedArt]
 * for ID3/FLAC/Ogg. Cached files live under `cacheDir/embedded_art` as `file://`
 * URIs so Coil renders them across Now Playing, lists, canvas glow and backdrops.
 */
object TvLocalArtwork {
    private const val EMBEDDED_ART_DIR = "embedded_art"
    private const val MAX_PICTURE_BYTES = 8 * 1024 * 1024
    private const val CACHE_MISS = ""

    private val resolvedCache = ConcurrentHashMap<String, String>()

    fun isLocalSong(song: Song): Boolean =
        song.localPath != null ||
            song.localUri != null ||
            song.videoId.startsWith("file://") ||
            song.videoId.startsWith("content://")

    /** Synchronous cache lookup for UI state initializers. */
    fun peekCached(song: Song): String? {
        val key = songKey(song)
        return resolvedCache[key]?.takeIf { it.isNotEmpty() }
    }

    /**
     * Ensures a usable artwork URI for a local [song]: keeps valid `http(s)://`,
     * existing `file://`, or readable `content://.../albumart` URIs; otherwise
     * extracts embedded artwork from `localPath` / `localUri` and caches it.
     */
    fun resolveLocalArtworkSync(context: Context, song: Song): String? {
        if (!isLocalSong(song)) return song.thumbnailUrl
        val key = songKey(song)
        resolvedCache[key]?.let { cached ->
            if (cached == CACHE_MISS) return null
            val cachedPath = Uri.parse(cached).path
            if (cachedPath != null && File(cachedPath).let { it.isFile && it.length() > 0 }) {
                return cached
            }
            resolvedCache.remove(key)
        }

        val current = song.thumbnailUrl
        if (!current.isNullOrBlank()) {
            when {
                current.startsWith("http://") || current.startsWith("https://") -> {
                    resolvedCache[key] = current
                    return current
                }
                current.startsWith("file://") -> {
                    val path = Uri.parse(current).path
                    if (path != null && File(path).let { it.isFile && it.length() > 0 }) {
                        resolvedCache[key] = current
                        return current
                    }
                }
                current.startsWith("content://") -> {
                    if (isContentStreamReadable(context, current)) {
                        resolvedCache[key] = current
                        return current
                    }
                }
            }
        }

        val extracted = extractAndCache(
            context = context,
            localPath = song.localPath,
            localUri = song.localUri ?: song.videoId.takeIf { it.startsWith("file://") || it.startsWith("content://") },
            key = key,
        )
        resolvedCache[key] = extracted ?: CACHE_MISS
        return extracted
    }

    fun extractAndCache(
        context: Context,
        localPath: String?,
        localUri: String?,
        key: String,
    ): String? {
        val artDir = File(context.cacheDir, EMBEDDED_ART_DIR)
        val cacheFile = File(artDir, "${sha1Hex(key)}.img")
        if (cacheFile.isFile && cacheFile.length() > 0L) {
            return Uri.fromFile(cacheFile).toString()
        }

        val bytes = extractBytes(context, localPath, localUri) ?: return null
        return runCatching {
            artDir.mkdirs()
            cacheFile.writeBytes(bytes)
            Uri.fromFile(cacheFile).toString()
        }.getOrNull()
    }

    internal fun extractBytes(context: Context, localPath: String?, localUri: String?): ByteArray? {
        val file = localPath?.let(::File)?.takeIf { it.isFile && it.canRead() }
            ?: localUri?.takeIf { it.startsWith("file://") }?.let { Uri.parse(it).path?.let(::File) }
                ?.takeIf { it.isFile && it.canRead() }

        // 1. Android MediaMetadataRetriever handles common MP3 / M4A / FLAC containers quickly.
        val mmrBytes = extractWithRetriever(context, file, localUri)
        if (mmrBytes != null && mmrBytes.isNotEmpty()) return mmrBytes

        // 2. Direct seek-based MP4 covr + EmbeddedArt fallback for large / E-AC-3 JOC .m4a files.
        if (file != null) {
            extractFromSeekableFile(file)?.let { return it }
        }

        // 3. Content URI file-descriptor fallback for scoped storage files.
        if (!localUri.isNullOrBlank() && localUri.startsWith("content://")) {
            runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(localUri), "r")?.use { afd ->
                    val len = afd.length
                    if (len > 12L) {
                        val rafReader = object : EmbeddedArt.Reader {
                            override val size: Long = len
                            override fun read(offset: Long, length: Int): ByteArray {
                                if (offset < 0 || length <= 0 || offset >= len) return ByteArray(0)
                                val toRead = minOf(length.toLong(), len - offset).toInt()
                                val out = ByteArray(toRead)
                                java.io.FileInputStream(afd.fileDescriptor).channel.let { ch ->
                                    val buf = java.nio.ByteBuffer.wrap(out)
                                    ch.position(afd.startOffset + offset)
                                    while (buf.hasRemaining()) {
                                        if (ch.read(buf) <= 0) break
                                    }
                                    return out.copyOf(buf.position())
                                }
                            }
                        }
                        extractMp4CoverWithReader(rafReader)?.let { return it }
                        EmbeddedArt.extract(rafReader)?.bytes?.takeIf { it.isNotEmpty() }?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun extractWithRetriever(context: Context, file: File?, localUri: String?): ByteArray? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            when {
                file != null -> retriever.setDataSource(file.absolutePath)
                !localUri.isNullOrBlank() -> retriever.setDataSource(context, Uri.parse(localUri))
                else -> return null
            }
            retriever.embeddedPicture?.takeIf { it.isNotEmpty() && it.size <= MAX_PICTURE_BYTES }
        } finally {
            retriever.release()
        }
    }.getOrNull()

    internal fun extractFromSeekableFile(file: File): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            if (len < 12L) return@use null
            val reader = object : EmbeddedArt.Reader {
                override val size: Long = len
                override fun read(offset: Long, length: Int): ByteArray {
                    if (offset < 0 || length <= 0 || offset >= len) return ByteArray(0)
                    val toRead = minOf(length.toLong(), len - offset).toInt()
                    val buf = ByteArray(toRead)
                    raf.seek(offset)
                    var total = 0
                    while (total < toRead) {
                        val n = raf.read(buf, total, toRead - total)
                        if (n <= 0) break
                        total += n
                    }
                    return if (total == toRead) buf else buf.copyOf(total)
                }
            }
            extractMp4CoverWithReader(reader) ?: EmbeddedArt.extract(reader)?.bytes?.takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    /**
     * Walks top-level MP4/M4A boxes by seeking across atom headers (including
     * multi-megabyte `mdat` boxes) to read `moov/udta/meta/ilst/covr/data`.
     */
    internal fun extractMp4CoverWithReader(reader: EmbeddedArt.Reader): ByteArray? {
        if (reader.size < 12L) return null
        val magic = reader.read(0L, 12)
        if (magic.size < 8 ||
            magic[4] != 'f'.code.toByte() ||
            magic[5] != 't'.code.toByte() ||
            magic[6] != 'y'.code.toByte() ||
            magic[7] != 'p'.code.toByte()
        ) {
            return null
        }

        val moov = findMp4Box(reader, 0L, reader.size, "moov") ?: return null
        val udta = findMp4Box(reader, moov.first, moov.second, "udta") ?: return null
        val meta = findMp4Box(reader, udta.first, udta.second, "meta") ?: return null
        // `meta` is a FullBox (4-byte version+flags before children), though some muxers omit it.
        val ilst = findMp4Box(reader, meta.first + 4L, meta.second, "ilst")
            ?: findMp4Box(reader, meta.first, meta.second, "ilst")
            ?: return null
        val covr = findMp4Box(reader, ilst.first, ilst.second, "covr") ?: return null
        val data = findMp4Box(reader, covr.first, covr.second, "data") ?: return null

        val headerLen = 8L
        val payloadLen = data.second - data.first - headerLen
        if (payloadLen <= 0L || payloadLen > MAX_PICTURE_BYTES) return null
        val payload = reader.read(data.first + headerLen, payloadLen.toInt())
        return payload.takeIf { it.size == payloadLen.toInt() }
    }

    private fun findMp4Box(
        reader: EmbeddedArt.Reader,
        from: Long,
        until: Long,
        targetType: String,
    ): Pair<Long, Long>? {
        var at = from
        var steps = 0
        while (at + 8L <= until && steps++ < 4096) {
            val head = reader.read(at, 8)
            if (head.size < 8) return null
            val size32 = ((head[0].toLong() and 0xFF) shl 24) or
                ((head[1].toLong() and 0xFF) shl 16) or
                ((head[2].toLong() and 0xFF) shl 8) or
                (head[3].toLong() and 0xFF)
            val type = head.decodeToString(4, 8)
            var headerLen = 8L
            var size = size32
            if (size == 1L) {
                val ext = reader.read(at + 8L, 8)
                if (ext.size < 8) return null
                size = 0L
                for (i in 0 until 8) size = (size shl 8) or (ext[i].toLong() and 0xFF)
                headerLen = 16L
            } else if (size == 0L) {
                size = until - at
            }
            if (size < headerLen) return null
            val end = (at + size).coerceAtMost(until)
            if (type == targetType) return (at + headerLen) to end
            if (end <= at) return null
            at = end
        }
        return null
    }

    private fun isContentStreamReadable(context: Context, uriString: String): Boolean = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uriString))?.use { stream ->
            val buf = ByteArray(16)
            stream.read(buf) > 0
        } ?: false
    }.getOrDefault(false)

    private fun songKey(song: Song): String =
        song.localPath ?: song.localUri ?: song.videoId

    private fun sha1Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Returns the best display artwork URI for [song]. Online songs return
 * [Song.thumbnailUrl] immediately; local songs lazily resolve and cache embedded
 * container artwork (even when MediaStore omitted album art).
 */
@Composable
fun rememberTvSongArtwork(song: Song?): String? {
    if (song == null) return null
    if (!TvLocalArtwork.isLocalSong(song)) return song.thumbnailUrl

    val context = LocalContext.current
    var resolved by remember(song.videoId, song.localUri, song.localPath, song.thumbnailUrl) {
        mutableStateOf(TvLocalArtwork.peekCached(song) ?: song.thumbnailUrl)
    }
    LaunchedEffect(song.videoId, song.localUri, song.localPath, song.thumbnailUrl) {
        val updated = withContext(Dispatchers.IO) {
            TvLocalArtwork.resolveLocalArtworkSync(context, song)
        }
        if (updated != resolved) {
            resolved = updated
        }
    }
    return resolved
}
