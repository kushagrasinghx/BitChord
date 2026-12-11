package com.music.wavr.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.ui.player.NowPlayingScreen
import com.music.bitchord.ui.player.RepeatModes
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.player.DesktopPlayerHost
import com.music.wavr.desktop.player.DesktopRepeatMode
import com.music.wavr.desktop.player.MpvVideoCore
import com.music.wavr.desktop.state.LyricsUiState

/**
 * The Android app's own NowPlayingScreen from :sharedUi (artwork, scrubber, transport, queue and
 * the word-synced lyrics view with its transitions), hosted in the desktop window. Nothing in the
 * screen is redrawn here; only the transport callbacks are wired to the mpv engine state.
 */
@Composable
fun AndroidNowPlayingOverlay(
    playback: DesktopPlaybackState,
    playbackPosition: PlaybackPosition,
    lyrics: LyricsUiState,
    isLiked: Boolean,
    onClose: () -> Unit,
    onToggleLike: (Song) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onJumpTo: (Int) -> Unit = {},
    onRemoveFromQueue: (Int) -> Unit = {},
    onClearQueue: () -> Unit = {},
    autoplayEnabled: Boolean = false,
    onToggleAutoplay: () -> Unit = {},
    onOpenAlbum: (Song) -> Unit = {},
    onOpenArtist: (browseId: String?, name: String) -> Unit = { _, _ -> },
    onToggleVideoMode: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val song = playback.currentTrack ?: return
    Box(modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            NowPlayingScreen(
                song = song,
                isPlaying = playback.isPlaying,
                isLoading = playback.isBuffering,
                position = playbackPosition,
                durationMs = playback.durationMs,
                audioVersionSwitching = false,
                qualityUpgraded = false,
                queue = playback.queue,
                queueIndex = playback.queueIndex,
                hasPrevious = playback.queueIndex > 0,
                hasNext = playback.queueIndex < playback.queue.lastIndex,
                repeatMode = when (playback.repeatMode) {
                    DesktopRepeatMode.OFF -> RepeatModes.OFF
                    DesktopRepeatMode.ONE -> RepeatModes.ONE
                    else -> RepeatModes.ALL
                },
                shuffleEnabled = playback.shuffleEnabled,
                autoplayEnabled = autoplayEnabled,
                signedIn = false,
                accountName = null,
                likeStatus = if (isLiked) LikeStatus.LIKE else LikeStatus.INDIFFERENT,
                onToggleLike = { onToggleLike(song) },
                onPlayPause = onTogglePlayPause,
                onNext = onNext,
                onPrevious = onPrev,
                previousRestarts = { playback.positionMs > 3000 },
                currentPlaybackSong = { playback.currentTrack },
                onBlockedControl = {},
                onSeek = onSeek,
                onSeekFraction = { f -> onSeek((f * playback.durationMs).toLong()) },
                onToggleShuffle = onToggleShuffle,
                onCycleRepeat = onCycleRepeat,
                onToggleAutoplay = onToggleAutoplay,
                onJumpTo = onJumpTo,
                onRemoveFromQueue = onRemoveFromQueue,
                onMoveInQueue = { _, _ -> },
                onClearQueue = onClearQueue,
                onOpenMenu = {},
                onOpenAlbum = { onOpenAlbum(song) },
                onOpenArtist = onOpenArtist,
                onOpenPlaybackSource = onClose,
                onListenTogether = {},
                lyrics = lyrics.lines.takeIf { it.isNotEmpty() },
                lyricsSource = lyrics.source,
                lyricsProviderStates = emptyMap(),
                onSelectLyricsProvider = {},
                lyricsUnavailable = !lyrics.loading && lyrics.lines.isEmpty(),
                lyricsOffsetOpen = false,
                onDismissLyricsOffset = {},
                windowWidth = maxWidth,
                windowHeight = maxHeight,
            )
        }
        // Video / Audio choice, the Android player's own choice hosted on
        // desktop: offered only once the stream itself has confirmed a real
        // video (resolved when the track started), so a catalogue track whose
        // "video" is its cover held still never shows a switch that loads
        // forever. Still only where libmpv exists.
        val pictures by MpvVideoCore.pictures.collectAsState()
        LaunchedEffect(song.videoId) {
            if (DesktopPlayerHost.musicVideoSupported) MpvVideoCore.hasPicture(song.videoId)
        }
        if (pictures[song.videoId] == true && DesktopPlayerHost.musicVideoSupported) {
            Row(
                Modifier.align(Alignment.TopStart).padding(16.dp).height(36.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (playback.videoMode) Color(0x33D8C3A5) else Color(0x66000000))
                    .clickable(onClick = onToggleVideoMode)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (playback.videoMode) Icons.Rounded.Movie else Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = if (playback.videoMode) Color(0xFFD8C3A5) else Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (playback.videoMode) "Video" else "Audio",
                    color = if (playback.videoMode) Color(0xFFD8C3A5) else Color.White,
                    fontSize = 13.sp,
                )
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(16.dp).size(36.dp).clip(CircleShape)
                .background(Color(0x66000000)).clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Close", tint = Color.White) }
    }
}
