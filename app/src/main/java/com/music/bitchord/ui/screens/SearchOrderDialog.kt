package com.music.bitchord.ui.screens

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.SearchSectionKind
import com.music.bitchord.data.settings.AppSettings
import kotlin.math.roundToInt

@Composable
internal fun SearchOrderDialog(onDismiss: () -> Unit) {
    val saved by AppSettings.searchSectionOrder.collectAsStateWithLifecycle()
    var order by remember { mutableStateOf(saved) }
    var dragging by remember { mutableStateOf<SearchSectionKind?>(null) }
    var offset by remember { mutableStateOf(0f) }
    val up = stringResource(R.string.search_move_up)
    val down = stringResource(R.string.search_move_down)
    fun move(from: Int, to: Int) {
        order = order.toMutableList().apply { add(to, removeAt(from)) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.search_result_order)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.search_result_order_hint))
                order.forEachIndexed { index, section ->
                    key(section) {
                        val active = section == dragging
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                                .zIndex(if (active) 1f else 0f)
                                .graphicsLayer { translationY = if (active) offset else 0f }
                                .semantics(mergeDescendants = true) {
                                    customActions = buildList {
                                        if (index > 0) add(CustomAccessibilityAction(up) {
                                            move(index, index - 1)
                                            AppSettings.setSearchSectionOrder(order)
                                            true
                                        })
                                        if (index < order.lastIndex) add(CustomAccessibilityAction(down) {
                                            move(index, index + 1)
                                            AppSettings.setSearchSectionOrder(order)
                                            true
                                        })
                                    }
                                },
                        ) {
                            Icon(
                                Icons.Rounded.DragHandle,
                                contentDescription = stringResource(R.string.drag_to_reorder),
                                modifier = Modifier.size(48.dp).pointerInput(section, saved) {
                                    val pitch = 48.dp.roundToPx().toFloat()
                                    detectDragGestures(
                                        onDragStart = {
                                            dragging = section
                                            offset = 0f
                                        },
                                        onDragCancel = {
                                            order = saved
                                            dragging = null
                                        },
                                        onDragEnd = {
                                            dragging = null
                                            AppSettings.setSearchSectionOrder(order)
                                        },
                                    ) { change, delta ->
                                        change.consume()
                                        val from = order.indexOf(section)
                                        val y = (from * pitch + offset + delta.y)
                                            .coerceIn(0f, order.lastIndex * pitch)
                                        val to = (y / pitch).roundToInt()
                                        if (from != to) move(from, to)
                                        offset = y - to * pitch
                                    }
                                }.padding(12.dp),
                            )
                            Text(stringResource(when (section) {
                                SearchSectionKind.SONGS -> R.string.songs
                                SearchSectionKind.ARTISTS -> R.string.artists
                                SearchSectionKind.ALBUMS -> R.string.albums
                                SearchSectionKind.PLAYLISTS -> R.string.playlists
                                SearchSectionKind.MORE -> R.string.more
                            }))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
        dismissButton = {
            TextButton(onClick = {
                order = SearchSectionKind.entries
                AppSettings.setSearchSectionOrder(order)
            }) {
                Text(stringResource(R.string.reset_to_default))
            }
        },
    )
}
