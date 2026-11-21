package com.music.bitchord.desktop.connect

import com.music.bitchord.connect.DeviceType
import com.music.bitchord.connect.PairRequest
import com.music.bitchord.connect.PairResponse
import com.music.bitchord.connect.RemoteCommand
import com.music.bitchord.connect.RemotePlaybackState
import com.music.bitchord.connect.RemoteSong
import com.music.bitchord.data.model.Song
import com.music.bitchord.desktop.DesktopQueue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class DesktopConnectServiceTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Test
    fun testSerializationOfRemotePlaybackState() {
        val song = RemoteSong(
            id = "test_song_123",
            title = "Starboy",
            artist = "The Weeknd",
            album = "Starboy",
            artworkUrl = "https://example.com/art.jpg",
            durationMs = 230000L
        )

        val state = RemotePlaybackState(
            currentSong = song,
            isPlaying = true,
            positionMs = 45000L,
            durationMs = 230000L,
            volume = 0.85f,
            queue = listOf(song),
            queueIndex = 0,
            timestamp = System.currentTimeMillis()
        )

        val encoded = json.encodeToString(state)
        assertTrue(encoded.contains("Starboy"))
        assertTrue(encoded.contains("test_song_123"))

        val decoded = json.decodeFromString<RemotePlaybackState>(encoded)
        assertEquals(state.currentSong?.id, decoded.currentSong?.id)
        assertEquals(state.isPlaying, decoded.isPlaying)
        assertEquals(state.positionMs, decoded.positionMs)
        assertEquals(state.volume, decoded.volume, 0.001f)
    }

    @Test
    fun testSerializationOfRemoteCommands() {
        val playCmd: RemoteCommand = RemoteCommand.Play
        val seekCmd: RemoteCommand = RemoteCommand.Seek(120000L)
        val volCmd: RemoteCommand = RemoteCommand.SetVolume(0.5f)

        val encodedSeek = json.encodeToString(seekCmd)
        assertTrue(encodedSeek.contains("120000"))

        val decodedSeek = json.decodeFromString<RemoteCommand>(encodedSeek)
        assertTrue(decodedSeek is RemoteCommand.Seek)
        assertEquals(120000L, (decodedSeek as RemoteCommand.Seek).positionMs)

        val encodedVol = json.encodeToString(volCmd)
        val decodedVol = json.decodeFromString<RemoteCommand>(encodedVol)
        assertTrue(decodedVol is RemoteCommand.SetVolume)
        assertEquals(0.5f, (decodedVol as RemoteCommand.SetVolume).volume, 0.001f)
    }

    @Test
    fun testActionHandlerDispatch() {
        var playCalled = false
        var pauseCalled = false
        var seekPosition: Long? = null
        var setVol: Float? = null

        val handler = object : DesktopConnectService.ActionHandler {
            override fun play() { playCalled = true }
            override fun pause() { pauseCalled = true }
            override fun playPause() { }
            override fun next() { }
            override fun previous() { }
            override fun seekTo(positionMs: Long) { seekPosition = positionMs }
            override fun setVolume(volume: Float) { setVol = volume }
            override fun playSong(song: RemoteSong) { }
            override fun playQueue(songs: List<RemoteSong>, startIndex: Int) { }
            override fun enqueue(song: RemoteSong) { }
            override fun playQueueIndex(index: Int) { }
            override fun removeQueueIndex(index: Int) { }
            override fun reorderQueue(fromIndex: Int, toIndex: Int) { }
        }

        DesktopConnectService.init(handler)

        DesktopConnectService.handleIncomingCommand(RemoteCommand.Play)
        assertTrue(playCalled)

        DesktopConnectService.handleIncomingCommand(RemoteCommand.Pause)
        assertTrue(pauseCalled)

        DesktopConnectService.handleIncomingCommand(RemoteCommand.Seek(67890L))
        assertEquals(67890L, seekPosition)

        DesktopConnectService.handleIncomingCommand(RemoteCommand.SetVolume(0.75f))
        assertEquals(0.75f, setVol!!, 0.001f)
    }

    @Test
    fun testLocalServerPairingFlow() {
        var actionsInitialized = false
        DesktopConnectService.init(object : DesktopConnectService.ActionHandler {
            override fun play() { actionsInitialized = true }
            override fun pause() {}
            override fun playPause() {}
            override fun next() {}
            override fun previous() {}
            override fun seekTo(positionMs: Long) {}
            override fun setVolume(volume: Float) {}
            override fun playSong(song: RemoteSong) {}
            override fun playQueue(songs: List<RemoteSong>, startIndex: Int) {}
            override fun enqueue(song: RemoteSong) {}
            override fun playQueueIndex(index: Int) {}
            override fun removeQueueIndex(index: Int) {}
            override fun reorderQueue(fromIndex: Int, toIndex: Int) {}
        })

        val pin = DesktopConnectService.currentPin.value
        assertEquals(6, pin.length)

        // Attempt pairing with incorrect PIN
        val port = DesktopConnectService.serverPort
        val badUrl = URL("http://localhost:$port/connect/pair")
        val badConn = badUrl.openConnection() as HttpURLConnection
        badConn.requestMethod = "POST"
        badConn.doOutput = true
        badConn.setRequestProperty("Content-Type", "application/json")
        val badReq = PairRequest(pin = "000000", clientDeviceId = "test_phone", clientDeviceName = "Test Mobile")
        badConn.outputStream.use { it.write(json.encodeToString(badReq).toByteArray()) }

        val badCode = badConn.responseCode
        assertEquals(401, badCode)

        // Attempt pairing with correct PIN
        val goodConn = URL("http://localhost:$port/connect/pair").openConnection() as HttpURLConnection
        goodConn.requestMethod = "POST"
        goodConn.doOutput = true
        goodConn.setRequestProperty("Content-Type", "application/json")
        val goodReq = PairRequest(pin = pin, clientDeviceId = "test_phone", clientDeviceName = "Test Mobile")
        goodConn.outputStream.use { it.write(json.encodeToString(goodReq).toByteArray()) }

        val goodCode = goodConn.responseCode
        assertEquals(200, goodCode)
        val goodResp = json.decodeFromString<PairResponse>(goodConn.inputStream.bufferedReader().readText())
        assertTrue(goodResp.success)
        assertNotNull(goodResp.authToken)
        assertTrue(DesktopConnectService.isPaired)

        // Clean up test state so registry is clean
        DesktopConnectService.unpair()
        assertFalse(DesktopConnectService.isPaired)
    }

    @Test
    fun testTwoDevicesEndToEndSimulation() {
        var playedSong: RemoteSong? = null
        var playPauseCount = 0
        var seekTarget: Long? = null
        var nextCount = 0

        DesktopConnectService.init(object : DesktopConnectService.ActionHandler {
            override fun play() {}
            override fun pause() {}
            override fun playPause() { playPauseCount++ }
            override fun next() { nextCount++ }
            override fun previous() {}
            override fun seekTo(positionMs: Long) { seekTarget = positionMs }
            override fun setVolume(volume: Float) {}
            override fun playSong(song: RemoteSong) { playedSong = song }
            override fun playQueue(songs: List<RemoteSong>, startIndex: Int) {}
            override fun enqueue(song: RemoteSong) {}
            override fun playQueueIndex(index: Int) {}
            override fun removeQueueIndex(index: Int) {}
            override fun reorderQueue(fromIndex: Int, toIndex: Int) {}
        })

        val port = DesktopConnectService.serverPort
        val pin = DesktopConnectService.currentPin.value

        // 1. Mobile pairs with Laptop
        val pairConn = URL("http://localhost:$port/connect/pair").openConnection() as HttpURLConnection
        pairConn.requestMethod = "POST"
        pairConn.doOutput = true
        pairConn.setRequestProperty("Content-Type", "application/json")
        val pairReq = PairRequest(pin = pin, clientDeviceId = "sim_phone", clientDeviceName = "Simulated Phone")
        pairConn.outputStream.use { it.write(json.encodeToString(pairReq).toByteArray()) }
        assertEquals(200, pairConn.responseCode)

        val pairResp = json.decodeFromString<PairResponse>(pairConn.inputStream.bufferedReader().readText())
        assertTrue(pairResp.success)
        val token = pairResp.authToken!!

        // 2. Mobile sends PlaySong command to Laptop
        val testSong = RemoteSong(
            id = "vid_starboy_1",
            title = "Starboy",
            artist = "The Weeknd",
            album = "Starboy",
            artworkUrl = "https://example.com/starboy.jpg",
            durationMs = 230000L
        )
        val playSongCmd: RemoteCommand = RemoteCommand.PlaySong(testSong)
        val cmdConn = URL("http://localhost:$port/connect/command?token=$token").openConnection() as HttpURLConnection
        cmdConn.requestMethod = "POST"
        cmdConn.doOutput = true
        cmdConn.setRequestProperty("Content-Type", "application/json")
        cmdConn.outputStream.use { it.write(json.encodeToString(playSongCmd).toByteArray()) }
        assertEquals(200, cmdConn.responseCode)
        assertNotNull(playedSong)
        assertEquals("Starboy", playedSong!!.title)
        assertEquals("https://example.com/starboy.jpg", playedSong!!.artworkUrl)

        // 3. Laptop broadcasts updated playback state
        val dummyState = RemotePlaybackState(
            currentSong = testSong,
            isPlaying = true,
            positionMs = 15000L,
            durationMs = 230000L,
            volume = 0.85f
        )
        DesktopConnectService.broadcastState(dummyState)

        // 4. Mobile opens SSE stream to receive laptop state
        val streamConn = URL("http://localhost:$port/connect/stream?token=$token").openConnection() as HttpURLConnection
        streamConn.requestMethod = "GET"
        assertEquals(200, streamConn.responseCode)
        val sseReader = streamConn.inputStream.bufferedReader()
        var receivedData: String? = null
        while (true) {
            val line = sseReader.readLine() ?: break
            if (line.startsWith("data: ")) {
                receivedData = line.removePrefix("data: ").trim()
                break
            }
        }
        assertNotNull(receivedData)
        val receivedState = json.decodeFromString<RemotePlaybackState>(receivedData!!)
        assertEquals("Starboy", receivedState.currentSong?.title)
        assertEquals(true, receivedState.isPlaying)
        assertEquals(15000L, receivedState.positionMs)
        streamConn.disconnect()

        // 5. Mobile sends transport controls: PlayPause, Seek, Next
        fun sendCmd(cmd: RemoteCommand) {
            val c = URL("http://localhost:$port/connect/command?token=$token").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(json.encodeToString(cmd).toByteArray()) }
            assertEquals(200, c.responseCode)
        }

        sendCmd(RemoteCommand.PlayPause)
        assertEquals(1, playPauseCount)

        sendCmd(RemoteCommand.Seek(45000L))
        assertEquals(45000L, seekTarget)

        sendCmd(RemoteCommand.Next)
        assertEquals(1, nextCount)

        DesktopConnectService.unpair()
        assertFalse(DesktopConnectService.isPaired)
    }
}
