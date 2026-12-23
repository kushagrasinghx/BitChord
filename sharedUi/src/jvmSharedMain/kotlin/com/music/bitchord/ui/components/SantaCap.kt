package com.music.bitchord.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.time.LocalDate
import java.time.Month
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Whether the Santa cap is worn: 1 December to 6 January. */
fun isHolidaySeason(today: LocalDate = LocalDate.now()): Boolean =
    today.month == Month.DECEMBER || (today.month == Month.JANUARY && today.dayOfMonth <= 6)

/**
 * The cap's drawing space. Everything in [drawCap] is in these units, the
 * pompom and the shadow it casts included, so the bitmap holds all of it.
 */
const val CAP_UNITS_W = 108f
const val CAP_UNITS_H = 108f

/** The middle of the fur brim's lower edge, as fractions of the cap's box: the point it rests on. */
const val CAP_BRIM_X = 50f / CAP_UNITS_W
const val CAP_BRIM_Y = 95.5f / CAP_UNITS_H

/** The brim's width as a fraction of the cap's box, for sizing it to what it sits on. */
const val CAP_BRIM_WIDTH = 84f / CAP_UNITS_W

/**
 * A Santa cap: velvet cloth that flops over to a pompom, on a fur brim.
 *
 * Drawn once into a bitmap the size of the layout and then only blitted, so
 * the couple of hundred gradient tufts that make the fur cost nothing while the
 * page scrolls or the cap is wobbled through its layer. Rebuilt only when the
 * size changes. Give it the aspect [CAP_UNITS_W] : [CAP_UNITS_H].
 */
@Composable
fun SantaCap(modifier: Modifier = Modifier) {
    Spacer(
        modifier.drawWithCache {
            val image = rasterize(size) { scale(size.width / CAP_UNITS_W, size.height / CAP_UNITS_H, Offset.Zero) { drawCap() } }
            onDrawBehind { image?.let { drawImage(it) } }
        },
    )
}

/** [block] painted once into a bitmap of [size], or null for an empty size. */
private fun CacheDrawScope.rasterize(size: Size, block: DrawScope.() -> Unit): ImageBitmap? {
    val w = ceil(size.width).toInt()
    val h = ceil(size.height).toInt()
    if (w <= 0 || h <= 0) return null
    val image = ImageBitmap(w, h)
    CanvasDrawScope().draw(this, layoutDirection, Canvas(image), Size(w.toFloat(), h.toFloat()), block)
    return image
}

private fun radial(cx: Float, cy: Float, r: Float, vararg stops: Pair<Float, Color>): Brush =
    Brush.radialGradient(*stops, center = Offset(cx, cy), radius = r)

private fun linear(x0: Float, y0: Float, x1: Float, y1: Float, vararg stops: Pair<Float, Color>): Brush =
    Brush.linearGradient(*stops, start = Offset(x0, y0), end = Offset(x1, y1))

private fun quad(t: Float, a: Float, b: Float, c: Float): Float {
    val u = 1 - t
    return u * u * a + 2 * u * t * b + t * t * c
}

/** The brim's top and bottom edges, as quadratic curves: start, control, end. */
private const val BRIM_L = 8f
private const val BRIM_R = 92f
// The brim sags in the middle, as a band round a head does seen from a little
// above, and as the wordmark's top stroke it rests on does.
private const val BRIM_TOP_Y = 70f
private const val BRIM_TOP_CTRL = 84f
private const val BRIM_BOT_Y = 88f
private const val BRIM_BOT_CTRL = 103f
private const val POM_X = 93f
private const val POM_Y = 44f
private const val POM_R = 8.6f

private val FurLit = Color(0xFFFFFFFF)
private val FurMid = Color(0xFFEEEBE6)
private val FurShade = Color(0xFFC9C3BA)

private fun DrawScope.drawCap() {
    val all = Size(CAP_UNITS_W + 4, CAP_UNITS_H + 4)

    // Its shadow on whatever it sits on.
    scale(1f, 0.22f, pivot = Offset(50f, 97f)) {
        drawCircle(
            radial(50f, 97f, 46f, 0f to Color.Black.copy(alpha = 0.28f), 1f to Color.Transparent),
            radius = 46f,
            center = Offset(50f, 97f),
        )
    }

    // The cloth, lit from the upper left.
    val body = Path().apply {
        moveTo(10f, 80f)
        cubicTo(12f, 52f, 28f, 22f, 56f, 11f)
        cubicTo(72f, 5f, 89f, 13f, 95f, 38f)
        cubicTo(93f, 40.5f, 90.5f, 41.5f, 88.5f, 41f)
        cubicTo(85f, 30f, 78f, 25f, 71f, 27f)
        cubicTo(79f, 44f, 85f, 62f, 90f, 80f)
        close()
    }
    drawPath(
        body,
        radial(
            34f, 32f, 78f,
            0f to Color(0xFFF2493F), 0.42f to Color(0xFFC9161E), 0.8f to Color(0xFF8E0F14), 1f to Color(0xFF5E080B),
        ),
    )
    clipPath(body) {
        // The flop's underside and the right flank in shade.
        drawRect(linear(96f, 30f, 58f, 46f, 0f to Color(0x8C280000), 1f to Color.Transparent), size = all)
        // The crease where the tip folds over.
        drawPath(
            Path().apply {
                moveTo(71.5f, 28f)
                cubicTo(76f, 36f, 79f, 42f, 80f, 48f)
            },
            Color(0x73320000),
            style = Stroke(width = 2.4f, cap = StrokeCap.Round),
        )
        // Velvet's sheen: broad and soft, never a hard highlight.
        drawRect(radial(30f, 44f, 26f, 0f to Color(0x52FF7869), 1f to Color.Transparent), size = all)
        drawRect(radial(50f, 18f, 14f, 0f to Color(0x38FF9687), 1f to Color.Transparent), size = all)
        // The brim's shadow on the cloth.
        drawRect(linear(0f, 58f, 0f, 74f, 0f to Color.Transparent, 1f to Color(0x801E0000)), size = all)
    }

    // The fur brim: a base band, dents of shade, then soft tufts over it.
    val brim = Path().apply {
        // Quadratic edges written as cubics: control = end + 2/3 (ctrl - end).
        moveTo(BRIM_L, BRIM_TOP_Y)
        cubicTo(36f, 79.33f, 64f, 79.33f, BRIM_R, BRIM_TOP_Y)
        cubicTo(98.5f, 71.5f, 98.5f, 87f, BRIM_R, BRIM_BOT_Y)
        cubicTo(64f, 98f, 36f, 98f, BRIM_L, BRIM_BOT_Y)
        cubicTo(1.5f, 87f, 1.5f, 71.5f, BRIM_L, BRIM_TOP_Y)
        close()
    }
    drawPath(brim, linear(0f, 68f, 0f, 98f, 0f to FurLit, 0.55f to FurMid, 1f to FurShade))
    val r = Random(7)
    fun next() = r.nextFloat()
    fun brimX(t: Float) = quad(t, BRIM_L, 50f, BRIM_R)
    fun brimTop(t: Float) = quad(t, BRIM_TOP_Y, BRIM_TOP_CTRL, BRIM_TOP_Y)
    fun brimBottom(t: Float) = quad(t, BRIM_BOT_Y, BRIM_BOT_CTRL, BRIM_BOT_Y)
    clipPath(brim) {
        repeat(40) {
            val t = next()
            val y = brimTop(t) + (brimBottom(t) - brimTop(t)) * (0.25f + next() * 0.7f)
            dent(brimX(t), y, 1.6f + next() * 2.2f)
        }
    }
    for (i in 0..34) {
        val t = i / 34f
        tuft(brimX(t) + (next() - 0.5f) * 1.6f, brimTop(t) + (next() - 0.45f) * 2.2f, 2.2f + next() * 1.8f)
    }
    for (i in 0..30) {
        val t = i / 30f
        tuft(brimX(t) + (next() - 0.5f) * 1.6f, brimBottom(t) - 1.2f - next() * 1.4f, 2f + next() * 1.6f)
    }
    repeat(70) {
        val t = next()
        val y = brimTop(t) + (brimBottom(t) - brimTop(t)) * (0.15f + next() * 0.65f)
        tuft(brimX(t), y, 1.8f + next() * 2f)
    }
    clipPath(brim) {
        drawRect(
            linear(0f, 0f, 100f, 0f, 0f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color(0x2E3C3228)),
            size = all,
        )
    }

    // The pompom, with its own shadow on the cloth.
    drawCircle(radial(96f, 49f, 10f, 0f to Color(0x40000000), 1f to Color.Transparent), radius = 10f, center = Offset(95f, 48f))
    drawCircle(
        radial(90.5f, 41.5f, 10.5f, 0f to FurLit, 0.55f to FurMid, 1f to Color(0xFFBDB6AC)),
        radius = POM_R,
        center = Offset(POM_X, POM_Y),
    )
    val p = Random(11)
    for (i in 0 until 24) {
        val a = i / 24f * 2 * PI.toFloat() + p.nextFloat() * 0.3f
        val d = 7.4f + p.nextFloat() * 1.4f
        tuft(POM_X + cos(a) * d, POM_Y + sin(a) * d, 1.8f + p.nextFloat() * 1.3f)
    }
    repeat(14) {
        val a = p.nextFloat() * 2 * PI.toFloat()
        val d = p.nextFloat() * 5.5f
        tuft(POM_X + cos(a) * d - 1, POM_Y + sin(a) * d - 1, 1.8f + p.nextFloat() * 1.6f)
    }
}

/** A tuft of fur: a soft bright puff, lit from the upper left. */
private fun DrawScope.tuft(x: Float, y: Float, r: Float) {
    drawCircle(
        radial(
            x - r * 0.2f, y - r * 0.25f, r,
            0f to Color.White.copy(alpha = 0.95f),
            0.5f to Color(0xFFF6F3EE).copy(alpha = 0.7f),
            1f to Color(0xFFE1DBD2).copy(alpha = 0f),
        ),
        radius = r,
        center = Offset(x, y),
    )
}

/** A hollow between tufts. */
private fun DrawScope.dent(x: Float, y: Float, r: Float) {
    drawCircle(
        radial(x, y, r, 0f to Color(0x61968C80), 1f to Color(0x00968C80)),
        radius = r,
        center = Offset(x, y),
    )
}

/* ------------------------------------------------------------------------ */

/** How long one flurry lasts, its last [SNOW_FADE] seconds fading out. */
private const val SNOW_SECONDS = 9f
private const val SNOW_FADE = 1.4f
private const val FLAKES = 72
/** The sprites' side, in px: big enough for the largest flake on a dense screen. */
private const val SPRITE_PX = 64

/**
 * A flurry of snow over [modifier]'s bounds, started each time [burst] changes
 * to a new non-zero value; zero is no snow.
 *
 * Built to sit over a page while a song is starting: nothing here recomposes
 * per frame. The clock is a float state read only in the draw phase, so a frame
 * is one redraw of this layer — FLAKES bitmap blits from two sprites painted
 * once, no allocation. When the flurry ends the layer leaves composition, and
 * touches pass straight through it while it runs.
 */
@Composable
fun Snowfall(burst: Int, modifier: Modifier = Modifier) {
    // Seconds into the flurry, or -1 when there is none.
    val clock = remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(burst) {
        if (burst == 0) return@LaunchedEffect
        val start = withFrameNanos { it }
        do {
            val t = (withFrameNanos { it } - start) / 1_000_000_000f
            clock.floatValue = t
        } while (t < SNOW_SECONDS)
        clock.floatValue = -1f
    }
    val snowing by remember { derivedStateOf { clock.floatValue >= 0f } }
    if (!snowing) return
    val flakes = remember(burst) { Flakes(Random(burst)) }
    Spacer(
        modifier
            .fillMaxSize()
            .drawWithCache { snow(flakes) { clock.floatValue } },
    )
}

/** Each flake's fixed character, as parallel arrays so a frame touches no objects. */
private class Flakes(r: Random) {
    val x = FloatArray(FLAKES)
    val delay = FloatArray(FLAKES)
    val size = FloatArray(FLAKES)
    val speed = FloatArray(FLAKES)
    val sway = FloatArray(FLAKES)
    val swayRate = FloatArray(FLAKES)
    val phase = FloatArray(FLAKES)
    val spin = FloatArray(FLAKES)
    val alpha = FloatArray(FLAKES)
    val crystal = BooleanArray(FLAKES)

    init {
        for (i in 0 until FLAKES) {
            // Mostly far, small and slow; a few near, big and quick.
            val depth = r.nextFloat().pow(1.4f)
            x[i] = r.nextFloat()
            delay[i] = r.nextFloat() * 2.6f
            crystal[i] = depth > 0.4f && r.nextFloat() < 0.75f
            size[i] = if (crystal[i]) 7f + depth * 11f else 3f + depth * 6f // dp
            speed[i] = 70f + depth * 150f + r.nextFloat() * 30f // dp / s
            sway[i] = 6f + r.nextFloat() * 18f // dp
            swayRate[i] = (0.25f + r.nextFloat() * 0.45f) * 2 * PI.toFloat()
            phase[i] = r.nextFloat() * 2 * PI.toFloat()
            spin[i] = (r.nextFloat() - 0.5f) * 90f // degrees / s
            alpha[i] = 0.55f + depth * 0.45f
        }
    }
}

private fun CacheDrawScope.snow(flakes: Flakes, time: () -> Float): DrawResult {
    val spriteSize = Size(SPRITE_PX.toFloat(), SPRITE_PX.toFloat())
    val soft = rasterize(spriteSize) { softFlake() }!!
    val star = rasterize(spriteSize) { crystalFlake() }!!
    val src = IntSize(SPRITE_PX, SPRITE_PX)
    val dp = density
    return onDrawBehind {
        val t = time()
        if (t < 0f) return@onDrawBehind
        val fade = ((SNOW_SECONDS - t) / SNOW_FADE).coerceIn(0f, 1f)
        val height = size.height
        for (i in 0 until FLAKES) {
            val local = t - flakes.delay[i]
            if (local < 0f) continue
            val side = flakes.size[i] * dp
            val cy = -side + local * flakes.speed[i] * dp
            if (cy - side > height) continue
            val cx = flakes.x[i] * size.width + sin(local * flakes.swayRate[i] + flakes.phase[i]) * flakes.sway[i] * dp
            val px = side.roundToInt().coerceAtLeast(1)
            val dst = IntOffset((cx - px / 2f).roundToInt(), (cy - px / 2f).roundToInt())
            val a = flakes.alpha[i] * fade
            if (flakes.crystal[i]) {
                rotate(flakes.spin[i] * local, pivot = Offset(cx, cy)) {
                    drawImage(star, IntOffset.Zero, src, dst, IntSize(px, px), alpha = a)
                }
            } else {
                drawImage(soft, IntOffset.Zero, src, dst, IntSize(px, px), alpha = a)
            }
        }
    }
}

/** A distant flake: a soft round blur. */
private fun DrawScope.softFlake() {
    val c = center
    drawCircle(
        Brush.radialGradient(
            0f to Color.White,
            0.35f to Color.White.copy(alpha = 0.85f),
            1f to Color.White.copy(alpha = 0f),
            center = c,
            radius = size.minDimension / 2,
        ),
        radius = size.minDimension / 2,
        center = c,
    )
}

/** A near flake: six branched arms over a faint glow. */
private fun DrawScope.crystalFlake() {
    val c = center
    val r = size.minDimension / 2
    drawCircle(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = 0.35f),
            1f to Color.White.copy(alpha = 0f),
            center = c,
            radius = r,
        ),
        radius = r,
        center = c,
    )
    val arm = r * 0.86f
    val width = r * 0.11f
    fun line(a: Float, from: Float, to: Float, ox: Float = c.x, oy: Float = c.y) {
        drawLine(
            Color.White,
            Offset(ox + cos(a) * from, oy + sin(a) * from),
            Offset(ox + cos(a) * to, oy + sin(a) * to),
            strokeWidth = width,
            cap = StrokeCap.Round,
        )
    }
    for (k in 0 until 6) {
        val a = k * PI.toFloat() / 3
        line(a, 0f, arm)
        for ((at, len) in listOf(0.48f to 0.26f, 0.72f to 0.18f)) {
            val bx = c.x + cos(a) * arm * at
            val by = c.y + sin(a) * arm * at
            line(a + PI.toFloat() / 4, 0f, r * len, bx, by)
            line(a - PI.toFloat() / 4, 0f, r * len, bx, by)
        }
    }
}
