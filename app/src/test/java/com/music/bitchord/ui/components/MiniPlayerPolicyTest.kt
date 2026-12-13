package com.music.bitchord.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerPolicyTest {

    @Test
    fun `shouldSpinMiniPlayerVinyl only spins when enabled, playing, active, not reduced, and not video`() {
        assertTrue(
            shouldSpinMiniPlayerVinyl(
                vinylEnabled = true,
                isPlaying = true,
                animationsActive = true,
                reduceAnimation = false,
                showsPicture = false,
            ),
        )
        assertFalse(shouldSpinMiniPlayerVinyl(false, true, true, false, false))
        assertFalse(shouldSpinMiniPlayerVinyl(true, false, true, false, false))
        assertFalse(shouldSpinMiniPlayerVinyl(true, true, false, false, false))
        assertFalse(shouldSpinMiniPlayerVinyl(true, true, true, true, false))
        assertFalse(shouldSpinMiniPlayerVinyl(true, true, true, false, true))
    }
}
