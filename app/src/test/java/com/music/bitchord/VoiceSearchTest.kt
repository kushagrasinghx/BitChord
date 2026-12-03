package com.music.bitchord

import com.music.bitchord.ui.components.recognizedSearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceSearchTest {
    @Test
    fun `uses the first nonblank recognition and preserves the spoken language`() {
        val matches = listOf("   ", "  宇多田ヒカル First Love  ", "Different song")

        assertEquals("宇多田ヒカル First Love", recognizedSearchQuery(matches))
    }

    @Test
    fun `missing or blank recognition leaves the current search alone`() {
        assertNull(recognizedSearchQuery(null))
        assertNull(recognizedSearchQuery(emptyList()))
        assertNull(recognizedSearchQuery(listOf(" ", "\t")))
    }
}
