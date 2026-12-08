package com.music.azmusic

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.azmusic.data.settings.AppSettings

/**
 * The page comes into focus whenever [key] changes: it starts blurred and a touch larger and
 * settles sharp in about 300 ms. A tab swap used to be a hard cut and a pushed page a plain
 * fade; this gives both the same short, soft arrival without dissolving anything through to the
 * window, because nothing here is faded.
 *
 * The blur is a RenderEffect, so it needs Android 12, and it is tied to the liquid glass
 * switch and to "reduce dynamic blur": a phone that runs without them runs without this.
 */
@Composable
internal fun rememberPageTransitionBlur(key: Any): Modifier {
    val glass by AppSettings.liquidGlass.collectAsStateWithLifecycle()
    val reduceBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && glass && !reduceBlur
    val focus = remember { Animatable(0f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        // Opening the app is not a transition.
        if (first) {
            first = false
            return@LaunchedEffect
        }
        focus.snapTo(1f)
        focus.animateTo(0f, tween(300, easing = FastOutSlowInEasing))
    }
    if (!enabled) return Modifier
    return Modifier.graphicsLayer {
        val blur = focus.value
        if (blur > 0.001f) {
            val radius = blur * 18.dp.toPx()
            renderEffect = BlurEffect(radius, radius, TileMode.Decal)
            val scale = 1f + 0.012f * blur
            scaleX = scale
            scaleY = scale
        }
    }
}
