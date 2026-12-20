package com.music.bitchord.data.sync

import android.content.Context
import com.music.bitchord.data.model.Song
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Persistent title/artist -> YouTube Music match cache shared by the
 * ListenBrainz playlist page and the external library sync.
 *
 * Resolved matches are kept much longer than misses: a search that genuinely
 * found nothing should be retried after a day, while a resolved video id is
 * still valid months later. The cache is a small append-only JSONL file, so a
 * 1,000-track playlist does not rewrite the whole cache for every match.
 */
object ExternalMatchCache {

    private const val FILE_NAME = "external_match_cache.jsonl"
    private const val HIT_TTL_MS = 90L * 24 * 60 * 60 * 1000
    private const val MISS_TTL_MS = 24L * 60 * 60 * 1000
    private const val COMPACT_EVERY = 500

    data class Entry(val song: Song?, val at: Long)

    private val entries = HashMap<String, Entry>()
    private val lock = Any()
    private lateinit var file: File
    private var initialized = false
    private var writes = 0

    fun init(context: Context) {
        synchronized(lock) {
            file = File(context.filesDir, FILE_NAME)
            initialized = true
            entries.clear()
            if (file.exists()) {
                runCatching {
                    file.forEachLine { line ->
                        parseLine(line)?.let { (key, entry) -> entries[key] = entry }
                    }
                }
            }
        }
    }

    /** Normalized cache key; album and duration distinguish different takes. */
    fun key(title: String, artist: String, album: String?, durationMs: Long?): String =
        listOf(
            title.trim().lowercase(Locale.ROOT),
            artist.trim().lowercase(Locale.ROOT),
            album.orEmpty().trim().lowercase(Locale.ROOT),
            (durationMs ?: 0L).toString(),
        ).joinToString("\u0000")

    fun key(song: Song): String = key(
        title = song.title,
        artist = song.artist,
        album = song.albumName,
        durationMs = durationOf(song.durationText),
    )

    fun get(key: String, now: Long = System.currentTimeMillis()): Entry? =
        synchronized(lock) {
            val entry = entries[key] ?: return null
            val ttl = if (entry.song == null) MISS_TTL_MS else HIT_TTL_MS
            if (now - entry.at > ttl) {
                entries.remove(key)
                null
            } else {
                entry
            }
        }

    fun put(key: String, song: Song?, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            entries[key] = Entry(song, now)
            if (initialized && runCatching { file.appendText(encodeLine(key, Entry(song, now))) }.isSuccess) {
                writes++
                if (writes % COMPACT_EVERY == 0) compactLocked()
            }
        }
    }

    private fun compactLocked() {
        if (!initialized) return
        runCatching {
            val temp = File(file.absolutePath + ".tmp")
            temp.writeText(entries.entries.joinToString("\n") { (key, entry) -> encodeLine(key, entry) } + "\n")
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
            writes = 0
        }
    }

    private fun parseLine(line: String): Pair<String, Entry>? {
        if (line.isBlank()) return null
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return null
        val key = obj.optString("key").takeIf { it.isNotEmpty() } ?: return null
        val at = obj.optLong("at", 0L)
        val song = if (obj.optBoolean("miss", false)) null else obj.optJSONObject("song")?.let(::songFromJson)
        return key to Entry(song, at)
    }

    private fun encodeLine(key: String, entry: Entry): String = JSONObject().apply {
        put("key", key)
        put("at", entry.at)
        if (entry.song == null) {
            put("miss", true)
        } else {
            put("song", songToJson(entry.song))
        }
    }.toString()

    private fun songToJson(song: Song): JSONObject = JSONObject().apply {
        put("videoId", song.videoId)
        put("title", song.title)
        put("artist", song.artist)
        put("thumbnailUrl", song.thumbnailUrl ?: JSONObject.NULL)
        put("durationText", song.durationText ?: JSONObject.NULL)
        put("artistId", song.artistId ?: JSONObject.NULL)
        put("albumId", song.albumId ?: JSONObject.NULL)
        put("albumName", song.albumName ?: JSONObject.NULL)
        put("isVideo", song.isVideo)
        put("isVideoOrigin", song.isVideoOrigin)
        put("isPodcast", song.isPodcast)
    }

    private fun songFromJson(obj: JSONObject): Song? {
        val videoId = obj.optString("videoId").takeIf { it.isNotEmpty() } ?: return null
        val title = obj.optString("title").takeIf { it.isNotEmpty() } ?: return null
        val artist = obj.optString("artist").takeIf { it.isNotEmpty() } ?: return null
        return Song(
            videoId = videoId,
            title = title,
            artist = artist,
            thumbnailUrl = obj.stringOrNull("thumbnailUrl"),
            durationText = obj.stringOrNull("durationText"),
            artistId = obj.stringOrNull("artistId"),
            albumId = obj.stringOrNull("albumId"),
            albumName = obj.stringOrNull("albumName"),
            isVideo = obj.optBoolean("isVideo", false),
            isVideoOrigin = obj.optBoolean("isVideoOrigin", false),
            isPodcast = obj.optBoolean("isPodcast", false),
        )
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun durationOf(text: String?): Long? {
        val parts = text?.trim()?.split(':') ?: return null
        if (parts.size !in 2..3) return null
        var total = 0L
        for (part in parts) {
            val value = part.toLongOrNull() ?: return null
            total = total * 60 + value
        }
        return total * 1000L
    }
}
