package com.music.bitchord.ui.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * State for an individual earbud audio deck.
 */
data class EarbudDeck(
    val title: String = "No track selected",
    val artist: String = "Tap Choose Track",
    val channelLabel: String = "L",
    val uriString: String? = null,
    val isPlaying: Boolean = true,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false,
    val durationMs: Long = 0L,
)

/**
 * State of the Split Earbud Dual-Audio system.
 */
data class SplitAudioState(
    val enabled: Boolean = false,
    val leftDeck: EarbudDeck = EarbudDeck(
        title = "Left Earbud",
        artist = "Select track for Left ear",
        channelLabel = "L",
        isPlaying = true,
        volume = 1.0f
    ),
    val rightDeck: EarbudDeck = EarbudDeck(
        title = "Right Earbud",
        artist = "Select track for Right ear",
        channelLabel = "R",
        isPlaying = true,
        volume = 1.0f
    ),
    /** Balance offset: -1.0f (Full Left) .. 0.0f (Center) .. +1.0f (Full Right) */
    val balance: Float = 0.0f,
    /** Acoustic comfort bleed: 0.0f (Strict isolation) .. 0.25f (Soft cross-bleed) */
    val comfortBleed: Float = 0.0f,
    /** Whether adjusting left volume also tracks right volume */
    val volumeSync: Boolean = false,
    /** Whether channels are currently swapped (R in Left, L in Right) */
    val swapped: Boolean = false,
)

/**
 * Singleton manager controlling dual-channel earbud playback matrix.
 * Safe for concurrent access across UI and real-time audio threads.
 */
object HemuSplitAudioManager {
    private val _state = MutableStateFlow(SplitAudioState())
    val state: StateFlow<SplitAudioState> = _state.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(enabled = enabled) }
    }

    fun toggleEnabled() {
        _state.update { it.copy(enabled = !it.enabled) }
    }

    fun updateLeftSong(title: String, artist: String, uri: String, duration: Long) {
        _state.update {
            it.copy(
                leftDeck = it.leftDeck.copy(
                    title = title,
                    artist = artist,
                    uriString = uri,
                    durationMs = duration,
                    isPlaying = true
                )
            )
        }
    }

    fun updateRightSong(title: String, artist: String, uri: String, duration: Long) {
        _state.update {
            it.copy(
                rightDeck = it.rightDeck.copy(
                    title = title,
                    artist = artist,
                    uriString = uri,
                    durationMs = duration,
                    isPlaying = true
                )
            )
        }
    }

    fun setLeftPlaying(playing: Boolean) {
        _state.update { it.copy(leftDeck = it.leftDeck.copy(isPlaying = playing)) }
    }

    fun setRightPlaying(playing: Boolean) {
        _state.update { it.copy(rightDeck = it.rightDeck.copy(isPlaying = playing)) }
    }

    fun setLeftVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update {
            if (it.volumeSync) {
                it.copy(
                    leftDeck = it.leftDeck.copy(volume = clamped),
                    rightDeck = it.rightDeck.copy(volume = clamped)
                )
            } else {
                it.copy(leftDeck = it.leftDeck.copy(volume = clamped))
            }
        }
    }

    fun setRightVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update {
            if (it.volumeSync) {
                it.copy(
                    leftDeck = it.leftDeck.copy(volume = clamped),
                    rightDeck = it.rightDeck.copy(volume = clamped)
                )
            } else {
                it.copy(rightDeck = it.rightDeck.copy(volume = clamped))
            }
        }
    }

    fun toggleLeftPlaying() {
        _state.update { it.copy(leftDeck = it.leftDeck.copy(isPlaying = !it.leftDeck.isPlaying)) }
    }

    fun toggleRightPlaying() {
        _state.update { it.copy(rightDeck = it.rightDeck.copy(isPlaying = !it.rightDeck.isPlaying)) }
    }

    fun toggleLeftMute() {
        _state.update { it.copy(leftDeck = it.leftDeck.copy(isMuted = !it.leftDeck.isMuted)) }
    }

    fun toggleRightMute() {
        _state.update { it.copy(rightDeck = it.rightDeck.copy(isMuted = !it.rightDeck.isMuted)) }
    }

    fun setBalance(balance: Float) {
        _state.update { it.copy(balance = balance.coerceIn(-1f, 1f)) }
    }

    fun setComfortBleed(bleed: Float) {
        _state.update { it.copy(comfortBleed = bleed.coerceIn(0f, 0.25f)) }
    }

    fun setVolumeSync(sync: Boolean) {
        _state.update { it.copy(volumeSync = sync) }
    }

    fun swapChannels() {
        _state.update {
            it.copy(
                leftDeck = it.rightDeck.copy(channelLabel = "L"),
                rightDeck = it.leftDeck.copy(channelLabel = "R"),
                swapped = !it.swapped
            )
        }
    }

    fun reset() {
        _state.value = SplitAudioState()
    }

    /**
     * Real-time audio channel processing matrix.
     * Takes interleaved stereo samples [L0, R0, L1, R1, ...] and applies
     * independent earbud volume, balance, muting, and comfort acoustic bleed in-place.
     */
    fun processInterleavedStereo(samples: FloatArray, count: Int) {
        val current = _state.value
        if (!current.enabled || count <= 0) return

        val leftVol = if (current.leftDeck.isMuted || !current.leftDeck.isPlaying) 0f else current.leftDeck.volume
        val rightVol = if (current.rightDeck.isMuted || !current.rightDeck.isPlaying) 0f else current.rightDeck.volume

        // Balance factors: -1 (all left) .. 0 (center) .. +1 (all right)
        val leftBal = (1f - current.balance.coerceAtLeast(0f)).coerceIn(0f, 1f)
        val rightBal = (1f + current.balance.coerceAtMost(0f)).coerceIn(0f, 1f)

        val gainL = leftVol * leftBal
        val gainR = rightVol * rightBal
        val bleed = current.comfortBleed

        var i = 0
        while (i + 1 < count) {
            val inL = samples[i]
            val inR = samples[i + 1]

            // Apply independent ear gains
            var outL = inL * gainL
            var outR = inR * gainR

            // Optional comfort bleed (subtle acoustic cross-feed to prevent fatigue)
            if (bleed > 0f) {
                val mixedL = outL + outR * bleed
                val mixedR = outR + outL * bleed
                outL = mixedL
                outR = mixedR
            }

            samples[i] = outL
            samples[i + 1] = outR
            i += 2
        }
    }
}
