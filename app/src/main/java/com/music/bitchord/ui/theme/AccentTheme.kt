package com.music.azmusic.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/** Pilihan warna aksen siap pakai (ARGB). Nilai 0 dipakai untuk "bawaan". */
val AccentPresets: List<Int> = listOf(
    0xFF7AA2F7.toInt(),
    0xFF4FD1C5.toInt(),
    0xFF7BD88F.toInt(),
    0xFFF2C94C.toInt(),
    0xFFFF9F6B.toInt(),
    0xFFFF6B8A.toInt(),
    0xFFC084FC.toInt(),
    0xFFE879F9.toInt(),
)

/**
 * Mewarnai skema warna dengan sebuah aksen: tombol, saklar, dan penanda
 * terpilih memakai aksen, sedangkan latar dan permukaan diberi semburat
 * halus dari warna yang sama. Tanpa aksen, skema bawaan dikembalikan apa adanya.
 */
fun themedColors(base: ColorScheme, accent: Color?, dark: Boolean): ColorScheme {
    if (accent == null) return base
    val a = readableAccent(accent, dark)
    val onA = if (a.luminance() > 0.5f) Color.Black else Color.White
    return base.copy(
        primary = a,
        onPrimary = onA,
        primaryContainer = lerp(base.surface, a, 0.28f),
        onPrimaryContainer = base.onSurface,
        secondary = a,
        tertiary = a,
        surfaceTint = a,
        inversePrimary = a,
        background = lerp(base.background, accent, if (dark) 0.09f else 0.06f),
        surface = lerp(base.surface, accent, if (dark) 0.14f else 0.08f),
        surfaceVariant = lerp(base.surfaceVariant, accent, if (dark) 0.22f else 0.14f),
        outline = lerp(base.outline, accent, 0.25f),
    )
}

/** Menjaga aksen tetap terbaca: dibuat lebih terang di tema gelap, lebih gelap di tema terang. */
private fun readableAccent(c: Color, dark: Boolean): Color {
    return if (dark) {
        lerp(c, Color.White, if (c.luminance() < 0.28f) 0.35f else 0.15f)
    } else {
        if (c.luminance() > 0.35f) lerp(c, Color.Black, 0.40f) else c
    }
}
