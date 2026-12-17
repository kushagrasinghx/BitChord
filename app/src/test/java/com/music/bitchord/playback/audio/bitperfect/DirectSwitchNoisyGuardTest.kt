package com.music.bitchord.playback.audio.bitperfect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectSwitchNoisyGuardTest {

    @Test
    fun ignoresNoisyWhileDirectOpenIsInFlight() {
        var now = 10_000L
        val guard = DirectSwitchNoisyGuard(windowMs = 3_000L, clock = { now })

        // Before any direct switch, becoming-noisy must still pause.
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = true))

        guard.beginSwitch()
        // Even if open() takes longer than the post-switch window, the broadcast
        // arriving while the kernel driver is being detached is still ours.
        now += 5_000L
        assertTrue(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = true))

        // Finishing the switch refreshes the post-switch window from now.
        guard.endSwitch()
        now += 2_500L
        assertTrue(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = true))

        // Once the window expires, later noisy events (e.g. Bluetooth disconnect) pause normally.
        now += 1_000L
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = true))
    }

    @Test
    fun realUsbUnplugStillPausesEvenDuringOrRightAfterSwitch() {
        var now = 1_000L
        val guard = DirectSwitchNoisyGuard(windowMs = 3_000L, clock = { now })

        guard.beginSwitch()
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = false))

        guard.endSwitch()
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = false))
    }

    @Test
    fun disabledDirectModeNeverSuppressesNoisy() {
        val guard = DirectSwitchNoisyGuard(windowMs = 3_000L, clock = { 1_000L })

        guard.beginSwitch()
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = false, usbAudioDeviceAttached = true))

        guard.endSwitch()
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = false, usbAudioDeviceAttached = true))
    }

    @Test
    fun releaseRecordsSwitchWindow() {
        var now = 5_000L
        val guard = DirectSwitchNoisyGuard(windowMs = 3_000L, clock = { now })

        guard.recordSwitch()
        now += 3_000L
        assertTrue(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = true))

        now += 1L
        assertFalse(guard.isSelfInducedNoisy(directModeEnabled = true, usbAudioDeviceAttached = true))
    }
}
