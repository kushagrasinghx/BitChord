package com.music.bitchord

import com.music.bitchord.data.scrobbling.LastFM
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Last.fm's web sign-in: waiting for the person to approve the token. */
class LastfmSignInTest {

    private val approved = LastFM.Authentication(LastFM.Session(name = "listener", key = "sk", subscriber = 0))

    private fun refused(code: Int) = Result.failure<LastFM.Authentication>(LastFM.LastFmException(code, "no"))

    @Test
    fun `keeps asking until the token is approved`() = runTest {
        var asked = 0
        val result = LastFM.awaitSession("t", pollMs = 1) {
            asked++
            if (asked < 3) refused(LastFM.ERROR_TOKEN_UNAUTHORIZED) else Result.success(approved)
        }
        assertEquals(3, asked)
        assertEquals("sk", result.getOrThrow().session.key)
    }

    @Test
    fun `a dropped connection while switching apps is not the end`() = runTest {
        var asked = 0
        val result = LastFM.awaitSession("t", pollMs = 1) {
            asked++
            if (asked == 1) Result.failure(IOException("offline")) else Result.success(approved)
        }
        assertTrue(result.isSuccess)
    }

    @Test
    fun `an expired or rejected token stops at once`() = runTest {
        var asked = 0
        val result = LastFM.awaitSession("t", pollMs = 1) {
            asked++
            refused(LastFM.ERROR_TOKEN_EXPIRED)
        }
        assertEquals(1, asked)
        assertEquals(LastFM.ERROR_TOKEN_EXPIRED, (result.exceptionOrNull() as LastFM.LastFmException).code)
    }

    @Test
    fun `never approved times out as expired`() = runTest {
        val result = LastFM.awaitSession("t", pollMs = 5, timeoutMs = 20) {
            refused(LastFM.ERROR_TOKEN_UNAUTHORIZED)
        }
        assertEquals(LastFM.ERROR_TOKEN_EXPIRED, (result.exceptionOrNull() as LastFM.LastFmException).code)
    }

    @Test
    fun `which answers mean not yet`() {
        assertTrue(LastFM.isAwaitingApproval(refused(14)))
        assertTrue(LastFM.isAwaitingApproval(refused(503)))
        assertFalse(LastFM.isAwaitingApproval(refused(15)))
        assertFalse(LastFM.isAwaitingApproval(refused(33)))
        assertFalse(LastFM.isAwaitingApproval(Result.success(approved)))
    }
}
