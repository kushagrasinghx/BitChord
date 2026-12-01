package com.music.bitchord.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/**
 * Blurs [state]'s sources behind this element with [style], at Haze's cheapest
 * sampling.
 *
 * Haze 1 sampled at full resolution unless told otherwise, so this pinned a
 * third. Haze 2 samples at a linear scale of sqrt(0.25 + 0.75 × quality):
 * about 0.79 for its Default (Balanced) and 0.5 for [HazePerformanceMode.Performance],
 * the lowest it goes. A wide blur hides the upscale either way, so every surface
 * takes Performance.
 */
fun Modifier.optimizedHazeEffect(
    state: HazeState,
    style: HazeBlurStyle = HazeBlurStyle,
    selection: HazeSourceSelection = HazeSourceSelection.Behind,
): Modifier = hazeBlur(
    input = HazeInput.Sources(state, selection = selection),
    style = style,
    performanceMode = HazePerformanceMode.Performance,
)

/**
 * The frost of the iOS menu panel: what is behind blurred well past legibility,
 * under [fill] at the alpha the panel's slab takes — so a page or the player
 * shows through as colour, not as a page seen through tinted glass. One style
 * for the menu and the player's drawers and popups alike, so they read as
 * the same material.
 *
 * [fill] alone stands in where the blur can't be drawn.
 */
fun menuFrost(fill: Color, alpha: Float = MENU_FROST_ALPHA): HazeBlurStyle =
    // Remembered per (fill, alpha): Haze 2 compares styles you build by identity.
    menuFrostCache.getOrPut(fill to alpha) {
        HazeBlurStyle {
            backgroundColor(fill)
            colorEffects(listOf(HazeColorEffect.tint(fill.copy(alpha = alpha))))
            blurRadius(24.dp)
            noiseFactor(0f)
            fallbackColorEffect(HazeColorEffect.tint(fill))
        }
    }

// Callers pass MenuFrostDark or a theme fill at fixed alphas, so a few entries at most; main thread only.
private val menuFrostCache = HashMap<Pair<Color, Float>, HazeBlurStyle>()

/**
 * [menuFrost] blurred live off [state] rather than off a still — for a panel
 * over something that keeps moving under it, the player's full-screen Spotify
 * Canvas. It is re-blurred on every frame of the video. Haze 1 sampled it at a
 * tenth; Haze 2 can't go below half, which is what it gets.
 *
 * Blurs every one of [state]'s sources, whatever their z-index. Haze otherwise
 * keeps an effect nested in any source to the areas below that source's
 * z-index, and z-indexes compound down the tree — so the whole player sitting
 * in the app's own source (the held-song menu's) put each of the player's
 * sources level with every panel over it, and kept all of them out. A panel
 * left with no area draws nothing at all, not even its slab: the drawers over
 * a Canvas went see-through. No z-index on the outer source can fix it, since
 * the player's sources inherit whatever it is.
 *
 * Safe only because no caller sits inside one of [state]'s own sources, which
 * Haze refuses to draw: every caller is a drawer or popup laid beside the
 * player rather than in it, or a bar over the player's lists on a state whose
 * sources are the backdrops beside those lists.
 */
fun Modifier.liveMenuFrost(
    state: HazeState,
    fill: Color,
    alpha: Float = MENU_FROST_ALPHA,
): Modifier = optimizedHazeEffect(
    state = state,
    style = menuFrost(fill, alpha),
    selection = HazeSourceSelection.All,
)

/** How much of the slab covers the frost on the player's drawers and popups. */
const val MENU_FROST_ALPHA = 0.80f

/** The menu panel's charcoal, and the player's — which is dark whatever the theme. */
val MenuFrostDark = Color(0xFF1C1C1E)
