package com.music.bitchord.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.ui.graphics.ColorUtils
import com.music.bitchord.ui.graphics.FADE_CURVE_STOPS
import com.music.bitchord.ui.graphics.smootherStep
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Apple Music web player's backdrop: large colour fields taken from the
 * cover, slowly sliding and turning over one another so the whole screen is
 * always very gently moving.
 *
 * Unlike [FullArtworkBlurBackdrop] — one still, pre-blurred cover under a heavy
 * black shade — nothing here is blurred and the shade is light: each blob is a
 * radial gradient that already fades to nothing smoothly, so a frame costs six
 * gradient fills, and the motion is read in the draw lambda so it recomposes
 * nothing.
 *
 * The loop is seamless: every blob's speed is a whole number of turns per cycle.
 * "Reduce animation" holds the blobs still.
 */
@Composable
fun FlowingArtworkBackdrop(
    imageUrl: String?,
    modifier: Modifier = Modifier,
) {
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val palette = rememberArtworkColors(imageUrl, null)

    val slots = remember(palette) { palette.flowingSlots() }
    val colorSpec: AnimationSpec<Color> = if (reduceAnimation) snap() else tween(FLOW_COLOR_FADE_MS)
    val c0 by animateColorAsState(slots[0], colorSpec, label = "flowColor0")
    val c1 by animateColorAsState(slots[1], colorSpec, label = "flowColor1")
    val c2 by animateColorAsState(slots[2], colorSpec, label = "flowColor2")
    val c3 by animateColorAsState(slots[3], colorSpec, label = "flowColor3")
    val c4 by animateColorAsState(slots[4], colorSpec, label = "flowColor4")
    val c5 by animateColorAsState(slots[5], colorSpec, label = "flowColor5")
    val base by animateColorAsState(slots[6], colorSpec, label = "flowBase")

    val transition = rememberInfiniteTransition(label = "flowingBackdrop")
    val turn by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(FLOW_CYCLE_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "flowTurn",
    )

    Canvas(modifier.fillMaxSize().clipToBounds()) {
        drawRect(base)
        val phase = if (reduceAnimation) 0f else turn
        val colors = arrayOf(c0, c1, c2, c3, c4, c5)
        val width = size.width
        val height = size.height
        val reach = size.maxDimension
        FLOW_BLOBS.forEachIndexed { index, blob ->
            val angle = phase * blob.turns + blob.offset
            val center = Offset(
                x = (blob.x + blob.travel * cos(angle)) * width,
                y = (blob.y + blob.travel * sin(angle)) * height,
            )
            val radius = reach * blob.reach
            val color = colors[index]
            // Along smootherstep, not a straight falloff: a straight one stops
            // dead at the rim and shows as a ring where each blob ends.
            val brush = Brush.radialGradient(
                colorStops = Array(FADE_CURVE_STOPS + 1) { i ->
                    val t = i / FADE_CURVE_STOPS.toFloat()
                    t to color.copy(alpha = FLOW_BLOB_ALPHA * (1f - smootherStep(t)))
                },
                center = center,
                radius = radius,
            )
            rotate(degrees = (phase * blob.turns * 57.29578f) * 0.5f + blob.tilt, pivot = center) {
                scale(scaleX = blob.stretch, scaleY = 1f, pivot = center) {
                    drawCircle(brush = brush, radius = radius, center = center)
                }
            }
        }
        // Light shade only: enough for the white text on a bright cover, and
        // deeper at the foot where the transport sits.
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.04f),
                1f to Color.Black.copy(alpha = 0.26f),
            ),
        )
    }
}

private class FlowBlob(
    val x: Float,
    val y: Float,
    val travel: Float,
    /** Whole turns per cycle; the sign is the direction. */
    val turns: Int,
    val offset: Float,
    /** Radius as a share of the longer side. */
    val reach: Float,
    val stretch: Float,
    val tilt: Float,
)

private val FLOW_BLOBS = listOf(
    FlowBlob(0.18f, 0.22f, 0.26f, 2, 0.0f, 0.62f, 1.35f, 20f),
    FlowBlob(0.82f, 0.20f, 0.24f, -2, 1.7f, 0.58f, 1.25f, -30f),
    FlowBlob(0.78f, 0.80f, 0.28f, 3, 3.1f, 0.64f, 1.40f, 40f),
    FlowBlob(0.22f, 0.78f, 0.25f, -3, 4.4f, 0.60f, 1.30f, -15f),
    FlowBlob(0.50f, 0.48f, 0.30f, 1, 2.2f, 0.50f, 1.50f, 70f),
    FlowBlob(0.50f, 0.10f, 0.22f, -1, 5.3f, 0.46f, 1.60f, 0f),
)

/** A full pass of the slowest blob; the fastest does three. */
private const val FLOW_CYCLE_MS = 60_000

/** A palette change crossfades over this long, as a track skip does elsewhere. */
private const val FLOW_COLOR_FADE_MS = 1_400

/** A blob's opacity at its centre. */
private const val FLOW_BLOB_ALPHA = 0.92f

/**
 * Six blob colours and a base from the cover's four: the four themselves,
 * pushed to a rich saturation, a lighter and a darker echo for depth, and
 * under it all the darkest of them for the gaps between blobs.
 */
private fun MeshPalette.flowingSlots(): List<Color> {
    val four = (colors + colors.ifEmpty { listOf(Color(0xFF3A1C71)) })
        .let { given -> List(4) { given[it % given.size] } }
        .map { it.vivid() }
    return listOf(
        four[0], four[1], four[2], four[3],
        four[0].withLightness(0.62f),
        four[2].withLightness(0.22f),
        four.minByOrNull { it.lightness() }!!.withLightness(0.12f),
    )
}

private fun Color.hslValues(): FloatArray =
    FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }

private fun Color.lightness(): Float = hslValues()[2]

private fun Color.withLightness(lightness: Float): Color {
    val hsl = hslValues()
    hsl[2] = lightness
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Rich, not muddy and not neon: saturation up, lightness held to a mid band. */
private fun Color.vivid(): Color {
    val hsl = hslValues()
    hsl[1] = (hsl[1] * 1.45f).coerceIn(0.45f, 1f)
    hsl[2] = hsl[2].coerceIn(0.30f, 0.56f)
    return Color(ColorUtils.HSLToColor(hsl))
}
