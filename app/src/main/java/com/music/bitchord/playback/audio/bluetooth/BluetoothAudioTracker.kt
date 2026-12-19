/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback.audio.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.reflect.InvocationTargetException

/**
 * Realtime telemetry model capturing actual negotiated Bluetooth A2DP codec and transport state.
 */
data class BluetoothTelemetry(
    val isConnected: Boolean = false,
    val deviceName: String? = null,
    val codecName: String = "Unknown",
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val bitrateLabel: String = "Not exposed by Android",
    val mode: String? = null,
    val isAuthoritative: Boolean = false,
    val lastUpdatedMs: Long = 0L,
    /**
     * Every codec the headphones and the phone could agree on right now, by
     * name — not just the one in use. The headphones can pick the codec
     * themselves when they start the connection (realme Buds Air 5 Pro ask for
     * AAC while offering LDAC), and this is how that gets noticed.
     */
    val selectableCodecs: List<String> = emptyList(),
) {
    val isHighRes: Boolean
        get() = (sampleRateHz != null && sampleRateHz > 48000) || (bitDepth != null && bitDepth > 16)

    /**
     * Whether [codecName] names a codec Android actually reported. False for every
     * placeholder ("System Managed", "Unknown"), so callers never render a stand-in
     * string as if it were a negotiated codec.
     */
    val hasNamedCodec: Boolean
        get() = isAuthoritative && codecName.isNotBlank() && codecName != "Unknown"

    fun formattedSummary(): String = buildString {
        if (!isConnected) {
            append("Disconnected")
            return@buildString
        }
        append(codecName)
        if (bitDepth != null) append(" / $bitDepth-bit")
        if (sampleRateHz != null) append(" / $sampleRateHz Hz")
        if (mode != null && mode.isNotBlank()) {
            append(" ($mode)")
        } else if (bitrateLabel != "Not exposed by Android" && bitrateLabel.isNotBlank()) {
            append(" @ $bitrateLabel")
        }
    }
}

/**
 * Authoritative, non-blocking tracker monitoring Bluetooth A2DP codec and configuration changes.
 *
 * Features:
 * - Listens for [BluetoothA2dp.ACTION_CODEC_CONFIG_CHANGED] broadcasts for realtime updates.
 * - Queries active A2DP profile state using safe reflection across all Android versions.
 * - Extracts actual codec (LDAC, LHDC, aptX HD, aptX, AAC, SBC), sample rate, and bit depth.
 * - For LDAC, inspects vendor-specific bits for exact operational bitrate (990/660/330 kbps or ABR).
 * - NEVER invents, estimates, or infers bitrate from the codec name alone.
 * - Fully isolated from the audio callback thread: state is updated asynchronously and read atomically.
 */
class BluetoothAudioTracker(private val context: Context) {

    private val session = CodecSession()
    val telemetry: StateFlow<BluetoothTelemetry> = session.telemetry
    internal val associationAddress: StateFlow<String?> = session.associationAddress

    private val handler = Handler(Looper.getMainLooper())
    private var attempt = 0
    private val retry = Runnable { queryDevice() }
    private var binding = false

    private var a2dpProfile: BluetoothA2dp? = null

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.BLUETOOTH_CONNECT,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.A2DP) {
                binding = false
                a2dpProfile = proxy as? BluetoothA2dp
                refreshCurrentDevice()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                binding = false
                a2dpProfile = null
                clearDevice()
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_CODEC_CONFIG_CHANGED -> {
                    parseCodecStatusIntent(intent)
                }
                BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED -> {
                    if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothA2dp.STATE_PLAYING) {
                        refreshCurrentDevice()
                    }
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        refreshCurrentDevice()
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        clearDevice()
                    }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        clearDevice()
                    } else if (state == BluetoothAdapter.STATE_ON) {
                        refreshCurrentDevice()
                    }
                }
                BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED -> {
                    refreshCurrentDevice()
                }
            }
        }
    }

    /**
     * Starts monitoring Bluetooth codec and connection broadcasts.
     */
    fun start() {
        val filter = IntentFilter().apply {
            addAction(ACTION_CODEC_CONFIG_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to register Bluetooth receiver", e)
        }

        refreshCurrentDevice()
    }

    private fun clearDevice() {
        handler.removeCallbacks(retry)
        session.clear()
    }

    /** A2DP can bind before the route or its negotiated configuration is ready. */
    fun refreshCurrentDevice() {
        handler.removeCallbacks(retry)
        attempt = 0
        queryDevice()
    }

    private fun retryLater() {
        val delay = RETRY_DELAYS_MS.getOrNull(attempt++) ?: return
        handler.postDelayed(retry, delay)
    }

    @SuppressLint("MissingPermission")
    private fun queryDevice() {
        val output = context.getSystemService(AudioManager::class.java)
            ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull {
                it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            }
        if (!hasBluetoothConnectPermission()) {
            session.clear(output?.productName?.toString())
            return
        }
        val a2dp = a2dpProfile
        if (a2dp == null) {
            if (!binding) {
                binding = runCatching {
                    BluetoothAdapter.getDefaultAdapter()?.getProfileProxy(
                        context, profileListener, BluetoothProfile.A2DP,
                    ) == true
                }.getOrDefault(false)
            }
            if (output != null) retryLater()
            return
        }

        val devices = runCatching { a2dp.connectedDevices }.getOrNull().orEmpty()
        val active = devices.singleOrNull()
            ?: devices.firstOrNull { runCatching { a2dp.isA2dpPlaying(it) }.getOrDefault(false) }
            ?: if (Build.VERSION.SDK_INT >= 28) devices.firstOrNull { it.address == output?.address } else null
        if (active == null) {
            if (output != null) {
                session.clear(output.productName.toString())
                retryLater()
            } else {
                clearDevice()
            }
            return
        }

        val name = runCatching { active.name }.getOrNull() ?: "Bluetooth Device"
        val address = active.address
        // Android can require an app/device association even with Nearby
        // devices granted. Reflection wraps that denial in InvocationTargetException.
        val status = runCatching {
            if (Build.VERSION.SDK_INT < 28) {
                a2dp.javaClass.getMethod("getCodecStatus").invoke(a2dp)
            } else {
                a2dp.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java).invoke(a2dp, active)
            }
        }
        val report = status.map { it?.let { raw -> parseCodecStatusObject(raw, name) } }
        if (session.onQuery(address, name, report, attempt >= RETRY_DELAYS_MS.size)) retryLater()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun parseCodecStatusIntent(intent: Intent) {
        if (!hasBluetoothConnectPermission()) return
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        val codecStatus = intent.extras?.get(EXTRA_CODEC_STATUS)
        val name = runCatching { device?.name }.getOrNull() ?: "Bluetooth Device"
        val parsed = codecStatus?.let { parseCodecStatusObject(it, name) }
        if (parsed == null || device == null) {
            refreshCurrentDevice()
            return
        }
        handler.removeCallbacks(retry)
        session.confirm(device.address, parsed)
    }

    internal fun parseCodecStatusObject(codecStatus: Any, deviceName: String): BluetoothTelemetry? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && codecStatus is android.bluetooth.BluetoothCodecStatus) {
                val codecConfig = codecStatus.codecConfig ?: return null
                val selectable = runCatching {
                    codecStatus.codecsSelectableCapabilities.map { typedCodecName(it) }.distinct()
                }.getOrDefault(emptyList())
                parseCodecConfigTyped(codecConfig, deviceName, selectable)
            } else {
                val getCodecConfigMethod = codecStatus.javaClass.getMethod("getCodecConfig")
                val codecConfig = getCodecConfigMethod.invoke(codecStatus) ?: return null
                parseCodecConfigReflective(codecConfig, deviceName, reflectiveSelectable(codecStatus))
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Failed to parse BluetoothCodecStatus: ${e.message}")
            null
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun parseCodecConfigTyped(
        codecConfig: android.bluetooth.BluetoothCodecConfig,
        deviceName: String,
        selectableCodecs: List<String> = emptyList(),
    ): BluetoothTelemetry {
        val codecType = codecConfig.codecType
        val sampleRateMask = codecConfig.sampleRate
        val bitsMask = codecConfig.bitsPerSample
        val codecSpecific1 = codecConfig.codecSpecific1
        val codecName = typedCodecName(codecConfig)

        val sampleRateHz = mapSampleRate(sampleRateMask)
        val bitDepth = mapBitDepth(bitsMask)
        val mode = when (codecType) {
            SOURCE_CODEC_TYPE_LDAC -> parseLdacQualityMode(codecSpecific1)
            else -> null
        }

        return BluetoothTelemetry(
            isConnected = true,
            deviceName = deviceName,
            codecName = codecName,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateLabel = "Not exposed by Android",
            mode = mode,
            isAuthoritative = true,
            lastUpdatedMs = SystemClock.elapsedRealtime(),
            selectableCodecs = selectableCodecs,
        )
    }

    /**
     * A codec's name as Android gives it. API 35's extended type is the only
     * public place a vendor codec — LHDC, aptX Adaptive/Lossless — is named;
     * the classic codecType has no constant for any of them.
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun typedCodecName(codecConfig: android.bluetooth.BluetoothCodecConfig): String {
        val extendedName = if (Build.VERSION.SDK_INT >= 35) {
            runCatching { codecConfig.extendedCodecType?.codecName }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        return extendedName ?: reflectiveCodecName(codecConfig) ?: mapCodecType(codecConfig.codecType)
    }

    private fun reflectiveCodecName(codecConfig: Any): String? = try {
        (codecConfig.javaClass.getMethod("getCodecName").invoke(codecConfig) as? String)?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    /** The selectable codecs off a pre-API-33 status, which hands back an array. */
    private fun reflectiveSelectable(codecStatus: Any): List<String> = runCatching {
        val raw = codecStatus.javaClass.getMethod("getCodecsSelectableCapabilities").invoke(codecStatus)
        val configs: List<Any?> = when (raw) {
            is Array<*> -> raw.toList()
            is Collection<*> -> raw.toList()
            else -> emptyList()
        }
        configs.filterNotNull().map { config ->
            reflectiveCodecName(config) ?: mapCodecType(
                runCatching { config.javaClass.getMethod("getCodecType").invoke(config) as? Int }.getOrNull() ?: -1,
            )
        }.distinct()
    }.getOrDefault(emptyList())

    internal fun parseCodecConfigReflective(
        codecConfig: Any,
        deviceName: String,
        selectableCodecs: List<String> = emptyList(),
    ): BluetoothTelemetry {
        val clazz = codecConfig.javaClass

        val codecType = try {
            clazz.getMethod("getCodecType").invoke(codecConfig) as? Int ?: -1
        } catch (_: Throwable) {
            -1
        }

        val sampleRateMask = try {
            clazz.getMethod("getSampleRate").invoke(codecConfig) as? Int ?: 0
        } catch (_: Throwable) {
            0
        }

        val bitsMask = try {
            clazz.getMethod("getBitsPerSample").invoke(codecConfig) as? Int ?: 0
        } catch (_: Throwable) {
            0
        }

        val codecSpecific1 = try {
            val method = clazz.getMethod("getCodecSpecific1")
            (method.invoke(codecConfig) as? Number)?.toLong() ?: 0L
        } catch (_: Throwable) {
            0L
        }

        val codecName = reflectiveCodecName(codecConfig) ?: mapCodecType(codecType)

        val sampleRateHz = mapSampleRate(sampleRateMask)
        val bitDepth = mapBitDepth(bitsMask)
        val mode = when (codecType) {
            SOURCE_CODEC_TYPE_LDAC -> parseLdacQualityMode(codecSpecific1)
            else -> null
        }

        return BluetoothTelemetry(
            isConnected = true,
            deviceName = deviceName,
            codecName = codecName,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateLabel = "Not exposed by Android",
            mode = mode,
            isAuthoritative = true,
            lastUpdatedMs = SystemClock.elapsedRealtime(),
            selectableCodecs = selectableCodecs,
        )
    }

    companion object {
        private const val TAG = "BluetoothAudioTracker"
        private val RETRY_DELAYS_MS = longArrayOf(250, 750, 2_000)

        const val ACTION_CODEC_CONFIG_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        const val EXTRA_CODEC_STATUS = "android.bluetooth.extra.CODEC_STATUS"

        // BluetoothCodecConfig Codec Types
        const val SOURCE_CODEC_TYPE_SBC = 0
        const val SOURCE_CODEC_TYPE_AAC = 1
        const val SOURCE_CODEC_TYPE_APTX = 2
        const val SOURCE_CODEC_TYPE_APTX_HD = 3
        const val SOURCE_CODEC_TYPE_LDAC = 4
        const val SOURCE_CODEC_TYPE_LC3 = 5
        const val SOURCE_CODEC_TYPE_OPUS = 6

        fun mapCodecType(type: Int): String = when (type) {
            SOURCE_CODEC_TYPE_SBC -> "SBC"
            SOURCE_CODEC_TYPE_AAC -> "AAC"
            SOURCE_CODEC_TYPE_APTX -> "aptX"
            SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
            SOURCE_CODEC_TYPE_LDAC -> "LDAC"
            SOURCE_CODEC_TYPE_LC3 -> "LC3"
            SOURCE_CODEC_TYPE_OPUS -> "Opus"
            else -> if (type > 6) "Vendor Codec ($type)" else "Unknown"
        }

        fun mapSampleRate(mask: Int): Int? = when {
            mask in setOf(44100, 48000, 88200, 96000, 176400, 192000) -> mask
            mask <= 0 || mask > 63 -> null
            (mask and (1 shl 5)) != 0 -> 192000
            (mask and (1 shl 4)) != 0 -> 176400
            (mask and (1 shl 3)) != 0 -> 96000
            (mask and (1 shl 2)) != 0 -> 88200
            (mask and (1 shl 1)) != 0 -> 48000
            (mask and (1 shl 0)) != 0 -> 44100
            else -> null
        }

        fun mapBitDepth(mask: Int): Int? = when {
            mask in setOf(16, 24, 32) -> mask
            mask <= 0 || mask > 7 -> null
            (mask and (1 shl 2)) != 0 -> 32
            (mask and (1 shl 1)) != 0 -> 24
            (mask and (1 shl 0)) != 0 -> 16
            else -> null
        }

        /**
         * Parses LDAC vendor-specific parameter 1 for the configured nominal quality mode.
         *
         * AOSP LDAC values (from a2dp_vendor_ldac_constants.h):
         * 1000 = High Quality (990 kbps nominal)
         * 1001 = Standard (660 kbps nominal)
         * 1002 = Connection Priority (330 kbps nominal)
         * 1003 = Adaptive Bitrate (ABR)
         */
        fun parseLdacQualityMode(param1: Long): String? = when (param1) {
            1000L -> "High Quality (990 kbps nominal)"
            1001L -> "Standard (660 kbps nominal)"
            1002L -> "Connection Priority (330 kbps nominal)"
            1003L -> "Adaptive Bitrate (ABR)"
            else -> null
        }

        /**
         * Parses LDAC bitrate information.
         * Nominal mode and realtime bitrate are kept strictly separated:
         * realtime bitrate is never guessed or faked and remains "Not exposed by Android".
         */
        fun parseLdacBitrate(param1: Long): Pair<String, String?> {
            return Pair("Not exposed by Android", parseLdacQualityMode(param1))
        }
    }
}

/** Only a live report for this connection can establish the codec. Never persist it across launches. */
internal class CodecSession {
    private var confirmedAddress: String? = null
    private val current = MutableStateFlow(BluetoothTelemetry())
    val telemetry = current.asStateFlow()
    private val deniedAddress = MutableStateFlow<String?>(null)
    val associationAddress = deniedAddress.asStateFlow()

    fun confirm(address: String, report: BluetoothTelemetry) {
        confirmedAddress = address
        deniedAddress.value = null
        current.value = report
    }

    /** Returns true only for a transient failure that can still be retried. */
    fun onQuery(address: String, name: String, result: Result<BluetoothTelemetry?>, lastAttempt: Boolean): Boolean {
        val report = result.getOrNull()
        if (report != null) {
            confirm(address, report)
            return !lastAttempt && (report.bitDepth == null || !report.hasNamedCodec)
        }
        // A route callback often follows a valid codec broadcast. A failed
        // profile read must not downgrade that report to "System Managed".
        if (confirmedAddress == address) return false
        val failure = result.exceptionOrNull()
        val cause = (failure as? InvocationTargetException)?.targetException ?: failure
        val denied = cause is SecurityException
        val retry = !lastAttempt && !denied && cause !is NoSuchMethodException
        confirmedAddress = null
        current.value = unknown(name)
        // Some stacks return null instead of propagating the permission denial.
        deniedAddress.value = address.takeIf { denied || (cause == null && !retry) }
        return retry
    }

    fun clear(connectedName: String? = null) {
        confirmedAddress = null
        deniedAddress.value = null
        current.value = connectedName?.let(::unknown) ?: BluetoothTelemetry()
    }

    private fun unknown(name: String) = BluetoothTelemetry(
        isConnected = true,
        deviceName = name,
        codecName = "System Managed",
    )
}
