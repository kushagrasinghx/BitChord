package com.music.bitchord.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frames as the desktop's protocol.ts writes them, optional fields left out the
 * way JSON.stringify leaves them out. A frame the phone can't decode is dropped
 * whole, so a field the desktop omits must have a default here.
 */
class ConnectProtocolTest {

    private fun decode(json: String) = ConnectProtocol.json.decodeFromString(ConnectMessage.serializer(), json)

    @Test
    fun decodesTheDesktopsHello() {
        val hello = decode("""{"t":"hello","v":1,"id":"pc-1","name":"PC","platform":"windows","form":"laptop","app":"1.11","nonce":"AAAAAAAAAAAAAAAAAAAAAA=="}""") as Hello
        assertEquals("pc-1", hello.id)
        assertEquals("AAAAAAAAAAAAAAAAAAAAAA==", hello.nonce)
    }

    @Test
    fun decodesStateAndLoadWithoutTheirOptionalFields() {
        val state = decode("""{"t":"state","active":true,"playing":true,"track":{"id":"dQw4w9WgXcQ","title":"T"},"positionMs":1200,"durationMs":3000,"volume":0.5,"repeat":"all","shuffle":false}""") as State
        assertEquals(1f, state.rate)
        assertEquals("", state.track?.artist)
        val load = decode("""{"t":"load","tracks":[{"id":"dQw4w9WgXcQ","title":"T","artist":"A","album":null}],"index":0,"positionMs":0,"playing":true}""") as Load
        assertEquals("off", load.repeat)
        assertEquals(null, load.tracks.single().album)
    }

    @Test
    fun decodesAutoplayControl() {
        val control = decode("""{"t":"control","action":"autoplay","autoplay":true}""") as Control
        assertTrue(control.autoplay == true)
    }
}
