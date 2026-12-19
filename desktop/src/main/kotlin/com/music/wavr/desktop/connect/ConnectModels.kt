/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.wavr.desktop.connect

/**
 * Core-local data types for Spotify Connect presence, remote devices, and transport commands.
 */

object ConnectPlaybackState {
    const val IDLE: Int = 0
    const val BUFFERING: Int = 1
    const val PLAYING: Int = 2
    const val PAUSED: Int = 3
    const val ERROR: Int = 4
}

object ConnectRepeatMode {
    const val OFF: Int = 0
    const val TRACK: Int = 1
    const val CONTEXT: Int = 2
}

object ConnectPauseReason {
    const val NONE: Int = 0
    const val USER: Int = 1
    const val AUDIO_FOCUS_LOSS: Int = 2
}

object ConnectBadgeLevel {
    const val NEUTRAL: Int = 0
    const val OK: Int = 1
    const val WARN: Int = 2
    const val ERROR: Int = 3
}

object ConnectCommandType {
    const val PAUSE: Int = 1
    const val RESUME: Int = 2
    const val SKIP_NEXT: Int = 3
    const val SKIP_PREV: Int = 4
    const val SEEK: Int = 5
    const val PLAY: Int = 6
    const val TRANSFER: Int = 7
    const val SET_SHUFFLE: Int = 8
    const val SET_REPEAT: Int = 9
    const val ALIGN_QUEUE: Int = 10
}

/**
 * Snapshot of local playback state reported to the Connect coordinator.
 */
data class ConnectSnapshot(
    val state: Int = ConnectPlaybackState.IDLE,
    val spotifyTrackId: String? = null,
    val trackUri: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = ConnectRepeatMode.OFF,
    val providerLabel: String = "",
    val reportableToExternalSync: Boolean = false,
    val queueUris: List<String> = emptyList(),
    val queueIndex: Int = 0,
    val contextUri: String? = null,
    val pauseReason: Int = ConnectPauseReason.NONE,
    val timestampElapsedMs: Long = 0L,
)

/**
 * Remote Spotify Connect device discovered in the cluster.
 */
data class ConnectDevice(
    val deviceId: String = "",
    val name: String = "",
    val deviceType: String = "Speaker",
    val active: Boolean = false,
    val restricted: Boolean = false,
    val volumePercent: Int = -1,
    val supportsVolume: Boolean = false,
)

/**
 * Current connection and playback reporting status for Settings UI.
 */
data class ConnectStatus(
    val ready: Boolean = false,
    val authenticated: Boolean = false,
    val statusText: String = "Waiting for playback",
    val nowPlayingLabel: String? = null,
    val badgeLevel: Int = ConnectBadgeLevel.NEUTRAL,
)

/**
 * Parsed remote transport command from the Spotify Connect dealer channel.
 */
data class ConnectCommand(
    val commandType: Int = 0,
    val trackUri: String? = null,
    val spotifyTrackId: String? = null,
    val queueIndex: Int = 0,
    val positionMs: Long = 0L,
    val boolValue: Boolean = false,
    val intValue: Int = 0,
    val targetDeviceId: String? = null,
    val contextUri: String? = null,
    val queueTrackUris: List<String> = emptyList(),
)

/**
 * Result of a Connect control or transport operation.
 */
data class ConnectResult(
    val isSuccess: Boolean,
    val message: String = "",
    val retryable: Boolean = false,
    val retryAfterMs: Long = 0L,
) {
    companion object {
        fun ok(): ConnectResult = ConnectResult(isSuccess = true)
        fun failure(message: String, retryable: Boolean = false, retryAfterMs: Long = 0L): ConnectResult =
            ConnectResult(isSuccess = false, message = message, retryable = retryable, retryAfterMs = retryAfterMs)
    }
}

/**
 * Host player bridge used by [ConnectSessionCoordinator] to read local state and execute
 * inbound remote transport commands.
 */
interface ConnectHostControl {
    fun currentSnapshot(): ConnectSnapshot
    fun isOtherAudioActive(): Boolean
    fun executeRemoteCommand(command: ConnectCommand): ConnectResult
    fun playWithContext(
        contextUri: String?,
        trackUri: String?,
        trackIndex: Int,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult
    fun transferPlayback(
        targetDeviceId: String?,
        trackUri: String?,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult
    fun setShuffle(enabled: Boolean): ConnectResult
    fun setRepeatMode(repeatMode: Int): ConnectResult
    fun alignQueue(queueTrackUris: List<String>, currentIndex: Int): ConnectResult
}
