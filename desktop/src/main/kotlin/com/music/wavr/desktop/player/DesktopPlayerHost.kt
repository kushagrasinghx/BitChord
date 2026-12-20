package com.music.wavr.desktop.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.LastPlayerScreen
import com.music.bitchord.data.settings.MixBlend
import com.music.bitchord.data.settings.MixTransitionView
import com.music.bitchord.data.settings.PlayerTheme
import com.music.bitchord.data.settings.SmartAnalysis
import com.music.bitchord.data.settings.TransitionWindow
import com.music.bitchord.ui.player.AudioOutputDevice
import com.music.bitchord.ui.player.AutoMixArtworkPreferences
import com.music.bitchord.ui.player.CanvasContentMode
import com.music.bitchord.ui.player.CanvasVideoSpec
import com.music.bitchord.ui.player.LyricsRomanizationResult
import com.music.bitchord.ui.player.LyricsTranslationResult
import com.music.bitchord.ui.player.OutputFormatUi
import com.music.bitchord.ui.player.PartyUi
import com.music.bitchord.ui.player.PlayerHost
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.player.PlayerSettingsSource
import com.music.bitchord.ui.player.SystemVolume
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop [PlayerHost] installed into `:sharedUi`'s [PlayerPlatform] so shared
 * player components such as [com.music.bitchord.ui.player.SyncedLyricsPanel]
 * run natively on macOS, Windows, and Linux.
 */
object DesktopPlayerHost : PlayerHost {
    private val lastScreenFlow = MutableStateFlow(LastPlayerScreen.MAIN)
    private val lyricsOffsetFlow = MutableStateFlow(0)
    private val volumeLevelFlow = MutableStateFlow(0.85f)

    /** Settings -> sharedUi: whether animated artwork (canvas) is looked up. */
    private val animatedCanvasFlow = MutableStateFlow(true)

    /** Engine -> sharedUi: drives the "Mixing" label during a crossfade. */
    private val mixingFlow = MutableStateFlow(false)
    private val artworkPrefsFlow = MutableStateFlow(AutoMixArtworkPreferences())
    private val automixSettingFlow = MutableStateFlow(false)

    fun setAnimatedArtwork(on: Boolean) {
        animatedCanvasFlow.value = on
    }

    fun setMixing(on: Boolean) {
        mixingFlow.value = on
    }

    /** The Automix master switch, for the shared artwork gates. */
    fun setAutomixEnabled(on: Boolean) {
        automixSettingFlow.value = on
    }

    /** The artwork transitions the listener switched on in Automix settings. */
    fun setArtworkTransitions(art: Boolean, mini: Boolean) {
        artworkPrefsFlow.value = artworkPrefsFlow.value.copy(artTransition = art, miniPlayerTransition = mini)
    }

    override val settings: PlayerSettingsSource = object : PlayerSettingsSource {
        override val animatedCanvas: StateFlow<Boolean> = animatedCanvasFlow
        override val audioQualityCellular: StateFlow<AudioQuality> = MutableStateFlow(AudioQuality.HIGH)
        override val audioQualityWifi: StateFlow<AudioQuality> = MutableStateFlow(AudioQuality.HIGH)
        override val canvasOverCellular: StateFlow<Boolean> = MutableStateFlow(false)
        override val fullBleedArtwork: StateFlow<Boolean> = MutableStateFlow(false)
        override val showTotalDuration: StateFlow<Boolean> = MutableStateFlow(true)
        override val hideSongStatus: StateFlow<Boolean> = MutableStateFlow(false)
        override val hideLyricsPreview: StateFlow<Boolean> = MutableStateFlow(false)
        override val showQueueHistory: StateFlow<Boolean> = MutableStateFlow(false)
        override val hideVolumeBar: StateFlow<Boolean> = MutableStateFlow(false)
        override val hideStatusBar: StateFlow<Boolean> = MutableStateFlow(false)
        override val lastPlayerScreen: StateFlow<LastPlayerScreen> = lastScreenFlow
        override val playerTheme: StateFlow<PlayerTheme> = MutableStateFlow(PlayerTheme.SIMPLE)
        override val lyricsBlur: StateFlow<Boolean> = MutableStateFlow(true)
        override val lyricsOffsetMs: StateFlow<Int> = lyricsOffsetFlow
        override val lyricsSourceOrder: StateFlow<List<LyricsSource>> = MutableStateFlow(LyricsSource.entries)
        override val meteredConnection: StateFlow<Boolean?> = MutableStateFlow(false)
        override val streamCeilingOverride: StateFlow<AudioQuality?> = MutableStateFlow(null)
        override val preferUsbDac: StateFlow<Boolean> = MutableStateFlow(false)
        override val disableSpotifyCanvas: StateFlow<Boolean> = MutableStateFlow(true)
        override val prioritizeSpotifyCanvas: StateFlow<Boolean> = MutableStateFlow(false)
        override val reduceAnimation: StateFlow<Boolean> = MutableStateFlow(false)
        override val reduceDynamicBlur: StateFlow<Boolean> = MutableStateFlow(false)
        override val disableBlendEffects: StateFlow<Boolean> = MutableStateFlow(false)
        override val showNerdStats: StateFlow<Boolean> = MutableStateFlow(false)
        override val showBestPart: StateFlow<Boolean> = MutableStateFlow(false)
        override val showListenTogetherButton: StateFlow<Boolean> = MutableStateFlow(false)
        override val smartAnalysis: StateFlow<SmartAnalysis> = MutableStateFlow(SmartAnalysis())
        override val automixDetail: StateFlow<String?> = MutableStateFlow(null)
        override val smartFadeEnabled: StateFlow<Boolean> = automixSettingFlow
        override val autoMixArtwork: StateFlow<AutoMixArtworkPreferences> = artworkPrefsFlow
        override val smartMixInProgress: StateFlow<Boolean> = mixingFlow
        override val smartMixBlend: StateFlow<MixBlend?> = MutableStateFlow(null)
        override val smartMixView: StateFlow<MixTransitionView?> = MutableStateFlow(null)
        override val smartMixProgress: StateFlow<Float> = MutableStateFlow(0f)
        override val smartMixPreview: StateFlow<MixTransitionView?> = MutableStateFlow(null)
        override val smartTransitionWindow: StateFlow<TransitionWindow?> = MutableStateFlow(null)
        override val spotifyCanvasAutoHide: StateFlow<Boolean> = MutableStateFlow(true)
        override val syncedLyrics: StateFlow<Boolean> = MutableStateFlow(true)
        override val translationLanguage: StateFlow<String> = MutableStateFlow("")
        override val versionAlignmentInProgress: StateFlow<Boolean> = MutableStateFlow(false)

        override fun setLastPlayerScreen(value: LastPlayerScreen) {
            lastScreenFlow.value = value
        }

        override fun setLyricsOffsetMs(value: Int) {
            lyricsOffsetFlow.value = value
        }

        override fun setMixViewOpen(open: Boolean) = Unit
    }

    override fun cachedCanvas(song: Song): CanvasArtwork? =
        DesktopCanvasRepository.cached(song)

    override suspend fun canvasFor(song: Song): CanvasArtwork? =
        DesktopCanvasRepository.canvasFor(song)

    /**
     * The animated artwork surface: a dedicated libmpv instance (separate from
     * the music-video core) loops the canvas clip muted and free-running — a
     * canvas has no audio clock to follow. Frames arrive as bitmaps through
     * [MpvVideoCore]'s software render API, exactly like the music video.
     */
    private val canvasCore: MpvVideoCore by lazy { MpvVideoCore() }

    @Composable
    override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) {
        val core = canvasCore
        var frame by remember(spec.canvas.url) { mutableStateOf<ImageBitmap?>(null) }
        var announced by remember(spec.canvas.url) { mutableStateOf(false) }

        LaunchedEffect(spec.canvas.url) {
            announced = false
            spec.onRenderedChanged(false)
            frame = null
            core.loadLooping(spec.canvas.url)
        }

        LaunchedEffect(spec.isPlaying) {
            core.setPaused(!spec.isPlaying)
        }

        BoxWithConstraints(modifier) {
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            LaunchedEffect(w, h) {
                core.setTargetSize(w, h)
            }
            val latest = core.latestFrame.value
            LaunchedEffect(latest) {
                if (latest != null) {
                    frame = latest
                    if (core.streamAspect > 0f) spec.onAspectRatioChanged(core.streamAspect)
                    if (!announced) {
                        announced = true
                        spec.onRenderedChanged(true)
                    }
                }
            }
            frame?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = if (spec.contentMode == CanvasContentMode.CROP) {
                        ContentScale.Crop
                    } else {
                        ContentScale.Fit
                    },
                    alpha = spec.presentationAlpha(),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Composable
    override fun rememberRemoteArtworkUrl(song: Song?): String? = song?.thumbnailUrl

    override val volume: SystemVolume = object : SystemVolume {
        override val level: StateFlow<Float> = volumeLevelFlow
        override fun set(level: Float) {
            volumeLevelFlow.value = level.coerceIn(0f, 1f)
        }
        override fun refresh() = Unit
    }

    @Composable
    override fun rememberAudioOutputs(): List<AudioOutputDevice> = emptyList()

    @Composable
    override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = onOpen

    override fun selectAudioOutput(id: Int?) = Unit

    override val outputFormat: StateFlow<OutputFormatUi> = MutableStateFlow(OutputFormatUi(summary = "mpv audio"))
    override val party: StateFlow<PartyUi> = MutableStateFlow(PartyUi())

    override suspend fun translateLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsTranslationResult = LyricsTranslationResult.Unavailable

    override suspend fun romanizeLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsRomanizationResult = LyricsRomanizationResult.Unavailable

    override fun showMessage(message: String) = Unit

    @Composable
    override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit) = Unit

    // --- Music video (embedded libmpv software render) ----------------------

    private var engineRef: MpvPlayerEngine? = null

    /** Compose-observable mirror of the engine's video-mode flag, so sharedUi
     *  recomposes the moment the listener switches between Video and Audio. */
    private val videoModeVisible = mutableStateOf(false)

    private val videoAspectFlow = MutableStateFlow(16f / 9f)

    /** Wires the playback engine in; called once from the app state. */
    fun attach(engine: MpvPlayerEngine) {
        engineRef = engine
    }

    /** Mirrors [DesktopPlaybackState.videoMode] into Compose state. */
    fun setVideoMode(on: Boolean) {
        videoModeVisible.value = on
    }

    override val musicVideoSupported: Boolean
        get() = videoSupported

    private val videoSupported: Boolean by lazy { MpvVideoCore.supported() }

    override fun showsMusicVideoPicture(videoId: String): Boolean = videoModeVisible.value

    override val musicVideoAspect: StateFlow<Float> = videoAspectFlow

    /**
     * The playing video's picture, rendered by [MpvVideoCore]. Mirrors the
     * Android app's design: the main player keeps the audio, this surface
     * decodes the matching video stream muted and follows the audio clock.
     */
    @Composable
    override fun MusicVideo(
        videoId: String,
        fit: Boolean,
        onRenderedChanged: (Boolean) -> Unit,
        modifier: Modifier,
    ) {
        val engine = engineRef ?: return
        val core = MpvVideoCore.shared
        val playback by engine.state.collectAsState()
        // Keyless on purpose: a reload of the same video keeps its last frame up
        // until the new rendition's first one replaces it, rather than falling
        // back to bare artwork for the length of a resolve. A different video,
        // or a load that fails, clears it.
        var frame by remember { mutableStateOf<ImageBitmap?>(null) }
        var frameFor by remember { mutableStateOf<String?>(null) }
        var announced by remember { mutableStateOf(false) }

        LaunchedEffect(videoId) {
            val reloadingSame = frameFor == videoId && frame != null
            if (!reloadingSame) {
                announced = false
                onRenderedChanged(false)
                frame = null
                frameFor = null
            }
            val local = engine.state.value.currentTrack
                ?.takeIf { it.videoId == videoId }
                ?.localPath
            if (core.load(videoId, local)) {
                core.setPaused(!engine.state.value.isPlaying)
                core.seekToSeconds(engine.state.value.positionMs / 1000.0)
            } else {
                // The reload whose picture never came: drop the kept frame too,
                // rather than freeze an old still over a song that has none.
                announced = false
                onRenderedChanged(false)
                frame = null
                frameFor = null
            }
        }

        LaunchedEffect(playback.isPlaying) {
            core.setPaused(!playback.isPlaying)
        }

        // The clock: audio owns it, the picture is held to it. Every tick the
        // offset is measured and VideoSyncPolicy says what to do about it —
        // nothing when the two agree, a rate nudge when they are close, a seek
        // when they are not, and never a second seek while one is landing.
        // Paused, the picture is put on the exact frame so a scrub shows where
        // it lands. Lyrics read the same audio clock, so a tightly held picture
        // is what keeps the words and the video in step.
        LaunchedEffect(videoId) {
            var lastSeekAt = 0L
            while (true) {
                val state = engine.state.value
                if (core.renderedFrame) {
                    val audio = state.positionMs / 1000.0
                    val drift = core.positionSeconds() - audio
                    val now = System.currentTimeMillis()
                    if (!state.isPlaying) {
                        core.setSpeed(1f)
                        core.setPaused(true)
                        if (VideoSyncPolicy.shouldLandOnFrame(drift, now - lastSeekAt)) {
                            core.seekToSeconds(audio)
                            lastSeekAt = now
                        }
                    } else {
                        core.setPaused(false)
                        when (VideoSyncPolicy.playingAction(drift, now - lastSeekAt, core.buffering())) {
                            VideoSyncPolicy.Action.SEEK -> {
                                core.seekToSeconds(VideoSyncPolicy.seekTarget(audio))
                                lastSeekAt = now
                            }
                            VideoSyncPolicy.Action.NUDGE -> core.setSpeed(VideoSyncPolicy.speedFor(drift))
                            VideoSyncPolicy.Action.HOLD -> core.setSpeed(1f)
                        }
                    }
                }
                kotlinx.coroutines.delay(VideoSyncPolicy.TICK_MS)
            }
        }

        BoxWithConstraints(modifier) {
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            LaunchedEffect(videoId, w, h) {
                core.setTargetSize(w, h)
            }
            val latest = core.latestFrame.value
            LaunchedEffect(latest) {
                if (latest != null) {
                    frame = latest
                    frameFor = videoId
                    if (core.streamAspect > 0f) videoAspectFlow.value = core.streamAspect
                    if (!announced) {
                        announced = true
                        onRenderedChanged(true)
                    }
                }
            }
            frame?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    fun install() {
        PlayerPlatform.install(this)
        com.music.bitchord.ui.AppUi.install(DesktopAppUiHost)
    }
}
