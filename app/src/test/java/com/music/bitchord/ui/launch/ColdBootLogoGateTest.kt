package com.music.bitchord.ui.launch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdBootLogoGateTest {
    @Test
    fun recreationCannotClaimTheSameProcessLaunchAgain() {
        val process = ColdBootLogoGate()

        assertTrue(process.claim())
        assertFalse(process.claim())
    }

    @Test
    fun newProcessCanClaimEvenWhenThePreviousProcessAlreadyDid() {
        val previousProcess = ColdBootLogoGate()
        assertTrue(previousProcess.claim())

        val newProcess = ColdBootLogoGate()
        assertTrue(newProcess.claim())
    }
}
