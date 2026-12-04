package com.music.bitchord.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShazamRecognizerTest {

    @Test
    fun `parseRecognitionResponse handles Shazam match payload`() {
        val payload = """
            {
              "track": {
                "title": "Midnight City",
                "subtitle": "M83",
                "images": { "coverart": "https://example.com/art.jpg" },
                "sections": [
                  { "metadata": [ { "title": "Album", "text": "Hurry Up, We're Dreaming" } ] }
                ]
              }
            }
        """.trimIndent()
        val res = ShazamRecognizer.parseRecognitionResponse(payload)
        assertTrue(res is RecognitionResult.Match)
        val match = (res as RecognitionResult.Match).track
        assertEquals("Midnight City", match.title)
        assertEquals("M83", match.artist)
        assertEquals("Hurry Up, We're Dreaming", match.album)
        assertEquals("https://example.com/art.jpg", match.coverUrl)
    }

    @Test
    fun `parseRecognitionResponse returns NoMatch when track is absent`() {
        val res = ShazamRecognizer.parseRecognitionResponse("""{"matches":[]}""")
        assertTrue(res is RecognitionResult.NoMatch)
    }

    @Test
    fun `wrapPcmAsWav writes valid RIFF WAVE header`() {
        val wav = ShazamRecognizer.wrapPcmAsWav(ByteArray(100), 16_000)
        assertEquals(144, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    }
}
