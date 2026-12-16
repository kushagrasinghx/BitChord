package com.music.bitchord.ui.components

import com.music.bitchord.R

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.AudioDecoders

/**
 * The rows that make up the Audio decoders settings section: one
 * checkable, drag-reorderable list per format.
 *
 * Only this file's section uses them, but they live with the other shared
 * components because the gesture is a thing of its own — see
 * [ReorderableDecoderList].
 */

/**
 * The format name at the top of each card. The card's own header can't do
 * this: on a section page [SearchableSettingsGroup] hides its header, since
 * the page heading already says the word — which would leave five identical
 * cards with nothing saying which is FLAC and which is Vorbis.
 */
@Composable
internal fun DecoderFormatHeader(label: String) {
    Text(
        text = label.uppercase(java.util.Locale.ROOT),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
        style = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 12.sp,
            fontWeight = FontWeight.W600,
        ),
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Short role label for a decoder row and for the settings subtitle. */
@Composable
fun AudioDecoderLabel(entry: AudioDecoders.Entry): String = when (entry.kind) {
    AudioDecoders.Kind.INPROC -> stringResource(R.string.decoder_role_inprocess)
    AudioDecoders.Kind.PLATFORM -> stringResource(R.string.decoder_role_platform)
    AudioDecoders.Kind.GOOGLE -> stringResource(R.string.decoder_role_google)
    AudioDecoders.Kind.SAMSUNG -> stringResource(R.string.decoder_role_samsung)
    AudioDecoders.Kind.UNKNOWN -> entry.name
}

/** Dimmer line under a decoder row; unknown decoders are named, not described. */
@Composable
private fun AudioDecoderDetail(format: AudioDecoders.Format, entry: AudioDecoders.Entry): String? = when (entry.kind) {
    AudioDecoders.Kind.INPROC -> format.inprocDetail?.let { stringResource(it) }
    AudioDecoders.Kind.PLATFORM -> stringResource(R.string.flac_decoder_platform_detail)
    AudioDecoders.Kind.GOOGLE -> stringResource(R.string.flac_decoder_google_detail)
    AudioDecoders.Kind.SAMSUNG -> stringResource(R.string.flac_decoder_samsung_detail)
    AudioDecoders.Kind.UNKNOWN -> null
}

/**
 * The checkable, drag-reorderable list of decoders for one format.
 *
 * The gesture is [LyricsSourcesDialog]'s with the edge auto-scroll left out:
 * each section is a handful of same-height rows, so there is no off-screen
 * edge to scroll toward. As there, only the finished order is written back —
 * persisting on every intermediate swap would round-trip the list back down
 * through [AppSettings] on every frame of a drag, fighting the gesture that
 * produced it.
 */
@Composable
internal fun ReorderableDecoderList(
    format: AudioDecoders.Format,
    entries: List<AudioDecoders.Entry>,
    enabled: Set<String>,
    onReorder: (List<AudioDecoders.Entry>) -> Unit,
    onToggle: (AudioDecoders.Entry) -> Unit,
) {
    var liveOrder by remember(entries) { mutableStateOf(entries) }
    var draggedName by remember { mutableStateOf<String?>(null) }

    /** Distance the finger has covered since this gesture began, in pixels. */
    var totalDrag by remember { mutableStateOf(0f) }

    /** Which slot of [liveOrder] it went down on. */
    var startIndex by remember { mutableStateOf(0) }

    // All the rows are the same height by construction (one line of title, at
    // most one of detail, both capped), so whichever reports last is as good
    // as any other; frozen for the duration of a gesture, so a relayout
    // mid-drag can't move the boundaries the drag is measured against.
    var pitchPx by remember { mutableStateOf(0f) }
    var lockedPitchPx by remember { mutableStateOf(0f) }

    // A single row has nowhere to go: the handle would be a control that lies.
    val reorderable = entries.size > 1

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
                            .padding(start = 4.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (reorderable) {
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
                        } else {
                            Spacer(Modifier.width(30.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = AudioDecoderLabel(entry),
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = if (toggleable) 1f else 0.5f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            AudioDecoderDetail(format, entry)?.let { detail ->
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
