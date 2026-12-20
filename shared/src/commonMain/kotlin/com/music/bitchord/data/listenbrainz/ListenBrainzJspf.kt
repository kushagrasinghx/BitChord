package com.music.bitchord.data.listenbrainz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Which ListenBrainz playlist listing a page came from.
 *
 * The three endpoints answer the same JSPF shape but mean different things:
 * [USER] is the user's own collection (including copies they made of
 * generated playlists), [CREATED_FOR] is what ListenBrainz generated for
 * them (Daily Jams, Weekly Exploration, ...), and [COLLABORATOR] is playlists
 * they can edit. The Home page shows them as separate shelves.
 */
enum class LbPlaylistKind { USER, CREATED_FOR, COLLABORATOR }

data class LbPlaylistSummary(
    val mbid: String,
    val title: String,
    val creator: String,
    val annotation: String,
    val kind: LbPlaylistKind,
    val sourcePatch: String?,
    val createdFor: String?,
    val isPublic: Boolean?,
    val date: String?,
    val lastModified: String?,
    val copiedFromDeleted: Boolean,
    val trackCount: Int,
) {
    /**
     * Year in Music playlists are generated once a year and are not useful as
     * a Home shelf next to the weekly ones. ListenBrainz marks them with the
     * `top-discoveries-of-<year>` and `top-missed-recordings-of-<year>` source
     * patches (see `listenbrainz/troi/year_in_music.py`).
     */
    val isYearInMusic: Boolean
        get() = sourcePatch?.let {
            it.startsWith("top-discoveries-of-") ||
                it.startsWith("top-missed-recordings-of-") ||
                it.startsWith("year-in-music")
        } == true

    /** Generated for the user, not one of their own playlists. */
    val isMadeForYou: Boolean
        get() = kind == LbPlaylistKind.CREATED_FOR && !isYearInMusic

    /** A playlist the user created themselves, not a copy of a generated one. */
    val isUserCreated: Boolean
        get() = kind == LbPlaylistKind.USER && sourcePatch == null && createdFor == null
}

data class LbPlaylistPage(
    val playlists: List<LbPlaylistSummary>,
    val total: Int,
    val offset: Int,
    val count: Int,
)

data class LbPlaylistTrack(
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Int?,
    val recordingMbid: String?,
    val caaReleaseMbid: String?,
)

data class LbPlaylistDetail(
    val summary: LbPlaylistSummary,
    val tracks: List<LbPlaylistTrack>,
)

/**
 * Tolerant JSPF reader for the ListenBrainz playlist API.
 *
 * The endpoints document neither the response envelope nor which track fields
 * come back (the OpenAPI page is the only contract, and `fetch_metadata=false`
 * strips title/artist/album/duration entirely), so every field is optional
 * here and a malformed document yields an empty page rather than an exception.
 * Tests use responses recorded from the live API.
 */
object ListenBrainzJspf {

    private const val PLAYLIST_EXTENSION = "https://musicbrainz.org/doc/jspf#playlist"
    private const val TRACK_EXTENSION = "https://musicbrainz.org/doc/jspf#track"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val UUID = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
    )

    fun parsePlaylistsPage(body: String, kind: LbPlaylistKind): LbPlaylistPage {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return LbPlaylistPage(emptyList(), 0, 0, 0)
        val playlists = (root["playlists"] as? JsonArray).orEmpty().mapNotNull { wrapper ->
            val playlist = (wrapper as? JsonObject)?.get("playlist") as? JsonObject
                ?: return@mapNotNull null
            summaryOf(playlist, kind)
        }
        return LbPlaylistPage(
            playlists = playlists,
            total = root.int("playlist_count") ?: playlists.size,
            offset = root.int("offset") ?: 0,
            count = root.int("count") ?: playlists.size,
        )
    }

    /** The single-playlist response, or null when the body is not a playlist. */
    fun parsePlaylist(body: String, kind: LbPlaylistKind = LbPlaylistKind.USER): LbPlaylistDetail? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val playlist = root["playlist"] as? JsonObject ?: return null
        val summary = summaryOf(playlist, kind) ?: return null
        val tracks = (playlist["track"] as? JsonArray).orEmpty().mapNotNull { element ->
            val track = element as? JsonObject ?: return@mapNotNull null
            // fetch_metadata=false returns only identifiers and added_at, which
            // is not enough to show or match a row.
            val title = track.string("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val extension = track.objectOrNull("extension")?.objectOrNull(TRACK_EXTENSION)
            val additional = extension?.objectOrNull("additional_metadata")
            LbPlaylistTrack(
                title = title,
                artist = track.string("creator").orEmpty(),
                album = track.string("album")?.takeIf { it.isNotBlank() },
                durationMs = track.int("duration")?.takeIf { it > 0 },
                recordingMbid = recordingMbid(track.stringList("identifier")),
                caaReleaseMbid = additional?.string("caa_release_mbid")?.takeIf { it.isNotBlank() },
            )
        }
        return LbPlaylistDetail(summary.copy(trackCount = tracks.size), tracks)
    }

    /** `GET /1/validate-token` answers `{..., "user_name": "..."}`. */
    fun parseValidatedUsername(body: String): String? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        return root.string("user_name")?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The playlist UUID inside `https://listenbrainz.org/playlist/<uuid>`. */
    fun playlistMbid(identifier: String?): String? = identifier?.let { UUID.find(it)?.value }

    /** The first recording UUID in a track's identifier list. */
    fun recordingMbid(identifiers: List<String>): String? {
        val recording = identifiers.firstOrNull { it.contains("/recording/") }
        if (recording != null) return UUID.find(recording)?.value
        // Some JSPF producers put the bare recording UUID in the identifier.
        return identifiers.firstOrNull { !it.contains("musicbrainz.org/") }
            ?.let { UUID.find(it)?.value }
    }

    /** ListenBrainz has no playlist cover; the first track's release art does. */
    fun coverArtUrl(caaReleaseMbid: String?): String? =
        caaReleaseMbid?.takeIf { it.isNotBlank() }?.let {
            "https://coverartarchive.org/release/$it/front-250"
        }

    private fun summaryOf(playlist: JsonObject, kind: LbPlaylistKind): LbPlaylistSummary? {
        val identifier = playlist.stringList("identifier").firstOrNull()
        val mbid = playlistMbid(identifier) ?: return null
        val extension = playlist.objectOrNull("extension")?.objectOrNull(PLAYLIST_EXTENSION)
        val additional = extension?.objectOrNull("additional_metadata")
        val algorithm = additional?.objectOrNull("algorithm_metadata")
        return LbPlaylistSummary(
            mbid = mbid,
            title = playlist.string("title").orEmpty(),
            creator = playlist.string("creator") ?: extension?.string("creator").orEmpty(),
            annotation = playlist.string("annotation").orEmpty(),
            kind = kind,
            sourcePatch = algorithm?.string("source_patch")?.takeIf { it.isNotBlank() },
            createdFor = extension?.string("created_for")?.takeIf { it.isNotBlank() },
            isPublic = extension?.boolean("public"),
            date = playlist.string("date"),
            lastModified = extension?.string("last_modified_at"),
            copiedFromDeleted = extension?.boolean("copied_from_deleted") == true,
            trackCount = (playlist["track"] as? JsonArray)?.size ?: 0,
        )
    }
}

/** Newest first, using whichever timestamp the listing carried. */
fun List<LbPlaylistSummary>.newestFirst(limit: Int): List<LbPlaylistSummary> =
    sortedByDescending { it.date ?: it.lastModified ?: "" }.take(limit)

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonObject.boolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.objectOrNull(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.stringList(key: String): List<String> = this[key].stringList()

private fun JsonElement?.stringList(): List<String> = when (this) {
    null, JsonNull -> emptyList()
    is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { value -> value.isNotBlank() } }
    is JsonPrimitive -> listOfNotNull(contentOrNull?.takeIf { it.isNotBlank() })
    else -> emptyList()
}
