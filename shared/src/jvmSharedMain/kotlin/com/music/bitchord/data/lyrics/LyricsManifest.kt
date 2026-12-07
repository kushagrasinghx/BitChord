package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * BitChord's own lyrics-provider manifest: a small JSON file a server
 * publishes describing where its lyrics endpoint lives, so anyone can
 * self-host a provider without speaking anybody else's API.
 *
 * ```json
 * {
 *   "name": "Home server",
 *   "version": 1,
 *   "query": "/lyrics",
 *   "wordTimings": true
 * }
 * ```
 *
 * - `name` is what the manifest calls itself; shown as a suggestion when
 *   adding, the listener's own label wins.
 * - `version` is 1: the only version this client speaks. Anything else is
 *   refused rather than guessed at.
 * - `query` is the lyrics endpoint, absolute or relative to the manifest
 *   URL. Asked as `GET {query}?title=&artist=&album=&durationMs=`.
 * - `wordTimings` is advisory — whether the server sends per-word runs.
 *   Ranking uses the lines that actually arrive, not the claim.
 *
 * A query answer is either the JSON below or plain LRC, told apart by the
 * first non-blank character:
 *
 * ```json
 * { "lines": [
 *   { "t": 12000, "x": "hello world", "w": [[12000, "hello"], [12500, "world"]] },
 *   { "t": 18000, "x": "second line" }
 * ] }
 * ```
 *
 * `t` is the line start in milliseconds, `x` its text, `w` optional
 * `[startMs, word]` runs. A missing `w` is a line-synced answer, same as
 * LRC without word stamps. Unusable bodies — wrong shape, no lines — read
 * as a miss, never as empty lyrics.
 */
object LyricsManifest {

    /** Longest single response kept: lyrics, not a novel. */
    const val MAX_LINES = 2000

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Document(
        val name: String = "",
        val version: Int = 0,
        val query: String = "",
        val wordTimings: Boolean = false,
    )

    class ManifestError(message: String) : Exception(message)

    /** Parses and validates a manifest document fetched from [manifestUrl]. */
    fun parseDocument(raw: String): Document {
        val doc = runCatching { json.decodeFromString<Document>(raw) }
            .getOrElse { throw ManifestError("that file is not a lyrics manifest") }
        if (doc.version != 1) throw ManifestError("manifest version ${doc.version} is not supported")
        if (doc.name.isBlank()) throw ManifestError("the manifest has no name")
        if (doc.query.isBlank()) throw ManifestError("the manifest names no query endpoint")
        return doc
    }

    /**
     * Resolves the manifest's query path against the manifest URL it came
     * from: absolute stays, relative joins.
     */
    fun resolveQueryBase(manifestUrl: String, queryPath: String): String {
        val path = queryPath.trim()
        if (path.startsWith("http://") || path.startsWith("https://")) return path.trimEnd('/')
        val base = manifestUrl.trimEnd('/')
        val root = base.substringBeforeLast('/', base)
        return "$root/${path.trimStart('/')}".trimEnd('/')
    }

    /** The query URL for one lookup, parameters percent-encoded. */
    fun queryUrl(queryBase: String, title: String, artist: String, album: String?, durationMs: Long): String =
        queryBase.toHttpUrl().newBuilder()
            .addQueryParameter("title", title)
            .addQueryParameter("artist", artist)
            .apply { album?.takeIf { it.isNotBlank() }?.let { addQueryParameter("album", it) } }
            .addQueryParameter("durationMs", durationMs.coerceAtLeast(0L).toString())
            .build().toString()

    /** Synced lyrics for a track from a manifest-described endpoint. */
    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String?,
        queryBase: String,
    ): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            val body = runCatching { get(queryUrl(queryBase, title, artist, album, durationMs)) }.getOrNull()
            val text = body?.takeIf { it.isNotBlank() } ?: return@withContext null
            parseResponse(text)?.takeIf { it.isNotEmpty() }
        }

    /** Parses one query answer, JSON or LRC; null when it carries no lyrics. */
    fun parseResponse(body: String): List<LyricLine>? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("{")) parseJsonLines(trimmed) else LrcLib.parseLrc(trimmed).ifEmpty { null }
    }

    private fun parseJsonLines(body: String): List<LyricLine>? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val array = root["lines"] as? JsonArray ?: return null
        val lines = array.take(MAX_LINES).mapNotNull { element ->
            val line = element as? JsonObject ?: return@mapNotNull null
            val timeMs = (line["t"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 } ?: return@mapNotNull null
            val text = (line["x"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: return@mapNotNull null
            val runs = (line["w"] as? JsonArray)
                ?.mapNotNull { run ->
                    val pair = run as? JsonArray ?: return@mapNotNull null
                    val start = (pair.getOrNull(0) as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
                    val word = (pair.getOrNull(1) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
                    if (start == null || word == null) null else start to word
                }.orEmpty()
            LyricLine(timeMs = timeMs, text = text, words = wordsToRuns(runs))
        }
        return lines.ifEmpty { null }
    }

    /**
     * Word runs with the next run's start as the end, like the file parsers:
     * the last run ends where it starts, a zero-length terminator rather
     * than a word that never finishes.
     */
    internal fun wordsToRuns(runs: List<Pair<Long, String>>): List<LyricWord> =
        runs.mapIndexed { index, (startMs, text) ->
            LyricWord(
                startMs = startMs,
                endMs = runs.getOrNull(index + 1)?.first ?: startMs,
                text = text,
            )
        }

    private fun get(url: String): String? {
        // The transport client, deliberately: a user-entered host must never
        // receive another subsystem's ambient credential.
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "BitChord lyrics manifest")
            .build()
        Http.transportClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body?.string()
        }
    }

    /** Fetches and validates the manifest file itself. */
    suspend fun fetchDocument(manifestUrl: String): Document =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(manifestUrl)
                .header("User-Agent", "BitChord lyrics manifest")
                .build()
            val body = Http.transportClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw ManifestError("answered HTTP ${response.code}")
                response.body?.string().orEmpty()
            }
            parseDocument(body)
        }
}
