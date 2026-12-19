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

import com.music.wavr.desktop.connect.ConnectDevice
import com.music.wavr.desktop.connect.net.ConnectHttpClient
import com.music.wavr.desktop.connect.protocol.JsonCodec
import com.music.wavr.desktop.connect.protocol.JsonValue
import com.music.wavr.desktop.connect.protocol.ProtoReader
import com.music.wavr.desktop.connect.protocol.TrackUri
import com.music.wavr.desktop.connect.protocol.WireField
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import kotlin.math.roundToInt

data class ClusterDelta(
    val updateReason: String,
    val activeDeviceId: String?,
    val changedDeviceIds: List<String>,
    val deviceNames: Map<String, String>,
)

data class ClusterSnapshot(
    val activeDeviceId: String?,
    val activePlaying: Boolean,
    val activeTrackUri: String?,
    val positionAsOfTimestampMs: Long,
    val timestampMs: Long,
    val devices: List<ConnectDevice>,
) {
    fun estimateTrackPositionMs(spotifyTrackId: String?, nowEpochMs: Long = System.currentTimeMillis()): Long {
        if (spotifyTrackId.isNullOrEmpty() || activeTrackUri == null) return 0L
        if ("${TrackUri.TRACK_PREFIX}$spotifyTrackId" != activeTrackUri) return 0L
        if (!activePlaying || timestampMs <= 0L) return positionAsOfTimestampMs.coerceAtLeast(0L)
        val delta = (nowEpochMs - timestampMs).coerceAtLeast(0L)
        return (positionAsOfTimestampMs + delta).coerceAtLeast(0L)
    }
}

/**
 * Decodes Connect cluster notifications (JSON, Base64/Gzip JSON, or protobuf `ClusterUpdate`)
 * and Web API `/v1/me/player` fallback payloads into [ClusterDelta], [ClusterSnapshot], and [ConnectDevice] lists.
 */
object ClusterParser {

    fun parseDealerCluster(root: JsonValue.Obj): ClusterDelta? {
        val payloads = root.optArray("payloads") ?: return null
        if (payloads.size == 0) return null
        val first = payloads.getOrNull(0) ?: return null

        var jsonUpdate: JsonValue.Obj? = null
        var protoBytes: ByteArray? = null

        if (first is JsonValue.Obj) {
            jsonUpdate = first
        } else {
            val rawString = payloads.optString(0)
            if (rawString.isEmpty()) return null
            var data = try {
                Base64.getMimeDecoder().decode(rawString)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val headers = root.optObject("headers")
            if (headers != null && "gzip".equals(headers.optString("Transfer-Encoding"), ignoreCase = true)) {
                data = try {
                    ConnectHttpClient.gunzip(data)
                } catch (_: Throwable) {
                    return null
                }
            }
            if (data.isNotEmpty() && data[0] == '{'.code.toByte()) {
                jsonUpdate = JsonCodec.parseObjectOrNull(String(data, StandardCharsets.UTF_8))
            } else {
                protoBytes = data
            }
        }

        if (jsonUpdate != null) {
            val reason = jsonUpdate.optString("update_reason")
            val changedList = ArrayList<String>()
            val changedArr = jsonUpdate.optArray("devices_that_changed")
            if (changedArr != null) {
                for (i in 0 until changedArr.size) {
                    val id = changedArr.optString(i)
                    if (id.isNotEmpty()) changedList.add(id)
                }
            }
            val clusterObj = jsonUpdate.optObject("cluster")
            val activeId = clusterObj?.optStringOrNull("active_device_id")?.takeIf { it.isNotEmpty() }
            val names = LinkedHashMap<String, String>()
            val devicesMap = clusterObj?.optObject("device")
            if (devicesMap != null) {
                for ((key, value) in devicesMap.fields) {
                    val info = value as? JsonValue.Obj ?: continue
                    names[key] = info.optString("name")
                }
            }
            return ClusterDelta(
                updateReason = reason,
                activeDeviceId = activeId,
                changedDeviceIds = changedList,
                deviceNames = names,
            )
        }

        val proto = protoBytes ?: return null
        return parseProtoClusterUpdate(proto)
    }

    fun parseObserverSnapshot(
        root: JsonValue.Obj,
        ownDeviceIds: Set<String> = emptySet(),
    ): ClusterSnapshot {
        val activeId = root.optStringOrNull("active_device_id")?.takeIf { it.isNotEmpty() }
        val playerState = root.optObject("player_state")
        val isPlaying = playerState != null &&
            playerState.optBoolean("is_playing", false) &&
            !playerState.optBoolean("is_paused", false)
        val trackUri = playerState?.optObject("track")?.optStringOrNull("uri")?.takeIf { it.isNotEmpty() }
        val posMs = playerState?.optLong("position_as_of_timestamp", 0L)?.coerceAtLeast(0L) ?: 0L
        val tsMs = playerState?.optLong("timestamp", 0L)?.coerceAtLeast(0L) ?: 0L

        val devicesOut = ArrayList<ConnectDevice>()
        val deviceMap = root.optObject("devices")
        if (deviceMap != null) {
            for ((key, value) in deviceMap.fields) {
                val info = value as? JsonValue.Obj ?: continue
                val id = info.optString("device_id", key).ifEmpty { key }
                if (isOwnOrHiddenDevice(id = id, info = info, ownDeviceIds = ownDeviceIds)) {
                    continue
                }
                val name = info.optString("name")
                if (name.isEmpty() || name.lowercase(Locale.ROOT).startsWith("spotishit")) {
                    continue
                }
                val capabilities = info.optObject("capabilities")
                val restricted = capabilities != null &&
                    capabilities.optBoolean("disable_volume", false) &&
                    !capabilities.optBoolean("is_controllable", true)
                val disableVolume = capabilities?.optBoolean("disable_volume", false) ?: false
                val volumePercent = if (info.has("volume") && !info.isNull("volume")) {
                    ((info.optInt("volume", 0) * 100f) / 65535f).roundToInt().coerceIn(0, 100)
                } else {
                    -1
                }
                devicesOut.add(
                    ConnectDevice(
                        deviceId = id,
                        name = name,
                        deviceType = normalizeDeviceType(info.optString("device_type", "Speaker")),
                        active = key == activeId || id == activeId,
                        restricted = restricted,
                        volumePercent = volumePercent,
                        supportsVolume = !disableVolume,
                    ),
                )
            }
        }
        return ClusterSnapshot(
            activeDeviceId = activeId,
            activePlaying = isPlaying,
            activeTrackUri = trackUri,
            positionAsOfTimestampMs = posMs,
            timestampMs = tsMs,
            devices = devicesOut,
        )
    }

    fun parseWebApiDevices(
        root: JsonValue.Obj,
        ownDeviceIds: Set<String> = emptySet(),
    ): List<ConnectDevice> {
        val arr = root.optArray("devices") ?: return emptyList()
        val out = ArrayList<ConnectDevice>(arr.size)
        for (i in 0 until arr.size) {
            val item = arr.optObject(i) ?: continue
            val id = item.optString("id")
            val name = item.optString("name")
            if (id.isEmpty() || name.isEmpty()) continue
            if (id in ownDeviceIds || id.startsWith("hobs_")) continue
            if (name.lowercase(Locale.ROOT).startsWith("spotishit")) continue
            val volume = if (item.isNull("volume_percent")) -1 else item.optInt("volume_percent", -1)
            out.add(
                ConnectDevice(
                    deviceId = id,
                    name = name,
                    deviceType = normalizeDeviceType(item.optString("type", "Speaker")),
                    active = item.optBoolean("is_active", false),
                    restricted = item.optBoolean("is_restricted", false),
                    volumePercent = volume,
                    supportsVolume = !item.isNull("volume_percent") && volume >= 0,
                ),
            )
        }
        return out
    }

    fun parseWebApiActiveDeviceId(root: JsonValue.Obj): String? {
        val device = root.optObject("device") ?: return null
        return device.optStringOrNull("id")?.takeIf { it.isNotEmpty() }
    }

    private fun parseProtoClusterUpdate(proto: ByteArray): ClusterDelta {
        var reason = ""
        var activeId: String? = null
        var clusterFieldBytes: ByteArray? = null
        val changed = ArrayList<String>()
        val names = LinkedHashMap<String, String>()

        for (field in ProtoReader.decodeFields(proto)) {
            when (field) {
                is WireField.Bytes -> when (field.number) {
                    1 -> clusterFieldBytes = field.value
                    4 -> changed.add(field.utf8())
                }
                is WireField.Varint -> if (field.number == 2) {
                    reason = field.value.toString()
                }
            }
        }
        if (clusterFieldBytes != null) {
            for (field in ProtoReader.decodeFields(clusterFieldBytes)) {
                if (field !is WireField.Bytes) continue
                when (field.number) {
                    2 -> activeId = field.utf8().takeIf { it.isNotEmpty() }
                    4 -> {
                        var deviceKey: String? = null
                        var deviceName = ""
                        for (entry in ProtoReader.decodeFields(field.value)) {
                            if (entry !is WireField.Bytes) continue
                            if (entry.number == 1) {
                                deviceKey = entry.utf8()
                            } else if (entry.number == 2) {
                                for (info in ProtoReader.decodeFields(entry.value)) {
                                    if (info is WireField.Bytes && info.number == 3) {
                                        deviceName = info.utf8()
                                    }
                                }
                            }
                        }
                        if (deviceKey != null) {
                            names[deviceKey] = deviceName
                        }
                    }
                }
            }
        }
        return ClusterDelta(
            updateReason = reason,
            activeDeviceId = activeId,
            changedDeviceIds = changed,
            deviceNames = names,
        )
    }

    private fun isOwnOrHiddenDevice(
        id: String,
        info: JsonValue.Obj,
        ownDeviceIds: Set<String>,
    ): Boolean {
        if (id.isEmpty() || id.startsWith("hobs_") || id in ownDeviceIds) return true
        val capabilities = info.optObject("capabilities") ?: return false
        if (capabilities.optBoolean("hidden", false)) return true
        if (capabilities.has("can_be_player") && !capabilities.optBoolean("can_be_player", true)) return true
        return false
    }

    private fun normalizeDeviceType(raw: String): String {
        val clean = raw.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return "Speaker"
        return clean.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }
}
