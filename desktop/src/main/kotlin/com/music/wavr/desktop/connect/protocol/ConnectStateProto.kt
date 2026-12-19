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
package com.music.wavr.desktop.connect.protocol

import com.music.wavr.desktop.connect.ConnectPlaybackState
import com.music.wavr.desktop.connect.ConnectRepeatMode
import com.music.wavr.desktop.connect.ConnectSnapshot

enum class PutStateReason(val wireValue: Int, val label: String) {
    UNKNOWN(0, "UNKNOWN"),
    NEW_DEVICE(3, "NEW_DEVICE"),
    PLAYER_STATE_CHANGED(4, "PLAYER_STATE_CHANGED"),
    BECAME_INACTIVE(7, "BECAME_INACTIVE"),
    NEW_CONNECTION(9, "NEW_CONNECTION"),
}

enum class ConnectDeviceType(val wireValue: Int, val label: String) {
    COMPUTER(1, "Computer"),
    SMARTPHONE(3, "Smartphone"),
    SPEAKER(4, "Speaker"),
    TV(5, "TV"),
    ;

    companion object {
        fun fromPreference(raw: String?): ConnectDeviceType = when (raw?.lowercase()) {
            "computer" -> COMPUTER
            "speaker" -> SPEAKER
            "tv" -> TV
            else -> SMARTPHONE
        }
    }
}

/**
 * Encodes Connect `PutState` protobuf payloads and extracts `active_device_id`
 * from `PutState` cluster responses.
 */
object ConnectStateProto {

    data class DeviceDescriptor(
        val deviceId: String,
        val sessionId: String,
        val displayName: String,
        val clientId: String,
        val softwareVersion: String,
        val deviceType: ConnectDeviceType = ConnectDeviceType.SMARTPHONE,
        val manufacturer: String = "",
        val model: String = "",
    )

    data class ActivePlayerState(
        val snapshot: ConnectSnapshot,
        val trackId: String,
        val playbackIdHex: String,
        val contextUri: String,
        val positionTimestampMs: Long,
        val activeSinceMs: Long,
        val totalPlayedMs: Long,
    )

    fun buildPutState(
        device: DeviceDescriptor,
        reason: PutStateReason,
        messageId: Int,
        nowMs: Long,
        isActive: Boolean,
        playerState: ActivePlayerState? = null,
        lastCommandDeviceId: String? = null,
        lastCommandId: Int = 0,
    ): ByteArray {
        val capabilities = ProtoWriter()
            .bool(2, true)
            .bool(7, true)
            .varint(8, 64)
            .string(9, "audio/track")
            .string(9, "audio/episode")
            .bool(10, true)
            .bool(16, true)
            // supports_transfer_command: other Spotify apps may hand their playback to this device.
            .bool(19, true)
            .bool(20, true)
            .bool(22, false)

        val deviceInfo = ProtoWriter()
            .bool(1, true)
            .varint(2, 65535)
            .string(3, device.displayName)
            .message(4, capabilities)
            .string(6, device.softwareVersion)
            .varint(7, device.deviceType.wireValue.toLong())
            .string(9, "3.2.6")
            .string(10, device.deviceId)
            .string(13, device.clientId)
            .string(14, device.manufacturer)
            .string(15, device.model)

        val putDevice = ProtoWriter().message(1, deviceInfo)
        if (isActive && playerState != null) {
            putDevice.message(2, buildActivePlayerState(device.sessionId, device.softwareVersion, playerState))
        } else {
            putDevice.message(
                2,
                ProtoWriter()
                    .varint(1, nowMs)
                    .double(9, 1.0)
                    .bool(12, false)
                    .bool(13, false)
                    .string(23, device.sessionId),
            )
        }
        putDevice.message(3, ProtoWriter().string(1, "android"))

        val request = ProtoWriter()
            .message(2, putDevice)
            .varint(3, 2)
            .bool(4, isActive)
            .varint(5, reason.wireValue.toLong())
            .varint(6, messageId.toLong())

        if (!lastCommandDeviceId.isNullOrEmpty()) {
            request.string(7, lastCommandDeviceId).varint(8, lastCommandId.toLong())
        }
        if (isActive && playerState != null) {
            request.varint(9, playerState.activeSinceMs).varint(11, playerState.totalPlayedMs)
        }
        request.varint(12, nowMs)
        return request.toByteArray()
    }

    fun parseActiveDeviceId(responseBody: ByteArray?): String? =
        ProtoReader.findString(responseBody, 2)?.takeIf { it.isNotEmpty() }

    private fun buildActivePlayerState(
        sessionId: String,
        softwareVersion: String,
        active: ActivePlayerState,
    ): ProtoWriter {
        val snapshot = active.snapshot
        val playing = snapshot.state == ConnectPlaybackState.PLAYING
        val trackUri = TrackUri.toTrackUri(active.trackId) ?: "${TrackUri.TRACK_PREFIX}${active.trackId}"
        val contextUri = active.contextUri.ifBlank { trackUri }
        val repeatContext = snapshot.repeatMode == ConnectRepeatMode.CONTEXT
        val repeatTrack = snapshot.repeatMode == ConnectRepeatMode.TRACK

        val state = ProtoWriter()
            .varint(1, active.positionTimestampMs)
            .string(2, contextUri)
            .string(3, "context://$contextUri")
            .message(5, ProtoWriter().string(1, contextFeature(contextUri)).string(2, softwareVersion))
            .message(6, ProtoWriter().varint(1, 0).varint(2, snapshot.queueIndex.coerceAtLeast(0).toLong()))
            .message(7, providedTrack(trackUri))
            .string(8, active.playbackIdHex)
            .double(9, if (playing) 1.0 else 0.0)
            .varint(10, snapshot.positionMs.coerceAtLeast(0L))
            .varint(11, snapshot.durationMs.coerceAtLeast(0L))
            .bool(12, true)
            .bool(13, !playing)
            .bool(14, snapshot.state == ConnectPlaybackState.BUFFERING)
            .message(
                16,
                ProtoWriter()
                    .bool(1, snapshot.shuffleEnabled)
                    .bool(2, repeatTrack)
                    .bool(3, repeatContext),
            )

        val queue = snapshot.queueUris
        val index = snapshot.queueIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        if (queue.isNotEmpty()) {
            val prevStart = (index - 5).coerceAtLeast(0)
            for (i in prevStart until index) {
                val id = TrackUri.extractTrackId(queue[i]) ?: TrackUri.extractTrackId("${TrackUri.TRACK_PREFIX}${queue[i]}")
                if (id != null) {
                    state.message(19, providedTrack("${TrackUri.TRACK_PREFIX}$id"))
                }
            }
            val nextEnd = (index + 11).coerceAtMost(queue.size)
            for (i in (index + 1) until nextEnd) {
                val id = TrackUri.extractTrackId(queue[i]) ?: TrackUri.extractTrackId("${TrackUri.TRACK_PREFIX}${queue[i]}")
                if (id != null) {
                    state.message(20, providedTrack("${TrackUri.TRACK_PREFIX}$id"))
                }
            }
        }

        state.string(23, sessionId).string(24, "0").varint(25, 0)
        return state
    }

    private fun providedTrack(uri: String): ProtoWriter =
        ProtoWriter().string(1, uri).string(6, "context")

    private fun contextFeature(contextUri: String): String = when {
        contextUri.startsWith("spotify:playlist:") -> "playlist"
        contextUri.startsWith("spotify:album:") -> "album"
        contextUri.startsWith("spotify:artist:") -> "artist"
        contextUri.contains(":collection") -> "your_library"
        else -> "track"
    }
}
