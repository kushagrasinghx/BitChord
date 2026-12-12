package com.music.bitchord.data.sources

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.Spatializer
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.data.TrackLog
import com.music.bitchord.playback.AudioRouting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Whether Dolby Atmos can be heard *right now*.
 *
 * [DeviceCodecs.playsDolbyAtmos] answers a narrower question: does this phone
 * ship an E-AC-3 decoder? That answer is fixed, which is why it was safe to
 * cache, but it is not the whole live answer. A phone with a decoder or the
 * vendor's Dolby Atmos effect renders objects to PCM and can use whatever sink
 * is connected; a phone with neither can still hand a JOC bitstream to an AVR
 * that advertises Atmos. The row has to follow both the phone and the route.
 *
 * Three separate facts are kept here:
 *
 *  * **Device support** — a local Dolby decoder or the vendor's Dolby Atmos
 *    effect. Either means the phone can turn Atmos into PCM itself.
 *  * **Output support** — the active route advertises an Atmos-bearing
 *    encoding (E-AC-3 JOC, AC-4, Dolby MAT or TrueHD). This is what makes a
 *    passthrough-only setup work.
 *  * **Spatializer support** — Android's generic spatial-audio facility. It is
 *    deliberately *not* part of [State.supported]: a phone can spatialize
 *    ordinary stereo without having a Dolby decoder, and an AVR can play Atmos
 *    without the platform spatializer being available. Keeping it beside the
 *    decision instead of inside it is the difference between "spatial audio"
 *    and "Dolby Atmos".
 *
 * The state is refreshed by [AudioDeviceCallback] for every output change,
 * by the HDMI plug broadcast (whose extras are the only place some sinks
 * publish their encodings), by [AudioRouting.selectedId] when the listener
 * chooses a different sink, and by the Spatializer's own availability
 * callback. No state is persisted: the preference in
 * [com.music.bitchord.data.settings.AppSettings] stays the listener's, while
 * this object only says whether the current route can act on it.
 */
object AtmosOutput {

    private const val TAG = "BitChord"

    /** Why [State.supported] is false, for logs and for a future subtitle. */
    enum class Unsupported {
        NOT_INITIALIZED,
        NONE,
        NO_DEVICE_OR_OUTPUT,
    }

    /**
     * What the active sink advertises. [encodings] is the union of the
     * device's own list and its [android.media.AudioProfile]s, with HDMI
     * broadcast extras added when the route is HDMI.
     */
    data class Route(
        val kind: AudioRouting.Kind = AudioRouting.Kind.PHONE,
        val name: String = "",
        val encodings: Set<Int> = emptySet(),
        val supportsEac3: Boolean = false,
        val supportsAtmos: Boolean = false,
    )

    /**
     * Android's generic spatializer, recorded for diagnostics and for the
     * separate Spatial audio row. None of this is evidence of Dolby Atmos.
     */
    data class SpatializerState(
        val deviceSupportsSpatialization: Boolean = false,
        val available: Boolean = false,
        val enabled: Boolean = false,
        val canSpatializeFivePointOne: Boolean = false,
    )

    data class State(
        val decoder: Boolean = false,
        val dolbyEffect: Boolean = false,
        val deviceSupportsAtmos: Boolean = false,
        val outputSupportsAtmos: Boolean = false,
        val route: Route = Route(),
        val spatializer: SpatializerState = SpatializerState(),
        val supported: Boolean = false,
        val unsupported: Unsupported = Unsupported.NOT_INITIALIZED,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * False until [init] has installed the callbacks. [DeviceCodecs] uses this
     * to keep the old decoder-only answer during process startup, before the
     * route has been read.
     */
    @Volatile
    internal var initialized: Boolean = false
        private set

    @Volatile
    private var audioManager: AudioManager? = null

    /** The last HDMI plug broadcast, used only while HDMI is the active route. */
    @Volatile
    private var hdmiPlugged = false

    @Volatile
    private var hdmiEncodings: Set<Int> = emptySet()

    // Lazy so plain-JVM tests can call [decide] without constructing an
    // Android AudioAttributes stub.
    private val mediaAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_HDMI_AUDIO_PLUG) {
                hdmiPlugged = intent.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 0) == 1
                hdmiEncodings = if (hdmiPlugged) {
                    intent.getIntArrayExtra(AudioManager.EXTRA_ENCODINGS)?.toSet().orEmpty()
                } else {
                    emptySet()
                }
            }
            refresh()
        }
    }

    fun init(context: Context) {
        if (audioManager != null) return
        val app = context.applicationContext
        val manager = app.getSystemService(AudioManager::class.java) ?: return
        audioManager = manager
        manager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            watchSpatializer(app, manager)
        }
        registerRouteReceiver(app)

        // A chosen USB DAC or HDMI sink changes the answer without adding or
        // removing a device, so the device callback alone would miss it.
        // Deliberately not Dispatchers.Main: refresh() only reads the audio
        // manager and updates a StateFlow, and plain-JVM tests have no main
        // dispatcher to construct.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            AudioRouting.selectedId.collect { refresh() }
        }
        // A route can change while the process is in the background without
        // every OEM delivering the callback. Re-reading on resume is cheap and
        // means returning to Settings never shows a stale answer.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onResume(owner: LifecycleOwner) = refresh()
            },
        )

        // Publish the first answer before switching [DeviceCodecs] from its
        // decoder-only fallback to this state, so there is no instant where a
        // decoder-capable phone briefly reads "unsupported".
        refresh()
        initialized = true
    }

    /** Re-reads the active route. Cheap enough to call on resume and after a picker choice. */
    @Synchronized
    fun refresh() {
        val manager = audioManager ?: return
        val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrNull()
            .orEmpty()
        val active = AudioRouting.activeOf(outputs, AudioRouting.selectedId.value)
        val kind = active?.let { AudioRouting.kindOf(it.type) } ?: AudioRouting.Kind.OTHER
        val advertised = encodingsOf(active)
        // Some HDMI receivers do not publish every profile through
        // AudioDeviceInfo; the plug broadcast does. Add it only to the HDMI
        // route that produced it, never to headphones or a dock.
        val encodings = if (kind == AudioRouting.Kind.HDMI) advertised + hdmiEncodings else advertised
        val next = decide(
            decoder = DeviceCodecs.playsDolbyAtmos,
            dolbyEffect = hasDolbyAtmosEffect(),
            routeKind = kind,
            routeName = active?.productName?.toString().orEmpty(),
            encodings = encodings,
            spatializer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
                readSpatializer(manager)
            } else {
                SpatializerState()
            },
        )
        if (next != _state.value) {
            TrackLog.d(
                TAG,
                "atmos output: supported=${next.supported} " +
                    "(decoder=${next.decoder}, effect=${next.dolbyEffect}, " +
                    "route=${next.route.kind}/${next.route.name}, " +
                    "encodings=${next.route.encodings.sorted()}, " +
                    "spatializer=${next.spatializer.available})",
            )
            _state.value = next
        }
    }

    /**
     * The decision, separated from Android so it can be unit-tested on a
     * plain JVM. Device support and output support are independent ways to
     * hear Atmos: local decoding to PCM, or a bitstream handed to a sink.
     * Generic spatialization is never sufficient on its own.
     */
    internal fun decide(
        decoder: Boolean,
        dolbyEffect: Boolean,
        routeKind: AudioRouting.Kind,
        routeName: String,
        encodings: Set<Int>,
        spatializer: SpatializerState = SpatializerState(),
    ): State {
        val supportsEac3 = encodings.any {
            it == AudioFormat.ENCODING_E_AC3 || it == AudioFormat.ENCODING_E_AC3_JOC
        }
        val supportsAtmos = encodings.any { it in ATMOS_ENCODINGS }
        val deviceSupportsAtmos = decoder || dolbyEffect
        val supported = deviceSupportsAtmos || supportsAtmos
        return State(
            decoder = decoder,
            dolbyEffect = dolbyEffect,
            deviceSupportsAtmos = deviceSupportsAtmos,
            outputSupportsAtmos = supportsAtmos,
            route = Route(
                kind = routeKind,
                name = routeName,
                encodings = encodings,
                supportsEac3 = supportsEac3,
                supportsAtmos = supportsAtmos,
            ),
            spatializer = spatializer,
            supported = supported,
            unsupported = if (supported) {
                Unsupported.NONE
            } else {
                Unsupported.NO_DEVICE_OR_OUTPUT
            },
        )
    }

    private fun registerRouteReceiver(app: Context) {
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(AudioManager.ACTION_HDMI_AUDIO_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(routeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                app.registerReceiver(routeReceiver, filter)
            }
        }.onFailure {
            TrackLog.w(TAG, "could not watch audio-route changes — ${it.message}")
        }
    }

    private fun encodingsOf(device: AudioDeviceInfo?): Set<Int> {
        device ?: return emptySet()
        val encodings = device.encodings.toMutableSet()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            encodings += profileEncodings(device)
        }
        return encodings
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun profileEncodings(device: AudioDeviceInfo): Set<Int> =
        runCatching { device.audioProfiles.mapTo(mutableSetOf()) { it.format } }
            .getOrDefault(emptySet())

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private fun watchSpatializer(app: Context, manager: AudioManager) {
        val spatializer = runCatching { manager.spatializer }.getOrNull() ?: return
        runCatching {
            spatializer.addOnSpatializerStateChangedListener(
                app.mainExecutor,
                object : Spatializer.OnSpatializerStateChangedListener {
                    override fun onSpatializerEnabledChanged(spatializer: Spatializer, enabled: Boolean) = refresh()
                    override fun onSpatializerAvailableChanged(spatializer: Spatializer, available: Boolean) = refresh()
                },
            )
        }.onFailure {
            TrackLog.w(TAG, "could not watch the platform spatializer — ${it.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private fun readSpatializer(manager: AudioManager): SpatializerState {
        val spatializer = runCatching { manager.spatializer }.getOrNull()
            ?: return SpatializerState()
        val level = runCatching { spatializer.immersiveAudioLevel }
            .getOrDefault(Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE)
        val available = runCatching { spatializer.isAvailable }.getOrDefault(false)
        val enabled = runCatching { spatializer.isEnabled }.getOrDefault(false)
        val fivePointOne = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
            .build()
        val canSpatializeFivePointOne = runCatching {
            spatializer.canBeSpatialized(mediaAttributes, fivePointOne)
        }.getOrDefault(false)
        return SpatializerState(
            deviceSupportsSpatialization = level != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE,
            available = available,
            enabled = enabled,
            canSpatializeFivePointOne = canSpatializeFivePointOne,
        )
    }

    /**
     * The effect list is fixed at boot, so this is asked once and remembered.
     * This is a *device* signal, not a route signal; [State.route] carries the
     * output side separately.
     */
    private val dolbyEffect: Boolean by lazy {
        runCatching {
            AudioEffect.queryEffects()?.any { descriptor ->
                val identity = "${descriptor.implementor} ${descriptor.name}".lowercase(Locale.ROOT)
                DOLBY_MARKERS.any { it in identity }
            } == true
        }.getOrDefault(false)
    }

    private fun hasDolbyAtmosEffect(): Boolean = dolbyEffect

    /**
     * Encodings that can carry Dolby Atmos object audio. Plain E-AC-3 is not
     * here: it is the core a JOC stream falls back to, and a sink that
     * advertises only the core cannot render the height objects.
     */
    private val ATMOS_ENCODINGS = setOf(
        AudioFormat.ENCODING_E_AC3_JOC,
        AudioFormat.ENCODING_AC4,
        AudioFormat.ENCODING_DOLBY_MAT,
        AudioFormat.ENCODING_DOLBY_TRUEHD,
    )

    private val DOLBY_MARKERS = listOf("dolby", "atmos", "dax")
}
