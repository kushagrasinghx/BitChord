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
    private val ioLock = Any()
    private val cachedRaw = HashMap<String, String>()
    private val knownMissing = HashSet<String>()
    private val existingHashes = HashSet<String>()
    private var indexLoaded = false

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
                    existingHashes.clear()
                    indexLoaded = false
                }
            }
        }

    /**
     * Scans [storageDir] filenames once off the main thread so [hasCustomLyrics]
     * can answer in memory without touching the filesystem on track switches.
     */
    fun warmIndex() {
        val dir = directory ?: return
        val names = runCatching { dir.list() }.getOrNull().orEmpty()
        synchronized(lock) {
            if (directory != dir) return
            existingHashes.clear()
            for (name in names) {
                if (name.endsWith(".lrc")) {
                    existingHashes.add(name.removeSuffix(".lrc"))
                }
            }
            indexLoaded = true
        }
    }

    fun getRaw(videoId: String): String? {
        if (videoId.isBlank()) return null
        val hash = sha256(videoId)
        synchronized(lock) {
            cachedRaw[videoId]?.let { return it }
            if (videoId in knownMissing) return null
            if (indexLoaded && hash !in existingHashes) {
                knownMissing.add(videoId)
                return null
            }
        }
        val file = fileForHash(hash)
        val raw = synchronized(ioLock) {
            if (file != null && file.isFile && file.length() in 1L..CustomLyrics.MAX_BYTES.toLong()) {
                runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
        synchronized(lock) {
            if (raw != null) {
                cachedRaw[videoId] = raw
                knownMissing.remove(videoId)
                if (indexLoaded) existingHashes.add(hash)
            } else {
                knownMissing.add(videoId)
                if (indexLoaded) existingHashes.remove(hash)
            }
        }
        return raw
    }

    fun getParsed(videoId: String): List<LyricLine>? =
        getRaw(videoId)?.let(CustomLyrics::parse)

    fun hasCustomLyrics(videoId: String): Boolean {
        if (videoId.isBlank()) return false
        val hash = sha256(videoId)
        synchronized(lock) {
            if (videoId in cachedRaw) return true
            if (videoId in knownMissing) return false
            if (indexLoaded) return hash in existingHashes
        }
        val file = fileForHash(hash) ?: return false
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

        val hash = sha256(videoId)
        val target = fileForHash(hash)
        if (target != null) {
            val wrote = synchronized(ioLock) {
                runCatching {
                    target.parentFile?.mkdirs()
                    val tmp = File(target.parentFile, "${target.name}.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(target)) {
                        target.writeBytes(bytes)
                        tmp.delete()
                    }
                }.isSuccess
            }
            if (!wrote) return null
        }

        synchronized(lock) {
            cachedRaw[videoId] = normalized
            knownMissing.remove(videoId)
            if (indexLoaded) existingHashes.add(hash)
        }
        return parsed
    }

    fun delete(videoId: String): Boolean {
        if (videoId.isBlank()) return false
        val hash = sha256(videoId)
        val hadInMemory = synchronized(lock) {
            val removed = cachedRaw.remove(videoId) != null
            knownMissing.add(videoId)
            if (indexLoaded) existingHashes.remove(hash)
            removed
        }
        val file = fileForHash(hash)
        val deletedOnDisk = synchronized(ioLock) {
            if (file != null && file.exists()) {
                runCatching { file.delete() }.getOrDefault(false)
            } else {
                false
            }
        }
        return hadInMemory || deletedOnDisk
    }

    fun clearCache() {
        synchronized(lock) {
            cachedRaw.clear()
            knownMissing.clear()
            existingHashes.clear()
            indexLoaded = false
        }
    }

    private fun fileForHash(hash: String): File? {
        val dir = directory ?: return null
        return File(dir, "$hash.lrc")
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
