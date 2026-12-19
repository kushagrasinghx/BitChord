package com.music.bitchord.playback.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.music.bitchord.data.TrackLog
import com.music.bitchord.playback.audio.bluetooth.BluetoothAudioTracker
import com.music.bitchord.playback.audio.bluetooth.BluetoothTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Whether the phone has an output connected right now that can carry lossless
 * audio — the test behind an addon's `checkValidLossless`.
 *
 * Lossless here means the file's samples reach the listener's converter
 * without being re-encoded into a lossy format first. A cable does that by
 * construction; Bluetooth only does it — or comes close enough that addons
 * asking for this accept it — on a handful of high-bitrate codecs:
 *
 *  - **Wired:** 3.5mm headphones or headset, analog/digital line out, aux.
 *  - **USB:** USB-C headphones, USB DACs and USB audio accessories.
 *  - **HDMI:** HDMI, ARC and eARC (a TV, receiver or soundbar).
 *  - **Dock:** digital and analog docks.
 *  - **Bluetooth A2DP on LDAC, LHDC (V3/V4/V5), aptX Lossless or Samsung's
 *    SSC UHQ.** SBC, AAC, aptX, aptX HD, LC3 (LE Audio) and Opus are all lossy
 *    at bitrates well below CD audio, and do not count — nor does plain SSC,
 *    which tops out at 512 kbps; only its UHQ mode (24-bit/96 kHz, Galaxy S23
 *    and later with Buds3/Buds4) is in LDAC's class. Only aptX Lossless is
 *    bit-exact, though: see [isBitExactBluetoothCodec] for that question.
 *
 * The phone's own speaker, earpiece, hearing aids, casting and BLE Audio do
 * not count either. Bluetooth is only counted when Android names the codec,
 * which needs the Nearby devices permission on Android 12+; without it the
 * codec is unknown, and an unknown codec is reported as such rather than
 * guessed — see [State.bluetoothCodecUnknown].
 */
object LosslessOutput {

    enum class Kind { WIRED, USB, HDMI, DOCK, BLUETOOTH }

    data class State(
        val capable: Boolean = false,
        /** What qualified, when something did. */
        val via: Kind? = null,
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

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The answer every gate reads. False until [init] has looked. */
    val capable: Boolean get() = _state.value.capable

    private var audioManager: AudioManager? = null
    // A codec broadcast may arrive before PlaybackService exists. Keep its
    // negotiated format for both the source gate and all player lifetimes.
    private lateinit var tracker: BluetoothAudioTracker
    internal val bluetoothTelemetry: StateFlow<BluetoothTelemetry> get() = tracker.telemetry
    internal val associationAddress: StateFlow<String?> get() = tracker.associationAddress

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    fun init(context: Context) {
        if (::tracker.isInitialized) return
        val app = context.applicationContext
        audioManager = app.getSystemService(AudioManager::class.java)
        tracker = BluetoothAudioTracker(app)
        audioManager?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        tracker.start()
        // Made here, not as a field: plain-JVM tests read [capable] through
        // the source registry, and have no main dispatcher to build one on.
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            .launch { bluetoothTelemetry.collect { recompute() } }
        recompute()
    }

    /** Asks Bluetooth again — after the Nearby devices permission is granted, say. */
    fun refresh() {
        tracker.refreshCurrentDevice()
        recompute()
    }

    private fun recompute() {
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            .filter { it.isSink }
            .map { it.type }
            .toSet()
        val named = bluetoothTelemetry.value.takeIf { it.hasNamedCodec }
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
            // The rate is here for codecs we have never seen a phone name —
            // Wi-Fi earbuds, vendor codecs — so a pasted log shows what to match.
            TrackLog.d(TAG, "lossless output: $next (outputs=$outputs, codecRate=${named?.sampleRateHz})")
            _state.value = next
        }
    }

    /**
     * The decision itself, from the connected output types and the Bluetooth
     * codec Android named (null if it named none), with the sample rate that
     * codec is configured for. Pure, for tests.
     */
    internal fun decide(
        outputTypes: Set<Int>,
        bluetoothCodec: String?,
        bluetoothSampleRateHz: Int? = null,
        bluetoothActive: Boolean = false,
        bluetoothSelectable: List<String> = emptyList(),
    ): State {
        // A connected DAC does not make A2DP lossless. When Android says A2DP
        // is the active route, only the Bluetooth codec decides.
        if (bluetoothActive) {
            return bluetoothDecision(outputTypes, bluetoothCodec, bluetoothSampleRateHz, bluetoothSelectable)
        }
        val cabled = when {
            outputTypes.any { it in WIRED } -> Kind.WIRED
            outputTypes.any { it in USB } -> Kind.USB
            outputTypes.any { it in HDMI } -> Kind.HDMI
            outputTypes.any { it in DOCK } -> Kind.DOCK
            else -> null
        }
        if (cabled != null) return State(capable = true, via = cabled, bluetoothCodec = bluetoothCodec)
        // No cable: A2DP is the only candidate left even when the deprecated
        // isBluetoothA2dpOn() did not say so (it is unreliable on newer
        // releases), so the codec still decides rather than refusing outright.
        return bluetoothDecision(outputTypes, bluetoothCodec, bluetoothSampleRateHz, bluetoothSelectable)
    }

    private fun bluetoothDecision(
        outputTypes: Set<Int>,
        bluetoothCodec: String?,
        sampleRateHz: Int?,
        selectable: List<String>,
    ): State {
        if (AudioDeviceInfo.TYPE_BLUETOOTH_A2DP !in outputTypes) return State(bluetoothCodec = bluetoothCodec)
        if (bluetoothCodec == null) return State(bluetoothCodecUnknown = true)
        val lossless = isLosslessBluetoothCodec(bluetoothCodec, sampleRateHz)
        return State(
            capable = lossless,
            via = Kind.BLUETOOTH.takeIf { lossless },
            bluetoothCodec = bluetoothCodec,
            betterBluetoothCodec = betterBluetoothCodec(bluetoothCodec, sampleRateHz, selectable),
        )
    }

    /**
     * The codec to suggest instead of [current], or null when [current] is
     * already one that passes or the headphones offer nothing that would.
     * aptX Lossless first, as the only bit-exact one, then LDAC, then LHDC.
     */
    internal fun betterBluetoothCodec(current: String, sampleRateHz: Int?, selectable: List<String>): String? {
        if (isLosslessBluetoothCodec(current, sampleRateHz)) return null
        return selectable
            .filter { it.isNotBlank() && !it.equals(current, ignoreCase = true) && isLosslessBluetoothCodec(it) }
            .minByOrNull { name ->
                val codec = name.uppercase(Locale.ROOT)
                when {
                    isBitExactBluetoothCodec(name) -> 0
                    "LDAC" in codec -> 1
                    "LHDC" in codec -> 2
                    else -> 3
                }
            }
    }

    /**
     * LDAC, any LHDC generation, aptX Lossless or SSC UHQ — by the name Android
     * reports. This is the gate addons with `checkValidLossless` use, so these
     * high-bitrate codecs keep those addons available. Samsung's codec may be
     * named for the family alone ("SSC", "Samsung Seamless") whichever mode it
     * is in, so a Samsung name without "UHQ" still counts when it runs at
     * 88.2 kHz or above: UHQ is the only Samsung mode that does.
     */
    internal fun isLosslessBluetoothCodec(name: String, sampleRateHz: Int? = null): Boolean {
        val codec = name.uppercase(Locale.ROOT)
        if ("LDAC" in codec || "LHDC" in codec || isBitExactBluetoothCodec(name)) return true
        if ("UHQ" in codec) return true
        val samsung = SAMSUNG_NAMES.any { it in codec }
        return samsung && sampleRateHz != null && sampleRateHz >= 88_200
    }

    /**
     * Whether a Bluetooth codec carries the samples unchanged — aptX Lossless
     * only. Narrower than [isLosslessBluetoothCodec] on purpose: LDAC and LHDC
     * are good enough for the addon gate but are still a lossy re-encode, and
     * the pipeline dialog's bit-exact verdict has to say so.
     */
    internal fun isBitExactBluetoothCodec(name: String): Boolean {
        val codec = name.uppercase(Locale.ROOT)
        return "APTX" in codec && "LOSSLESS" in codec
    }

    private val SAMSUNG_NAMES = listOf("SSC", "SAMSUNG", "SCALABLE", "SEAMLESS")

    // AudioDeviceInfo constants, by value so the newer ones compile into older
    // API levels as the plain ints they are; a phone that predates a type
    // simply never reports it.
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
