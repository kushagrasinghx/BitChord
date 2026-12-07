package com.music.wavr.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.wavr.desktop.state.WavrUiState
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens

@Composable
fun SearchScreen(
    ui: WavrUiState,
    isLiked: (String) -> Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSelectFilter: (SearchFilter) -> Unit,
    onPlaySong: (Song) -> Unit,
    onOpenBrowse: (BrowseItem) -> Unit,
    onToggleLike: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val filters = listOf(
        SearchFilter.ALL,
        SearchFilter.SONGS,
        SearchFilter.ALBUMS,
        SearchFilter.ARTISTS,
        SearchFilter.PLAYLISTS,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(10.dp))

        // Search input pill
        Row(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 660.dp)
                .fillMaxWidth(0.68f)
                .height(48.dp)
                .clip(CircleShape)
                .background(colors.surfaceElevated)
                .border(1.dp, colors.glassBorder, CircleShape)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.accent, modifier = Modifier.size(19.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (ui.searchQuery.isEmpty()) {
                    Text("Search songs, albums, artists on YouTube Music…", fontSize = 14.sp, color = colors.textTertiary)
                }
                BasicTextField(
                    value = ui.searchQuery,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = WavrFonts.sans, fontSize = 14.sp, color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (ui.searchQuery.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = colors.textTertiary, modifier = Modifier.size(16.dp))
                }
            }
            Text(
                text = "Search",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onAccent,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.accent)
                    .clickable(onClick = onSubmit)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }

        Spacer(Modifier.height(12.dp))

        // Filter pills
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filters) { f ->
                val selected = f == ui.searchFilter
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) colors.accent else colors.pillBackground)
                        .border(1.dp, if (selected) colors.accent else colors.divider, CircleShape)
                        .clickable { onSelectFilter(f) }
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = f.label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) colors.onAccent else colors.textSecondary,
                    )
                }
            }
        }

        // Suggestions row
        if (ui.searchSuggestions.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ui.searchSuggestions) { suggestion ->
                    Text(
                        text = suggestion,
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.surface)
                            .border(1.dp, colors.divider, CircleShape)
                            .clickable {
                                onQueryChange(suggestion)
                                onSubmit()
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        when {
            ui.searchLoading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.5.dp)
                }
            }
            ui.searchError != null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(ui.searchError, fontSize = 14.sp, color = colors.error)
                }
            }
            ui.searchResults.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (ui.searchQuery.isBlank()) "Type anything and press Enter to search YouTube Music." else "No results found.",
                        fontSize = 14.sp,
                        color = colors.textTertiary,
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().widthIn(max = 880.dp),
                    contentPadding = PaddingValues(bottom = 100.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(ui.searchResults) { res ->
                        when (res) {
                            is SearchResult.TopTrack -> SearchTrackRow(
                                song = res.song,
                                promoted = true,
                                liked = isLiked(res.song.videoId),
                                onPlay = { onPlaySong(res.song) },
                                onToggleLike = { onToggleLike(res.song) },
                                onAddToQueue = { onAddToQueue(res.song) },
                            )
                            is SearchResult.Track -> SearchTrackRow(
                                song = res.song,
                                promoted = false,
                                liked = isLiked(res.song.videoId),
                                onPlay = { onPlaySong(res.song) },
                                onToggleLike = { onToggleLike(res.song) },
                                onAddToQueue = { onAddToQueue(res.song) },
                            )
                            is SearchResult.Browse -> SearchBrowseRow(
                                item = res.item,
                                onClick = { onOpenBrowse(res.item) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchTrackRow(
    song: Song,
    promoted: Boolean,
    liked: Boolean,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    onAddToQueue: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (promoted) colors.surfaceElevated else colors.surface)
            .border(1.dp, if (promoted) colors.glassBorder else colors.divider.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .clickable(onClick = onPlay)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WavrArtwork(
            url = song.thumbnailUrl,
            title = song.title,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.size(if (promoted) 54.dp else 44.dp),
            sizePx = 160,
        )
        Column(Modifier.weight(1f)) {
            if (promoted) {
                Text("TOP RESULT", fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, color = colors.accent)
            }
            Text(song.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(song.artist, song.albumName).joinToString(" · "),
                fontSize = 12.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!song.durationText.isNullOrBlank()) {
            Text(song.durationText!!, fontSize = 12.sp, color = colors.textTertiary)
        }
        IconButton(onClick = onToggleLike, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = "Like",
                tint = if (liked) colors.accent else colors.textTertiary,
                modifier = Modifier.size(17.dp),
            )
        }
        IconButton(onClick = onAddToQueue, modifier = Modifier.size(32.dp)) {
            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Queue", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SearchBrowseRow(
    item: BrowseItem,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface)
            .border(1.dp, colors.divider.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WavrArtwork(
            url = item.thumbnailUrl,
            title = item.title,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.size(48.dp),
            sizePx = 160,
        )
        Column(Modifier.weight(1f)) {
            Text(item.type.name, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = colors.accent)
            Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) {
                Text(item.subtitle, fontSize = 12.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.textTertiary)
    }
}
