package com.music.bitchord.playback.mpv

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.playback.DirectSourceGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * libmpv as a Media3 [Player], so the session, the controllers and every
 * surface that already speaks Player keep working with the mpv backend
 * selected: the queue, transport and position project from the engine into
 * [SimpleBasePlayer]'s state snapshot, exactly like an ExoPlayer deck.
 *
 * Each queue item's stream URL is resolved up front with the same
 * [SourceResolver] the ExoPlayer data source asks, headers included — mpv
 * loads it directly and the service never sees a custom scheme. Items that
 * resolve to nothing surface an error rather than skipping silently, so the
 * service's recovery sees the same failure it would from a broken ExoPlayer
 * source. Crossfade blending, the spare preloader, DSP and hot quality swaps
 * stay ExoPlayer-only: under this deck they are bypassed, never emulated.
 */
@OptIn(UnstableApi::class)
internal class MpvPlayer(
    private val appContext: Context,
    looper: Looper = Looper.getMainLooper(),
) : SimpleBasePlayer(looper) {

    private companion object {
        const val TAG = "MpvPlayer"
        const val POLL_MS = 250L
        const val PREVIOUS_RESTART_MS = 3_000L
        const val SEEK_BACK_MS = 5_000L
        const val SEEK_FORWARD_MS = 10_000L
        const val RESOLVE_ATTEMPTS = 3
        const val RESOLVE_RETRY_MS = 2_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var items: List<MediaItem> = emptyList()
    private var index: Int = 0
    private var playWhenReadyV = false
    private var repeatModeV = Player.REPEAT_MODE_OFF
    private var shuffleV = false
    private var volumeV = 1f
    private var speedV = 1f
    private var playlistMetadataV: MediaMetadata = MediaMetadata.EMPTY
    private var loading = false
    private var loadedIndex: Int? = null
    private var ended = false
    private var error: PlaybackException? = null
    private var durationsUs = mutableMapOf<Int, Long>()
    private var lastEnginePlaying: Boolean? = null
    private var lastFocusPaused: Boolean? = null
    private var loadGeneration = 0
    private var loadJob: Job? = null
    private var pollJob: Job? = null
    private var released = false

    private val commands = Player.Commands.Builder()
        .addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_PLAYLIST_METADATA,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_SET_VOLUME,
        )
        .build()

    /** Queue, index and position for a backend handoff, mirroring the rebuild path. */
    fun snapshotQueue(): Triple<List<MediaItem>, Int, Long> =
        Triple(
            items.toList(),
            index.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
            currentPosition.coerceAtLeast(0L),
        )

    override fun getState(): State {
        if (released) return State.Builder().build()
        val err = error
        val state = when {
            err != null -> Player.STATE_IDLE
            items.isEmpty() -> Player.STATE_IDLE
            ended -> Player.STATE_ENDED
            loading || loadedIndex == null -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }
        val current = items.getOrNull(index)
        val suppressed = playWhenReadyV && MpvEngine.focusPaused() &&
            err == null && !ended && items.isNotEmpty()
        return State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(playWhenReadyV, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(state)
            .setPlaybackSuppressionReason(
                if (suppressed) Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                else Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            )
            .setPlayerError(err)
            .setRepeatMode(repeatModeV)
            .setShuffleModeEnabled(shuffleV)
            .setIsLoading(loading)
            .setPlaybackParameters(PlaybackParameters(speedV))
            .setPlaylist(
                MpvTimeline(items, durationsUs.toMap(), repeatModeV),
                Tracks.EMPTY,
                current?.mediaMetadata ?: MediaMetadata.EMPTY,
            )
            .setPlaylistMetadata(playlistMetadataV)
            .setCurrentMediaItemIndex(if (items.isEmpty()) 0 else index)
            .setContentPositionMs { enginePositionMs() }
            .setContentBufferedPositionMs { enginePositionMs() }
            .setTotalBufferedDurationMs { enginePositionMs() }
            .build()
    }

    private fun enginePositionMs(): Long {
        if (loadedIndex != index) return 0L
        return MpvEngine.snapshot()?.positionMs ?: 0L
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        playWhenReadyV = playWhenReady
        // resume() takes audio focus first and reports refusal, so a lost
        // focus does not come back as sound over another app.
        if (playWhenReady) {
            MpvEngine.resume()
        } else {
            MpvEngine.setPaused(true)
        }
        invalidateState()
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (!loading && loadedIndex == null && items.isNotEmpty()) {
            loadAt(index, 0L)
        }
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        loadJob?.cancel()
        loading = false
        loadedIndex = null
        ended = false
        error = null
        MpvEngine.stop()
        invalidateState()
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (!released) {
            released = true
            scope.cancel()
            MpvEngine.stop()
        }
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeatModeV = repeatMode
        invalidateState()
        return done()
    }

    override fun handleSetShuffleModeEnabled(enabled: Boolean): ListenableFuture<*> {
        shuffleV = enabled
        invalidateState()
        return done()
    }

    override fun handleSetPlaybackParameters(parameters: PlaybackParameters): ListenableFuture<*> {
        speedV = parameters.speed
        MpvEngine.setSpeed(speedV)
        invalidateState()
        return done()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        volumeV = volume
        MpvEngine.setVolume01(volume)
        return done()
    }

    override fun handleSetPlaylistMetadata(metadata: MediaMetadata): ListenableFuture<*> {
        playlistMetadataV = metadata
        invalidateState()
        return done()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        items = mediaItems.toList()
        durationsUs = durationsUs.filterKeys { it < items.size }.toMutableMap()
        error = null
        ended = false
        if (items.isEmpty()) {
            index = 0
            loading = false
            loadedIndex = null
            ended = false
            error = null
            MpvEngine.stop()
        } else {
            val at = when {
                startIndex == C.INDEX_UNSET -> 0
                else -> startIndex.coerceIn(items.indices)
            }
            val pos = if (startIndex == C.INDEX_UNSET) 0L else startPositionMs.coerceAtLeast(0L)
            loadAt(at, pos)
        }
        invalidateState()
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (mediaItems.isEmpty()) return done()
        val at = index.coerceIn(0..items.size)
        items = items.toMutableList().also { it.addAll(at, mediaItems) }
        if (at <= this.index && items.isNotEmpty()) {
            // The current item slid right; the engine keeps playing it under
            // its old position, so only the index follows.
            this.index += mediaItems.size
        }
        invalidateState()
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (items.isEmpty()) return done()
        val list = items.toMutableList()
        val count = toIndex - fromIndex
        if (count <= 0) return done()
        val moving = list.subList(fromIndex, toIndex).toList()
        repeat(count) { list.removeAt(fromIndex) }
        list.addAll(newIndex, moving)
        items = list
        index = when {
            index in fromIndex until toIndex -> newIndex + (index - fromIndex)
            fromIndex < index && index >= newIndex + count -> index - count
            // Moved block landed ahead of the current item: it slides right.
            newIndex <= index && index < newIndex + count -> index + count
            else -> index
        }.coerceIn(items.indices)
        invalidateState()
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (items.isEmpty()) return done()
        val count = (toIndex - fromIndex).coerceAtLeast(0)
        if (count == 0) return done()
        items = items.toMutableList().also { it.subList(fromIndex, toIndex).clear() }
        durationsUs = durationsUs.filterKeys { it < items.size }.toMutableMap()
        when {
            items.isEmpty() -> {
                index = 0
                loading = false
                loadedIndex = null
                ended = false
                MpvEngine.stop()
            }
            index in fromIndex until toIndex -> loadAt(fromIndex.coerceIn(items.indices), 0L)
            index >= toIndex -> index -= count
        }
        invalidateState()
        return done()
    }

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        handleRemoveMediaItems(fromIndex, toIndex)
        if (mediaItems.isNotEmpty()) handleAddMediaItems(fromIndex, mediaItems)
        return done()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> advance(manual = true)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> regress()
            Player.COMMAND_SEEK_BACK -> seekBy(-SEEK_BACK_MS)
            Player.COMMAND_SEEK_FORWARD -> seekBy(SEEK_FORWARD_MS)
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION ->
                if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex == index) {
                    seekBy(-enginePositionMs())
                } else {
                    loadAt(mediaItemIndex.coerceIn(items.indices), 0L)
                }
            else ->
                if (mediaItemIndex == C.INDEX_UNSET) {
                    seekToPosition(positionMs)
                } else {
                    loadAt(mediaItemIndex.coerceIn(items.indices), positionMs.coerceAtLeast(0L))
                }
        }
        return done()
    }

    private fun seekToPosition(positionMs: Long) {
        if (loadedIndex == index) {
            MpvEngine.seekTo(positionMs.coerceAtLeast(0L))
        } else {
            loadAt(index, positionMs.coerceAtLeast(0L))
        }
    }

    private fun seekBy(deltaMs: Long) {
        seekToPosition((enginePositionMs() + deltaMs).coerceAtLeast(0L))
    }

    private fun advance(manual: Boolean) {
        if (items.isEmpty()) return
        val next = index + 1
        when {
            next < items.size -> loadAt(next, 0L)
            repeatModeV == Player.REPEAT_MODE_ALL -> loadAt(0, 0L)
            repeatModeV == Player.REPEAT_MODE_ONE -> loadAt(index, 0L)
            manual -> {
                // Past the end by request: park at the outgoing track's end so
                // the position reads finished rather than jumping nowhere.
                durationsUs[index]?.let { MpvEngine.seekTo(it / 1000) }
                ended = true
                invalidateState()
            }
            else -> {
                ended = true
                invalidateState()
            }
        }
    }

    private fun regress() {
        if (items.isEmpty()) return
        if (enginePositionMs() > PREVIOUS_RESTART_MS || index == 0) {
            loadAt(index, 0L)
        } else {
            loadAt(index - 1, 0L)
        }
    }

    /** Past an unplayable track, or parked at the end when none remain. */
    private fun skipUnplayable() {
        loading = false
        loadedIndex = null
        if (index + 1 < items.size) {
            loadAt(index + 1, 0L)
        } else {
            ended = true
            invalidateState()
        }
    }

    private fun loadAt(i: Int, positionMs: Long) {
        val item = items.getOrNull(i) ?: run {
            fail(PlaybackException("mpv has no item at $i", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            return
        }
        val generation = ++loadGeneration
        loadJob?.cancel()
        index = i
        loading = true
        loadedIndex = null
        ended = false
        error = null
        invalidateState()
        startPoll()
        loadJob = scope.launch(Dispatchers.IO) {
            // Sources initialise lazily after a cold start; the ExoPlayer path
            // resolves minutes later at first play and never notices, but this
            // deck resolves up front — so a miss is retried, not reported.
            // An unplayable verdict is not a miss: it skips to the next track.
            var resolved: Resolved? = null
            try {
                repeat(RESOLVE_ATTEMPTS) {
                    resolved = resolveUrl(item)
                    if (resolved != null || !isActive) return@repeat
                    delay(RESOLVE_RETRY_MS)
                }
            } catch (unplayable: UnplayableTrack) {
                withContext(Dispatchers.Main.immediate) {
                    if (generation != loadGeneration || released) return@withContext
                    TrackLog.d(TAG, "mpv skipping unplayable ${unplayable.videoId}")
                    skipUnplayable()
                }
                return@launch
            }
            withContext(Dispatchers.Main.immediate) {
                if (generation != loadGeneration || released) return@withContext
                if (!MpvEngine.ensure(appContext)) {
                    fail(
                        PlaybackException(
                            "mpv backend unavailable",
                            null,
                            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        ),
                    )
                    return@withContext
                }
                val stream = resolved
                if (stream == null) {
                    fail(
                        PlaybackException(
                            "mpv could not resolve a stream for ${item.mediaId}",
                            null,
                            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        ),
                    )
                    return@withContext
                }
                val ok = MpvEngine.play(stream.url, stream.headers, positionMs)
                if (generation != loadGeneration || released) return@withContext
                loading = false
                if (!ok) {
                    fail(
                        PlaybackException(
                            "mpv rejected ${item.mediaId}",
                            null,
                            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        ),
                    )
                    return@withContext
                }
                loadedIndex = i
                MpvEngine.setVolume01(volumeV)
                MpvEngine.setSpeed(speedV)
                MpvEngine.setPaused(!playWhenReadyV)
                invalidateState()
            }
        }
    }

    private data class Resolved(val url: String, val headers: Map<String, String>)

    private suspend fun resolveUrl(item: MediaItem): Resolved? {
        val uri = item.localConfiguration?.uri ?: return null
        if (uri.scheme != null && !uri.scheme.equals("bitchord", ignoreCase = true)) {
            // Files, downloads and plain streams open as they are.
            return Resolved(uri.toString(), emptyMap())
        }
        return try {
            if (uri.authority == "source") {
                SourceResolver.resolve(uri)?.let { Resolved(it.url, it.headers) }
            } else {
                resolveWatch(uri)
            }
        } catch (_: Exception) {
            TrackLog.w(TAG, "mpv resolve failed for ${item.mediaId}")
            null
        }
    }

    /**
     * A `bitchord://watch` item the same way the ExoPlayer path opens it: a
     * direct addon stream where one is waiting, else YouTube itself with the
     * headers its URLs are bound to. `SourceResolver.resolve` alone only
     * answers the `bitchord://source` shape, which is why watch items used
     * to fail here while playing fine everywhere else.
     */
    private suspend fun resolveWatch(uri: android.net.Uri): Resolved? {
        val videoId = uri.getQueryParameter("v") ?: return null
        DirectSourceGate.lookup(videoId, SourceResolver.targetIn(uri))?.let {
            TrackLog.d(TAG, "mpv direct hit for $videoId")
            return Resolved(it.url, it.headers)
        }
        return try {
            StreamResolver.resolve(videoId).let { url ->
                TrackLog.d(TAG, "mpv YouTube hit for $videoId")
                Resolved(url, StreamResolver.mediaHeadersFor(url))
            }
        } catch (e: StreamResolver.PermanentlyUnplayableException) {
            // An age gate or takedown, not a failure: retrying cannot change
            // the answer, so this travels as a skip rather than an error.
            throw UnplayableTrack(videoId, e.message)
        } catch (e: Exception) {
            TrackLog.w(TAG, "mpv YouTube resolve failed for $videoId: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    /** The track cannot play for a reason retrying cannot fix — skip it. */
    private class UnplayableTrack(val videoId: String, message: String?) : Exception(message)

    private fun fail(cause: PlaybackException) {
        loading = false
        loadedIndex = null
        error = cause
        TrackLog.w(TAG, cause.message ?: "mpv playback failed")
        invalidateState()
    }

    private fun startPoll() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive && !released) {
                delay(POLL_MS)
                tick()
            }
        }
    }

    private fun tick() {
        if (released || items.isEmpty()) return
        val events = MpvEngine.drainEvents()
        // Stale events belong to the item loading before this one — only the
        // loaded index may end or fail. Without this a previous file's EOF,
        // arriving a beat after its replacement started, skips a live track.
        if (loadedIndex != index) return
        if (events and MpvEngine.EVENT_ERROR != 0) {
            fail(
                PlaybackException(
                    "mpv playback error",
                    null,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                ),
            )
            return
        }
        if (events and MpvEngine.EVENT_EOF != 0) {
            onEof()
            return
        }
        val snap = MpvEngine.snapshot()
        var changed = false
        if (snap != null && loadedIndex == index) {
            val durUs = if (snap.durationMs > 0) snap.durationMs * 1000 else C.TIME_UNSET
            if (durationsUs[index] != durUs) {
                durationsUs[index] = durUs
                changed = true
            }
            val playing = !snap.paused
            if (playing != lastEnginePlaying) {
                lastEnginePlaying = playing
                changed = true
            }
        }
        val focusPaused = MpvEngine.focusPaused()
        if (focusPaused != lastFocusPaused) {
            lastFocusPaused = focusPaused
            changed = true
        }
        if (changed) invalidateState()
    }

    private fun onEof() {
        if (repeatModeV == Player.REPEAT_MODE_ONE) {
            loadAt(index, 0L)
            return
        }
        val next = index + 1
        if (next < items.size) {
            loadAt(next, 0L)
        } else if (repeatModeV == Player.REPEAT_MODE_ALL && items.isNotEmpty()) {
            loadAt(0, 0L)
        } else {
            ended = true
            loading = false
            invalidateState()
        }
    }

    private class MpvTimeline(
        private val items: List<MediaItem>,
        private val durationsUs: Map<Int, Long>,
        private val repeatMode: Int,
    ) : Timeline() {
        override fun getWindowCount(): Int = items.size
        override fun getPeriodCount(): Int = items.size

        override fun getWindow(
            windowIndex: Int,
            window: Window,
            defaultPositionProjectionUs: Long,
        ): Window {
            val duration = durationsUs[windowIndex] ?: C.TIME_UNSET
            return window.set(
                windowIndex,
                items[windowIndex],
                null,
                C.TIME_UNSET,
                C.TIME_UNSET,
                C.TIME_UNSET,
                true,
                false,
                null,
                0L,
                duration,
                windowIndex,
                windowIndex,
                0L,
            )
        }

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            val duration = durationsUs[periodIndex] ?: C.TIME_UNSET
            return period.set(periodIndex, periodIndex, periodIndex, duration, 0L)
        }

        override fun getIndexOfPeriod(uid: Any): Int = (uid as? Int) ?: C.INDEX_UNSET

        override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex

        override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int =
            if (items.isEmpty()) C.INDEX_UNSET else 0

        override fun getLastWindowIndex(shuffleModeEnabled: Boolean): Int =
            if (items.isEmpty()) C.INDEX_UNSET else items.size - 1

        override fun getNextWindowIndex(
            windowIndex: Int,
            repeatMode: Int,
            shuffleModeEnabled: Boolean,
        ): Int {
            if (windowIndex + 1 < items.size) return windowIndex + 1
            return if (repeatMode != Player.REPEAT_MODE_OFF && items.isNotEmpty()) 0
            else C.INDEX_UNSET
        }

        override fun getPreviousWindowIndex(
            windowIndex: Int,
            repeatMode: Int,
            shuffleModeEnabled: Boolean,
        ): Int {
            if (windowIndex - 1 >= 0) return windowIndex - 1
            return C.INDEX_UNSET
        }
    }
}
