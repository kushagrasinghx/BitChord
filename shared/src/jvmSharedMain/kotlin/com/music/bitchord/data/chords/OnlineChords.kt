package com.music.azmusic.data.chords

import com.music.azmusic.data.Http
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Public chord pages only; no authentication, paywall bypass or generated chords. */
enum class ChordSource(val label: String, val host: String) {
    ULTIMATE_GUITAR("Ultimate Guitar", "tabs.ultimate-guitar.com"),
    CHORDTELA("Chordtela", "www.chordtela.com"),
    CHORD_INDONESIA("Chord Indonesia", "www.chordindonesia.com"),
}
data class ChordVersion(val title: String, val artist: String, val version: String, val url: String,
    val source: ChordSource = ChordSource.ULTIMATE_GUITAR)
data class ChordSearchResult(val versions: List<ChordVersion>, val unavailable: List<ChordSource>)
data class OnlineChordChart(val version: ChordVersion, val text: String)

data class ChordSearchProgress(
    val versions: List<ChordVersion> = emptyList(),
    val unavailable: List<ChordSource> = emptyList(),
    val pending: List<ChordSource> = ChordSource.entries.toList(),
)

private data class ProviderChordResult(val source: ChordSource, val versions: List<ChordVersion>, val failed: Boolean)

/** The injectable boundary lets tests exercise concurrency/cancellation without live websites. */
internal fun chordSearchFlow(fetch: suspend (ChordSource) -> List<ChordVersion>): Flow<ChordSearchProgress> =
    channelFlow {
        ChordSource.entries.forEach { source ->
            launch {
                val result = try { ProviderChordResult(source, fetch(source), false) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { ProviderChordResult(source, emptyList(), true) }
                send(result)
            }
        }
    }.runningFold(ChordSearchProgress()) { state, result ->
        state.copy(
            versions = (state.versions + result.versions).distinctBy { it.url }
                .sortedWith(compareBy({ it.source.ordinal }, { it.title }, { it.version })),
            unavailable = if (result.failed) (state.unavailable + result.source).sortedBy { it.ordinal } else state.unavailable,
            pending = state.pending - result.source,
        )
    }

object OnlineChords {
    private val client by lazy {
        Http.transportClient.newBuilder().callTimeout(10, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS).build()
    }
    private val cache = object : LinkedHashMap<String, OnlineChordChart>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OnlineChordChart>?) = size > 16
    }

    /** Emits immediately and after each provider, so a slow source cannot hide fast results. */
    fun searchUpdates(title: String, artist: String): Flow<ChordSearchProgress> =
        chordSearchFlow { provider -> searchProvider(provider, title, artist) }

    suspend fun search(title: String, artist: String): ChordSearchResult =
        searchUpdates(title, artist).last().let { ChordSearchResult(it.versions, it.unavailable) }

    private suspend fun searchProvider(provider: ChordSource, title: String, artist: String): List<ChordVersion> {
        require(title.isNotBlank()) { "Missing song title" }
        val query = "$artist $title".trim().take(300)
        val url = when (provider) {
            ChordSource.ULTIMATE_GUITAR -> "https://www.ultimate-guitar.com/search.php".toHttpUrl().newBuilder()
                .addQueryParameter("search_type", "title").addQueryParameter("value", query).build()
            ChordSource.CHORDTELA -> "https://www.chordtela.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query).build()
            ChordSource.CHORD_INDONESIA -> "https://www.chordindonesia.com/".toHttpUrl().newBuilder()
                .addQueryParameter("s", query).build()
        }
        val html = get(url.toString())
        return withContext(Dispatchers.Default) {
            if (provider == ChordSource.ULTIMATE_GUITAR) parseChordSearch(html)
            else parseIndonesianChordSearch(html, provider)
        }
    }

    suspend fun chart(version: ChordVersion): OnlineChordChart {
        require(isChordPage(version.url, version.source)) { "Unsupported chord source" }
        synchronized(cache) { cache[version.url] }?.let { return it }
        val html = get(version.url)
        val text = withContext(Dispatchers.Default) {
            if (version.source == ChordSource.ULTIMATE_GUITAR) parseChordPage(html)
            else parseIndonesianChordPage(html, version.source)
        }
        check(text.isNotBlank()) { "Chord content unavailable" }
        return OnlineChordChart(version, text).also { synchronized(cache) { cache[version.url] = it } }
    }

    private suspend fun get(url: String): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).header("User-Agent", "BitChord").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        check(it.isSuccessful) { "Chord provider HTTP ${it.code}" }
                        val source = it.body?.source() ?: error("Empty provider response")
                        // Bound untrusted responses, including chunked bodies.
                        source.request(2_000_001)
                        val bytes = source.buffer.readByteArray()
                        check(bytes.size <= 2_000_000) { "Chord response too large" }
                        bytes.toString(Charsets.UTF_8)
                    }
                    if (continuation.isActive) continuation.resume(text)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        })
    }
}

internal fun isChordPage(url: String, source: ChordSource = ChordSource.ULTIMATE_GUITAR): Boolean {
    val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return false
    val hostAllowed = when (source) {
        ChordSource.ULTIMATE_GUITAR -> parsed.host == source.host
        else -> parsed.host == source.host || parsed.host == source.host.removePrefix("www.")
    }
    return parsed.scheme == "https" && hostAllowed && parsed.port == 443 &&
        parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.query == null &&
        when (source) {
            ChordSource.ULTIMATE_GUITAR -> parsed.encodedPath.startsWith("/tab/")
            else -> parsed.encodedPath.endsWith(".html") && !parsed.encodedPath.contains("/search/")
        }
}

/** Provider-specific article links, never arbitrary links from advertisements. */
internal fun parseIndonesianChordSearch(html: String, source: ChordSource): List<ChordVersion> {
    require(source != ChordSource.ULTIMATE_GUITAR)
    val document = Jsoup.parse(html, "https://${source.host}/")
    val selector = when (source) {
        ChordSource.CHORDTELA -> "h2.post-title a, h3.post-title a, .post-title.entry-title a"
        else -> "h2.entry-title a, h1.entry-title a, .post h2 a"
    }
    val links = document.select(selector)
    // A known empty search is different from a challenge or changed markup.
    check(links.isNotEmpty() || document.select(".no-results, .not-found, .status-msg-body").isNotEmpty()) {
        "Chord search format unavailable"
    }
    return links.mapNotNull { link ->
        val url = link.absUrl("href")
        if (!isChordPage(url, source)) return@mapNotNull null
        val heading = link.text().replace(Regex("(?i)^(?:chord(?: gitar)?|kunci gitar)\\s+"), "")
            .replace(Regex("(?i)\\s+(?:chord(?: gitar)?|kunci gitar)(?: dasar| mudah)?$"), "").trim()
        val parts = heading.split(" - ", " – ", limit = 2)
        // Unknown artist stays unknown: it must not qualify for auto-selection.
        ChordVersion(parts.last().trim(), if (parts.size == 2) parts.first().trim() else "",
            "", url, source)
    }.distinctBy { it.url }.take(12)
}

internal fun parseIndonesianChordPage(html: String, source: ChordSource): String {
    require(source != ChordSource.ULTIMATE_GUITAR)
    val document = Jsoup.parse(html)
    val selector = when (source) {
        ChordSource.CHORDTELA -> ".telabox pre, .post-body pre, .post-body .chord, .post-body #chord"
        else -> ".entry-content pre, .entry-content .chord, .entry-content #chord"
    }
    val content = document.selectFirst(selector) ?: error("Chord chart format unavailable")
    content.select("script, style, iframe, ins, .adsbygoogle").remove()
    // Preserve line breaks/spaces from preformatted guitar charts.
    content.select("br").forEach { it.replaceWith(org.jsoup.nodes.TextNode("\n")) }
    val text = content.wholeText().trim().take(50_000)
    check(text.isNotBlank()) { "Empty chord chart" }
    return bracketChordLines(text)
}

/** Convert all-chord rows while leaving mixed lyric sentences untouched. */
internal fun bracketChordLines(text: String): String {
    val chord = Regex("[A-G](?:#|b)?(?:maj|min|dim|aug|sus|add|m|M|no|[0-9#+()°ø-])*(?:/[A-G](?:#|b)?)?")
    return text.lineSequence().joinToString("\n") { line ->
        val tokens = Regex("\\S+").findAll(line).toList()
        if (tokens.isNotEmpty() && tokens.all { chord.matches(it.value) }) {
            Regex("\\S+").replace(line) { "[${it.value}]" }
        } else line
    }
}

private fun store(html: String): JsonObject {
    val raw = Jsoup.parse(html).selectFirst(".js-store[data-content]")?.attr("data-content")
        ?: error("Chord provider page format unavailable")
    return Json.parseToJsonElement(raw).jsonObject["store"]?.jsonObject
        ?.get("page")?.jsonObject?.get("data")?.jsonObject ?: error("Missing chord data")
}

internal fun parseChordSearch(html: String): List<ChordVersion> =
    (store(html)["results"] as? JsonArray).orEmpty().mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        fun field(name: String) = (row[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val url = field("tab_url")
        if (field("type") != "Chords" || !isChordPage(url)) return@mapNotNull null
        ChordVersion(field("song_name"), field("artist_name"), field("version"), url)
    }.distinctBy { it.url }.take(12)

internal fun parseChordPage(html: String): String {
    val content = store(html)["tab_view"]?.jsonObject?.get("wiki_tab")?.jsonObject
        ?.get("content")?.jsonPrimitive?.contentOrNull ?: error("No public chord chart")
    return content.replace(Regex("\\[ch](.*?)\\[/ch]"), "[$1]")
        .replace("[tab]", "").replace("[/tab]", "").trim().take(50_000)
}

/** Auto-select only an exact title AND artist; other versions require a tap. */
fun bestChordMatch(versions: List<ChordVersion>, title: String, artist: String): ChordVersion? {
    fun normalized(value: String) = value.lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    return versions.firstOrNull {
        normalized(it.title) == normalized(title) && artist.isNotBlank() && normalized(it.artist) == normalized(artist)
    }
}
