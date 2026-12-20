package com.music.wavr.desktop

import com.music.bitchord.data.model.Song
import com.music.wavr.desktop.party.HandoffReceiver
import com.music.wavr.desktop.party.PartyClient
import com.music.wavr.desktop.party.PartyIdentity
import com.music.wavr.desktop.party.PartyMember
import com.music.wavr.desktop.party.PartyQueue
import com.music.wavr.desktop.party.PartySnapshot
import com.music.wavr.desktop.party.PartyTrack
import com.music.wavr.desktop.party.partyJson
import com.music.wavr.desktop.player.MpvPlayerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.system.exitProcess

/**
 * Receive-from-phone verification harness — not part of the app UI.
 *
 *   desktop <server>
 *       The real app path: real HandoffReceiver + real MpvPlayerEngine against
 *       the live relay. An incoming YouTube track goes through StreamResolver,
 *       so on a YouTube-blocked network this exercises the handoff.error path.
 *
 *   desktopLocal <server> /path/tone.mp3
 *       Same receiver, but the performer's load() swaps the media source for a
 *       local file (everything else — relay, protocol, position checks, ack —
 *       is the real code). This exercises the handoff.ack path while the
 *       sandbox is walled off from YouTube streams.
 *
 *   phone <server> <CODE> <videoId> <positionMs>
 *       A scripted phone: joins the party, sends setTrack/seek/play exactly as
 *       the web client's partySync does, then prints relay frames for 20s.
 *       Exit code 0 on handoff.ack, 2 on handoff.error, 3 on silence.
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "desktop" -> runDesktop(args[1], localTone = null)
        "desktopLocal" -> runDesktop(args[1], localTone = args[2])
        "phone" -> runPhone(args[1], args[2], args[3], args[4].toLong())
        else -> println("usage: desktop|desktopLocal|phone ...")
    }
}

private fun runDesktop(server: String, localTone: String?): Nothing = runBlocking {
    val scope = CoroutineScope(Dispatchers.IO)
    val engine = MpvPlayerEngine(onTrackStarted = { song -> println("[engine] started: ${song.title}") })
    engine.debugListener = { line -> println("[engine] $line") }
    engine.configure(
        customMpvPath = "",
        audioQualityKbps = Int.MAX_VALUE,
        gapless = false,
        autoplay = false,
        videoMode = false,
        volume = 80,
        automix = false,
        automixFadeSeconds = 6,
    )

    val mode = if (localTone != null) "desktopLocal (media swapped to local file; everything else real)" else "desktop (full real path)"
    println("[harness] mode: $mode, server: $server")

    val performer = object : HandoffReceiver.Performer {
        override fun load(song: Song, positionMs: Long) {
            val playable = if (localTone != null) {
                println("[harness] swapping media source: videoId=${song.videoId} -> local file $localTone")
                song.copy(videoId = "handoff-local", localPath = localTone)
            } else song
            engine.playSingle(playable)
        }

        override fun seek(positionMs: Long) = engine.seekTo(positionMs)

        override fun probe(): Triple<Boolean, Long, String?> {
            val s = engine.state.value
            return Triple(s.isPlaying, s.positionMs, s.errorMessage)
        }

        override fun pause() {
            if (engine.state.value.isPlaying) engine.togglePlayPause()
        }
    }

    val receiver = HandoffReceiver(
        scope = scope,
        identity = PartyIdentity(
            userId = "harness-desktop-" + UUID.randomUUID(),
            deviceId = "harness-device-" + UUID.randomUUID(),
            displayName = "wavr desktop (harness)",
        ),
        performer = performer,
        serverUrl = server,
    )
    receiver.start()

    var printed = 0
    var lastStatus = ""
    val deadline = System.currentTimeMillis() + 120_000
    while (System.currentTimeMillis() < deadline) {
        val st = receiver.state.value
        if (st.code != null && st.status != lastStatus) {
            println("[receiver] status: ${st.status}")
            lastStatus = st.status
        }
        if (st.code != null && printed == 0) {
            println("[receiver] PARTY CODE: ${st.code}")
            printed = -1
        }
        val log = st.log
        val from = if (printed < 0) 0 else printed
        if (from < log.size) {
            log.subList(from, log.size).forEach { println("[receiver] $it") }
            printed = log.size
        }
        if (log.any { it.startsWith("ACK sent") || it.startsWith("ERROR sent") }) {
            delay(2_000) // let the frame leave the socket
            println("[harness] handoff resolved, exiting")
            receiver.stop()
            engine.close()
            exitProcess(0)
        }
        delay(400)
    }
    println("[harness] timed out with no handoff resolution")
    receiver.stop()
    engine.close()
    exitProcess(3)
}

private fun runPhone(server: String, code: String, videoId: String, positionMs: Long): Nothing = runBlocking {
    val scope = CoroutineScope(Dispatchers.IO)
    var outcome: Int? = null

    val client = PartyClient(scope, object : PartyClient.Listener {
        override fun onWelcome(you: PartyMember?, party: PartySnapshot) {
            println("[phone] joined party ${party.code} as ${you?.memberId}")
        }

        override fun onState(playback: com.music.wavr.desktop.party.PartyPlayback) = Unit
        override fun onQueue(queue: PartyQueue) = Unit
        override fun onMembers(members: List<PartyMember>, maxMembers: Int, hostOnlyControl: Boolean) {
            println("[phone] members now: ${members.count { it.connected }}")
        }

        override fun onRelay(from: String?, name: String?, data: JsonObject?) {
            println("[phone] RELAY name=$name data=$data")
            when (name) {
                "handoff.ack" -> outcome = 0
                "handoff.error" -> outcome = 2
            }
        }

        override fun onClosed(reason: String) {
            println("[phone] closed: $reason")
            if (outcome == null) outcome = 3
        }

        override fun onError(message: String) = println("[phone] server error: $message")
    })

    client.join(
        server,
        code,
        PartyIdentity(
            userId = "harness-phone-" + UUID.randomUUID(),
            deviceId = "harness-phone-device-" + UUID.randomUUID(),
            displayName = "wavr phone (harness)",
        ),
    )
    client.connect(server)
    delay(1_500)

    val track = PartyTrack(
        videoId = videoId,
        title = "Harness phone track",
        artist = "Harness",
        thumbnailUrl = null,
        durationMs = null,
    )
    // The exact control sequence the web client sends for a handoff.
    client.sendRaw(buildJsonObject {
        put("type", "control")
        put("action", "setTrack")
        put("track", partyJson.encodeToJsonElement(PartyTrack.serializer(), track))
        put("positionMs", 0)
        put("isPlaying", false)
    })
    println("[phone] sent setTrack videoId=$videoId")
    delay(300)
    client.sendRaw(buildJsonObject {
        put("type", "control")
        put("action", "seek")
        put("positionMs", positionMs)
    })
    println("[phone] sent seek positionMs=$positionMs")
    delay(300)
    client.sendRaw(buildJsonObject {
        put("type", "control")
        put("action", "play")
        put("positionMs", positionMs)
    })
    println("[phone] sent play positionMs=$positionMs, waiting up to 20s for the desktop's answer")

    val deadline = System.currentTimeMillis() + 20_000
    while (outcome == null && System.currentTimeMillis() < deadline) {
        delay(200)
    }
    val result = outcome ?: 3
    println(
        when (result) {
            0 -> "[phone] RESULT: handoff.ack received"
            2 -> "[phone] RESULT: handoff.error received"
            else -> "[phone] RESULT: timeout, no answer"
        },
    )
    client.leave(server)
    exitProcess(result)
}
