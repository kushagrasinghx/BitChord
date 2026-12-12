package com.music.bitchord.data.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** One track as a playlist file names it, before it is matched to anything. */
data class ImportedTrack(
    val title: String,
    val artist: String = "",
    val album: String? = null,
    /** Set when the file says exactly which YouTube video it means. */
    val videoId: String? = null,
    val durationMs: Int = 0,
)

data class ImportedPlaylist(
    /** The name written inside the file, or else the file's own. */
    val name: String,
    val tracks: List<ImportedTrack>,
)

class PlaylistFileException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { UNSUPPORTED, EMPTY, TOO_LARGE }
}

/**
 * Reads a playlist out of a file: CSV/TSV (this app's own shape, Exportify,
 * TuneMyMusic, Soundiiz, YouTube Takeout and the like), plain text, M3U/M3U8,
 * PLS, XSPF and JSON.
 *
 * The extension picks the format; a file with none, or one that lies, is
 * recognised by how it starts.
 */
object PlaylistFileParser {

    const val MAX_BYTES = 5 * 1024 * 1024
    const val MAX_TRACKS = 5_000

    fun parse(fileName: String, bytes: ByteArray): ImportedPlaylist {
        if (bytes.size > MAX_BYTES) fail(PlaylistFileException.Reason.TOO_LARGE)
        val text = decode(bytes).trimStart('\uFEFF')
        // A spreadsheet or an audio file picked by mistake, not a list of songs.
        if (text.startsWith("PK") || '\u0000' in text) fail(PlaylistFileException.Reason.UNSUPPORTED)
        if (text.isBlank()) fail(PlaylistFileException.Reason.EMPTY)

        val extension = fileName.substringAfterLast('.', "").lowercase()
        val head = text.trimStart()
        val parsed = when {
            head.startsWith("#EXTM3U", ignoreCase = true) || extension == "m3u" || extension == "m3u8" -> m3u(text)
            head.startsWith("[playlist]", ignoreCase = true) || extension == "pls" -> pls(text)
            extension == "xspf" || head.startsWith("<?xml") || head.startsWith("<playlist") -> xspf(text)
            extension == "json" || head.startsWith("{") || head.startsWith("[{") -> json(text)
            extension == "csv" -> table(text, delimiter = null)
            extension == "tsv" || extension == "tab" -> table(text, delimiter = '\t')
            // A .txt (or nameless) file that is really a table is read as one.
            hasKnownHeader(text) -> table(text, delimiter = null)
            else -> Parsed(tracks = text.lines().mapNotNull(::textLine))
        }

        val tracks = parsed.tracks.filter { it.title.isNotBlank() || it.videoId != null }
        if (tracks.isEmpty()) fail(PlaylistFileException.Reason.EMPTY)
        if (tracks.size > MAX_TRACKS) fail(PlaylistFileException.Reason.TOO_LARGE)
        val name = parsed.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: fileName.substringBeforeLast('.').replace('_', ' ').trim()
        return ImportedPlaylist(name, tracks)
    }

    /** The video id a YouTube or YouTube Music link names, or null for anything else. */
    fun youtubeId(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        val id = when (host) {
            "youtu.be" -> segments.firstOrNull()
            "youtube.com", "m.youtube.com", "music.youtube.com" -> when (segments.firstOrNull()) {
                "watch" -> uri.rawQuery.orEmpty().split('&')
                    .firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
                "shorts", "embed", "v", "live" -> segments.getOrNull(1)
                else -> null
            }
            else -> null
        }
        return id?.takeIf(VIDEO_ID::matches)
    }

    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    private class Parsed(val name: String? = null, val tracks: List<ImportedTrack>)

    private fun fail(reason: PlaylistFileException.Reason): Nothing = throw PlaylistFileException(reason)

    /** UTF-8 or UTF-16 by their marks; what is not valid UTF-8 is Excel's Windows code page. */
    private fun decode(bytes: ByteArray): String {
        val b0 = bytes.getOrNull(0)
        val b1 = bytes.getOrNull(1)
        if (b0 == 0xFF.toByte() && b1 == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE)
        if (b0 == 0xFE.toByte() && b1 == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE)
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    // ---- Tables ---------------------------------------------------------

    /** Header names, normalised to letters and digits, most specific first. */
    private val TITLE = listOf("title", "trackname", "tracktitle", "songname", "songtitle", "judul", "judullagu", "track", "song", "name")
    private val ARTIST = listOf("artist", "artists", "artistname", "artistnames", "trackartist", "creator", "artis", "penyanyi")
    private val ALBUM = listOf("album", "albumname", "albumtitle")
    private val ID = listOf("youtubevideoid", "videoid", "youtubeid", "ytid", "youtubemusicvideoid")
    private val URL = listOf("url", "youtubeurl", "youtubelink", "youtube", "link", "mediaurl", "trackurl", "location")
    private val DURATION_MS = listOf("durationms", "trackdurationms", "tracklengthms")
    private val DURATION = listOf("duration", "length")

    private fun normalise(header: String): String = header.lowercase().filter(Char::isLetterOrDigit)

    private fun isHeader(row: List<String>): Boolean {
        val names = row.map(::normalise)
        return names.any { it in TITLE || it in ID || it in URL }
    }

    private fun hasKnownHeader(text: String): Boolean {
        val first = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return false
        val row = records(first, delimiterOf(first)).firstOrNull() ?: return false
        return row.size > 1 && isHeader(row)
    }

    private fun table(text: String, delimiter: Char?): Parsed {
        var body = text
        var separator = delimiter
        // Excel's own hint line, written ahead of the header.
        if (body.startsWith("sep=", ignoreCase = true)) {
            separator = body.getOrNull(4) ?: separator
            body = body.substringAfter('\n', "")
        }
        val first = body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        val rows = records(body, separator ?: delimiterOf(first)).filter { row -> row.any { it.isNotBlank() } }
        val header = rows.firstOrNull() ?: return Parsed(tracks = emptyList())

        if (!isHeader(header)) {
            // No header: one column is lines of text, more are title then artist.
            return Parsed(
                tracks = rows.mapNotNull { row ->
                    if (row.size == 1) {
                        textLine(row[0])
                    } else {
                        ImportedTrack(
                            title = row[0].trim(),
                            artist = row[1].trim(),
                            videoId = row.firstNotNullOfOrNull(::youtubeId),
                        )
                    }
                },
            )
        }

        val names = header.map(::normalise)
        fun column(aliases: List<String>): Int = aliases.firstNotNullOfOrNull { alias ->
            names.indexOf(alias).takeIf { it >= 0 }
        } ?: -1
        val title = column(TITLE)
        val artist = column(ARTIST)
        val album = column(ALBUM)
        val id = column(ID)
        val url = column(URL)
        val durationMs = column(DURATION_MS)
        val duration = column(DURATION)

        return Parsed(
            tracks = rows.drop(1).map { row ->
                fun cell(index: Int): String = row.getOrNull(index)?.trim().orEmpty()
                ImportedTrack(
                    title = cell(title),
                    artist = cell(artist),
                    album = cell(album).ifEmpty { null },
                    videoId = cell(id).takeIf(VIDEO_ID::matches) ?: youtubeId(cell(url)),
                    durationMs = cell(durationMs).toIntOrNull() ?: clockToMs(cell(duration)),
                )
            },
        )
    }

    /** The most frequent separator outside quotes on the first line. */
    private fun delimiterOf(line: String): Char {
        var quoted = false
        val counts = linkedMapOf(',' to 0, ';' to 0, '\t' to 0, '|' to 0)
        for (c in line) {
            if (c == '"') quoted = !quoted
            else if (!quoted) counts[c]?.let { counts[c] = it + 1 }
        }
        return counts.entries.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
    }

    /** RFC 4180: quoted fields may hold the delimiter, doubled quotes and line breaks. */
    private fun records(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> {
                    field.append('"')
                    i++
                }
                quoted && c == '"' -> quoted = false
                quoted -> field.append(c)
                c == '"' && field.isBlank() -> {
                    field.clear()
                    quoted = true
                }
                c == delimiter -> {
                    row.add(field.toString())
                    field.clear()
                }
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && text.getOrNull(i + 1) == '\n') i++
                    row.add(field.toString())
                    field.clear()
                    rows.add(row)
                    row = mutableListOf()
                }
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows
    }

    /** `3:45` or `1:02:03` as milliseconds; a bare number is seconds. */
    private fun clockToMs(value: String): Int {
        val parts = value.split(':').map { it.trim().toIntOrNull() ?: return 0 }
        return parts.fold(0) { total, part -> total * 60 + part } * 1000
    }

    // ---- Text and playlist formats --------------------------------------

    private val LIST_NUMBER = Regex("""^\d{1,4}[.)]\s+""")
    private val LINK = Regex("""https?://\S+""")
    private val BY_LINE = Regex("""\s+[-–—]\s+""")

    /** "Artist - Title", a YouTube link, both, or just a title. */
    private fun textLine(raw: String): ImportedTrack? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return null
        val link = LINK.find(line)?.value
        val id = link?.let(::youtubeId)
        val words = (if (id != null) line.replace(link, "") else line)
            .replace(LIST_NUMBER, "")
            .trim()
            .trim('-', '–', '—', '|')
            .trim()
        val track = named(words)
        return track.copy(videoId = id).takeIf { it.title.isNotEmpty() || it.videoId != null }
    }

    private fun named(display: String): ImportedTrack {
        val split = BY_LINE.split(display, limit = 2)
        return if (split.size == 2) {
            ImportedTrack(title = split[1].trim(), artist = split[0].trim())
        } else {
            ImportedTrack(title = display.trim())
        }
    }

    private fun fileTitle(location: String): String {
        if (youtubeId(location) != null) return ""
        val last = location.substringBefore('?').trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
        val decoded = runCatching { URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last)
        return decoded.substringBeforeLast('.')
    }

    private fun m3u(text: String): Parsed {
        var name: String? = null
        var info: String? = null
        var seconds = 0
        val tracks = mutableListOf<ImportedTrack>()
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#PLAYLIST:", ignoreCase = true) -> name = line.substringAfter(':')
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val body = line.substringAfter(':')
                    seconds = body.substringBefore(',').trim().substringBefore(' ').toIntOrNull() ?: 0
                    info = body.substringAfter(',', "").trim()
                }
                line.startsWith("#") -> Unit
                else -> {
                    val display = info?.ifEmpty { null } ?: fileTitle(line)
                    tracks += named(display).copy(
                        videoId = youtubeId(line),
                        durationMs = seconds.coerceAtLeast(0) * 1000,
                    )
                    info = null
                    seconds = 0
                }
            }
        }
        return Parsed(name, tracks)
    }

    private fun pls(text: String): Parsed {
        val entries = text.lines()
            .filter { '=' in it }
            .associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim() }
        val numbers = entries.keys.mapNotNull { it.removePrefix("file").takeIf { n -> n != it }?.toIntOrNull() }.sorted()
        val tracks = numbers.map { n ->
            val location = entries["file$n"].orEmpty()
            val display = entries["title$n"]?.ifEmpty { null } ?: fileTitle(location)
            named(display).copy(
                videoId = youtubeId(location),
                durationMs = (entries["length$n"]?.toIntOrNull() ?: 0).coerceAtLeast(0) * 1000,
            )
        }
        return Parsed(tracks = tracks)
    }

    private fun xspf(text: String): Parsed {
        // Jsoup's XML parser resolves no external entities.
        val document = Jsoup.parse(text, "", Parser.xmlParser())
        val tracks = document.select("trackList > track").map { track ->
            fun value(tag: String): String = track.selectFirst("> $tag")?.text()?.trim().orEmpty()
            val location = value("location")
            ImportedTrack(
                title = value("title").ifEmpty { fileTitle(location) },
                artist = value("creator"),
                album = value("album").ifEmpty { null },
                videoId = youtubeId(location),
                durationMs = value("duration").toIntOrNull() ?: 0,
            )
        }
        return Parsed(document.selectFirst("playlist > title")?.text(), tracks)
    }

    private fun json(text: String): Parsed {
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            ?: fail(PlaylistFileException.Reason.UNSUPPORTED)
        var name: String? = null
        val items = when (root) {
            is JsonArray -> root
            is JsonObject -> {
                val fields = root.normalised()
                name = fields.string("name") ?: fields.string("title") ?: fields.string("playlistname")
                listOf("tracks", "songs", "items", "videos").firstNotNullOfOrNull { fields[it] as? JsonArray }
                    ?: fail(PlaylistFileException.Reason.UNSUPPORTED)
            }
            else -> fail(PlaylistFileException.Reason.UNSUPPORTED)
        }
        return Parsed(name, items.mapNotNull(::jsonTrack))
    }

    private fun jsonTrack(element: JsonElement): ImportedTrack? {
        if (element is JsonPrimitive) return textLine(element.content)
        if (element !is JsonObject) return null
        // Spotify-style dumps wrap each row: {"track": {...}}.
        val fields = ((element["track"] as? JsonObject) ?: element).normalised()
        fun first(aliases: List<String>): String? = aliases.firstNotNullOfOrNull { fields.string(it) }
        return ImportedTrack(
            title = first(TITLE).orEmpty(),
            artist = first(ARTIST).orEmpty(),
            album = first(ALBUM),
            videoId = first(ID)?.takeIf(VIDEO_ID::matches) ?: first(URL)?.let(::youtubeId),
            durationMs = first(DURATION_MS)?.toIntOrNull() ?: clockToMs(first(DURATION).orEmpty()),
        )
    }

    private fun JsonObject.normalised(): Map<String, JsonElement> = entries.associate { normalise(it.key) to it.value }

    /** A field as text: a value, a `{"name": …}` object, or a list of either. */
    private fun Map<String, JsonElement>.string(key: String): String? {
        fun read(element: JsonElement?): String? = when (element) {
            null, JsonNull -> null
            is JsonPrimitive -> element.content
            is JsonObject -> read(element["name"])
            is JsonArray -> element.mapNotNull(::read).joinToString(", ")
        }
        return read(this[key])?.trim()?.ifEmpty { null }
    }
}
