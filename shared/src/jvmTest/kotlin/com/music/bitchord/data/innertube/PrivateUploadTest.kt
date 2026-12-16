package com.music.bitchord.data.innertube

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PrivateUploadTest {
    @Test
    fun `switching profiles invalidates the upload even with the same account cookie`() {
        val originalCookie = Innertube.cookie
        try {
            Innertube.cookie = "test-account"
            Innertube.selectChannel("first", "first-sync")
            val listener = assertNotNull(Innertube.privateUploadSession())
            assertTrue(listener.isCurrent())
            Innertube.selectChannel("second", "second-sync")
            assertFalse(listener.isCurrent())
        } finally {
            Innertube.selectChannel(null, null)
            Innertube.cookie = originalCookie
        }
    }

    @Test
    fun `an active session resumes at the acknowledged offset including zero`() = runBlocking {
        val offsets = mutableListOf<Long>()
        for (offset in listOf(0L, 20L, 100L)) {
            assertTrue(resumePrivateUpload("active", offset, 100L) { offsets += it })
        }
        assertEquals(listOf(0L, 20L, 100L), offsets)
    }

    @Test
    fun `a finalized upload is acknowledged without sending any more bytes`() = runBlocking {
        assertTrue(resumePrivateUpload("final", 100L, 100L) { error("already finalized") })
        for ((status, offset) in listOf("final" to 0L, "active" to -1L, "active" to 101L, "active" to null, "unknown" to 0L)) {
            assertFalse(resumePrivateUpload(status, offset, 100L) { error("invalid acknowledgement") })
        }
    }
}
