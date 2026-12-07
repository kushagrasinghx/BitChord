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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.state.WavrUiState
import com.music.wavr.desktop.storage.SavedAlbum
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens

@Composable
fun HomeScreen(
    ui: WavrUiState,
    playback: DesktopPlaybackState,
    onSelectCoverflow: (Int) -> Unit,
    onStepCoverflow: (Int) -> Unit,
    onPlayCoverflow: (SavedAlbum) -> Unit,
    onOpenAlbum: (SavedAlbum) -> Unit,
    onOpenShelfItem: (ShelfItem) -> Unit,
    onOpenSpotifyImport: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = WavrThemeTokens.colors

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // Subtle "Import from Spotify" pill + Fanned 3D Coverflow Album Carousel (Screenshot 2)
        item(key = "coverflow-hero") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Connect / Import Spotify pill directly above coverflow
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.pillBackground)
                        .border(1.dp, colors.divider, CircleShape)
                        .clickable(onClick = onOpenSpotifyImport)
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LibraryMusic,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Import Spotify Playlist",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textSecondary,
                    )
                }

                Spacer(Modifier.height(16.dp))

                if (ui.coverflowAlbums.isNotEmpty()) {
                    val activeAlbum = ui.coverflowAlbums.getOrNull(ui.activeCoverflowIndex)
                    val isPlayingActive = playback.isPlaying && activeAlbum != null &&
                        playback.currentTrack?.albumName?.equals(activeAlbum.title, ignoreCase = true) == true
                    CoverflowAlbumCarousel(
                        albums = ui.coverflowAlbums,
                        activeIndex = ui.activeCoverflowIndex,
                        isPlayingActiveAlbum = isPlayingActive,
                        onSelectIndex = onSelectCoverflow,
                        onPrev = { onStepCoverflow(-1) },
                        onNext = { onStepCoverflow(1) },
                        onPlayActive = onPlayCoverflow,
                        onOpenAlbum = onOpenAlbum,
                    )
                } else if (ui.homeLoading) {
                    Box(Modifier.height(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.5.dp)
                    }
                } else {
                    EmptyHomeNotice(error = ui.homeError, onRefresh = onRefresh)
                }
            }
        }

        // Ranked / Numbered Top Cards row (matching Screenshot 2's 1, 2, 3 portrait cards)
        if (ui.rankedItems.isNotEmpty()) {
            item(key = "ranked-row") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SectionHeader(
                        eyebrow = "TOP ROTATION",
                        title = "Most Played & Trending",
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(ui.rankedItems) { idx, item ->
                            RankedPortraitCard(
                                rank = idx + 1,
                                item = item,
                                onClick = { onOpenShelfItem(item) },
                            )
                        }
                    }
                }
            }
        }

        // Editorial Featured Banner Shelf (matching Screenshots 1 & 3)
        val firstShelf = ui.homeShelves.firstOrNull { it.items.size >= 2 }
        if (firstShelf != null) {
            item(key = "editorial-banners") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SectionHeader(
                        eyebrow = "EXCLUSIVE SELECTION",
                        title = firstShelf.title.ifBlank { "Curated for Today" },
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        items(firstShelf.items.take(6)) { item ->
                            EditorialBannerCard(
                                item = item,
                                onClick = { onOpenShelfItem(item) },
                            )
                        }
                    }
                }
            }
        }

        // Live YouTube Music horizontal shelves
        items(ui.homeShelves.drop(1), key = { "${it.title}-${it.items.size}" }) { shelf ->
            HomeShelfRow(shelf = shelf, onOpenShelfItem = onOpenShelfItem)
        }
    }
}

@Composable
private fun SectionHeader(
    eyebrow: String,
    title: String,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    Column(modifier = modifier) {
        Text(
            text = eyebrow,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.6.sp,
            color = colors.accent,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = title,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
            color = colors.textPrimary,
        )
    }
}

@Composable
private fun RankedPortraitCard(
    rank: Int,
    item: ShelfItem,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .width(178.dp)
            .height(216.dp)
            .shadow(12.dp, shape, ambientColor = colors.shadowColor, spotColor = colors.shadowColor)
            .clip(shape)
            .border(1.dp, colors.divider, shape)
            .clickable(onClick = onClick),
    ) {
        WavrArtwork(
            url = item.thumbnailUrl,
            title = item.title,
            shape = shape,
            modifier = Modifier.fillMaxSize(),
            sizePx = 400,
        )

        // Subtle dark legibility gradient top & bottom
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.42f),
                        0.38f to Color.Transparent,
                        0.68f to Color.Black.copy(alpha = 0.15f),
                        1.0f to Color.Black.copy(alpha = 0.80f),
                    ),
                ),
        )

        // Bold rank number top-left (Screenshot 2 style)
        Text(
            text = rank.toString(),
            fontFamily = WavrFonts.serifItalic,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.SemiBold,
            fontSize = 30.sp,
            color = Color(0xFFF6F3EC),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(14.dp),
        ) {
            Text(
                text = item.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF6F3EC),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    text = item.subtitle,
                    fontSize = 11.sp,
                    color = Color(0xFFD8C3A5),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EditorialBannerCard(
    item: ShelfItem,
    onClick: () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = Modifier
            .width(340.dp)
            .height(172.dp)
            .shadow(14.dp, shape, ambientColor = colors.shadowColor, spotColor = colors.shadowColor)
            .clip(shape)
            .border(1.dp, colors.glassBorder, shape)
            .clickable(onClick = onClick),
    ) {
        WavrArtwork(
            url = item.thumbnailUrl,
            title = item.title,
            shape = shape,
            modifier = Modifier.fillMaxSize(),
            sizePx = 544,
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xD90A0A0C),
                        0.62f to Color(0x8A0A0A0C),
                        1.0f to Color(0x330A0A0C),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(18.dp)
                .fillMaxWidth(0.78f),
        ) {
            Text(
                text = "wavr session",
                fontFamily = WavrFonts.serifItalic,
                fontStyle = FontStyle.Italic,
                fontSize = 14.sp,
                color = Color(0xFFE6D5B8),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = item.title,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF6F3EC),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.subtitle,
                    fontSize = 12.sp,
                    color = Color(0xFFC4BDB2),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0xFFD8C3A5)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color(0xFF0A0A0C), modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
private fun HomeShelfRow(
    shelf: HomeShelf,
    onOpenShelfItem: (ShelfItem) -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                if (shelf.subtitle.isNotBlank()) {
                    Text(
                        text = shelf.subtitle.uppercase(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.4.sp,
                        color = colors.accent,
                    )
                }
                Text(
                    text = shelf.title,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyRow(
            contentPadding = PaddingValues(horizontal = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(shelf.items) { item ->
                Column(
                    modifier = Modifier
                        .width(156.dp)
                        .clickable { onOpenShelfItem(item) },
                ) {
                    WavrArtwork(
                        url = item.thumbnailUrl,
                        title = item.title,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.size(156.dp),
                        sizePx = 360,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = item.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.subtitle.isNotBlank()) {
                        Text(
                            text = item.subtitle,
                            fontSize = 11.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHomeNotice(error: String?, onRefresh: () -> Unit) {
    val colors = WavrThemeTokens.colors
    Column(
        modifier = Modifier.padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = error ?: "Your feed is quiet right now",
            fontSize = 14.sp,
            color = colors.textSecondary,
        )
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(colors.accent)
                .clickable(onClick = onRefresh)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(16.dp))
            Text("Retry", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onAccent)
        }
    }
}
