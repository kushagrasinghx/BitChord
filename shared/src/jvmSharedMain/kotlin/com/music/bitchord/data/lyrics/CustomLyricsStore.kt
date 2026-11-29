package com.music.bitchord.data.lyrics

import java.io.File
import java.security.MessageDigest

/**
 * Permanent per-track storage for user-imported custom lyrics.
 *
 * Raw text is stored verbatim in UTF-8 under [storageDir], keyed by a SHA-256
 * hash of the track's videoId so local/remote IDs with slashes or colons stay
 * safe as filenames.
 */
object CustomLyricsStore {

    private val lock = Any()
    private val cachedRaw = HashMap<String, String>()
    private val knownMissing = HashSet<String>()

    @Volatile
    private var directory: File? = null

    var storageDir: File?
        get() = directory
        set(value) {
            synchronized(lock) {
                if (directory != value) {
                    directory = value
                    cachedRaw.clear()
                    knownMissing.clear()
                }
            }
        }

    fun getRaw(videoId: String): String? {
        if (videoId.isBlank()) return null
        synchronized(lock) {
            cachedRaw[videoId]?.let { return it }
            if (videoId in knownMissing) return null
        }
        val file = fileFor(videoId)
        val raw = if (file != null && file.isFile && file.length() in 1L..CustomLyrics.MAX_BYTES.toLong()) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        synchronized(lock) {
            if (raw != null) {
                cachedRaw[videoId] = raw
                knownMissing.remove(videoId)
            } else {
                knownMissing.add(videoId)
            }
        }
        return raw
    }

    fun getParsed(videoId: String): List<LyricLine>? =
        getRaw(videoId)?.let(CustomLyrics::parse)

    fun hasCustomLyrics(videoId: String): Boolean {
        if (videoId.isBlank()) return false
        synchronized(lock) {
            if (videoId in cachedRaw) return true
            if (videoId in knownMissing) return false
        }
        val file = fileFor(videoId) ?: return false
        val exists = file.isFile && file.length() in 1L..CustomLyrics.MAX_BYTES.toLong()
        if (!exists) {
            synchronized(lock) { knownMissing.add(videoId) }
        }
        return exists
    }

    /**
     * Validates, parses, and persists [rawText] for [videoId].
     * Returns the parsed lines on success, or null if the text is empty,
     * exceeds [CustomLyrics.MAX_BYTES], or contains no usable lyric lines.
     */
    fun save(videoId: String, rawText: String): List<LyricLine>? {
        if (videoId.isBlank()) return null
        val normalized = rawText.removePrefix("\uFEFF")
        val bytes = normalized.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > CustomLyrics.MAX_BYTES) return null
        val parsed = CustomLyrics.parse(normalized) ?: return null

        val target = fileFor(videoId)
        if (target != null) {
            val wrote = runCatching {
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, "${target.name}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
            }.isSuccess
            if (!wrote) return null
        }

        synchronized(lock) {
            cachedRaw[videoId] = normalized
            knownMissing.remove(videoId)
        }
        return parsed
    }

    fun delete(videoId: String): Boolean {
        if (videoId.isBlank()) return false
        val hadInMemory = synchronized(lock) {
            val removed = cachedRaw.remove(videoId) != null
            knownMissing.add(videoId)
            removed
        }
        val file = fileFor(videoId)
        val deletedOnDisk = if (file != null && file.exists()) {
            runCatching { file.delete() }.getOrDefault(false)
        } else {
            false
        }
        return hadInMemory || deletedOnDisk
    }

    fun clearCache() {
        synchronized(lock) {
            cachedRaw.clear()
            knownMissing.clear()
        }
    }

    private fun fileFor(videoId: String): File? {
        val dir = directory ?: return null
        return File(dir, "${sha256(videoId)}.lrc")
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                append(HEX[value ushr 4])
                append(HEX[value and 0x0F])
            }
        }
    }

    private const val HEX = "0123456789abcdef"
}
