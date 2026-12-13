package com.music.bitchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOffloadPolicyTest {

    @Test
    fun `enables offload only when setting is on and no software dsp or speed override is active`() {
        assertTrue(
            shouldEnableAudioOffload(
                offloadEnabled = true,
                bitPerfectActive = false,
                equalizerEnabled = false,
                spatialAudio = false,
                crossfadeActive = false,
                playbackSpeed = 1f,
                skipSilence = false,
            ),
        )
    }

    @Test
    fun `disables offload when disabled or any software processing is active`() {
        assertFalse(shouldEnableAudioOffload(false, false, false, false, false, 1f, false))
        assertFalse(shouldEnableAudioOffload(true, true, false, false, false, 1f, false))
        assertFalse(shouldEnableAudioOffload(true, false, true, false, false, 1f, false))
        assertFalse(shouldEnableAudioOffload(true, false, false, true, false, 1f, false))
        assertFalse(shouldEnableAudioOffload(true, false, false, false, true, 1f, false))
        assertFalse(shouldEnableAudioOffload(true, false, false, false, false, 1.25f, false))
        assertFalse(shouldEnableAudioOffload(true, false, false, false, false, 1f, true))
    }
}
