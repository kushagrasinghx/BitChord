package com.music.bitchord.playback

import android.media.MediaCodecList
import androidx.annotation.StringRes
import com.music.bitchord.R
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.OutputPcmMode
import java.util.Locale

/**
 * Which audio decoder the player reaches for, and in what order — per format.
 *
 * The candidates come from the system: every device lists the AOSP software
 * decoder, newer ones add the in-process implementation, and Samsung devices
 * add their proprietary `c2.sec`/`OMX.SEC` one for FLAC. The default answers
 * preserve the behaviour that shipped before this screen existed — the
 * in-process decoder first where present, Samsung's never — and the
 * listener's own order and ticked set, once saved, replace them.
 *
 * Everything the UI and the selector need is derived from the codec list, so
 * a decoder that is not on the device is never offered and one that vanishes
 * in an OS update falls out on read: enabling and ordering are matched
 * against the probe by name, case-insensitively, and unknown names are
 * carried rather than dropped.
 */
object AudioDecoders {

    private const val TAG = "BitChord"

    /**
     * The formats with an in-process decoder worth preferring: where the
     * system exposes [inprocName], it runs inside the app instead of the
     * codec process, so it avoids the IPC hop per buffer.
     */
    enum class Format(
        /** Settings-key suffix and section tag: `flac`, `aac`, `opus`, `mp3`, `vorbis`. */
        val key: String,
        val mime: String,
        /** `flac` in `c2.android.flac.decoder` — names the legacy decoders. */
        val codec: String,
        /**
         * The in-process decoder, or null where no system ships one: such a
         * format still gets a priority list — the device decoders in system
         * order — but nothing to move first. `audio/mpeg` covers MP1 and MP2
         * alongside MP3, and `audio/mp4a-latm` covers AAC-LC, for the same
         * reason no extra sections are needed for them.
         */
        val inprocName: String?,
        /** Section header; a proper noun, nothing to translate. */
        val label: String,
        /** What the in-process row says about itself, if there is one. */
        @param:StringRes val inprocDetail: Int?,
    ) {
        FLAC(
            "flac", "audio/flac", "flac",
            "c2.android.inproc.flac.decoder", "FLAC",
            R.string.flac_decoder_inprocess_detail,
        ),
        AAC(
            "aac", "audio/mp4a-latm", "aac",
            "c2.android.inproc.aac.decoder", "AAC",
            R.string.aac_decoder_inprocess_detail,
        ),
        OPUS(
            "opus", "audio/opus", "opus",
            "c2.android.inproc.opus.decoder", "Opus",
            R.string.opus_decoder_inprocess_detail,
        ),
        MP3(
            "mp3", "audio/mpeg", "mp3",
            "c2.android.inproc.mp3.decoder", "MP3",
            R.string.mp3_decoder_inprocess_detail,
        ),
        VORBIS(
            "vorbis", "audio/vorbis", "vorbis",
            null, "Vorbis",
            null,
        );
    }

    fun formatFor(mime: String): Format? =
        Format.entries.firstOrNull { it.mime.equals(mime, ignoreCase = true) }

    /** One decoder the device exposes, as the priority list shows it. */
    data class Entry(val name: String, val kind: Kind)

    /** What a codec name is, for labels and for the Samsung default-off rule. */
    enum class Kind {
        /** `c2.android.inproc.*.decoder` — runs inside the app. */
        INPROC,

        /** `c2.android.*.decoder` — the older native AOSP software decoder. */
        PLATFORM,

        /** `OMX.google.*.decoder` — the legacy software decoder. */
        GOOGLE,

        /** Samsung's proprietary decoder — off until the listener opts in. */
        SAMSUNG,

        /** Anything else the codec list names. */
        UNKNOWN,
    }

    fun kindOf(format: Format, name: String): Kind {
        val normalized = name.lowercase(Locale.ROOT)
        val inprocName = format.inprocName
        return when {
            inprocName != null && normalized == inprocName -> Kind.INPROC
            normalized == "c2.android.${format.codec}.decoder" -> Kind.PLATFORM
            normalized == "omx.google.${format.codec}.decoder" -> Kind.GOOGLE
            format == Format.FLAC && AudioOutputPolicy.isUnsafeFloatFlacDecoder(name) -> Kind.SAMSUNG
            else -> Kind.UNKNOWN
        }
    }

    /**
     * Every decoder on the device for [format], asked once per process: the
     * codec list cannot change while the app is running, and the walk costs
     * tens of milliseconds.
     */
    fun deviceEntries(format: Format): List<Entry> =
        probed.getOrPut(format) { probe(format) }

    @Volatile
    private var probed: MutableMap<Format, List<Entry>> = mutableMapOf()

    private fun probe(format: Format): List<Entry> {
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    !info.isEncoder && info.supportedTypes.any {
                        it.equals(format.mime, ignoreCase = true)
                    }
                }
                .map { Entry(it.name, kindOf(format, it.name)) }
        }.onSuccess {
            TrackLog.d(TAG, "${format.label} decoders: ${it.map(Entry::name).ifEmpty { listOf("none") }}")
        }.getOrElse {
            TrackLog.w(TAG, "could not read the ${format.label} codec list — ${it.message}")
            emptyList()
        }
    }

    /**
     * The order the settings list shows: the saved order for the decoders
     * that are still on the device, then anything newly seen in probe order.
     * A first run — nothing saved — is the probe with the in-process decoder
     * moved first, which is also what the player did before this screen.
     */
    fun displayEntries(format: Format, savedOrder: List<String>): List<Entry> {
        val probed = deviceEntries(format)
        if (savedOrder.isEmpty()) return defaultOrder(format, probed)
        val kept = savedOrder.mapNotNull { name -> probed.firstOrNull { it.name.equals(name, ignoreCase = true) } }
        return kept + probed.filterNot { entry -> kept.any { it.name.equals(entry.name, ignoreCase = true) } }
    }

    /**
     * The decoders the player may use: the saved ticked set, or everything
     * but Samsung's on a first run — its float-output timestamps are why the
     * selector screened it out before this screen existed.
     */
    fun displayEnabled(format: Format, saved: Set<String>?): Set<String> =
        saved ?: defaultEnabled(deviceEntries(format).map { it.name })

    /** [names] minus Samsung's proprietary decoders, which stay opt-in. */
    fun defaultEnabled(names: List<String>): Set<String> =
        names.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it) }.toSet()

    /** [entries] with the in-process decoder first where one exists. */
    fun defaultOrder(format: Format, entries: List<Entry>): List<Entry> {
        val inprocName = format.inprocName ?: return entries
        val names = AudioOutputPolicy.preferInprocDecoder(entries.map { it.name }, inprocName) { it }
        val byName = entries.associateBy { it.name.lowercase(Locale.ROOT) }
        return names.mapNotNull { byName[it.lowercase(Locale.ROOT)] }
    }

    /**
     * Orders ExoPlayer's [candidates] for [format] for playback: enabled
     * decoders in the resolved priority order, then any candidate the saved
     * order never named in the system's own relative order.
     *
     * A preference that would leave nothing — everything ticked off, or a
     * saved set from before an OS update that matches nothing on this list —
     * plays through the candidates untouched instead of silencing the track.
     * Generic over the candidate type so the ordering stays unit-testable
     * without a codec runtime; [nameOf] reads the decoder name for each entry.
     */
    fun <T> orderForPlayback(format: Format, candidates: List<T>, nameOf: (T) -> String): List<T> {
        if (candidates.isEmpty()) return candidates
        val ordered = applyPriority(
            candidates,
            displayEntries(format, AppSettings.decoderOrderFor(format.key)).map { it.name },
            displayEnabled(format, AppSettings.decodersEnabledFor(format.key)),
            nameOf,
        )
        return applyFloatGuard(format, ordered, AppSettings.outputPcmMode.value, nameOf)
    }

    /**
     * Samsung's FLAC decoder distorts with float PCM, so when float output is
     * requested it is skipped automatically and the next decoder plays
     * instead. An empty answer is intentional where Samsung is all there is:
     * the selector then reports no platform decoder and the FFmpeg renderer
     * takes the track, which is the same fallback as before this screen.
     * Other formats have no such decoder and pass through untouched.
     */
    fun <T> applyFloatGuard(
        format: Format,
        ordered: List<T>,
        outputPcmMode: OutputPcmMode,
        nameOf: (T) -> String,
    ): List<T> {
        if (format != Format.FLAC || outputPcmMode != OutputPcmMode.FLOAT_32) return ordered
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
