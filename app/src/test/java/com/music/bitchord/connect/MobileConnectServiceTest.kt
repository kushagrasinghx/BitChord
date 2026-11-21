package com.music.bitchord.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileConnectServiceTest {

    @Test
    fun testDeckSwitching() {
        MobileConnectService.setDeck(ActiveDeck.MOBILE)
        assertEquals(ActiveDeck.MOBILE, MobileConnectService.activeDeck.value)

        val switchedToLaptop = MobileConnectService.switchDeck()
        assertEquals(ActiveDeck.LAPTOP, switchedToLaptop)
        assertEquals(ActiveDeck.LAPTOP, MobileConnectService.activeDeck.value)

        val switchedBackToMobile = MobileConnectService.switchDeck()
        assertEquals(ActiveDeck.MOBILE, switchedBackToMobile)
        assertEquals(ActiveDeck.MOBILE, MobileConnectService.activeDeck.value)
    }

    @Test
    fun testInitialLaptopState() {
        val state = MobileConnectService.laptopState.value
        assertFalse(state.isPlaying)
        assertEquals(0L, state.positionMs)
        assertEquals(0, state.queue.size)
    }
}
