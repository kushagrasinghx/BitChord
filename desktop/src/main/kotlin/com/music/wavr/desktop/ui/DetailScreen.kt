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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.wavr.desktop.theme.WavrThemeTokens

@Composable
fun DetailScreen(
    detail: DetailPage,
    currentVideoId: String?,
    isSaved: Boolean,
    isLiked: (String) -> Boolean,
    onPlayTracks: (List<Song>, Int) -> Unit,
    onToggleSave: () -> Unit,
    onToggleLike: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val tracks = (detail.songs as? UiState.Success)?.data.orEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "detail-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                WavrArtwork(
                    url = detail.thumbnailUrl,
                    title = detail.title,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .size(210.dp)
                        .shadow(22.dp, RoundedCornerShape(20.dp), ambientColor = colors.shadowColor, spotColor = colors.shadowColor),
                    sizePx = 544,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = detail.type.name,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.6.sp,
                        color = colors.accent,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = detail.title,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (detail.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = detail.subtitle,
                            fontSize = 14.sp,
                            color = colors.textSecondary,
                        )
                    }
                    if (!detail.description.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = detail.description!!,
                            fontSize = 12.sp,
                            color = colors.textTertiary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accent)
                                .clickable(enabled = tracks.isNotEmpty()) { onPlayTracks(tracks, 0) }
                                .padding(horizontal = 22.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(19.dp))
                            Text("Play", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onAccent)
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.pillBackground)
                                .border(1.dp, colors.divider, CircleShape)
                                .clickable(enabled = tracks.isNotEmpty()) {
                                    onPlayTracks(tracks.shuffled(), 0)
                                }
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(17.dp))
                            Text("Shuffle", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isSaved) colors.accentMuted else colors.pillBackground)
                                .border(1.dp, if (isSaved) colors.accent.copy(alpha = 0.5f) else colors.divider, CircleShape)
                                .clickable(onClick = onToggleSave)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (isSaved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                contentDescription = null,
                                tint = if (isSaved) colors.accent else colors.textPrimary,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = if (isSaved) "Saved" else "Save Album",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSaved) colors.accent else colors.textPrimary,
                            )
                        }
                    }
                }
            }
        }

        when (val s = detail.songs) {
            is UiState.Loading -> {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.5.dp)
                    }
                }
            }
            is UiState.Error -> {
                item {
                    Text(s.message, fontSize = 14.sp, color = colors.error, modifier = Modifier.padding(16.dp))
                }
            }
            is UiState.Success -> {
                itemsIndexed(s.data, key = { idx, song -> "${song.videoId}-$idx" }) { idx, song ->
                    val active = song.videoId == currentVideoId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (active) colors.accentMuted else colors.surface)
                            .border(1.dp, if (active) colors.accent.copy(alpha = 0.35f) else Color.Transparent, RoundedCornerShape(12.dp))
                            .clickable { onPlayTracks(s.data, idx) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = (song.trackNumber ?: (idx + 1)).toString().padStart(2, '0'),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (active) colors.accent else colors.textTertiary,
                            modifier = Modifier.width(24.dp),
                        )
                        WavrArtwork(
                            url = song.thumbnailUrl ?: detail.thumbnailUrl,
                            title = song.title,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.size(40.dp),
                            sizePx = 120,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.artist,
                                fontSize = 12.sp,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!song.durationText.isNullOrBlank()) {
                            Text(song.durationText!!, fontSize = 12.sp, color = colors.textTertiary)
                        }
                        IconButton(onClick = { onToggleLike(song) }, modifier = Modifier.size(32.dp)) {
                            val liked = isLiked(song.videoId)
                            Icon(
                                imageVector = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "Like",
                                tint = if (liked) colors.accent else colors.textTertiary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        IconButton(onClick = { onAddToQueue(song) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                contentDescription = "Add to queue",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
