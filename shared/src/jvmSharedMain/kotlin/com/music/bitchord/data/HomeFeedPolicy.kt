package com.music.bitchord.data

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Preferred music languages used to tailor Home recommendations, India Trending,
 * and mood stations instead of falling back to unfiltered regional charts.
 */
enum class MusicLanguage(
    val code: String,
    val label: String,
    val recommendationQueries: List<String>,
    val indiaTrendingQueries: List<String>,
    val moodHints: List<String>,
) {
    HINDI(
        code = "hi",
        label = "Hindi",
        recommendationQueries = listOf("Latest Hindi Hit Songs", "Best Hindi Bollywood Hits"),
        indiaTrendingQueries = listOf("Top Hindi Songs India Trending", "Bollywood Trending Hits India"),
        moodHints = listOf("hindi", "bollywood", "indian", "desi"),
    ),
    TAMIL(
        code = "ta",
        label = "Tamil",
        recommendationQueries = listOf("Latest Tamil Hit Songs", "Best Kollywood Tamil Hits"),
        indiaTrendingQueries = listOf("Top Tamil Songs India Trending", "Tamil Hits India Top 50"),
        moodHints = listOf("tamil", "kollywood"),
    ),
    TELUGU(
        code = "te",
        label = "Telugu",
        recommendationQueries = listOf("Latest Telugu Hit Songs", "Best Tollywood Telugu Hits"),
        indiaTrendingQueries = listOf("Top Telugu Songs India Trending", "Telugu Hits India Top 50"),
        moodHints = listOf("telugu", "tollywood"),
    ),
    MALAYALAM(
        code = "ml",
        label = "Malayalam",
        recommendationQueries = listOf("Latest Malayalam Hit Songs", "Best Malayalam Songs"),
        indiaTrendingQueries = listOf("Top Malayalam Songs India Trending", "Malayalam Hits India"),
        moodHints = listOf("malayalam", "mollywood"),
    ),
    KANNADA(
        code = "kn",
        label = "Kannada",
        recommendationQueries = listOf("Latest Kannada Hit Songs", "Best Kannada Songs"),
        indiaTrendingQueries = listOf("Top Kannada Songs India Trending", "Kannada Hits India"),
        moodHints = listOf("kannada", "sandalwood"),
    ),
    PUNJABI(
        code = "pa",
        label = "Punjabi",
        recommendationQueries = listOf("Latest Punjabi Hit Songs", "Best Punjabi Hits"),
        indiaTrendingQueries = listOf("Top Punjabi Songs India Trending", "Punjabi Hits India Top 50"),
        moodHints = listOf("punjabi"),
    ),
    BENGALI(
        code = "bn",
        label = "Bengali",
        recommendationQueries = listOf("Latest Bengali Hit Songs", "Best Bengali Songs"),
        indiaTrendingQueries = listOf("Top Bengali Songs India Trending", "Bengali Hits India"),
        moodHints = listOf("bengali", "bangla"),
    ),
    MARATHI(
        code = "mr",
        label = "Marathi",
        recommendationQueries = listOf("Latest Marathi Hit Songs", "Best Marathi Songs"),
        indiaTrendingQueries = listOf("Top Marathi Songs India Trending", "Marathi Hits India"),
        moodHints = listOf("marathi"),
    ),
    ENGLISH(
        code = "en",
        label = "English",
        recommendationQueries = listOf("Top English Pop Hits", "Popular English Songs"),
        indiaTrendingQueries = listOf("Top English Songs India Trending", "Global Top Pop Hits"),
        moodHints = listOf("english", "pop"),
    );

    companion object {
        fun parseCsv(raw: String): List<MusicLanguage> {
            if (raw.isBlank()) return emptyList()
            val byCode = entries.associateBy { it.code }
            return raw.split(',')
                .mapNotNull { token -> byCode[token.trim().lowercase(Locale.ROOT)] }
                .distinct()
        }

        fun toCsv(languages: List<MusicLanguage>): String =
            languages.distinct().joinToString(",") { it.code }

        fun moodHints(languages: List<MusicLanguage>): List<String> =
            languages.flatMap { it.moodHints }.distinct()
    }
}

data class HomeFeedFilterConfig(
    val zenMode: Boolean = false,
    val hideRecents: Boolean = false,
    val hideHomeVideos: Boolean = false,
    val hideHomeTrending: Boolean = false,
    val hideHomeNewReleases: Boolean = false,
    val replaceRawTrendingWithLanguageTrending: Boolean = false,
)

/**
 * Pure filtering and ordering rules for the Home screen.
 * Keeps Home calm in Zen Mode and suppresses unpersonalized video/chart noise
 * without affecting search, library, or artist/playlist pages.
 */
object HomeFeedPolicy {
    const val LANGUAGE_RECOMMENDATIONS_PREFIX = "Recommendations"
    const val INDIA_TRENDING_PREFIX = "Trending in India"

    private val NOISY_TITLE_TOKENS = listOf(
        "title announcement",
        "teaser",
        "trailer",
        "(promo)",
        "promo)",
        "reaction video",
        "#video",
        "#short",
        "shorts",
    )

    fun shouldFetchSupplementBrowseId(browseId: String, config: HomeFeedFilterConfig): Boolean {
        if (config.zenMode) return false
        return when (browseId) {
            "FEmusic_new_releases" -> !(config.hideHomeVideos && config.hideHomeNewReleases)
            "FEmusic_explore" -> !(
                (config.hideHomeTrending || config.replaceRawTrendingWithLanguageTrending) &&
                    config.hideHomeNewReleases
                )
            else -> true
        }
    }

    fun isCuratedLanguageShelf(shelf: HomeShelf): Boolean =
        shelf.title.endsWith(LANGUAGE_RECOMMENDATIONS_PREFIX, ignoreCase = true) ||
            shelf.title.startsWith(INDIA_TRENDING_PREFIX, ignoreCase = true)

    fun isNoisyTitle(title: String): Boolean {
        val lower = title.lowercase(Locale.ROOT).trim()
        if (lower.isEmpty()) return true
        return NOISY_TITLE_TOKENS.any { token -> token in lower }
    }

    fun filterShelves(shelves: List<HomeShelf>, config: HomeFeedFilterConfig): List<HomeShelf> {
        val stripVideos = config.zenMode || config.hideHomeVideos
        val stripRawTrending =
            config.zenMode || config.hideHomeTrending || config.replaceRawTrendingWithLanguageTrending
        val stripNewReleases = config.zenMode || config.hideHomeNewReleases

        return shelves.mapNotNull { shelf ->
            val titleLower = shelf.title.trim().lowercase(Locale.ROOT)
            val curated = isCuratedLanguageShelf(shelf)

            if (config.hideRecents && isRecentsTitle(titleLower)) {
                return@mapNotNull null
            }
            if (!curated && stripRawTrending && isRawTrendingShelf(shelf, titleLower)) {
                return@mapNotNull null
            }
            if (!curated && stripNewReleases && (isNewReleaseShelf(shelf, titleLower) || isExploreMoodShelf(titleLower))) {
                return@mapNotNull null
            }
            if (stripVideos && isVideoShelf(shelf, titleLower)) {
                return@mapNotNull null
            }

            val keptItems = if (stripVideos) {
                shelf.items.filterNot { it.isVideo }
            } else {
                shelf.items
            }
            if (keptItems.isEmpty()) null else shelf.copy(items = keptItems)
        }
    }

    /**
     * Places curated preferred-language shelves immediately after Recents / Listen again
     * (or at the top when neither is present) while replacing any older copies.
     */
    fun insertLanguageShelves(
        existing: List<HomeShelf>,
        languageShelves: List<HomeShelf>,
    ): List<HomeShelf> {
        val withoutOld = removeLanguageShelves(existing)
        if (languageShelves.isEmpty()) return withoutOld
        val anchorIndex = withoutOld.indexOfLast { isRecentsTitle(it.title.trim().lowercase(Locale.ROOT)) }
        val insertAt = if (anchorIndex >= 0) anchorIndex + 1 else 0
        return buildList(withoutOld.size + languageShelves.size) {
            addAll(withoutOld.subList(0, insertAt))
            addAll(languageShelves)
            addAll(withoutOld.subList(insertAt, withoutOld.size))
        }
    }

    fun removeLanguageShelves(existing: List<HomeShelf>): List<HomeShelf> =
        existing.filterNot(::isCuratedLanguageShelf)

    private fun isRecentsTitle(titleLower: String): Boolean =
        titleLower == "recents" || titleLower == "recently played"

    private fun isVideoShelf(shelf: HomeShelf, titleLower: String): Boolean =
        shelf.layout == ShelfLayout.VIDEO ||
            titleLower == "videos" ||
            titleLower == "music videos" ||
            titleLower.contains("music video")

    private fun isRawTrendingShelf(shelf: HomeShelf, titleLower: String): Boolean =
        titleLower == "trending" ||
            titleLower == "charts" ||
            titleLower == "top music videos" ||
            titleLower == "daily top music videos" ||
            shelf.moreBrowseId == "FEmusic_charts"

    private fun isNewReleaseShelf(shelf: HomeShelf, titleLower: String): Boolean =
        titleLower == "albums & singles" ||
            titleLower == "new albums & singles" ||
            titleLower == "new releases" ||
            shelf.moreBrowseId == "FEmusic_new_releases_albums"

    private fun isExploreMoodShelf(titleLower: String): Boolean =
        titleLower == "moods & genres"
}

/**
 * Fetches curated Home shelves for the user's preferred music languages
 * (and curated India Trending in those languages) instead of YouTube's raw
 * unpersonalized Explore/Trending chart.
 */
object LanguageRecommendations {
    private const val CACHE_TTL_MS = 20 * 60 * 1_000L
    private const val FETCH_TIMEOUT_MS = 12_000L
    private const val MAX_SONGS_PER_SHELF = 20

    private data class CacheKey(
        val codes: List<String>,
        val includeIndiaTrending: Boolean,
    )

    private data class CachedShelves(
        val fetchedAtMs: Long,
        val shelves: List<HomeShelf>,
    )

    private val lock = Any()
    private var cached: Pair<CacheKey, CachedShelves>? = null

    fun clearCache() {
        synchronized(lock) { cached = null }
    }

    suspend fun loadShelves(
        languages: List<MusicLanguage>,
        includeIndiaTrending: Boolean,
    ): List<HomeShelf> {
        if (languages.isEmpty()) return emptyList()
        val key = CacheKey(languages.map { it.code }, includeIndiaTrending)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            cached?.let { (existingKey, entry) ->
                if (existingKey == key && now - entry.fetchedAtMs < CACHE_TTL_MS && entry.shelves.isNotEmpty()) {
                    return entry.shelves
                }
            }
        }

        val shelves = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            coroutineScope {
                val recJob = async {
                    buildShelf(
                        title = recommendationTitle(languages),
                        subtitle = "Curated ${languageSummary(languages)} picks",
                        queriesPerLanguage = languages.map { it.recommendationQueries },
                    )
                }
                val trendingJob = if (includeIndiaTrending) {
                    async {
                        buildShelf(
                            title = indiaTrendingTitle(languages),
                            subtitle = "Popular India hits in ${languageSummary(languages)}",
                            queriesPerLanguage = languages.map { it.indiaTrendingQueries },
                        )
                    }
                } else {
                    null
                }
                listOfNotNull(recJob.await(), trendingJob?.await())
            }
        }.orEmpty()

        if (shelves.isNotEmpty()) {
            synchronized(lock) {
                cached = key to CachedShelves(System.currentTimeMillis(), shelves)
            }
        }
        return shelves
    }

    fun recommendationTitle(languages: List<MusicLanguage>): String = when (languages.size) {
        0 -> "Language Recommendations"
        1 -> "${languages.first().label} Recommendations"
        2 -> "${languages[0].label} & ${languages[1].label} Recommendations"
        else -> "Preferred Language Recommendations"
    }

    fun indiaTrendingTitle(languages: List<MusicLanguage>): String = when (languages.size) {
        0 -> HomeFeedPolicy.INDIA_TRENDING_PREFIX
        1 -> "${HomeFeedPolicy.INDIA_TRENDING_PREFIX} · ${languages.first().label}"
        2 -> "${HomeFeedPolicy.INDIA_TRENDING_PREFIX} · ${languages[0].label} & ${languages[1].label}"
        else -> "${HomeFeedPolicy.INDIA_TRENDING_PREFIX} · Selected Languages"
    }

    private fun languageSummary(languages: List<MusicLanguage>): String =
        languages.joinToString(", ") { it.label }

    private suspend fun buildShelf(
        title: String,
        subtitle: String,
        queriesPerLanguage: List<List<String>>,
    ): HomeShelf? = coroutineScope {
        val perLanguageLists = queriesPerLanguage.map { queries ->
            async { fetchSongsForQueries(queries) }
        }.awaitAll()

        val merged = interleaveDistinctSongs(perLanguageLists)
            .filterNot { HomeFeedPolicy.isNoisyTitle(it.title) }
            .take(MAX_SONGS_PER_SHELF)

        if (merged.isEmpty()) return@coroutineScope null
        HomeShelf(
            title = title,
            subtitle = subtitle,
            items = merged.map { song ->
                ShelfItem(
                    title = song.title,
                    subtitle = song.artist,
                    thumbnailUrl = song.thumbnailUrl,
                    videoId = song.videoId,
                    browseId = null,
                    isVideo = false,
                )
            },
            layout = ShelfLayout.LIST,
        )
    }

    private suspend fun fetchSongsForQueries(queries: List<String>): List<Song> {
        val collected = mutableListOf<Song>()
        for (query in queries) {
            val playlistResults = YtMusicRepository.search(query, SearchFilter.PLAYLISTS)
                .getOrNull()
                .orEmpty()
                .mapNotNull { (it as? SearchResult.Browse)?.item?.browseId }
                .take(2)

            for (browseId in playlistResults) {
                val playlistId = browseId.removePrefix("VL")
                val tracks = YtMusicRepository.playlistAsAudio(playlistId)
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: YtMusicRepository.browseSongs(browseId).getOrNull()?.songs.orEmpty()
                collected += tracks
                if (collected.size >= MAX_SONGS_PER_SHELF) break
            }
            if (collected.size >= MAX_SONGS_PER_SHELF) break
        }

        if (collected.size < 8 && queries.isNotEmpty()) {
            val fallbackSongs = YtMusicRepository.search(queries.first(), SearchFilter.SONGS)
                .getOrNull()
                .orEmpty()
                .mapNotNull { row ->
                    when (row) {
                        is SearchResult.TopTrack -> row.song
                        is SearchResult.Track -> row.song
                        is SearchResult.Browse -> null
                    }
                }
            collected += fallbackSongs
        }
        return collected
    }

    fun interleaveDistinctSongs(groups: List<List<Song>>): List<Song> {
        if (groups.isEmpty()) return emptyList()
        val seenIds = HashSet<String>()
        val seenTitleArtist = HashSet<String>()
        val iterators = groups.map { it.iterator() }
        val result = mutableListOf<Song>()
        var progressed = true
        while (progressed) {
            progressed = false
            for (iterator in iterators) {
                while (iterator.hasNext()) {
                    val song = iterator.next()
                    val key = "${song.title.trim().lowercase(Locale.ROOT)}|${song.artist.trim().lowercase(Locale.ROOT)}"
                    if (seenIds.add(song.videoId) && seenTitleArtist.add(key)) {
                        result += song
                        progressed = true
                        break
                    }
                }
            }
        }
        return result
    }
}
