package com.music.wavr.desktop.party

import com.music.bitchord.data.model.Song
import com.music.wavr.desktop.player.DesktopPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Listen Together for the desktop (same relay + wire protocol as BitChord / ytm-rs jam).
 * Host: whatever you play, change, seek or pause is broadcast. Guest: you follow the host,
 * re-syncing if you drift more than 3 s. Compile-verified only; not run against the live relay.
 */
class ListenTogether(
    private val scope: CoroutineScope,
    private val identity: () -> PartyIdentity,
    private val playback: () -> DesktopPlaybackState,
    private val playSong: (Song, Long) -> Unit,
    private val seekTo: (Long) -> Unit,
    private val setPlaying: (Boolean) -> Unit,
) {
    enum class Role { NONE, HOST, GUEST }

    data class UiState(
        val role: Role = Role.NONE,
        val server: String = HandoffReceiver.DEFAULT_SERVER,
        val code: String = "",
        val members: List<PartyMember> = emptyList(),
        val maxMembers: Int = 5,
        val status: String = "Not in a room",
        val nowPlaying: String = "",
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var client: PartyClient? = null
    private var syncJob: kotlinx.coroutines.Job? = null
    private var lastSentTrack: String? = null
    private var lastSentPlaying: Boolean? = null
    private var lastSentPos = 0L
    private var lastSeq = -1L

    fun create(server: String, maxMembers: Int) = launch("Creating room…") { c ->
        c.create(server, identity(), maxMembers, autoplayEnabled = false)
        c.connect(server)
        _state.update { it.copy(role = Role.HOST, server = server, code = c.membership?.code.orEmpty(), maxMembers = maxMembers, status = "Hosting. Share the code.") }
        startHostLoop()
    }

    fun join(server: String, code: String) = launch("Joining…") { c ->
        c.join(server, code.trim(), identity())
        c.connect(server)
        _state.update { it.copy(role = Role.GUEST, server = server, code = c.membership?.code.orEmpty(), status = "Joined. Following the host.") }
    }

    private fun launch(msg: String, block: suspend (PartyClient) -> Unit) {
        leave()
        _state.update { it.copy(status = msg) }
        val c = PartyClient(scope, Listener())
        client = c
        scope.launch(Dispatchers.IO) {
            runCatching { block(c) }.onFailure { e ->
                _state.update { it.copy(role = Role.NONE, status = "Couldn't connect: ${e.message}") }
            }
        }
    }

    fun leave() {
        syncJob?.cancel()
        val c = client ?: return
        val server = _state.value.server
        client = null
        scope.launch(Dispatchers.IO) { runCatching { c.leave(server) }; c.close() }
        lastSentTrack = null; lastSentPlaying = null; lastSeq = -1
        _state.update { UiState(server = server) }
    }

    private fun control(action: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) {
        client?.sendRaw(buildJsonObject { put("type", "control"); put("action", action); extra() })
    }

    private fun startHostLoop() {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (true) {
                delay(700)
                val st = playback()
                val t = st.currentTrack ?: continue
                if (t.videoId != lastSentTrack) {
                    lastSentTrack = t.videoId; lastSentPlaying = st.isPlaying; lastSentPos = st.positionMs
                    control("setTrack") {
                        put("track", partyJson.encodeToJsonElement(PartyTrack.serializer(), PartyTrack(t.videoId, t.title, t.artist, t.thumbnailUrl, st.durationMs.takeIf { it > 0 })))
                        put("positionMs", st.positionMs); put("isPlaying", st.isPlaying)
                    }
                    _state.update { it.copy(nowPlaying = "${t.title} · ${t.artist}") }
                } else {
                    if (st.isPlaying != lastSentPlaying) {
                        lastSentPlaying = st.isPlaying
                        control(if (st.isPlaying) "play" else "pause") { put("positionMs", st.positionMs) }
                    } else if (kotlin.math.abs(st.positionMs - lastSentPos - 700) > 2500 && st.isPlaying) {
                        control("seek") { put("positionMs", st.positionMs) }
                    }
                    lastSentPos = st.positionMs
                }
            }
        }
    }

    private inner class Listener : PartyClient.Listener {
        override fun onWelcome(you: PartyMember?, party: PartySnapshot) {
            _state.update { it.copy(members = party.members.filter { m -> m.connected }, maxMembers = party.maxMembers) }
            if (_state.value.role == Role.GUEST) onState(party.playback)
        }

        override fun onState(playback: PartyPlayback) {
            if (_state.value.role != Role.GUEST) return
            if (playback.seq <= lastSeq) return
            lastSeq = playback.seq
            val t = playback.track ?: return
            val cur = playback()
            val pos = playback.effectivePositionMs.takeIf { it > 0 } ?: playback.positionMs
            _state.update { it.copy(nowPlaying = "${t.title} · ${t.artist}") }
            if (cur.currentTrack?.videoId != t.videoId) {
                playSong(Song(videoId = t.videoId, title = t.title, artist = t.artist, thumbnailUrl = t.thumbnailUrl), pos)
            } else {
                if (cur.isPlaying != playback.isPlaying) setPlaying(playback.isPlaying)
                if (kotlin.math.abs(cur.positionMs - pos) > 3000) seekTo(pos)
            }
        }

        override fun onQueue(queue: PartyQueue) = Unit

        override fun onMembers(members: List<PartyMember>, maxMembers: Int, hostOnlyControl: Boolean) {
            _state.update { it.copy(members = members.filter { m -> m.connected }, maxMembers = maxMembers) }
        }

        override fun onRelay(from: String?, name: String?, data: kotlinx.serialization.json.JsonObject?) = Unit
        override fun onClosed(reason: String) { syncJob?.cancel(); _state.update { it.copy(role = Role.NONE, status = "Room closed: $reason") } }
        override fun onError(message: String) { _state.update { it.copy(status = "Server: $message") } }
    }
}
