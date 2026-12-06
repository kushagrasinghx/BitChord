package com.music.bitchord.data.stats

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncognitoModeTest {

    @Test
    fun `shouldRecord is true when incognito is disabled`() {
        assertTrue(ListeningRecorder.shouldRecord(incognito = false))
    }

    @Test
    fun `shouldRecord is false when incognito is enabled`() {
        assertFalse(ListeningRecorder.shouldRecord(incognito = true))
    }
}
