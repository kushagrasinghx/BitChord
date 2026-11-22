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

    private fun isYouTubeHost(host: String) =
        host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"

    /**
     * Parses a raw user string or link into a playlist identifier if valid.
     * Supports public Spotify, YouTube, Apple Music, and Tidal playlists, or raw text lists.
     */
    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        // 1. YouTube list query parameter or raw list ID
        val ytListMatch = Regex("""[?&]list=([a-zA-Z0-9_-]+)""").find(trimmed)
        if (ytListMatch != null) {
            val listId = ytListMatch.groupValues[1]
            return "youtube:$listId"
        }
        if ((trimmed.startsWith("PL") || trimmed.startsWith("VLPL") || trimmed.startsWith("OLAK") || trimmed.startsWith("RDAMPL"))
            && trimmed.length >= 10 && !trimmed.contains(" ") && !trimmed.contains("/")) {
            return "youtube:${trimmed.removePrefix("VL")}"
        }

        // 2. Spotify URIs
        if (trimmed.startsWith("spotify:playlist:")) {
            val id = trimmed.removePrefix("spotify:playlist:").substringBefore("?").substringBefore("/")
            return id.takeIf { PLAYLIST_ID.matches(it) }
        }
        if (trimmed.startsWith("spotify:album:")) {
            val id = trimmed.removePrefix("spotify:album:").substringBefore("?").substringBefore("/")
            return id.takeIf { PLAYLIST_ID.matches(it) }?.let { "spotify_album:$it" }
        }

        val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
        val scheme = uri?.scheme?.lowercase().orEmpty()
        val host = uri?.host?.lowercase().orEmpty()
        val path = uri?.path.orEmpty()

        if (isYouTubeHost(host)) {
            val listId = Regex("""(?:^|&)list=([a-zA-Z0-9_-]+)""").find(uri?.query.orEmpty())?.groupValues?.get(1)
            if (listId != null) return "youtube:$listId"
        }

        if (isSpotifyHost(host)) {
            val segments = path.split('/').filter { it.isNotEmpty() }
            val playlistIdx = segments.indexOf("playlist")
            if (playlistIdx != -1 && playlistIdx + 1 < segments.size) {
                val candidate = segments[playlistIdx + 1].substringBefore("?")
                if (PLAYLIST_ID.matches(candidate)) return candidate
            }
            val albumIdx = segments.indexOf("album")
            if (albumIdx != -1 && albumIdx + 1 < segments.size) {
                val candidate = segments[albumIdx + 1].substringBefore("?")
                if (PLAYLIST_ID.matches(candidate)) return "spotify_album:$candidate"
            }
        }

        if (isAppleHost(host)) {
            if ("/playlist/" in path || "/album/" in path) {
                return "apple:$trimmed"
            }
        }

        if (isTidalHost(host)) {
            val segments = path.split('/').filter { it.isNotEmpty() }
            val playlistIdx = segments.indexOfFirst { it == "playlist" || it == "playlists" || it == "album" }
            if (playlistIdx != -1 && playlistIdx + 1 < segments.size) {
                val candidate = segments[playlistIdx + 1].substringBefore("?")
                if (TIDAL_UUID.matches(candidate) || candidate.all { it.isDigit() }) {
                    return "tidal:$candidate"
                }
            }
        }

        // 3. Raw text tracklist support (multi-line input with " - ")
        val lines = trimmed.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.size >= 2 && lines.any { " - " in it || " – " in it || " — " in it }) {
            return "text:$trimmed"
        }

        return null
    }

    /**
     * Direct resolution for YouTube playlists (preserves exact track IDs and metadata).
     */
    suspend fun fetchYouTubePlaylistDirect(listId: String): Pair<String, List<Song>> =
        withContext(Dispatchers.IO) {
            val cleanId = if (listId.startsWith("VL")) listId else "VL$listId"
            val result = YtMusicRepository.browseSongs(cleanId).getOrThrow()
            val allSongs = mutableListOf<Song>()
            allSongs.addAll(result.songs)
            var continuation = result.continuation
            var iterations = 0
            while (continuation != null && allSongs.size < 600 && iterations < 8) {
                val next = YtMusicRepository.moreSongs(continuation).getOrNull() ?: break
                allSongs.addAll(next.songs)
                continuation = next.continuation
                iterations++
            }
            val title = result.header?.title?.takeIf { it.isNotBlank() } ?: "YouTube Playlist"
            Pair(title, allSongs)
        }

    /**
     * Fetches public playlist details (Spotify, YouTube, Apple Music, Tidal, or raw text).
     */
    suspend fun fetchPlaylistTracks(playlistId: String): Pair<String, List<SpotifyImportTrack>> =
        withContext(Dispatchers.IO) {
            when {
                playlistId.startsWith("youtube:") -> {
                    val (title, songs) = fetchYouTubePlaylistDirect(playlistId.removePrefix("youtube:"))
                    Pair(title, songs.map { SpotifyImportTrack(title = it.title, artist = it.artist) })
                }
                playlistId.startsWith("apple:") -> fetchAppleMusicPlaylist(playlistId.removePrefix("apple:"))
                playlistId.startsWith("tidal:") -> fetchTidalPlaylist(playlistId.removePrefix("tidal:"))
                playlistId.startsWith("spotify_album:") -> fetchSpotifyAlbum(playlistId.removePrefix("spotify_album:"))
                playlistId.startsWith("text:") -> fetchTextPlaylist(playlistId.removePrefix("text:"))
                else -> fetchSpotifyPlaylist(playlistId)
            }
        }

    private fun fetchTextPlaylist(rawText: String): Pair<String, List<SpotifyImportTrack>> {
        val tracks = mutableListOf<SpotifyImportTrack>()
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotBlank() }
        for (line in lines) {
            val cleaned = line.replaceFirst(Regex("""^\d+[\.\)\-]\s*"""), "") // Remove track numbers like "1. " or "1) "
            val delimiter = when {
                " - " in cleaned -> " - "
                " – " in cleaned -> " – "
                " — " in cleaned -> " — "
                "\t" in cleaned -> "\t"
                "," in cleaned -> ","
                else -> null
            }
            if (delimiter != null) {
                val parts = cleaned.split(delimiter, limit = 2)
                val part0 = parts[0].trim()
                val part1 = parts.getOrNull(1)?.trim().orEmpty()
                if (part0.isNotEmpty()) {
                    tracks.add(SpotifyImportTrack(title = part0, artist = part1))
                }
            } else if (cleaned.isNotEmpty()) {
                tracks.add(SpotifyImportTrack(title = cleaned, artist = ""))
            }
        }
        if (tracks.isEmpty()) error("No valid song lines found in pasted text.")
        return Pair("Imported Tracklist", tracks)
    }

    private fun fetchSpotifyAlbum(albumId: String): Pair<String, List<SpotifyImportTrack>> {
        val url = "https://open.spotify.com/embed/album/$albumId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        val html = Http.client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) {
                error("Failed to load Spotify album (HTTP ${response.code})")
            }
            body
        }

        val scriptRegex = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        val match = scriptRegex.find(html) ?: error("Could not parse Spotify album metadata.")
        val root = json.parseToJsonElement(match.groupValues[1]).jsonObject
        val props = root["props"]?.jsonObject?.get("pageProps")?.jsonObject
        val stateData = props?.get("state")?.jsonObject?.get("data")?.jsonObject?.get("entity")?.jsonObject
            ?: props?.get("entity")?.jsonObject
            ?: error("Spotify album entity missing")

        val albumTitle = stateData["name"]?.jsonPrimitive?.content ?: "Spotify Album"
        val trackListJson = stateData["trackList"]?.jsonArray
            ?: stateData["tracks"]?.jsonArray
            ?: JsonArray(emptyList())

        val tracks = mutableListOf<SpotifyImportTrack>()
        for (element in trackListJson) {
            val obj = element.jsonObject
            val title = obj["title"]?.jsonPrimitive?.content ?: obj["name"]?.jsonPrimitive?.content ?: continue
            val subtitle = obj["subtitle"]?.jsonPrimitive?.content
                ?: obj["artists"]?.jsonArray?.joinToString(", ") { it.jsonObject["name"]?.jsonPrimitive?.content.orEmpty() }
                ?: ""
            if (title.isNotBlank()) {
                tracks.add(SpotifyImportTrack(title = title.trim(), artist = subtitle.trim()))
            }
        }
        if (tracks.isEmpty()) error("No tracks found in public Spotify album.")
        return Pair(albumTitle, tracks)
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

        // 1. Try parsing JSON-LD structured data first
        val jsonLdRegex = Regex("""<script type="application/ld\+json"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        val jsonLdMatch = jsonLdRegex.find(html)
        if (jsonLdMatch != null) {
            val jsonText = jsonLdMatch.groupValues[1].trim()
            val parsed = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull()
            if (parsed != null) {
                val title = parsed["name"]?.jsonPrimitive?.content?.removeSuffix(" on Apple Music")?.trim()
                    ?: "Apple Music Playlist"
                val trackElements = parsed["tracks"]?.jsonArray ?: parsed["track"]?.jsonArray
                if (trackElements != null && trackElements.isNotEmpty()) {
                    val tracks = trackElements.mapNotNull { elem ->
                        val obj = elem.jsonObject
                        val name = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
                        val artist = obj["byArtist"]?.jsonArray?.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.content?.trim()
                            ?: obj["byArtist"]?.jsonObject?.get("name")?.jsonPrimitive?.content?.trim().orEmpty()
                        if (name.isNotEmpty()) SpotifyImportTrack(title = name, artist = artist) else null
                    }
                    if (tracks.isNotEmpty()) return Pair(title, tracks)
                }
            }
        }

        // 2. Fallback to OpenGraph title and regex lockup
        val titleMatch = Regex("""<meta property="og:title" content="([^"]+)"""").find(html)
        val playlistTitle = titleMatch?.groupValues?.get(1)?.removeSuffix(" on Apple Music")?.trim()
            ?: "Apple Music Playlist"

        val trackRegex = Regex(""""id":"track-lockup[^"]+","title":"([^"]+)".*?"subtitleLinks":\[\{"title":"([^"]+)"""")
        var tracks = trackRegex.findAll(html).map { match ->
            SpotifyImportTrack(
                title = match.groupValues[1].trim(),
                artist = match.groupValues[2].trim(),
            )
        }.distinct().toList()

        if (tracks.isEmpty()) {
            val fallbackRegex = Regex(""""title":"([^"]+)","duration":\d+,"contentRatings":\[\],"artistName":"([^"]+)"""")
            tracks = fallbackRegex.findAll(html).map { match ->
                SpotifyImportTrack(title = match.groupValues[1].trim(), artist = match.groupValues[2].trim())
            }.distinct().toList()
        }

        if (tracks.isEmpty()) {
            error("No tracks found in public Apple Music playlist or album.")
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
     * Optionally filters or prioritizes matches by specified [language].
     * Reports real-time progress via [onProgress].
     */
    suspend fun resolveToSongs(
        tracks: List<SpotifyImportTrack>,
        language: String? = null,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): Pair<List<Song>, List<SpotifyImportTrack>> = coroutineScope {
        val total = tracks.size
        val completedCount = AtomicInteger(0)
        val semaphore = Semaphore(4) // Bounded concurrency for search queries

        val cleanLang = language?.trim()?.takeIf {
            !it.equals("No Preference", ignoreCase = true) &&
            !it.equals("Multilingual", ignoreCase = true) &&
            it.isNotBlank()
        }

        val knownLanguages = listOf(
            "Tamil", "Telugu", "Kannada", "Malayalam", "Hindi",
            "English", "Punjabi", "Marathi", "Bengali", "Bhojpuri", "Gujarati"
        )

        val deferredResults = tracks.map { track ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val query = if (cleanLang != null) {
                        "${track.title} ${track.artist} $cleanLang".trim()
                    } else {
                        "${track.title} ${track.artist}".trim()
                    }

                    val searchResult = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
                    val candidates = searchResult?.filterIsInstance<SearchResult.Track>()?.map { it.song }.orEmpty()

                    val target = TrackMatcher.Target(
                        title = track.title,
                        artist = track.artist,
                    )
                    val bestMatch = TrackMatcher.best(candidates, target) ?: candidates.firstOrNull()

                    val matchedSong = if (cleanLang != null && candidates.isNotEmpty()) {
                        val conflictingLangs = knownLanguages.filter { !it.equals(cleanLang, ignoreCase = true) }
                        val nonConflictingCandidates = candidates.filter { candidate ->
                            val meta = "${candidate.title} ${candidate.artist} ${candidate.albumName.orEmpty()}".lowercase()
                            !conflictingLangs.any {
                                meta.contains("(${it.lowercase()})") ||
                                meta.contains("${it.lowercase()} version") ||
                                meta.contains("${it.lowercase()} song")
                            }
                        }
                        TrackMatcher.best(nonConflictingCandidates, target)
                            ?: nonConflictingCandidates.firstOrNull()
                            ?: bestMatch
                    } else {
                        bestMatch
                    }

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
