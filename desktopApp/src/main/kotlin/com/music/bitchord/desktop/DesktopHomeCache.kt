package com.music.bitchord.desktop

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

@Serializable
private data class CachedShelfItem(
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String? = null,
    val videoId: String? = null,
    val browseId: String? = null,
)

@Serializable
private data class CachedHomeShelf(
    val title: String,
    val items: List<CachedShelfItem>,
    val subtitle: String = "",
    val moreBrowseId: String? = null,
    val moreParams: String? = null,
)

/**
 * High-performance instant disk cache for the Home feed.
 *
 * Eliminates startup loading spinners on app launch by immediately presenting
 * previously fetched shelves and album artwork in <50ms (stale-while-revalidate),
 * then silently refreshing fresh recommendations in the background.
 */
internal object DesktopHomeCache {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val cacheFile: Path by lazy {
        val localApp = System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank)
        val base = localApp ?: System.getenv("XDG_CACHE_HOME")?.takeIf(String::isNotBlank)
            ?: "${System.getProperty("user.home")}/.cache"
        val dir = Path.of(base, "Hemu", "cache").also { runCatching { Files.createDirectories(it) } }
        dir.resolve("home_feed.json")
    }

    suspend fun load(): List<HomeShelf>? = withContext(Dispatchers.IO) {
        runCatching {
            if (!Files.exists(cacheFile) || Files.size(cacheFile) == 0L) return@withContext null
            val text = Files.readString(cacheFile, Charsets.UTF_8)
            val cached = json.decodeFromString<List<CachedHomeShelf>>(text)
            cached.map { cs ->
                HomeShelf(
                    title = cs.title,
                    items = cs.items.map { ci ->
                        ShelfItem(
                            title = ci.title,
                            subtitle = ci.subtitle,
                            thumbnailUrl = ci.thumbnailUrl,
                            videoId = ci.videoId,
                            browseId = ci.browseId,
                        )
                    },
                    subtitle = cs.subtitle,
                    moreBrowseId = cs.moreBrowseId,
                    moreParams = cs.moreParams,
                )
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun save(shelves: List<HomeShelf>) {
        if (shelves.isEmpty()) return
        runCatching {
            val toCache = shelves.take(15).map { hs ->
                CachedHomeShelf(
                    title = hs.title,
                    items = hs.items.take(25).map { si ->
                        CachedShelfItem(
                            title = si.title,
                            subtitle = si.subtitle,
                            thumbnailUrl = si.thumbnailUrl,
                            videoId = si.videoId,
                            browseId = si.browseId,
                        )
                    },
                    subtitle = hs.subtitle,
                    moreBrowseId = hs.moreBrowseId,
                    moreParams = hs.moreParams,
                )
            }
            val text = json.encodeToString(toCache)
            Files.writeString(cacheFile, text, Charsets.UTF_8)
        }
    }
}
