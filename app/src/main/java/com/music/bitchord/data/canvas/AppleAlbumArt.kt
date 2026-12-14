package com.music.bitchord.data.canvas

import com.music.bitchord.data.AppleCatalogue
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class AlbumArtRelease(
    val browseId: String,
    val title: String,
    val artist: String,
    val tracks: List<String>,
)

internal enum class AlbumMotionTint { NO_MOTION, COVER, PORTRAIT }

internal data class AppleAlbumArt(
    val url: String,
    val background: Int?,
    val accent: Int?,
    val motionTint: AlbumMotionTint = AlbumMotionTint.NO_MOTION,
)

internal fun albumPortraitTint(
    decoded: AppleAlbumArt?,
    motionEnabled: Boolean,
    settled: AppleAlbumArt? = null,
): AppleAlbumArt? = (settled.takeIf { motionEnabled } ?: decoded)?.takeIf {
    it.background != null && it.accent != null && (!motionEnabled || it.motionTint != AlbumMotionTint.COVER)
}

/** Album-page portrait lookup adapted from BitChord #2266. */
internal class AppleAlbumArtRepository(private val get: suspend (String) -> String) {
    private class Entry(val art: AppleAlbumArt?)

    private val cache = object : LinkedHashMap<AlbumArtRelease, Entry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AlbumArtRelease, Entry>) = size > CACHE_SIZE
    }

    fun cached(release: AlbumArtRelease): AppleAlbumArt? = synchronized(cache) { cache[release] }?.art

    suspend fun artFor(release: AlbumArtRelease): AppleAlbumArt? {
        synchronized(cache) { cache[release] }?.let { return it.art }
        // A failed request or unexpected payload isn't proof of absence.
        val art = try {
            withContext(Dispatchers.Default) { lookup(release) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Portrait lookup failed: ${e.message}")
            return null
        }
        synchronized(cache) { cache[release] = Entry(art) }
        return art
    }

    private suspend fun lookup(release: AlbumArtRelease): AppleAlbumArt? {
        val title = releaseKey(release.title)
        val artist = AppleCatalogue.matchKey(release.artist)
        val tracks = release.tracks.map(AppleCatalogue::matchKey)
        if (title.isEmpty() || artist.isEmpty() || tracks.isEmpty() || tracks.any { it.isEmpty() }) return null
        val term = URLEncoder.encode("${release.title} ${release.artist}", "UTF-8")
        val search = rows(get("https://itunes.apple.com/search?term=$term&country=US&media=music&entity=album&limit=$SEARCH_LIMIT"))
        fun matchesRelease(row: JsonObject): Boolean =
            releaseKey(row.requiredString("collectionName")) == title &&
                AppleCatalogue.matchKey(row.requiredString("artistName")) == artist &&
                row.getValue("trackCount").jsonPrimitive.int == tracks.size
        val albumRows = search.filter { it.requiredString("wrapperType") == "collection" && matchesRelease(it) }
        // iTunes can omit the exact album in album search (e.g. IGOR) but
        // include its collection ID on a song. A song is discovery, not proof.
        val songSearch = if (albumRows.isEmpty()) {
            val firstTrack = URLEncoder.encode(release.tracks.first(), "UTF-8")
            rows(get("https://itunes.apple.com/search?term=$firstTrack&country=US&media=music&entity=song&attribute=songTerm&limit=$SEARCH_LIMIT"))
        } else emptyList()
        val songRows = songSearch.filter {
            it.requiredString("wrapperType") == "track" && it.requiredString("kind") == "song" &&
                AppleCatalogue.matchKey(it.requiredString("trackName")) == tracks.first() && matchesRelease(it)
        }
        val candidates = (albumRows + songRows).distinctBy { it.collectionId() }

        var match: JsonObject? = null
        for (candidate in candidates) {
            if (tracksFor(candidate.collectionId(), tracks.size, ::matchesRelease) != tracks) continue
            if (match != null) return null // Two editions proved equally well; don't guess.
            match = candidate
        }
        if (match == null) {
            check(search.size < SEARCH_LIMIT && songSearch.size < SEARCH_LIMIT) { "Search result limit reached without a release match" }
            return null
        }
        val id = match.collectionId()
        val applePage = match.string("collectionViewUrl")?.toHttpUrlOrNull()?.takeIf {
            it.scheme == "https" && it.host == "music.apple.com" && it.port == 443 &&
                "album" in it.pathSegments && it.pathSegments.lastOrNull() == id.toString()
        }?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString()
        return parsePortrait(get(applePage ?: "https://music.apple.com/us/album/$id"), id)
    }

    private suspend fun tracksFor(id: Long, count: Int, matchesRelease: (JsonObject) -> Boolean): List<String> {
        val rows = rows(get("https://itunes.apple.com/lookup?id=$id&country=US&entity=song&limit=200"))
        val collection = rows.singleOrNull { it.string("wrapperType") == "collection" && it.collectionId() == id }
        check(collection != null) { "Unexpected collection in track lookup" }
        if (!matchesRelease(collection)) return emptyList()
        val tracks = rows.filter { it.string("wrapperType") == "track" && it.string("kind") == "song" }.map { row ->
            check(row.collectionId() == id) { "Unexpected track collection" }
            val disc = row.getValue("discNumber").jsonPrimitive.int
            val number = row.getValue("trackNumber").jsonPrimitive.int
            val title = AppleCatalogue.matchKey(row.requiredString("trackName"))
            check(disc > 0 && number > 0 && title.isNotEmpty()) { "Invalid track metadata" }
            Triple(disc, number, title)
        }
        check(tracks.size == count && tracks.distinctBy { it.first to it.second }.size == count) { "Incomplete track lookup" }
        return tracks.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
    }

    private fun rows(body: String): List<JsonObject> {
        val payload = Json.parseToJsonElement(body).jsonObject
        val rows = payload.getValue("results").jsonArray
        check(payload.getValue("resultCount").jsonPrimitive.int == rows.size) { "Incomplete iTunes response" }
        return rows.map { it.jsonObject }
    }

    private fun parsePortrait(html: String, id: Long): AppleAlbumArt? {
        val script = checkNotNull(SERVER_DATA.find(html)) { "Missing Apple album page data" }
        val end = html.indexOf("</script>", script.range.last + 1, ignoreCase = true)
        check(end >= 0) { "Unterminated Apple album page data" }
        val root = Json.parseToJsonElement(html.substring(script.range.last + 1, end))
        val header = checkNotNull(findHeader(root, id.toString())) { "Missing matching Apple album header" }
        // Apple explicitly sets this key to null for releases without tall art.
        val tall = header.getValue("tallArtwork")
        if (tall == JsonNull) return null
        val artwork = tall.jsonObject.getValue("dictionary").jsonObject
        val width = artwork.getValue("width").jsonPrimitive.int
        val height = artwork.getValue("height").jsonPrimitive.int
        check(width > 0 && height > width && height.toLong() <= width * 3L) { "Invalid portrait dimensions" }
        val scaledHeight = TALL_WIDTH.toLong() * height / width
        val template = artwork.requiredString("url")
        check("{w}" in template && "{h}" in template) { "Invalid portrait URL template" }
        val url = template.replace("{w}", TALL_WIDTH.toString()).replace("{h}", scaledHeight.toString())
            .replace("{c}", "bb").replace("{f}", "jpg")
        val parsed = url.toHttpUrlOrNull()
        check(parsed != null && parsed.scheme == "https" && parsed.host.endsWith(".mzstatic.com") &&
            '{' !in url && '}' !in url) { "Invalid Apple portrait URL" }
        val background = artwork.string("bgColor").argb()
        val accent = artwork.string("textColor1").argb()
        return AppleAlbumArt(parsed.toString(), background, accent, motionTint(header, artwork, background, accent))
    }

    private fun motionTint(header: JsonObject, portrait: JsonObject, background: Int?, accent: Int?): AlbumMotionTint {
        val squareVideo = header["videoArtwork"]
        val tallVideo = header["tallVideoArtwork"]
        if ((squareVideo == null || squareVideo == JsonNull) && (tallVideo == null || tallVideo == JsonNull)) {
            return AlbumMotionTint.NO_MOTION
        }
        val tall = videoPreview(tallVideo, "motionDetailTall", "motionTallVideo3x4")
        val square = videoPreview(squareVideo, "motionDetailSquare", "motionSquareVideo1x1")
            ?: ((header["artwork"] as? JsonObject)?.get("dictionary") as? JsonObject)
        val squareBackground = square?.string("bgColor").argb()
        // Require a portrait-specific choice before replacing the cover tint:
        // the same asset and colors on the tall motion preview, and a different
        // square swatch. A shared editorial swatch doesn't tell us which color
        // should replace the sleeve-derived tint for this handoff.
        return if (tall != null && tall.string("url") == portrait.string("url") &&
            background != null && background == tall.string("bgColor").argb() &&
            accent != null && accent == tall.string("textColor1").argb() &&
            squareBackground != null && background != squareBackground
        ) AlbumMotionTint.PORTRAIT else AlbumMotionTint.COVER
    }

    private fun videoPreview(video: JsonElement?, vararg keys: String): JsonObject? {
        val dictionary = (video as? JsonObject)?.get("dictionary") as? JsonObject ?: return null
        return keys.firstNotNullOfOrNull { (dictionary[it] as? JsonObject)?.get("previewFrame") as? JsonObject }
    }

    private fun findHeader(node: JsonElement, id: String): JsonObject? = when (node) {
        is JsonObject -> {
            if (node.string("id") == "album-detail-header - $id") {
                val descriptor = node["contentDescriptor"]?.jsonObject
                node.takeIf {
                    descriptor?.string("kind") == "album" && descriptor["identifiers"]?.jsonObject?.string("storeAdamID") == id
                }
            } else {
                node.values.firstNotNullOfOrNull { findHeader(it, id) }
            }
        }
        is JsonArray -> node.firstNotNullOfOrNull { findHeader(it, id) }
        else -> null
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.requiredString(key: String): String = checkNotNull(string(key)?.takeIf { it.isNotBlank() })
    private fun JsonObject.collectionId(): Long = getValue("collectionId").jsonPrimitive.long.also { check(it > 0) }
    private fun String?.argb(): Int? = this?.takeIf { RGB.matches(it) }?.toIntOrNull(16)?.let { 0xff000000.toInt() or it }

    companion object {
        val shared = AppleAlbumArtRepository(::fetch)

        private const val TAG = "AppleAlbumArt"
        private const val CACHE_SIZE = 64
        private const val SEARCH_LIMIT = 25
        private const val TALL_WIDTH = 900
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
        private val SERVER_DATA = Regex("""<script\b[^>]*\bid=["']serialized-server-data["'][^>]*>""", RegexOption.IGNORE_CASE)
        private val RELEASE_TYPE = Regex("""\s+-\s+(Single|EP)\s*$""", RegexOption.IGNORE_CASE)
        private val RGB = Regex("[0-9a-fA-F]{6}")

        // Apple's conventional media suffix is optional. Keep edition words
        // and meaningful '+' markers, unlike catalogue-wide title matching.
        private fun releaseKey(title: String): String = title.replace(RELEASE_TYPE, "")
            .split('+').joinToString("+", transform = AppleCatalogue::matchKey)

        private suspend fun fetch(url: String): String = suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            val call = Http.transportClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val body = response.use {
                            if (!it.isSuccessful) throw IOException("Apple catalogue HTTP ${it.code}")
                            it.body?.string() ?: throw IOException("Empty Apple catalogue response")
                        }
                        continuation.resume(body)
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
    }
}
