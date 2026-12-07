package com.music.bitchord.data.canvas

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.AppleCatalogue
import com.music.bitchord.data.Http
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.theme.ArtworkKeyColors
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Apple Music's immersive header for an album: the portrait `tallArtwork` the
 * album page carries, which for major releases is the title treatment itself
 * (the IGOR portrait, the thank-u-next mauve sheet) rather than the square
 * sleeve. Unlike artist pages there is no separate logo asset — album headers
 * never embed one — so the tall art is what there is to borrow.
 *
 * [tallUrl] is the portrait at 900px wide; [background] and [accent] are
 * Apple's own colours for it (as ARGB), so the page can be tinted without
 * decoding the image to find them. Null tall art — most catalogue albums have
 * none — reads the same as a miss, and the square sleeve stands in.
 */
data class AppleAlbumArt(
    val tallUrl: String,
    val background: Int,
    val accent: Int,
)

/** Apple's colours for this album, in the form the palette takes. */
fun AppleAlbumArt.keyColors() = ArtworkKeyColors(Color(background), Color(accent))

/**
 * Finds [AppleAlbumArt] from an album's title and artist, the same way
 * [AppleArtistArtRepository] finds an artist's header: the iTunes search API
 * turns the title into an Apple collection id, and the album's own
 * music.apple.com page carries its tall art in the JSON it embeds for
 * hydration. That JSON is not an API Apple publishes, so every step here
 * treats a surprise as "no art" — the YouTube header is always underneath.
 *
 * A title is not an identity either — deluxe editions, singles and
 * same-named releases share one — so a candidate is only taken on an exact
 * title match plus an exact artist match or a track the page itself carries.
 * Answers are cached per YouTube browse id. Never throws.
 */
object AppleAlbumArtRepository {

    private const val TAG = "AppleAlbumArt"
    private const val CACHE_SIZE = 64
    private const val TALL_WIDTH = 900
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    private class Entry(val art: AppleAlbumArt?)

    private val cache = object : LinkedHashMap<String, Entry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
            size > CACHE_SIZE
    }

    private val _updates = MutableStateFlow(0)

    /** Ticks whenever a lookup settles, so headers re-read [cached]. */
    val updates: StateFlow<Int> = _updates

    /** What is already known for the YouTube release [browseId], without a request. */
    fun cached(browseId: String): AppleAlbumArt? =
        synchronized(cache) { cache[browseId] }?.art

    /**
     * The tall art for the YouTube release [browseId], billed [albumTitle] by
     * [artistName], or null when Apple has none — or none provably this album.
     * [catalogue] gives the page's own track titles, asked on a cache miss
     * since it may cost a page fetch. Never throws.
     */
    suspend fun artFor(
        browseId: String,
        albumTitle: String,
        artistName: String,
        catalogue: suspend () -> Collection<String>,
    ): AppleAlbumArt? {
        if (albumTitle.isBlank()) return null
        synchronized(cache) { cache[browseId] }?.let { return it.art }
        val titles = AppleCatalogue.keys(runCatching { catalogue() }.getOrDefault(emptyList()))

        // Null here is a network hiccup, not an answer — only a settled result
        // (including a genuine "no tall art") is worth remembering.
        val entry = withContext(Dispatchers.IO) {
            runCatching { lookup(albumTitle, artistName, titles) }
                .onFailure { Log.d(TAG, "lookup failed for $albumTitle: $it") }
                .getOrNull()
        } ?: return null
        synchronized(cache) { cache[browseId] = entry }
        _updates.value++
        return entry.art
    }

    private fun lookup(albumTitle: String, artistName: String, titles: Set<String>): Entry? {
        val wantTitle = AppleCatalogue.titleKey(albumTitle) ?: AppleCatalogue.matchKey(albumTitle)
        if (wantTitle.isEmpty()) return Entry(null)
        val wantArtist = AppleCatalogue.matchKey(artistName)
        val search = get(
            "https://itunes.apple.com/search?term=${URLEncoder.encode(albumTitle, "UTF-8")}" +
                "&entity=album&limit=10",
        ) ?: return null
        val results = JSONObject(search).optJSONArray("results") ?: JSONArray()
        for (i in 0 until results.length()) {
            val r = results.optJSONObject(i) ?: continue
            val name = r.optString("collectionName")
            val key = AppleCatalogue.titleKey(name) ?: AppleCatalogue.matchKey(name)
            if (key != wantTitle) continue
            val id = r.optLong("collectionId").takeIf { it > 0 } ?: continue
            // Same-named releases share the title; the artist or a shared
            // track says which one this is.
            if (wantArtist.isNotEmpty() && AppleCatalogue.matchKey(r.optString("artistName")) != wantArtist &&
                !sharesTracks(id, titles)
            ) {
                Log.d(TAG, "$albumTitle: Apple $name ($id) proves nothing, skipped")
                continue
            }
            val page = r.optString("collectionViewUrl").substringBefore('?')
                .takeIf { it.isNotBlank() }
                ?: "https://music.apple.com/us/album/$id"
            val html = get(page) ?: return null
            return Entry(parse(html, id))
        }
        return Entry(null)
    }

    /** Whether Apple's collection [collectionId] carries a track the page vouches for. */
    private fun sharesTracks(collectionId: Long, titles: Set<String>): Boolean {
        if (titles.isEmpty()) return false
        val body = get("https://itunes.apple.com/lookup?id=$collectionId&entity=song&limit=200")
            ?: return false
        val rows = JSONObject(body).optJSONArray("results") ?: return false
        return (0 until rows.length()).any { i ->
            rows.optJSONObject(i)?.optString("trackName")
                ?.let(AppleCatalogue::titleKey) in titles
        }
    }

    private fun parse(html: String, collectionId: Long): AppleAlbumArt? {
        val marker = html.indexOf("id=\"serialized-server-data\"")
        if (marker < 0) return null
        val start = html.indexOf('>', marker) + 1
        val end = html.indexOf("</script>", start)
        if (start <= 0 || end < 0) return null
        val header = findHeader(JSONObject(html.substring(start, end).let { "{\"d\":$it}" }).get("d"))
            ?: return null
        val tall = header.optJSONObject("tallArtwork")?.optJSONObject("dictionary") ?: return null
        val w = tall.optInt("width").takeIf { it > 0 } ?: return null
        val h = tall.optInt("height").takeIf { it > 0 } ?: return null
        val url = tall.optString("url").fill(TALL_WIDTH, (TALL_WIDTH.toLong() * h / w).toInt())
            ?: return null
        val background = tall.optString("bgColor").toArgb() ?: return null
        return AppleAlbumArt(
            tallUrl = url,
            background = background,
            accent = tall.optString("textColor1").toArgb() ?: background,
        )
    }

    /**
     * The album header item: the object whose id bills it as this collection's
     * header, falling back to any object that pairs tall art with an album
     * descriptor. Shelf items carry artwork of their own, so a bare
     * `tallArtwork` key is not proof enough.
     */
    private fun findHeader(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                if (node.has("tallArtwork")) {
                    val id = node.optString("id")
                    if (id.startsWith("album-detail-header")) return node
                    if (node.optJSONObject("contentDescriptor")?.optString("kind") == "album") return node
                }
                val keys = node.keys()
                while (keys.hasNext()) findHeader(node.opt(keys.next()))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findHeader(node.opt(i))?.let { return it }
        }
        return null
    }

    /** Apple's colours are six hex digits with no prefix. */
    private fun String.toArgb(): Int? =
        takeIf { it.length == 6 }?.toIntOrNull(16)?.let { 0xFF000000.toInt() or it }

    private fun String.fill(w: Int, h: Int): String? {
        if (isBlank() || !contains("{w}")) return null
        return replace("{w}", w.toString())
            .replace("{h}", h.toString())
            .replace("{c}", "bb")
            .replace("{f}", "jpg")
    }

    private fun get(url: String): String? {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body?.string()
        }
    }
}

/** The track titles an album page vouches for, as the evidence [AppleAlbumArtRepository.artFor] checks. */
fun DetailPage.albumTrackTitles(): List<String> =
    (songs as? UiState.Success)?.data.orEmpty().map { it.title }
