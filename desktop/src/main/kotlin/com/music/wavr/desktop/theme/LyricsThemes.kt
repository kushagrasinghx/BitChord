package com.music.wavr.desktop.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font as ResFont
import com.music.bitchord.ui.player.LyricsThemeSpec
import com.music.bitchord.ui.player.lyricsThemeById

/**
 * Resolves a lyrics theme's named font to a real FontFamily on desktop.
 *
 * Bundled OFL faces (Inter, Figtree, DM Sans, licenses in resources/fonts/OFL.txt)
 * cover the presets that name them; proprietary faces (Google Sans Flex,
 * Spotify Mix, Segoe UI, Switzer) map to Inter as the closest free match —
 * the presets' look comes through in size, dim and glow regardless.
 */
object LyricsThemeFonts {

    val inter: FontFamily by lazy {
        runCatching { FontFamily(ResFont(resource = "fonts/inter.ttf", weight = FontWeight.Normal)) }
            .getOrDefault(WavrFonts.sans)
    }
    val figtree: FontFamily by lazy {
        runCatching { FontFamily(ResFont(resource = "fonts/figtree.ttf", weight = FontWeight.Normal)) }
            .getOrDefault(WavrFonts.sans)
    }
    val dmSans: FontFamily by lazy {
        runCatching { FontFamily(ResFont(resource = "fonts/dmsans.ttf", weight = FontWeight.Normal)) }
            .getOrDefault(WavrFonts.sans)
    }

    private fun familyFor(fontName: String?): FontFamily? = when (fontName) {
        null -> null
        "SF Pro Display" -> WavrFonts.sans
        "Figtree" -> figtree
        "Inter" -> inter
        "DM Sans" -> dmSans
        // Not freely redistributable; Inter stands in for them.
        "Google Sans Flex", "Spotify Mix UI Title", "Switzer" -> inter
        else -> if (fontName.startsWith("Segoe UI")) inter else null
    }

    /** The preset with its font resolved, ready for LocalLyricsTheme. */
    fun resolve(id: String?): LyricsThemeSpec {
        val spec = lyricsThemeById(id)
        return spec.copy(fontFamily = familyFor(spec.fontName))
    }
}
