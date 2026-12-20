package com.music.bitchord.data.listenbrainz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One loved recording from ListenBrainz's feedback listing. */
data class LbLovedRecording(
    val recordingMbid: String?,
    val title: String,
    val artist: String,
    val album: String?,
    val artUrl: String?,
    val lovedAt: Long?,
)

data class LbFeedbackPage(
    val recordings: List<LbLovedRecording>,
    val total: Int,
    val offset: Int,
)

/**
 * Reader for `GET /1/feedback/user/{user}/get-feedback`.
 *
 * Only the fields the library needs are read; a listen's metadata is as
 * tolerant as the playlist reader's, since ListenBrainz returns whichever
 * fields MusicBrainz could map.
 */
object ListenBrainzFeedback {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String): LbFeedbackPage {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return LbFeedbackPage(emptyList(), 0, 0)
        val items = (root["feedback"] as? JsonArray).orEmpty()
        val recordings = items.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val metadata = item["track_metadata"] as? JsonObject ?: return@mapNotNull null
            val title = metadata.string("track_name") ?: return@mapNotNull null
            val artist = metadata.string("artist_name") ?: return@mapNotNull null
            val mapping = metadata["mbid_mapping"] as? JsonObject
            val caa = mapping?.string("caa_release_mbid")
            LbLovedRecording(
                recordingMbid = item.string("recording_mbid") ?: mapping?.string("recording_mbid"),
                title = title,
                artist = artist,
                album = metadata.string("release_name"),
                artUrl = caa?.let { ListenBrainzJspf.coverArtUrl(it) },
                lovedAt = (item["created"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
            )
        }
        return LbFeedbackPage(
            recordings = recordings,
            total = (root["total_count"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: recordings.size,
            offset = (root["offset"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0,
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
