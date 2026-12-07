package com.music.bitchord.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Interface representing any vocal removal engine that can be controlled
 * by [KaraokeController].
 */
interface KaraokeVocalProcessor {
    var removalPercentage: Float
    fun setInstrumentalStem(interleaved: FloatArray?, sampleRate: Int, startSeconds: Double = 0.0)
    fun onTrackChanged()
}

/**
 * Immutable UI state snapshot for the karaoke feature.
 */
data class KaraokeUiState(
    /** Whether the karaoke overlay panel is currently visible. */
    val isOverlayVisible: Boolean = false,

    /** Whether vocal removal is actively processing (percentage > 0). */
    val isActive: Boolean = false,

    /** Current vocal removal percentage: 0.0 (off) to 1.0 (full removal). */
    val removalPercentage: Float = 0f,
    val separationProgress: Float? = null,
    val separationMessage: String? = null,
    val aiSeparationReady: Boolean = false,
)

/**
 * Global singleton controller for karaoke mode.
 * Accessible from both :app (playback engine) and :sharedUi (NowPlayingScreen).
 */
object KaraokeController {
    private val processors = CopyOnWriteArrayList<KaraokeVocalProcessor>()
    private val _uiState = MutableStateFlow(KaraokeUiState())
    @Volatile private var separationHandler: (() -> Unit)? = null
    @Volatile private var separationRequested = false
    @Volatile private var requestedPercentage = 0f

    /** Observable UI state for Compose. */
    val uiState: StateFlow<KaraokeUiState> = _uiState.asStateFlow()

    /** Whether the karaoke overlay is currently shown. */
    val isOverlayVisible: Boolean get() = _uiState.value.isOverlayVisible

    /** Current vocal removal percentage (0.0–1.0). */
    val removalPercentage: Float get() = _uiState.value.removalPercentage

    /** Register a processor from a newly created DspChain. */
    fun registerProcessor(processor: KaraokeVocalProcessor) {
        if (!processors.contains(processor)) {
            processor.removalPercentage = _uiState.value.removalPercentage
            processors.add(processor)
        }
    }

    /** Unregister a processor when DspChain is released. */
    fun unregisterProcessor(processor: KaraokeVocalProcessor) {
        processors.remove(processor)
    }

    /**
     * Toggle the karaoke overlay visibility. When closing, the vocal removal
     * level is preserved (the user can re-open and it stays where they left it).
     */
    fun toggleOverlay() {
        _uiState.value = _uiState.value.copy(
            isOverlayVisible = !_uiState.value.isOverlayVisible,
        )
    }

    /** Show or hide the karaoke overlay explicitly. */
    fun setOverlayVisible(visible: Boolean) {
        _uiState.value = _uiState.value.copy(isOverlayVisible = visible)
    }

    /**
     * Set the vocal removal percentage (0.0 = full vocals, 1.0 = full removal).
     * Updates all active DSP processors immediately and emits new UI state.
     */
    fun setVocalRemoval(percentage: Float) {
        val clamped = percentage.coerceIn(0f, 1f)
        requestedPercentage = clamped
        for (p in processors) {
            p.removalPercentage = clamped
        }
        if (clamped > 0.001f && !_uiState.value.aiSeparationReady) {
            _uiState.value = _uiState.value.copy(
                removalPercentage = clamped,
                isActive = true,
                separationProgress = _uiState.value.separationProgress ?: 0f,
                separationMessage = _uiState.value.separationMessage ?: "Preparing AI instrumental…",
            )
            if (!separationRequested) {
                val handler = separationHandler
                if (handler != null) {
                    separationRequested = true
                    handler.invoke()
                }
            }
            return
        }
        _uiState.value = _uiState.value.copy(
            removalPercentage = clamped,
            isActive = clamped > 0.001f,
        )
    }

    /** Installs the playback service's background AI-separation action. */
    fun setSeparationHandler(handler: (() -> Unit)?) {
        separationHandler = handler
        if (handler != null && requestedPercentage > 0.001f &&
            !_uiState.value.aiSeparationReady && !separationRequested
        ) {
            separationRequested = true
            handler.invoke()
        }
    }

    /** Publishes worker progress without exposing model/runtime details to the UI. */
    fun setSeparationProgress(progress: Float, message: String = "Separating vocals…") {
        _uiState.value = _uiState.value.copy(
            separationProgress = progress.coerceIn(0f, 1f),
            separationMessage = message,
        )
    }

    /** Publishes a recoverable processing failure; the user can retry by moving the slider. */
    fun setSeparationFailure(message: String) {
        separationRequested = false
        _uiState.value = _uiState.value.copy(
            separationProgress = null,
            separationMessage = message,
            aiSeparationReady = false,
        )
    }

    /** Installs the model-rendered instrumental stem for the active song. */
    fun installInstrumentalStem(interleaved: FloatArray, sampleRate: Int, startSeconds: Double) {
        for (processor in processors) processor.setInstrumentalStem(interleaved, sampleRate, startSeconds)
        separationRequested = false
        for (processor in processors) processor.removalPercentage = requestedPercentage
        _uiState.value = _uiState.value.copy(
            removalPercentage = requestedPercentage,
            isActive = requestedPercentage > 0.001f,
            separationProgress = 1f,
            separationMessage = "AI instrumental ready",
            aiSeparationReady = true,
        )
    }

    /** Disable karaoke completely: reset slider to 0 and close overlay. */
    fun disable() {
        for (p in processors) {
            p.removalPercentage = 0f
        }
        requestedPercentage = 0f
        separationRequested = false
        _uiState.value = KaraokeUiState()
    }

    /** Reset DSP filters on track change while keeping user's percentage. */
    fun onTrackChanged() {
        for (p in processors) {
            p.removalPercentage = 0f
            p.setInstrumentalStem(null, 0, 0.0)
            p.onTrackChanged()
        }
        requestedPercentage = 0f
        separationRequested = false
        _uiState.value = _uiState.value.copy(
            removalPercentage = 0f,
            isActive = false,
            aiSeparationReady = false,
            separationProgress = null,
            separationMessage = null,
        )
    }
}

/**
 * Adapter class for backwards compatibility if referenced per-player.
 */
class KaraokeState(
    private val processor: KaraokeVocalProcessor,
) {
    init {
        KaraokeController.registerProcessor(processor)
    }

    val uiState: StateFlow<KaraokeUiState> get() = KaraokeController.uiState
    val isOverlayVisible: Boolean get() = KaraokeController.isOverlayVisible
    val removalPercentage: Float get() = KaraokeController.removalPercentage

    fun toggleOverlay() = KaraokeController.toggleOverlay()
    fun setOverlayVisible(visible: Boolean) = KaraokeController.setOverlayVisible(visible)
    fun setVocalRemoval(percentage: Float) = KaraokeController.setVocalRemoval(percentage)
    fun disable() = KaraokeController.disable()
    fun onTrackChanged() = KaraokeController.onTrackChanged()
}
