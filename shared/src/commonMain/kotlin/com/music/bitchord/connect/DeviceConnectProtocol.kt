package com.music.bitchord.connect

import kotlinx.serialization.Serializable

/**
 * Shared protocol models for Remote Device Playback & Sync.
 * Enables controlling Laptop playback from Mobile (Spotify Connect style),
 * with 6-digit PIN pairing and cross-network synchronization.
 */

@Serializable
enum class DeviceType {
    DESKTOP,
    MOBILE
}

@Serializable
enum class ActiveDeck {
    MOBILE,
    LOCAL,
    LAPTOP
}

@Serializable
data class DeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val isOnline: Boolean = true,
    val lastSeenTimestamp: Long = 0L
)

@Serializable
data class RemoteSong(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val artworkUrl: String? = null,
    val durationMs: Long = 0L
)

@Serializable
data class RemotePlaybackState(
    val currentSong: RemoteSong? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1.0f,
    val queue: List<RemoteSong> = emptyList(),
    val queueIndex: Int = 0,
    val isShuffle: Boolean = false,
    val isRepeat: Boolean = false,
    val timestamp: Long = 0L
)

@Serializable
sealed class RemoteCommand {
    @Serializable
    data object Play : RemoteCommand()

    @Serializable
    data object Pause : RemoteCommand()

    @Serializable
    data object PlayPause : RemoteCommand()

    @Serializable
    data object Next : RemoteCommand()

    @Serializable
    data object Previous : RemoteCommand()

    @Serializable
    data class Seek(val positionMs: Long) : RemoteCommand()

    @Serializable
    data class SetVolume(val volume: Float) : RemoteCommand()

    @Serializable
    data class PlaySong(val song: RemoteSong) : RemoteCommand()

    @Serializable
    data class PlayQueue(val songs: List<RemoteSong>, val startIndex: Int = 0) : RemoteCommand()

    @Serializable
    data class Enqueue(val song: RemoteSong) : RemoteCommand()

    @Serializable
    data class PlayQueueIndex(val index: Int) : RemoteCommand()

    @Serializable
    data class RemoveQueueIndex(val index: Int) : RemoteCommand()

    @Serializable
    data class ReorderQueue(val fromIndex: Int, val toIndex: Int) : RemoteCommand()

    @Serializable
    data object RequestSync : RemoteCommand()
}

@Serializable
data class PairRequest(
    val pin: String,
    val clientDeviceId: String,
    val clientDeviceName: String
)

@Serializable
data class PairResponse(
    val success: Boolean,
    val authToken: String? = null,
    val hostDeviceName: String? = null,
    val error: String? = null
)

@Serializable
data class ConnectPacket(
    val type: String, // "PAIR_REQ", "PAIR_RESP", "STATE_UPDATE", "COMMAND", "HEARTBEAT"
    val authToken: String? = null,
    val senderDeviceId: String,
    val state: RemotePlaybackState? = null,
    val command: RemoteCommand? = null,
    val pairRequest: PairRequest? = null,
    val pairResponse: PairResponse? = null,
    val timestamp: Long = 0L
)
