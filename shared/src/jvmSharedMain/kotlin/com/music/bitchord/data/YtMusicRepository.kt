package com.music.bitchord.data

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.model.AccountChannel
import com.music.bitchord.data.model.isExactArtistMatch
import com.music.bitchord.data.model.normalizedArtistName
import com.music.bitchord.data.model.ArtistPage
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeFeed
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.KeyedMix
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.playlistMoves
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.shelfLayoutFor
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongMenu
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.VersionTimeMap
import com.music.bitchord.data.model.WatchTarget
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Suspend API over Innertube. Every call returns a Result so the UI can show a real error. */
object YtMusicRepository {

    private const val TAG = "BitChord"

    /** How long the official pairing may hold a version switch before search answers. */
    private const val OFFICIAL_PAIR_TIMEOUT_MS = 4_000L

    /** Grace for a higher-priority version search to beat one that already matched. */
    private const val VERSION_SEARCH_GRACE_MS = 300L
    private val moodGenreShelfCache = ConcurrentHashMap<String, List<HomeShelf>>()
    // Includes unchanged video fallbacks as well as successful matches. The
    // queue prefetcher asks before a track becomes current; remembering its
    // answer makes the eventual player switch use the exact rendition whose
    // bytes were warmed, without repeating a 10–30 second catalogue search.
    private val audioVersionCache = ConcurrentHashMap<String, Song>()
    // Cache for video version lookups from audio tracks. A miss lives in
    // [videoVersionMisses]: a ConcurrentHashMap cannot hold the null this
    // cache used to store, and putting one threw instead of remembering.
    private val videoVersionCache = ConcurrentHashMap<String, Song>()

    // Tracks proved to BE their own official video (Attention arrived
    // mislabelled as audio; no distinct twin exists). Kept apart from
    // [videoVersionCache], whose same-id entries are filtered out as the
    // old Starboy bug — a self entry here is certified, not accidental.
    private val selfVideoCache = ConcurrentHashMap<String, Song>()

    /** The certified self-video for [videoId], when the track is its own official video. */
    fun cachedSelfVideo(videoId: String): Song? = selfVideoCache[videoId]
    private val videoVersionMisses = ConcurrentHashMap<String, Long>()

    // An artist's own Videos-shelf listing (paged out in full), by artist
    // browse id, for the official-video resolve below. Only a non-empty
    // listing is kept: an empty/failed read says nothing about the artist
    // and must not answer for the rest of the session.
    private val artistVideoCache = ConcurrentHashMap<String, List<Song>>()

    // When an artist page last answered with no video listing, so a
    // transient-failure retry loop does not refetch the page per attempt.
    private val artistVideoMissAt = ConcurrentHashMap<String, Long>()

    /** Artist shelves (Videos especially) can page well past the library cap. */
    private const val ARTIST_SHELF_MAX_PAGES = 25

    /** Bound on consulting the artist's video list during a video resolve. */
    private const val ARTIST_VIDEO_TIMEOUT_MS = 12_000L

    // Tracks whose last video resolve failed transiently (searchFailed:
    // extractor / PO-token / network hiccup) rather than answering "no
    // video". Callers must not settle these as missing — the official
    // video may plainly exist (Attention) — and a later warm/tap retries.
    private val videoResolveTransient = ConcurrentHashMap.newKeySet<String>()

    /** True when [videoId]'s last video resolve failed transiently, not definitively. */
    fun videoResolveWasTransient(videoId: String): Boolean = videoId in videoResolveTransient

    /**
     * A "no video" verdict expires. It used to live for the whole session:
     * the automatic prefetch a moment into the track searched once, the
     * strict matcher said no (or the official pairing was unavailable
     * signed-out), and every later Convert tap answered "not available"
     * instantly without ever asking again — even when the official video
     * plainly exists. Ten minutes, and an explicit tap retries at once.
     */
    private const val VIDEO_MISS_TTL_MS = 10 * 60 * 1000L

    /** Bounded retries when a video resolve fails transiently (searchFailed). */
    private const val VIDEO_RESOLVE_ATTEMPTS = 3
    private const val VIDEO_RESOLVE_BACKOFF_MS = 900L

    private fun videoMissFresh(videoId: String): Boolean {
        val at = videoVersionMisses[videoId] ?: return false
        if (System.currentTimeMillis() - at > VIDEO_MISS_TTL_MS) {
            videoVersionMisses.remove(videoId)
            return false
        }
        return true
    }

    // Version lookups already running, by source id. The convert prefetch
    // starts one a second into the track and the tap that asks for the video
    // used to start a second, identical one beside it — official pairing,
    // searches and all — and wait on its own copy. Joining the running
    // lookup instead is most of what makes the tap feel instant when the
    // prefetch is still in flight. The work lives in its own scope so one
    // caller giving up (a track change cancelling the prefetch, a timeout
    // around the tap) does not kill it for the other.
    private val versionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val videoVersionInFlight = ConcurrentHashMap<String, Deferred<Song?>>()
    private val audioVersionInFlight = ConcurrentHashMap<String, Deferred<Song>>()

    // (from, to) -> YouTube's own alignment between two versions, kept for
    // both directions so switching back lines up without asking again.
    private val versionTimeMaps = ConcurrentHashMap<Pair<String, String>, VersionTimeMap>()

    fun cachedAudioVersion(videoId: String): Song? = audioVersionCache[videoId]
    fun cachedVideoVersion(videoId: String): Song? =
        videoVersionCache[videoId]?.takeIf { it.videoId != videoId }

    /** Switching [audioId] back to video returns to [video], the row it was converted from. */
    fun rememberVideoVersion(audioId: String, video: Song) {
        videoVersionCache[audioId] = video
        videoVersionMisses.remove(audioId)
        videoResolveTransient.remove(audioId)
    }

    /**
     * How a position in [fromId] maps into [toId], when YouTube Music paired
     * the two itself and said how they line up. Null for a pair found by
     * search, which still has to be measured.
     */
    fun versionTimeMap(fromId: String, toId: String): VersionTimeMap? = versionTimeMaps[fromId to toId]

    /**
     * The core personalised feed. It stays deliberately independent from the
     * optional shelves below: callers can paint this response immediately,
     * rather than making the Play page wait for every supplementary endpoint.
     *
     * FEmusic_home's own continuation token comes back, for [moreHome] —
     * signed in, it keeps paging into mood mixes and more personalised
     * shelves the same way the official app does as you scroll; signed out
     * it's empty and there's nothing more to fetch.
     */
    suspend fun home(): Result<HomeFeed> = call("home") {
        val home = Innertube.browse("FEmusic_home")
        HomeFeed(InnertubeParser.parseHome(home), InnertubeParser.continuationToken(home))
    }

    /** Recently played is rendered independently, at the top of the Play page. */
    suspend fun homeRecentlyPlayed(): Result<HomeShelf?> = call("home:recent") { recentlyPlayed() }

    /** Extra Play shelves are independently fetchable so each can appear as soon as it arrives. */
    suspend fun homeSupplement(browseId: String): Result<List<HomeShelf>> = call("home:$browseId") {
        shelvesOf(browseId)
    }

    val HOME_SUPPLEMENT_BROWSE_IDS = listOf(
        "FEmusic_new_releases",
        "FEmusic_explore",
    )

    /**
     * More Home shelves past [home]'s first page, following FEmusic_home's
     * own continuation — the lever the official app pulls as you scroll
     * rather than a fixed one-shot page. "Recently played" and
     * FEmusic_new_releases are one-shot and don't participate.
     */
    suspend fun moreHome(token: String): Result<HomeFeed> = call("home:more") {
        val response = Innertube.browseContinuation(token)
        HomeFeed(
            shelves = InnertubeParser.parseHomeContinuation(response),
            continuation = InnertubeParser.continuationToken(response),
        )
    }

    /**
     * The lead shelf: the account's listening history, newest first.
     *
     * YouTube's home already carries a "Listen again", but it ranks by how
     * *often* something has been played rather than how recently — so it keeps
     * leading with last month's favourites for days after a change of mood,
     * which reads as the feed being broken. The history feed reflects a play
     * the moment it's registered, so it's what the top of the page is built
     * from. YouTube's own shelf stays below, where its ranking is a feature.
     *
     * Signed-in only; there is no history to read as a guest.
     */
    private suspend fun recentlyPlayed(): HomeShelf? {
        val ytSongs = if (Innertube.cookie != null) {
            runCatching { fetchHistory() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val allSongs = ytSongs.distinctBy { it.videoId }.take(RECENT_LIMIT)
        if (allSongs.isEmpty()) return null
        return HomeShelf(
            title = RECENT_TITLE,
            items = allSongs.map {
                ShelfItem(
                    title = it.title,
                    subtitle = it.artist,
                    thumbnailUrl = it.thumbnailUrl,
                    videoId = it.videoId,
                    browseId = null,
                )
            },
        )
    }

    /**
     * The raw fetch behind both [recentlyPlayed] and [history]: the account's
     * listening history, newest first, one row per play collapsed to one row
     * per track.
     *
     * A track played three times today is three rows in the feed — what that
     * dedupe costs is the times, which is fine for "what you have been
     * listening to" but would matter for a log. YouTube's own page groups them
     * under Today and Yesterday headings that the shelf parser doesn't carry
     * through either.
     */
    private suspend fun fetchHistory(): List<Song> = historyLock.withLock {
        val cookie = Innertube.cookie
        // Recents and Top Picks both want the history the moment Home opens;
        // whichever asks second waits for the first and shares its answer
        // instead of sending the same request again.
        historyMemo?.takeIf { it.cookie == cookie && System.currentTimeMillis() - it.at < HISTORY_SHARE_MS }
            ?.let { return@withLock it.songs }
        InnertubeParser.collectSongsDeep(Innertube.browse(HISTORY)).distinctBy { it.videoId }
            .also { historyMemo = HistoryMemo(cookie, System.currentTimeMillis(), it) }
    }

    private val historyLock = Mutex()

    /** Two requests for the history this close together are the same request. */
    private const val HISTORY_SHARE_MS = 5_000L

    /**
     * The account's listening history, in the order YouTube Music keeps it.
     *
     * The same feed [recentlyPlayed] reads, without the truncation: that one is
     * a shelf on the home page and stops at [RECENT_LIMIT] so it stays a shelf,
     * whereas this is the page you open when twenty is not enough.
     */
    suspend fun history(): Result<List<Song>> = call("history") { fetchHistory() }

    /** Account listening history for the Recents feed. */
    suspend fun recents(): Result<List<Song>> = call("recents") {
        if (Innertube.cookie != null) {
            val history = runCatching { fetchHistory() }.getOrDefault(emptyList())
            if (history.isNotEmpty()) return@call history
        }
        emptyList()
    }

    /** Removes a track from the account's listening history via its feedback token. */
    suspend fun removeFromHistory(token: String): Result<Unit> = call("removeFromHistory") {
        Innertube.sendFeedback(token)
    }

    /** Invalidates the in-memory history cache so the next load fetches fresh data. */
    fun invalidateHistoryCache() {
        historyMemo = null
    }

    /**
     * Recommended discovery tracks for Quick Picks, strictly excluding listening history and recents.
     */
    suspend fun quickPicks(excludeSongIds: Set<String> = emptySet()): Result<List<Song>> =
        quickPicksUnfiltered(excludeSongIds).map { picks -> com.music.bitchord.data.aifilter.AiSongs.keep(picks) { it.videoId } }

    private suspend fun quickPicksUnfiltered(excludeSongIds: Set<String>): Result<List<Song>> = call("quickPicks") {
        val homeRaw = runCatching { Innertube.browse("FEmusic_home") }.getOrNull()
        val shelves = if (homeRaw != null) InnertubeParser.parseHome(homeRaw) else emptyList()

        // 1. Direct "Quick picks" or "Mix" or "Recommendations" shelf
        val qpShelf = shelves.firstOrNull {
            it.title.contains("quick", ignoreCase = true) ||
                it.title.contains("pick", ignoreCase = true) ||
                it.title.contains("mix", ignoreCase = true) ||
                it.title.contains("recommend", ignoreCase = true)
        }
        val qpSongs = qpShelf?.items?.mapNotNull { item ->
            item.videoId?.takeUnless { it in excludeSongIds }?.let { vid ->
                Song(
                    videoId = vid,
                    title = item.title,
                    artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                    thumbnailUrl = item.thumbnailUrl,
                )
            }
        }.orEmpty()
        if (qpSongs.isNotEmpty()) return@call qpSongs

        // 2. All shelves on Home (excluding shelves mentioning recent/history, and skipping top shelf if multiple exist)
        val candidateShelves = if (shelves.size > 1) {
            shelves.drop(1).filterNot {
                it.title.contains("recent", ignoreCase = true) ||
                    it.title.contains("history", ignoreCase = true) ||
                    it.title.contains("listen again", ignoreCase = true)
            }
        } else shelves

        val homeShelfSongs = candidateShelves.flatMap { shelf ->
            shelf.items.mapNotNull { item ->
                item.videoId?.takeUnless { it in excludeSongIds }?.let { vid ->
                    Song(
                        videoId = vid,
                        title = item.title,
                        artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                        thumbnailUrl = item.thumbnailUrl,
                    )
                }
            }
        }.distinctBy { it.videoId }

        if (homeShelfSongs.isNotEmpty()) return@call homeShelfSongs

        // 3. Any shelf items on Home that have videoId
        val allHomeTrackSongs = shelves.flatMap { shelf ->
            shelf.items.mapNotNull { item ->
                item.videoId?.let { vid ->
                    Song(
                        videoId = vid,
                        title = item.title,
                        artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                        thumbnailUrl = item.thumbnailUrl,
                    )
                }
            }
        }.distinctBy { it.videoId }

        val uniqueAllHome = allHomeTrackSongs.filterNot { it.videoId in excludeSongIds }
        if (uniqueAllHome.isNotEmpty()) return@call uniqueAllHome

        // 4. Explore / New releases
        val explore = runCatching { shelvesOf("FEmusic_new_releases") }.getOrDefault(emptyList())
        val exploreSongs = explore.flatMap { shelf ->
            shelf.items.mapNotNull { item ->
                item.videoId?.takeUnless { it in excludeSongIds }?.let { vid ->
                    Song(
                        videoId = vid,
                        title = item.title,
                        artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                        thumbnailUrl = item.thumbnailUrl,
                    )
                }
            }
        }.distinctBy { it.videoId }

        if (exploreSongs.isNotEmpty()) return@call exploreSongs

        // 5. Fallback if everything was filtered out
        allHomeTrackSongs.ifEmpty { exploreSongs }
    }

    private const val HISTORY = "FEmusic_history"
    const val RECENT_TITLE = "Recents"

    /** Enough to scroll through, short of turning the shelf into the history page. */
    private const val RECENT_LIMIT = 20

    private suspend fun shelvesOf(browseId: String): List<HomeShelf> =
        InnertubeParser.parseHome(Innertube.browse(browseId))

    /** The server-defined mood and genre categories used by Explore. */
    suspend fun moodAndGenres(): Result<List<MoodGenreSection>> = call("moods-and-genres") {
        InnertubeParser.parseMoodAndGenres(Innertube.browse("FEmusic_moods_and_genres"))
    }

    /**
     * The playlist shelves behind one mood/genre category. This result also
     * supplies its tile artwork, so caching it avoids a second request when a
     * user taps a category whose cover has already appeared.
     */
    suspend fun moodGenreShelves(browseId: String, params: String?): Result<List<HomeShelf>> {
        val key = "$browseId:${params.orEmpty()}"
        moodGenreShelfCache[key]?.let { return Result.success(it) }
        return call("mood-genre:$browseId") {
            InnertubeParser.parseHome(Innertube.browse(browseId, params))
        }.also { result -> result.getOrNull()?.let { moodGenreShelfCache.putIfAbsent(key, it) } }
    }

    /** A category card borrows the first real cover from the playlists it opens. */
    suspend fun moodGenreArtwork(browseId: String, params: String?): Result<String?> =
        moodGenreShelves(browseId, params).map { shelves ->
            shelves.asSequence().flatMap { it.items.asSequence() }
                .mapNotNull(ShelfItem::thumbnailUrl)
                .firstOrNull()
        }

    /** One page of a search response, with the token for its next page if present. */
    data class SearchPage(
        val rows: List<SearchResult>,
        val continuation: String?,
    )

    /**
     * Fetches only the first search page. Publishing it immediately keeps the
     * search responsive; the UI asks [searchContinuation] for later pages as
     * the listener reaches the end of the list.
     */
    suspend fun searchPage(query: String, filter: SearchFilter, anonymous: Boolean = true): Result<SearchPage> =
        call("search:${filter.name}") {
            if (filter == SearchFilter.ALL) {
                // The mixed page can omit the official song entirely
                // ("him & i": top result Me, Myself & I, songs Fyex /
                // Kenke, G-Eazy & Halsey nowhere) — re-ranking rows
                // that never arrived cannot fix that. Ask the Songs
                // catalogue beside it and merge: an exact-title clean
                // song becomes the top result, other exact songs join
                // the song rows, everything else keeps its place.
                coroutineScope {
                    val mixedAsync = async {
                        InnertubeParser.parseSearchPage(
                            Innertube.search(query, filter.params, anonymous),
                            includeVideos = false,
                        )
                    }
                    val songsAsync = async {
                        // Plain catalogue query plus the official-audio
                        // phrasing: the plain Songs page itself led with
                        // sped/slowed uploads for "him and i", so one
                        // query can still omit the official recording.
                        listOf(query, "$query official audio").map { q ->
                            async {
                                runCatching {
                                    InnertubeParser.parseSearchPage(
                                        Innertube.search(
                                            q, SearchFilter.SONGS.params, anonymous,
                                        ),
                                        includeVideos = false,
                                    ).rows
                                }.getOrDefault(emptyList())
                            }
                        }.awaitAll().flatten()
                    }
                    val page = mixedAsync.await()
                    val catalogue = songsAsync.await()
                    val rows = aiClean(page.rows.distinctBy { it.identityKey() })
                    val known = rows.map { it.identityKey() }.toSet()
                    val extra = aiClean(catalogue.distinctBy { it.identityKey() })
                        .filter { it.identityKey() !in known }
                        .filterIsInstance<SearchResult.Track>()
                    SearchPage(
                        rankSearch(promoteExactSong(rows, extra, query), query),
                        page.continuation,
                    )
                }
            } else {
                InnertubeParser.parseSearchPage(
                    Innertube.search(query, filter.params, anonymous),
                    includeVideos = filter == SearchFilter.VIDEOS,
                ).let { page ->
                    SearchPage(rankSearch(aiClean(page.rows.distinctBy { it.identityKey() }), query), page.continuation)
                }
            }
        }

    /**
     * Merge catalogue songs the mixed page omitted. Only exact-title,
     * non-derivative rows are promoted/added — a plain title query
     * means that song, and the official recording of it outranks a
     * different song sharing words and every cover of it. The best
     * exact song takes the top-result slot when the page's own top
     * result is not already that song.
     */
    private fun promoteExactSong(
        rows: List<SearchResult>,
        extra: List<SearchResult.Track>,
        query: String,
    ): List<SearchResult> {
        fun norm(s: String) = s.lowercase().replace("&", " and ")
            .replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        val q = norm(query)
        if (q.isBlank()) return rows
        val derivative = listOf(
            "sped", "slowed", "karaoke", "cover", "tribute", "nightcore",
            "reverb", "8d audio", "lyric", "lyrics", "instrumental",
            "mashup", "parody", "rock version", "remix",
        ).filter { it !in q }
        fun exactClean(song: Song): Boolean {
            if (norm(song.title) != q) return false
            val listing = norm(song.title + " " + song.artist)
            return derivative.none {
                Regex("(^| )" + Regex.escape(it) + "( |$)").containsMatchIn(listing)
            }
        }
        val exactExtra = extra.filter { exactClean(it.song) }
        val exactInRows = rows.filter {
            val song = when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                is SearchResult.Browse -> null
            }
            song != null && exactClean(song)
        }
        // An exact-title cover is still exact: catalogue evidence
        // separates the official recording (album, artist page,
        // full-length runtime, every credited artist linked) from a
        // same-titled upload with none of it (Fyex).
        fun evidence(song: Song): Int {
            var e = 0
            if (!song.albumId.isNullOrBlank() || !song.albumName.isNullOrBlank()) e += 3
            if (!song.artistId.isNullOrBlank()) e += 2
            if (song.artists.size > 1) e += 2
            val secs = song.durationText?.split(":")?.mapNotNull { it.toIntOrNull() }
                ?.fold(0) { acc, part -> acc * 60 + part }
            if (secs != null && secs >= 90) e += 1
            return e
        }
        val best = exactExtra.maxByOrNull { evidence(it.song) }
            ?: return rows + exactExtra
        if (exactInRows.any {
                (it as? SearchResult.TopTrack)?.song?.videoId == best.song.videoId
            }) return rows
        // Exact song already in the rows but buried / not top: lift it.
        val lifted = exactInRows.maxByOrNull {
            evidence(when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                is SearchResult.Browse -> best.song
            })
        }?.takeIf {
            evidence(when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                is SearchResult.Browse -> best.song
            }) >= evidence(best.song)
        }
        val topSong = lifted?.let {
            when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                is SearchResult.Browse -> null
            }
        } ?: best.song
        val rest = rows.filterNot {
            val song = when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                is SearchResult.Browse -> null
            }
            song?.videoId == topSong.videoId
        }
        val otherExact = exactExtra.filter { it.song.videoId != topSong.videoId }
        return listOf(SearchResult.TopTrack(topSong)) + otherExact + rest
    }

    /** Fetches the next page of a search only when the result list needs it. */
    suspend fun searchContinuation(token: String, filter: SearchFilter): Result<SearchPage> = call("search:continuation") {
        InnertubeParser.parseSearchPage(
            Innertube.searchContinuation(token),
            includeVideos = filter == SearchFilter.VIDEOS,
        ).let { page ->
            SearchPage(aiClean(page.rows.distinctBy { it.identityKey() }), page.continuation)
        }
    }

    /**
     * Compatibility helper for callers that need candidates but not a scrolling
     * result screen. Those callers need the first, most relevant page only.
     */
    suspend fun search(query: String, filter: SearchFilter): Result<List<SearchResult>> =
        searchPage(query, filter).map { it.rows }

    private fun SearchResult.identityKey(): String = when (this) {
        is SearchResult.TopTrack -> "v:${song.videoId}"
        is SearchResult.Track -> "v:${song.videoId}"
        is SearchResult.Browse -> "b:${item.browseId}"
    }

    /**
     * Official/original first in search: YouTube's own order put
     * sped/slowed/karaoke uploads above the official song for a plain
     * title query ("him and i" never showed G-Eazy & Halsey until the
     * artist was typed). Stable re-rank only: derivative wording the
     * query itself did not ask for sinks below clean rows, an exact
     * title match rises, everything else keeps YouTube's order.
     */
    private fun rankSearch(rows: List<SearchResult>, query: String): List<SearchResult> {
        fun norm(s: String) = s.lowercase().replace("&", " and ")
            .replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        val q = norm(query)
        val derivative = listOf(
            "sped up", "sped", "slowed", "karaoke", "cover", "tribute",
            "nightcore", "reverb", "8d audio", "lyric video", "lyrics video",
            "instrumental", "mashup", "parody",
        ).filter { it !in q }
        fun penalty(row: SearchResult): Int {
            val song = when (row) {
                is SearchResult.Track -> row.song
                is SearchResult.TopTrack -> row.song
                is SearchResult.Browse -> return if (q.isNotBlank() && norm(row.item.title) == q) -2 else 0
            }
            val listing = norm(song.title + " " + song.artist)
            var p = 0
            if (derivative.any { Regex("(^| )" + Regex.escape(it) + "( |$)").containsMatchIn(listing) }) p += 4
            if (q.isNotBlank() && norm(song.title) == q) p -= if (row is SearchResult.TopTrack) 4 else 2
            else if (q.isNotBlank() && norm(song.title).startsWith(q)) p -= 1
            return p
        }
        return rows.sortedBy { penalty(it) }
    }

    /**
     * What YouTube Music would suggest completing [input] to, for the search
     * field's typeahead. Unfiltered on purpose: a suggestion is a query, and
     * which tab it is then run against is the user's to pick afterwards.
     */
    suspend fun searchSuggestions(input: String): Result<List<String>> =
        call("suggest") {
            InnertubeParser.parseSearchSuggestions(Innertube.searchSuggestions(input))
        }

    /**
     * Live media results for the typeahead phase: tracks, artists and albums
     * so the dropdown can show playable cards alongside text completions.
     *
     * Read from the suggestions endpoint first, signed in, the way YouTube
     * Music's own search box does it. That is the only way to get cards
     * ranked by the account's listening without filing every debounced
     * keystroke in its search history: a signed-in `search` records the
     * query, and an anonymous one answers with what is popular rather than
     * what this listener plays — which is how the cards came to be full of
     * songs the user never listens to.
     *
     * Only when the suggestions carry no cards (some short or odd prefixes)
     * does it fall back to [Innertube.searchTypeahead], the anonymous search,
     * so the dropdown still has something to play.
     */
    suspend fun searchTypeahead(input: String): Result<SearchPage> =
        call("typeahead:$input") {
            val cards = InnertubeParser.parseSearchSuggestionEntities(Innertube.searchSuggestions(input))
                .distinctBy { it.identityKey() }
            if (cards.isNotEmpty()) return@call SearchPage(rankSearch(cards, input), continuation = null)
            InnertubeParser.parseSearchPage(
                Innertube.searchTypeahead(input),
                includeVideos = false,
            ).let { page ->
                SearchPage(rankSearch(page.rows.distinctBy { it.identityKey() }, input), page.continuation)
            }
        }

    /**
     * The catalogue (audio-only) release of a music-video upload: YouTube
     * Music's own pairing when it has one (see [officialVersion]), otherwise
     * a search on the title and artist, taking the closest song match.
     * Called before a video-tagged [Song] ever reaches the queue, so
     * playback, the mini player/notification, and YouTube's own history all
     * see the audio track — never the video upload's title, art or id.
     *
     * Matched through [TrackMatcher] rather than a bare title compare, for
     * the same reason [SourceResolver][com.music.bitchord.data.sources.SourceResolver]
     * does: a query for a niche title can come back with nothing that is
     * really the recording, and taking the first row regardless was landing
     * on a same-language, wrong-song hit — a Telugu folk video resolving to
     * an unrelated devotional track was reported from exactly this path.
     * [TrackMatcher.best] returning null is a normal answer, not a failure to
     * work around.
     *
     * Returns [song] unchanged when it isn't a video, or when nothing better
     * turns up — playing the video's own audio track beats guessing at a
     * substitute. It only runs when asked for: the player's switch, or the
     * music-only setting, never otherwise as part of queueing or playback.
     *
     * "Nothing turned up" is only remembered when the searches actually
     * answered. A search that failed says nothing about the song, and caching
     * it left the track on its video for the rest of the session.
     *
     * [search] already drops video rows from its results (see
     * [InnertubeParser.parseSearch]), so every candidate here is audio-only
     * without a second check.
     */
    suspend fun resolveAudio(song: Song): Song {
        if (!song.isVideo) return song
        audioVersionCache[song.videoId]?.let { return it }
        val running = audioVersionInFlight.computeIfAbsent(song.videoId) {
            versionScope.async { resolveAudioUncached(song) }
        }
        // Removed on completion, not when a caller stops waiting: a
        // cancelled prefetch must not evict the lookup a tap is about to join.
        running.invokeOnCompletion { audioVersionInFlight.remove(song.videoId, running) }
        return running.await()
    }

    private suspend fun resolveAudioUncached(song: Song): Song {
        audioVersionCache[song.videoId]?.let { return it }
        officialVersion(song, wantAudio = true)?.let { audio ->
            audioVersionCache[song.videoId] = audio
            return audio
        }
        val target = TrackMatcher.targetOf(song)
        // Music-video timing is visual timing, not the audio release's
        // timing. The manual switch may therefore use the exact official
        // song/artist match even when the video has a long intro or outro.
        val (match, searchFailed) = searchVersionMatch(
            TrackMatcher.queries(target),
            SearchFilter.SONGS,
        ) { candidates ->
            TrackMatcher.best(candidates, target)
                ?: TrackMatcher.bestOfficialAudioForVideo(candidates, target)
        }
        if (match != null) {
            Log.d(TAG, "audio switch: '${song.title}' -> '${match.title}'")
            audioVersionCache[song.videoId] = match
            return match
        }
        Log.w(TAG, "audio switch: no official song match for '${song.title}' by '${song.artist}'")
        if (!searchFailed) audioVersionCache[song.videoId] = song
        return song
    }

    /**
     * The inverse of [resolveAudio]: finds the video/music-video version of an
     * audio-only track, used when switching back from audio to video.
     * Resolves an audio-only track to its video version.
     *
     * This is the inverse of [resolveAudio] - it finds the music video
     * for a catalogue track. Returns null when no video version is found.
     */
    suspend fun resolveVideo(song: Song, forceRetry: Boolean = false): Song? {
        if (song.isVideo) return null
        selfVideoCache[song.videoId]?.let { return it }
        // An explicit Convert tap is the listener saying "look again":
        // a remembered miss from the silent prefetch must not answer it.
        if (forceRetry) {
            videoVersionMisses.remove(song.videoId)
            artistVideoMissAt.clear()
            // An explicit tap must be able to evict a wrong twin the
            // warm cached (Housewife): provenance is re-checked below
            // instead of the session serving the first answer forever.
            videoVersionCache.remove(song.videoId)
        }
        videoVersionCache[song.videoId]?.takeIf { it.videoId != song.videoId }?.let { return it }
        if (videoMissFresh(song.videoId)) return null
        val running = videoVersionInFlight.computeIfAbsent(song.videoId) {
            versionScope.async { resolveVideoUncached(song) }
        }
        running.invokeOnCompletion { videoVersionInFlight.remove(song.videoId, running) }
        return running.await()
    }

    private suspend fun resolveVideoUncached(song: Song): Song? {
        selfVideoCache[song.videoId]?.let { return it }
        videoVersionCache[song.videoId]?.takeIf { it.videoId != song.videoId }?.let { return it }
        if (videoMissFresh(song.videoId)) return null
        val target = TrackMatcher.targetOf(song)
        // A video can run far past the ordinary drift window on its
        // visual intro alone; the official-video match (exact title and
        // version, shared artist, duration only ranking) is the same
        // contract the audio switch already uses in reverse.
        // Strict official-video matching only: the loose matcher let a
        // third-party cover win on an exact runtime / blank credit while
        // the official video existed (Starboy). Official query first.
        // Official pairing and search race in parallel: pairing first in
        // series cost its full bound before a search even started, which
        // is most of the tap-to-video wait on a cold track. The pairing
        // still wins when it lands within a short grace of a search hit.
        suspend fun attempt(): Pair<Song?, Boolean> = coroutineScope {
            // wavr: YouTube's own pairing is a shortcut, not the answer. When it
            // throws — it can, deep inside the parser — the strict search racing
            // beside it still has a chance, so the throw is logged and swallowed
            // instead of ending the resolve (art-reveal-clip ui100, adapted: the
            // strict official-video search itself is already this branch's).
            val official = async {
                runCatching { officialVersion(song, wantAudio = false) }
                    .onFailure { e ->
                        Log.w(TAG, "version pair threw " + e.javaClass.simpleName + " / " + (e.message ?: "no message") + " @ " + e.stackTrace.take(3).joinToString(" < ") { it.toString() })
                    }
                    .getOrNull()
            }
            // The playing track itself, when the video shelf says it IS a
            // video upload and the strict score agrees: that is the
            // official video mislabelled as audio (Attention), and no
            // distinct twin will ever be found for it. An ATV row never
            // certifies itself (isVideo false — XYZ/Ashke keep hunting
            // their twin), and a distinct twin still outranks self below.
            val searched = async {
                searchVersionMatch(
                    videoQueries(target), SearchFilter.VIDEOS,
                    score = { TrackMatcher.strictVideoScore(it, target) ?: Int.MIN_VALUE },
                ) { candidates ->
                    // The playing upload never certifies itself here: an
                    // exact title/artist self row on the video shelf is
                    // the catalogue audio upload, and accepting it played
                    // its own picture instead of the official MV. Self is
                    // only the OMV-typed check after a distinct miss.
                    TrackMatcher.bestStrictVideo(
                        candidates.filter { it.videoId != song.videoId }, target,
                    )?.copy(isVideo = true)
                }
            }
            // The artist's own Videos shelf runs beside search/pairing,
            // always: a convincing fake scores the full official tier
            // on wording alone (Housewife), so gating the shelf check
            // on a weak search score meant provenance was never asked
            // exactly when it mattered. Cached per artist after first.
            val listedAsync = async {
                runCatching {
                    withTimeoutOrNull(ARTIST_VIDEO_TIMEOUT_MS) {
                        artistListedVideo(song, target)
                    }
                }.getOrNull()
            }
            val found = searched.await()
            val paired = withTimeoutOrNull(if (found.first != null) 400L else OFFICIAL_PAIR_TIMEOUT_MS) {
                official.await()
            }
            // Pairing wins only if it is not a wrong take: YouTube has
            // paired a live-concert cut for Blinding Lights / New Rules
            // while the official music video existed. A live-looking pair
            // falls through to the strict search answer instead.
            // The twin must be a different upload. A pairing/search answer
            // carrying the playing track's own id is the audio row itself
            // (search shelves include it, drift zero, exact credit), and
            // caching it as the video made every later Convert answer
            // "no distinct video" from cache while the menu greyed out.
            val trustedPair = paired?.takeIf {
                it.videoId != song.videoId && TrackMatcher.isPlausibleOfficialVideo(it, target)
            }
            val distinctFound = found.first?.takeIf { it.videoId != song.videoId }
            val pairScore = trustedPair?.let { maxOf(TrackMatcher.strictVideoScore(it, target) ?: 0, 2600) }
            val foundScore = distinctFound?.let { TrackMatcher.strictVideoScore(it, target) }
            TrackLog.d(TAG, "video resolve: pair=${trustedPair?.videoId} score=$pairScore found=${distinctFound?.videoId} score=$foundScore self=none for '${song.title}'", song.videoId)
            val winner: Song?
            val winnerScore: Int?
            val winnerFailed: Boolean
            if (trustedPair != null && (foundScore == null || (pairScore ?: 0) >= foundScore)) {
                winner = trustedPair; winnerScore = pairScore; winnerFailed = false
            } else if (distinctFound != null) {
                winner = distinctFound; winnerScore = foundScore; winnerFailed = found.second
            } else {
                winner = null; winnerScore = null; winnerFailed = found.second
            }
            // Provenance beats wording: a music video on the artist's
            // own Videos shelf outranks any search/pairing winner, an
            // official lyrics video on that shelf outranks a search-only
            // hit (a stranger's lyrics upload in disguise, TIT FOR TAT)
            // but not YouTube's own OMV pairing, and a shelf miss or
            // timeout leaves the search/pairing winner standing.
            val listed = listedAsync.await()
            TrackLog.d(
                TAG,
                "video resolve: listed=${listed?.first?.videoId} " +
                    "lyric=${listed?.second} winner=${winner?.videoId} " +
                    "for '${song.title}'",
                song.videoId,
            )
            when {
                listed != null && !listed.second ->
                    return@coroutineScope listed.first to false
                trustedPair != null && winner === trustedPair ->
                    return@coroutineScope winner to winnerFailed
                listed != null ->
                    return@coroutineScope listed.first to false
                else -> winner to winnerFailed
            }
        }
        // searchFailed is transient (no playable clients, a bad PO token,
        // a timed-out search): it says nothing about whether the official
        // video exists, so it is retried a bounded number of times with
        // backoff instead of answering "no distinct video" at once. A
        // definitive miss (searches answered, nothing matched) is not
        // retried. Official-video-only matching is unchanged per attempt.
        var (match, searchFailed) = attempt()
        var attemptNo = 1
        while (match == null && searchFailed && attemptNo < VIDEO_RESOLVE_ATTEMPTS) {
            val backoffMs = VIDEO_RESOLVE_BACKOFF_MS * attemptNo
            TrackLog.w(
                TAG,
                "video resolve: search failed for '${song.title}'; " +
                    "retry ${attemptNo + 1}/$VIDEO_RESOLVE_ATTEMPTS in ${backoffMs}ms",
                song.videoId,
            )
            delay(backoffMs)
            attemptNo++
            val next = attempt()
            match = next.first
            searchFailed = next.second
        }
        if (match == null) {
            // Last word before a miss: ask YouTube what this upload IS.
            // Bounded, and only a typed non-ATV row with a passing strict
            // score certifies self — a catalogue track (ATV) answers
            // false and the miss stands exactly as before.
            var selfIsVideo: Boolean? = null
            for (selfAttempt in 0..1) {
                selfIsVideo = try {
                    withTimeoutOrNull(OFFICIAL_PAIR_TIMEOUT_MS) {
                        InnertubeParser.parseSelfIsVideo(Innertube.next(song.videoId), song.videoId)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "self-video check failed for '${song.title}': ${e.message}")
                    null
                }
                if (selfIsVideo != null) break
                if (selfAttempt == 0) delay(600L)
            }
            TrackLog.d(TAG, "video resolve: self-check isVideo=$selfIsVideo for '${song.title}'", song.videoId)
            // OMV type is the authority; a strict-score veto (blank
            // artist, own packaging words) must not overrule YouTube.
            if (selfIsVideo == true || song.isOfficialVideoType) {
                match = song.copy(isVideo = true, isOfficialVideoType = true)
            } else if (selfIsVideo == null) {
                // Unknown is transient, never a definitive miss.
                searchFailed = true
            }
        }
        if (match != null) {
            Log.d(TAG, "video switch: '${song.title}' -> '${match.title}'")
            val match = match.copy(isVideo = true)
            if (match.videoId == song.videoId) {
                selfVideoCache[song.videoId] = match
                TrackLog.d(TAG, "video resolve: self-certified official video for '${song.title}'", song.videoId)
            } else {
                videoVersionCache[song.videoId] = match
                TrackLog.d(TAG, "video resolve: found=${match.videoId} official twin for '${song.title}'", song.videoId)
            }
            videoVersionMisses.remove(song.videoId)
            videoResolveTransient.remove(song.videoId)
            return match
        }
        Log.w(
            TAG,
            "video switch: no video match for '${song.title}' by '${song.artist}' " +
                "(searchFailed=$searchFailed)",
        )
        TrackLog.w(
            TAG,
            "video resolve: no distinct official video for '${song.title}' " +
                "(searchFailed=$searchFailed, signedIn=${Innertube.cookie != null})",
            song.videoId,
        )
        // "Nothing turned up" is only remembered when the searches actually
        // answered, as in [resolveAudio]: a failed search says nothing
        // about the song and must not grey the switch out for the session.
        if (!searchFailed) {
            videoVersionMisses[song.videoId] = System.currentTimeMillis()
            videoResolveTransient.remove(song.videoId)
        } else {
            // Never settled as no-video: no miss entry, and callers can
            // tell this null apart from a definitive one.
            videoResolveTransient += song.videoId
        }
        return null
    }


    /**
     * The version searches, raced rather than awaited in full.
     *
     * All queries go out at once, each bounded, but the answer is taken on
     * arrival: the old shape awaited every query before looking at any of
     * them, so a match the first query found in half a second still waited
     * out the slowest query's full five seconds — with the tap that asked
     * for the video waiting on all of it. A match now wins as soon as it
     * lands, after a short grace for a higher-priority query still in
     * flight to land a better one. Returns the match (or null) and whether
     * any search failed or timed out, which is what decides whether a miss
     * may be remembered.
     */
    private suspend fun searchVersionMatch(
        queries: List<String>,
        filter: SearchFilter,
        score: ((Song) -> Int)? = null,
        match: (List<Song>) -> Song?,
    ): Pair<Song?, Boolean> = coroutineScope {
        class Answer(val result: Result<List<SearchResult>>?)
        val answers = ConcurrentHashMap<Int, Answer>()
        val jobs = queries.mapIndexed { index, query ->
            async {
                answers[index] = Answer(withTimeoutOrNull(5_000L) { search(query, filter) })
            }
        }
        try {
            var firstMatchAt = 0L
            while (true) {
                var searchFailed = false
                var bestMatch: Song? = null
                var bestIndex = Int.MAX_VALUE
                var higherPending = false
                for (index in queries.indices) {
                    val answer = answers[index]
                    if (answer == null) {
                        if (index < bestIndex) higherPending = true
                        continue
                    }
                    val result = answer.result
                    if (result == null || result.isFailure) {
                        searchFailed = true
                        continue
                    }
                    val candidates = result.getOrNull()
                        ?.filterIsInstance<SearchResult.Track>()
                        ?.map { it.song }
                        .orEmpty()
                    match(candidates)?.let { found ->
                        // Pool every answered query and keep the best
                        // scored match: first-query-wins let a plain
                        // upload beat the official MV sitting in a
                        // slower query (Him & I).
                        val better = bestMatch == null || score == null ||
                            score(found) > score(bestMatch!!)
                        if (better) {
                            bestMatch = found
                            bestIndex = index
                        }
                    }
                }
                val allAnswered = answers.size >= queries.size
                if (bestMatch != null) {
                    if (firstMatchAt == 0L) firstMatchAt = System.currentTimeMillis()
                    // Official-tier match: short grace. Weak match:
                    // give every parallel query its chance (5s bound
                    // each) before accepting it.
                    val graceMs = if (score != null && score(bestMatch) >= 3000) {
                        VERSION_SEARCH_GRACE_MS
                    } else if (score != null) {
                        1_500L
                    } else {
                        VERSION_SEARCH_GRACE_MS
                    }
                    val graceOver =
                        System.currentTimeMillis() - firstMatchAt >= graceMs
                    if (allAnswered || !higherPending || graceOver) {
                        return@coroutineScope bestMatch to searchFailed
                    }
                } else if (allAnswered) {
                    return@coroutineScope null to searchFailed
                }
                delay(40L)
            }
            @Suppress("UNREACHABLE_CODE")
            null to true
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    /**
     * The other version of [song] as YouTube Music pairs it — the pairing
     * behind its own Song/Video switch — or null when it offers none. Asked
     * before any search, because this is an answer rather than a guess: the
     * search can land on a same-titled cover or a different release, this
     * cannot. Its time map, when there is one, is kept for the service, so
     * the swap seeks straight to the matching moment instead of measuring it.
     *
     * Signed out, YouTube pairs nothing, so the request is not made at all.
     */
    /**
     * The official video for [song] off its artist's own Videos shelf, or
     * null. Provenance is the evidence search cannot give: the row sits on
     * the artist's profile video list, so a bare title with no "official"
     * wording and no stated runtime still counts — but only through the
     * same strict gates (exact core title, credited artist, no live/cover/
     * remix reject words, version agreement), never by shelf membership
     * alone. The playing upload itself never certifies through here.
     */
    private suspend fun artistListedVideo(song: Song, target: TrackMatcher.Target): Pair<Song, Boolean>? {
        val ids = (listOfNotNull(song.artistId) +
            song.artists.mapNotNull { it.browseId }).distinct().toMutableList()
        if (ids.isEmpty()) {
            // No channel id rode along with the row: resolve the credited
            // names one at a time (exact-name match only, as everywhere).
            val names = (song.artists.map { it.name } +
                song.artist.split(',', '&').map { it.trim() })
                .filter { it.isNotBlank() }.distinct().take(3)
            for (name in names) {
                findArtistPageId(name).getOrNull()?.let { ids += it }
                if (ids.isNotEmpty()) break
            }
        }
        for (artistId in ids.distinct().take(2)) {
            val candidates = artistVideos(artistId, song)
                .filter { it.videoId != song.videoId }
            val match = candidates.mapNotNull { candidate ->
                TrackMatcher.strictVideoScore(candidate, target)
                    ?.takeIf { TrackMatcher.isPlausibleOfficialVideo(candidate, target) }
                    ?.let { candidate to it }
            }.maxByOrNull { it.second }?.first
            // No MV on the shelf: the artist's own official lyrics
            // video is the fallback, never a stranger's lyrics upload
            // from search (TIT FOR TAT). Shelf provenance is what
            // admits it; the matcher still demands exact title and
            // official lyrics wording shape.
            val lyricMatch = if (match == null) {
                candidates.mapNotNull { candidate ->
                    TrackMatcher.officialLyricsVideoScore(
                        candidate, target, fromArtistList = true,
                    )?.let { candidate to it }
                }.maxByOrNull { it.second }?.first
            } else null
            TrackLog.d(
                TAG,
                "video resolve: artist-list artist=$artistId videos=${candidates.size} " +
                    "match=${match?.videoId} lyric=${lyricMatch?.videoId} " +
                    "for '${song.title}'",
                song.videoId,
            )
            if (match != null) return match.copy(isVideo = true) to false
            if (lyricMatch != null) return lyricMatch.copy(isVideo = true) to true
        }
        return null
    }

    /**
     * Every video on [artistId]'s profile Videos shelf — the landing
     * carousel plus its full "more" listing, paged to the end — as songs
     * credited to the page's artist. Empty when the page has no video
     * shelf or cannot be read; only a non-empty listing is cached.
     */
    private suspend fun artistVideos(artistId: String, song: Song): List<Song> {
        artistVideoCache[artistId]?.let { return it }
        artistVideoMissAt[artistId]?.let { at ->
            if (System.currentTimeMillis() - at < VIDEO_MISS_TTL_MS) return emptyList()
            artistVideoMissAt.remove(artistId)
        }
        val page = artistLanding(artistId).getOrNull() ?: return emptyList()
        val videoShelves = page.sections.filter { shelf ->
            val playable = shelf.items.count { it.videoId != null && it.browseId == null }
            shelf.title.contains("video", ignoreCase = true) ||
                (playable > 0 && playable * 2 > shelf.items.size)
        }
        if (videoShelves.isEmpty()) {
            artistVideoMissAt[artistId] = System.currentTimeMillis()
            return emptyList()
        }
        // Only rows with video evidence become candidates: the shelf calls
        // itself Videos, or YouTube typed the row a video. A majority-
        // playable shelf that is really audio rows must not certify its
        // catalogue uploads as official videos.
        val items = LinkedHashMap<String, ShelfItem>()
        for (shelf in videoShelves) {
            val titledVideoShelf = shelf.title.contains("video", ignoreCase = true)
            shelf.items.forEach { item ->
                if (titledVideoShelf || item.isVideo) {
                    item.videoId?.takeIf { item.browseId == null }
                        ?.let { items.putIfAbsent(it, item) }
                }
            }
            val moreBrowseId = shelf.moreBrowseId ?: continue
            val paged = try {
                itemsPaged(
                    moreBrowseId, shelf.moreParams,
                    includePlayable = true, maxPages = ARTIST_SHELF_MAX_PAGES,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "artist videos page failed for $artistId: ${e.message}")
                emptyList()
            }
            paged.forEach { item ->
                if (titledVideoShelf || item.isVideo) {
                    item.videoId?.takeIf { item.browseId == null }
                        ?.let { items.putIfAbsent(it, item) }
                }
            }
        }
        val videos = items.values.map { item ->
            Song(
                videoId = item.videoId!!,
                title = item.title,
                // The page is the credit: shelf subtitles state views or
                // a runtime as often as a name, and this listing is the
                // artist's own either way.
                artist = page.name ?: song.artist,
                thumbnailUrl = item.thumbnailUrl,
                durationText = item.durationText,
                artistId = artistId,
                isVideo = true,
                // Shelf provenance, not a typed OMV claim: the strict
                // score must not collect the typed-video bonus for it.
                isOfficialVideoType = false,
            )
        }
        if (videos.isNotEmpty()) {
            artistVideoCache[artistId] = videos
        } else {
            artistVideoMissAt[artistId] = System.currentTimeMillis()
        }
        return videos
    }

    private fun videoQueries(target: TrackMatcher.Target): List<String> {
        val base = TrackMatcher.queries(target)
        val first = base.firstOrNull()
        // "official music video" first: label-channel uploads are titled
        // exactly that ("Xyz (Official Music Video) Real Boss"), and the
        // plainer query's results often never surface them as candidates.
        val officialMusicVideo = first?.let { "$it official music video" }
        val official = first?.let { "$it official video" }
        val musicVideo = first?.let { "$it music video" }
        // Full-credit variant: base queries carry only the primary artist,
        // so a duet filed under both names ("G-Eazy & Halsey - Him & I")
        // may never surface. Ask with every credited artist once.
        val titleAlone = base.getOrNull(1)?.let { "$it official music video" }
        val fullCredit = "${target.title} ${target.artist} official music video"
            .replace(Regex("[,&]"), " ").replace(Regex("\\s+"), " ").trim()
        return (listOfNotNull(officialMusicVideo, fullCredit, titleAlone, official, musicVideo) + base).distinct()
    }

    private suspend fun officialVersion(song: Song, wantAudio: Boolean): Song? {
        if (Innertube.cookie == null) return null
        val pair = try {
            // Bounded: this used to be the one unbounded wait on the switch
            // path, ahead of every search, so a slow pairing response held
            // the whole convert hostage. Past the bound the search below
            // answers instead — a worse answer than the pairing, but a
            // timely one, and the pairing is re-asked next time because
            // nothing about the miss is remembered.
            withTimeoutOrNull(OFFICIAL_PAIR_TIMEOUT_MS) {
                InnertubeParser.parseVersionPair(Innertube.next(song.videoId), song.videoId, wantAudio)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "version pair lookup failed for '${song.title}': ${e.message}")
            null
        } ?: run {
            Log.d(TAG, "version pair: YouTube pairs nothing with '${song.title}'")
            return null
        }
        pair.timeMap?.let { map ->
            versionTimeMaps[song.videoId to pair.song.videoId] = map
            versionTimeMaps[pair.song.videoId to song.videoId] = map.inverted()
        }
        Log.d(
            TAG,
            "version pair: '${song.title}' -> '${pair.song.title}' (${pair.song.videoId}), " +
                "segments=${pair.timeMap?.segments?.size ?: 0}",
        )
        return pair.song
    }

    /** Signed-in profile for the settings header. Null when signed out. */
    suspend fun account(): Result<Account> = call("account") {
        InnertubeParser.parseAccount(Innertube.accountMenu())
            ?: error("No account details")
    }

    /**
     * The channels this login can act as — its own, plus any brand channels.
     *
     * Two endpoints are asked in turn because either can come back with an
     * envelope holding no `accountItem` at all, and the two do not fail
     * together: `accounts_list` is the first-party route and the switcher is
     * what youtube.com's own avatar menu uses. An empty list from the first is
     * not an answer, it is a shape this parser didn't recognise, so it is
     * treated the same as a failure and the other route is tried.
     */
    suspend fun accountChannels(): Result<List<AccountChannel>> = call("channels") {
        val viaInnertube = runCatching {
            InnertubeParser.parseAccountChannels(Innertube.accountsList())
        }.onFailure { Log.w(TAG, "accounts_list unavailable: ${it.message}") }
            .getOrNull()
            .orEmpty()
        if (viaInnertube.isNotEmpty()) return@call viaInnertube
        InnertubeParser.parseAccountChannels(Innertube.accountSwitcher())
    }

    /**
     * The whole library in one shot — requires a signed-in session.
     *
     * YouTube Music has no single "my library" feed: Liked Music is the `LM`
     * auto-playlist, the songs added to the library are a separate feed, and
     * every saved collection has its own browse id. They're fetched in
     * parallel and a feed that fails or is simply empty (a fresh account has
     * no saved albums) is dropped rather than failing the whole page.
     */
    suspend fun library(): Result<LibraryPage> = call("library") {
        coroutineScope {
            // Liked Music is read one page at a time. The first page is what
            // the Library tab needs to fill and is published straight away;
            // the rest of the collection is synced into LikeState in the
            // background, so a liked track past the first page still reads as
            // liked without holding this page open behind the whole list —
            // see [syncLikedMusic] and MainViewModel's fetchLibrary.
            val liked = async { browseSongs(LIKED_MUSIC).getOrNull() }
            val added = async { runCatching { songsPaged(LIBRARY_SONGS) }.getOrDefault(emptyList()) }
            val shelves = LIBRARY_FEEDS
                .map { (title, browseId) ->
                    async {
                        HomeShelf(title, runCatching { libraryItemsPaged(browseId) }.getOrDefault(emptyList()))
                    }
                }
                .awaitAll()
                .filter { it.items.isNotEmpty() }

            val likedPage = liked.await()
            val likedSongs = likedPage?.songs.orEmpty()
            val likedIds = likedSongs.mapTo(HashSet()) { it.videoId }
            LikeState.seedLiked(likedIds)
            LibraryPage(
                likedSongs = likedSongs,
                // Thumbs-up'd tracks are also in the library feed; only what
                // the "Liked Music" list doesn't already cover is worth a
                // second section.
                librarySongs = added.await().filterNot { it.videoId in likedIds },
                shelves = shelves,
                likedContinuation = likedPage?.continuation,
            )
        }
    }

    /**
     * Finishes syncing the liked collection into [LikeState], following
     * [firstToken] page by page until the feed runs dry.
     *
     * Unlike [songsPaged]'s [MAX_PAGES], this is deliberately unbounded: it
     * seeds only video ids (not the full [Song]s), so syncing a long Liked
     * Music library stays cheap, and stopping at a page cap would leave every
     * liked track past that page reading as "not liked" — the very symptom
     * #219 reported.
     *
     * [loadNext] is injectable so the pagination loop is unit-testable; the
     * default reads through [moreSongs] and stops on a failed page rather
     * than surfacing an error for a background sync. Cancellation is
     * cooperative and the caller (a ViewModel scope in the app) decides when
     * this outlives its usefulness.
     *
     * Guards only against a token repeating — a page pointing back at one
     * already read, which would otherwise spin forever — rather than a page
     * count, since a genuinely large library is exactly what this exists to
     * keep reading.
     */
    suspend fun syncLikedMusic(
        firstToken: String?,
        loadNext: suspend (String) -> SongPage? = { moreSongs(it).getOrNull() },
    ) {
        if (firstToken == null) return
        val seen = HashSet<String>()
        var next: String? = firstToken
        while (next != null && seen.add(next)) {
            val page = loadNext(next) ?: return
            LikeState.seedLiked(page.songs.mapTo(HashSet()) { it.videoId })
            next = page.continuation
        }
    }

    /**
     * What YouTube Music would play on after [videoId]. Feeds AutoPlay; the
     * seed track itself comes back first, so callers filter what they have.
     * [preferVideo] takes each song YouTube pairs with its music video as the
     * video — a station played on from a video stays videos.
     */
    suspend fun radio(videoId: String, preferVideo: Boolean = false): Result<List<Song>> =
        call("radio:$videoId:$preferVideo") {
            val queue = InnertubeParser.parseWatchQueue(Innertube.next(videoId), preferVideo = preferVideo)
            if (queue.size < 2) queue else {
                // Radio = official/original full songs: catalogue audio
                // (not video/UGC uploads), no covers/karaoke/sped edits,
                // nothing under 90s (1:07 cover clips). Seed stays first.
                val reject = listOf("cover", "karaoke", "tribute", "sped up", "slowed", "nightcore", "8d audio", "lyric video", "lyrics video")
                val clean = queue.drop(1).filter { song ->
                    (preferVideo || !song.isVideo) &&
                        (TrackMatcher.secondsOf(song.durationText)?.let { it >= 90 } ?: true) &&
                        reject.none { song.title.lowercase().contains(it) }
                }
                queue.take(1) + com.music.bitchord.data.aifilter.AiSongs.keep(clean) { it.videoId }
            }
        }

    /**
     * The page of the artist called exactly [name], or null when there is none.
     *
     * YouTube does not link every credited artist. On a real two-artist track
     * the byline and even the album header linked only the first name, so
     * there is no channel behind the second name anywhere in the response. A
     * name is all that is left, and the first search hit for one is not it: ask
     * for `2115` and the results are White 2115, Bedoes 2115, Blacha 2115 and
     * Kuqe 2115, four different people.
     *
     * So a hit is accepted only when its own title is the name asked for. That
     * one rule is the whole of the safety here: `Monday Waxie` finds its page,
     * and `2115` finds nothing and opens nothing rather than somebody else.
     * Asking for `Mate` can land on either of two artists of that name, which
     * is the honest answer to an ambiguous question rather than a wrong one.
     */
    suspend fun findArtistPageId(name: String): Result<String?> = call("artistByName:$name") {
        if (normalizedArtistName(name).isEmpty()) return@call null
        val filter = SearchFilter.ARTISTS
        InnertubeParser.parseSearchPage(Innertube.search(name, filter.params)).rows
            .filterIsInstance<SearchResult.Browse>()
            .map { it.item }
            .firstOrNull { it.type == BrowseType.ARTIST && isExactArtistMatch(it.title, name) }
            ?.browseId
    }

    /**
     * The artist and album pages a track links out to.
     *
     * Search rows carry them, but home cards and anything already sitting in a
     * queue often don't — and the credits in the player have to lead somewhere
     * either way. A track's own watch queue entry always names both.
     */
    suspend fun trackLinks(videoId: String): Result<Song> = call("links:$videoId") {
        InnertubeParser.parseWatchQueue(Innertube.next(videoId))
            .firstOrNull { it.videoId == videoId }
            ?: error("no watch entry for $videoId")
    }

    /**
     * One page of a browse feed's tracks, and the token for the page after
     * it — null once there is nothing more. [suggested] is only ever
     * non-empty for a playlist page — see [InnertubeParser.parsePlaylistShelf].
     */
    data class SongPage(
        val songs: List<Song>,
        val continuation: String?,
        val suggested: List<Song> = emptyList(),
        /**
         * Whether the release this page describes is in the library. Only the
         * first page can answer — a continuation carries rows and nothing else
         * — so it is null from [moreSongs] and must not overwrite what
         * [browseSongs] already established.
         */
        val library: LibraryState? = null,
        /**
         * Whether this page's playlist is one the account made rather than one
         * it saved — see [InnertubeParser.parsePlaylistOwned]. Null for an
         * album, a continuation, or a page that doesn't say.
         */
        val owned: Boolean? = null,
        /**
         * What the page calls itself — only needed by callers that opened it
         * with nothing but a browse id, i.e. a tapped link. Null on a
         * continuation, which carries rows and no header.
         */
        val header: InnertubeParser.BrowseHeader? = null,
        /**
         * The editorial blurb YouTube Music writes for the release, when it
         * has one — see [InnertubeParser.parseDescription]. Null from a
         * continuation, same as [header].
         */
        val description: String? = null,
    )

    /**
     * The first page of an album/playlist's tracks, and nothing more.
     *
     * Deliberately not the whole list. Following every continuation before
     * returning meant a long playlist spent up to ten round trips showing a
     * spinner, when every row needed to fill the first screenful was in the
     * first response. The rest arrives behind a page that is by then already
     * being read — see [moreSongs].
     */
    suspend fun browseSongs(browseId: String): Result<SongPage> = call("browse:$browseId") {
        val response = Innertube.browse(browseId)
        val page = if (browseId.startsWith("MPREb")) {
            albumPageOf(response)
        } else {
            pageOf(response)
        }
        // Only a playlist has an owner in the sense that matters — see
        // parsePlaylistOwned — and only its own first response can be asked.
        if (!browseId.startsWith("VL")) page
        else page.copy(owned = InnertubeParser.parsePlaylistOwned(response))
    }

    /**
     * Joins an album's metadata page to its authoritative track listing.
     *
     * Catalogue album pages sometimes carry only a handful of preview rows.
     * Their header play action names a backing playlist containing every track,
     * so read songs and pagination from there while retaining the richer album
     * header and controls from the original response.
     *
     * Only when that playlist is actually the better listing — see
     * [albumPlaylistOf]. Otherwise the album's own rows stand.
     */
    private suspend fun albumPageOf(albumResponse: JsonObject): SongPage {
        val metadata = pageOf(albumResponse)
        val playlist = albumPlaylistOf(albumResponse, metadata.songs.size) ?: return metadata
        return pageOf(playlist).copy(
            library = metadata.library,
            header = metadata.header,
            description = metadata.description,
        )
    }

    /**
     * The first response of the playlist backing an album, or null when the
     * album page's own rows are the better listing.
     *
     * Not every backing playlist can be browsed. Drake's "Views"
     * (`MPREb_g9nBVaaauTA`) names `OLAK5uy_mmdeq…` in its play button, and
     * browsing that answers 200 with no `contents` at all — only a `noindex`
     * microformat — while the album page itself lists all twenty tracks.
     * Swapping the playlist in unconditionally showed such an album empty.
     *
     * Row counts alone can't decide it, though: an album page stops at 200
     * rows with no continuation, while its playlist pages 100 at a time —
     * `MPREb_pCTElvzIlpy` is 200 rows on the album, 100 + a token on the
     * playlist, and 233 once that is followed. So the album's rows win only
     * when the playlist has fewer *and* nothing more to page.
     */
    private suspend fun albumPlaylistOf(albumResponse: JsonObject, albumRows: Int): JsonObject? {
        val playlistId = InnertubeParser.parseAlbumPlaylistId(albumResponse) ?: return null
        val response = try {
            Innertube.browse("VL${playlistId.removePrefix("VL")}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "album playlist $playlistId failed, keeping album rows: ${e.message}")
            return null
        }
        val shelf = InnertubeParser.parsePlaylistShelf(response)
        val rows = (shelf?.songs ?: InnertubeParser.collectSongsDeep(response)).size
        val more = (shelf?.continuation ?: InnertubeParser.continuationToken(response)) != null
        if (rows < albumRows && !more) {
            Log.w(TAG, "album playlist $playlistId has $rows rows vs album's $albumRows, keeping album rows")
            return null
        }
        return response
    }

    /** The page [SongPage.continuation] points at. */
    suspend fun moreSongs(token: String): Result<SongPage> = call("browse:more") {
        pageOf(Innertube.browseContinuation(token), showByToken[token])
    }

    /**
     * The podcast each continuation token pages through — see
     * [InnertubeParser.podcastShow].
     *
     * Kept here rather than handed back with the token, because a token goes
     * on to places that know nothing about podcasts — the detail page's
     * fill-in, the playback service's own paging — and each of them only ever
     * calls [moreSongs] with it.
     */
    private val showByToken = ConcurrentHashMap<String, String>()

    /**
     * Whether [browseId] is a playlist the account made — see
     * [InnertubeParser.parsePlaylistOwned].
     *
     * The same question [browseSongs] answers on the way past, asked on its own
     * by whatever needs it without a page open: holding a playlist card offers
     * Rename and Delete, and the card itself cannot say whether either applies.
     * The rows it fetches are thrown away, which is the price of one request for
     * a menu that would otherwise have to guess.
     */
    suspend fun playlistOwned(browseId: String): Result<Boolean?> = call("owner:$browseId") {
        InnertubeParser.parsePlaylistOwned(Innertube.browse(browseId))
    }

    /** [show] is the podcast a continuation [response] pages through, if any — see [showByToken]. */
    private fun pageOf(response: JsonObject, show: String? = null): SongPage {
        val library = InnertubeParser.parseLibraryState(response)
        val header = InnertubeParser.parseBrowseHeader(response)
        // A playlist page is scoped to its own shelf so its "Suggested
        // tracks" never read as songs the user added — see
        // parsePlaylistShelf. Anything else (album, library, history,
        // podcast) has no such shelf, and falls back to the layout-agnostic walk.
        InnertubeParser.parsePlaylistShelf(response)?.let { shelf ->
            return SongPage(shelf.songs, shelf.continuation, shelf.suggested, library, header = header)
        }
        val podcast = InnertubeParser.podcastShow(response) ?: show
        val continuation = InnertubeParser.continuationToken(response)
        if (podcast != null && continuation != null) showByToken[continuation] = podcast
        return SongPage(
            // One response can name the same track twice — an album page that
            // also carries a "you might also like" shelf, say. Collecting into a
            // map used to take care of that; paging by hand means saying so.
            songs = InnertubeParser.collectSongsDeep(response, podcast).distinctBy { it.videoId },
            continuation = continuation,
            library = library,
            header = header,
            description = InnertubeParser.parseDescription(response),
        )
    }

    /**
     * The complete track listing behind an album or playlist browse id.
     *
     * The whole list rather than [browseSongs]' first page, because the callers
     * are the ones that act on all of it at once — "Add to queue" on a card
     * whose page was never opened. Queueing the first hundred rows of a
     * three-hundred-track playlist and calling it the playlist would be a
     * quieter kind of wrong than failing outright.
     *
     * Takes as long as the list is long — see [songsPaged].
     */
    suspend fun allSongs(browseId: String): Result<List<Song>> = call("all:$browseId") {
        songsPaged(browseId).ifEmpty { error("No tracks here") }
    }

    /**
     * Every track behind a browse id, following continuations.
     *
     * A playlist page returns its first ~100 rows and a token for the rest, so
     * a long list otherwise arrives silently truncated. Capped at
     * [MAX_PAGES] so a runaway feed can't hold the UI open forever, and a
     * failed page keeps whatever was already collected.
     *
     * Holds its caller until the last page lands, so it belongs behind things
     * nobody is watching — the library sync, an artist's back catalogue. For
     * anything a screen is waiting on, use [browseSongs] and [moreSongs].
     */
    private suspend fun songsPaged(browseId: String): List<Song> {
        val out = LinkedHashMap<String, Song>()
        var response = Innertube.browse(browseId)
        if (browseId.startsWith("MPREb")) {
            val albumRows = InnertubeParser.collectSongsDeep(response).size
            albumPlaylistOf(response, albumRows)?.let { response = it }
        }
        var page = 1
        // Named by the first page alone; see [InnertubeParser.podcastShow].
        val show = InnertubeParser.podcastShow(response)
        while (true) {
            // Same shelf-scoping as pageOf: a playlist (Liked Music and the
            // Library Songs auto-playlist included) is read from its own
            // shelf so a trailing "Suggested tracks" shelf never joins in.
            val shelf = InnertubeParser.parsePlaylistShelf(response)
            (shelf?.songs ?: InnertubeParser.collectSongsDeep(response, show)).forEach { out[it.videoId] = it }
            val token = shelf?.continuation ?: InnertubeParser.continuationToken(response)
            if (token == null || page++ >= MAX_PAGES) break
            response = runCatching { Innertube.browseContinuation(token) }.getOrNull() ?: break
        }
        return out.values.toList()
    }

    /**
     * Every saved library card behind a feed browse id, following continuations.
     *
     * The library shelves are capped by YouTube's first page just like search:
     * playlists, albums and artists often stop at about twenty-five rows unless
     * their feed continuation is followed. These are background library loads,
     * so collecting the full bounded set before publishing is preferable to a
     * shelf that looks complete and silently is not.
     */
    private suspend fun itemsPaged(
        browseId: String,
        params: String? = null,
        includePlayable: Boolean = false,
        maxPages: Int = MAX_PAGES,
    ): List<ShelfItem> {
        val out = LinkedHashMap<String, ShelfItem>()
        val seenTokens = HashSet<String>()
        var response = Innertube.browse(browseId, params)
        var page = 1
        while (true) {
            val parsed = InnertubeParser.parseLibraryItemPage(response, includePlayable)
            parsed.items.forEach { item ->
                val key = item.browseId ?: item.videoId ?: "${item.title}\n${item.subtitle}"
                out.putIfAbsent(key, item)
            }
            val token = parsed.continuation ?: break
            // A token that comes back twice pages the same page forever.
            if (!seenTokens.add(token)) break
            if (page++ >= maxPages) break
            response = runCatching { Innertube.browseContinuation(token) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: break
        }
        return out.values.toList()
    }

    private suspend fun libraryItemsPaged(browseId: String): List<ShelfItem> = itemsPaged(browseId, null)

    const val MAX_PAGES = 10

    /**
     * Liked Music: the `LM` auto-playlist, addressed as a playlist browse id.
     * Public because it is also the page a track has to disappear from the
     * moment it stops being liked — see MainViewModel's `dropFromLikedLists`.
     */
    const val LIKED_MUSIC = "VLLM"

    /** Songs explicitly added to the library — distinct from Liked Music. */
    private const val LIBRARY_SONGS = "FEmusic_liked_videos"

    /** Saved and own playlists; also what the "add to playlist" picker lists. */
    private const val LIBRARY_PLAYLISTS = "FEmusic_liked_playlists"

    /**
     * What the playlists shelf is called in a [LibraryPage].
     *
     * Coined here, and named here rather than spelt out at each use, because it
     * is the only shelf in the library anything else looks for by name: it is
     * the one the create tile leads (see LibraryScreen) and the one a rename or
     * a delete has to reach into (see MainViewModel's `editPlaylistShelf`).
     * Three copies of a bare "Playlists" is three places a retitling silently
     * turns those features off.
     */
    const val PLAYLISTS_SHELF = "Playlists"

    private val LIBRARY_FEEDS = listOf(
        PLAYLISTS_SHELF to LIBRARY_PLAYLISTS,
        "Albums" to "FEmusic_liked_albums",
        "Artists" to "FEmusic_library_corpus_track_artists",
        "Subscriptions" to "FEmusic_library_corpus_artists",
        "Podcasts" to "FEmusic_library_non_music_audio_list",
    )

    // ---- Writes -------------------------------------------------------------

    /**
     * The account's own state for one track — rating and library membership.
     *
     * Deliberately a lookup rather than something cached with the [Song]: a
     * track reaching the player through the queue has been round-tripped
     * through a MediaItem, which carries an id and little else, and the
     * feedback tokens are per-row anyway. Fetched when a menu is opened, which
     * is the only moment the answer is looked at.
     */
    suspend fun songMenu(videoId: String): Result<SongMenu> = call("menu:$videoId") {
        InnertubeParser.parseSongMenu(Innertube.next(videoId), videoId)
            ?: error("no menu for $videoId")
    }

    suspend fun rate(videoId: String, status: LikeStatus): Result<Unit> =
        call("rate:$videoId") { Innertube.rate(videoId, status) }

    /** Adds or removes a track from the library; [token] says which. */
    suspend fun setLibraryStatus(token: String): Result<Unit> =
        call("library:feedback") { Innertube.sendFeedback(token) }

    /**
     * Saves an album or playlist to the library, or removes it. [playlistId] is
     * the one the page named — see [LibraryState].
     */
    /**
     * Whether the release at [browseId] is in the library, and the playlist that
     * saving it acts on — read off the release's own page, since a card that
     * only knows the browse id has neither. Null where the page offers no save
     * button (a signed-out response, or a release YouTube marks unsaveable).
     */
    suspend fun releaseLibraryState(browseId: String): Result<LibraryState?> =
        call("library-state:$browseId") { InnertubeParser.parseLibraryState(Innertube.browse(browseId)) }

    suspend fun setSaved(playlistId: String, saved: Boolean): Result<Unit> =
        call("library:$playlistId") { Innertube.ratePlaylist(playlistId, saved) }

    /**
     * Subscribes to an artist's channel, or unsubscribes. [channelId] is the one
     * the page's own subscribe button named — see
     * [com.music.bitchord.data.model.SubscriptionState].
     */
    suspend fun setSubscribed(channelId: String, subscribed: Boolean): Result<Unit> =
        call("subscription:$channelId") { Innertube.setSubscribed(channelId, subscribed) }

    /**
     * The playlists a track can be added to. Paged because accounts with long
     * playlist collections otherwise lose everything past YouTube's first
     * library-feed response.
     */
    suspend fun userPlaylists(): Result<List<UserPlaylist>> = call("playlists") {
        InnertubeParser.parseUserPlaylists(libraryItemsPaged(LIBRARY_PLAYLISTS))
    }

    /**
     * All playlists in user library (including Liked Music and saved playlists).
     */
    suspend fun libraryPlaylists(): Result<List<ShelfItem>> = call("libraryPlaylists") {
        InnertubeParser.parseLibraryItems(Innertube.browse(LIBRARY_PLAYLISTS))
    }

    /** Creates a playlist, optionally seeded with [videoIds]; returns its id. */
    suspend fun createPlaylist(
        title: String,
        privacy: PlaylistPrivacy,
        videoIds: List<String> = emptyList(),
    ): Result<String> = call("playlist:create") {
        Innertube.createPlaylist(title, privacy, videoIds = videoIds)
    }

    /**
     * Adds tracks to a playlist. Succeeds with the per-entry ids YouTube minted
     * for them — see [Innertube.addToPlaylist]. A caller with nothing on screen
     * to update can ignore the map; one splicing the row into a playlist it is
     * looking at needs it for the row's "remove".
     */
    suspend fun addToPlaylist(
        playlistId: String,
        videoIds: List<String>,
    ): Result<Map<String, String>> =
        call("playlist:add") { Innertube.addToPlaylist(playlistId, videoIds) }

    /** [entries] are (setVideoId, videoId) pairs — see [Song.setVideoId]. */
    suspend fun removeFromPlaylist(
        playlistId: String,
        entries: List<Pair<String, String>>,
    ): Result<Unit> = call("playlist:remove") {
        Innertube.removeFromPlaylist(playlistId, entries)
    }

    /**
     * A playlist's entries in their current order, every page of them, for
     * rearranging.
     *
     * Fetched fresh rather than read off the open page, because a reorder is
     * sent as moves relative to neighbours (see [playlistMoves]) and a list
     * that stops short of the end — the open page while it is still filling
     * in — would send the last row it has "to the end" past rows it never saw.
     * Fails when an entry comes back without the set-video-id a move has to
     * name, rather than offering to reorder something it can't.
     */
    suspend fun playlistEntries(browseId: String): Result<List<Song>> = call("entries:$browseId") {
        val out = LinkedHashMap<String, Song>()
        var response = Innertube.browse(browseId)
        var page = 1
        while (true) {
            val shelf = InnertubeParser.parsePlaylistShelf(response) ?: break
            shelf.songs.forEach { song ->
                val setVideoId = song.setVideoId ?: error("playlist entry without an id")
                out.putIfAbsent(setVideoId, song)
            }
            val token = shelf.continuation ?: break
            // Same cap as [songsPaged] — a playlist past it can't be listed
            // whole, and a partial list can't be reordered safely.
            if (page++ >= MAX_PAGES) error("playlist too long to reorder")
            response = Innertube.browseContinuation(token)
        }
        out.values.toList()
    }

    /**
     * Rearranges a playlist from [current] to [target], both its entries'
     * set-video-ids — see [playlistMoves]. Sent in batches so a large
     * rearrangement doesn't become one oversized request.
     */
    suspend fun reorderPlaylist(
        playlistId: String,
        current: List<String>,
        target: List<String>,
    ): Result<Unit> = call("playlist:reorder") {
        playlistMoves(current, target).chunked(MOVE_BATCH).forEach { batch ->
            Innertube.movePlaylistItems(playlistId, batch)
        }
    }

    private const val MOVE_BATCH = 50

    suspend fun renamePlaylist(playlistId: String, title: String): Result<Unit> =
        call("playlist:rename") { Innertube.renamePlaylist(playlistId, title) }

    suspend fun deletePlaylist(playlistId: String): Result<Unit> =
        call("playlist:delete") { Innertube.deletePlaylist(playlistId) }

    /**
     * Artist page. The landing page only lists ~5 songs, so the linked
     * "Top songs" playlist is fetched to fill the list out, and any linked
     * full release shelves (Albums, Singles & EPs) are fetched to populate
     * their complete discography.
     */
    suspend fun artistPage(browseId: String): Result<ArtistPage> = call("artist:$browseId") {
        val page = InnertubeParser.parseArtistPage(Innertube.browse(browseId))
        // Laya v1.9.8: Albums / Singles & EPs (discography, MPAD…) also list label
        // compilations the artist is only on, billed to someone else. Keep the
        // artist's own releases; if none match, the page sits under an alias id
        // the cards don't use, so the shelf is left as it came.
        val ownIds = setOfNotNull(browseId, page.subscription?.channelId)
        fun HomeShelf.ownReleases(): HomeShelf =
            if (moreBrowseId?.startsWith("MPAD") != true) this
            else items.filter { it.artistId == null || it.artistId in ownIds }
                .ifEmpty { items }
                .let { copy(items = it) }
        coroutineScope {
            val fullSongsDeferred = async {
                page.moreSongsBrowseId?.let { playlistId ->
                    runCatching { songsPaged(playlistId) }.getOrNull()
                }
            }
            val shelvesDeferred = page.sections.map { shelf ->
                async {
                    val moreBrowseId = shelf.moreBrowseId
                    if (moreBrowseId != null) {
                        val fullItems = runCatching {
                            itemsPaged(
                                moreBrowseId, shelf.moreParams,
                                includePlayable = true,
                                maxPages = ARTIST_SHELF_MAX_PAGES,
                            )
                        }.getOrNull()
                        if (!fullItems.isNullOrEmpty()) {
                            // Union, never replace: the paged listing is the
                            // full one, but a page that answers with fewer
                            // rows than the landing carousel showed must not
                            // shrink the shelf (the Videos list did exactly
                            // that). Paged order first, landing extras after.
                            val merged = (fullItems + shelf.items).distinctBy { item ->
                                item.browseId ?: item.videoId
                                    ?: "${item.title}\n${item.subtitle}"
                            }
                            shelf.copy(
                                items = merged,
                                layout = if (
                                    shelf.layout == ShelfLayout.VIDEO ||
                                    (shelf.title.contains("video", ignoreCase = true) &&
                                        merged.any { it.videoId != null && it.browseId == null })
                                ) {
                                    ShelfLayout.VIDEO
                                } else {
                                    shelfLayoutFor(shelf.title, merged, fromList = false)
                                },
                            )
                        } else {
                            shelf
                        }
                    } else {
                        shelf
                    }
                }
            }
            val fullSongs = fullSongsDeferred.await()
            val fullShelves = shelvesDeferred.awaitAll().map { it.ownReleases() }
            val resolvedSongs = if (!fullSongs.isNullOrEmpty()) fullSongs else page.songs
            page.copy(songs = resolvedSongs, sections = fullShelves)
        }
    }

    /**
     * The artist's landing page alone — one request. [artistPage] goes on to
     * page out every song and release, which a Top Picks card has no use for:
     * it needs the header (photo, Mix and Shuffle) and the first card of each
     * shelf.
     */
    suspend fun artistLanding(browseId: String): Result<ArtistPage> = call("artistLanding:$browseId") {
        InnertubeParser.parseArtistPage(Innertube.browse(browseId))
    }

    /**
     * The queue a watch target starts — a mix, a playlist radio, or an artist's
     * Mix or Shuffle button. Music videos are dropped, as everywhere a queue is
     * built for the listener rather than picked by them.
     */
    suspend fun watchQueue(target: WatchTarget): Result<List<Song>> = call("watch:${target.playlistId}") {
        InnertubeParser.parseWatchQueue(
            Innertube.nextPlaylist(target.playlistId, target.videoId, target.params),
        ).filterNot { it.isVideo }
    }

    /**
     * A playlist's tracks as a watch queue, each one as audio where YouTube
     * can say what the audio version is. Editorial playlists list mostly
     * official videos; signed in, `next` pairs each with the song it's a
     * video of, so the song is taken directly instead of being searched for
     * when it comes to play. A row with no pair stays the video — the player's
     * own video-to-audio step still covers it.
     */
    suspend fun playlistAsAudio(playlistId: String): Result<List<Song>> = call("watchAudio:$playlistId") {
        val response = Innertube.nextPlaylist(playlistId)
        val songs = InnertubeParser.parseWatchQueue(response, preferAudio = true)
        val (pairs, audioPairs) = InnertubeParser.watchQueuePairs(response)
        Log.d(TAG, "watchAudio $playlistId rows=${songs.size} pairs=$pairs audioPairs=$audioPairs videosLeft=${songs.count { it.isVideo }}")
        songs
    }

    /**
     * The cards of the signed-in "Mixed for you" page — My Supermix, Discover
     * Mix, New Release Mix and the numbered My Mixes. Home carries the same
     * cards as a shelf, but not always on its first page; this is the page
     * that shelf's More opens, and it answers in one request.
     */
    suspend fun mixedForYou(): Result<List<ShelfItem>> = call("mixedForYou") {
        if (Innertube.cookie == null) return@call emptyList()
        InnertubeParser.parseTwoRowItemsDeep(Innertube.browse("FEmusic_mixed_for_you"))
    }

    /**
     * [mixedForYou], each card beside its English title.
     *
     * The page says what kind of mix a card is only in its title ("Discover
     * Mix", "Chill Mix 2"), and YouTube translates those titles. So the page is
     * read twice when the app is in another language: once in that language,
     * to show, and once in English, to sort by — the two matched up by the
     * mix's playlist id, which is the same in both. In English the one request
     * serves for both. If the English read fails, or a card is missing from
     * it, that card's own title stands in.
     */
    suspend fun mixedForYouKeyed(): Result<List<KeyedMix>> = call("mixedForYouKeyed") {
        if (Innertube.cookie == null) return@call emptyList()
        coroutineScope {
            val shown = async {
                InnertubeParser.parseTwoRowItemsDeep(Innertube.browse("FEmusic_mixed_for_you"))
            }
            val english = if (Innertube.currentLanguage.startsWith("en")) {
                null
            } else {
                async {
                    try {
                        InnertubeParser.parseTwoRowItemsDeep(
                            Innertube.browse("FEmusic_mixed_for_you", language = "en"),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "mixedForYou in English failed; sorting by shown titles: ${e.message}")
                        null
                    }
                }
            }
            val items = shown.await()
            val englishTitles = english?.await().orEmpty()
                .associate { (it.browseId ?: it.title) to it.title }
            items.map { KeyedMix(it, englishTitles[it.browseId ?: it.title] ?: it.title) }
                .also { mixes -> Log.d(TAG, "mixedForYou: ${mixes.joinToString { it.englishTitle }}") }
        }
    }

    /**
     * Listening history for a caller that can live with it being a minute or
     * two old — Top Picks, built right after Recents fetched the same feed.
     * Every real fetch refreshes the memo, so nothing reading [history] or
     * [recentlyPlayed] ever sees a stale copy.
     */
    suspend fun recentHistory(): Result<List<Song>> = call("history:recent") {
        if (Innertube.cookie == null) return@call emptyList()
        val memo = historyMemo
        if (memo != null && memo.cookie == Innertube.cookie &&
            System.currentTimeMillis() - memo.at < HISTORY_MEMO_MS
        ) {
            memo.songs
        } else {
            fetchHistory()
        }
    }

    private class HistoryMemo(val cookie: String?, val at: Long, val songs: List<Song>)

    @Volatile
    private var historyMemo: HistoryMemo? = null

    private const val HISTORY_MEMO_MS = 120_000L

    /** Search rows without the AI songs, when the setting is on. */
    private suspend fun aiClean(rows: List<SearchResult>): List<SearchResult> =
        com.music.bitchord.data.aifilter.AiSongs.keep(rows) {
            when (it) {
                is SearchResult.Track -> it.song.videoId
                is SearchResult.TopTrack -> it.song.videoId
                else -> null
            }
        }

    private suspend fun <T> call(label: String, block: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching { block() }.recoverCatching { failure ->
                // Context cookies can rotate while a process is alive. Refresh
                // once and retry; never loop or silently sign the listener out.
                val rejected = failure.message?.contains("401") == true ||
                    failure.message?.contains("403") == true ||
                    failure.message?.contains("rejected", true) == true
                if (!rejected || Innertube.cookie == null) throw failure
                Log.w(TAG, "$label rejected; refreshing active session context once")
                Innertube.refreshSessionScope()
                block()
            }
                // runCatching catches Throwable, cancellation included, which
                // would turn "the user typed another letter" into a failed
                // Result and put the abandoned request's error on screen.
                // Cancellation isn't this call's to answer for.
                .onFailure { if (it is CancellationException) throw it }
                .onSuccess { Log.d(TAG, "$label ok") }
                .onFailure { Log.w(TAG, "$label failed: ${it.message}") }
        }
}
