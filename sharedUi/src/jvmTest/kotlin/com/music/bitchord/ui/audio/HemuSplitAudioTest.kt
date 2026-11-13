package com.music.bitchord.ui.audio

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HemuSplitAudioTest {

    @BeforeTest
    fun setup() {
        HemuSplitAudioManager.reset()
    }

    @Test
    fun testDefaultStateDisabled() {
        val state = HemuSplitAudioManager.state.value
        assertFalse(state.enabled)
        assertEquals(1.0f, state.leftDeck.volume)
        assertEquals(1.0f, state.rightDeck.volume)
        assertEquals(0.0f, state.balance)
        assertEquals(0.0f, state.comfortBleed)
    }

    @Test
    fun testToggleAndVolume() {
        HemuSplitAudioManager.toggleEnabled()
        assertTrue(HemuSplitAudioManager.state.value.enabled)

        HemuSplitAudioManager.setLeftVolume(0.7f)
        assertEquals(0.7f, HemuSplitAudioManager.state.value.leftDeck.volume)
        assertEquals(1.0f, HemuSplitAudioManager.state.value.rightDeck.volume)

        HemuSplitAudioManager.setRightVolume(0.4f)
        assertEquals(0.4f, HemuSplitAudioManager.state.value.rightDeck.volume)

        // Test volume sync
        HemuSplitAudioManager.setVolumeSync(true)
        HemuSplitAudioManager.setLeftVolume(0.85f)
        assertEquals(0.85f, HemuSplitAudioManager.state.value.leftDeck.volume)
        assertEquals(0.85f, HemuSplitAudioManager.state.value.rightDeck.volume)
    }

    @Test
    fun testMuteAndChannelSwap() {
        HemuSplitAudioManager.toggleEnabled()
        HemuSplitAudioManager.setLeftVolume(0.9f)
        HemuSplitAudioManager.setRightVolume(0.3f)
        HemuSplitAudioManager.toggleLeftMute()

        assertTrue(HemuSplitAudioManager.state.value.leftDeck.isMuted)
        assertFalse(HemuSplitAudioManager.state.value.rightDeck.isMuted)

        HemuSplitAudioManager.swapChannels()
        assertTrue(HemuSplitAudioManager.state.value.swapped)
        assertEquals(0.3f, HemuSplitAudioManager.state.value.leftDeck.volume)
        assertFalse(HemuSplitAudioManager.state.value.leftDeck.isMuted)
        assertEquals(0.9f, HemuSplitAudioManager.state.value.rightDeck.volume)
        assertTrue(HemuSplitAudioManager.state.value.rightDeck.isMuted)
    }

    @Test
    fun testProcessInterleavedStereoBypassWhenDisabled() {
        val samples = floatArrayOf(0.5f, -0.5f, 0.8f, -0.2f)
        val copy = samples.clone()
        // Disabled by default
        HemuSplitAudioManager.processInterleavedStereo(samples, samples.size)
        for (i in samples.indices) {
            assertEquals(copy[i], samples[i], 0.0001f)
        }
    }

    @Test
    fun testProcessInterleavedStereoMatrix() {
        HemuSplitAudioManager.setEnabled(true)
        HemuSplitAudioManager.setLeftVolume(0.5f)
        HemuSplitAudioManager.setRightVolume(0.25f)

        val samples = floatArrayOf(1.0f, 1.0f, -0.6f, 0.8f)
        HemuSplitAudioManager.processInterleavedStereo(samples, samples.size)

        // Left sample scaled by 0.5
        assertEquals(0.5f, samples[0], 0.0001f)
        // Right sample scaled by 0.25
        assertEquals(0.25f, samples[1], 0.0001f)
        assertEquals(-0.3f, samples[2], 0.0001f)
        assertEquals(0.2f, samples[3], 0.0001f)
    }
}
