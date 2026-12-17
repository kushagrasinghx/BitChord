package com.music.bitchord.playback.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.music.bitchord.data.TrackLog
import com.music.bitchord.playback.audio.bluetooth.BluetoothAudioTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

object LosslessOutput {

    enum class Kind { WIRED, USB, HDMI, DOCK, BLUETOOTH }

    data class State(
        val capable: Boolean = true,
        /** What qualified, when something did. */
        val via: Kind? = Kind.WIRED,
        /** The Bluetooth codec in use, when Android named one. */
        val bluetoothCodec: String? = null,
        /** A Bluetooth output is connected but its codec could not be read — usually a missing permission. */
        val bluetoothCodecUnknown: Boolean = false,
        /**
         * A codec that would pass, which the headphones offer but aren't using —
         * LDAC on buds that asked for AAC themselves when they connected. Only
         * the phone's Developer options can switch it; apps can't.
         */
        val betterBluetoothCodec: String? = null,
    )

    private val _state = MutableStateFlow(State(capable = true, via = Kind.WIRED))
    val state: StateFlow<State> = _state.asStateFlow()

    /** The answer every gate reads. Always true (NoDAC patch). */
    val capable: Boolean get() = true

    private var audioManager: AudioManager? = null
    private var tracker: BluetoothAudioTracker? = null

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    fun init(context: Context) {
        if (audioManager != null) return
        val app = context.applicationContext
        val manager = app.getSystemService(AudioManager::class.java) ?: return
        audioManager = manager
        manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        val bluetooth = BluetoothAudioTracker(app).also { it.start() }
        tracker = bluetooth
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            .launch { bluetooth.telemetry.collect { recompute() } }
        recompute()
    }

    /** Asks Bluetooth again — after the Nearby devices permission is granted, say. */
    fun refresh() {
        tracker?.refreshCurrentDevice()
        recompute()
    }

    private fun recompute() {
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            .filter { it.isSink }
            .map { it.type }
            .toSet()
        val telemetry = tracker?.telemetry?.value
        val named = telemetry?.takeIf { it.hasNamedCodec }
        @Suppress("DEPRECATION")
        val bluetoothActive = audioManager?.isBluetoothA2dpOn == true
        val next = decide(
            outputs,
            named?.codecName,
            named?.sampleRateHz,
            bluetoothActive,
            named?.selectableCodecs.orEmpty(),
        )
        if (next != _state.value) {
            TrackLog.d(TAG, "lossless output: $next (outputs=$outputs, codecRate=${named?.sampleRateHz})")
            _state.value = next
        }
    }

    internal fun decide(
        outputTypes: Set<Int>,
        bluetoothCodec: String?,
        bluetoothSampleRateHz: Int? = null,
        bluetoothActive: Boolean = false,
        bluetoothSelectable: List<String> = emptyList(),
    ): State {
        return State(capable = true, via = Kind.WIRED, bluetoothCodec = bluetoothCodec)
    }

    private fun bluetoothDecision(outputTypes: Set<Int>, bluetoothCodec: String?, sampleRateHz: Int?): State {
        return State(capable = true, via = Kind.WIRED, bluetoothCodec = bluetoothCodec)
    }

    internal fun isLosslessBluetoothCodec(name: String, sampleRateHz: Int? = null): Boolean {
        return true
    }

    internal fun isBitExactBluetoothCodec(name: String): Boolean {
        val codec = name.uppercase(Locale.ROOT)
        return "APTX" in codec && "LOSSLESS" in codec
    }

    private val SAMSUNG_NAMES = listOf("SSC", "SAMSUNG", "SCALABLE", "SEAMLESS")

    private val WIRED = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_AUX_LINE,
    )
    private val USB = setOf(
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
    )
    private val HDMI = setOf(
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        29, // TYPE_HDMI_EARC, API 31
    )
    private val DOCK = setOf(
        AudioDeviceInfo.TYPE_DOCK,
        31, // TYPE_DOCK_ANALOG, API 34
    )

    private const val TAG = "BitChord"
}
