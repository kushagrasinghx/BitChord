package com.music.bitchord.playback

import com.music.bitchord.data.settings.OutputPcmMode

/**
 * Decides whether Media3 may open a PCM-float AudioTrack.
 *
 * Float output is not a quality switch that is safe on every Android route.
 * Some OEM speaker paths accept the AudioTrack and then convert it to PCM16 in
 * AudioFlinger; on affected Samsung FLAC decoders that combination can also
 * produce timestamp discontinuities and severely distorted output. Only an
 * explicitly selected external route that advertises PCM float is allowed.
 */
internal object AudioOutputPolicy {
    /** Backwards-compatible USB-specific check. */
    fun shouldUseFloatOutput(
        requestedMode: OutputPcmMode,
        isPreferredUsbRoute: Boolean,
        advertisesPcmFloat: Boolean,
    ): Boolean = requestedMode == OutputPcmMode.FLOAT_32 &&
        isPreferredUsbRoute &&
        advertisesPcmFloat

    /**
     * Route-aware float output decision.
     *
     * - Built-in phone speaker (PHONE) must remain capped at 16-bit to prevent OEM mixer
     *   issues and distortion on affected device paths.
     * - External routes (USB, Bluetooth, Wired, HDMI) are allowed to use Float32 output
     *   if requested and actively advertised by the route's AudioDeviceInfo encodings.
     * - A Bluetooth route whose negotiated A2DP codec carries more than 16 bits
     *   (LDAC / aptX HD at 24 or 32 bits) uses float regardless of the requested mode.
     *   A2DP devices almost never list PCM_FLOAT in their encodings, and without a
     *   float track Media3 truncates a hi-res source to 16 bits before the codec
     *   ever sees it. [bluetoothCodecBitDepth] must come from authoritative telemetry.
     */
    fun shouldUseFloatOutput(
        requestedMode: OutputPcmMode,
        routeKind: AudioRouting.Kind,
        advertisesPcmFloat: Boolean,
        bluetoothCodecBitDepth: Int? = null,
    ): Boolean {
        if (routeKind == AudioRouting.Kind.PHONE) return false
        if (routeKind == AudioRouting.Kind.BLUETOOTH && (bluetoothCodecBitDepth ?: 0) > 16) return true
        if (requestedMode != OutputPcmMode.FLOAT_32) return false
        return advertisesPcmFloat
    }

    /** Samsung's vendor FLAC decoder emits invalid timestamps with PCM float. */
    fun isUnsafeFloatFlacDecoder(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized == "c2.sec.flac.decoder" ||
            (normalized.startsWith("omx.sec.") && normalized.contains("flac"))
    }

    /**
     * The platform's in-process FLAC decoder, present on systems whose FLAC
     * stack is the Symphonia Rust implementation rather than the older native
     * one. In-process means it runs inside the app instead of the codec
     * process, so it avoids the IPC hop per buffer; as an AOSP software
     * decoder it is safe for PCM-float output, unlike the vendor decoders
     * [isUnsafeFloatFlacDecoder] screens out.
     */
    const val INPROC_FLAC_DECODER_NAME = "c2.android.inproc.flac.decoder"

    /**
     * Moves [INPROC_FLAC_DECODER_NAME] to the front of FLAC [candidates],
     * leaving the order untouched when the system does not expose it.
     *
     * Presence is the whole gate: older systems list only
     * `c2.android.flac.decoder` (or a vendor decoder), and on those the
     * returned list is the caller's own order, so playback falls back to the
     * previous decoder exactly as before. Generic over the candidate type so
     * the ordering stays unit-testable without a codec runtime; [nameOf]
     * reads the decoder name Media3 reports for each entry.
     */
    fun <T> preferInprocFlacDecoder(candidates: List<T>, nameOf: (T) -> String): List<T> =
        preferInprocDecoder(candidates, INPROC_FLAC_DECODER_NAME, nameOf)

    /**
     * Moves [inprocName] to the front of [candidates], leaving the order
     * untouched when the system does not expose it.
     *
     * Generic over the candidate type so the ordering stays unit-testable
     * without a codec runtime; [nameOf] reads the decoder name Media3
     * reports for each entry.
     */
    fun <T> preferInprocDecoder(candidates: List<T>, inprocName: String, nameOf: (T) -> String): List<T> {
        val index = candidates.indexOfFirst {
            nameOf(it).equals(inprocName, ignoreCase = true)
        }
        if (index <= 0) return candidates
        return buildList(candidates.size) {
            add(candidates[index])
            candidates.forEachIndexed { i, candidate -> if (i != index) add(candidate) }
        }
    }
}
