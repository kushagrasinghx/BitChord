package com.music.bitchord.ui.player

/** Preserve the previous mixer settings even though HQ 5 exposes only vocals. */
enum class KaraokeStem { Vocals, Drums, Bass, Other }

/** Karaoke's four levels, 1 as recorded and 0 gone; kept across launches. */
data class KaraokeMix(
    val vocals: Float = 0f,
    val drums: Float = 1f,
    val bass: Float = 1f,
    val other: Float = 1f,
) {
    operator fun get(stem: KaraokeStem): Float = when (stem) {
        KaraokeStem.Vocals -> vocals
        KaraokeStem.Drums -> drums
        KaraokeStem.Bass -> bass
        KaraokeStem.Other -> other
    }

    fun with(stem: KaraokeStem, level: Float): KaraokeMix = when (stem) {
        KaraokeStem.Vocals -> copy(vocals = level)
        KaraokeStem.Drums -> copy(drums = level)
        KaraokeStem.Bass -> copy(bass = level)
        KaraokeStem.Other -> copy(other = level)
    }
}
