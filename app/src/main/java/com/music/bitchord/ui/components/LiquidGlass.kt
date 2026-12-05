/*
 * The glass rendering itself is Kyant0/backdrop (Apache-2.0), vendored at
 * [com.music.azmusic.ui.components.backdrop] — see that package for the
 * upstream attribution. This file is the integration glue, adapted from
 * EchoMusicApp/Echo-Music's GlassEffectConfig/Modifier.liquidGlass
 * (GPL-3.0), cut down from Echo's full per-component/vibrancy-slider config
 * to the single on/off switch Azmusic exposes in Settings. It is used by the
 * floating nav bar and, while enabled, the app-wide floating top controls.
 */
package com.music.azmusic.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.azmusic.data.settings.AppSettings
import com.music.azmusic.ui.components.backdrop.Backdrop
import com.music.azmusic.ui.components.backdrop.backdrops.LayerBackdrop
import com.music.azmusic.ui.components.backdrop.drawBackdrop
import com.music.azmusic.ui.components.backdrop.effects.blur
import com.music.azmusic.ui.components.backdrop.effects.colorControls
import com.music.azmusic.ui.components.backdrop.effects.lens
import com.music.azmusic.ui.components.backdrop.highlight.Highlight
import com.music.azmusic.ui.components.backdrop.highlight.HighlightElement
import com.music.azmusic.ui.components.backdrop.internal.ShapeProvider
import com.music.azmusic.ui.components.backdrop.shadow.Shadow
import androidx.compose.ui.unit.dp

/** Whether the liquid glass nav bar is turned on — see [AppSettings.liquidGlass]. */
val LocalLiquidGlassEnabled = staticCompositionLocalOf { false }

/** The backdrop content (app UI) that a liquid glass surface samples from. */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop> { error("No AppBackdrop provided") }

/**
 * Where a [liquidGlass] surface composed under it also records the glass it
 * draws — the sampled, blurred and tinted backdrop, without its rim or shadow —
 * so a lens above it can refract that surface rather than the page behind it.
 * The tab bar's travelling selection pill is the one reader; see
 * [com.music.azmusic.ui.components.floatingtabbar.GlassSelectionPill].
 */
/**
 * True selama bar melipat/membuka. Bentuk glass berubah di setiap frame, dan lensa
 * (shader AGSL) harus dibuat ulang di setiap perubahan ukuran, itu sumber patah-patah
 * terbesar. Selama gerakan, glass memakai blur saja; lensa kembali begitu bar diam.
 */
val LocalGlassMotion = compositionLocalOf { false }

internal val LocalGlassExport = compositionLocalOf<LayerBackdrop?> { null }

/**
 * The backdrop blur pipeline requires [android.graphics.RenderEffect] on a
 * [android.graphics.RenderNode], available from Android 12 (API 31).
 */
fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

/** Apple-matched defaults (Echo's GlassEffectConfig()), fixed rather than user sliders. */
private const val VIBRANCY = 1f
private const val BLUR_RADIUS_DP = 8f
private const val LENS_HEIGHT = 0.5f
private const val LENS_AMOUNT = 0.5f
private const val LENS_MAX_DP = 48f
private const val SURFACE_OPACITY = 0.28f

/**
 * Resolution fraction the glass surface records and processes its backdrop at.
 *
 * A third, which is what Echo's `glassResolutionScale` comes to at this blur
 * radius. It was briefly raised to a half while the sharp-text bug was being
 * chased — wrongly, as it turned out: the cause was a transparent backdrop, not
 * the resample (see MainActivity's `paintBackdrop`). A third is nine times fewer
 * pixels than full resolution through the colour matrix, the blur and the lens
 * shader, on as many as six surfaces at once in the middle of a fold, and the
 * blur is what hides the upscale.
 */
private const val GLASS_RESOLUTION_SCALE = 0.3f

/**
 * The blur and resolution under [AppSettings.glassPerformance]. With no lens to
 * bend what is behind it, the frost alone has to break up a page's text, so it
 * is twice the radius — and that wider blur hides a smaller recording, which
 * takes the surface from about 11% of its pixels to about 6%.
 */
private const val FROST_BLUR_RADIUS_DP = 16f
private const val FROST_RESOLUTION_SCALE = 0.25f

/**
 * The hairline along a bar's edge, and what stands in for the glass rim
 * wherever the glass itself is not drawn.
 *
 * A surface filled with the theme's own `surface` colour has no edge of its own
 * against a dark page — it is the same near-black the page is. The glass gets
 * its edge from [Highlight], and this is that edge for everything that does not.
 */
internal val GLASS_EDGE_WIDTH = 0.5.dp
internal val GLASS_EDGE_COLOR = Color.White.copy(alpha = 0.10f)

/**
 * Icon and label colour for content sitting on a glass surface.
 *
 * Glass shows whatever is behind it rather than the theme's surface colour, so
 * the usual onSurface greys have nothing dependable to sit against. Pure black
 * or white off the theme's luminance is the only tint that holds against
 * arbitrary artwork, and it is what Echo's own glass nav bar uses.
 */
@Composable
fun glassContentColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color.Black else Color.White

/**
 * Selected-tab indicator colour for a glass surface: white in both themes.
 *
 * In light theme that is the inverse of [glassContentColor], a bright lift
 * behind a dark glyph. In dark theme it is a faint white lift over the bar's
 * dark glass rather than a black scrim pressed into it — the selected tab is
 * raised out of the bar, as on iOS, not sunk.
 */
@Composable
fun glassIndicatorColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color.White.copy(alpha = 0.5f)
    } else {
        Color.White.copy(alpha = DARK_INDICATOR_OPACITY)
    }

/** The selected tab's pill in dark theme, a step whiter than the bar. */
private const val DARK_INDICATOR_OPACITY = 0.14f

/**
 * A lightweight visual match for liquid glass over a stable background.
 *
 * This keeps the same translucent tint, directional highlight and hairline as
 * [liquidGlass], but intentionally performs no backdrop capture, blur, lens
 * refraction or shadow rendering. When Liquid Glass is disabled or unsupported,
 * [fallbackColor] preserves the control's existing filled appearance.
 */
@Composable
fun Modifier.lightweightLiquidGlass(
    shape: CornerBasedShape,
    fallbackColor: Color,
): Modifier {
    val useGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val glassTint = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color(0xFFFAFAFA)
    } else {
        Color(0xFF121212)
    }
    val shapeProvider = ShapeProvider { shape }

    return clip(shape)
        .background(
            color = if (useGlass) glassTint.copy(alpha = SURFACE_OPACITY) else fallbackColor,
            shape = shape,
        )
        .then(
            if (useGlass) {
                HighlightElement(
                    shapeProvider = shapeProvider,
                    highlight = { Highlight.Default },
                )
            } else {
                Modifier
            },
        )
        .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
}

/**
 * Just the rim of liquid glass — the directional [Highlight] that catches the
 * light along a glass edge — for a control that keeps its own fill.
 *
 * Over a flat, stable page the blur and lens of [liquidGlass] would sample a
 * single colour and change nothing a reader could see; the rim is the part
 * that reads as glass. No backdrop capture, so it costs a stroke. Nothing at
 * all while Liquid Glass is off or unsupported.
 */
@Composable
fun Modifier.liquidGlassRim(shape: CornerBasedShape): Modifier {
    if (!LocalLiquidGlassEnabled.current || !isGlassSupported()) return this
    val shapeProvider = remember(shape) { ShapeProvider { shape } }
    return then(
        HighlightElement(
            shapeProvider = shapeProvider,
            highlight = { Highlight.Default },
        ),
    )
}

/**
 * Renders this composable as a liquid glass surface sampling [LocalAppBackdrop]:
 * vibrancy, blur and lens refraction, then a theme-adaptive surface tint (light
 * glass on light theme, dark on dark). Returns the receiver unchanged on devices
 * without RenderEffect support — callers should still gate on [isGlassSupported]
 * to fall back to the regular Haze treatment there.
 *
 * Under "reduce dynamic blur" the surface is filled solid instead, which is what
 * that setting promises everywhere else in the app. It is checked here rather
 * than at each call site so there is one answer to it: [MainActivity] also stops
 * recording the backdrop layer when it is on, and a surface that still tried to
 * sample would be sampling a layer nothing is drawing into.
 *
 * Under [AppSettings.glassPerformance] the lens goes and the blur frosts instead,
 * for phones that can't spare the refraction shader. The vibrancy, tint, rim and
 * shadow are the same either way.
 *
 * [shape] is restricted to [CornerBasedShape] because the backdrop's lens effect
 * throws for any other shape type.
 */
@Composable
fun Modifier.liquidGlass(
    shape: CornerBasedShape,
    /** Drawn over the glass in place of the theme's default tint, when set. */
    surfaceTint: Color? = null,
): Modifier {
    if (!isGlassSupported()) return this
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    if (reduceDynamicBlur) {
        return background(MaterialTheme.colorScheme.surface, shape)
            .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
    }
    val glassPerformance by AppSettings.glassPerformance.collectAsStateWithLifecycle()
    val glassMoving = LocalGlassMotion.current
    val backdrop = LocalAppBackdrop.current
    val exportedBackdrop = LocalGlassExport.current
    val density = LocalDensity.current
    val resolutionScale = if (glassPerformance) FROST_RESOLUTION_SCALE else GLASS_RESOLUTION_SCALE
    val blurRadiusDp = if (glassPerformance) FROST_BLUR_RADIUS_DP else BLUR_RADIUS_DP
    val blurPx = with(density) { blurRadiusDp.dp.toPx() } * resolutionScale
    val lensHeightPx = with(density) { (LENS_HEIGHT * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val lensAmountPx = with(density) { (LENS_AMOUNT * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val themeTint = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color(0xFFFAFAFA)
    } else {
        Color(0xFF121212)
    }
    val surfaceTintColor = surfaceTint ?: themeTint.copy(alpha = SURFACE_OPACITY)

    // azmusic-glass-v2
    // --- tetesan air saat ditahan: tekanan masuk + riak, tanpa menelan sentuhan ---
    val pressed = remember { androidx.compose.runtime.mutableStateOf(false) }
    val touch = remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    val pressTick = remember { androidx.compose.runtime.mutableStateOf(0) }
    val press = remember { androidx.compose.animation.core.Animatable(0f) }
    val ripple = remember { androidx.compose.animation.core.Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(pressed.value) {
        if (pressed.value) {
            press.animateTo(
                1f,
                androidx.compose.animation.core.spring(dampingRatio = 0.38f, stiffness = 300f),
            )
        } else {
            press.animateTo(
                0f,
                androidx.compose.animation.core.spring(dampingRatio = 0.3f, stiffness = 200f),
            )
        }
    }
    androidx.compose.runtime.LaunchedEffect(pressTick.value) {
        if (pressTick.value > 0) {
            ripple.snapTo(0f)
            ripple.animateTo(
                1f,
                androidx.compose.animation.core.tween(
                    durationMillis = 720,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
            )
        }
    }
    val rainbow = remember {
        listOf(
            Color(0xFFFF6B8A), Color(0xFFFFB86B), Color(0xFFFFF27A), Color(0xFF7DFFB0),
            Color(0xFF6BE3FF), Color(0xFF8C8CFF), Color(0xFFD08CFF), Color(0xFFFF6B8A),
        )
    }
    val rimStroke = with(density) { 2.5.dp.toPx() }
    val glowStroke = with(density) { 7.dp.toPx() }

    return this
        .androidxPointerWatch(pressed, touch, pressTick)
        .drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            colorControls(saturation = 1f + 0.5f * VIBRANCY)
            blur(blurPx)
            if (!glassPerformance && !glassMoving && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                lens(
                    refractionHeight = lensHeightPx,
                    refractionAmount = lensAmountPx,
                    depthEffect = true,
                    chromaticAberration = true,
                )
            }
        },
        highlight = { Highlight.Default },
        shadow = { Shadow.Default },
        layerBlock = {
            // azmusic-jelly: kaca menyusut, condong ke jari, lalu bergoyang seperti agar-agar saat dilepas
            val k = press.value
            scaleX = 1f - 0.045f * k
            scaleY = 1f - 0.07f * k
            val t = touch.value
            if (t != androidx.compose.ui.geometry.Offset.Unspecified) {
                translationX = (t.x - size.width / 2f) * 0.05f * k
                translationY = (t.y - size.height / 2f) * 0.05f * k
            }
        },
        onDrawSurface = {
            drawRect(color = surfaceTintColor, size = size)
            val k = press.value
            if (k > 0.001f) {
                val c = if ((touch.value != androidx.compose.ui.geometry.Offset.Unspecified)) touch.value else center
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.radialGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.26f * k), Color.Transparent),
                        center = c,
                        radius = maxOf(size.width, size.height) * 0.55f,
                    ),
                    size = size,
                )
            }
        },
        onDrawFront = {
            val k = press.value
            val r = ripple.value
            if (r < 0.999f && pressTick.value > 0) {
                val c = if ((touch.value != androidx.compose.ui.geometry.Offset.Unspecified)) touch.value else center
                val fade = (1f - r) * (1f - r)
                val maxR = maxOf(size.width, size.height) * 0.6f
                drawCircle(
                    color = Color.White,
                    radius = maxR * r,
                    center = c,
                    alpha = 0.30f * fade,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(rimStroke),
                    blendMode = androidx.compose.ui.graphics.BlendMode.Screen,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.22f * fade),
                    radius = maxR * r * 0.82f,
                    center = c,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(rimStroke * 0.6f),
                )
            }
        },
        exportedBackdrop = exportedBackdrop,
        backdropScale = resolutionScale,
    )
}

/** Mengamati tekan/tahan tanpa mengonsumsi sentuhan, supaya klik dan scroll tetap jalan. */
private fun Modifier.androidxPointerWatch(
    pressed: androidx.compose.runtime.MutableState<Boolean>,
    touch: androidx.compose.runtime.MutableState<androidx.compose.ui.geometry.Offset>,
    tick: androidx.compose.runtime.MutableState<Int>,
): Modifier = this.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            val c = e.changes.firstOrNull()
            val down = e.changes.any { it.pressed }
            if (down && !pressed.value) tick.value = tick.value + 1
            if (c != null && down) touch.value = c.position
            if (pressed.value != down) pressed.value = down
        }
    }
}

/**
 * Home's tiles, chips and cards: the lightweight glass, plus a soft sheen from
 * the top edge so they read as lit glass rather than a tinted box. Off or
 * unsupported, it is the plain filled surface Home always had.
 */
val HomeGlassSurface: @Composable (Modifier, CornerBasedShape) -> Modifier = { modifier, shape ->
    val glass = LocalLiquidGlassEnabled.current && isGlassSupported()
    modifier
        .lightweightLiquidGlass(shape, MaterialTheme.colorScheme.surfaceVariant)
        .then(
            if (glass) {
                Modifier.background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
                    ),
                    shape,
                )
            } else {
                Modifier
            },
        )
}

/**
 * The search field's fill: the lightweight glass with a soft sheen from the top edge. Off or
 * unsupported, it is the plain filled pill the field always had.
 */
val SearchGlassSurface: @Composable (Modifier, CornerBasedShape) -> Modifier = { modifier, shape ->
    val glass = LocalLiquidGlassEnabled.current && isGlassSupported()
    modifier
        .lightweightLiquidGlass(shape, MaterialTheme.colorScheme.surfaceVariant)
        .then(
            if (glass) {
                Modifier.background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
                    ),
                    shape,
                )
            } else {
                Modifier
            },
        )
}
