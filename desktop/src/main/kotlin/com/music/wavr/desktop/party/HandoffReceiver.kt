package com.music.wavr.desktop.party

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * "Receive from phone": the desktop hosts a private two-seat party on the
 * Listen Together relay and waits for the phone to hand its song over.
 *
 * The phone sends ordinary control frames (setTrack, seek, play); this side
 * answers with a relay frame:
 *   - {type:"relay", name:"handoff.ack",   data:{positionMs}} once playback
 *     has audibly started at the requested position, or
 *   - {type:"relay", name:"handoff.error", data:{reason}} when it can't.
 *
 * The phone keeps playing until the ack arrives, so a wrong ack is worse than
 * none: the checks below (playing, near the requested position, and the
 * playhead actually advancing) are deliberately strict.
 *
 * The performer is an interface so the verification harness can run the real
 * engine against a local file while the sandbox is walled off from YouTube.
 */
class HandoffReceiver(
    private val scope: CoroutineScope,
    private val identity: PartyIdentity,
    private val performer: Performer,
    var serverUrl: String = DEFAULT_SERVER,
) {

    interface Performer {
        /** Load the track and start it as near positionMs as the source allows. */
        fun load(song: Song, positionMs: Long)

        /** Seek an already-loading track. */
        fun seek(positionMs: Long)

        /** Triple of (isPlaying, positionMs, errorMessage-or-null). */
        fun probe(): Triple<Boolean, Long, String?>

        fun pause()
    }

    data class UiState(
        val running: Boolean = false,
        val server: String = DEFAULT_SERVER,
        val code: String? = null,
        val connected: Boolean = false,
        val members: Int = 0,
        val status: String = "Not listening",
        val log: List<String> = emptyList(),
    )

    private val _state = MutableStateFlow(UiState(server = serverUrl))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val client = PartyClient(scope, SocketListener())
    private var handoffJob: Job? = null
    private var debounceJob: Job? = null
    private var lastSeq: Long = -1

    fun start() {
        if (_state.value.running) return
        _state.update { it.copy(running = true, status = "Creating party on $serverUrl ...", server = serverUrl) }
        scope.launch(Dispatchers.IO) {
            try {
                client.create(serverUrl, identity, maxMembers = 2, autoplayEnabled = false)
                client.connect(serverUrl)
                val code = client.membership?.code
                _state.update { it.copy(code = code, status = "Waiting for phone ...") }
                log("party $code created on $serverUrl")
            } catch (e: Exception) {
                _state.update { it.copy(running = false, status = "Couldn't create party: ${e.message}") }
                log("create failed: ${e.message}")
            }
        }
    }

    fun stop() {
        debounceJob?.cancel()
        handoffJob?.cancel()
        scope.launch(Dispatchers.IO) { client.leave(serverUrl) }
        _state.update { it.copy(running = false, connected = false, code = null, members = 0, status = "Not listening") }
    }

    private inner class SocketListener : PartyClient.Listener {
        override fun onWelcome(you: PartyMember?, party: PartySnapshot) {
            _state.update { it.copy(connected = true, members = party.members.count { m -> m.connected }) }
            log("connected as ${you?.displayName ?: identity.displayName}")
        }

        override fun onState(playback: PartyPlayback) {
            if (playback.seq <= lastSeq) return // stale
            lastSeq = playback.seq
            val track = playback.track ?: return
            if (!playback.isPlaying) return // the phone only hands over what it's playing
            // setTrack, seek and play arrive as three frames a moment apart;
            // settle on the last one before touching the player.
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(800)
                beginHandoff(track, playback.effectivePositionMs.takeIf { it > 0 } ?: playback.positionMs)
            }
        }

        override fun onQueue(queue: PartyQueue) = Unit

        override fun onMembers(members: List<PartyMember>, maxMembers: Int, hostOnlyControl: Boolean) {
            val count = members.count { it.connected }
            _state.update { it.copy(members = count) }
            log("members: $count connected")
        }

        override fun onRelay(from: String?, name: String?, data: kotlinx.serialization.json.JsonObject?) {
            log("relay '${name ?: "?"}' from ${from ?: "?"}")
        }

        override fun onClosed(reason: String) {
            _state.update { it.copy(connected = false, running = false, status = "Disconnected: $reason") }
            log("disconnected: $reason")
        }

        override fun onError(message: String) {
            log("server error: $message")
        }
    }

    private fun beginHandoff(track: PartyTrack, requestedMs: Long) {
        handoffJob?.cancel()
        handoffJob = scope.launch(Dispatchers.IO) {
            log("handoff: '${track.title}' by ${track.artist} at ${requestedMs}ms")
            _state.update { it.copy(status = "Starting '${track.title}' ...") }

            val song = Song(
                videoId = track.videoId,
                title = track.title,
                artist = track.artist,
                thumbnailUrl = track.thumbnailUrl,
                durationText = track.durationMs?.let(::formatDuration) ?: "",
            )
            performer.load(song, requestedMs)

            val startedAt = System.currentTimeMillis()
            var lastPlayingPos: Long? = null
            var seekRetried = false
            while (System.currentTimeMillis() - startedAt < ACK_WINDOW_MS) {
                delay(600)
                val (playing, pos, error) = performer.probe()
                if (error != null) {
                    fail(track, "player error: $error")
                    return@launch
                }
                if (playing) {
                    // A load can land far from the requested spot; pull it there once.
                    if (!seekRetried && kotlin.math.abs(pos - requestedMs) > POSITION_TOLERANCE_MS && pos < requestedMs) {
                        performer.seek(requestedMs)
                        seekRetried = true
                    }
                    val previous = lastPlayingPos
                    if (previous != null &&
                        pos > previous + MIN_ADVANCE_MS &&
                        kotlin.math.abs(pos - requestedMs) <= POSITION_TOLERANCE_MS
                    ) {
                        ack(track, pos)
                        return@launch
                    }
                    lastPlayingPos = pos
                } else {
                    lastPlayingPos = null
                }
            }
            fail(track, "playback never started within ${ACK_WINDOW_MS / 1000}s")
        }
    }

    private fun ack(track: PartyTrack, positionMs: Long) {
        client.sendRelay("handoff.ack", buildJsonObject { put("positionMs", positionMs) })
        _state.update { it.copy(status = "Playing '${track.title}' (handed over)") }
        log("ACK sent: '${track.title}' playing at ${positionMs}ms")
    }

    private fun fail(track: PartyTrack, reason: String) {
        client.sendRelay("handoff.error", buildJsonObject { put("reason", reason) })
        _state.update { it.copy(status = "Couldn't take over '${track.title}': $reason") }
        log("ERROR sent for '${track.title}': $reason")
        performer.pause()
    }

    private fun log(line: String) {
        _state.update { it.copy(log = (it.log + line).takeLast(60)) }
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        return "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"
    }

    companion object {
        const val DEFAULT_SERVER = "https://wavr-party.onrender.com"

        /** How long after a handoff request we keep trying before answering with handoff.error. */
        const val ACK_WINDOW_MS = 25_000L

        /** How close to the requested position playback must be before we ack. */
        const val POSITION_TOLERANCE_MS = 5_000L

        /** Minimum playhead advance between two samples that counts as "audibly playing". */
        const val MIN_ADVANCE_MS = 250L
    }
}
