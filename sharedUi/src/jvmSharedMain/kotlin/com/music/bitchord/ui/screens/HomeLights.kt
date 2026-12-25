package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.ui.player.PlayerPlatform
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material3.MaterialTheme
import com.music.bitchord.ui.theme.rememberArtworkPalette
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlin.math.abs
import androidx.compose.ui.geometry.Size

object HomeAmbientPreference {
    val enabled = kotlinx.coroutines.flow.MutableStateFlow(true)
}

internal class HomeLights {
    var viewport by mutableStateOf(Rect.Zero)
    val covers = mutableStateMapOf<Any, Pair<String, Rect>>()

    // Choose the first visible band of artwork, ignoring slivers left by a scroll.
    // Quantize the horizontal centers so sub-pixel movement does not trigger decoding.
    fun row(): List<Pair<String, Float>> {
        val screen = viewport
        if (screen.isEmpty) return emptyList()
        val visible = covers.values.filter { (_, rect) ->
            rect.overlaps(screen) && rect.width > screen.width * .045f &&
                rect.height > screen.height * .032f
        }
        val anchor = visible.minByOrNull { (_, rect) ->
            abs(rect.top - (screen.top + screen.height * .085f))
        }?.second ?: return emptyList()
        return visible.filter { (_, rect) ->
            abs(rect.top - anchor.top) < screen.height * .06f
        }.sortedBy { it.second.center.x }.map { (url, rect) ->
            val center = ((rect.center.x - screen.left) / screen.width).coerceIn(0f, 1f)
            url to ((center * 32f + .5f).toInt() / 32f)
        }.distinctBy { it.second }.take(8)
    }
}

internal val LocalHomeLights = staticCompositionLocalOf<HomeLights?> { null }

@Composable
internal fun Modifier.homeCover(url: String?): Modifier {
    val lights = LocalHomeLights.current ?: return this
    if (url.isNullOrBlank()) return this
    val key = remember(url) { Any() }
    DisposableEffect(lights, key) {
        onDispose { lights.covers.remove(key) }
    }
    return onGloballyPositioned { pos ->
        lights.covers[key] = url to pos.boundsInRoot()
    }
}

@Composable
private fun HomeWash(lights: HomeLights, modifier: Modifier, fallback: String?) {
    var row by remember(lights) { mutableStateOf(emptyList<Pair<String, Float>>()) }
    LaunchedEffect(lights) {
        snapshotFlow { lights.row() }.collectLatest { next ->
            delay(if (next.isEmpty()) 180L else 65L)
            row = next
        }
    }
    val base = MaterialTheme.colorScheme.background
    val dark = base.luminance() < .5f
    val reduce by PlayerPlatform.host.settings.reduceAnimation.collectAsStateWithLifecycle()
    @Composable
    fun tint(url: String?): Color {
        val palette = rememberArtworkPalette(url?.takeUnless { it.startsWith("ambient:") })
        val color = when (url) {
            null -> base
            "ambient:violet" -> Color(0xFF7653DB)
            "ambient:rose" -> Color(0xFFDE456A)
            else -> lerp(palette.wash, palette.accent, .72f)
        }
        return lerp(base, color, if (dark) .54f else .34f)
    }
    val samples = row.ifEmpty { listOf((fallback ?: "") to .5f) }
    val palette = mutableMapOf<String, Color>()
    for ((url, _) in samples) {
        if (url !in palette) palette[url] = key(url) { tint(url.ifBlank { null }) }
    }
    val points = samples.map { (url, x) -> x to palette.getValue(url) }
    // Keep animation slots fixed even while the number of visible cards changes.
    val bands = ArrayList<Color>(13)
    for (i in 0..12) {
        val x = i / 12f
        val right = points.indexOfFirst { it.first >= x }
        val target = when {
            right < 0 -> points.last().second
            right == 0 -> points.first().second
            else -> {
                val a = points[right - 1]
                val b = points[right]
                val f = (x - a.first) / (b.first - a.first)
                lerp(a.second, b.second, f * f * (3f - 2f * f))
            }
        }
        bands.add(animateColorAsState(target, tween(if (reduce) 0 else 290),
            label = "Artwork band").value)
    }
    Box(modifier.onGloballyPositioned { lights.viewport = it.boundsInRoot() }.headerTint(bands, base))
}

private fun Modifier.headerTint(bands: List<Color>, base: Color) = drawWithCache {
    val h = size.height.coerceAtLeast(1f)
    val colors = Brush.horizontalGradient(bands)
    val fade = Brush.verticalGradient(
        0f to base.copy(alpha = 0f),
        .10f to base.copy(alpha = .09f),
        .20f to base.copy(alpha = .25f),
        .30f to base.copy(alpha = .43f),
        .40f to base.copy(alpha = .59f),
        .50f to base.copy(alpha = .74f),
        .55f to base.copy(alpha = .81f),
        .62f to base.copy(alpha = .90f),
        .69f to base.copy(alpha = .955f),
        .76f to base,
        endY = h,
    )
    val area = Size(size.width, h * .76f)
    onDrawBehind {
        drawRect(colors, size = area)
        drawRect(fade, size = area)
    }
}

@Composable
fun AmbientPage(fallback: String?, content: @Composable () -> Unit) {
    val enabled by HomeAmbientPreference.enabled.collectAsStateWithLifecycle()
    val lights = remember(enabled) { if (enabled) HomeLights() else null }
    CompositionLocalProvider(LocalHomeLights provides lights) {
        Box(Modifier.fillMaxSize()) {
            if (lights != null) HomeWash(lights, Modifier.matchParentSize(), fallback)
            content()
        }
    }
}

@Composable
fun Modifier.detailHeaderTint(base: Color, accent: Color): Modifier {
    val enabled by HomeAmbientPreference.enabled.collectAsStateWithLifecycle()
    return if (enabled) headerTint(listOf(lerp(base, accent, .32f), lerp(base, accent, .32f)), base) else this
}
