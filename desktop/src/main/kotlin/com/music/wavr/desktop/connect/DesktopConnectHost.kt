/*
 * Ported from Spotishit's ConnectPlayerBridge (github.com/obeliskbots/spotishit,
 * AGPL-3.0) with the author's permission. Rewritten against wavr's desktop
 * player instead of Android's MediaController.
 */
package com.music.wavr.desktop.connect

import com.music.wavr.desktop.player.DesktopRepeatMode
import com.music.wavr.desktop.player.MpvPlayerEngine
import com.music.wavr.desktop.connect.protocol.TrackUri

/**
 * Connects [ConnectSessionCoordinator] to wavr's desktop player: reads what is
 * playing, and executes the transport commands Spotify's own apps send to a
 * Connect device.
 *
 * What a desktop wavr can honestly do is narrower than the phone's bridge. It
 * has no Spotify catalogue of its own, so a context URI (a Spotify playlist or
 * album) cannot be turned into a queue here, and a transfer of playback to this
 * device with a track it cannot resolve has to say so instead of pretending.
 * Everything that acts on what is already playing - pause, resume, skip, seek,
 * shuffle, repeat - is real.
 */
class DesktopConnectHost(
    private val engine: MpvPlayerEngine,
    private val resolveSpotifyTrack: (String) -> String? = { null },
) : ConnectHostControl {

    override fun currentSnapshot(): ConnectSnapshot {
        val state = engine.state.value
        val song = state.currentTrack
        val spotifyId = song?.spotifyId?.takeIf { it.isNotBlank() }
        return ConnectSnapshot(
            state = when {
                state.errorMessage != null -> ConnectPlaybackState.ERROR
                state.isBuffering -> ConnectPlaybackState.BUFFERING
                state.isPlaying -> ConnectPlaybackState.PLAYING
                song != null -> ConnectPlaybackState.PAUSED
                else -> ConnectPlaybackState.IDLE
            },
            spotifyTrackId = spotifyId,
            trackUri = TrackUri.toTrackUri(spotifyId),
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            shuffleEnabled = state.shuffleEnabled,
            repeatMode = when (state.repeatMode) {
                DesktopRepeatMode.OFF -> ConnectRepeatMode.OFF
                DesktopRepeatMode.ONE -> ConnectRepeatMode.TRACK
                DesktopRepeatMode.ALL -> ConnectRepeatMode.CONTEXT
            },
            providerLabel = "wavr",
            // Only a track Spotify itself knows by id can be reported as the
            // cluster's current item; anything else would be a different song
            // wearing the same title.
            reportableToExternalSync = spotifyId != null,
            queueUris = state.queue.mapNotNull { entry ->
                TrackUri.toTrackUri(entry.spotifyId)
            },
            queueIndex = state.queueIndex.coerceAtLeast(0),
        )
    }

    override fun isOtherAudioActive(): Boolean = false

    override fun executeRemoteCommand(command: ConnectCommand): ConnectResult = runCatching {
        when (command.commandType) {
            ConnectCommandType.PAUSE -> {
                if (engine.state.value.isPlaying) engine.togglePlayPause()
                ConnectResult.ok()
            }
            ConnectCommandType.RESUME -> {
                if (!engine.state.value.isPlaying) engine.togglePlayPause()
                ConnectResult.ok()
            }
            ConnectCommandType.SKIP_NEXT -> {
                engine.next()
                ConnectResult.ok()
            }
            ConnectCommandType.SKIP_PREV -> {
                engine.previous()
                ConnectResult.ok()
            }
            ConnectCommandType.SEEK -> {
                engine.seekTo(command.positionMs.coerceAtLeast(0L))
                ConnectResult.ok()
            }
            ConnectCommandType.PLAY -> {
                // A specific track from the cluster is playable only when it is
                // already what this device holds; starting an arbitrary Spotify
                // track needs the catalogue this app does not carry yet.
                val wanted = command.spotifyTrackId
                    ?: TrackUri.extractTrackId(command.trackUri)
                if (wanted == null) {
                    if (!engine.state.value.isPlaying) engine.togglePlayPause()
                    ConnectResult.ok()
                } else {
                    playSpotifyTrack(wanted, command.positionMs)
                }
            }
            ConnectCommandType.TRANSFER -> transferPlayback(
                targetDeviceId = command.targetDeviceId,
                trackUri = command.trackUri,
                positionMs = command.positionMs,
                startPaused = false,
            )
            ConnectCommandType.SET_SHUFFLE -> {
                if (engine.state.value.shuffleEnabled != command.boolValue) engine.toggleShuffle()
                ConnectResult.ok()
            }
            ConnectCommandType.SET_REPEAT -> {
                setRepeatMode(command.intValue)
            }
            ConnectCommandType.ALIGN_QUEUE -> alignQueue(command.queueTrackUris, command.queueIndex)
            else -> ConnectResult.failure("unsupported command ${command.commandType}")
        }
    }.getOrElse { ConnectResult.failure("command failed: ${it.message}") }

    override fun playWithContext(
        contextUri: String?,
        trackUri: String?,
        trackIndex: Int,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult {
        val wanted = TrackUri.extractTrackId(trackUri)
        if (wanted == null) {
            // No track named: a context alone would mean resolving a whole
            // Spotify playlist into songs, which this app cannot do yet.
            return ConnectResult.failure("playing a Spotify context is not supported on desktop yet")
        }
        val result = playSpotifyTrack(wanted, positionMs)
        if (result.isSuccess && startPaused && engine.state.value.isPlaying) engine.togglePlayPause()
        return result
    }

    override fun transferPlayback(
        targetDeviceId: String?,
        trackUri: String?,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult {
        // A transfer TO this device names what should play here.
        val wanted = TrackUri.extractTrackId(trackUri)
            ?: return ConnectResult.ok()
        val result = playSpotifyTrack(wanted, positionMs)
        if (result.isSuccess && startPaused && engine.state.value.isPlaying) engine.togglePlayPause()
        return result
    }

    override fun setShuffle(enabled: Boolean): ConnectResult =
        executeRemoteCommand(ConnectCommand(commandType = ConnectCommandType.SET_SHUFFLE, boolValue = enabled))

    override fun setRepeatMode(repeatMode: Int): ConnectResult {
        // The desktop cycles off -> all -> one; step it until it matches.
        val wanted = when (repeatMode) {
            ConnectRepeatMode.TRACK -> DesktopRepeatMode.ONE
            ConnectRepeatMode.CONTEXT -> DesktopRepeatMode.ALL
            else -> DesktopRepeatMode.OFF
        }
        var guard = 0
        while (engine.state.value.repeatMode != wanted && guard < 3) {
            engine.cycleRepeatMode()
            guard++
        }
        return ConnectResult.ok()
    }

    override fun alignQueue(queueTrackUris: List<String>, currentIndex: Int): ConnectResult {
        // The queue is the listener's; the cluster does not get to replace it.
        // Only the position within what is already queued can be honoured.
        if (queueTrackUris.isEmpty()) return ConnectResult.ok()
        val state = engine.state.value
        if (currentIndex in state.queue.indices && currentIndex != state.queueIndex) {
            engine.jumpToQueueIndex(currentIndex)
        }
        return ConnectResult.ok()
    }

    private fun playSpotifyTrack(spotifyId: String, positionMs: Long): ConnectResult {
        val state = engine.state.value
        val already = state.currentTrack?.spotifyId == spotifyId
        if (already) {
            if (positionMs > 0L) engine.seekTo(positionMs)
            if (!state.isPlaying) engine.togglePlayPause()
            return ConnectResult.ok()
        }
        val videoId = resolveSpotifyTrack(spotifyId)
            ?: return ConnectResult.failure(
                "no local match for spotify:track:$spotifyId yet",
                retryable = true,
                retryAfterMs = 2_000L,
            )
        val index = state.queue.indexOfFirst { it.videoId == videoId }
        if (index >= 0) engine.jumpToQueueIndex(index) else engine.playSingle(
            state.queue.firstOrNull { it.videoId == videoId }
                ?: com.music.bitchord.data.model.Song(
                    videoId = videoId,
                    title = state.currentTrack?.title.orEmpty(),
                    artist = state.currentTrack?.artist.orEmpty(),
                    thumbnailUrl = null,
                    spotifyId = spotifyId,
                ),
        )
        if (positionMs > 0L) engine.seekTo(positionMs)
        return ConnectResult.ok()
    }
}
