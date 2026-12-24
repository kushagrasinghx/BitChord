package com.music.bitchord.playback.dlna

import android.util.Log
import com.music.bitchord.playback.cast.CastController
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.playback.cast.CastStream
import com.music.bitchord.playback.cast.RemoteSpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the output drawer needs about network speakers. */
data class DlnaOutputState(
    /** Renderers found on the Wi-Fi, the active one always among them. */
    val devices: List<DlnaDevice> = emptyList(),
    /** The renderer that is the speaker, if one is. */
    val activeId: String? = null,
    /** Its volume, 0..1. */
    val volume: Float = 0f,
) {
    val active: Boolean get() = activeId != null
}

/**
 * DLNA / UPnP renderers as outputs: finding them for the drawer and making one
 * the speaker. [DlnaSpeaker] is the receiver the session player reports while
 * one is; it is built by the playback service like the Cast and watch ones.
 */
object DlnaOutput {
    private const val TAG = "BitChordDlna"

    /** Network calls that nobody waits on, and discovery. */
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(DlnaOutputState())
    val state: StateFlow<DlnaOutputState> = _state.asStateFlow()

    private var prefs: android.content.SharedPreferences? = null
    private var attempted = false
    private var routeRevision = 0
    internal var context: android.content.Context? = null
        private set
    fun init(app: android.content.Context) {
        context = app.applicationContext
        bindSettings(app)
        attempted = false
    }
    fun bindSettings(app: android.content.Context) {
        prefs = app.getSharedPreferences("network_output_v4", 0)
    }
    fun option(key: String) = prefs?.getBoolean(key, false) == true
    fun change(key: String, enabled: Boolean) {
        prefs?.edit()?.putBoolean(key, enabled)?.apply()
        routeRevision++
    }
    internal fun rememberRoom(room: DlnaDevice) {
        remember("dlna", room.id)
    }
    internal fun rememberCast(id: String?) = remember("cast", id)
    private fun remember(protocol: String, id: String?) {
        attempted = true
        routeRevision++
        prefs?.edit()?.putString("protocol", protocol)?.putString("room", id?.takeIf { it.isNotBlank() })?.apply()
    }
    fun firstPlayback(scope: CoroutineScope, stillLocal: () -> Boolean) {
        if (attempted) return
        attempted = true
        if (!option("auto")) return
        val id = prefs?.getString("room", null) ?: return
        // v4.2 stored only a Sonos UDN without a protocol.
        val protocol = prefs?.getString("protocol", "dlna")
        val revision = routeRevision
        fun allowed() = revision == routeRevision && option("auto") && !state.value.active &&
            !CastController.state.value.casting && !CastController.state.value.connecting && stillLocal()
        scope.launch {
            if (!allowed()) return@launch
            if (protocol == "cast") {
                CastController.reconnectLast(id) { allowed() }
                return@launch
            }
            if (protocol != "dlna") return@launch
            val found = kotlinx.coroutines.withContext(Dispatchers.IO) { Upnp.search() }
            val room = found.singleOrNull { it.id == id } ?: return@launch
            val idle = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    Upnp.soap(room.avTransportUrl, Upnp.AV_TRANSPORT, "GetTransportInfo",
                        listOf("InstanceID" to "0"))["CurrentTransportState"] in
                        listOf("STOPPED", "NO_MEDIA_PRESENT", "PAUSED_PLAYBACK")
                }.getOrDefault(false)
            }
            if (!idle || !allowed()) return@launch
            _state.update { it.copy(devices = found) }
            select(room.id)
        }
    }

    private var searchJob: Job? = null

    @Volatile internal var speaker: DlnaSpeaker? = null
        private set

    /** Look for renderers again — the output drawer opening. */
    fun refresh() {
        if (searchJob?.isActive == true) return
        searchJob = io.launch {
            val found = Upnp.search()
            _state.update { state ->
                val playing = state.devices.firstOrNull { it.id == state.activeId }
                state.copy(devices = (found + listOfNotNull(playing)).distinctBy { it.id }.sortedBy { it.name.lowercase() })
            }
        }
    }

    /** Make the renderer [id] the speaker. Main thread. */
    fun select(id: String) {
        routeRevision++
        val device = _state.value.devices.firstOrNull { it.id == id } ?: return
        speaker?.start(device)
    }

    /** Take the music back onto this phone; [resumeHere] keeps it playing. Main thread. */
    fun leave(resumeHere: Boolean) {
        routeRevision++
        speaker?.stop(resumeHere)
    }

    /** The drawer's slider while a renderer is the speaker. */
    fun setVolume(fraction: Float) {
        speaker?.setVolume(fraction)
    }

    internal fun onSpeakerChanged(speaker: DlnaSpeaker) {
        _state.update {
            it.copy(
                activeId = speaker.device?.id?.takeIf { speaker.active },
                volume = speaker.deviceVolume / 100f,
            )
        }
    }

    internal fun background(block: () -> Unit) {
        io.launch {
            try {
                block()
            } catch (t: Throwable) {
                Log.w(TAG, "renderer call failed", t)
            }
        }
    }

    /** Built by the playback service; see [DlnaSpeaker]. */
    fun createSpeaker(
        scope: CoroutineScope,
        localPlayer: () -> ExoPlayer?,
        resolve: suspend (MediaItem) -> CastStream?,
        say: (Int) -> Unit,
        onChanged: () -> Unit,
    ): RemoteSpeaker = DlnaSpeaker(scope, localPlayer, resolve, say, onChanged).also { speaker = it }

    /** The service is going: the renderer stops and the speaker with it. */
    fun releaseSpeaker() {
        speaker?.takeIf { it.active }?.stop(resumeHere = false)
        speaker = null
    }
}
