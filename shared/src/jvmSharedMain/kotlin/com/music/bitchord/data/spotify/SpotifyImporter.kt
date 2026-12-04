package com.music.bitchord.data.spotify

import com.music.bitchord.data.Http
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.concurrent.atomic.AtomicInteger

/**
 * What looking for a Spotify track's YouTube Music counterpart came to.
 *
 * Three answers rather than a nullable song, because "found something" hides
 * two very different things. When [TrackMatcher] refuses every row the search
 * returned, the first row is still taken, since a track that plays beats one
 * that doesn't; but that row is a guess (a cover, a karaoke take, another song
 * with the same name) and is labelled as one so it can be reviewed, instead of
 * reading exactly like a match the matcher vouched for.
 */
sealed interface SpotifyMatchOutcome {
    /** The song to play, or null when there is none. */
    val song: Song?

    /** [TrackMatcher] accepted [song] as the same recording. */
    data class Confident(override val song: Song) : SpotifyMatchOutcome

    /** The matcher accepted nothing; [song] is the search's first usable row. */
    data class Guessed(override val song: Song) : SpotifyMatchOutcome

    /** The search returned nothing to play. */
    data object Missing : SpotifyMatchOutcome {
        override val song: Song? get() = null
    }
}

object SpotifyImporter {

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** A Spotify playlist id is 22 base-62 characters. */
    private val PLAYLIST_ID = Regex("""[A-Za-z0-9]{22}""")

    private fun isSpotifyHost(host: String) =
        host == "spotify.com" || host.endsWith(".spotify.com")

    /** Parses a raw user string or link into a Spotify playlist ID if valid. */
    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("spotify:playlist:")) {
            val id = trimmed.removePrefix("spotify:playlist:").substringBefore("?").substringBefore("/")
            return id.takeIf { PLAYLIST_ID.matches(it) }
        }

        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        if (!isSpotifyHost(uri.host?.lowercase().orEmpty())) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        val playlistIdx = segments.indexOf("playlist")
        if (playlistIdx == -1 || playlistIdx + 1 >= segments.size) return null
        return segments[playlistIdx + 1].takeIf { PLAYLIST_ID.matches(it) }
    }

    /**
     * Fetches public Spotify playlist details from Spotify's embed endpoint.
     */
    suspend fun fetchPlaylistTracks(playlistId: String): Pair<String, List<SpotifyTrack>> =
        withContext(Dispatchers.IO) {
            val url = "https://open.spotify.com/embed/playlist/$playlistId"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()

            val html = Http.client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful || body.isBlank()) {
                    error("Failed to load Spotify playlist (HTTP ${response.code})")
                }
                body
            }

            // Extract <script id="__NEXT_DATA__" type="application/json">...</script>
            val scriptRegex = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            val match = scriptRegex.find(html)
                ?: error("Could not parse Spotify playlist metadata. Make sure the playlist is public.")

            val jsonString = match.groupValues[1]
            val root = json.parseToJsonElement(jsonString).jsonObject

            val props = root["props"]?.jsonObject
                ?.get("pageProps")?.jsonObject
            val stateData = props?.get("state")?.jsonObject
                ?.get("data")?.jsonObject
                ?.get("entity")?.jsonObject
                ?: props?.get("entity")?.jsonObject
                ?: error("Spotify playlist entity missing or private")

            val playlistTitle = stateData["name"]?.jsonPrimitive?.content
                ?: stateData["title"]?.jsonPrimitive?.content
                ?: "Imported Spotify Playlist"

            val tracks = parseEmbedTracks(stateData).toMutableList()

            if (tracks.isEmpty()) {
                error("No tracks found in public Spotify playlist.")
            }

            // The embed page stops at its first 100 tracks. The web player's
            // own query, with the anonymous token the embed hands out, pages
            // through the rest; if it refuses, the 100 already read stand.
            if (tracks.size >= EMBED_TRACK_LIMIT) {
                val token = props?.get("state")?.jsonObject
                    ?.get("settings")?.jsonObject
                    ?.get("session")?.jsonObject
                    ?.get("accessToken")?.jsonPrimitive?.content
                if (token != null) {
                    runCatching { fetchRemainingTracks(playlistId, token, tracks.size) }
                        .getOrNull()
                        ?.let { tracks.addAll(it) }
                }
            }

            Pair(playlistTitle, tracks)
        }

    /**
     * The tracks an embed page's playlist entity lists, in order.
     *
     * The current page writes `uri`, `title`, `subtitle` (the artists, already
     * joined) and a millisecond `duration`; older pages wrote `name` and an
     * `artists` array, which are still read. Neither names the album.
     */
    internal fun parseEmbedTracks(entity: JsonObject): List<SpotifyTrack> {
        val list = entity["trackList"]?.jsonArray
            ?: entity["tracks"]?.jsonArray
            ?: JsonArray(emptyList())
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = (obj.text("title") ?: obj.text("name"))?.trim()
            if (title.isNullOrEmpty()) return@mapNotNull null
            val artist = obj.text("subtitle")
                ?: (obj["artists"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("name") }
                    ?.joinToString(", ")
                ?: ""
            SpotifyTrack(
                id = obj.text("uri")?.substringAfterLast(':').orEmpty(),
                title = title,
                artist = artist.trim(),
                album = null,
                durationMs = obj.text("duration")?.toIntOrNull() ?: 0,
                imageUrl = null,
            )
        }
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

    /** What [TrackMatcher] is told about [track]: everything Spotify said that it can use. */
    internal fun targetOf(track: SpotifyTrack) = TrackMatcher.Target(
        title = track.title,
        artist = track.artist,
        durationSec = track.durationMs.takeIf { it > 0 }?.div(1000),
        album = track.album,
    )

    /** A language worth adding to the search, or null for the import dialog's no-filter choices. */
    internal fun cleanLanguage(language: String?): String? =
        language?.trim()?.takeIf {
            it.isNotEmpty() &&
                !it.equals("No Preference", ignoreCase = true) &&
                !it.equals("Multilingual", ignoreCase = true)
        }

    private val KNOWN_LANGUAGES = listOf(
        "Tamil", "Telugu", "Kannada", "Malayalam", "Hindi",
        "English", "Punjabi", "Marathi", "Bengali", "Bhojpuri", "Gujarati",
    )

    /**
     * Which of [candidates] (search rows, in the search's order) stands for
     * [target], and how sure that is.
     *
     * The choice is the one this importer always made: the matcher's best,
     * else the first row; with a [language], rows labelled as another language
     * are passed over first. What is new is only the label: a pick the matcher
     * did not accept is [SpotifyMatchOutcome.Guessed].
     */
    internal fun pickMatch(
        candidates: List<Song>,
        target: TrackMatcher.Target,
        language: String?,
    ): SpotifyMatchOutcome {
        val lang = cleanLanguage(language)
        val bestMatch = TrackMatcher.best(candidates, target) ?: candidates.firstOrNull()
        val chosen = if (lang != null && candidates.isNotEmpty()) {
            val conflicting = KNOWN_LANGUAGES.filter { !it.equals(lang, ignoreCase = true) }
            val nonConflicting = candidates.filter { candidate ->
                val meta = "${candidate.title} ${candidate.artist} ${candidate.albumName.orEmpty()}".lowercase()
                conflicting.none {
                    val l = it.lowercase()
                    meta.contains("($l)") || meta.contains("$l version") || meta.contains("$l song")
                }
            }
            TrackMatcher.best(nonConflicting, target)
                ?: nonConflicting.firstOrNull()
                ?: bestMatch
        } else {
            bestMatch
        }
        return when {
            chosen == null -> SpotifyMatchOutcome.Missing
            TrackMatcher.score(chosen, target) != null -> SpotifyMatchOutcome.Confident(chosen)
            else -> SpotifyMatchOutcome.Guessed(chosen)
        }
    }

    /**
     * Searches YouTube Music for [track] and labels what it found; see
     * [pickMatch]. A failed search is [SpotifyMatchOutcome.Missing], the same
     * as an empty one: either way there is nothing to play.
     */
    suspend fun match(track: SpotifyTrack, language: String? = null): SpotifyMatchOutcome {
        val query = listOfNotNull(track.title, track.artist, cleanLanguage(language))
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val candidates = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
            ?.filterIsInstance<SearchResult.Track>()
            ?.map { it.song }
            .orEmpty()
        return pickMatch(candidates, targetOf(track), language)
    }

    /** Tracks the embed page lists before it cuts off. */
    private const val EMBED_TRACK_LIMIT = 100
    private const val PAGE_SIZE = 100
    private const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
    private const val FETCH_PLAYLIST_HASH = "19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d"

    /** Tracks from [start] to the end of the playlist, a page at a time. */
    private fun fetchRemainingTracks(
        playlistId: String,
        token: String,
        start: Int,
    ): List<SpotifyTrack> {
        val out = mutableListOf<SpotifyTrack>()
        var offset = start
        while (true) {
            val variables = """{"uri":"spotify:playlist:$playlistId","offset":$offset,"limit":$PAGE_SIZE,"enableWatchFeedEntrypoint":false}"""
            val extensions = """{"persistedQuery":{"version":1,"sha256Hash":"$FETCH_PLAYLIST_HASH"}}"""
            val url = PATHFINDER_URL.toHttpUrl().newBuilder()
                .addQueryParameter("operationName", "fetchPlaylist")
                .addQueryParameter("variables", variables)
                .addQueryParameter("extensions", extensions)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Authorization", "Bearer $token")
                .header("App-platform", "WebPlayer")
                .header("Accept", "application/json")
                .build()
            val body = Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                response.body?.string().orEmpty()
            }
            // The same `fetchPlaylist` answer the signed-in library pages
            // through, so the same parser, which keeps each track's id, length
            // and album. A page that won't parse ends the walk; what was
            // already read stands.
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: break
            val (items, total, read) = runCatching { parseTrackPage(root) }.getOrNull() ?: break
            out.addAll(items)
            offset += read
            if (read == 0 || offset >= total) break
        }
        return out
    }

    /**
     * [match] for every one of [tracks], four searches at a time, answered in
     * [tracks]' order. [onProgress] is called once per finished track.
     */
    suspend fun matchAll(
        tracks: List<SpotifyTrack>,
        language: String? = null,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): List<SpotifyMatchOutcome> = coroutineScope {
        val completed = AtomicInteger(0)
        val gate = Semaphore(4)
        tracks.map { track ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    match(track, language).also { onProgress(completed.incrementAndGet(), tracks.size) }
                }
            }
        }.awaitAll()
    }
}
