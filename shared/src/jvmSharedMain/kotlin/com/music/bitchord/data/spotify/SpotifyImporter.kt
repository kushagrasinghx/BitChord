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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.concurrent.atomic.AtomicInteger

/** Single track metadata extracted from a Spotify playlist. */
data class SpotifyImportTrack(
    val title: String,
    val artist: String,
)

/** The result of fetching and resolving a Spotify playlist's tracks. */
data class SpotifyImportResult(
    val title: String,
    val description: String,
    val thumbnailUrl: String?,
    val totalTracks: Int,
    val resolvedVideoIds: List<String>,
    val unmatchedTracks: List<SpotifyImportTrack>,
)

object SpotifyImporter {

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** A Spotify playlist id is 22 base-62 characters. */
    private val PLAYLIST_ID = Regex("""[A-Za-z0-9]{22}""")
    private val TIDAL_UUID = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

    private fun isSpotifyHost(host: String) =
        host == "spotify.com" || host.endsWith(".spotify.com")

    private fun isAppleHost(host: String) =
        host == "music.apple.com" || host.endsWith(".music.apple.com")

    private fun isTidalHost(host: String) =
        host == "tidal.com" || host.endsWith(".tidal.com")

    /**
     * Parses a raw user string or link into a playlist identifier if valid.
     * Supports public Spotify, Apple Music, and Tidal playlists.
     */
    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("spotify:playlist:")) {
            val id = trimmed.removePrefix("spotify:playlist:").substringBefore("?").substringBefore("/")
            return id.takeIf { PLAYLIST_ID.matches(it) }
        }

        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme !in setOf("http", "https")) return null
        val host = uri.host?.lowercase().orEmpty()

        if (isSpotifyHost(host)) {
            val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
            val playlistIdx = segments.indexOf("playlist")
            if (playlistIdx == -1 || playlistIdx + 1 >= segments.size) return null
            return segments[playlistIdx + 1].takeIf { PLAYLIST_ID.matches(it) }
        }

        if (isAppleHost(host)) {
            val path = uri.path.orEmpty()
            if ("/playlist/" in path) {
                return "apple:$trimmed"
            }
        }

        if (isTidalHost(host)) {
            val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
            val playlistIdx = segments.indexOfFirst { it == "playlist" || it == "playlists" }
            if (playlistIdx != -1 && playlistIdx + 1 < segments.size) {
                val candidate = segments[playlistIdx + 1].substringBefore("?")
                if (TIDAL_UUID.matches(candidate)) {
                    return "tidal:$candidate"
                }
            }
        }

        return null
    }

    /**
     * Fetches public playlist details (Spotify, Apple Music, or Tidal).
     */
    suspend fun fetchPlaylistTracks(playlistId: String): Pair<String, List<SpotifyImportTrack>> =
        withContext(Dispatchers.IO) {
            when {
                playlistId.startsWith("apple:") -> fetchAppleMusicPlaylist(playlistId.removePrefix("apple:"))
                playlistId.startsWith("tidal:") -> fetchTidalPlaylist(playlistId.removePrefix("tidal:"))
                else -> fetchSpotifyPlaylist(playlistId)
            }
        }

    private fun fetchAppleMusicPlaylist(url: String): Pair<String, List<SpotifyImportTrack>> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        val html = Http.client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) {
                error("Failed to load Apple Music playlist (HTTP ${response.code})")
            }
            body
        }
        val titleMatch = Regex("""<meta property="og:title" content="([^"]+)"""").find(html)
        val playlistTitle = titleMatch?.groupValues?.get(1)?.removeSuffix(" on Apple Music")?.trim()
            ?: "Apple Music Playlist"

        val trackRegex = Regex(""""id":"track-lockup[^"]+","title":"([^"]+)".*?"subtitleLinks":\[\{"title":"([^"]+)"""")
        val tracks = trackRegex.findAll(html).map { match ->
            SpotifyImportTrack(
                title = match.groupValues[1].trim(),
                artist = match.groupValues[2].trim(),
            )
        }.distinct().toList()

        if (tracks.isEmpty()) {
            error("No tracks found in public Apple Music playlist.")
        }
        return Pair(playlistTitle, tracks)
    }

    private fun fetchTidalPlaylist(uuid: String): Pair<String, List<SpotifyImportTrack>> {
        val embedUrl = "https://embed.tidal.com/playlists/$uuid"
        val request = Request.Builder()
            .url(embedUrl)
            .header("User-Agent", USER_AGENT)
            .build()
        val html = Http.client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) {
                error("Failed to load Tidal playlist (HTTP ${response.code})")
            }
            body
        }

        val jsonRegex = Regex("""window\.tidalMediaSessionMetadata\s*=\s*(\{.*?\});""", RegexOption.DOT_MATCHES_ALL)
        val match = jsonRegex.find(html) ?: error("Could not parse Tidal playlist metadata. Make sure the playlist is public.")
        val root = json.parseToJsonElement(match.groupValues[1]).jsonObject

        val tracks = mutableListOf<SpotifyImportTrack>()
        for ((_, value) in root) {
            val item = value.jsonObject
            val title = item["title"]?.jsonPrimitive?.content?.trim().orEmpty()
            val artist = item["artist"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (title.isNotEmpty()) {
                tracks.add(SpotifyImportTrack(title = title, artist = artist))
            }
        }

        if (tracks.isEmpty()) {
            error("No tracks found in public Tidal playlist.")
        }

        val title = runCatching {
            val browseReq = Request.Builder()
                .url("https://tidal.com/browse/playlist/$uuid")
                .header("User-Agent", USER_AGENT)
                .build()
            Http.client.newCall(browseReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                Regex("""<meta property="og:title" content="([^"]+)"""").find(body)?.groupValues?.get(1)
            }
        }.getOrNull() ?: "Tidal Playlist"

        return Pair(title, tracks)
    }

    /**
     * Fetches public Spotify playlist details from Spotify's embed endpoint.
     */
    private fun fetchSpotifyPlaylist(playlistId: String): Pair<String, List<SpotifyImportTrack>> {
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

            val trackListJson = stateData["trackList"]?.jsonArray
                ?: stateData["tracks"]?.jsonArray
                ?: JsonArray(emptyList())

            val tracks = mutableListOf<SpotifyImportTrack>()
            for (element in trackListJson) {
                val obj = element.jsonObject
                val title = obj["title"]?.jsonPrimitive?.content
                    ?: obj["name"]?.jsonPrimitive?.content
                    ?: continue
                val subtitle = obj["subtitle"]?.jsonPrimitive?.content
                    ?: obj["artists"]?.jsonArray?.joinToString(", ") {
                        it.jsonObject["name"]?.jsonPrimitive?.content.orEmpty()
                    }
                    ?: ""
                if (title.isNotBlank()) {
                    tracks.add(SpotifyImportTrack(title = title.trim(), artist = subtitle.trim()))
                }
            }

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

            return Pair(playlistTitle, tracks)
        }

    /**
     * The YouTube Music song that is [track], or null if there is none: the
     * best candidate by title, artist, length and album, and failing that the
     * search's first hit.
     */
    suspend fun matchTrack(track: SpotifyTrack): Song? {
        val query = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        val candidates = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
            ?.filterIsInstance<SearchResult.Track>()
            ?.map { it.song }
            .orEmpty()
        return TrackMatcher.best(
            candidates,
            TrackMatcher.Target(
                title = track.title,
                artist = track.artist,
                durationSec = track.durationMs.takeIf { it > 0 }?.div(1000),
                album = track.album,
            ),
        ) ?: candidates.firstOrNull()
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
    ): List<SpotifyImportTrack> {
        val out = mutableListOf<SpotifyImportTrack>()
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
            val content = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject
                ?.get("playlistV2")?.jsonObject?.get("content")?.jsonObject
                ?: break
            val items = content["items"]?.jsonArray ?: break
            for (item in items) {
                val data = item.jsonObject["itemV2"]?.jsonObject?.get("data")?.jsonObject ?: continue
                val title = data["name"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (title.isEmpty()) continue
                val artist = data["artists"]?.jsonObject?.get("items")?.jsonArray
                    ?.mapNotNull { it.jsonObject["profile"]?.jsonObject?.get("name")?.jsonPrimitive?.content }
                    ?.joinToString(", ")
                    .orEmpty()
                out.add(SpotifyImportTrack(title = title, artist = artist))
            }
            val total = content["totalCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: break
            offset += items.size
            if (items.isEmpty() || offset >= total) break
        }
        return out
    }

    /**
     * Resolves a list of Spotify tracks to full Song objects using Innertube search.
     * Reports real-time progress via [onProgress].
     */
    suspend fun resolveToSongs(
        tracks: List<SpotifyImportTrack>,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Pair<List<Song>, List<SpotifyImportTrack>> = coroutineScope {
        val total = tracks.size
        val completedCount = AtomicInteger(0)
        val semaphore = Semaphore(4) // Bounded concurrency for search queries

        val deferredResults = tracks.map { track ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val query = "${track.title} ${track.artist}".trim()
                    val searchResult = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
                    val matchedSong = searchResult?.filterIsInstance<SearchResult.Track>()
                        ?.firstOrNull()?.song

                    val done = completedCount.incrementAndGet()
                    onProgress(done, total)

                    if (matchedSong != null) {
                        Pair(matchedSong, null)
                    } else {
                        Pair(null, track)
                    }
                }
            }
        }

        val results = deferredResults.awaitAll()
        val songs = results.mapNotNull { it.first }
        val unmatched = results.mapNotNull { it.second }

        Pair(songs, unmatched)
    }
}
