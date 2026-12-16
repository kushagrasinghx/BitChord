package com.music.bitchord.playback.karaoke

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.playback.smart.AutomixModels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether this phone can run Karaoke: the stem separator ([StemSeparator]) works a 7.8 s
 * segment of a song ahead of the playhead in ~0.85 GB, and has to stay ahead of playback.
 * A flagship does that with room to spare; a mid-range phone usually can't keep up, and a
 * phone with little memory would have the app killed under it.
 *
 * Two steps. A phone short of memory or cores is turned away at once ([mayRun]), before
 * its user downloads a model it can't use. Any other phone is timed on the first full
 * window it works out ([record]): one that prepares song faster than [MIN_SPEED] times
 * real time passes, a slower one is told Karaoke needs a faster phone and its model is
 * deleted. The verdict is kept until the app is updated, since a new version may run the
 * model faster.
 */
object KaraokeDevice {
    enum class Verdict { Unknown, Capable, TooSlow }

    private val _verdict = MutableStateFlow(Verdict.Unknown)
    val verdict: StateFlow<Verdict> = _verdict.asStateFlow()

    /** Karaoke is out of reach here: too little memory or too few cores, or timed too slow. */
    private val _unsupported = MutableStateFlow(false)
    val unsupported: StateFlow<Boolean> = _unsupported.asStateFlow()

    /** Whether this phone may try Karaoke at all; settles at [install], false until then. */
    @Volatile var mayRun = false
        private set

    private var prefs: SharedPreferences? = null

    fun install(context: Context) {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }
        mayRun = manager != null &&
            !manager.isLowRamDevice &&
            memory.totalMem >= MIN_MEMORY_BYTES &&
            Runtime.getRuntime().availableProcessors() >= MIN_CORES &&
            Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { prefs = it }
        // Timed again when the app or the model changes: either may run faster.
        val timedHere = stored.getInt(KEY_VERSION, -1) == BuildConfig.VERSION_CODE &&
            stored.getString(KEY_MODEL, null) == AutomixModels.STEMS.fileName
        _verdict.value = if (timedHere) {
            Verdict.entries.getOrNull(stored.getInt(KEY_VERDICT, 0)) ?: Verdict.Unknown
        } else {
            Verdict.Unknown
        }
        _unsupported.value = !mayRun || _verdict.value == Verdict.TooSlow
        Log.i(TAG, "memory ${memory.totalMem / 1_000_000} MB, ${Runtime.getRuntime().availableProcessors()} cores: " +
            "may run $mayRun, verdict ${_verdict.value}")
    }

    /**
     * The first full window's timing: [audioSeconds] of song prepared in [millis]. Settles
     * the verdict the first time; returns it.
     */
    fun record(audioSeconds: Double, millis: Long): Verdict {
        if (_verdict.value != Verdict.Unknown) return _verdict.value
        val speed = audioSeconds * 1000.0 / millis.coerceAtLeast(1)
        val verdict = if (speed >= MIN_SPEED) Verdict.Capable else Verdict.TooSlow
        Log.i(TAG, "separated ${"%.1f".format(audioSeconds)} s in $millis ms (${"%.2f".format(speed)}x): $verdict")
        _verdict.value = verdict
        _unsupported.value = verdict == Verdict.TooSlow
        prefs?.edit()
            ?.putInt(KEY_VERDICT, verdict.ordinal)
            ?.putInt(KEY_VERSION, BuildConfig.VERSION_CODE)
            ?.putString(KEY_MODEL, AutomixModels.STEMS.fileName)
            ?.apply()
        return verdict
    }

    private const val TAG = "KaraokeDevice"
    private const val PREFS = "karaoke_device"
    private const val KEY_VERDICT = "verdict"
    private const val KEY_VERSION = "version"
    private const val KEY_MODEL = "model"

    /** An 8 GB phone reports a little under 8e9 bytes, what the system keeps for itself taken off. */
    private const val MIN_MEMORY_BYTES = 7_000_000_000L
    private const val MIN_CORES = 8

    /**
     * How much faster than playback Karaoke has to prepare song on its first, cool window.
     * Minutes of it heat a phone up: a Galaxy S25 charging at the same time slowed to ~55%
     * of its first window's speed. A phone has to stay above 1x through that, so its first
     * window has to manage nearly twice playback.
     */
    private const val MIN_SPEED = 1.8
}
