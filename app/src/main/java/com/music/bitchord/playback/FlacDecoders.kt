package com.music.bitchord.playback

import android.media.MediaCodecList
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.OutputPcmMode
import java.util.Locale

/**
 * Which FLAC decoder the player reaches for, and in what order.
 *
 * The candidates come from the system: every device lists the AOSP software
 * decoder, newer ones add the in-process Symphonia (Rust) implementation, and
 * Samsung devices add their proprietary `c2.sec`/`OMX.SEC` one. The default
 * answers preserve the behaviour that shipped before this screen existed —
 * the in-process decoder first where present, the Samsung one never — and the
 * listener's own order and ticked set, once saved, replace them.
 *
 * Everything the UI and the selector need is derived from the codec list, so
 * a decoder that is not on the device is never offered and one that vanishes
 * in an OS update falls out on read: enabling and ordering are matched
 * against the probe by name, case-insensitively, and unknown names are
 * carried rather than dropped.
 */
object FlacDecoders {

    private const val TAG = "BitChord"

    private const val MIME_FLAC = "audio/flac"

    /** One FLAC decoder the device exposes, as the priority list shows it. */
    data class Entry(val name: String, val kind: Kind)

    /** What a codec name is, for labels and for the Samsung default-off rule. */
    enum class Kind {
        /** `c2.android.inproc.flac.decoder` — the Symphonia Rust implementation. */
        INPROC,

        /** `c2.android.flac.decoder` — the older native AOSP software decoder. */
        PLATFORM,

        /** `OMX.google.flac.decoder` — the legacy software decoder. */
        GOOGLE,

        /** Samsung's proprietary decoder — off until the listener opts in. */
        SAMSUNG,

        /** Anything else the codec list names for FLAC. */
        UNKNOWN,
    }

    fun kindOf(name: String): Kind {
        val normalized = name.lowercase(Locale.ROOT)
        return when {
            normalized == AudioOutputPolicy.INPROC_FLAC_DECODER_NAME -> Kind.INPROC
            normalized == "c2.android.flac.decoder" -> Kind.PLATFORM
            normalized == "omx.google.flac.decoder" -> Kind.GOOGLE
            AudioOutputPolicy.isUnsafeFloatFlacDecoder(name) -> Kind.SAMSUNG
            else -> Kind.UNKNOWN
        }
    }

    /**
     * Every FLAC decoder on the device, asked once per process: the codec
     * list cannot change while the app is running, and the walk costs tens
     * of milliseconds.
     */
    fun deviceEntries(): List<Entry> = probed ?: probe().also { probed = it }

    @Volatile
    private var probed: List<Entry>? = null

    private fun probe(): List<Entry> {
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    !info.isEncoder && info.supportedTypes.any {
                        it.equals(MIME_FLAC, ignoreCase = true)
                    }
                }
                .map { Entry(it.name, kindOf(it.name)) }
        }.onSuccess {
            TrackLog.d(TAG, "FLAC decoders: ${it.map(Entry::name).ifEmpty { listOf("none") }}")
        }.getOrElse {
            TrackLog.w(TAG, "could not read the FLAC codec list — ${it.message}")
            emptyList()
        }
    }

    /**
     * The order the settings list shows: the saved order for the decoders
     * that are still on the device, then anything newly seen in probe order.
     * A first run — nothing saved — is the probe with the in-process decoder
     * moved first, which is also what the player did before this screen.
     */
    fun displayEntries(savedOrder: List<String> = AppSettings.flacDecoderOrder.value): List<Entry> {
        val probed = deviceEntries()
        if (savedOrder.isEmpty()) return defaultOrder(probed)
        val kept = savedOrder.mapNotNull { name -> probed.firstOrNull { it.name.equals(name, ignoreCase = true) } }
        return kept + probed.filterNot { entry -> kept.any { it.name.equals(entry.name, ignoreCase = true) } }
    }

    /**
     * The decoders the player may use: the saved ticked set, or everything
     * but Samsung's on a first run — its float-output timestamps are why the
     * selector screened it out before this screen existed.
     */
    fun displayEnabled(saved: Set<String>? = AppSettings.flacDecodersEnabled.value): Set<String> =
        saved ?: defaultEnabled(deviceEntries().map { it.name })

    /** [names] minus Samsung's proprietary decoders, which stay opt-in. */
    fun defaultEnabled(names: List<String>): Set<String> =
        names.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it) }.toSet()

    /** [entries] with the in-process decoder first where present. */
    fun defaultOrder(entries: List<Entry>): List<Entry> {
        val names = AudioOutputPolicy.preferInprocFlacDecoder(entries.map { it.name }) { it }
        val byName = entries.associateBy { it.name.lowercase(Locale.ROOT) }
        return names.mapNotNull { byName[it.lowercase(Locale.ROOT)] }
    }

    /**
     * Orders ExoPlayer's [candidates] for playback: enabled decoders in the
     * resolved priority order, then any candidate the saved order never named
     * in the system's own relative order.
     *
     * A preference that would leave nothing — everything ticked off, or a
     * saved set from before an OS update that matches nothing on this list —
     * plays through the candidates untouched instead of silencing the track.
     * Generic over the candidate type so the ordering stays unit-testable
     * without a codec runtime; [nameOf] reads the decoder name for each entry.
     */
    fun <T> orderForPlayback(candidates: List<T>, nameOf: (T) -> String): List<T> {
        if (candidates.isEmpty()) return candidates
        val ordered = applyPriority(
            candidates,
            displayEntries().map { it.name },
            displayEnabled(),
            nameOf,
        )
        return applyFloatGuard(ordered, AppSettings.outputPcmMode.value, nameOf)
    }

    /**
     * Samsung's decoder distorts with float PCM, so when float output is
     * requested it is skipped automatically and the next decoder plays
     * instead. An empty answer is intentional where Samsung is all there is:
     * the selector then reports no platform decoder and the FFmpeg renderer
     * takes the track, which is the same fallback as before this screen.
     */
    fun <T> applyFloatGuard(
        ordered: List<T>,
        outputPcmMode: OutputPcmMode,
        nameOf: (T) -> String,
    ): List<T> {
        if (outputPcmMode != OutputPcmMode.FLOAT_32) return ordered
        return ordered.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(nameOf(it)) }
    }

    /**
     * [orderForPlayback] with the inputs given rather than read: [order] is
     * the priority top-first, [enabled] the names the player may use.
     */
    fun <T> applyPriority(
        candidates: List<T>,
        order: List<String>,
        enabled: Set<String>,
        nameOf: (T) -> String,
    ): List<T> {
        val enabledLower = enabled.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val rank = order.withIndex().associate { (index, name) -> name.lowercase(Locale.ROOT) to index }
        val kept = candidates.filter { nameOf(it).lowercase(Locale.ROOT) in enabledLower }
        if (kept.isEmpty()) return candidates
        // Sorted stably: a candidate the order never named keeps the system's
        // relative order behind the ranked ones rather than jumping the queue.
        return (kept.filter { nameOf(it).lowercase(Locale.ROOT) in rank }.sortedBy { rank[nameOf(it).lowercase(Locale.ROOT)]!! } +
            kept.filter { nameOf(it).lowercase(Locale.ROOT) !in rank })
    }
}
