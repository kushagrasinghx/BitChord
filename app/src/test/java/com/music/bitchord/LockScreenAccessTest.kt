package com.music.bitchord

import com.music.bitchord.ui.lockscreen.LockScreenAccess
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockScreenAccessTest {

    @Test
    fun `ColorOS makers are matched however the ROM spells them`() {
        listOf("realme", "OPPO", "OnePlus").forEach {
            assertTrue(it, LockScreenAccess.isOplusMaker(it))
        }
    }

    @Test
    fun `other makers are not asked for the ColorOS switch`() {
        listOf("Xiaomi", "samsung", "Google", "").forEach {
            assertFalse(it, LockScreenAccess.isOplusMaker(it))
        }
    }
}
