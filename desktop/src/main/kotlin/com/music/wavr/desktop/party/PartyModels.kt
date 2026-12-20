package com.music.wavr.desktop.party

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The Listen Together wire format, ported one-for-one from the web client
 * (web/app/src/party/models.ts), which mirrors the server's PartyModels.kt.
 * The server speaks camelCase; rename a field on both sides or not at all.
 */

val partyJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

/** A song as the party knows it: enough to name and show it. How each device plays it is its own business. */
@Serializable
data class PartyTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationMs: Long? = null,
    val fromAutoplay: Boolean = false,
)

@Serializable
data class PartyMember(
    val memberId: String,
    val userId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val isHost: Boolean = false,
    val connected: Boolean = false,
    val joinedAtMs: Long = 0,
    val lastSeenMs: Long = 0,
)

@Serializable
data class PartyPlayback(
    val seq: Long = 0,
    val track: PartyTrack? = null,
    val queueSeq: Long = 0,
    val queueLength: Int = 0,
    val queueIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val anchorMs: Long = 0,
    /** The server's own reading at the instant it sent the frame. */
    val effectivePositionMs: Long = 0,
    val updatedBy: String? = null,
    val startedBy: String? = null,
    val startedByName: String? = null,
    val autoplayEnabled: Boolean = false,
    val updatedAtMs: Long = 0,
)

@Serializable
data class PartyQueue(
    val seq: Long = 0,
    val index: Int = 0,
    val items: List<PartyTrack> = emptyList(),
)

@Serializable
data class PartySnapshot(
    val code: String = "",
    val createdAtMs: Long = 0,
    val maxMembers: Int = 5,
    val hostOnlyControl: Boolean = false,
    val members: List<PartyMember> = emptyList(),
    val playback: PartyPlayback = PartyPlayback(),
    val queue: PartyQueue = PartyQueue(),
    val serverMs: Long = 0,
)

@Serializable
data class PartyMembership(
    val code: String,
    val token: String,
    val you: PartyMember,
    val party: PartySnapshot,
    val serverMs: Long = 0,
)

/** Who joins a party. The web client derives this from the YouTube sign-in; the desktop has none, so it persists its own. */
@Serializable
data class PartyIdentity(
    val userId: String,
    val deviceId: String,
    val displayName: String,
    val avatarUrl: String? = null,
)

fun parseFrame(text: String): JsonObject? =
    runCatching { partyJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
