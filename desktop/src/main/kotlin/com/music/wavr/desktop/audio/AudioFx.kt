package com.music.wavr.desktop.audio

import com.music.wavr.desktop.storage.ExtraSettings

/** Ported from ytm-rs audio/eq.rs: same 10 bands and presets, realised as mpv lavfi filters. */
object AudioFx {
    val BANDS = listOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    const val MAX_DB = 12f
    val PRESETS: List<Pair<String, List<Float>>> = listOf(
        "Flat" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Bass boost" to listOf(6f, 5f, 4f, 2f, 0.5f, 0f, 0f, 0f, 0f, 0f),
        "Treble boost" to listOf(0f, 0f, 0f, 0f, 0f, 0.5f, 2f, 4f, 5f, 6f),
        "Vocal" to listOf(-2f, -2f, -1f, 0f, 2f, 3f, 3f, 2f, 0f, -1f),
        "Rock" to listOf(4f, 3f, 2f, 0f, -1f, -1f, 1f, 2f, 3f, 4f),
        "Pop" to listOf(-1f, 1f, 2f, 3f, 2f, 0f, -1f, -1f, 1f, 1f),
        "Electronic" to listOf(5f, 4f, 1f, 0f, -2f, 0f, 1f, 2f, 4f, 5f),
        "Acoustic" to listOf(3f, 3f, 2f, 1f, 1f, 1f, 2f, 3f, 2f, 2f),
        "Classical" to listOf(3f, 2f, 1f, 0f, 0f, 0f, -1f, 1f, 2f, 3f),
        "Late night" to listOf(5f, 4f, 2f, 0f, 0f, 0f, 0f, 1f, 3f, 4f),
    )

    /** mpv `af` value for these settings, or "" when everything is neutral. */
    fun filterChain(x: ExtraSettings): String {
        val f = mutableListOf<String>()
        if (x.eqEnabled && x.eqGains.size == 10 && x.eqGains.any { it != 0f }) {
            // Pre-gain by the largest boost so a bass-heavy curve can't clip.
            val pre = -(x.eqGains.maxOrNull() ?: 0f).coerceAtLeast(0f)
            if (pre != 0f) f += "volume=${"%.1f".format(java.util.Locale.ROOT, pre)}dB"
            x.eqGains.forEachIndexed { i, g ->
                if (g != 0f) {
                    f += "equalizer=f=${BANDS[i]}:t=o:w=1:g=${"%.1f".format(java.util.Locale.ROOT, g.coerceIn(-MAX_DB, MAX_DB))}"
                }
            }
        }
        if (x.monoDownmix) f += "pan=mono|c0=0.5*c0+0.5*c1"
        if (x.normalize) f += "dynaudnorm=f=250:g=15"
        if (x.skipSilence) f += "silenceremove=stop_periods=-1:stop_duration=0.8:stop_threshold=-50dB"
        return if (f.isEmpty()) "" else "lavfi=[" + f.joinToString(",") + "]"
    }
}
