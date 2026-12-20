package com.music.bitchord.data.listenbrainz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One listen from `GET /1/user/{user}/listens`. */
data class LbListen(
    val listenedAt: Long,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long?,
    val recordingMbid: String?,
)

data class LbListensPage(val listens: List<LbListen>)

/**
 * Reader for ListenBrainz's listen-history endpoint.
 *
 * The endpoint's payload is shaped like:
 *
 * ```json
 * {"payload":{"count":2,"listens":[
 *   {"listened_at":1714564800,"track_metadata":{
 *     "artist_name":"Radiohead","track_name":"Creep","release_name":"Pablo Honey",
 *     "additional_info":{"duration_ms":238000,"recording_mbid":"..."}}}]}}
 * ```
 *
 * `recording_mbid` can also arrive under `mbid_mapping`, depending on how the
 * listen was mapped; both are read. A listen with no title, artist or
 * timestamp is dropped rather than imported as an empty row.
 */
object ListenBrainzListens {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String): LbListensPage {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return LbListensPage(emptyList())
        val payload = root["payload"] as? JsonObject ?: return LbListensPage(emptyList())
        val listens = (payload["listens"] as? JsonArray).orEmpty()
        return LbListensPage(
            listens = listens.mapNotNull { element ->
                (element as? JsonObject)?.let(::parseListenObject)
            },
        )
    }

    /** One listen object, as returned by `/listens` or stored in an export JSONL file. */
    fun parseListenObject(item: JsonObject): LbListen? {
        val metadata = item["track_metadata"] as? JsonObject ?: return null
        // `/listens` sends an integer, but the export archive serializes
        // `listened_at` as a JSON float (e.g. 1714564800.0).
        val listenedAt = (item["listened_at"] as? JsonPrimitive)?.contentOrNull?.let {
            it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong()
        } ?: return null
        val title = metadata.string("track_name") ?: return null
        val artist = metadata.string("artist_name") ?: return null
        val additional = metadata["additional_info"] as? JsonObject
        val mapping = metadata["mbid_mapping"] as? JsonObject
        val durationMs = (additional?.get("duration_ms") as? JsonPrimitive)
            ?.contentOrNull
            ?.toDoubleOrNull()
            ?.toLong()
            ?.takeIf { it > 0 }
        return LbListen(
            listenedAt = listenedAt,
            title = title,
            artist = artist,
            album = metadata.string("release_name"),
            durationMs = durationMs,
            recordingMbid = additional?.string("recording_mbid")
                ?: mapping?.string("recording_mbid")
                ?: metadata.string("recording_mbid"),
        )
    }

    /** The `recording_mbid` from `GET /1/metadata/lookup/`, or null when no match was found. */
    fun parseRecordingMbid(body: String): String? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        return (root["recording_mbid"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
