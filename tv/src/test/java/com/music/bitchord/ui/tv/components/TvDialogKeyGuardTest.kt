package com.music.bitchord.ui.tv.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [ConfirmKeyReleaseGuard] used by `TvDialog`. */
class TvDialogKeyGuardTest {

    @Test
    fun `swallows held repeats and release from the long press that opened the dialog`() {
        val guard = ConfirmKeyReleaseGuard()
        val ok = ConfirmKeyReleaseGuard.KEYCODE_DPAD_CENTER

        // Repeat DOWN while still holding OK after dialog opened -> swallowed.
        assertTrue(guard.shouldConsume(keyCode = ok, isDown = true, isUp = false, repeatCount = 1))
        assertTrue(guard.shouldConsume(keyCode = ok, isDown = true, isUp = false, repeatCount = 2))
        // UP when releasing OK -> swallowed so the initially focused row is not clicked.
        assertTrue(guard.shouldConsume(keyCode = ok, isDown = false, isUp = true, repeatCount = 0))
    }

    @Test
    fun `allows a fresh confirm press and release inside the dialog`() {
        val guard = ConfirmKeyReleaseGuard()
        val ok = ConfirmKeyReleaseGuard.KEYCODE_DPAD_CENTER

        // First stray UP from opening long-press is consumed.
        assertTrue(guard.shouldConsume(keyCode = ok, isDown = false, isUp = true, repeatCount = 0))

        // Fresh press inside dialog passes through (including repeat while held).
        assertFalse(guard.shouldConsume(keyCode = ok, isDown = true, isUp = false, repeatCount = 0))
        assertFalse(guard.shouldConsume(keyCode = ok, isDown = true, isUp = false, repeatCount = 1))
        assertFalse(guard.shouldConsume(keyCode = ok, isDown = false, isUp = true, repeatCount = 0))

        // A subsequent stray UP without another fresh DOWN is consumed again.
        assertTrue(guard.shouldConsume(keyCode = ok, isDown = false, isUp = true, repeatCount = 0))
    }

    @Test
    fun `tracks enter, numpad enter, and space independently while ignoring navigation keys`() {
        val guard = ConfirmKeyReleaseGuard()
        val enter = ConfirmKeyReleaseGuard.KEYCODE_ENTER
        val numpadEnter = ConfirmKeyReleaseGuard.KEYCODE_NUMPAD_ENTER
        val space = ConfirmKeyReleaseGuard.KEYCODE_SPACE
        val dpadDown = 20
        val back = 4

        assertTrue(guard.shouldConsume(keyCode = enter, isDown = false, isUp = true, repeatCount = 0))
        assertTrue(guard.shouldConsume(keyCode = numpadEnter, isDown = false, isUp = true, repeatCount = 0))
        assertTrue(guard.shouldConsume(keyCode = space, isDown = false, isUp = true, repeatCount = 0))

        assertFalse(guard.shouldConsume(keyCode = dpadDown, isDown = true, isUp = false, repeatCount = 0))
        assertFalse(guard.shouldConsume(keyCode = dpadDown, isDown = false, isUp = true, repeatCount = 0))
        assertFalse(guard.shouldConsume(keyCode = back, isDown = false, isUp = true, repeatCount = 0))

        assertFalse(guard.shouldConsume(keyCode = enter, isDown = true, isUp = false, repeatCount = 0))
        assertTrue(guard.shouldConsume(keyCode = space, isDown = false, isUp = true, repeatCount = 0))
        assertFalse(guard.shouldConsume(keyCode = enter, isDown = false, isUp = true, repeatCount = 0))
    }
}
