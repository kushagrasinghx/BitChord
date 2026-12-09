package com.music.bitchord.playback.mpv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.music.bitchord.data.TrackLog
import com.music.bitchord.playback.audio.DecoderAvailability

/**
 * The app's handle on the vendored libmpv (see `native/mpv/README.md`):
 * process-wide, thread-safe, driven synchronously. mpv owns its clock and
 * its AudioTrack; this object translates transport into `loadfile`/`seek`/
 * properties and drains its event queue off the caller's loops — it owns no
 * threads of its own.
 *
 * Audio focus and the headset-unplug broadcast are honoured here rather than
 * in mpv, which knows nothing about them: focus is requested on play and a
 * loss pauses, exactly as the ExoPlayer path behaves.
 */
object MpvEngine {

    private const val TAG = "MpvEngine"

    const val EVENT_EOF = 1
    const val EVENT_ERROR = 2

    /** A reading of the engine: positions in ms, durations -1 while unknown. */
    data class Snapshot(val positionMs: Long, val durationMs: Long, val paused: Boolean)

    /**
     * Whether the native libraries load on this device. Cheap after the first
     * call; creating the instance itself waits for [ensure]. The service calls
     * this once on a worker thread so Settings already knows before it opens.
     */
    fun probeLibraries(): Boolean {
        if (!DecoderAvailability.libmpv) {
            val loaded = runCatching {
                System.loadLibrary("mpv")
                System.loadLibrary("bitchord_mpv")
                true
            }.onFailure {
                TrackLog.w(TAG, "libmpv bridge unavailable — ${it.message}")
            }.getOrDefault(false)
            if (loaded) DecoderAvailability.libmpv = true
        }
        return DecoderAvailability.libmpv
    }

    /** See [probeLibraries] — kept as a property for call sites that only ask. */
    val available: Boolean
        get() = probeLibraries()

    @Volatile
    private var handle: Long = 0L
    private var appContext: Context? = null
    private var userVolume01 = 1f
    private var ducked = false
    private var noisyReceiver: BroadcastReceiver? = null

    @Synchronized
    fun ensure(context: Context): Boolean {
        if (!probeLibraries()) return false
        appContext = context.applicationContext
        if (handle == 0L) {
            handle = nativeCreate()
            TrackLog.d(TAG, if (handle != 0L) "mpv instance ready" else "mpv_create failed")
        }
        return handle != 0L
    }

    /**
     * Opens [url] for playback from [startPositionMs], replacing whatever is
     * loaded. [headers] ride the load as file-local options, never the global
     * namespace. False when the backend is unavailable, focus is refused, or
     * mpv rejects the load.
     */
    fun play(url: String, headers: Map<String, String> = emptyMap(), startPositionMs: Long = 0L): Boolean {
        val h = handle
        if (h == 0L) return false
        if (!requestFocus()) {
            TrackLog.w(TAG, "audio focus refused; not starting $url")
            return false
        }
        val rc = nativeLoadFile(h, url, fileOptions(headers))
        if (rc < 0) {
            TrackLog.w(TAG, "mpv rejected loadfile ($rc): $url")
            return false
        }
        if (startPositionMs > 0) nativeSeek(h, startPositionMs / 1000.0)
        focusPaused = false
        nativeSetPaused(h, false)
        applyVolume()
        registerNoisy()
        return true
    }

    fun setPaused(paused: Boolean) {
        val h = handle
        if (h != 0L) nativeSetPaused(h, paused)
    }

    /**
     * Unpauses, taking audio focus first. False when focus is refused — the
     * engine stays paused and the caller should too.
     */
    fun resume(): Boolean {
        val h = handle
        if (h == 0L) return false
        if (!requestFocus()) return false
        focusPaused = false
        nativeSetPaused(h, false)
        applyVolume()
        registerNoisy()
        return true
    }

    fun setSpeed(speed: Float) {
        val h = handle
        if (h != 0L && speed > 0) nativeSetDouble(h, "speed", speed.toDouble())
    }

    /** Paused by a focus loss the listener has not yet handed back. */
    fun focusPaused(): Boolean = focusPaused

    fun seekTo(positionMs: Long) {
        val h = handle
        if (h != 0L) nativeSeek(h, positionMs / 1000.0)
    }

    fun stop() {
        val h = handle
        if (h != 0L) nativeStop(h)
        focusPaused = false
        unregisterNoisy()
        abandonFocus()
    }

    fun setVolume01(volume: Float) {
        userVolume01 = volume.coerceIn(0f, 1f)
        applyVolume()
    }

    private fun applyVolume() {
        val h = handle
        if (h != 0L) nativeSetVolume(h, if (ducked) userVolume01 * 0.2f else userVolume01)
    }

    fun snapshot(): Snapshot? {
        val h = handle
        if (h == 0L) return null
        val position = nativeGetDouble(h, "time-pos")
            .takeIf { it >= 0 }
            ?.let { (it * 1000).toLong() } ?: 0L
        val duration = nativeGetDouble(h, "duration")
            .takeIf { it > 0 }
            ?.let { (it * 1000).toLong() } ?: -1L
        return Snapshot(position, duration, nativeGetFlag(h, "pause"))
    }

    /**
     * Drains mpv's event queue without blocking: a bitmask of [EVENT_EOF] and
     * [EVENT_ERROR]. Called off the player's position loop.
     */
    fun drainEvents(): Int {
        val h = handle
        return if (h == 0L) 0 else nativePollEvents(h)
    }

    fun release() {
        stop()
        val h = handle
        handle = 0L
        if (h != 0L) nativeDestroy(h)
    }

    @Volatile
    private var focusPaused = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusPaused = true
                setPaused(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                applyVolume()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (ducked) {
                ducked = false
                applyVolume()
            }
        }
    }

    private var focusRequest: AudioFocusRequest? = null

    private fun audioManager(): AudioManager? =
        appContext?.getSystemService(AudioManager::class.java)

    private fun requestFocus(): Boolean {
        val manager = audioManager() ?: return true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        return manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_FAILED
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager()?.abandonAudioFocusRequest(it) }
        focusRequest = null
        ducked = false
    }

    private fun registerNoisy() {
        if (noisyReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                setPaused(true)
            }
        }
        noisyReceiver = receiver
        appContext?.registerReceiver(receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    private fun unregisterNoisy() {
        noisyReceiver?.let { appContext?.unregisterReceiver(it) }
        noisyReceiver = null
    }

    /**
     * Per-track headers as one file-local `http-header-fields` option,
     * length-prefixed (`%N%`) so commas inside values — a User-Agent's
     * "KHTML, like Gecko" — never split the list. Entries carrying CR, LF or
     * NUL would inject into the request and are dropped, as are keys carrying
     * a colon or comma.
     */
    internal fun fileOptions(headers: Map<String, String>): String {
        val clean = headers.entries.filter { (key, value) ->
            key.isNotBlank() && ':' !in key && ',' !in key &&
                '\r' !in value && '\n' !in value && '\u0000' !in value
        }
        if (clean.isEmpty()) return ""
        val joined = clean.joinToString(",") { (key, value) -> "$key: $value" }
        val bytes = joined.toByteArray(Charsets.UTF_8).size
        return "http-header-fields=%$bytes%$joined"
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeLoadFile(handle: Long, url: String, options: String): Int
    private external fun nativeStop(handle: Long)
    private external fun nativeSetPaused(handle: Long, paused: Boolean)
    private external fun nativeSeek(handle: Long, seconds: Double)
    private external fun nativeSetVolume(handle: Long, volume01: Float)
    private external fun nativeSetDouble(handle: Long, name: String, value: Double)
    private external fun nativeGetDouble(handle: Long, name: String): Double
    private external fun nativeGetFlag(handle: Long, name: String): Boolean
    private external fun nativePollEvents(handle: Long): Int
}
