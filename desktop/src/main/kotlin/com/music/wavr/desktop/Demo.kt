package com.music.wavr.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.listentogether.PartyMember
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.*
import com.music.bitchord.playback.AutoMixVisualState
import com.music.bitchord.ui.player.*
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private fun <T> sf(v: T): MutableStateFlow<T> = MutableStateFlow(v)

class DemoSettings : PlayerSettingsSource {
    override val animatedCanvas = sf(false)
    override val audioQualityCellular = sf(AudioQuality.entries.last())
    override val audioQualityWifi = sf(AudioQuality.entries.last())
    override val canvasOverCellular = sf(false)
    override val fullBleedArtwork = sf(false)
    override val showTotalDuration = sf(false)
    override val hideSongStatus = sf(false)
    override val hideLyricsPreview = sf(false)
    override val showQueueHistory = sf(false)
    override val hideVolumeBar = sf(false)
    override val hideStatusBar = sf(false)
    override val lastPlayerScreen = sf(LastPlayerScreen.MAIN)
    override val playerTheme = sf(PlayerTheme.DEFAULT)
    override val lyricsBlur = sf(true)
    override val lyricsOffsetMs = sf(0)
    override val lyricsSourceOrder = sf(LyricsSource.entries.toList())
    override val meteredConnection = sf<Boolean?>(false)
    override val streamCeilingOverride = sf<AudioQuality?>(null)
    override val preferUsbDac = sf(false)
    override val disableSpotifyCanvas = sf(true)
    override val prioritizeSpotifyCanvas = sf(false)
    override val reduceAnimation = sf(false)
    override val reduceDynamicBlur = sf(false)
    override val disableBlendEffects = sf(false)
    override val showNerdStats = sf(false)
    override val showBestPart = sf(false)
    override val showListenTogetherButton = sf(false)
    override val smartAnalysis = sf(SmartAnalysis())
    override val automixDetail = sf<String?>(null)
    override val smartFadeEnabled = sf(false)
    override val smartMixInProgress = sf(false)
    override val smartMixBlend = sf<MixBlend?>(null)
    override val smartMixView = sf<MixTransitionView?>(null)
    override val smartMixProgress = sf(0f)
    override val smartMixPreview = sf<MixTransitionView?>(null)
    override val smartTransitionWindow = sf<TransitionWindow?>(null)
    override val spotifyCanvasAutoHide = sf(false)
    override val syncedLyrics = sf(true)
    override val translationLanguage = sf("en")
    override val versionAlignmentInProgress = sf(false)
    override fun setLastPlayerScreen(value: LastPlayerScreen) { lastPlayerScreen.value = value }
    override fun setLyricsOffsetMs(value: Int) { lyricsOffsetMs.value = value }
    override fun setMixViewOpen(open: Boolean) {}
}

class DemoHost : PlayerHost {
    override val settings: PlayerSettingsSource = DemoSettings()
    override fun cachedCanvas(song: Song): CanvasArtwork? = null
    override suspend fun canvasFor(song: Song): CanvasArtwork? = null
    @Composable override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) {}
    @Composable override fun rememberRemoteArtworkUrl(song: Song?): String? = song?.thumbnailUrl
    override val volume = object : SystemVolume {
        override val level = sf(0.6f)
        override fun set(level: Float) { this.level.value = level }
        override fun refresh() {}
    }
    @Composable override fun rememberAudioOutputs(): List<AudioOutputDevice> =
        listOf(AudioOutputDevice(0, "This computer", AudioOutputKind.PHONE, true))
    @Composable override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = onOpen
    override fun selectAudioOutput(id: Int?) {}
    override val outputFormat = sf(OutputFormatUi())
    override val party = sf(PartyUi())
    override suspend fun translateLyrics(trackId: String, lines: List<LyricLine>, targetLanguageTag: String) = LyricsTranslationResult.Unavailable
    override suspend fun romanizeLyrics(trackId: String, lines: List<LyricLine>, targetLanguageTag: String) = LyricsRomanizationResult.Unavailable
    override fun showMessage(message: String) {}
    @Composable override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit) {}
}
