package com.music.wavr.desktop.services

import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.lyrics.LyricAlignment
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricSyllable
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@Serializable
data class SavedSyllable(val s: Long, val e: Long, val sc: Int, val ec: Int)

@Serializable
data class SavedWord(val s: Long, val e: Long, val t: String, val syl: List<SavedSyllable> = emptyList())

@Serializable
data class SavedLine(
    val t: Long, val text: String, val words: List<SavedWord> = emptyList(),
    val until: Long? = null, val end: Boolean = false, val bg: SavedLine? = null,
)

@Serializable
data class DownloadEntry(val videoId: String, val title: String, val artist: String, val album: String? = null,
                         val thumbnailUrl: String? = null, val durationText: String? = null,
                         val path: String, val lrcPath: String? = null, val bytes: Long = 0)

/** Offline copy of the synced lyrics, kept with word timing so the player shows it exactly as online. */
object OfflineLyrics {
    private fun toSaved(l: LyricLine): SavedLine = SavedLine(
        l.timeMs, l.text,
        l.words.map { w -> SavedWord(w.startMs, w.endMs, w.text, w.syllables.map { SavedSyllable(it.startMs, it.endMs, it.startChar, it.endChar) }) },
        l.sungUntilMs, l.alignment == LyricAlignment.End, l.background?.let(::toSaved),
    )

    private fun fromSaved(l: SavedLine): LyricLine = LyricLine(
        timeMs = l.t, text = l.text,
        words = l.words.map { w -> LyricWord(w.s, w.e, w.t, w.syl.map { LyricSyllable(it.s, it.e, it.sc, it.ec) }) },
        sungUntilMs = l.until, background = l.bg?.let(::fromSaved),
        alignment = if (l.end) LyricAlignment.End else LyricAlignment.Start,
    )

    fun save(dir: File, videoId: String, lines: List<LyricLine>) {
        dir.mkdirs()
        File(dir, "$videoId.json").writeText(Json.encodeToString(lines.map(::toSaved)))
    }

    fun load(dir: File, videoId: String): List<LyricLine>? = runCatching {
        val f = File(dir, "$videoId.json")
        if (!f.isFile) null else Json.decodeFromString<List<SavedLine>>(f.readText()).map(::fromSaved)
    }.getOrNull()

    /** Standard .lrc text (line timing only; word timing stays in the app's own copy). */
    fun toLrc(song: Song, lines: List<LyricLine>): String = buildString {
        appendLine("[ti:${song.title}]"); appendLine("[ar:${song.artist}]")
        song.albumName?.let { appendLine("[al:$it]") }
        appendLine("[by:wavr]")
        lines.forEach { l ->
            val m = l.timeMs / 60000; val s = (l.timeMs % 60000) / 1000.0
            appendLine("[%02d:%05.2f]%s".format(java.util.Locale.ROOT, m, s, l.text))
        }
    }
}

/**
 * Port of ytm-rs downloads.rs: saves the audio exactly as YouTube serves it into the downloads folder,
 * keeps an index so a downloaded song plays from its file (offline), and keeps its synced lyrics too.
 */
class DownloadManager(private val dataDir: File, private val downloadsDir: () -> File) {
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build()
    private val indexFile = File(dataDir, "downloads.json")
    val lyricsDir = File(dataDir, "lyrics")

    private val _entries = MutableStateFlow(loadIndex())
    val entries: StateFlow<List<DownloadEntry>> = _entries
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = _progress
    val message = MutableStateFlow("")

    private fun loadIndex(): List<DownloadEntry> = runCatching {
        Json.decodeFromString<List<DownloadEntry>>(indexFile.readText()).filter { File(it.path).isFile }
    }.getOrDefault(emptyList())

    private fun saveIndex() { runCatching { dataDir.mkdirs(); indexFile.writeText(Json.encodeToString(_entries.value)) } }

    fun localPathFor(videoId: String): String? = _entries.value.firstOrNull { it.videoId == videoId }?.path?.takeIf { File(it).isFile }
    fun isDownloaded(videoId: String) = localPathFor(videoId) != null

    fun delete(videoId: String) {
        _entries.value.firstOrNull { it.videoId == videoId }?.let {
            File(it.path).delete(); it.lrcPath?.let { p -> File(p).delete() }
            File(lyricsDir, "$videoId.json").delete()
        }
        _entries.update { l -> l.filterNot { it.videoId == videoId } }; saveIndex()
    }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80)

    /** Blocking; call from a background coroutine. */
    fun download(song: Song, saveLyrics: Boolean): Result<DownloadEntry> = runCatching {
        if (isDownloaded(song.videoId)) return@runCatching _entries.value.first { it.videoId == song.videoId }
        _progress.update { it + (song.videoId to 0f) }
        try {
            val url = kotlinx.coroutines.runBlocking { StreamResolver.resolve(song.videoId) }
            val headers = StreamResolver.mediaHeadersFor(url)
            val ext = if (Regex("mime=audio%2Fwebm|mime=audio/webm").containsMatchIn(url)) "webm" else "m4a"
            val dir = downloadsDir().also { it.mkdirs() }
            val base = safe("${song.artist} - ${song.title}")
            val out = File(dir, "$base.$ext")
            val part = File(dir, "$base.$ext.part")
            // YouTube's CDN serves audio in ranged chunks; ask for them 4 MB at a time.
            var got = 0L; var total = -1L
            RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(0)
                while (total < 0 || got < total) {
                    val end = got + 4_000_000 - 1
                    val rb = HttpRequest.newBuilder(URI(url)).header("Range", "bytes=$got-$end")
                    headers.forEach { (k, v) -> if (!k.equals("Range", true) && !k.equals("Host", true)) runCatching { rb.header(k, v) } }
                    val r = http.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray())
                    require(r.statusCode() in 200..299) { "HTTP ${r.statusCode()}" }
                    val body = r.body()
                    if (r.statusCode() == 200) { // server ignored Range: it sent the whole file
                        raf.setLength(0); raf.write(body); got = body.size.toLong(); total = got
                    } else {
                        raf.write(body); got += body.size
                        if (total < 0) total = r.headers().firstValue("Content-Range").orElse("").substringAfter("/").toLongOrNull() ?: -1
                        if (total < 0 || body.isEmpty()) { if (body.size < 4_000_000) total = got }
                    }
                    if (total > 0) _progress.update { it + (song.videoId to (got.toFloat() / total).coerceIn(0f, 1f)) }
                }
            }
            out.delete(); part.renameTo(out)

            var lrcPath: String? = null
            if (saveLyrics) {
                val res = runCatching {
                    kotlinx.coroutines.runBlocking {
                        LyricsRepository.lyrics(song.videoId, song.title, song.artist, song.durationMillis(), song.albumName, prioritizeSyllableSync = true)
                    }
                }.getOrNull()
                if (res != null && res.lines.isNotEmpty()) {
                    OfflineLyrics.save(lyricsDir, song.videoId, res.lines)
                    val lrc = File(dir, "$base.lrc"); lrc.writeText(OfflineLyrics.toLrc(song, res.lines)); lrcPath = lrc.path
                }
            }
            val e = DownloadEntry(song.videoId, song.title, song.artist, song.albumName, song.thumbnailUrl, song.durationText, out.path, lrcPath, out.length())
            _entries.update { it.filterNot { x -> x.videoId == song.videoId } + e }; saveIndex()
            e
        } finally {
            _progress.update { it - song.videoId }
        }
    }.onFailure { message.value = "Download failed: ${it.message}" }
}
