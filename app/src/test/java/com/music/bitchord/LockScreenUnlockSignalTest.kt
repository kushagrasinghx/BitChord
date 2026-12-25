package com.music.bitchord

import com.music.bitchord.ui.lockscreen.LockScreenController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which phones get the extra activity that tells the player about an unlock. */
class LockScreenUnlockSignalTest {

    @Test
    fun `phones on ColorOS use the unlock signal`() {
        listOf("realme", "Realme", "OPPO", "OnePlus").forEach {
            assertTrue(it, LockScreenController.isOplusMaker(it))
        }
    }

    @Test
    fun `other phones keep to the unlock broadcast`() {
        listOf("Google", "samsung", "Xiaomi", "", null).forEach {
            assertFalse("$it", LockScreenController.isOplusMaker(it))
        }
    }
}
