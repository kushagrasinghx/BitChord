package com.music.bitchord.data.catalogs

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * A user catalog: a fixed list of items somebody curated, installed by link
 * or pasted JSON — no server, no hosting, no uptime. Every item needs a
 * title and an artist, may carry an ISRC, album, artwork URL and duration,
 * and a playlist entry carries its own tracks rather than pointing at a
 * playlist elsewhere.
 *
 * BitChord plays catalogs by resolving each entry to a stream through search,
 * so the ISRC is preserved for exactness but playback matches on
 * title and artist. See [UserCatalogImporter].
 *
 * Parsed with kotlinx.serialization rather than org.json: the Android
 * framework's JSON classes are stubs under unit tests, so anything read
 * through them parses to silence there.
 */
data class UserCatalogItem(
    val title: String,
    val artist: String,
    val isrc: String? = null,
    val album: String? = null,
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    /** Present on playlist entries: the playlist's own songs. */
    val tracks: List<UserCatalogItem> = emptyList(),
) {
    val isPlaylist: Boolean get() = tracks.isNotEmpty()
}

data class UserCatalog(
    val name: String,
    val description: String? = null,
    val items: List<UserCatalogItem>,
)

/**
 * Why a catalog document was refused. Messages name the item index, so a
 * bad row in a long pasted list is easy to find.
 */
class UserCatalogError(message: String) : Exception(message)

/** At most 500 entries per catalog. */
const val USER_CATALOG_MAX_ITEMS = 500

private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/**
 * Parses a user-catalog document: either the full `{name, items, ...}` shape
 * or a bare JSON array of items (which is given a default name).
 */
fun parseUserCatalog(raw: String): Result<UserCatalog> = runCatching {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) throw UserCatalogError("paste a catalog first")
    val element = runCatching { json.parseToJsonElement(trimmed) }
        .getOrElse { throw UserCatalogError("that is not valid JSON") }
    val doc = when (element) {
        is JsonArray -> JsonObject(mapOf("items" to element))
        is JsonObject -> element
        else -> throw UserCatalogError("that is not valid JSON")
    }
    val name = doc.text("name")?.take(60) ?: "Imported catalog"
    val description = doc.text("description")?.take(200)
    val rawItems = doc["items"] as? JsonArray
        ?: throw UserCatalogError("a catalog needs at least one item")
    val items = parseItems(rawItems)
    if (items.isEmpty()) throw UserCatalogError("a catalog needs at least one item")
    if (items.size > USER_CATALOG_MAX_ITEMS) {
        throw UserCatalogError("too many items (at most $USER_CATALOG_MAX_ITEMS)")
    }
    UserCatalog(name = name, description = description, items = items)
}

private fun parseItems(array: JsonArray): List<UserCatalogItem> {
    val seen = LinkedHashSet<String>()
    val out = ArrayList<UserCatalogItem>(array.size.coerceAtMost(USER_CATALOG_MAX_ITEMS + 1))
    array.forEachIndexed { i, element ->
        val obj = element as? JsonObject ?: throw UserCatalogError("item $i: not an object")
        val tracks = obj["tracks"] as? JsonArray
        val item = if (tracks != null) {
            parsePlaylistEntry(i, obj, tracks)
        } else {
            parseTrackEntry(i, obj)
        }
        // Items with a repeated identifier collapse to the first one: the
        // same recording twice in a row is a mistake every time.
        if (seen.add(item.identityKey)) out.add(item)
    }
    return out
}

private fun parseTrackEntry(index: Int, obj: JsonObject): UserCatalogItem {
    val title = obj.text("title") ?: throw UserCatalogError("item $index: title required")
    val artist = obj.text("artist") ?: throw UserCatalogError("item $index: artist required")
    return UserCatalogItem(
        title = title,
        artist = artist,
        isrc = obj.text("isrc")?.takeIf { it.isNotBlank() }?.let { normalizeIsrc(index, it) },
        album = obj.text("album"),
        artworkUrl = obj.text("artworkUrl") ?: obj.text("artworkURL"),
        durationMs = obj.durationMs(index, "durationMs"),
    )
}

private fun parsePlaylistEntry(index: Int, obj: JsonObject, tracks: JsonArray): UserCatalogItem {
    val title = obj.text("title") ?: throw UserCatalogError("item $index: title required")
    if (tracks.size !in 1..100) throw UserCatalogError("item $index: tracks required")
    val songs = tracks.mapIndexed { t, element ->
        val track = element as? JsonObject ?: throw UserCatalogError("item $index: track $t required")
        val trackTitle = track.text("title") ?: throw UserCatalogError("item $index: track $t: title required")
        val trackArtist = track.text("artist") ?: throw UserCatalogError("item $index: track $t: artist required")
        UserCatalogItem(
            title = trackTitle,
            artist = trackArtist,
            isrc = track.text("isrc")?.takeIf { it.isNotBlank() }?.let { normalizeIsrc(index, it) },
            album = track.text("album"),
            durationMs = track.durationMs(index, "track $t: durationMs"),
        )
    }
    return UserCatalogItem(
        title = title,
        artist = obj.text("artist").orEmpty(),
        album = obj.text("album"),
        artworkUrl = obj.text("artworkUrl") ?: obj.text("artworkURL"),
        tracks = songs,
    )
}

private val UserCatalogItem.identityKey: String
    get() = if (isPlaylist) {
        "playlist\n${title.lowercase()}"
    } else {
        val id = isrc?.lowercase() ?: "${title.lowercase()}\n${artist.lowercase()}"
        "track\n$id"
    }

/** Dashes, spaces and lower case are accepted and normalised. */
internal fun normalizeIsrc(index: Int, raw: String): String {
    val cleaned = raw.filter { it.isLetterOrDigit() }.uppercase()
    if (cleaned.length != 12) throw UserCatalogError("item $index: isrc")
    return cleaned
}

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)
        ?.takeUnless { it is JsonNull }
        ?.content
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.take(200)

/**
 * Optional field: absent is fine, but a present value that is not a
 * non-negative number is a mistake worth naming rather than ignoring.
 */
private fun JsonObject.durationMs(index: Int, label: String): Long? {
    val element = this["durationMs"] ?: return null
    if (element is JsonNull) return null
    val ms = (element as? JsonPrimitive)?.longOrNull
    if (ms == null || ms < 0) throw UserCatalogError("item $index: $label must be a number")
    return ms
}
