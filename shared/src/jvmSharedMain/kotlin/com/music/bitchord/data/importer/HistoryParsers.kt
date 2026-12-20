package com.music.bitchord.data.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Reads listening-history exports into [ImportedPlay]s.
 *
 * Supported:
 *  - Spotify extended streaming history (`ts`, `ms_played`, `master_metadata_*`)
 *  - Spotify account-data history (`endTime`, `trackName`, `msPlayed`)
 *  - Last.fm exporter JSON (`artist.name`, `name`, `uts`, `duration`)
 *  - generic CSV / JSON / JSONL with timestamp, artist and title columns
 *
 * Never throws: a file that cannot be understood yields an empty list.
 */
object HistoryParsers {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(name: String, content: String, minSpotifyMs: Long = 30_000L): List<ImportedPlay> =
        runCatching {
            val text = content.trim().removePrefix("\uFEFF")
            if (text.isEmpty()) return emptyList()
            if (text.startsWith("[") || text.startsWith("{")) parseJson(text, minSpotifyMs)
            else parseCsv(text, minSpotifyMs)
        }.getOrDefault(emptyList())

    private fun parseJson(text: String, minSpotifyMs: Long): List<ImportedPlay> {
        val root = json.parseToJsonElement(text)
        return when (root) {
            is JsonArray -> parseArray(root, minSpotifyMs)
            is JsonObject -> {
                val wrapped = listOf("scrobbles", "items", "data", "history", "plays")
                    .firstNotNullOfOrNull { root[it] as? JsonArray }
                parseArray(wrapped ?: JsonArray(listOf(root)), minSpotifyMs)
            }
            else -> emptyList()
        }
    }

    private fun parseArray(array: JsonArray, minSpotifyMs: Long): List<ImportedPlay> {
        val objects = array.mapNotNull { it as? JsonObject }
        if (objects.isEmpty()) return emptyList()
        val first = objects.first()
        return when {
            first.has("master_metadata_track_name") || first.has("ts") && first.has("ms_played") ->
                objects.mapNotNull { spotifyExtended(it, minSpotifyMs) }
            first.has("endTime") && first.has("trackName") ->
                objects.mapNotNull { spotifyOld(it, minSpotifyMs) }
            objects.any { (it["uts"] as? JsonPrimitive)?.contentOrNull != null } ->
                objects.mapNotNull { lastFmExporter(it) }
            else -> objects.mapNotNull { genericJson(it) }
        }
    }

    private fun spotifyExtended(obj: JsonObject, minSpotifyMs: Long): ImportedPlay? {
        val ms = obj.long("ms_played") ?: return null
        if (ms < minSpotifyMs) return null
        val title = obj.string("master_metadata_track_name") ?: return null
        val artist = obj.string("master_metadata_album_artist_name") ?: return null
        val ts = obj.epoch("ts") ?: return null
        return ImportedPlay(
            timestamp = ts,
            title = title,
            artist = artist,
            ms = ms,
            source = ImportSource.SPOTIFY_EXTENDED,
            album = obj.string("master_metadata_album_album_name"),
            trackUri = obj.string("spotify_track_uri"),
        )
    }

    private fun spotifyOld(obj: JsonObject, minSpotifyMs: Long): ImportedPlay? {
        val ms = obj.long("msPlayed") ?: return null
        if (ms < minSpotifyMs) return null
        val title = obj.string("trackName") ?: return null
        val artist = obj.string("artistName") ?: return null
        val ts = obj.epoch("endTime") ?: return null
        return ImportedPlay(
            timestamp = ts,
            title = title,
            artist = artist,
            ms = ms,
            source = ImportSource.SPOTIFY_OLD,
            album = obj.string("album"),
        )
    }

    private fun lastFmExporter(obj: JsonObject): ImportedPlay? {
        val title = obj.string("name") ?: obj.string("track") ?: obj.string("title") ?: return null
        val artist = nestedString(obj, "artist", "name") ?: obj.string("artist") ?: return null
        val uts = obj.long("uts") ?: obj.long("timestamp") ?: return null
        val duration = obj.long("duration")?.takeIf { it > 0 }?.toInt()
        return ImportedPlay(
            timestamp = uts,
            title = title,
            artist = artist,
            ms = duration?.toLong()?.times(1000L) ?: 0L,
            source = ImportSource.LASTFM,
            album = nestedString(obj, "album", "name") ?: obj.string("album"),
            durationSec = duration,
            recordingMbid = obj.string("mbid"),
        )
    }

    private fun genericJson(obj: JsonObject): ImportedPlay? {
        val title = obj.string("trackName") ?: obj.string("title") ?: obj.string("track") ?: obj.string("name")
            ?: return null
        val artist = obj.string("artistName") ?: obj.string("artist") ?: return null
        val ts = obj.epoch("timestamp") ?: obj.epoch("ts") ?: obj.epoch("uts")
            ?: obj.epoch("endTime") ?: obj.epoch("date") ?: return null
        val ms = obj.long("ms") ?: obj.long("msPlayed") ?: obj.long("duration")?.times(1000L) ?: 0L
        return ImportedPlay(
            timestamp = ts,
            title = title,
            artist = artist,
            ms = ms,
            source = ImportSource.GENERIC,
            album = obj.string("album"),
        )
    }

    private fun parseCsv(text: String, minSpotifyMs: Long): List<ImportedPlay> {
        val rows = csvRows(text).filter { it.any { cell -> cell.isNotBlank() } }
        if (rows.isEmpty()) return emptyList()
        val header = rows.first().map(::headerKey)
        val index = { names: List<String> -> names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } } }
        val tsIndex = index(listOf("timestamp", "ts", "uts", "endtime", "date", "time", "addedat", "playedat")) ?: return emptyList()
        val titleIndex = index(listOf("title", "track", "name", "trackname", "song", "songname")) ?: return emptyList()
        val artistIndex = index(listOf("artist", "artistname", "artistnames", "artists")) ?: return emptyList()
        val albumIndex = index(listOf("album", "albumname", "albumtitle"))
        val msIndex = index(listOf("ms", "msplayed", "durationms", "trackdurationms", "lengthms"))
        val durationIndex = index(listOf("duration", "durations", "durationsec", "trackduration", "length"))
        val uriIndex = index(listOf("trackuri", "uri", "spotifytrackuri"))
        // Exportify exports a playlist, not listening history: mark it so the
        // dedupe can drop rows whose track is already in the history.
        val source = if ("trackuri" in header && "addedat" in header) ImportSource.EXPORTIFY else ImportSource.GENERIC
        return rows.drop(1).mapNotNull { row ->
            val ts = epochSeconds(row.getOrNull(tsIndex)) ?: return@mapNotNull null
            val title = row.getOrNull(titleIndex)?.trim().orEmpty()
            val artist = row.getOrNull(artistIndex)?.trim().orEmpty()
            if (title.isEmpty() || artist.isEmpty()) return@mapNotNull null
            val uri = uriIndex?.let { row.getOrNull(it)?.trim() }.orEmpty()
            if (uri.startsWith("spotify:episode:")) return@mapNotNull null
            val ms = msIndex?.let { row.getOrNull(it)?.trim()?.toLongOrNull() }
                ?: durationIndex?.let { row.getOrNull(it)?.trim()?.toLongOrNull()?.times(1000L) }
                ?: 0L
            ImportedPlay(
                timestamp = ts,
                title = title,
                artist = artist,
                ms = ms,
                source = source,
                album = albumIndex?.let { row.getOrNull(it)?.trim()?.takeIf { v -> v.isNotEmpty() } },
            )
        }
    }

    /** RFC-4180 rows, accepting backslash-escaped commas outside quotes. */
    private fun csvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        fun endCell() {
            row.add(cell.toString())
            cell.setLength(0)
        }
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < text.length && text[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == '\\' && !inQuotes && i + 1 < text.length && text[i + 1] == ',' -> {
                    cell.append(',')
                    i++
                }
                c == ',' && !inQuotes -> endCell()
                (c == '\n' || c == '\r') && !inQuotes -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    endCell()
                    if (row.any { it.isNotBlank() }) rows.add(row)
                    row = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            endCell()
            if (row.any { it.isNotBlank() }) rows.add(row)
        }
        return rows
    }

    /** CSV headers lose punctuation so `Track Duration (ms)` matches `trackdurationms`. */
    private fun headerKey(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]"), "")

    /** Epoch seconds from a number, an ISO-8601 instant, or a zone-less local time. */
    private fun epochSeconds(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { return it }
        runCatching { Instant.parse(value).epochSecond }.getOrNull()?.let { return it }
        val local = value.replace(' ', 'T')
        runCatching {
            LocalDateTime.parse(local).atZone(ZoneId.systemDefault()).toEpochSecond()
        }.getOrNull()?.let { return it }
        return runCatching { LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault()).toEpochSecond() }
            .getOrNull()
    }

    private fun JsonObject.epoch(key: String): Long? =
        epochSeconds((this[key] as? JsonPrimitive)?.contentOrNull)

    private fun JsonObject.has(key: String): Boolean = this[key] != null && this[key] !is JsonNull

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    private fun nestedString(obj: JsonObject, outer: String, inner: String): String? =
        (obj[outer] as? JsonObject)?.string(inner)
}
