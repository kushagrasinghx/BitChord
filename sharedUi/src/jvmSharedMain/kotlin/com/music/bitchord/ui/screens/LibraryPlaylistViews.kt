package com.music.bitchord.ui.screens

import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.components.LIBRARY_GRID_SPACING
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.SHELF_CARD_WIDTH
import com.music.bitchord.ui.components.ShelfRow
import com.music.bitchord.ui.components.libraryGrid
import com.music.bitchord.ui.icons.BitChordIcons
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun LibraryPlaylistShelf(
    layout: LibraryPlaylistLayout,
    session: LibraryPlaylistReorderSession?,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onNewPlaylist: () -> Unit,
    onImportSpotifyPlaylist: (() -> Unit)?,
    onActionLongPress: ((LibraryPlaylistAction) -> Unit)?,
    onShowAll: () -> Unit,
    editControls: (@Composable () -> Unit)?,
) {
    val state = rememberLazyListState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val viewport = remember(state, rtl) {
        PlaylistDragViewport(
            horizontal = true,
            rtl = rtl,
            measure = {
                val info = state.layoutInfo
                val size = info.viewportSize
                PlaylistDragFrame(size, info.visibleItemsInfo.mapNotNull { item ->
                    val key = item.key as? String ?: return@mapNotNull null
                    val fromStart = item.offset - info.viewportStartOffset
                    val left = if (rtl) size.width - fromStart - item.size else fromStart
                    PlaylistDragCell(key, item.index, Rect(
                        left.toFloat(), 0f, (left + item.size).toFloat(), size.height.toFloat(),
                    ))
                })
            },
            keepScrollAnchor = { moved ->
                val first = state.firstVisibleItemIndex
                if (first in moved) state.requestScrollToItem(first, state.firstVisibleItemScrollOffset)
            },
            scroll = { state.scrollBy(it) },
        )
    }
    val entries = session?.keys?.mapNotNull(layout::entry) ?: layout.preview
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(
            title = layout.shelf.title,
            subtitle = layout.shelf.subtitle,
            onShowAll = onShowAll.takeIf { layout.shouldShowAll },
            actions = editControls.takeIf { session != null },
        )
        PlaylistDragHost(
            session = session,
            viewport = viewport,
            drawCard = { key, modifier ->
                layout.entry(key)?.let { entry ->
                    LibraryPlaylistCard(entry, Modifier.fillMaxWidth().then(modifier), interactive = false)
                }
            },
        ) { lifted, locked, animate ->
            ShelfRow(
                state = state,
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
                flingBehavior = ScrollableDefaults.flingBehavior(),
                userScrollEnabled = !locked,
            ) {
                items(entries.size, key = { entries[it].key }) { index ->
                    val entry = entries[index]
                    val card = Modifier.width(SHELF_CARD_WIDTH)
                    val itemModifier = when {
                        entry.key == lifted -> card.graphicsLayer { alpha = 0f }
                        animate -> card.animateItem(fadeInSpec = null, fadeOutSpec = null)
                        else -> card
                    }
                    LibraryPlaylistCard(
                        entry, itemModifier, session == null, onItemClick, onItemLongPress,
                        onNewPlaylist, onImportSpotifyPlaylist, onActionLongPress,
                    )
                }
            }
        }
    }
}

/** The unfiltered Playlists grid; other Show all routes retain the generic grid. */
@Composable
fun LibraryPlaylistsGrid(
    layout: LibraryPlaylistLayout,
    state: LazyGridState,
    session: LibraryPlaylistReorderSession?,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onNewPlaylist: () -> Unit,
    onImportSpotifyPlaylist: (() -> Unit)?,
    onActionLongPress: ((LibraryPlaylistAction) -> Unit)?,
    contentPadding: PaddingValues,
) {
    val viewport = remember(state) {
        PlaylistDragViewport(
            horizontal = false,
            rtl = false,
            measure = {
                val info = state.layoutInfo
                PlaylistDragFrame(info.viewportSize, info.visibleItemsInfo.mapNotNull { item ->
                    val key = item.key as? String ?: return@mapNotNull null
                    // LazyGridItemInfo.offset.x is already mirrored for RTL vertical grids.
                    val x = item.offset.x.toFloat()
                    val y = (item.offset.y - info.viewportStartOffset).toFloat()
                    PlaylistDragCell(key, item.index, Rect(x, y, x + item.size.width, y + item.size.height))
                })
            },
            keepScrollAnchor = { moved ->
                val first = state.firstVisibleItemIndex
                if (first in moved) state.requestScrollToItem(first, state.firstVisibleItemScrollOffset)
            },
            scroll = { state.scrollBy(it) },
        )
    }
    val entries = session?.keys?.mapNotNull(layout::entry) ?: layout.displayed(LibraryPlaylistSurface.GRID)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val grid = libraryGrid(maxWidth - PAGE_GUTTER * 2)
        PlaylistDragHost(
            session = session,
            viewport = viewport,
            modifier = Modifier.fillMaxSize().padding(horizontal = PAGE_GUTTER),
            drawCard = { key, modifier ->
                layout.entry(key)?.let { entry ->
                    LibraryPlaylistCard(
                        entry, Modifier.fillMaxWidth().then(modifier), interactive = false,
                        hiddenFromLibraryPreview = entry.key in layout.hidden,
                    )
                }
            },
        ) { lifted, locked, animate ->
            LazyVerticalGrid(
                columns = GridCells.Fixed(grid.columns),
                state = state,
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                userScrollEnabled = !locked,
            ) {
                items(entries.size, key = { entries[it].key }) { index ->
                    val entry = entries[index]
                    val card = Modifier.fillMaxWidth()
                    val itemModifier = when {
                        entry.key == lifted -> card.graphicsLayer { alpha = 0f }
                        animate -> card.animateItem(fadeInSpec = null, fadeOutSpec = null)
                        else -> card
                    }
                    val hidden = entry.key in layout.hidden
                    LibraryPlaylistCard(
                        entry, itemModifier, session == null, onItemClick, onItemLongPress,
                        onNewPlaylist, onImportSpotifyPlaylist,
                        onActionLongPress = onActionLongPress.takeIf {
                            LibraryPlaylistSurface.GRID.offersVisibilityAction(hidden)
                        },
                        hiddenFromLibraryPreview = hidden,
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryPlaylistCard(
    entry: LibraryPlaylistEntry,
    modifier: Modifier,
    interactive: Boolean,
    onClick: (ShelfItem) -> Unit = {},
    onLongPress: (ShelfItem) -> Unit = {},
    onNew: () -> Unit = {},
    onImport: (() -> Unit)? = null,
    onActionLongPress: ((LibraryPlaylistAction) -> Unit)? = null,
    hiddenFromLibraryPreview: Boolean = false,
) {
    when (entry) {
        is LibraryPlaylistEntry.Playlist -> ShelfCard(
            item = entry.item,
            onClick = { onClick(entry.item) },
            onLongPress = { onLongPress(entry.item) },
            modifier = modifier,
            isPinned = entry.isPinned,
            interactive = interactive,
            hiddenFromLibraryPreview = hiddenFromLibraryPreview,
        )
        is LibraryPlaylistEntry.Action -> {
            val hold = onActionLongPress?.let { callback -> { callback(entry.action) } }
            when (entry.action) {
                LibraryPlaylistAction.NEW -> NewShelfCard(
                    icon = BitChordIcons.Plus,
                    label = stringResource(Res.string.new_playlist),
                    subtitle = stringResource(Res.string.saved_to_youtube_music),
                    onClick = onNew,
                    modifier = modifier,
                    onLongPress = hold,
                    interactive = interactive,
                    hiddenFromLibraryPreview = hiddenFromLibraryPreview,
                )
                LibraryPlaylistAction.IMPORT_SPOTIFY -> NewShelfCard(
                    icon = BitChordIcons.Download,
                    label = stringResource(Res.string.import_spotify),
                    subtitle = stringResource(Res.string.import_spotify_subtitle),
                    onClick = onImport ?: {},
                    modifier = modifier,
                    logo = Res.drawable.spotify_logo,
                    onLongPress = hold,
                    interactive = interactive,
                    hiddenFromLibraryPreview = hiddenFromLibraryPreview,
                )
            }
        }
    }
}
