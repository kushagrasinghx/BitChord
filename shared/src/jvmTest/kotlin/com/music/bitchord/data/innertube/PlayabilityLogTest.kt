package com.music.bitchord.data.innertube

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayabilityLogTest {
    private val request =
        """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20260707.12.00","hl":"en"}},""" +
            """"videoId":"Mx92lTYxrJQ","playbackContext":{"contentPlaybackContext":{"signatureTimestamp":20802}}}"""

    private fun head(playability: String) =
        """{"responseContext":{"visitorData":"Cgt4","serviceTrackingParams":[{"service":"GFEEDBACK"}]},""" +
            """"playabilityStatus":$playability,"streamingData":{}}"""

    @Test
    fun `a refusal is logged with YouTube's reason, the client and the video`() {
        val (videoId, line) = PlayabilityLog.describe(
            request,
            head("""{"status":"UNPLAYABLE","reason":"The page needs to be reloaded.","errorScreen":{}}"""),
        )!!
        assertEquals("Mx92lTYxrJQ", videoId)
        assertEquals("player WEB_REMIX: UNPLAYABLE — The page needs to be reloaded.", line)
    }

    @Test
    fun `escapes in the reason are undone`() {
        val (_, line) = PlayabilityLog.describe(
            request,
            head("""{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you’re not a bot"}"""),
        )!!
        assertEquals("player WEB_REMIX: LOGIN_REQUIRED — Sign in to confirm you’re not a bot", line)
    }

    @Test
    fun `a status without a reason still says what it was`() {
        val (_, line) = PlayabilityLog.describe(request, head("""{"status":"ERROR"}"""))!!
        assertEquals("player WEB_REMIX: ERROR", line)
    }

    @Test
    fun `OK and unreadable answers log nothing`() {
        assertNull(PlayabilityLog.describe(request, head("""{"status":"OK","playableInEmbed":true}""")))
        assertNull(PlayabilityLog.describe(request, "<html>not json</html>"))
    }

    @Test
    fun `a request it can't read still logs the refusal`() {
        val (videoId, line) = PlayabilityLog.describe("", head("""{"status":"UNPLAYABLE","reason":"Video unavailable"}"""))!!
        assertNull(videoId)
        assertEquals("player ?: UNPLAYABLE — Video unavailable", line)
    }
}
