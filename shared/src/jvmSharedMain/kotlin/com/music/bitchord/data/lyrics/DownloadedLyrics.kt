package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.logging.Logger
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The lyrics and translations saved alongside a downloaded track.
 *
 * This is the app-private half of a download. The file itself may still carry
 * its lyrics in a tag (see `LyricsTag` and the taggers), but a translation has
 * nowhere to live in any of the containers, and a container that carries no
 * lyrics field has nowhere to keep the words either. So the lookup made at
 * download time is kept here, keyed by the track's own [videoId], and the
 * player reads it before it goes back to the network. Keying on the track
 * rather than the file's path is what lets the same record follow an exported
 * or moved file while the download still names it.
 *
 * Deliberately not the general translation cache: that one is a bounded,
 * evictable 32 MB directory shared by every track ever played. This one is a
 * record of a download the user asked to keep, so it is neither evicted nor
 * shared with tracks that were never downloaded.
 *
 * Entries are small gzip-compressed JSON documents. A track with a long lyric
 * sheet and one translation is a few kilobytes; the store's size follows the
 * number of downloaded tracks, which is already bounded by the user's own
 * library.
 */
object DownloadedLyrics {

    private const val VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val logger = Logger.getLogger(DownloadedLyrics::class.java.name)
    private val diskMutex = Mutex()

    /**
     * Root for the store. Android points this at no-backup app storage so the
     * OS does not reclaim a downloaded track's lyrics with the rest of the
     * cache; the desktop tests point it at a temporary directory.
     */
    @Volatile
    var dir: File? = null

    @Serializable
    data class StoredSyllable(
        val startMs: Long,
        val endMs: Long,
        val startChar: Int,
        val endChar: Int,
    )

    @Serializable
    data class StoredWord(
        val startMs: Long,
        val endMs: Long,
        val text: String,
        val syllables: List<StoredSyllable> = emptyList(),
    )

    /**
     * One lyric line in a form that survives JSON.
     *
     * [LyricLine] carries computed properties and a [timingSource] reference
     * back to the original vocal, neither of which belongs in a file. The
     * shape here is the part worth keeping; [toLines] rebuilds the rest.
     */
    @Serializable
    data class StoredLine(
        val timeMs: Long,
        val text: String,
        val words: List<StoredWord> = emptyList(),
        val sungUntilMs: Long? = null,
        val background: StoredLine? = null,
        val alignment: String = "Start",
    )

    @Serializable
    data class StoredTranslation(
        val sourceLanguage: String,
        val targetLanguage: String,
        val lines: List<StoredLine>,
    )

    @Serializable
    data class Entry(
        val version: Int = VERSION,
        val videoId: String,
        val source: String? = null,
        /** Plain LRC, as written into a taggable container. */
        val plainLrc: String? = null,
        /** Enhanced A2 LRC, when the source had word timings. */
        val enhancedLrc: String? = null,
        val lines: List<StoredLine> = emptyList(),
        val translations: Map<String, StoredTranslation> = emptyMap(),
    )

    /**
     * The lines saved for [videoId], or null when this track was not
     * downloaded with lyrics.
     */
    suspend fun lyrics(videoId: String): List<LyricLine>? =
        read(videoId)?.lines?.takeIf { it.isNotEmpty() }?.let(::toLines)

    /** The entry itself, for callers that need the source name or the LRC. */
    suspend fun read(videoId: String): Entry? = withContext(Dispatchers.IO) {
        diskMutex.withLock { readUnlocked(videoId) }
    }

    /**
     * Save (or replace) the lyrics found for a downloaded track.
     *
     * A changed lyric sheet invalidates the translations stored against the
     * old one: they were built from different words, and reusing them would
     * put a translation of one line under another.
     */
    suspend fun saveLyrics(
        videoId: String,
        source: String?,
        plainLrc: String?,
        enhancedLrc: String?,
        lines: List<LyricLine>,
    ) = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            runCatching {
                val stored = toStored(lines)
                val existing = readUnlocked(videoId)
                val translations = if (existing != null && existing.lines == stored) {
                    existing.translations
                } else {
                    emptyMap()
                }
                writeUnlocked(
                    Entry(
                        videoId = videoId,
                        source = source,
                        plainLrc = plainLrc,
                        enhancedLrc = enhancedLrc,
                        lines = stored,
                        translations = translations,
                    ),
                )
            }.onFailure {
                logger.warning("Could not save downloaded lyrics for $videoId: ${it.message}")
            }
            Unit
        }
    }

    /**
     * A stored translation for [videoId], but only when [lines] is the same
     * sheet it was made from.
     *
     * The guard is what keeps a translation from being drawn under lyrics it
     * did not translate — a re-download from a different provider, or a
     * network answer that has since replaced the saved one.
     */
    suspend fun translation(
        videoId: String,
        targetLanguage: String,
        lines: List<LyricLine>,
    ): StoredTranslation? = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            val entry = readUnlocked(videoId) ?: return@withLock null
            if (entry.lines != toStored(lines)) return@withLock null
            entry.translations[targetLanguage.trim()]
        }
    }

    /**
     * Keep [translated] for [videoId] under [targetLanguage].
     *
     * No-op unless the store already holds this track and its lyrics still
     * match [source]. That is the rule that makes this the download store and
     * not a second unbounded translation cache: translating a track that was
     * never downloaded leaves no file behind.
     */
    suspend fun saveTranslation(
        videoId: String,
        targetLanguage: String,
        sourceLanguage: String,
        translated: List<LyricLine>,
        source: List<LyricLine>,
    ) = withContext(Dispatchers.IO) {
        val target = targetLanguage.trim()
        if (target.isEmpty() || translated.isEmpty()) return@withContext
        diskMutex.withLock {
            runCatching {
                val entry = readUnlocked(videoId) ?: return@withLock
                if (entry.lines != toStored(source)) return@withLock
                val stored = StoredTranslation(
                    sourceLanguage = sourceLanguage,
                    targetLanguage = target,
                    lines = toStored(translated),
                )
                if (entry.translations[target] == stored) return@withLock
                writeUnlocked(entry.copy(translations = entry.translations + (target to stored)))
            }.onFailure {
                logger.warning("Could not save a lyric translation for $videoId: ${it.message}")
            }
            Unit
        }
    }

    /** Drop everything saved for [videoId], as deleting its download does. */
    suspend fun delete(videoId: String) = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            val file = fileFor(videoId) ?: return@withLock
            if (file.exists() && !file.delete()) {
                logger.warning("Could not delete downloaded lyrics for $videoId")
            }
        }
    }

    // ---- Conversion ---------------------------------------------------------

    fun toStored(lines: List<LyricLine>): List<StoredLine> = lines.map(::toStored)

    private fun toStored(line: LyricLine): StoredLine = StoredLine(
        timeMs = line.timeMs,
        text = line.text,
        words = line.words.map { word ->
            StoredWord(
                startMs = word.startMs,
                endMs = word.endMs,
                text = word.text,
                syllables = word.syllables.map { syllable ->
                    StoredSyllable(
                        startMs = syllable.startMs,
                        endMs = syllable.endMs,
                        startChar = syllable.startChar,
                        endChar = syllable.endChar,
                    )
                },
            )
        },
        sungUntilMs = line.sungUntilMs,
        background = line.background?.let(::toStored),
        alignment = line.alignment.name,
    )

    fun toLines(stored: List<StoredLine>): List<LyricLine> = stored.map(::toLine)

    private fun toLine(stored: StoredLine): LyricLine = LyricLine(
        timeMs = stored.timeMs,
        text = stored.text,
        words = stored.words.map { word ->
            LyricWord(
                startMs = word.startMs,
                endMs = word.endMs,
                text = word.text,
                syllables = word.syllables.map { syllable ->
                    LyricSyllable(
                        startMs = syllable.startMs,
                        endMs = syllable.endMs,
                        startChar = syllable.startChar,
                        endChar = syllable.endChar,
                    )
                },
            )
        },
        sungUntilMs = stored.sungUntilMs,
        background = stored.background?.let(::toLine),
        alignment = runCatching { LyricAlignment.valueOf(stored.alignment) }
            .getOrDefault(LyricAlignment.Start),
    )

    // ---- Files --------------------------------------------------------------

    private fun fileFor(videoId: String): File? {
        val directory = dir ?: return null
        val name = MessageDigest.getInstance("SHA-256")
            .digest(videoId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$name.json.gz")
    }

    private fun readUnlocked(videoId: String): Entry? {
        val file = fileFor(videoId) ?: return null
        if (!file.isFile) return null
        return try {
            GZIPInputStream(FileInputStream(file)).bufferedReader().use {
                json.decodeFromString<Entry>(it.readText())
            }.takeIf { it.version == VERSION && it.videoId == videoId }
        } catch (e: Exception) {
            logger.warning("Could not read downloaded lyrics for $videoId: ${e.message}")
            null
        }
    }

    private fun writeUnlocked(entry: Entry) {
        val file = fileFor(entry.videoId) ?: return
        val directory = file.parentFile ?: error("Downloaded lyrics file has no parent")
        if (!directory.exists() && !directory.mkdirs()) {
            error("Could not create downloaded lyrics directory")
        }
        val temporary = File(directory, "${file.nameWithoutExtension}.tmp")
        try {
            GZIPOutputStream(FileOutputStream(temporary)).bufferedWriter().use {
                it.write(json.encodeToString(entry))
            }
            if (!temporary.renameTo(file)) {
                temporary.copyTo(file, overwrite = true)
                if (!temporary.delete()) {
                    logger.warning("Could not remove temporary downloaded lyrics file")
                }
            }
        } catch (e: Exception) {
            temporary.delete()
            throw e
        }
    }
}
