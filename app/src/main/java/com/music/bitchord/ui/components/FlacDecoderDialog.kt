package com.music.bitchord.ui.components

import com.music.bitchord.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.OutputPcmMode
import com.music.bitchord.playback.FlacDecoders
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials

/**
 * Which FLAC decoder the player reaches for, and in what order.
 *
 * Same frosted alert as [LyricsSourcesDialog], which solved the same problem
 * first — a checkable, drag-reorderable list where priority and
 * participation are different questions answered in the one dialog. Only the
 * decoders this device actually exposes are shown: a Samsung lists its
 * proprietary decoder alongside the platform ones, anything else simply never
 * sees that row.
 *
 * The last enabled decoder can't be unticked. An empty set would read as
 * "decode nothing", and the player answers that by playing through the
 * system's own order instead — so the row reads disabled rather than looking
 * clickable and silently doing nothing.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun FlacDecoderDialog(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val savedOrder by AppSettings.flacDecoderOrder.collectAsStateWithLifecycle()
    val savedEnabled by AppSettings.flacDecodersEnabled.collectAsStateWithLifecycle()
    val outputPcmMode by AppSettings.outputPcmMode.collectAsStateWithLifecycle()
    // Subscribed above so a toggle or a drag recomposes; resolved here so a
    // decoder an OS update removed falls out and a new one slots in.
    val entries = FlacDecoders.displayEntries(savedOrder)
    val enabled = FlacDecoders.displayEnabled(savedEnabled)
    val shape = RoundedCornerShape(ALERT_CORNER)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SCRIM_COLOR)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            )
            .padding(horizontal = 20.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = ALERT_WIDTH, max = 320.dp)
                .fillMaxWidth(0.88f)
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.regular(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                // Swallows the tap before it reaches the scrim behind, so
                // touching the card itself never dismisses it.
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 19.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.flac_decoder),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.W600,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.flac_decoder_list_order),
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
            }

            ReorderableDecoderList(
                entries = entries,
                enabled = enabled,
                onReorder = { AppSettings.setFlacDecoderOrder(it.map(FlacDecoders.Entry::name)) },
                onToggle = { entry ->
                    val names = entries.map { it.name }
                    val next = if (entry.name in enabled) {
                        // The last one enabled can't be unticked — see the
                        // class doc above.
                        if (enabled.size <= 1) return@ReorderableDecoderList
                        enabled - entry.name
                    } else {
                        enabled + entry.name
                    }
                    AppSettings.setFlacDecoderOrder(names)
                    AppSettings.setFlacDecodersEnabled(next)
                },
            )

            if (outputPcmMode == OutputPcmMode.FLOAT_32 &&
                entries.any { it.kind == FlacDecoders.Kind.SAMSUNG && it.name in enabled }
            ) {
                AlertRule()
                Text(
                    text = stringResource(R.string.flac_decoder_samsung_float_warning),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            AlertRule()
            AlertAction(
                label = stringResource(R.string.reset_to_default),
                emphasised = false,
                onClick = AppSettings::resetFlacDecoderSettings,
            )
            AlertRule()
            AlertAction(label = stringResource(R.string.done), emphasised = true, onClick = onDismiss)
        }
    }
}

/** Short label for a decoder row and for the settings subtitle. */
@Composable
fun FlacDecoderLabel(entry: FlacDecoders.Entry): String = when (entry.kind) {
    FlacDecoders.Kind.INPROC -> stringResource(R.string.flac_decoder_inprocess)
    FlacDecoders.Kind.PLATFORM -> stringResource(R.string.flac_decoder_platform)
    FlacDecoders.Kind.GOOGLE -> stringResource(R.string.flac_decoder_google)
    FlacDecoders.Kind.SAMSUNG -> stringResource(R.string.flac_decoder_samsung)
    FlacDecoders.Kind.UNKNOWN -> entry.name
}

/** Dimmer line under a decoder row; unknown decoders are named, not described. */
@Composable
private fun FlacDecoderDetail(entry: FlacDecoders.Entry): String? = when (entry.kind) {
    FlacDecoders.Kind.INPROC -> stringResource(R.string.flac_decoder_inprocess_detail)
    FlacDecoders.Kind.PLATFORM -> stringResource(R.string.flac_decoder_platform_detail)
    FlacDecoders.Kind.GOOGLE -> stringResource(R.string.flac_decoder_google_detail)
    FlacDecoders.Kind.SAMSUNG -> stringResource(R.string.flac_decoder_samsung_detail)
    FlacDecoders.Kind.UNKNOWN -> null
}

/**
 * The checkable, drag-reorderable list of decoders.
 *
 * The gesture is [LyricsSourcesDialog]'s with the edge auto-scroll left out:
 * the list is a handful of same-height rows that fit the card, so there is
 * no off-screen edge to scroll toward. As there, only the finished order is
 * written back — persisting on every intermediate swap would round-trip the
 * list back down through [AppSettings] on every frame of a drag, fighting
 * the gesture that produced it.
 */
@Composable
private fun ReorderableDecoderList(
    entries: List<FlacDecoders.Entry>,
    enabled: Set<String>,
    onReorder: (List<FlacDecoders.Entry>) -> Unit,
    onToggle: (FlacDecoders.Entry) -> Unit,
) {
    var liveOrder by remember(entries) { mutableStateOf(entries) }
    var draggedName by remember { mutableStateOf<String?>(null) }

    /** Distance the finger has covered since this gesture began, in pixels. */
    var totalDrag by remember { mutableStateOf(0f) }

    /** Which slot of [liveOrder] it went down on. */
    var startIndex by remember { mutableStateOf(0) }

    // All rows are the same height by construction (one line of title, at
    // most one of detail, both capped), so whichever reports last is as good
    // as any other; frozen for the duration of a gesture, so a relayout
    // mid-drag can't move the boundaries the drag is measured against.
    var pitchPx by remember { mutableStateOf(0f) }
    var lockedPitchPx by remember { mutableStateOf(0f) }

    // The keystrokes the drag answers: how far the finger has come since it
    // went down, and which slot it went down on. Where to draw the row and
    // which slot it belongs in are both derived from those two, so neither
    // can drift from the other however many swaps happen on the way.
    fun advanceDrag(delta: Float) {
        val name = draggedName ?: return
        val pitch = lockedPitchPx
        if (pitch <= 0f) return
        var index = liveOrder.indexOfFirst { it.name == name }
        if (index < 0) return

        // Held past either end the row stops there under the finger, rather
        // than running off the list and having to be dragged all the way back.
        totalDrag = (totalDrag + delta).coerceIn(
            -startIndex * pitch,
            (liveOrder.lastIndex - startIndex) * pitch,
        )

        // A loop, not an `if`: one pointer event can cover several rows when
        // the finger is quick, and settling one row per event would leave the
        // list trailing behind it.
        while (true) {
            val travelled = totalDrag / pitch
            val moved = (index - startIndex).toFloat()
            if (travelled > moved + DECODER_SWAP_THRESHOLD && index < liveOrder.lastIndex) {
                liveOrder = liveOrder.toMutableList().apply { add(index + 1, removeAt(index)) }
                index++
            } else if (travelled < moved - DECODER_SWAP_THRESHOLD && index > 0) {
                liveOrder = liveOrder.toMutableList().apply { add(index - 1, removeAt(index)) }
                index--
            } else {
                break
            }
        }
    }

    Column {
        liveOrder.forEach { entry ->
            // Keyed on the codec name so this composable — gesture and all —
            // follows that decoder from slot to slot. Matched by position
            // instead, the first swap would change the key under the finger,
            // restart the `pointerInput` coroutine mid-gesture, and stall the
            // drag one swap after it started.
            key(entry.name) {
                val checked = entry.name in enabled
                // The last one enabled can't be unticked — see the guard in
                // [onToggle] — so it reads the same disabled way the toggle
                // itself already treats it.
                val toggleable = !checked || enabled.size > 1
                val dragging = entry.name == draggedName
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (dragging) 1f else 0f)
                        .onSizeChanged { pitchPx = it.height.toFloat() }
                        .graphicsLayer {
                            // Read here rather than in composition: this runs
                            // once a frame in the draw phase, so a drag moves
                            // the row without recomposing the list at all.
                            translationY = if (dragging) {
                                totalDrag - (liveOrder.indexOf(entry) - startIndex) * lockedPitchPx
                            } else {
                                0f
                            }
                        },
                ) {
                    AlertRule()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = ACTION_HEIGHT)
                            .clickable(
                                enabled = toggleable,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                                onClick = { onToggle(entry) },
                            )
                            .padding(start = 4.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = stringResource(R.string.drag_to_reorder),
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                            modifier = Modifier
                                .padding(horizontal = 6.dp)
                                .size(18.dp)
                                // A constant key on purpose: the row is pinned
                                // by [key] above, so nothing about a reorder
                                // should restart this coroutine.
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggedName = entry.name
                                            totalDrag = 0f
                                            startIndex = liveOrder.indexOf(entry)
                                            lockedPitchPx = pitchPx
                                        },
                                        onDrag = { change, delta ->
                                            change.consume()
                                            advanceDrag(delta.y)
                                        },
                                        onDragEnd = {
                                            draggedName = null
                                            totalDrag = 0f
                                            onReorder(liveOrder)
                                        },
                                        onDragCancel = {
                                            draggedName = null
                                            totalDrag = 0f
                                            liveOrder = entries
                                        },
                                    )
                                },
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = FlacDecoderLabel(entry),
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = if (toggleable) 1f else 0.5f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            FlacDecoderDetail(entry)?.let { detail ->
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 15.sp),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        if (checked) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = stringResource(R.string.enabled),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * How far past a neighbour the finger has to carry a row before the two trade
 * places, as a share of one row's pitch. Over half, so the shake in a held
 * finger can't judder the row back and forth across the boundary it just
 * crossed — see [LyricsSourcesDialog]'s threshold note for why.
 */
private const val DECODER_SWAP_THRESHOLD = 0.6f
