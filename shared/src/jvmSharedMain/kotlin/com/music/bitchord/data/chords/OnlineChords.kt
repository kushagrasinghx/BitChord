package com.music.azmusic.data.chords

import com.music.azmusic.data.Http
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
data class ChordVersion(val title: String, val artist: String, val version: String, val url: String)
data class OnlineChordChart(val version: ChordVersion, val text: String)

object OnlineChords {
    private val client by lazy {
        Http.transportClient.newBuilder().callTimeout(10, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS).build()
    }
    private val cache = object : LinkedHashMap<String, OnlineChordChart>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OnlineChordChart>?) = size > 16
    }

    suspend fun search(title: String, artist: String): List<ChordVersion> {
        require(title.isNotBlank()) { "Missing song title" }
        val url = "https://www.ultimate-guitar.com/search.php".toHttpUrl().newBuilder()
            .addQueryParameter("search_type", "title")
            .addQueryParameter("value", "$artist $title".trim().take(300)).build()
        return withContext(Dispatchers.Default) { parseChordSearch(get(url.toString())) }
    }

    suspend fun chart(version: ChordVersion): OnlineChordChart {
        require(isChordPage(version.url)) { "Unsupported chord source" }
        synchronized(cache) { cache[version.url] }?.let { return it }
        val text = withContext(Dispatchers.Default) { parseChordPage(get(version.url)) }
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

internal fun isChordPage(url: String): Boolean {
    val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return false
    return parsed.scheme == "https" && parsed.host == "tabs.ultimate-guitar.com" && parsed.port == 443 &&
        parsed.encodedPath.startsWith("/tab/") && parsed.username.isEmpty() && parsed.password.isEmpty()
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
