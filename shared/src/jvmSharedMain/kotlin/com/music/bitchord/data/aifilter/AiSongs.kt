package com.music.bitchord.data.aifilter

import com.music.bitchord.data.Http
import com.music.bitchord.data.lyrics.LyricsTranslation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/**
 * AI-generated songs: keeping them out of search, quick picks and radio, and badging them.
 *
 * Ported from Laya (github.com/impin2rex/Laya, GPL-3.0), reworked for wavr's HTTP client.
 * The verdict comes from AiSList (github.com/Override92/AiSList, aisloplist.com, CC BY-NC 4.0),
 * a community list of YouTube channels that publish AI-generated content. The list is fetched
 * from GitHub at run time and cached on the device; it is never bundled with the app.
 * A song is checked by its uploader's @handle, read from YouTube's public oEmbed answer.
 * Songs from auto-generated "Topic" channels have no handle and cannot be matched.
 */
object AiSongs {
    /** Whether AI songs are hidden. [com.music.bitchord.data.settings.AppSettings] owns the saved value. */
    val hide = MutableStateFlow(true)

    private val flaggedIds = MutableStateFlow<Set<String>>(emptySet())

    /** Video ids known to be AI-generated. Grows as songs are checked; drives the "AI" badge. */
    val flagged: StateFlow<Set<String>> = flaggedIds.asStateFlow()

    fun isAi(videoId: String?): Boolean = videoId != null && videoId in flaggedIds.value

    /** [items] without the AI songs among them, when [hide] is on. Unchecked songs are looked up for up to [waitMs]. */
    suspend fun <T> keep(items: List<T>, waitMs: Long = KEEP_WAIT_MS, videoId: (T) -> String?): List<T> {
        if (!hide.value || items.isEmpty()) return items
        val ids = items.mapNotNull(videoId)
        runCatching { withTimeoutOrNull(waitMs) { check(ids) } }
        val flags = flaggedIds.value
        return items.filter { videoId(it) !in flags }
    }

    /** Looks [videoIds] up in the background, for badges on rows that were not filtered. */
    fun request(videoIds: Collection<String>) {
        if (!hide.value || videoIds.isEmpty()) return
        scope.launch { runCatching { check(videoIds) } }
    }

    suspend fun check(videoIds: Collection<String>) = withContext(Dispatchers.IO) {
        load()
        val unknown = videoIds.filter { it.isNotBlank() && !uploaders.containsKey(it) }.distinct()
        if (unknown.isEmpty()) return@withContext
        val found = coroutineScope {
            unknown.map { id -> async { lookups.withPermit { uploaderOf(id) }?.let { id to it } } }.awaitAll()
        }.filterNotNull()
        if (found.isNotEmpty()) {
            diskMutex.withLock {
                found.forEach { (id, handle) -> uploaders[id] = handle }
                append(found)
            }
            refreshFlagged()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadMutex = Mutex()
    private val diskMutex = Mutex()
    private val lookups = Semaphore(LOOKUP_CONCURRENCY)
    private val json = Json { ignoreUnknownKeys = true }
    private val directory: File? get() = LyricsTranslation.cacheDir?.let { File(it, DIRECTORY) }

    @Volatile
    private var blocklist: Set<String> = emptySet()

    /** Video id to its uploader's lowercased handle, or "" when the uploader has none. */
    private val uploaders = ConcurrentHashMap<String, String>()

    @Volatile
    private var loadedAt = 0L

    @Volatile
    private var blocklistSource: String? = null

    /** Reads the list, asking GitHub at most once a day whether it changed. Offline, the saved copy stands. */
    private suspend fun load() = loadMutex.withLock {
        val now = System.currentTimeMillis()
        if (loadedAt != 0L && now - loadedAt < LIST_CHECK_INTERVAL_MS) return@withLock
        if (loadedAt == 0L) readUploaders()
        val dir = directory
        val list = dir?.let { File(it, LIST_FILE) }
        val stamp = dir?.let { File(it, STAMP_FILE) }
        val saved = list?.takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
        val checkedAt = stamp?.takeIf { it.exists() }?.lastModified()
        val text = if (saved != null && checkedAt != null && now - checkedAt < LIST_CHECK_INTERVAL_MS) {
            saved
        } else {
            val fetched = fetchList()
            if (fetched != null) {
                dir?.mkdirs()
                list?.let { runCatching { it.writeText(fetched) } }
                stamp?.let { runCatching { it.writeText(now.toString()) } }
                fetched
            } else saved
        }
        if (text != null && text !== blocklistSource) {
            blocklist = parseBlocklist(text)
            blocklistSource = text
        }
        loadedAt = now
        refreshFlagged()
    }

    private fun fetchList(): String? = runCatching {
        val client = Http.client.newBuilder().callTimeout(3, java.util.concurrent.TimeUnit.MINUTES).build()
        val request = Request.Builder().url(LIST_URL).build()
        client.newCall(request).execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    private fun readUploaders() {
        val file = directory?.let { File(it, UPLOADERS_FILE) } ?: return
        if (!file.exists()) return
        runCatching {
            file.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) uploaders[line.substring(0, tab)] = line.substring(tab + 1)
            }
        }
    }

    private fun append(found: List<Pair<String, String>>) {
        val dir = directory ?: return
        runCatching {
            dir.mkdirs()
            File(dir, UPLOADERS_FILE).appendText(found.joinToString("") { (id, handle) -> "$id\t$handle\n" })
        }
    }

    private fun refreshFlagged() {
        val list = blocklist
        if (list.isEmpty()) return
        flaggedIds.value = uploaders.entries.filter { it.value.isNotEmpty() && it.value in list }.map { it.key }.toSet()
    }

    /** [videoId]'s uploader handle, "" when it has none, or null when the lookup should be retried later. */
    private fun uploaderOf(videoId: String): String? = runCatching {
        val url = "https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=$videoId"
        val client = Http.client.newBuilder().callTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            when {
                response.isSuccessful ->
                    handleOf(json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject["author_url"]?.jsonPrimitive?.contentOrNull)
                response.code in setOf(400, 401, 403, 404) -> ""
                else -> null
            }
        }
    }.getOrNull()

    /** The lowercased handle in an oEmbed `author_url`, or "" for a channel-id URL (a Topic channel). */
    internal fun handleOf(authorUrl: String?): String =
        authorUrl?.substringAfter("/@", "")?.substringBefore('/')
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.lowercase().orEmpty()

    /** AiSList's text: one `@handle` per line, other lines are comments or channel ids. */
    internal fun parseBlocklist(text: String): Set<String> =
        text.lineSequence().map { it.trim() }.filter { it.startsWith("@") }
            .map { it.removePrefix("@").lowercase() }.toHashSet()

    private const val LIST_URL = "https://raw.githubusercontent.com/Override92/AiSList/main/AiSList/aislist_blocklist.txt"
    private const val DIRECTORY = "ai_filter"
    private const val LIST_FILE = "aislist_blocklist.txt"
    private const val UPLOADERS_FILE = "uploaders.tsv"
    private const val STAMP_FILE = "aislist_checked.txt"
    private const val LIST_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val LOOKUP_CONCURRENCY = 8
    private const val KEEP_WAIT_MS = 4_000L
}
