package com.music.wavr.desktop.services

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.time.ZoneId

data class MonthTaste(
    val label: String, val plays: Int,
    val genres: List<Pair<String, Int>>, val artists: List<Pair<String, Int>>, val moods: List<Pair<String, Int>>,
)

/**
 * Taste Evaluation: how genres, artists and moods moved over time, from the LOCAL play log only.
 * Genre per artist comes from Apple's public iTunes Search (no key), cached in genres.json;
 * mood is derived from genre by a fixed table. Nothing about plays is uploaded: only artist+title lookups.
 */
class TasteEval(private val log: PlayLog, dataDir: File) {
    private val cacheFile = File(dataDir, "genres.json")
    private val http = HttpClient.newHttpClient()
    private val cache: MutableMap<String, String> = runCatching {
        Json.decodeFromString<Map<String, String>>(cacheFile.readText()).toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun genreOf(artist: String, title: String): String {
        cache[artist]?.let { return it }
        val g = runCatching {
            val q = URLEncoder.encode("$artist $title", "UTF-8")
            val r = http.send(HttpRequest.newBuilder(URI("https://itunes.apple.com/search?media=music&entity=song&limit=1&term=$q")).GET().build(), HttpResponse.BodyHandlers.ofString())
            Json.parseToJsonElement(r.body()).jsonObject["results"]!!.jsonArray.firstOrNull()?.jsonObject?.get("primaryGenreName")?.jsonPrimitive?.content
        }.getOrNull() ?: runCatching {
            // Fallback: look the artist up on its own, which finds artists whose song title didn't match.
            val q = URLEncoder.encode(artist, "UTF-8")
            val r = http.send(HttpRequest.newBuilder(URI("https://itunes.apple.com/search?media=music&entity=musicArtist&limit=1&term=$q")).GET().build(), HttpResponse.BodyHandlers.ofString())
            Json.parseToJsonElement(r.body()).jsonObject["results"]!!.jsonArray.firstOrNull()?.jsonObject?.get("primaryGenreName")?.jsonPrimitive?.content
        }.getOrNull() ?: "Unclassified"
        if (g != "Unclassified") { cache[artist] = g; runCatching { cacheFile.writeText(Json.encodeToString<Map<String, String>>(cache)) } }
        return g
    }

    fun moodOf(genre: String): String {
        val g = genre.lowercase()
        fun has(vararg k: String) = k.any { g.contains(it) }
        return when {
            has("ambient", "chill", "lo-fi", "acoustic", "jazz", "classical", "new age", "singer", "folk", "instrumental") -> "Calm"
            has("dance", "electronic", "house", "techno", "edm", "rock", "metal", "punk", "hip-hop", "rap", "trap", "workout") -> "Energetic"
            has("blues", "soul", "r&b", "ballad", "alternative", "indie") -> "Mellow"
            has("bollywood", "romantic", "love", "ghazal", "sufi") -> "Romantic"
            has("pop", "reggae", "latin", "k-pop", "j-pop", "country", "disco") -> "Upbeat"
            else -> "Mixed"
        }
    }

    /** Blocking (network lookups for new artists); run off the UI thread. */
    fun evaluate(): List<MonthTaste> {
        val zone = ZoneId.systemDefault()
        return log.read().groupBy {
            val d = Instant.ofEpochSecond(it.at).atZone(zone); "%04d-%02d".format(d.year, d.monthValue)
        }.toSortedMap().map { (month, plays) ->
            val genres = plays.groupingBy { genreOf(it.artist, it.title) }.eachCount().toList().sortedByDescending { it.second }
            val moods = genres.groupBy({ moodOf(it.first) }, { it.second }).map { it.key to it.value.sum() }.sortedByDescending { it.second }
            val artists = plays.groupingBy { it.artist }.eachCount().toList().sortedByDescending { it.second }.take(5)
            MonthTaste(month, plays.size, genres.take(6), artists, moods)
        }
    }
}
