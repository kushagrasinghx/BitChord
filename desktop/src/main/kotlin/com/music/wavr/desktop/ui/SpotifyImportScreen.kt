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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.wavr.desktop.state.SpotifyImportUiState
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens

@Composable
fun SpotifyImportScreen(
    state: SpotifyImportUiState,
    onUrlChange: (String) -> Unit,
    onStartImport: () -> Unit,
    onSavePlaylist: (Boolean) -> Unit,
) {
    val colors = WavrThemeTokens.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(14.dp))

        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(colors.surface)
                .border(1.dp, colors.divider, RoundedCornerShape(22.dp))
                .padding(24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                Text("Import Spotify Playlist", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Paste any public Spotify playlist URL. wavr matches each track to YouTube Music using the shared BitChord matcher — no Spotify login required.",
                fontSize = 13.sp,
                color = colors.textSecondary,
            )

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated)
                        .border(1.dp, colors.divider, CircleShape)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (state.urlInput.isEmpty()) {
                        Text("https://open.spotify.com/playlist/...", fontSize = 13.sp, color = colors.textTertiary)
                    }
                    BasicTextField(
                        value = state.urlInput,
                        onValueChange = onUrlChange,
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = WavrFonts.sans, fontSize = 13.sp, color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (state.isImporting) colors.pillBackground else colors.accent)
                        .clickable(enabled = !state.isImporting, onClick = onStartImport)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = if (state.isImporting) "Matching…" else "Import",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.isImporting) colors.textSecondary else colors.onAccent,
                    )
                }
            }

            if (state.isImporting || state.stageText.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                Text(state.stageText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.accent)
                if (state.total > 0) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { (state.completed.toFloat() / state.total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        color = colors.accent,
                        trackColor = colors.divider,
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                    )
                }
            }

            if (!state.error.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(state.error, fontSize = 12.sp, color = colors.error)
            }

            if (!state.savedNotice.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = colors.success, modifier = Modifier.size(16.dp))
                    Text(state.savedNotice, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.success)
                }
            }

            if (state.matchedSongs.isNotEmpty() && !state.isImporting) {
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accent)
                            .clickable { onSavePlaylist(true) }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(17.dp))
                        Text("Save & Play (${state.matchedSongs.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.onAccent)
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.pillBackground)
                            .border(1.dp, colors.divider, CircleShape)
                            .clickable { onSavePlaylist(false) }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text("Save to Library", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (state.matchedSongs.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                contentPadding = PaddingValues(bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.matchedSongs) { song ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surface)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WavrArtwork(
                            url = song.thumbnailUrl,
                            title = song.title,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.size(38.dp),
                            sizePx = 120,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(song.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artist, fontSize = 11.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!song.durationText.isNullOrBlank()) {
                            Text(song.durationText!!, fontSize = 11.sp, color = colors.textTertiary)
                        }
                    }
                }
            }
        }
    }
}
