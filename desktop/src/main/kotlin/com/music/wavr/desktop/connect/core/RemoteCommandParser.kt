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
package com.music.wavr.desktop.connect.core

import com.music.wavr.desktop.connect.ConnectCommand
import com.music.wavr.desktop.connect.ConnectCommandType
import com.music.wavr.desktop.connect.ConnectRepeatMode
import com.music.wavr.desktop.connect.ConnectSnapshot
import com.music.wavr.desktop.connect.net.ConnectHttpClient
import com.music.wavr.desktop.connect.protocol.JsonCodec
import com.music.wavr.desktop.connect.protocol.JsonValue
import com.music.wavr.desktop.connect.protocol.TrackUri
import com.music.wavr.desktop.connect.protocol.TransferState
import java.nio.charset.StandardCharsets
import java.util.Base64

sealed class DealerFrame {
    data class ConnectionAssigned(val connectionId: String) : DealerFrame()
    data class Request(val envelope: RemoteRequestEnvelope) : DealerFrame()
    data class ClusterUpdate(val root: JsonValue.Obj) : DealerFrame()
    data object Logout : DealerFrame()
    data class Other(val type: String, val uri: String) : DealerFrame()
}

data class RemoteRequestEnvelope(
    val key: String,
    val endpoint: String,
    val sentByDeviceId: String?,
    val messageId: Int,
    val command: ConnectCommand?,
    val rawCommand: JsonValue.Obj? = null,
) {
    fun resolveCommand(currentSnapshot: ConnectSnapshot?): ConnectCommand? {
        val raw = rawCommand ?: return command
        return RemoteCommandParser.mapEndpoint(endpoint, raw, currentSnapshot) ?: command
    }
}

/**
 * Parses inbound Spotify dealer JSON messages (including compressed `payload.compressed`
 * gzip envelopes) and maps Connect endpoints to [ConnectCommand] instances.
 */
object RemoteCommandParser {

    fun parseDealerFrame(rawText: String): DealerFrame? {
        val root = JsonCodec.parseObjectOrNull(rawText) ?: return null
        val type = root.optString("type")
        val uri = root.optString("uri")
        return when {
            type == "message" && uri.startsWith(PUSHER_CONNECTION_PREFIX) -> {
                val headers = root.optObject("headers")
                val headerId = headers?.optString("Spotify-Connection-Id").orEmpty()
                val rawId = if (headerId.isNotEmpty()) {
                    headerId
                } else {
                    uri.substring(PUSHER_CONNECTION_PREFIX.length)
                }
                val decoded = try {
                    java.net.URLDecoder.decode(rawId, StandardCharsets.UTF_8.name())
                } catch (_: IllegalArgumentException) {
                    rawId
                }
                if (decoded.isEmpty()) null else DealerFrame.ConnectionAssigned(decoded)
            }
            type == "message" && uri.startsWith(CLUSTER_URI_PREFIX) -> {
                DealerFrame.ClusterUpdate(root)
            }
            type == "message" && uri.startsWith(LOGOUT_URI_PREFIX) -> {
                DealerFrame.Logout
            }
            type == "request" -> {
                val envelope = parseRequestEnvelope(root) ?: return null
                DealerFrame.Request(envelope)
            }
            else -> DealerFrame.Other(type = type, uri = uri)
        }
    }

    fun parseRequestEnvelope(
        requestJson: JsonValue.Obj,
        currentSnapshot: ConnectSnapshot? = null,
    ): RemoteRequestEnvelope? {
        val key = requestJson.optString("key")
        val payload = requestJson.optObject("payload") ?: return null
        val body = unpackPayload(payload) ?: return null
        val commandObj = body.optObject("command")
        val endpoint = commandObj?.optString("endpoint").orEmpty()
        val sentBy = body.optStringOrNull("sent_by_device_id")
        val messageId = body.optInt("message_id", 0)
        val mapped = commandObj?.let { mapEndpoint(endpoint, it, currentSnapshot) }
        return RemoteRequestEnvelope(
            key = key,
            endpoint = endpoint,
            sentByDeviceId = sentBy,
            messageId = messageId,
            command = mapped,
            rawCommand = commandObj,
        )
    }

    fun mapEndpoint(
        endpoint: String,
        command: JsonValue.Obj,
        currentSnapshot: ConnectSnapshot? = null,
    ): ConnectCommand? {
        return when (endpoint) {
            "pause" -> ConnectCommand(commandType = ConnectCommandType.PAUSE)
            "resume" -> ConnectCommand(commandType = ConnectCommandType.RESUME)
            "skip_next" -> mapSkipNextOrQueueJump(command, currentSnapshot)
            "skip_prev" -> ConnectCommand(commandType = ConnectCommandType.SKIP_PREV)
            "seek_to" -> mapSeek(command, currentSnapshot?.positionMs ?: 0L)
            "play" -> mapPlay(command, currentSnapshot)
            "transfer" -> mapTransfer(command)
            "set_shuffling_context" -> ConnectCommand(
                commandType = ConnectCommandType.SET_SHUFFLE,
                boolValue = command.optBoolean("value", false),
            )
            "set_repeating_context" -> ConnectCommand(
                commandType = ConnectCommandType.SET_REPEAT,
                intValue = if (command.optBoolean("value", false)) {
                    ConnectRepeatMode.CONTEXT
                } else {
                    ConnectRepeatMode.OFF
                },
            )
            "set_repeating_track" -> ConnectCommand(
                commandType = ConnectCommandType.SET_REPEAT,
                intValue = if (command.optBoolean("value", false)) {
                    ConnectRepeatMode.TRACK
                } else {
                    ConnectRepeatMode.OFF
                },
            )
            else -> null
        }
    }

    fun buildReplyJson(key: String, success: Boolean): String {
        val root = JsonCodec.obj(
            "type" to "reply",
            "key" to key,
            "payload" to JsonCodec.obj("success" to success),
        )
        return JsonCodec.stringify(root)
    }

    private fun unpackPayload(payload: JsonValue.Obj): JsonValue.Obj? {
        if (!payload.has("compressed")) return payload
        val encoded = payload.optString("compressed")
        if (encoded.isEmpty()) return null
        return try {
            val packed = Base64.getMimeDecoder().decode(encoded)
            val unzipped = ConnectHttpClient.gunzip(packed)
            JsonCodec.parseObjectOrNull(String(unzipped, StandardCharsets.UTF_8))
        } catch (_: Throwable) {
            null
        }
    }

    private fun mapSeek(command: JsonValue.Obj, currentPositionMs: Long): ConnectCommand? {
        var target = when {
            command.has("value") -> command.optLong("value", -1L)
            command.has("position") -> command.optLong("position", -1L)
            else -> -1L
        }
        val isRelative = command.optBoolean("relative", false) ||
            command.optString("relative").equals("current", ignoreCase = true)
        if (isRelative) {
            target += currentPositionMs.coerceAtLeast(0L)
        }
        if (target < 0L) return null
        return ConnectCommand(
            commandType = ConnectCommandType.SEEK,
            positionMs = target,
        )
    }

    private fun mapSkipNextOrQueueJump(
        command: JsonValue.Obj,
        currentSnapshot: ConnectSnapshot?,
    ): ConnectCommand {
        val targetTrack = command.optObject("track")
        val targetUri = targetTrack?.optStringOrNull("uri")
            ?: command.optStringOrNull("track_uri")
        val targetId = TrackUri.extractTrackId(targetUri)
        val matchedIndex = findQueueIndex(currentSnapshot?.queueUris.orEmpty(), targetUri, targetId)
        if (matchedIndex >= 0 || targetUri != null) {
            return ConnectCommand(
                commandType = ConnectCommandType.SKIP_NEXT,
                trackUri = targetUri,
                spotifyTrackId = targetId,
                queueIndex = matchedIndex.coerceAtLeast(0),
            )
        }
        return ConnectCommand(commandType = ConnectCommandType.SKIP_NEXT)
    }

    private fun mapPlay(
        command: JsonValue.Obj,
        currentSnapshot: ConnectSnapshot?,
    ): ConnectCommand {
        val context = command.optObject("context")
        val contextUri = context?.optStringOrNull("uri")
        val options = command.optObject("options")
        val skipTo = options?.optObject("skip_to")
        val skipTrackUri = skipTo?.optStringOrNull("track_uri")
        val fallbackTrackUri = skipTrackUri ?: contextUri?.takeIf { TrackUri.extractTrackId(it) != null }
        val trackId = TrackUri.extractTrackId(fallbackTrackUri)
        val explicitIndex = skipTo?.optInt("track_index", -1) ?: -1
        val resolvedIndex = if (explicitIndex >= 0) {
            explicitIndex
        } else {
            findQueueIndex(currentSnapshot?.queueUris.orEmpty(), fallbackTrackUri, trackId).coerceAtLeast(0)
        }
        val seekMs = options?.optLong("seek_to", 0L)?.coerceAtLeast(0L) ?: 0L
        val initiallyPaused = options?.optBoolean("initially_paused", false) ?: false

        return ConnectCommand(
            commandType = ConnectCommandType.PLAY,
            trackUri = fallbackTrackUri,
            spotifyTrackId = trackId,
            queueIndex = resolvedIndex,
            positionMs = seekMs,
            boolValue = initiallyPaused,
            contextUri = contextUri,
        )
    }

    private fun mapTransfer(command: JsonValue.Obj): ConnectCommand {
        val options = command.optObject("options")
        val restorePaused = options?.optString("restore_paused")
        // Spotify clients send the playback being handed over as a protobuf in "data"; an
        // older JSON "playback" object is still read when present.
        val transferred = TransferState.decode(command.optStringOrNull("data"), System.currentTimeMillis())
        val startPaused = restorePaused.equals("pause", ignoreCase = true) ||
            (options?.optBoolean("initially_paused", false) ?: false) ||
            (transferred?.paused == true && !restorePaused.equals("resume", ignoreCase = true))
        val targetDeviceId = command.optStringOrNull("to_device_id")
        val trackUri = command.optObject("playback")?.optStringOrNull("track_uri")
            ?: TrackUri.toTrackUri(transferred?.trackId)
        val trackId = TrackUri.extractTrackId(trackUri)
        val positionMs = command.optObject("playback")?.optLong("position_ms", -1L)?.takeIf { it >= 0L }
            ?: transferred?.positionMs?.takeIf { !restorePaused.equals("beginning", ignoreCase = true) }
            ?: 0L
        return ConnectCommand(
            commandType = ConnectCommandType.TRANSFER,
            trackUri = trackUri,
            spotifyTrackId = trackId,
            positionMs = positionMs,
            targetDeviceId = targetDeviceId,
            boolValue = startPaused,
            contextUri = transferred?.contextUri,
        )
    }

    private fun findQueueIndex(queueUris: List<String>, targetUri: String?, targetTrackId: String?): Int {
        if (queueUris.isEmpty()) return -1
        for (i in queueUris.indices) {
            val entry = queueUris[i]
            if (targetUri != null && entry == targetUri) return i
            if (targetTrackId != null && TrackUri.extractTrackId(entry) == targetTrackId) return i
        }
        return -1
    }

    private const val PUSHER_CONNECTION_PREFIX = "hm://pusher/v1/connections/"
    private const val CLUSTER_URI_PREFIX = "hm://connect-state/v1/cluster"
    private const val LOGOUT_URI_PREFIX = "hm://connect-state/v1/connect/logout"
}
