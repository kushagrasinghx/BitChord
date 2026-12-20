package com.music.wavr.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.playback.PlaybackPosition
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.music.wavr.desktop.player.DesktopPlaybackState
import com.music.wavr.desktop.state.WavrAppState
import com.music.wavr.desktop.state.WavrTab
import com.music.wavr.desktop.state.WavrUiState
import com.music.wavr.desktop.theme.WavrTheme
import com.music.wavr.desktop.theme.WavrThemeTokens
import kotlinx.coroutines.delay

@Composable
fun WavrDesktopApp(
    appState: WavrAppState,
    useHazeBlur: Boolean = true,
    onExitApp: () -> Unit = {},
) {
    val ui by appState.ui.collectAsState()
    ExtrasHost.app = appState
    ExtrasHost.tasteOn = ui.settings.extras.tasteEnabled
    ExtrasHost.togetherOn = ui.settings.extras.togetherEnabled
    val playback by appState.player.state.collectAsState()
    val updateState by appState.updates.state.collectAsState()
    val updateDismissed by appState.updateDismissed.collectAsState()

    LaunchedEffect(ui.toastMessage) {
        if (ui.toastMessage != null) {
            delay(2600)
            appState.clearToast()
        }
    }

    val lyricsThemeId by appState.lyricsThemeId.collectAsState()
    val lyricsTheme = remember(lyricsThemeId) { com.music.wavr.desktop.theme.LyricsThemeFonts.resolve(lyricsThemeId) }

    WavrDesktopRoot(
        handoffReceiver = appState.handoffReceiver,
        lyricsTheme = lyricsTheme,
        ui = ui,
        playback = playback,
        playbackPosition = appState.player.playbackPosition,
        useHazeBlur = useHazeBlur,
        isLiked = appState::isLiked,
        isAlbumSaved = appState::isAlbumSaved,
        onBack = appState::closeDetail,
        onToggleTheme = appState::toggleTheme,
        onSelectTab = appState::selectTab,
        onSelectLibrarySegment = appState::setLibrarySegment,
        onLibrarySearchChange = appState::setLibrarySearchQuery,
        onCycleLibrarySort = appState::cycleLibrarySort,
        onCycleGridDensity = appState::cycleLibraryGridDensity,
        onSelectCoverflow = appState::selectCoverflowIndex,
        onStepCoverflow = appState::stepCoverflow,
        onPlayCoverflow = appState::playCoverflowAlbum,
        onOpenSavedAlbum = appState::openSavedAlbum,
        onOpenSavedPlaylist = appState::openSavedPlaylist,
        onOpenShelfItem = appState::openShelfItem,
        onRefreshHome = appState::refreshHome,
        onSearchQueryChange = appState::onSearchQueryChanged,
        onSubmitSearch = { appState.submitSearch() },
        onSubmitGlobalSearch = { q -> appState.submitSearch(q) },
        onSelectSearchFilter = appState::setSearchFilter,
        onOpenBrowseItem = appState::openBrowseItem,
        onPlaySingle = appState.player::playSingle,
        onPlayTracks = appState.player::playTracks,
        onToggleLike = appState::toggleLike,
        onToggleSaveAlbum = appState::toggleSaveAlbum,
        onAddToQueue = { song ->
            appState.player.addToQueue(song)
            appState.showToast("Added '${song.title}' to queue")
        },
        onTogglePlayPause = appState.player::togglePlayPause,
        onNext = appState.player::next,
        onPrev = appState.player::previous,
        onSeek = appState.player::seekTo,
        onToggleShuffle = appState.player::toggleShuffle,
        onCycleRepeat = appState.player::cycleRepeatMode,
        onToggleVideoMode = appState.player::toggleVideoMode,
        onToggleMute = appState.player::toggleMute,
        onVolumeChange = appState::setVolume,
        onSetShowNowPlaying = appState::setShowNowPlaying,
        onToggleQueueDrawer = appState::toggleQueueDrawer,
        onSelectQueueIndex = appState.player::jumpToQueueIndex,
        onRemoveQueueIndex = appState.player::removeFromQueue,
        onClearQueue = appState.player::clearQueue,
        onOpenSongAlbum = appState::openSongAlbum,
        onOpenSongArtist = appState::openSongArtist,
        onSpotifyUrlChange = appState::onSpotifyUrlChanged,
        onStartSpotifyImport = appState::startSpotifyImport,
        onSaveSpotifyPlaylist = appState::saveImportedSpotifyPlaylist,
        onSelectTheme = appState::setTheme,
        lyricsThemeId = lyricsThemeId,
        onSelectLyricsTheme = appState::setLyricsTheme,
        onSelectQuality = appState::setAudioQuality,
        onMpvPathChange = appState::setCustomMpvPath,
        onRedetectMpv = { appState.player.refreshMpvStatus(ui.settings.mpvCustomPath) },
        onToggleGapless = appState::setGapless,
        onToggleAutoplay = appState::setAutoplay,
        onToggleHideAiSongs = appState::setHideAiSongs,
        onToggleAnimatedArtwork = appState::setAnimatedArtwork,
        onToggleAutomix = appState::setAutomix,
        onToggleAutomixArt = appState::setAutomixArtTransition,
        onToggleAutomixMiniArt = appState::setAutomixMiniArtTransition,
        onSetAutomixPerformance = appState::setAutomixPerformanceMode,
        updateStatus = updateStatusText(updateState, appState.updates.runningVersion),
        onCheckUpdates = appState::checkForUpdates,
        updateState = updateState,
        onDownloadUpdate = appState::startUpdateDownload,
        onInstallUpdate = { ready -> appState.installUpdate(ready, onExitApp) },
    )

    // "Update available" prompt; driven by the silent launch check and by
    // the Settings "Check for updates" button. Wrapped in WavrTheme: a
    // Dialog composes outside the root's theme scope and would otherwise
    // fall back to the default (dark) tokens in Bone mode.
    if (!updateDismissed) {
        WavrTheme(mode = ui.settings.theme) {
            UpdateDialog(
                state = updateState,
                runningVersion = appState.updates.runningVersion,
                onDownload = appState::startUpdateDownload,
                onInstall = { ready -> appState.installUpdate(ready, onExitApp) },
                onDismiss = appState::dismissUpdatePrompt,
            )
        }
    }
}

@Composable
fun WavrDesktopRoot(
    handoffReceiver: com.music.wavr.desktop.party.HandoffReceiver? = null,
    lyricsTheme: com.music.bitchord.ui.player.LyricsThemeSpec = com.music.bitchord.ui.player.LyricsThemeSpec.DEFAULT,
    ui: WavrUiState,
    playback: DesktopPlaybackState,
    playbackPosition: PlaybackPosition,
    useHazeBlur: Boolean = true,
    isLiked: (String) -> Boolean = { false },
    isAlbumSaved: (String) -> Boolean = { false },
    updateStatus: String = "",
    onCheckUpdates: () -> Unit = {},
    updateState: com.music.wavr.desktop.update.UpdateState = com.music.wavr.desktop.update.UpdateState.Idle,
    onDownloadUpdate: (com.music.wavr.desktop.update.DesktopUpdate) -> Unit = {},
    onInstallUpdate: (com.music.wavr.desktop.update.UpdateState.ReadyToInstall) -> Unit = {},
    onBack: () -> Unit = {},
    onToggleTheme: () -> Unit = {},
    onSelectTab: (WavrTab) -> Unit = {},
    onSelectLibrarySegment: (com.music.wavr.desktop.state.LibrarySegment) -> Unit = {},
    onLibrarySearchChange: (String) -> Unit = {},
    onCycleLibrarySort: () -> Unit = {},
    onCycleGridDensity: () -> Unit = {},
    onSelectCoverflow: (Int) -> Unit = {},
    onStepCoverflow: (Int) -> Unit = {},
    onPlayCoverflow: (com.music.wavr.desktop.storage.SavedAlbum) -> Unit = {},
    onOpenSavedAlbum: (com.music.wavr.desktop.storage.SavedAlbum) -> Unit = {},
    onOpenSavedPlaylist: (com.music.wavr.desktop.storage.SavedPlaylist) -> Unit = {},
    onOpenShelfItem: (com.music.bitchord.data.model.ShelfItem) -> Unit = {},
    onRefreshHome: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onSubmitSearch: () -> Unit = {},
    onSubmitGlobalSearch: (String) -> Unit = {},
    onSelectSearchFilter: (com.music.bitchord.data.model.SearchFilter) -> Unit = {},
    onOpenBrowseItem: (com.music.bitchord.data.model.BrowseItem) -> Unit = {},
    onPlaySingle: (com.music.bitchord.data.model.Song) -> Unit = {},
    onPlayTracks: (List<com.music.bitchord.data.model.Song>, Int) -> Unit = { _, _ -> },
    onToggleLike: (com.music.bitchord.data.model.Song) -> Unit = {},
    onToggleSaveAlbum: (com.music.bitchord.data.model.DetailPage) -> Unit = {},
    onAddToQueue: (com.music.bitchord.data.model.Song) -> Unit = {},
    onTogglePlayPause: () -> Unit = {},
    onNext: () -> Unit = {},
    onPrev: () -> Unit = {},
    onSeek: (Long) -> Unit = {},
    onToggleShuffle: () -> Unit = {},
    onCycleRepeat: () -> Unit = {},
    onToggleVideoMode: () -> Unit = {},
    onToggleMute: () -> Unit = {},
    onVolumeChange: (Int) -> Unit = {},
    onSetShowNowPlaying: (Boolean) -> Unit = {},
    onToggleQueueDrawer: () -> Unit = {},
    onSelectQueueIndex: (Int) -> Unit = {},
    onRemoveQueueIndex: (Int) -> Unit = {},
    onClearQueue: () -> Unit = {},
    onOpenSongAlbum: (com.music.bitchord.data.model.Song) -> Unit = {},
    onOpenSongArtist: (String?, String) -> Unit = { _, _ -> },
    onSpotifyUrlChange: (String) -> Unit = {},
    onStartSpotifyImport: () -> Unit = {},
    onSaveSpotifyPlaylist: (Boolean) -> Unit = {},
    onSelectTheme: (com.music.wavr.desktop.storage.WavrThemeMode) -> Unit = {},
    lyricsThemeId: String? = null,
    onSelectLyricsTheme: (String?) -> Unit = {},
    onSelectQuality: (Int) -> Unit = {},
    onMpvPathChange: (String) -> Unit = {},
    onRedetectMpv: () -> Unit = {},
    onToggleGapless: (Boolean) -> Unit = {},
    onToggleAutoplay: (Boolean) -> Unit = {},
    onToggleHideAiSongs: (Boolean) -> Unit = {},
    onToggleAnimatedArtwork: (Boolean) -> Unit = {},
    onToggleAutomix: (Boolean) -> Unit = {},
    onToggleAutomixArt: (Boolean) -> Unit = {},
    onToggleAutomixMiniArt: (Boolean) -> Unit = {},
    onSetAutomixPerformance: (String) -> Unit = {},
) {
    WavrTheme(mode = ui.settings.theme) {
        val colors = WavrThemeTokens.colors
        val hazeState = remember { HazeState() }

        androidx.compose.runtime.CompositionLocalProvider(
            com.music.bitchord.ui.player.LocalLyricsTheme provides lyricsTheme,
        ) {

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                // Glass look: a soft warm colour wash behind the translucent
                // panels (what the frosted surfaces show through).
                .background(
                    androidx.compose.ui.graphics.Brush.radialGradient(
                        colors = listOf(
                            colors.accent.copy(alpha = if (colors.isDark) 0.26f else 0.62f),
                            androidx.compose.ui.graphics.Color.Transparent,
                        ),
                        center = androidx.compose.ui.geometry.Offset(300f, 120f),
                        radius = 1100f,
                    ),
                )
                .background(
                    androidx.compose.ui.graphics.Brush.radialGradient(
                        colors = listOf(
                            colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.50f),
                            androidx.compose.ui.graphics.Color.Transparent,
                        ),
                        center = androidx.compose.ui.geometry.Offset(1400f, 900f),
                        radius = 1200f,
                    ),
                ),
        ) {
            // Desktop-native shell: left sidebar + content column under a glass player bar
            Row(modifier = Modifier.fillMaxSize()) {
                WavrSidebar(
                    activeTab = ui.activeTab,
                    librarySegment = ui.librarySegment,
                    onSelectTab = onSelectTab,
                    onSelectLibrarySegment = onSelectLibrarySegment,
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.divider),
                )
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        WavrContentTopBar(
                            title = if (ui.detailPage != null) "" else when (ui.activeTab) {
                                WavrTab.HOME -> "Home"
                                WavrTab.LIBRARY -> "Library"
                                WavrTab.SEARCH -> "Search"
                                WavrTab.RECEIVE -> "Receive from Phone"
                                WavrTab.SPOTIFY -> "Spotify Import"
                                WavrTab.SETTINGS -> "Settings"
                                WavrTab.TASTE -> "Taste Evaluation"
                                WavrTab.TOGETHER -> "Listen Together"
                            },
                            showBack = ui.detailPage != null,
                            onBack = onBack,
                            onToggleTheme = onToggleTheme,
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (useHazeBlur) Modifier.hazeSource(hazeState) else Modifier),
                        ) {
                    val detail = ui.detailPage
                    if (detail != null) {
                        DetailScreen(
                            detail = detail,
                            currentVideoId = playback.currentTrack?.videoId,
                            isSaved = isAlbumSaved(detail.browseId),
                            isLiked = isLiked,
                            onPlayTracks = onPlayTracks,
                            onToggleSave = { onToggleSaveAlbum(detail) },
                            onToggleLike = onToggleLike,
                            onAddToQueue = onAddToQueue,
                        )
                    } else {
                        when (ui.activeTab) {
                            WavrTab.HOME -> HomeScreen(
                                ui = ui,
                                playback = playback,
                                onSelectCoverflow = onSelectCoverflow,
                                onStepCoverflow = onStepCoverflow,
                                onPlayCoverflow = onPlayCoverflow,
                                onOpenAlbum = onOpenSavedAlbum,
                                onOpenShelfItem = onOpenShelfItem,
                                onOpenSpotifyImport = { onSelectTab(WavrTab.SPOTIFY) },
                                onRefresh = onRefreshHome,
                            )

                            WavrTab.LIBRARY -> LibraryScreen(
                                ui = ui,
                                onSelectSegment = onSelectLibrarySegment,
                                onSearchQueryChange = onLibrarySearchChange,
                                onSubmitGlobalSearch = onSubmitGlobalSearch,
                                onCycleSort = onCycleLibrarySort,
                                onCycleGridDensity = onCycleGridDensity,
                                onOpenAlbum = onOpenSavedAlbum,
                                onPlayAlbum = onPlayCoverflow,
                                onOpenPlaylist = onOpenSavedPlaylist,
                                onPlayLikedSongs = { songs ->
                                    if (songs.isNotEmpty()) onPlayTracks(songs, 0)
                                },
                            )

                            WavrTab.SEARCH -> SearchScreen(
                                ui = ui,
                                isLiked = isLiked,
                                onQueryChange = onSearchQueryChange,
                                onSubmit = onSubmitSearch,
                                onSelectFilter = onSelectSearchFilter,
                                onPlaySong = onPlaySingle,
                                onOpenBrowse = onOpenBrowseItem,
                                onToggleLike = onToggleLike,
                                onAddToQueue = onAddToQueue,
                            )

                            WavrTab.RECEIVE -> handoffReceiver?.let { ReceiveScreen(receiver = it) }

                            WavrTab.SPOTIFY -> SpotifyImportScreen(
                                state = ui.spotifyImport,
                                onUrlChange = onSpotifyUrlChange,
                                onStartImport = onStartSpotifyImport,
                                onSavePlaylist = onSaveSpotifyPlaylist,
                            )

                            WavrTab.TASTE -> TasteScreen()

                            WavrTab.TOGETHER -> TogetherScreen()

                            WavrTab.SETTINGS -> SettingsScreen(
                                settings = ui.settings,
                                mpvStatus = playback.mpvStatus,
                                updateStatus = updateStatus,
                                onCheckUpdates = onCheckUpdates,
                                updateState = updateState,
                                onDownloadUpdate = onDownloadUpdate,
                                onInstallUpdate = onInstallUpdate,
                                onSelectTheme = onSelectTheme,
                                lyricsThemeId = lyricsThemeId,
                                onSelectLyricsTheme = onSelectLyricsTheme,
                                onSelectQuality = onSelectQuality,
                                onMpvPathChange = onMpvPathChange,
                                onRedetectMpv = onRedetectMpv,
                                onToggleGapless = onToggleGapless,
                                onToggleAutoplay = onToggleAutoplay,
                                onToggleHideAiSongs = onToggleHideAiSongs,
                                onToggleAnimatedArtwork = onToggleAnimatedArtwork,
                                onToggleAutomix = onToggleAutomix,
                                onToggleAutomixArt = onToggleAutomixArt,
                                onToggleAutomixMiniArt = onToggleAutomixMiniArt,
                                onSetAutomixPerformance = onSetAutomixPerformance,
                            )
                        }
                    }
                }
                }

                WavrPlayerBar(
                    playback = playback,
                    isLiked = playback.currentTrack?.videoId?.let(isLiked) ?: false,
                    onToggleNowPlaying = { onSetShowNowPlaying(!ui.showNowPlaying) },
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                    onPrev = onPrev,
                    onSeek = onSeek,
                    onToggleShuffle = onToggleShuffle,
                    onCycleRepeat = onCycleRepeat,
                    onToggleLike = { playback.currentTrack?.let(onToggleLike) },
                    onToggleMute = onToggleMute,
                    onVolumeChange = onVolumeChange,
                    onToggleQueue = onToggleQueueDrawer,
                    hazeState = hazeState,
                    useHazeBlur = useHazeBlur,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

            // Full-window Now Playing + Word-Synced Lyrics Overlay
            AnimatedVisibility(
                visible = ui.showNowPlaying,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                AndroidNowPlayingOverlay(
                    playback = playback,
                    playbackPosition = playbackPosition,
                    lyrics = ui.lyrics,
                    isLiked = playback.currentTrack?.videoId?.let(isLiked) ?: false,
                    onClose = { onSetShowNowPlaying(false) },
                    onToggleLike = onToggleLike,
                    onTogglePlayPause = onTogglePlayPause,
                    onPrev = onPrev,
                    onNext = onNext,
                    onSeek = onSeek,
                    onToggleShuffle = onToggleShuffle,
                    onCycleRepeat = onCycleRepeat,
                    onJumpTo = onSelectQueueIndex,
                    onRemoveFromQueue = onRemoveQueueIndex,
                    onClearQueue = onClearQueue,
                    autoplayEnabled = ui.settings.autoplayEnabled,
                    onToggleAutoplay = { onToggleAutoplay(!ui.settings.autoplayEnabled) },
                    onOpenAlbum = onOpenSongAlbum,
                    onOpenArtist = onOpenSongArtist,
                    onToggleVideoMode = onToggleVideoMode,
                    
                )
            }

            // Queue Side Drawer
            AnimatedVisibility(
                visible = ui.showQueueDrawer,
                enter = slideInHorizontally { it } + fadeIn(),
                exit = slideOutHorizontally { it } + fadeOut(),
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                QueueDrawer(
                    playback = playback,
                    onClose = onToggleQueueDrawer,
                    onSelectIndex = onSelectQueueIndex,
                    onRemoveIndex = onRemoveQueueIndex,
                    onClearQueue = onClearQueue,
                )
            }

            // Toast notification pill
            ui.toastMessage?.let { msg ->
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 70.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated)
                        .border(1.dp, colors.glassBorder, CircleShape)
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Text(msg, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary)
                }
            }
        }
        }
    }
}
