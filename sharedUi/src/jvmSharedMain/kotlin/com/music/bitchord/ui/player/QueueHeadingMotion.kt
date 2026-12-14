package com.music.bitchord.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val QUEUE_HANDOFF_OUT_MS = 80
private const val QUEUE_HANDOFF_IN_MS = 120
private const val QUEUE_HANDOFF_MS = QUEUE_HANDOFF_OUT_MS + QUEUE_HANDOFF_IN_MS
private val queueGeometryEasing = CubicBezierEasing(0.35f, 0f, 0.65f, 1f)

internal fun <T> queueHeadingTween() = tween<T>(durationMillis = QUEUE_HANDOFF_MS, easing = FastOutSlowInEasing)

private fun <T> queueGeometryTween() = tween<T>(durationMillis = QUEUE_HANDOFF_MS, easing = queueGeometryEasing)

internal val queueHeadingEnter = fadeIn(queueGeometryTween()) +
    expandVertically(queueGeometryTween(), expandFrom = Alignment.Top)
internal val queueHeadingExit = fadeOut(queueGeometryTween()) +
    shrinkVertically(queueGeometryTween(), shrinkTowards = Alignment.Top)

internal fun queueHeadingRowsTween(entering: Boolean) = tween<Float>(
    durationMillis = if (entering) QUEUE_HANDOFF_MS - QUEUE_HANDOFF_OUT_MS / 2 else QUEUE_HANDOFF_MS,
    delayMillis = if (entering) QUEUE_HANDOFF_OUT_MS / 2 else 0,
    easing = queueGeometryEasing,
)

internal data class QueueHeadingWidths(val target: Int, val available: Int)

/** Measure the final action width separately from the shrinking/growing action strip. */
@Composable
internal fun QueueHeadingLayout(
    modifier: Modifier,
    reduceAnimation: Boolean,
    textEndGap: Dp = 0.dp,
    anchorTextToTop: Boolean = false,
    actions: @Composable (animate: Boolean) -> Unit,
    text: @Composable (width: QueueHeadingWidths) -> Unit,
) {
    // A full-height action button: the line an anchored heading centres on, so
    // the text lines up with the buttons without following their in/out motion.
    val minimumTouch = LocalMinimumInteractiveComponentSize.current
    val actionLine = if (minimumTouch.value > 40f) minimumTouch else 40.dp
    SubcomposeLayout(modifier) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val actionStrip = subcompose("actions") { Box { actions(!reduceAnimation) } }.single().measure(loose)
        val targetWidth = if (reduceAnimation) actionStrip.width else {
            subcompose("action target") { Box(Modifier.clearAndSetSemantics {}) { actions(false) } }
                .single().measure(loose).width
        }
        val endGap = textEndGap.roundToPx()
        val textWidth = (constraints.maxWidth - targetWidth - endGap).coerceAtLeast(0)
        val visibleWidth = (constraints.maxWidth - actionStrip.width - endGap).coerceAtLeast(0)
        // The live width is a paint gate, not a text constraint or a moving clip.
        val widths = QueueHeadingWidths(target = textWidth, available = visibleWidth)
        val copy = subcompose("text") { Box { text(widths) } }.single().measure(loose)
        if (anchorTextToTop) {
            // Centre both on a fixed line rather than on each other: the actions'
            // height animates as they come and go, and the title must not ride it.
            val center = maxOf(copy.height, actionLine.roundToPx()) / 2
            val textY = (center - copy.height / 2).coerceAtLeast(0)
            val actionY = (center - actionStrip.height / 2).coerceAtLeast(0)
            val height = maxOf(textY + copy.height, actionY + actionStrip.height)
                .coerceIn(constraints.minHeight, constraints.maxHeight)
            return@SubcomposeLayout layout(constraints.maxWidth, height) {
                copy.placeRelative(0, textY)
                actionStrip.placeRelative(constraints.maxWidth - actionStrip.width, actionY)
            }
        }
        val height = maxOf(copy.height, actionStrip.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(constraints.maxWidth, height) {
            copy.placeRelative(0, (height - copy.height) / 2)
            actionStrip.placeRelative(constraints.maxWidth - actionStrip.width, (height - actionStrip.height) / 2)
        }
    }
}

private data class QueueTextKey(
    val text: String,
    val lineEnds: List<Int>,
)

private data class QueueTextFrame(val key: QueueTextKey, val layout: TextLayoutResult)

/** Fade through zero with one painted label, and make room for its complete layout before revealing it. */
@Composable
internal fun QueueHeadingText(
    text: String,
    width: QueueHeadingWidths,
    style: TextStyle,
    color: Color,
    reduceAnimation: Boolean,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    modifier: Modifier = Modifier,
) {
    if (reduceAnimation) {
        Text(text, modifier.widthIn(max = with(LocalDensity.current) { width.target.toDp() }), color, style = style,
            maxLines = maxLines, overflow = overflow)
        return
    }
    val measurer = rememberTextMeasurer()
    val measured = measurer.measure(text, style = style, maxLines = maxLines, overflow = overflow,
        constraints = Constraints(maxWidth = width.target))
    val target = remember(text, measured) {
        QueueTextFrame(QueueTextKey(text, List(measured.lineCount) { measured.getLineEnd(it, visibleEnd = true) }), measured)
    }
    var shown by remember { mutableStateOf(target) }
    val opacity = remember { Animatable(1f) }
    val height = remember { Animatable(measured.size.height.toFloat()) }
    val available by rememberUpdatedState(width.available)
    // A resize which leaves line breaks intact keeps the label, including the primary title, in place.
    val frame = if (shown.key == target.key) target else shown
    SideEffect { if (shown.key == target.key) shown = target }

    LaunchedEffect(target.key, width.target, measured.size.height) {
        val targetHeight = target.layout.size.height.toFloat()
        if (shown.key != target.key) {
            // Grow before the handoff. On shrink, keep the old line's space until its last visible frame.
            coroutineScope {
                launch {
                    height.animateTo(maxOf(height.value, targetHeight), tween(QUEUE_HANDOFF_OUT_MS, easing = queueGeometryEasing))
                }
                opacity.animateTo(0f, tween(QUEUE_HANDOFF_OUT_MS, easing = queueGeometryEasing))
            }
            shown = target
        }
        coroutineScope {
            if (height.value != targetHeight) launch {
                height.animateTo(targetHeight, tween(QUEUE_HANDOFF_IN_MS, easing = queueGeometryEasing))
            }
            if (opacity.value < 1f) {
                // On interruption the buttons may still occupy part of this endpoint. Wait for the
                // real bounds, not a timer, and never paint a truncated intermediate label.
                snapshotFlow { available >= target.layout.size.width }.first { it }
                opacity.animateTo(1f, tween(QUEUE_HANDOFF_IN_MS, easing = queueGeometryEasing))
            }
        }
    }

    val label = AnnotatedString(text)
    Layout(modifier.semantics { this.text = label }.drawBehind {
        val alpha = opacity.value
        val glyphSize = frame.layout.size
        if (alpha > 0f && glyphSize.width <= available && glyphSize.width <= size.width && glyphSize.height <= size.height) {
            drawText(frame.layout, color = color, alpha = alpha)
        }
    }) { _, constraints ->
        val frameSize = frame.layout.size
        val layoutWidth = frameSize.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val layoutHeight = maxOf(frameSize.height, height.value.roundToInt()).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(layoutWidth, layoutHeight) {}
    }
}

@Composable
internal fun QueueHeadingAction(
    visible: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (interactive: Boolean) -> Unit,
) {
    if (!animate) {
        if (visible) Box(modifier) { content(true) }
        return
    }
    // Leaving buttons release width before the handoff; arriving buttons take width after it.
    val occupancy = animateFloatAsState(
        if (visible) 1f else 0f,
        tween(
            durationMillis = if (visible) QUEUE_HANDOFF_IN_MS else QUEUE_HANDOFF_OUT_MS,
            delayMillis = if (visible) QUEUE_HANDOFF_OUT_MS else 0,
            easing = queueGeometryEasing,
        ),
        label = "queue action footprint",
    )
    val occupied by remember(occupancy) { derivedStateOf { occupancy.value > 0f } }
    if (!visible && !occupied) return
    Box(modifier.layout { measurable, constraints ->
        val button = measurable.measure(constraints)
        val fraction = occupancy.value
        val w = (button.width * fraction).roundToInt().coerceIn(constraints.minWidth, constraints.maxWidth)
        val h = (button.height * fraction).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        val origin = TransformOrigin(if (layoutDirection == LayoutDirection.Ltr) 1f else 0f, 0.5f)
        layout(w, h) {
            if (fraction == 1f) button.placeRelative(0, 0)
            else if (w > 0 && h > 0 && button.width > 0 && button.height > 0) {
                // Scale the whole fading action inside its footprint instead of slicing through its text/icon.
                button.placeRelativeWithLayer(w - button.width, (h - button.height) / 2) {
                    alpha = fraction
                    scaleX = w.toFloat() / button.width
                    scaleY = h.toFloat() / button.height
                    transformOrigin = origin
                }
            }
        }
    }) {
        Box(if (visible) Modifier else Modifier.clearAndSetSemantics {}) { content(visible && occupied) }
    }
}

/** Occupy real lazy-list space until faded out so retiring rows cannot overlap live rows. */
internal fun Modifier.queueSectionPresence(presence: State<Float>): Modifier =
    clipToBounds().layout { measurable, constraints ->
        val row = measurable.measure(constraints)
        val height = (row.height * presence.value).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(row.width, height) { row.placeRelative(0, 0) }
    }.graphicsLayer { alpha = presence.value }
