package com.music.bitchord.ui.player

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/**
 * A lyrics-surface look, one of the Better Lyrics community themes as ported
 * from ytm-rs (see LyricsThemePresets.kt for credits). DEFAULT reproduces
 * wavr's current appearance exactly, so platforms that never pick a theme
 * (Android today) draw exactly what they drew before.
 */
data class LyricsThemeSpec(
    val id: String,
    val name: String,
    val creators: List<String> = emptyList(),
    val source: String = "",
    /** Font as the preset names it; the platform resolves it to a [fontFamily]. */
    val fontName: String? = null,
    /** Multiplier on the lyric font size; 1.0 = wavr's current look. */
    val fontScale: Float = 1f,
    /** Opacity of lines not yet sung; null = wavr's current dim. */
    val upcomingAlpha: Float? = null,
    /** Active-line glow strength; null = wavr's current glow. */
    val glowAlpha: Float? = null,
    /** True when the original animates letters in a wave — approximated for now. */
    val letterWave: Boolean = false,
    val wobble: Boolean = false,
    /** True when the original anchors every line to the start edge. */
    val alignStart: Boolean = false,
    val background: LyricsBackground = LyricsBackground.Default,
    /** Resolved by the platform from [fontName]; null keeps the player's font. */
    val fontFamily: FontFamily? = null,
    /** How the player's artwork sits under this theme; DEFAULT = untouched. */
    val artStyle: LyricsArtStyle = LyricsArtStyle.DEFAULT,
    /** The theme's accent colour (highlights); null keeps the player's. */
    val accent: Color? = null,
    /** reCover: words cast a soft shadow so they read over the full-bleed art. */
    val wordShadow: Boolean = false,
    /** reCover: sung (past) lines blur away instead of only dimming. */
    val sungBlur: Boolean = false,
    /** reCover: the artwork backdrop is drawn grayscale. */
    val grayscaleArt: Boolean = false,
    /** reCover: a small text card for the song sits in the top corner. */
    val infoChip: Boolean = false,
    /** Multiplier on the blur of off lines; 1.0 = wavr's current falloff. */
    val blurScale: Float = 1f,
    /** Spicy: opacity of a light pill behind the line being sung; null = none. */
    val activeBackground: Float? = null,
) {
    companion object {
        val DEFAULT = LyricsThemeSpec(id = "wavr", name = "wavr (default)")
    }
}

sealed interface LyricsBackground {
    /** The player's usual artwork wash, untouched. */
    data object Default : LyricsBackground

    /** A flat colour behind the lyrics. */
    data class Solid(val color: Color) : LyricsBackground

    /** The artwork wash with an explicit dim strength (ytm-rs's np_dim). */
    data class DimmedArt(val strength: Float) : LyricsBackground
}

val LocalLyricsTheme = compositionLocalOf { LyricsThemeSpec.DEFAULT }

/** How a lyrics theme places the player's artwork (desktop stacked panes). */
enum class LyricsArtStyle {
    /** The player's own sleeve, exactly as it draws today. */
    DEFAULT,
    /** reCover: the artwork fills the player edge to edge, blurred, fading
     *  toward the lyrics; the separate sleeve pane is hidden. */
    FULL_BLEED_FADE,
    /** Spinning Record: the sleeve is a circle that slowly rotates. */
    CIRCLE_SPIN,
    /** Themes that hide the sleeve outright. */
    HIDDEN,
}

fun lyricsThemeById(id: String?): LyricsThemeSpec =
    LYRICS_THEME_PRESETS.firstOrNull { it.id == id } ?: LyricsThemeSpec.DEFAULT
