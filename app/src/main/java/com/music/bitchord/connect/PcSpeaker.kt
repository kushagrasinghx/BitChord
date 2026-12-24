package com.music.bitchord.connect

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.cast.CastSink
import com.music.bitchord.playback.cast.RemoteSpeaker
import com.music.bitchord.playback.toMediaItem
import com.music.bitchord.playback.toSong

/**
 * The desktop app as the speaker: [WatchSpeaker][com.music.bitchord.wear.WatchSpeaker]'s
 * model, the phone's player keeping the queue and held idle while the desktop
 * plays it and owns the clock, which the session player reports.
 *
 * One difference from the watch: the desktop is handed the *whole* queue (a
 * window of it, [ConnectProtocol.QUEUE_AHEAD] long), not the next two tracks.
 * It plays on by itself when this phone sleeps, leaves the network or is
 * switched off — Spotify's behaviour, and the one a listener at a desk
 * expects. When it moves to a track this phone's queue doesn't have (its own
 * AutoPlay, or someone picking a song at the desk), the phone's queue is
 * rebuilt from the desktop's so the notification still tells the truth.
 *
 * Only YouTube tracks travel: a local file or an addon-only track is not
 * something the desktop can open, so those are left out of the queue sent,
 * and refused with a message when it's the one playing. Main thread.
 */
internal class PcSpeaker(
    private val localPlayer: () -> ExoPlayer?,
    /** False when the desktop is not connected any more. */
    private val send: (peer: String, message: ConnectMessage) -> Boolean,
    /** Tell the listener the track can't play on the desktop. */
    private val notPortable: (peer: String) -> Unit,
    private val onChanged: () -> Unit,
) : RemoteSpeaker {

    override var sink: CastSink? = null

    /** The desktop playing, while [active]. */
    var peerId: String? = null
        private set

    override var active = false
        private set

    private var status: State? = null
    private var statusAt = 0L
    private var wantsPlay = false
    private var loading = false
    private var requestedPositionMs = 0L
    private var requestedAt = 0L

    /** What the desktop was last told the queue is, the playing track's place marked. */
    private var sentIds: List<String> = emptyList()
    private var localRepeatAt = 0L
    private var shuffleMismatchSince = 0L
    private var peerQueue: Queue? = null

    override val playWhenReady: Boolean get() = wantsPlay
    override val isPlaying: Boolean get() = active && !loading && status?.playing == true && status?.buffering != true

    override val playbackState: Int
        get() = when {
            loading -> Player.STATE_BUFFERING
            status?.ended == true -> Player.STATE_ENDED
            status?.buffering == true -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }

    override val positionMs: Long
        get() {
            val s = status
            if (s == null || loading || SystemClock.elapsedRealtime() - requestedAt < SEEK_GRACE_MS) return requestedPositionMs
            if (!s.playing || s.buffering) return s.positionMs
            val ran = ((SystemClock.elapsedRealtime() - statusAt) * s.rate).toLong()
            return (s.positionMs + ran).let { if (s.durationMs > 0) it.coerceAtMost(s.durationMs) else it }
        }

    override val durationMs: Long get() = status?.durationMs?.takeIf { it > 0 } ?: C.TIME_UNSET

    override val deviceVolume: Int get() = ((status?.volume ?: 1f) * 100).toInt().coerceIn(0, 100)

    // ---- start / stop -----------------------------------------------------------------

    fun start(peer: String) {
        if (active && peerId == peer) return
        if (active) stop(resumeHere = false)
        val player = localPlayer() ?: return
        val item = player.currentMediaItem ?: return
        if (!isPortable(item.mediaId)) {
            notPortable(peer)
            return
        }
        peerId = peer
        active = true
        val wasPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        val position = player.currentPosition.coerceAtLeast(0L)
        // Quiet first, then idle: a paused player keeps buffering whatever it
        // is moved to, and every move the desktop makes moves it.
        player.pause()
        player.stop()
        load(player, position, play = wasPlaying)
        sink?.onRemoteRouteChanged()
        changed()
    }

    /**
     * The desktop is already playing music of its own: this phone becomes its
     * remote without sending anything, its queue and track taking the place of
     * the phone's, as though the phone had handed them over. Refused while the
     * phone is playing itself, since that music is the one being listened to.
     */
    fun attach(peer: String, state: State, queue: Queue?) {
        if (active) return
        val track = state.track ?: return
        if (!state.active || !isPortable(track.id)) return
        val player = localPlayer() ?: return
        val sounding = player.playWhenReady &&
            player.playbackState != Player.STATE_IDLE &&
            player.playbackState != Player.STATE_ENDED
        if (sounding) return
        val (tracks, index) = queue
            ?.takeIf { it.tracks.getOrNull(it.index)?.id == track.id }
            ?.let { it.tracks to it.index }
            ?: (listOf(track) to 0)
        // Set while still inactive, so this queue swap isn't taken for the
        // listener picking something to send to the desktop.
        player.pause()
        player.stop()
        player.repeatMode = Repeat.toPlayer(state.repeat)
        player.setMediaItems(tracks.map { it.toSong().toMediaItem() }, index, state.positionMs.coerceAtLeast(0L))
        peerId = peer
        active = true
        loading = false
        status = state
        statusAt = SystemClock.elapsedRealtime()
        requestedAt = 0L
        wantsPlay = state.playing
        peerQueue = queue
        sentIds = tracks.map { it.id } + "@$index"
        sink?.onRemoteRouteChanged()
        sink?.onRemotePlaybackChanged()
        changed()
    }

    /** Hands the music back to the phone at the desktop's place; [resumeHere] plays on here. */
    fun stop(resumeHere: Boolean) {
        if (!active) return
        val peer = peerId
        val s = status
        val wasPlaying = wantsPlay
        val position = positionMs
        if (peer != null) {
            // Paused first: the desktop stops on a Release only for music this
            // phone sent it, not for its own that this phone took up.
            send(peer, Control("pause"))
            send(peer, Release(stop = true))
        }
        active = false
        peerId = null
        status = null
        loading = false
        sentIds = emptyList()
        peerQueue = null
        localPlayer()?.let { player ->
            val index = s?.track?.id?.let { indexOf(player, it) }
            if (index != null) player.seekTo(index, position) else player.seekTo(position)
            if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
            if (resumeHere && wasPlaying) player.play()
        }
        wantsPlay = false
        sink?.onRemoteRouteChanged()
        changed()
    }

    /** The desktop left the network: the music stays where it is, and this phone stops being its remote. */
    fun onPeerGone() {
        if (!active) return
        // It is not told (it can't be), and the phone does not start playing:
        // the desktop may well still be playing, out of reach.
        peerId = null
        stop(resumeHere = false)
    }

    // ---- transport ------------------------------------------------------------------

    override fun play() {
        if (!active) return
        // A load in flight already says to play: a second "play" reaching the
        // desktop mid-load toggles its pending start off again.
        if (loading && wantsPlay) return
        wantsPlay = true
        control(Control("play"))
    }

    override fun pause() {
        if (!active) return
        wantsPlay = false
        control(Control("pause"))
    }

    override fun seekTo(positionMs: Long) {
        if (!active) return
        requestedPositionMs = positionMs.coerceAtLeast(0L)
        requestedAt = SystemClock.elapsedRealtime()
        control(Control("seek", positionMs = requestedPositionMs))
    }

    override fun setVolume(fraction: Float) {
        if (!active) return
        control(Control("volume", volume = fraction.coerceIn(0f, 1f)))
    }

    override fun restoreQueueCurrent(item: MediaItem?, positionMs: Long, playWhenReady: Boolean): Boolean {
        if (!active) return false
        val player = localPlayer() ?: return false
        if (item == null) {
            wantsPlay = false
            control(Control("stop"))
            return true
        }
        if (player.currentMediaItem !== item) return false
        load(player, positionMs.coerceAtLeast(0L), playWhenReady)
        return true
    }

    // ---- the phone's player moved ------------------------------------------------------

    override fun onLocalTransition(item: MediaItem?, reason: Int) {
        if (!active || item == null) return
        if (item.mediaId == status?.track?.id && !loading) {
            // The desktop moved first; this is the phone catching up.
            sendQueue()
            return
        }
        val player = localPlayer() ?: return
        if (!isPortable(item.mediaId)) {
            notPortable(peerId.orEmpty())
            player.seekToNextMediaItem()
            return
        }
        val window = sentWindow()
        val at = window.indexOf(item.mediaId)
        // A new queue (a song tapped in a list) is loaded whole: the desktop's
        // queue is still the old one, so a jump to a track it doesn't hold
        // would leave it playing what it was.
        val newQueue = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
        if (at >= 0 && !loading && !newQueue) {
            requestedPositionMs = 0L
            requestedAt = SystemClock.elapsedRealtime()
            control(Control("jump", id = item.mediaId, index = at))
        } else {
            load(player, 0L, play = wantsPlay || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
    }

    override fun onLocalQueueChanged() {
        if (!active) return
        // Shuffle pressed here: the desktop shows it, and the new order follows as a Queue.
        val shuffle = QueueShuffle.enabled.value
        if (status != null && status?.shuffle != shuffle && !loading) {
            status = status?.copy(shuffle = shuffle)
            control(Control("shuffle", shuffle = shuffle))
        }
        // The playing track itself changed with the queue (a song tapped in a
        // list): the transition that follows loads it, queue and all. Sent
        // now, the desktop would drop this queue as not matching what it plays.
        val current = localPlayer()?.currentMediaItem?.mediaId
        val desktops = sentWindow().getOrNull(sentIndex())
        if (current != null && desktops != null && current != desktops) return
        sendQueue()
    }

    override fun onLocalRepeatChanged(repeatMode: Int) {
        if (!active) return
        // Echo of a mode taken from the desk: nothing to send back.
        if (status?.repeat == Repeat.fromPlayer(repeatMode)) return
        localRepeatAt = SystemClock.elapsedRealtime()
        control(Control("repeat", repeat = Repeat.fromPlayer(repeatMode)))
    }

    override fun onLocalStartedPlaying(player: Player) {
        if (!active) return
        player.pause()
        play()
    }

    // ---- the desktop moved -----------------------------------------------------------------

    fun onState(state: State) {
        if (!active) return
        val volumeChanged = status?.volume != state.volume
        status = state
        statusAt = SystemClock.elapsedRealtime()
        requestedAt = 0L
        val id = state.track?.id
        if (loading && id != null && id == sentWindow().getOrNull(sentIndex())) loading = false
        if (!loading) wantsPlay = state.playing
        if (!state.active && !loading) {
            // The desktop stopped being the speaker by itself (its listener
            // took over there, or sent the music elsewhere).
            wantsPlay = false
        }
        val player = localPlayer()
        // Repeat set at the desk shows here too. Not for a moment after it was
        // changed here: a report already on its way would still carry the old
        // mode and switch it straight back.
        //
        // Shuffle is never taken from a report. The phone keeps the queue's
        // own order, which is what turning shuffle off goes back to, so the
        // desk sends Shuffle here as a Control and the phone's new order
        // follows as its Queue; a stale flag taken from a report would leave
        // the queue shuffled with the button off, and the next tap would
        // shuffle again instead of restoring.
        val settled = SystemClock.elapsedRealtime() - localRepeatAt > SETTINGS_GRACE_MS
        if (!loading && player != null && settled) {
            val repeat = Repeat.toPlayer(state.repeat)
            if (player.repeatMode != repeat) player.repeatMode = repeat
        }
        // The desk's button follows the phone's flag; only once they have
        // disagreed for a while, since a toggle in flight disagrees briefly.
        val now = SystemClock.elapsedRealtime()
        if (!loading && state.shuffle != QueueShuffle.enabled.value) {
            if (shuffleMismatchSince == 0L) {
                shuffleMismatchSince = now
            } else if (now - shuffleMismatchSince > SETTINGS_GRACE_MS) {
                shuffleMismatchSince = 0L
                control(Control("shuffle", shuffle = QueueShuffle.enabled.value))
            }
        } else {
            shuffleMismatchSince = 0L
        }
        if (player != null && id != null && !loading && player.currentMediaItem?.mediaId != id) {
            val index = indexOf(player, id)
            if (index != null) player.seekTo(index, 0L) else adoptPeerQueue(player)
        }
        sink?.onRemotePlaybackChanged()
        if (volumeChanged) sink?.onRemoteVolumeChanged()
        changed()
    }

    fun onQueue(queue: Queue) {
        if (!active) return
        peerQueue = queue
        val player = localPlayer() ?: return
        if (loading || queue.tracks.getOrNull(queue.index) == null) return
        // The speaker's queue is the one playing: a shuffle or an edit made at
        // the desk shows in the phone's queue too. What the phone sent last
        // and got back unchanged is left alone, so the two never ping-pong.
        // Compared from the playing track on: the desk's history is its own
        // (what it played before this phone handed over), and the phone's
        // queue items carry the order turning shuffle off goes back to, so
        // they are only replaced when the desk really changed what's next.
        val current = player.currentMediaItemIndex
        if (current < 0 || player.getMediaItemAt(current).mediaId != queue.tracks[queue.index].id) return
        val theirs = queue.tracks.drop(queue.index + 1).map { it.id }
        val ours = (current + 1 until player.mediaItemCount)
            .map { player.getMediaItemAt(it).mediaId }
            .filter(::isPortable)
        val overlap = minOf(theirs.size, ours.size)
        if (theirs.take(overlap) == ours.take(overlap) && (theirs.size <= ours.size || ours.size >= ConnectProtocol.QUEUE_AHEAD)) return
        adoptPeerUpcoming(player, current, queue)
    }

    /** An edit made at the desk: its upcoming tracks become the phone's, the playing one and history kept. */
    private fun adoptPeerUpcoming(player: ExoPlayer, current: Int, queue: Queue) {
        val items = queue.tracks.drop(queue.index + 1).map { it.toSong().toMediaItem() }
        player.replaceMediaItems(current + 1, player.mediaItemCount, items)
        sentIds = window(player).let { (tracks, index) -> tracks.map { it.id } + "@$index" }
    }

    fun onError(error: ConnectError) {
        if (!active) return
        if (error.code == "unplayable") {
            notPortable(peerId.orEmpty())
            stop(resumeHere = true)
        }
    }

    /** The desktop is somewhere the phone's queue never went: take its queue as the phone's. */
    private fun adoptPeerQueue(player: ExoPlayer) {
        val queue = peerQueue ?: return
        if (queue.tracks.isEmpty()) return
        val items = queue.tracks.map { it.toSong().toMediaItem() }
        player.setMediaItems(items, queue.index.coerceIn(items.indices), 0L)
        sentIds = queue.tracks.map { it.id } + "@${queue.index}"
    }

    // ---- sending --------------------------------------------------------------------------

    private fun load(player: Player, positionMs: Long, play: Boolean) {
        val peer = peerId ?: return
        val (tracks, index) = window(player)
        if (tracks.isEmpty() || index < 0) return
        wantsPlay = play
        loading = true
        requestedPositionMs = positionMs
        requestedAt = SystemClock.elapsedRealtime()
        sentIds = tracks.map { it.id } + "@$index"
        val sent = send(
            peer,
            Load(
                tracks = tracks,
                index = index,
                positionMs = positionMs,
                playing = play,
                repeat = Repeat.fromPlayer(player.repeatMode),
            ),
        )
        if (!sent) stop(resumeHere = false)
        changed()
    }

    private fun sendQueue() {
        val peer = peerId ?: return
        val player = localPlayer() ?: return
        val (tracks, index) = window(player)
        if (index < 0) return
        val ids = tracks.map { it.id } + "@$index"
        if (ids == sentIds) return
        sentIds = ids
        send(peer, Queue(tracks, index))
    }

    private fun control(control: Control) {
        val peer = peerId ?: return
        if (!send(peer, control)) stop(resumeHere = false)
        changed()
    }

    /** The phone's queue around the playing track, the tracks the desktop can play, and the playing one's place. */
    private fun window(player: Player): kotlin.Pair<List<ConnectTrack>, Int> {
        val count = player.mediaItemCount
        val current = player.currentMediaItemIndex
        if (count == 0 || current !in 0 until count) return emptyList<ConnectTrack>() to -1
        val start = (current - ConnectProtocol.QUEUE_BEHIND).coerceAtLeast(0)
        val end = (current + ConnectProtocol.QUEUE_AHEAD).coerceAtMost(count - 1)
        val tracks = ArrayList<ConnectTrack>()
        var index = -1
        for (i in start..end) {
            val item = player.getMediaItemAt(i)
            if (!isPortable(item.mediaId)) continue
            if (i == current) index = tracks.size
            tracks += item.toSong().toConnect()
        }
        return tracks to index
    }

    private fun sentWindow(): List<String> = sentIds.dropLast(1)

    private fun sentIndex(): Int = sentIds.lastOrNull()?.removePrefix("@")?.toIntOrNull() ?: -1

    private fun indexOf(player: Player, mediaId: String): Int? {
        val from = player.currentMediaItemIndex.coerceAtLeast(0)
        return (from until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId }
            ?: (0 until from).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId }
    }

    private fun changed() = onChanged()

    private companion object {
        const val SEEK_GRACE_MS = 1_500L

        /** How long a repeat change made here outranks the desk's reports. */
        const val SETTINGS_GRACE_MS = 3_000L
    }
}
