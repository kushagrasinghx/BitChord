package com.music.wavr.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.Song
import com.music.wavr.desktop.state.LibrarySegment
import com.music.wavr.desktop.state.WavrUiState
import com.music.wavr.desktop.storage.LibrarySortOrder
import com.music.wavr.desktop.storage.SavedAlbum
import com.music.wavr.desktop.storage.SavedPlaylist
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens

/**
 * Tight Album Art Grid & Playlists Library inspired directly by Krish's reference screenshots 1 & 4:
 * - Top bar: circular Sort button (left), centered `Albums | Playlists` pill segmented toggle,
 *   grid-density button (right)
 * - Clean rounded pill `Search...` field directly centered below
 * - Tight edge-to-edge square album cover grid (small crisp gap, artwork fills each tile cleanly)
 *   scrolling smoothly underneath the floating frosted glass bottom bar
 */
@Composable
fun LibraryScreen(
    ui: WavrUiState,
    onSelectSegment: (LibrarySegment) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSubmitGlobalSearch: (String) -> Unit,
    onCycleSort: () -> Unit,
    onCycleGridDensity: () -> Unit,
    onOpenAlbum: (SavedAlbum) -> Unit,
    onPlayAlbum: (SavedAlbum) -> Unit,
    onOpenPlaylist: (SavedPlaylist) -> Unit,
    onPlayLikedSongs: (List<Song>) -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val q = ui.librarySearchQuery.trim()

    val filteredAlbums = remember(ui.savedAlbums, q, ui.settings.librarySortOrder) {
        val base = if (q.isEmpty()) {
            ui.savedAlbums
        } else {
            ui.savedAlbums.filter {
                it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
            }
        }
        when (ui.settings.librarySortOrder) {
            LibrarySortOrder.RECENT -> base
            LibrarySortOrder.TITLE -> base.sortedBy { it.title.lowercase() }
            LibrarySortOrder.ARTIST -> base.sortedBy { it.artist.lowercase() }
        }
    }

    val filteredPlaylists = remember(ui.savedPlaylists, q) {
        if (q.isEmpty()) ui.savedPlaylists
        else ui.savedPlaylists.filter {
            it.name.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(6.dp))

        // Top control row: Sort (left) | Albums / Playlists pill toggle (center) | Grid density (right)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
        ) {
            // Left: Sort icon circle
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clip(CircleShape)
                    .background(colors.pillBackground)
                    .border(1.dp, colors.divider, CircleShape)
                    .clickable(onClick = onCycleSort)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SwapVert,
                    contentDescription = "Sort library",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = ui.settings.librarySortOrder.label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textSecondary,
                )
            }

            // Center: Segmented `Albums | Playlists` pill toggle (Screenshots 1 & 4)
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .background(colors.pillBackground)
                    .border(1.dp, colors.divider, CircleShape)
                    .padding(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SegmentPillButton(
                    label = "Albums",
                    selected = ui.librarySegment == LibrarySegment.ALBUMS,
                    onClick = { onSelectSegment(LibrarySegment.ALBUMS) },
                )
                SegmentPillButton(
                    label = "Playlists",
                    selected = ui.librarySegment == LibrarySegment.PLAYLISTS,
                    onClick = { onSelectSegment(LibrarySegment.PLAYLISTS) },
                )
            }

            // Right: Grid density toggle (4 / 5 / 6 columns)
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clip(CircleShape)
                    .background(colors.pillBackground)
                    .border(1.dp, colors.divider, CircleShape)
                    .clickable(onClick = onCycleGridDensity)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.GridView,
                    contentDescription = "Toggle grid density",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "${ui.settings.libraryGridColumns}×",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textSecondary,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Clean rounded pill `Search...` field directly below (Screenshots 1 & 4)
        Row(
            modifier = Modifier
                .widthIn(min = 320.dp, max = 460.dp)
                .fillMaxWidth(0.45f)
                .height(42.dp)
                .clip(CircleShape)
                .background(colors.surfaceElevated)
                .border(1.dp, colors.divider, CircleShape)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(17.dp),
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (ui.librarySearchQuery.isEmpty()) {
                    Text(
                        text = "Search...",
                        fontSize = 13.sp,
                        color = colors.textTertiary,
                    )
                }
                BasicTextField(
                    value = ui.librarySearchQuery,
                    onValueChange = onSearchQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = WavrFonts.sans,
                        fontSize = 13.sp,
                        color = colors.textPrimary,
                    ),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (q.isNotEmpty()) {
                Text(
                    text = "YT Music →",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onSubmitGlobalSearch(q) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        when (ui.librarySegment) {
            LibrarySegment.ALBUMS -> {
                if (filteredAlbums.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (q.isEmpty()) "Save albums from Home or Search to fill your wall." else "No albums match '$q'",
                            fontSize = 14.sp,
                            color = colors.textSecondary,
                        )
                    }
                } else {
                    // Tight edge-to-edge square album cover grid (small 7dp crisp gap)
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(ui.settings.libraryGridColumns.coerceIn(3, 6)),
                        contentPadding = PaddingValues(top = 2.dp, bottom = 100.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(filteredAlbums, key = { it.id }) { album ->
                            TightAlbumGridTile(
                                album = album,
                                onClick = { onOpenAlbum(album) },
                                onQuickPlay = { onPlayAlbum(album) },
                            )
                        }
                    }
                }
            }

            LibrarySegment.PLAYLISTS -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(ui.settings.libraryGridColumns.coerceIn(3, 5)),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 100.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // Liked Songs card
                    item(key = "liked-songs-card") {
                        LikedSongsPlaylistTile(
                            count = ui.likedSongs.size,
                            onClick = { onPlayLikedSongs(ui.likedSongs) },
                        )
                    }
                    items(filteredPlaylists, key = { it.id }) { pl ->
                        PlaylistGridTile(
                            playlist = pl,
                            onClick = { onOpenPlaylist(pl) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentPillButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) colors.pillActiveBackground else Color.Transparent)
            .then(
                if (selected) {
                    Modifier.shadow(4.dp, CircleShape, ambientColor = colors.shadowColor, spotColor = colors.shadowColor)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.textPrimary else colors.textSecondary,
        )
    }
}

@Composable
private fun TightAlbumGridTile(
    album: SavedAlbum,
    onClick: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(shape)
            .hoverable(interactionSource)
            .clickable(onClick = onClick),
    ) {
        WavrArtwork(
            url = album.thumbnailUrl,
            title = album.title,
            shape = shape,
            modifier = Modifier.fillMaxSize(),
            sizePx = 400,
        )

        // Pure edge-to-edge art by default (like Screenshots 1 & 4); hover reveals title + quick play
        if (hovered) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.55f to Color.Black.copy(alpha = 0.28f),
                            1.0f to Color.Black.copy(alpha = 0.84f),
                        ),
                    ),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = album.title,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFF6F3EC),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = album.artist,
                        fontSize = 10.sp,
                        color = Color(0xFFD8C3A5),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(colors.accent)
                        .clickable(onClick = onQuickPlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Play album",
                        tint = colors.onAccent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LikedSongsPlaylistTile(
    count: Int,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(16.dp)
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1F1B16), Color(0xFF5C4B36), Color(0xFFD8C3A5)),
                    ),
                )
                .border(1.dp, colors.glassBorder, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Favorite,
                contentDescription = null,
                tint = Color(0xFFF6F3EC),
                modifier = Modifier.size(44.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text("Liked Songs", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Text("$count tracks", fontSize = 11.sp, color = colors.textSecondary)
    }
}

@Composable
private fun PlaylistGridTile(
    playlist: SavedPlaylist,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(16.dp)
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        WavrArtwork(
            url = playlist.thumbnailUrl ?: playlist.tracks.firstOrNull()?.thumbnailUrl,
            title = playlist.name,
            shape = shape,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            sizePx = 400,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = playlist.name,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${playlist.tracks.size} tracks · ${playlist.source}",
            fontSize = 11.sp,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
