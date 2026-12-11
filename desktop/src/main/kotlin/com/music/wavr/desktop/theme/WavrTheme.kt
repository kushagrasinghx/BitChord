package com.music.wavr.desktop.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.sp
import com.music.wavr.desktop.storage.WavrThemeMode

@Immutable
data class WavrColors(
    val mode: WavrThemeMode,
    val isDark: Boolean,
    val background: Color,
    val backgroundElevated: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val glassBackground: Color,
    val glassBorder: Color,
    val accent: Color,
    val accentBright: Color,
    val accentMuted: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val divider: Color,
    val pillBackground: Color,
    val pillActiveBackground: Color,
    val shadowColor: Color,
    val error: Color,
    val success: Color,
)

val ObsidianColors = WavrColors(
    mode = WavrThemeMode.OBSIDIAN,
    isDark = true,
    background = Color(0xFF09090B),
    backgroundElevated = Color(0xFF101012),
    surface = Color(0xFF131316),
    surfaceElevated = Color(0xFF1C1B19),
    glassBackground = Color(0xCC121214),
    glassBorder = Color(0x38E6D5B8),
    accent = Color(0xFFD8C3A5),
    accentBright = Color(0xFFEAD9BE),
    accentMuted = Color(0x26D8C3A5),
    onAccent = Color(0xFF0A0A0C),
    textPrimary = Color(0xFFF6F3EC),
    textSecondary = Color(0xFFA8A298),
    textTertiary = Color(0xFF706B63),
    divider = Color(0xFF23221F),
    pillBackground = Color(0xFF18181A),
    pillActiveBackground = Color(0xFF282520),
    shadowColor = Color(0xB3000000),
    error = Color(0xFFE07A68),
    success = Color(0xFFA3C49B),
)

val BoneColors = WavrColors(
    mode = WavrThemeMode.BONE,
    isDark = false,
    background = Color(0xFFF6F3EC),
    backgroundElevated = Color(0xFFFAF8F4),
    surface = Color(0xFFFAF8F4),
    surfaceElevated = Color(0xFFFFFFFF),
    glassBackground = Color(0xD9FAF8F4),
    glassBorder = Color(0x409B7E52),
    accent = Color(0xFF9B7E52),
    accentBright = Color(0xFFB89B6A),
    accentMuted = Color(0x1F9B7E52),
    onAccent = Color(0xFFFAF8F4),
    textPrimary = Color(0xFF141413),
    textSecondary = Color(0xFF5F5A52),
    textTertiary = Color(0xFF918B81),
    divider = Color(0xFFE5DFD2),
    pillBackground = Color(0xFFECE7DC),
    pillActiveBackground = Color(0xFFFFFFFF),
    shadowColor = Color(0x2E141413),
    error = Color(0xFFB84C3D),
    success = Color(0xFF4F7A4D),
)

val LocalWavrColors = staticCompositionLocalOf { ObsidianColors }

object WavrFonts {
    val serifItalic: FontFamily by lazy {
        runCatching {
            FontFamily(
                Font(resource = "fonts/Newsreader-Italic.ttf", weight = FontWeight.Normal, style = FontStyle.Italic),
                Font(resource = "fonts/Newsreader-Italic.ttf", weight = FontWeight.Medium, style = FontStyle.Italic),
                Font(resource = "fonts/Newsreader-Italic.ttf", weight = FontWeight.SemiBold, style = FontStyle.Italic),
            )
        }.getOrDefault(FontFamily.Serif)
    }

    val serifRegular: FontFamily by lazy {
        runCatching {
            FontFamily(
                Font(resource = "fonts/Newsreader-Regular.ttf", weight = FontWeight.Normal),
                Font(resource = "fonts/Newsreader-Regular.ttf", weight = FontWeight.Medium),
                Font(resource = "fonts/Newsreader-Regular.ttf", weight = FontWeight.SemiBold),
            )
        }.getOrDefault(FontFamily.Serif)
    }

    // The same weight ladder as the Android app's SFProDisplay: each style
    // draws a cut lighter than its nominal weight (regular at 400/500,
    // medium at 600, semibold at 700, bold at 800).
    val sans: FontFamily by lazy {
        runCatching {
            FontFamily(
                Font(resource = "fonts/sf_pro_display_regular.otf", weight = FontWeight.Normal),
                Font(resource = "fonts/sf_pro_display_regular.otf", weight = FontWeight.Medium),
                Font(resource = "fonts/sf_pro_display_medium.otf", weight = FontWeight.SemiBold),
                Font(resource = "fonts/sf_pro_display_semibold.otf", weight = FontWeight.Bold),
                Font(resource = "fonts/sf_pro_display_bold.otf", weight = FontWeight.ExtraBold),
            )
        }.getOrDefault(FontFamily.SansSerif)
    }
}

private fun wavrTypography(): Typography = Typography(
    displayLarge = TextStyle(fontFamily = WavrFonts.serifItalic, fontWeight = FontWeight.Normal, fontSize = 36.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.Bold, fontSize = 26.sp, letterSpacing = (-0.4).sp),
    headlineMedium = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    bodyLarge = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.Normal, fontSize = 14.sp),
    bodyMedium = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.Normal, fontSize = 13.sp),
    labelLarge = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.6.sp),
    labelSmall = TextStyle(fontFamily = WavrFonts.sans, fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 0.8.sp),
).withSansFamily()

/**
 * Every style not named in [wavrTypography] falls back to the platform default
 * (a serif on Linux), which is how the Now Playing title ended up in a
 * serif-ish face. The Android app applies SF Pro Display to the whole scale
 * (its `withFamily`); do the same here, keeping only the serif wordmark.
 */
private fun Typography.withSansFamily(): Typography {
    val f = WavrFonts.sans
    return Typography(
        displayLarge = displayLarge, // the Newsreader wordmark, on purpose
        displayMedium = displayMedium.copy(fontFamily = f),
        displaySmall = displaySmall.copy(fontFamily = f),
        headlineLarge = headlineLarge,
        headlineMedium = headlineMedium,
        headlineSmall = headlineSmall.copy(fontFamily = f),
        titleLarge = titleLarge,
        titleMedium = titleMedium,
        titleSmall = titleSmall.copy(fontFamily = f),
        bodyLarge = bodyLarge,
        bodyMedium = bodyMedium,
        bodySmall = bodySmall.copy(fontFamily = f),
        labelLarge = labelLarge,
        labelMedium = labelMedium,
        labelSmall = labelSmall,
    )
}

@Composable
fun WavrTheme(
    mode: WavrThemeMode = WavrThemeMode.OBSIDIAN,
    content: @Composable () -> Unit,
) {
    val colors = when (mode) {
        WavrThemeMode.OBSIDIAN -> ObsidianColors
        WavrThemeMode.BONE -> BoneColors
    }

    val materialScheme = if (colors.isDark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            secondary = colors.accentBright,
            onSecondary = colors.onAccent,
            tertiary = colors.accent,
            background = colors.background,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.surfaceElevated,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.divider,
            error = colors.error,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            secondary = colors.accentBright,
            onSecondary = colors.onAccent,
            tertiary = colors.accent,
            background = colors.background,
            onBackground = colors.textPrimary,
            surface = colors.surface,
            onSurface = colors.textPrimary,
            surfaceVariant = colors.surfaceElevated,
            onSurfaceVariant = colors.textSecondary,
            outline = colors.divider,
            error = colors.error,
        )
    }

    CompositionLocalProvider(LocalWavrColors provides colors) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = wavrTypography(),
            content = content,
        )
    }
}

object WavrThemeTokens {
    val colors: WavrColors
        @Composable
        get() = LocalWavrColors.current
}
