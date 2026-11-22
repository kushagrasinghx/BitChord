package com.music.bitchord.connect

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Mobile client service for Remote Device Playback & Sync.
 * Enables Mobile to connect to Laptop (Spotify Connect style)
 * and seamlessly switch between Mobile Deck and Laptop Deck via drawer swipe.
 */
object MobileConnectService {

    private const val PREFS_NAME = "tunein_device_connect"
    private const val KEY_AUTH_TOKEN = "connect_auth_token"
    private const val KEY_LAPTOP_HOST = "connect_laptop_host"
    private const val KEY_LAPTOP_NAME = "connect_laptop_name"
    private const val DEFAULT_PORT = 8765

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null

    val deviceId: String by lazy { "mobile_" + UUID.randomUUID().toString().take(8) }
    val deviceName: String = "TuneIN Mobile"

    private val _activeDeck = MutableStateFlow(ActiveDeck.MOBILE)
    val activeDeck: StateFlow<ActiveDeck> = _activeDeck.asStateFlow()

    private val _laptopState = MutableStateFlow(RemotePlaybackState())
    val laptopState: StateFlow<RemotePlaybackState> = _laptopState.asStateFlow()

    private val _isLaptopOnline = MutableStateFlow(false)
    val isLaptopOnline: StateFlow<Boolean> = _isLaptopOnline.asStateFlow()

    private val _authToken = MutableStateFlow("")
    val authToken: StateFlow<String> = _authToken.asStateFlow()

    private val _laptopHost = MutableStateFlow("")
    val laptopHost: StateFlow<String> = _laptopHost.asStateFlow()

    private val _laptopName = MutableStateFlow("Hemu Windows Laptop")
    val laptopName: StateFlow<String> = _laptopName.asStateFlow()

    val isPaired: Boolean get() = _authToken.value.isNotBlank()

    private var currentStreamCall: Call? = null
    private var streamJob: Job? = null

    private val okHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // infinite for SSE stream
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _authToken.value = prefs?.getString(KEY_AUTH_TOKEN, "").orEmpty()
        _laptopHost.value = prefs?.getString(KEY_LAPTOP_HOST, "").orEmpty()
        _laptopName.value = prefs?.getString(KEY_LAPTOP_NAME, "Hemu Windows Laptop").orEmpty()

        if (isPaired && _laptopHost.value.isNotBlank()) {
            startConnection()
        }
    }

    /**
     * Swiping the home page mini player cycles seamlessly between Mobile Online, Local/Offline, and Laptop Decks.
     */
    fun switchDeck(): ActiveDeck {
        val next = when (_activeDeck.value) {
            ActiveDeck.MOBILE -> ActiveDeck.LOCAL
            ActiveDeck.LOCAL -> if (isPaired && _isLaptopOnline.value) ActiveDeck.LAPTOP else ActiveDeck.MOBILE
            ActiveDeck.LAPTOP -> ActiveDeck.MOBILE
        }
        _activeDeck.value = next
        return next
    }

    fun previousDeck(): ActiveDeck {
        val prev = when (_activeDeck.value) {
            ActiveDeck.MOBILE -> if (isPaired && _isLaptopOnline.value) ActiveDeck.LAPTOP else ActiveDeck.LOCAL
            ActiveDeck.LOCAL -> ActiveDeck.MOBILE
            ActiveDeck.LAPTOP -> ActiveDeck.LOCAL
        }
        _activeDeck.value = prev
        return prev
    }

    fun setDeck(deck: ActiveDeck) {
        _activeDeck.value = deck
    }

    internal fun resetForTesting() {
        _activeDeck.value = ActiveDeck.MOBILE
        _laptopState.value = RemotePlaybackState()
        _isLaptopOnline.value = false
        _authToken.value = ""
        _laptopHost.value = ""
    }

    fun pairWithLaptop(
        hostIp: String,
        pin: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        scope.launch {
            try {
                val cleanHost = hostIp.trim().removePrefix("http://").removePrefix("https://").substringBefore(":")
                val url = "http://$cleanHost:$DEFAULT_PORT/connect/pair"
                val req = PairRequest(
                    pin = pin.trim(),
                    clientDeviceId = deviceId,
                    clientDeviceName = deviceName
                )

                val reqBody = json.encodeToString(req).toRequestBody(JSON_MEDIA_TYPE)
                val httpRequest = Request.Builder()
                    .url(url)
                    .post(reqBody)
                    .build()

                val response = okHttpClient.newCall(httpRequest).execute()
                val respText = response.body?.string().orEmpty()

                if (response.isSuccessful && respText.isNotBlank()) {
                    val pairResp = json.decodeFromString<PairResponse>(respText)
                    if (pairResp.success && pairResp.authToken != null) {
                        val hostName = pairResp.hostDeviceName ?: "Hemu Laptop"
                        prefs?.edit()
                            ?.putString(KEY_AUTH_TOKEN, pairResp.authToken)
                            ?.putString(KEY_LAPTOP_HOST, cleanHost)
                            ?.putString(KEY_LAPTOP_NAME, hostName)
                            ?.apply()

                        _authToken.value = pairResp.authToken ?: ""
                        _laptopHost.value = cleanHost
                        _laptopName.value = hostName
                        _isLaptopOnline.value = true

                        startConnection()
                        withContext(Dispatchers.Main) { onSuccess() }
                    } else {
                        withContext(Dispatchers.Main) {
                            onError(pairResp.error ?: "Pairing failed")
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onError("Failed to connect to laptop at $cleanHost (${response.code})")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onError("Connection error: ${e.message}")
                }
            }
        }
    }

    fun unpair() {
        prefs?.edit()?.clear()?.apply()
        _authToken.value = ""
        _laptopHost.value = ""
        _isLaptopOnline.value = false
        _activeDeck.value = ActiveDeck.MOBILE
        stopConnection()
    }

    fun startConnection() {
        stopConnection()
        val host = _laptopHost.value
        val token = _authToken.value
        if (host.isBlank() || token.isBlank()) return

        val sseUrl = "http://$host:$DEFAULT_PORT/connect/stream?token=$token"
        val request = Request.Builder().url(sseUrl).build()

        streamJob = scope.launch(Dispatchers.IO) {
            try {
                val call = okHttpClient.newCall(request)
                currentStreamCall = call
                val response = call.execute()
                if (response.isSuccessful) {
                    _isLaptopOnline.value = true
                    val source = response.body?.source() ?: return@launch
                    while (isActive && !source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("data: ")) {
                            val data = line.removePrefix("data: ").trim()
                            if (data.isNotBlank()) {
                                try {
                                    val state = json.decodeFromString<RemotePlaybackState>(data)
                                    _laptopState.value = state
                                    _isLaptopOnline.value = true
                                } catch (e: Exception) {
                                    // Ignore parse errors on individual packet
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                _isLaptopOnline.value = false
            } finally {
                scheduleReconnect()
            }
        }
    }

    private fun scheduleReconnect() {
        scope.launch {
            delay(5000)
            if (isPaired && !_isLaptopOnline.value) {
                startConnection()
            }
        }
    }

    fun stopConnection() {
        try {
            currentStreamCall?.cancel()
        } catch (e: Exception) {}
        currentStreamCall = null
        streamJob?.cancel()
        streamJob = null
    }

    fun sendCommand(command: RemoteCommand) {
        val host = _laptopHost.value
        val token = _authToken.value
        if (host.isBlank() || token.isBlank()) return

        scope.launch {
            try {
                val url = "http://$host:$DEFAULT_PORT/connect/command?token=$token"
                val body = json.encodeToString(command).toRequestBody(JSON_MEDIA_TYPE)
                val request = Request.Builder().url(url).post(body).build()
                okHttpClient.newCall(request).execute().close()
            } catch (e: Exception) {
                // Non-fatal, state stream will update
            }
        }
    }

    // Transport command helpers
    fun play() {
        _laptopState.value = _laptopState.value.copy(isPlaying = true)
        sendCommand(RemoteCommand.Play)
    }

    fun pause() {
        _laptopState.value = _laptopState.value.copy(isPlaying = false)
        sendCommand(RemoteCommand.Pause)
    }

    fun playPause() {
        val next = !_laptopState.value.isPlaying
        _laptopState.value = _laptopState.value.copy(isPlaying = next)
        sendCommand(RemoteCommand.PlayPause)
    }

    fun next() {
        val q = _laptopState.value.queue
        val idx = _laptopState.value.queueIndex + 1
        if (idx in q.indices) {
            _laptopState.value = _laptopState.value.copy(
                queueIndex = idx,
                currentSong = q[idx],
                positionMs = 0L
            )
        }
        sendCommand(RemoteCommand.Next)
    }

    fun previous() {
        val q = _laptopState.value.queue
        val idx = _laptopState.value.queueIndex - 1
        if (idx in q.indices) {
            _laptopState.value = _laptopState.value.copy(
                queueIndex = idx,
                currentSong = q[idx],
                positionMs = 0L
            )
        }
        sendCommand(RemoteCommand.Previous)
    }

    fun seekTo(positionMs: Long) {
        _laptopState.value = _laptopState.value.copy(positionMs = positionMs)
        sendCommand(RemoteCommand.Seek(positionMs))
    }

    fun setVolume(volume: Float) {
        _laptopState.value = _laptopState.value.copy(volume = volume)
        sendCommand(RemoteCommand.SetVolume(volume))
    }

    fun playSong(song: RemoteSong) {
        _laptopState.value = _laptopState.value.copy(
            currentSong = song,
            isPlaying = true,
            positionMs = 0L,
            durationMs = song.durationMs
        )
        sendCommand(RemoteCommand.PlaySong(song))
    }

    fun playSong(song: Song) {
        val remote = RemoteSong(
            id = song.videoId,
            title = song.title,
            artist = song.artist,
            album = song.albumName.orEmpty(),
            artworkUrl = song.thumbnailUrl,
            durationMs = 0L
        )
        playSong(remote)
    }

    fun playQueue(songs: List<Song>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        val remoteList = songs.map { song ->
            RemoteSong(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                album = song.albumName.orEmpty(),
                artworkUrl = song.thumbnailUrl,
                durationMs = 0L
            )
        }
        val safeIndex = startIndex.coerceIn(0, remoteList.lastIndex)
        val chosenSong = remoteList[safeIndex]
        _laptopState.value = _laptopState.value.copy(
            currentSong = chosenSong,
            isPlaying = true,
            positionMs = 0L,
            durationMs = 0L,
            queue = remoteList,
            queueIndex = safeIndex
        )
        sendCommand(RemoteCommand.PlayQueue(remoteList, safeIndex))
    }

    fun enqueue(song: RemoteSong) = sendCommand(RemoteCommand.Enqueue(song))
    fun playQueueIndex(index: Int) {
        val q = _laptopState.value.queue
        if (index in q.indices) {
            _laptopState.value = _laptopState.value.copy(
                queueIndex = index,
                currentSong = q[index],
                positionMs = 0L
            )
        }
        sendCommand(RemoteCommand.PlayQueueIndex(index))
    }
    fun removeQueueIndex(index: Int) = sendCommand(RemoteCommand.RemoveQueueIndex(index))
    fun reorderQueue(fromIndex: Int, toIndex: Int) = sendCommand(RemoteCommand.ReorderQueue(fromIndex, toIndex))
}
