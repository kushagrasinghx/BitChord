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

import java.math.BigInteger
import java.util.Base64

/**
 * The playback a Spotify Connect `transfer` command hands to this device.
 *
 * Desktop and mobile Spotify clients send the state of the device they are leaving as a base64
 * protobuf (`TransferState`) in the command's `data` field, not as JSON. Without reading it the
 * receiving device does not know which track to play or where, so it would resume whatever it
 * played last (GitHub issue 4). Only the parts this player uses are read.
 */
data class TransferState(
    val trackId: String?,
    val positionMs: Long,
    val paused: Boolean,
    val contextUri: String?,
    val shuffle: Boolean,
    val repeatContext: Boolean,
    val repeatTrack: Boolean,
) {
    companion object {
        // TransferState: 1 options, 2 playback, 3 current_session.
        // Playback: 1 timestamp (epoch ms), 2 position_as_of_timestamp, 4 is_paused, 5 current_track.
        // ContextTrack: 1 uri, 3 gid. Session: 2 context (1 uri). Options: 1 shuffle, 2 repeat context, 3 repeat track.

        /** Decodes the base64 `data` of a transfer command; null when it holds no playback. */
        fun decode(base64: String?, nowMs: Long): TransferState? {
            if (base64.isNullOrBlank()) return null
            val bytes = runCatching { Base64.getMimeDecoder().decode(base64) }.getOrNull() ?: return null
            return decode(bytes, nowMs)
        }

        fun decode(bytes: ByteArray, nowMs: Long): TransferState? {
            val fields = ProtoReader.decodeFields(bytes)
            if (fields.isEmpty()) return null
            val options = bytesOf(fields, 1)
            val playback = bytesOf(fields, 2) ?: return null
            val session = bytesOf(fields, 3)

            val playbackFields = ProtoReader.decodeFields(playback)
            val timestamp = varintOf(playbackFields, 1) ?: 0L
            val position = (varintOf(playbackFields, 2) ?: 0L).coerceAtLeast(0L)
            val paused = (varintOf(playbackFields, 4) ?: 0L) != 0L
            val track = bytesOf(playbackFields, 5)
            val trackId = track?.let { trackIdOf(it) }

            // A playing track has moved on since the state was taken.
            val elapsed = if (!paused && timestamp > 0L) (nowMs - timestamp).coerceIn(0L, 60_000L) else 0L

            val contextUri = session
                ?.let { ProtoReader.findBytes(it, 2) }
                ?.let { ProtoReader.findString(it, 1) }
                ?.takeIf { it.isNotBlank() }

            val optionFields = ProtoReader.decodeFields(options)
            return TransferState(
                trackId = trackId,
                positionMs = position + elapsed,
                paused = paused,
                contextUri = contextUri,
                shuffle = (varintOf(optionFields, 1) ?: 0L) != 0L,
                repeatContext = (varintOf(optionFields, 2) ?: 0L) != 0L,
                repeatTrack = (varintOf(optionFields, 3) ?: 0L) != 0L,
            )
        }

        private fun trackIdOf(contextTrack: ByteArray): String? {
            val fields = ProtoReader.decodeFields(contextTrack)
            val uri = (fields.firstOrNull { it.number == 1 } as? WireField.Bytes)?.utf8()
            TrackUri.extractTrackId(uri)?.let { return it }
            val gid = (fields.firstOrNull { it.number == 3 } as? WireField.Bytes)?.value
            return gid?.takeIf { it.size == 16 }?.let(::base62)
        }

        /** A 16-byte catalog id written as the 22-character id used in URIs. */
        internal fun base62(gid: ByteArray): String {
            val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
            var value = BigInteger(1, gid)
            val sixtyTwo = BigInteger.valueOf(62)
            val out = CharArray(22)
            for (i in 21 downTo 0) {
                val (q, r) = value.divideAndRemainder(sixtyTwo)
                out[i] = alphabet[r.toInt()]
                value = q
            }
            return String(out)
        }

        private fun bytesOf(fields: List<WireField>, number: Int): ByteArray? =
            (fields.firstOrNull { it.number == number && it is WireField.Bytes } as? WireField.Bytes)?.value

        private fun varintOf(fields: List<WireField>, number: Int): Long? =
            (fields.firstOrNull { it.number == number && it is WireField.Varint } as? WireField.Varint)?.value
    }
}
