package com.music.bitchord.playback

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.youTubeThumbnailFallback
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.rememberIsForeground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val queueSnapshotRefreshRevision = mutableLongStateOf(0L)
private val queueTierOverrides = mutableStateMapOf<Pair<String, String>, QueueTier>()

private class QueueSnapshotRefreshListener : MediaController.Listener {
    var lastQueueRefreshRevision = Long.MIN_VALUE
    var ready = false

    override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
        if (!ready) return
        val revision = extras.getLong(EXTRA_QUEUE_REFRESH_REVISION, Long.MIN_VALUE)
        val entryId = extras.getString(EXTRA_QUEUE_REFRESH_ENTRY_ID)
        val mediaId = extras.getString(EXTRA_QUEUE_REFRESH_MEDIA_ID)
        val tier = extras.getString(EXTRA_QUEUE_REFRESH_TIER)
            ?.let { runCatching { QueueTier.valueOf(it) }.getOrNull() }
        if (revision <= lastQueueRefreshRevision || entryId == null ||
            mediaId == null || tier == null
        ) return
        lastQueueRefreshRevision = revision
        queueTierOverrides[mediaId to entryId] = tier
        queueSnapshotRefreshRevision.longValue++
    }
}

/** Snapshot of playback state, driven by the MediaController. */
data class PlayerState(
    val song: Song? = null,
    val isPlaying: Boolean = false,
    /**
     * The playhead. A field rather than a value: its identity never changes, so
     * carrying it here costs no invalidation — see [PlaybackPosition].
     */
    val position: PlaybackPosition = PlaybackPosition(),
    /**
     * Left here rather than moved alongside the position: it settles once per
     * track, and [mutableStateOf] compares structurally, so the poll writing it
     * back unchanged every tick invalidates nothing.
     */
    val durationMs: Long = 0L,
    val error: String? = null,
    /** True while ExoPlayer is buffering — including our own stream-URL resolution. */
    val isLoading: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = 0,
    /**
     * Whether the queue has somewhere to go either side of the current track.
     * Taken from the player rather than [queueIndex], so the wrap-around of
     * repeat-all is already accounted for.
     */
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    /** True while the current item is the replacement installed by a quality upgrade. */
    val isQualityUpgraded: Boolean = false,
    /** Repeat mode for the queue view, after the session's AutoPlay edit reaches its mirror. */
    val queueRepeatMode: Int = Player.REPEAT_MODE_OFF,
    val queuePresentationPending: Boolean = false,
)

internal fun resolveQueueRepeatMode(previous: Int, controller: Int, confirmed: Int?, timelineMatches: Boolean): Int {
    if (confirmed == null) return controller
    return if (timelineMatches) confirmed else previous
}

/** Binds to [PlaybackService] for the lifetime of the composition. */
@Composable
fun rememberMediaController(): MediaController? {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<MediaController?>(null) }
    val listener = remember(context) { QueueSnapshotRefreshListener() }

    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(listener)
            .buildAsync()
        future.addListener(
            {
                val connected = runCatching { future.get() }.getOrNull()
                if (connected != null) {
                    listener.lastQueueRefreshRevision = connected.sessionExtras
                        .getLong(EXTRA_QUEUE_REFRESH_REVISION, Long.MIN_VALUE)
                    listener.ready = true
                }
                controller = connected
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            MediaController.releaseFuture(future)
            controller = null
        }
    }
    return controller
}

/** Routes the player-screen AutoPlay button through the playback service. */
fun MediaController.toggleAutoplay() {
    sendCustomCommand(
        SessionCommand(ACTION_TOGGLE_AUTOPLAY, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/**
 * Routes Shuffle through the playback service so changing its state and
 * reordering the service-owned queue happen as one operation.
 */
fun MediaController.toggleShuffle() {
    sendCustomCommand(
        SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/** Starts an album/playlist through the service-owned bounded context window. */
suspend fun MediaController.playBoundedContext(
    songs: List<Song>,
    startIndex: Int,
    source: QueueSource,
    continuationToken: String?,
    shuffle: Boolean = QueueShuffle.enabled.value,
) {
    val token = BoundedContextRequests.put(
        BoundedContextRequests.Request(
            songs = songs,
            startIndex = startIndex,
            source = source,
            continuationToken = continuationToken,
            shuffle = shuffle,
        ),
    )
    try {
        sendCustomCommand(
            SessionCommand(ACTION_START_BOUNDED_CONTEXT, Bundle.EMPTY),
            // Keep the existing key until the service-side command rename. The
            // value is now a process-local request token, never a Song list.
            Bundle().apply { putString(EXTRA_BOUNDED_CONTEXT_SONGS, token) },
        ).await()
    } catch (error: Throwable) {
        BoundedContextRequests.discard(token)
        throw error
    }
}

/** Clears the previous queue's service and restart state before starting radio. */
suspend fun MediaController.beginRadioQueue() {
    sendCustomCommand(
        SessionCommand(ACTION_BEGIN_RADIO_QUEUE, Bundle.EMPTY),
        Bundle.EMPTY,
    ).await()
}

/**
 * Asks the service to go looking for a better copy of the playing track, now,
 * because the listener asked for it.
 *
 * A session command rather than a `replaceMediaItem` from here: the item has to
 * be rebuilt, the track's cached rendition has to be dropped and the automatic
 * path's verdicts about it have to be cleared, and all three live on the
 * service's side of the session — see [PlaybackService]'s `upgradeQualityNow`.
 */
fun MediaController.upgradeQuality() {
    sendCustomCommand(
        SessionCommand(ACTION_UPGRADE_QUALITY, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/**
 * Asks the service to revert the playing track to YouTube's original stream.
 */
fun MediaController.revertToOriginal() {
    sendCustomCommand(
        SessionCommand(ACTION_REVERT_TO_ORIGINAL, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/**
 * Asks the service to smoothly transition the playing track to another version/rendition.
 */
fun MediaController.swapToVersion(targetSong: Song) {
    sendCustomCommand(
        SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY),
        Bundle().apply { putBundle(EXTRA_SWAP_MEDIA_ITEM, targetSong.toSongBundle()) },
    )
}

/**
 * The credited artists, read back out of the two parallel lists they travel in.
 *
 * A `Song` is a data class and a `MediaItem`'s extras are a `Bundle`, which
 * holds scalars and collections of them — so the credits cross as their names
 * and their ids side by side rather than as the list itself. A blank id is a
 * name YouTube stated without a channel behind it, which is kept so the credit
 * still reads; it simply has no page to open.
 *
 * Shorter of the two lists wins, and they are written together, so a bundle
 * that has been through something which dropped one of them yields what is left
 * rather than a list of names with no ids or ids with no names.
 */
private fun Bundle.artistsFromBundle(): List<ArtistRef> {
    val names = getStringArrayList(ARTISTS_NAMES).orEmpty()
    val ids = getStringArrayList(ARTISTS_IDS).orEmpty()
    if (names.isEmpty() || ids.isEmpty()) return emptyList()
    return names.indices.map { index ->
        ArtistRef(name = names[index], browseId = ids.getOrNull(index)?.ifBlank { null })
    }
}

private const val ARTISTS_NAMES = "artistNames"
private const val ARTISTS_IDS = "artistIds"

fun Song.toSongBundle(): Bundle = Bundle().apply {
    putString("videoId", videoId)
    putString("title", title)
    putString("artist", artist)
    putString("thumbnailUrl", thumbnailUrl)
    putString("durationText", durationText)
    putString("artistId", artistId)
    putString("albumId", albumId)
    putString("albumName", albumName)
    putBoolean("isVideo", isVideo)
    putBoolean("isVideoOrigin", isVideoOrigin)
    putString("setVideoId", setVideoId)
    putBoolean("fromAutoplay", fromAutoplay)
    putString("radioName", radioName)
    putString("localUri", localUri)
    putString("downloadFormat", downloadFormat)
    putString("localPath", localPath)
    putString("sourceQuality", sourceQuality)
    putString("playbackSource", playbackSource)
    putString("playbackSourceType", playbackSourceType?.name)
    putString("playbackSourceId", playbackSourceId)
    putBoolean("isExplicit", isExplicit ?: false)
    putString("queueTier", queueTier.name)
    putString("queueEntryId", queueEntryId)
    putStringArrayList(ARTISTS_NAMES, ArrayList(artists.map { it.name }))
    putStringArrayList(ARTISTS_IDS, ArrayList(artists.map { it.browseId.orEmpty() }))
}

fun songFromBundle(b: Bundle): Song {
    val queueTier = b.getString("queueTier")?.let {
        runCatching { QueueTier.valueOf(it) }.getOrNull()
    } ?: if (b.getBoolean("fromAutoplay")) QueueTier.AUTOPLAY else QueueTier.CONTEXT
    return Song(
        videoId = b.getString("videoId").orEmpty(),
        title = b.getString("title").orEmpty(),
        artist = b.getString("artist").orEmpty(),
        thumbnailUrl = b.getString("thumbnailUrl"),
        durationText = b.getString("durationText"),
        artistId = b.getString("artistId"),
        artists = b.artistsFromBundle(),
        albumId = b.getString("albumId"),
        albumName = b.getString("albumName"),
        isVideo = b.getBoolean("isVideo"),
        isVideoOrigin = b.getBoolean("isVideoOrigin"),
        setVideoId = b.getString("setVideoId"),
        radioName = b.getString("radioName"),
        localUri = b.getString("localUri"),
        downloadFormat = b.getString("downloadFormat"),
        localPath = b.getString("localPath"),
        sourceQuality = b.getString("sourceQuality"),
        playbackSource = b.getString("playbackSource"),
        playbackSourceType = b.getString("playbackSourceType")?.let { runCatching { com.music.bitchord.data.model.PlaybackSourceType.valueOf(it) }.getOrNull() },
        playbackSourceId = b.getString("playbackSourceId"),
        isExplicit = if (b.containsKey("isExplicit")) b.getBoolean("isExplicit") else null,
        queueTier = queueTier,
        queueEntryId = b.getString("queueEntryId"),
    )
}

/** Flushes the current radio queue to disk before reporting that it started. */
suspend fun MediaController.commitRadioQueue() {
    sendCustomCommand(
        SessionCommand(ACTION_COMMIT_RADIO_QUEUE, Bundle.EMPTY),
        Bundle.EMPTY,
    ).await()
}


/**
 * Marks the span of a queue-row drag — see [PartySync.beginQueueDrag]. Each
 * neighbour the row crosses is still its own `moveMediaItem`, sent the moment
 * it happens so the local queue and the on-screen list stay in step; this only
 * tells a jam's party sync to hold its publish until the row is dropped,
 * instead of sending one for every neighbour crossed along the way.
 */
fun MediaController.setQueueDragActive(active: Boolean) {
    sendCustomCommand(
        SessionCommand(ACTION_QUEUE_DRAG, Bundle.EMPTY),
        Bundle().apply { putBoolean(EXTRA_QUEUE_DRAG_ACTIVE, active) },
    )
}

/** A queue-screen swipe moves this occurrence rather than adding a second copy. */
suspend fun MediaController.moveQueueEntryToUser(index: Int, song: Song): Boolean =
    try {
        sendCustomCommand(
            SessionCommand(ACTION_QUEUE_MOVE_TO_USER, Bundle.EMPTY),
            Bundle().apply {
                putInt(EXTRA_QUEUE_MOVE_INDEX, index)
                putString(EXTRA_QUEUE_MOVE_ENTRY, song.queueEntryId)
                putString(EXTRA_QUEUE_MOVE_MEDIA, song.videoId)
            },
        ).await().resultCode == SessionResult.RESULT_SUCCESS
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

/**
 * A queue-screen tap on a history row: played again at the playhead, keeping
 * later history as history. False when the service left the queue as it was
 * (a party, a bounded context, a row that moved): seek to it instead.
 */
suspend fun MediaController.replayFromHistory(index: Int, song: Song): Boolean =
    try {
        sendCustomCommand(
            SessionCommand(ACTION_QUEUE_REPLAY_HISTORY, Bundle.EMPTY),
            Bundle().apply {
                putInt(EXTRA_QUEUE_MOVE_INDEX, index)
                putString(EXTRA_QUEUE_MOVE_ENTRY, song.queueEntryId)
                putString(EXTRA_QUEUE_MOVE_MEDIA, song.videoId)
            },
        ).await().resultCode == SessionResult.RESULT_SUCCESS
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

/** Only queue-screen removals enter the service's transient Undo history. */
suspend fun MediaController.removeQueueItemWithUndo(index: Int, song: Song): Boolean =
    acknowledgedQueueEdit(
        ACTION_QUEUE_REMOVE_WITH_UNDO,
        Bundle().apply {
            putInt(EXTRA_QUEUE_MOVE_INDEX, index)
            putString(EXTRA_QUEUE_MOVE_ENTRY, song.queueEntryId)
            putString(EXTRA_QUEUE_MOVE_MEDIA, song.videoId)
        },
    )

suspend fun MediaController.removeQueueEntriesWithUndo(entries: List<QueueEntryIdentity>): Boolean {
    if (entries.isEmpty()) return false
    val args = Bundle().apply {
        putStringArrayList(EXTRA_QUEUE_BULK_MEDIA_IDS, ArrayList(entries.map { it.mediaId }))
        putStringArrayList(EXTRA_QUEUE_BULK_ENTRY_IDS, ArrayList(entries.map { it.queueEntryId.orEmpty() }))
        putBooleanArray(EXTRA_QUEUE_BULK_ENTRY_ID_PRESENT, entries.map { it.queueEntryId != null }.toBooleanArray())
        putIntArray(EXTRA_QUEUE_BULK_OCCURRENCES, entries.map { it.occurrence }.toIntArray())
    }
    return acknowledgedQueueEdit(ACTION_QUEUE_REMOVE_ENTRIES_WITH_UNDO, args)
}

suspend fun MediaController.clearUserQueueWithUndo(): Boolean =
    acknowledgedQueueEdit(ACTION_QUEUE_CLEAR_WITH_UNDO, Bundle.EMPTY)

suspend fun MediaController.undoQueueEdit(token: String): Boolean =
    acknowledgedQueueEdit(ACTION_QUEUE_UNDO, Bundle().apply { putString(EXTRA_QUEUE_UNDO_TOKEN, token) })

private suspend fun MediaController.acknowledgedQueueEdit(action: String, args: Bundle): Boolean =
    try {
        sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args).await().resultCode ==
            SessionResult.RESULT_SUCCESS
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

/** Mirrors the controller into Compose state, polling position while playing. */
@Composable
fun rememberPlayerState(controller: MediaController?): PlayerState {
    val position = remember { PlaybackPosition() }
    var state by remember { mutableStateOf(PlayerState(position = position)) }
    val queueRefreshRevision = queueSnapshotRefreshRevision.longValue

    DisposableEffect(controller, queueRefreshRevision) {
        val player = controller ?: return@DisposableEffect onDispose {}

        // A MediaController reads each item across the session boundary. Keep
        // the converted queue until its timeline actually changes; playback,
        // buffering, repeat and metadata events do not require another O(n)
        // walk over a large playlist.
        var queueSnapshot = emptyList<Song>()

        // Set when the timeline change was the *contents* changing, which is the
        // only kind this has to convert again.
        //
        // `EVENT_TIMELINE_CHANGED` on its own is not that question. It also
        // fires for `TIMELINE_CHANGE_REASON_SOURCE_UPDATE`, which every track
        // raises as its source is prepared and reports its real duration — the
        // running order is identical, only the window it describes has filled
        // in. Rebuilding on those meant a thousand-track queue converted a
        // thousand songs out of the session for every track it loaded, on the
        // main thread, for as long as the queue kept playing.
        var queueChanged = false
        var authoritativeQueueChange = false
        val session = StableSessionPlayer.running

        fun queuePresentation(mirroredIndex: Int): Pair<Int, Boolean> {
            val confirmed = session?.takeIf { it === StableSessionPlayer.running }
            // MediaController masks setRepeatMode immediately, before the service stashes/restores
            // the AutoPlay tail. Use the session's mode, and don't pair the new mode with the old tail.
            val current = confirmed?.currentMediaItem
            val mirrored = queueSnapshot.getOrNull(mirroredIndex)
            val entryId = current?.queueEntryId
            val sameAnchor = confirmed != null &&
                confirmed.currentMediaItemIndex == mirroredIndex &&
                current?.mediaId == mirrored?.videoId &&
                (entryId == null || mirrored?.queueEntryId == null || entryId == mirrored.queueEntryId)
            val pending = sameAnchor && confirmed?.mediaItemCount != queueSnapshot.size
            // A late mirror event from a rapid ALL -> ONE cycle can carry the obsolete empty tail
            // even if the mode is already correct. Keep the coherent view until the mirror catches up.
            val mode = resolveQueueRepeatMode(state.queueRepeatMode, player.repeatMode, confirmed?.repeatMode, !pending)
            return mode to pending
        }

        fun sync(
            error: String? = null,
            rebuildQueue: Boolean = false,
            refreshCurrentQueueItem: Boolean = false,
        ) {
            val item = player.currentMediaItem
            if (rebuildQueue) {
                queueSnapshot = (0 until player.mediaItemCount)
                    .map { player.getMediaItemAt(it).toSong() }
                    .map { song ->
                        val override = song.queueEntryId?.let { queueTierOverrides[song.videoId to it] }
                        if (override == null) song else song.copy(queueTier = override)
                    }
            } else if (refreshCurrentQueueItem && item != null) {
                val index = player.currentMediaItemIndex
                if (index in queueSnapshot.indices) {
                    queueSnapshot = queueSnapshot.toMutableList().also { it[index] = item.toSong() }
                }
            }
            // Synced here too, so seeking while paused or buffering still moves
            // the scrubber (the poll loop only runs on play).
            val playing = player.isPlaying
            val index = player.currentMediaItemIndex
            val (queueRepeat, queuePending) = queuePresentation(index)
            position.report(player.currentPosition.coerceAtLeast(0L), isPlaying = playing)
            state = state.copy(
                song = item?.toSong(),
                isPlaying = playing,
                durationMs = player.duration.coerceAtLeast(0L),
                error = error,
                isLoading = player.playbackState == Player.STATE_BUFFERING,
                repeatMode = player.repeatMode,
                queueRepeatMode = queueRepeat,
                queuePresentationPending = queuePending,
                queue = queueSnapshot,
                queueIndex = index,
                hasPrevious = player.hasPreviousMediaItem(),
                hasNext = player.hasNextMediaItem(),
                isQualityUpgraded = item?.mediaMetadata?.extras
                    ?.getBoolean(EXTRA_QUALITY_UPGRADED) == true,
            )
        }

        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                // The count guard is belt and braces: a playlist change is the
                // only reason the queue can be a different length, so if it is,
                // this must convert it again whatever the reason claims.
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED ||
                    timeline.windowCount != queueSnapshot.size
                ) {
                    queueChanged = true
                    authoritativeQueueChange = true
                } else if (timeline.windowCount > 0 && queueSnapshot.isNotEmpty()) {
                    val window = Timeline.Window()
                    for (i in 0 until timeline.windowCount) {
                        timeline.getWindow(i, window)
                        val item = window.mediaItem
                        val entryId = item.mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID)
                            ?: mediaItemEntryIds[item]
                        if (item.mediaId != queueSnapshot[i].videoId ||
                            (entryId != null && entryId != queueSnapshot[i].queueEntryId) ||
                            item.queueTier != queueSnapshot[i].queueTier
                        ) {
                            queueChanged = true
                            break
                        }
                    }
                }
            }
            // Every jump the player makes — a seek, a skip, a repeat starting
            // over, a stretch of silence skipped — is announced here, ahead of
            // the `onEvents` that reports where it landed. It is the only thing
            // the lyrics accept as a reason to go backwards; see PlaybackPosition.
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                // Except a loop mix re-anchoring the playhead through its tempo
                // ramp: reported moving forward, and only a reading to correct
                // towards, not a jump. Its loop wraps go backwards and count.
                val reanchor = reason == Player.DISCONTINUITY_REASON_INTERNAL &&
                    newPosition.positionMs > oldPosition.positionMs
                if (!reanchor) position.seeks++
            }
            override fun onEvents(p: Player, events: Player.Events) {
                if (authoritativeQueueChange) queueTierOverrides.clear()
                authoritativeQueueChange = false
                val rebuildQueue = queueChanged.also { queueChanged = false }
                sync(
                    error = state.error,
                    rebuildQueue = rebuildQueue,
                    refreshCurrentQueueItem = events.contains(Player.EVENT_MEDIA_METADATA_CHANGED),
                )
            }
            override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) {
                sync(error?.let { "Playback failed: ${it.errorCodeName}" })
            }
        }
        val repeatListener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_REPEAT_MODE_CHANGED) || events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                    // A repeat-only acknowledgement need not notify the controller again: its
                    // optimistic value is already equal. Re-project against the last mirrored queue.
                    val (mode, pending) = queuePresentation(state.queueIndex)
                    if (mode != state.queueRepeatMode || pending != state.queuePresentationPending) {
                        state = state.copy(queueRepeatMode = mode, queuePresentationPending = pending)
                    }
                }
            }
        }
        player.addListener(listener)
        session?.addListener(repeatListener)
        sync(rebuildQueue = true)
        onDispose {
            player.removeListener(listener)
            session?.removeListener(repeatListener)
        }
    }

    // Only while the app is on screen. The poll exists to move a scrubber, and
    // a scrubber behind a locked screen is not being read — but the loop is a
    // plain `delay`, so without this it went on making two binder round-trips a
    // second to the media session for the whole time the phone was in a pocket.
    // Nothing is lost by stopping: `sync` above runs on the controller's own
    // events, and the first thing that happens on the way back is a fresh read.
    val foreground = rememberIsForeground()
    LaunchedEffect(controller, state.isPlaying, foreground) {
        while (controller != null && state.isPlaying && foreground) {
            // The service's own reading when it runs here: in a car the session shows controllers
            // a steadied position, and this estimate drifted from the song with it.
            val live = StableSessionPlayer.running?.currentPosition ?: controller.currentPosition
            position.report(live.coerceAtLeast(0L), isPlaying = controller.isPlaying)
            val duration = controller.duration.coerceAtLeast(0L)
            if (duration != state.durationMs) state = state.copy(durationMs = duration)
            delay(500)
        }
    }
    return state
}

/**
 * The inverse of [toMediaItem], as far as a MediaItem can carry a [Song].
 *
 * It has to round-trip the fields used by the live queue UI and playback
 * service. A field dropped here disappears as soon as a Song passes through
 * Media3, because controllers and service helpers read it back through this.
 */
fun MediaItem.toSong() = Song(
    videoId = mediaId,
    title = mediaMetadata.title?.toString().orEmpty(),
    artist = mediaMetadata.artist?.toString().orEmpty(),
    // The session shows a video still as the car's square crop; the app wants the still.
    thumbnailUrl = mediaMetadata.artworkUri?.toString()?.let(CarArtwork::original),
    durationText = mediaMetadata.extras?.getString(EXTRA_DURATION),
    artistId = mediaMetadata.extras?.getString(EXTRA_ARTIST_ID),
    artists = mediaMetadata.extras?.artistsFromBundle() ?: emptyList(),
    albumId = mediaMetadata.extras?.getString(EXTRA_ALBUM_ID),
    albumName = mediaMetadata.albumTitle?.toString(),
    isExplicit = mediaMetadata.extras?.takeIf { it.containsKey(EXTRA_EXPLICIT) }
        ?.getBoolean(EXTRA_EXPLICIT),
    isVideo = mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true,
    isVideoOrigin = mediaMetadata.extras?.getBoolean(EXTRA_VIDEO_ORIGIN) == true ||
        mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true,
    isPodcast = mediaMetadata.extras?.getBoolean(EXTRA_IS_PODCAST) == true,
    setVideoId = mediaMetadata.extras?.getString(EXTRA_SET_VIDEO_ID),
    sourceQuality = mediaMetadata.extras?.getString(EXTRA_SOURCE_QUALITY),
    sourceHiRes = mediaMetadata.extras?.getBoolean(EXTRA_SOURCE_HI_RES) == true,
    queueTier = this.queueTier,
    queueEntryId = this.queueEntryId,
    radioName = mediaMetadata.extras?.getString(EXTRA_RADIO_NAME),
    playbackSource = mediaMetadata.extras?.getString(EXTRA_PLAYBACK_SOURCE),
    playbackSourceType = mediaMetadata.extras?.getString(EXTRA_PLAYBACK_SOURCE_TYPE)
        ?.let { runCatching { PlaybackSourceType.valueOf(it) }.getOrNull() },
    playbackSourceId = mediaMetadata.extras?.getString(EXTRA_PLAYBACK_SOURCE_ID),
    localUri = mediaMetadata.extras?.getString(EXTRA_LOCAL_URI),
    localPath = mediaMetadata.extras?.getString(EXTRA_LOCAL_PATH),
)

internal val mediaItemTiers = java.util.Collections.synchronizedMap(java.util.WeakHashMap<MediaItem, QueueTier>())
internal val mediaItemEntryIds = java.util.Collections.synchronizedMap(java.util.WeakHashMap<MediaItem, String>())
internal val mediaItemCanonicalIndices = java.util.Collections.synchronizedMap(java.util.WeakHashMap<MediaItem, Int>())

/** @see Song.fromAutoplay */
val MediaItem.fromAutoplay: Boolean
    get() = queueTier == QueueTier.AUTOPLAY

/** @see Song.queueTier */
val MediaItem.queueTier: QueueTier
    get() {
        val tierFromExtras = when (mediaMetadata.extras?.getString(EXTRA_QUEUE_TIER)) {
            "USER_QUEUE" -> QueueTier.USER_QUEUE
            "CONTEXT" -> QueueTier.CONTEXT
            "AUTOPLAY" -> QueueTier.AUTOPLAY
            else -> if (mediaMetadata.extras?.getBoolean(EXTRA_FROM_AUTOPLAY) == true) {
                QueueTier.AUTOPLAY
            } else {
                null
            }
        }
        return tierFromExtras ?: mediaItemTiers[this] ?: QueueTier.CONTEXT
    }

/** @see Song.queueEntryId */
val MediaItem.queueEntryId: String?
    get() = mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID) ?: mediaItemEntryIds[this]

/** Public metadata keys for queue categorization and immutable queue entry identity. */
const val EXTRA_QUEUE_TIER = "bitchord.queueTier"
const val EXTRA_QUEUE_ENTRY_ID = "bitchord.queueEntryId"
const val EXTRA_CANONICAL_INDEX = "bitchord.canonicalIndex"
const val EXTRA_QUEUE_REFRESH_REVISION = "bitchord.queueRefresh.revision"
const val EXTRA_QUEUE_REFRESH_ENTRY_ID = "bitchord.queueRefresh.entryId"
const val EXTRA_QUEUE_REFRESH_MEDIA_ID = "bitchord.queueRefresh.mediaId"
const val EXTRA_QUEUE_REFRESH_TIER = "bitchord.queueRefresh.tier"

/** Provenance index within the canonical collection (0-based). */
val MediaItem.canonicalIndex: Int?
    get() {
        val extras = mediaMetadata.extras
        if (extras != null && extras.containsKey(EXTRA_CANONICAL_INDEX)) {
            val idx = extras.getInt(EXTRA_CANONICAL_INDEX, -1)
            if (idx >= 0) return idx
        }
        return mediaItemCanonicalIndices[this]
    }

/**
 * Marks a queue entry as AutoPlay's rather than the user's. Carried on the
 * MediaItem so it survives the trip through the session — the queue belongs to
 * the player, and the UI only ever sees it back through a MediaController.
 */
private const val EXTRA_FROM_AUTOPLAY = "bitchord.fromAutoplay"

/** @see Song.radioName */
private const val EXTRA_RADIO_NAME = "bitchord.radioName"

/** @see Song.playbackSource */
private const val EXTRA_PLAYBACK_SOURCE = "bitchord.playbackSource"
private const val EXTRA_PLAYBACK_SOURCE_TYPE = "bitchord.playbackSourceType"
private const val EXTRA_PLAYBACK_SOURCE_ID = "bitchord.playbackSourceId"

/**
 * The artist and album pages this track hangs under, when they are known.
 *
 * Carried so they survive the round trip through the session: the player's own
 * menu backfills them with a lookup when they are missing (see MainActivity's
 * `links`), but a queue restored after a restart, or a track read back by the
 * service, has only what the item carries.
 */
private const val EXTRA_ARTIST_ID = "bitchord.artistId"
private const val EXTRA_ALBUM_ID = "bitchord.albumId"

/** @see Song.setVideoId */
private const val EXTRA_SET_VIDEO_ID = "bitchord.setVideoId"

/** @see Song.localUri */
internal const val EXTRA_LOCAL_URI = "bitchord.localUri"

/** @see Song.localPath */
internal const val EXTRA_LOCAL_PATH = "bitchord.localPath"

/**
 * How long the track runs, as the row that queued it said.
 *
 * On the item rather than left to [MediaMetadata.durationMs] because that field
 * is the *player's* to state, and the player takes its own figure from the
 * decoder. This one is the claim a cross-source match is made on — see
 * [TrackMatcher] — and the two disagree often enough that overwriting either
 * with the other loses information. Carried so that [toSong] can give it back
 * to the live queue and matching code.
 */
private const val EXTRA_DURATION = "bitchord.durationText"
internal const val EXTRA_EXPLICIT = "bitchord.explicit"

/**
 * @see Song.sourceQuality — carried so an addon row rebuilt from the queue
 * (a restore, a reorder) keeps the `&mix=` its first item had; see
 * [SourceResolver.MIX_PARAM].
 */
private const val EXTRA_SOURCE_QUALITY = "bitchord.sourceQuality"
private const val EXTRA_SOURCE_HI_RES = "bitchord.sourceHiRes"
private const val EXTRA_IS_VIDEO = "bitchord.isVideo"
private const val EXTRA_VIDEO_ORIGIN = "bitchord.isVideoOrigin"
private const val EXTRA_IS_PODCAST = "bitchord.isPodcast"

/** Set only on the replacement item produced by [QualityUpgrade]. */
const val EXTRA_QUALITY_UPGRADED = "bitchord.qualityUpgraded"

/** Whether this item was selected from a music-video row, even after conversion. */
val MediaItem.isVideoOrigin: Boolean
    get() = mediaMetadata.extras?.getBoolean(EXTRA_VIDEO_ORIGIN) == true ||
        mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true

fun MediaController.autoplaySectionStart(): Int = autoplaySectionStart(
    fromAutoplay = (0 until mediaItemCount).map { getMediaItemAt(it).fromAutoplay },
    currentIndex = currentMediaItemIndex,
)

/**
 * Custom scheme; PlaybackService resolves the real stream URL at play time.
 *
 * A video-tagged [Song] plays using the video's own audio by default. The
 * player can explicitly replace just the current item with a catalogue match.
 */
/**
 * MP4-family containers (m4a/aac/amr/wma/...) store their header or trailing
 * metadata in a way that needs backward seeking to parse, which the
 * content:// route (ContentDataSource) doesn't reliably support — the same
 * bytes read fine as a plain file. Formats like flac/mp3/ogg/webm already
 * seek correctly through content:// and are left alone.
 */
private val DIRECT_FILE_URI_EXTENSIONS = setOf(
    "m4a", "m4b", "m4p", "mp4", "aac", "3ga", "3gp", "3gpp",
    "alac", "amr", "awb", "wma", "aif", "aiff", "ac3", "dts",
    // DSF keeps its tags at the end, so the extractor reads the tail first and
    // seeks back to the audio; DFF walks every chunk to the end before it
    // starts, and seeks back the same way.
    "dsf", "dff",
)

private fun resolvePlaybackUri(uriString: String, localPath: String?): String {
    if (localPath.isNullOrBlank() || !uriString.startsWith("content://")) return uriString
    val ext = localPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (ext !in DIRECT_FILE_URI_EXTENSIONS) return uriString
    val file = File(localPath)
    return if (file.exists() && file.canRead()) Uri.fromFile(file).toString() else uriString
}

/**
 * The `&n=&a=&d=` tail every playback URI carries: what this track is, in the
 * terms [com.music.bitchord.data.sources.TrackMatcher] compares recordings on.
 *
 * The runtime is the one of the three that can rule a candidate *out* on its
 * own, and it is only ever a hint here — a row that never carried a duration
 * simply omits it and the match is made on title and artist alone, as it was
 * before.
 */
private fun Song.matchQuery(): String = buildString {
    append("&n=").append(Uri.encode(title))
    append("&a=").append(Uri.encode(artist))
    TrackMatcher.secondsOf(durationText)?.let { append("&d=").append(it) }
    albumName?.takeIf { it.isNotBlank() }?.let { append("&l=").append(Uri.encode(it)) }
    isExplicit?.let { append("&e=").append(if (it) "1" else "0") }
    // `m` controls source routing, not player policy. A converted catalogue
    // track keeps [isVideoOrigin] for AutoMix, but is intentionally audio here
    // so the normal source-quality upgrade path can improve it.
    if (isVideo) append("&m=1")
}

/**
 * `&mix=` on every addon row, naming the mix its search answer said it is, so
 * its play asks for that row and nothing else — see [SourceResolver.MIX_PARAM].
 * Empty for every other source.
 */
private fun Song.pickedMixQuery(configId: String): String {
    if (SourceRegistry.config(configId)?.kind != SourceKind.ADDON) return ""
    return "&${SourceResolver.MIX_PARAM}=${SourceResolver.mixOf(sourceQuality)}"
}

fun Song.toMediaItem(): MediaItem {
    val sourceTrack = SourceRegistry.parseTrackKey(videoId)
    // A row from search or a playlist carries no file of its own, but the track
    // may still be on disk from a download — see [Downloads.saved].
    //
    // Answered *here*, where the item is built, rather than in the player's
    // stream resolver, because everything downstream decides what to do by the
    // scheme the item arrives with: [AudioCache.playbackFactory] sends file and
    // content URIs past the disk cache instead of writing a second copy of
    // them, and DefaultDataSource picks ContentDataSource off the same scheme.
    // A local URI substituted further down lands inside the half of the chain
    // that only speaks HTTP, where OkHttp rejects it as a malformed URL — which
    // is what a downloaded track played from search used to do, four times over,
    // before giving up.
    //
    // Both halves are checked, not just the record: a claim about a folder this
    // app does not own — see [Downloads] — outlives the file it names whenever
    // one is deleted from a file manager, and trusting either unchecked sent the
    // player a `file://` uri to a path that had simply stopped existing.
    //
    // [localUri] needs it just as much as the lookup does, and for a reason that
    // is easy to miss: it is not only set from a folder read that just verified
    // the file. It also round-trips off the player's own item through
    // [MediaItem.toSong], so an item waiting in the live queue can carry a URI
    // that has become stale since it was created. Checking only the lookup
    // leaves that path unguarded.
    val offlineUri = localUri?.takeUnless(Downloads::isMissingLocalFile)
        ?: Downloads.verifiedSavedUri(videoId)
    val uriString = offlineUri ?: when {
        videoId.startsWith("content://") || videoId.startsWith("file://") -> videoId
        // Title, artist and runtime ride along in the URI because they are what
        // a cross-source match is made on, and the resolver runs on ExoPlayer's
        // loader thread with nothing but a DataSpec in hand — see
        // [SourceResolver.resolve]. Read-ahead resolves tracks that aren't the
        // current item, so reaching back for the session's metadata isn't an
        // option either.
        sourceTrack != null -> SourceRegistry.trackUri(sourceTrack.first, sourceTrack.second)
            .let { "$it${matchQuery()}${pickedMixQuery(sourceTrack.first)}" }
        // A track the listener reverted by hand stays reverted — see
        // [OriginalVersion]. Applied here rather than at the one menu that
        // reverts, because "stays" has to mean the next queue entry built for
        // this song too: another play from a list, a restored queue, Android
        // Auto. Everything downstream reads the item's URI and nothing reads
        // the preference, so this is the only place it has to be said.
        OriginalVersion.isPinned(videoId) -> directYouTubeUri()
        // The same three fields, for the same reason, on the YouTube path: a
        // source ranked above YouTube gets offered this track before YouTube
        // resolves it — see [SourceResolver.substituteForYouTube] — and that
        // match is made on them, which the loader thread has no other way to
        // reach.
        else -> "bitchord://watch?v=$videoId${matchQuery()}"
    }
    return MediaItem.Builder()
        .setMediaId(videoId)
        .setUri(resolvePlaybackUri(uriString, localPath))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            // The release this track came off, when whoever queued it knew.
            //
            // A native field rather than an extra because Media3 bundles this
            // one across the session on its own, and because the lock screen and
            // Android Auto both draw it — a track queued from an album page had
            // the name in hand all along and was arriving at those surfaces
            // without it. It is also what the Replay's album chart is counted
            // on: read back off the player, a track with no album here is a
            // track that cannot be filed under one.
            .setAlbumTitle(albumName)
            // Sized here rather than left as stored: this is what the lock
            // screen, the notification and Android Auto draw, all of them
            // large, and none of them go back for a better copy later.
            //
            // Media3 loads this itself, with no way to try a second URL, so a
            // YouTube cover goes at the size every video has: a larger one is a
            // 404 for an old upload, and a blank lock screen. It is also read
            // back as the queue row's thumbnail, which wants no 1280px copy.
            .setArtworkUri(artworkAt(NOTIFICATION_ART_PX)?.let { youTubeThumbnailFallback(it) ?: it }?.toUri())
            // System media surfaces (One UI's Now Bar, Android Auto, Assistant)
            // classify a session by its media type; untyped sessions get treated
            // as generic audio and lose the music-specific card.
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            // What a queue entry has to carry about itself: which section of
            // the queue it belongs to, whether it is playing off the device,
            // and how long the row that queued it said it runs. The uri two
            // lines up answers the second question but does not survive the
            // trip back out — Media3 leaves a MediaItem's localConfiguration
            // out of the bundle it sends to a MediaController — so without this
            // a track playing from a file reaches the UI looking like any other
            // YouTube track, and the player's menu offers to rate, download and
            // share it.
            //
            // Set for every track rather than only the local and AutoPlay ones,
            // because the runtime applies to all of them: gated on those two, a
            // plain YouTube track carries no extras at all, so [toSong] reads
            // back a null duration and later matching loses the `&d=` it
            // depends on.
            .apply {
                if (queueTier != QueueTier.CONTEXT || queueEntryId != null || fromAutoplay ||
                    offlineUri != null || durationText != null ||
                    artistId != null || albumId != null || setVideoId != null ||
                    isExplicit != null || isVideo || isVideoOrigin || isPodcast || radioName != null ||
                    sourceQuality != null ||
                    playbackSource != null || playbackSourceType != null || playbackSourceId != null
                ) {
                    setExtras(
                        Bundle().apply {
                            putString(EXTRA_QUEUE_TIER, queueTier.name)
                            putString(EXTRA_QUEUE_ENTRY_ID, queueEntryId)
                            putBoolean(EXTRA_FROM_AUTOPLAY, fromAutoplay)
                            putString(EXTRA_RADIO_NAME, radioName)
                            putString(EXTRA_PLAYBACK_SOURCE, playbackSource)
                            putString(EXTRA_PLAYBACK_SOURCE_TYPE, playbackSourceType?.name)
                            putString(EXTRA_PLAYBACK_SOURCE_ID, playbackSourceId)
                            putString(EXTRA_LOCAL_URI, offlineUri)
                            putString(EXTRA_LOCAL_PATH, localPath)
                            putString(EXTRA_DURATION, durationText)
                            putString(EXTRA_ARTIST_ID, artistId)
                            putString(EXTRA_ALBUM_ID, albumId)
                            putString(EXTRA_SET_VIDEO_ID, setVideoId)
                            putBoolean(EXTRA_EXPLICIT, isExplicit ?: false)
                            putBoolean(EXTRA_IS_VIDEO, isVideo)
                            putBoolean(EXTRA_VIDEO_ORIGIN, isVideoOrigin)
                            putBoolean(EXTRA_IS_PODCAST, isPodcast)
                            putString(EXTRA_SOURCE_QUALITY, sourceQuality)
                            putBoolean(EXTRA_SOURCE_HI_RES, sourceHiRes)
                        },
                    )
                }
            }
            .build(),
    )
    .build()
    .also { item ->
        queueEntryId?.let { mediaItemEntryIds[item] = it }
        mediaItemTiers[item] = queueTier
    }
}

/**
 * The current song reopened through YouTube alone, bypassing every substitute
 * and quality-upgrade path.  The separate rendition tag is essential: the
 * base cache key may currently contain JioSaavn or module bytes, and resuming
 * that entry as though it were a YouTube WebM corrupts the stream.
 */
fun Song.toDirectYouTubeMediaItem(): MediaItem =
    toMediaItem().buildUpon()
        .setUri(directYouTubeUri())
        .build()

private fun Song.directYouTubeUri(): String =
    "bitchord://watch?v=$videoId${matchQuery()}&$DIRECT_YOUTUBE_PARAMETER=1&q=original"

/**
 * Whether there is a YouTube upload behind this song to go back *to* — the
 * question "Revert to original" only means something for.
 *
 * Offered for any track that has one rather than only for a track a quality
 * upgrade has visibly swapped, because the swap is not the only way to end up
 * on a copy that is wrong. A source ranked above YouTube gets first refusal on
 * every track — see [SourceResolver.substituteForYouTube] — so a song can be
 * playing JioSaavn's or a module's idea of it from its very first second, with
 * nothing on screen having changed and nothing to undo. Those are precisely the
 * ones worth doubting: the match is made on title, artist and runtime, and a
 * live version, a remaster or a different mix agreeing on all three is a
 * catalogue's ordinary business. The listener is the only one who can hear that
 * it is the wrong recording, and until this was always available they had no
 * way to say so.
 *
 * The three exclusions are all "there is no such upload", not "reverting would
 * be unwise":
 *
 *  - a track queued from a module's own catalogue has no YouTube id at all,
 *    only a source-and-track key that would build a nonsense URI;
 *  - a file on the device is identified by its own `content://` or `file://`
 *    URI, for the same reason;
 *  - a music video *is* the YouTube upload, so there is nowhere for it to go.
 *    Its catalogue match is a separate control with its own way back — see
 *    `VideoAudioVersionButton`.
 */
fun Song.hasYouTubeOriginal(): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("content://") &&
        !videoId.startsWith("file://") &&
        !isVideo &&
        SourceRegistry.parseTrackKey(videoId) == null

/** A playback URI carrying this is explicitly requested YouTube, never a substitute. */
const val DIRECT_YOUTUBE_PARAMETER = "direct_youtube"

/**
 * Which track a playback URI is for, as a media id — the inverse of the URI
 * [toMediaItem] builds, as far as the identity goes.
 *
 * Needed because most of what this app does to a track happens somewhere that
 * has only the URI: the resolver runs on ExoPlayer's loader thread with a
 * DataSpec in hand, and read-ahead means the track being fetched is usually not
 * the one playing. That is what makes it the answer to "whose log line is this"
 * — see [com.music.bitchord.data.TrackLog.about].
 *
 * Deliberately not the cache key, which looks similar and is not the same
 * thing: that one splits a track's renditions apart on purpose and spells a
 * source-backed track differently again, so filing lines under it would scatter
 * one song's story across several names.
 */
fun mediaIdIn(uri: Uri): String? = if (uri.authority == "source") {
    val configId = uri.getQueryParameter("s")
    val trackId = uri.getQueryParameter("t")
    if (configId != null && trackId != null) SourceRegistry.trackKey(configId, trackId) else null
} else {
    uri.getQueryParameter("v")
}

/**
 * Replaces the queue with [songs] and starts it.
 *
 * Suspending because of the mapping: [toMediaItem] is not the cheap struct copy
 * it looks like — it builds a URI and a metadata bundle per track, and asks
 * [Downloads] whether the file it has on record for the track is still on disk,
 * which is a `stat` per downloaded song. One track's worth of that is nothing.
 * A playlist's worth is hundreds of milliseconds of it, and run inline it lands
 * on the frame that handles the tap, so the page freezes before the music
 * starts. Built off the main thread and handed to the player back on it, which
 * is where Media3 requires the call to be made.
 */
suspend fun MediaController.playSongs(songs: List<Song>, startIndex: Int) {
    if (songs.isEmpty()) return
    sendCustomCommand(
        SessionCommand(ACTION_CLEAR_BOUNDED_CONTEXT, Bundle.EMPTY),
        Bundle.EMPTY,
    ).await()
    // A queue started while shuffle is on goes in shuffled rather than being
    // played out of order — see [QueueShuffle]. The track the user picked still
    // leads, so it ends up at the top instead of at [startIndex].
    val shuffled = QueueShuffle.enabled.value
    val items = withContext(Dispatchers.Default) {
        val songsWithIds = songs.map { song ->
            if (song.queueEntryId == null) song.copy(queueEntryId = java.util.UUID.randomUUID().toString()) else song
        }
        val contextEntries = songsWithIds.filter { it.queueTier == QueueTier.CONTEXT }
        val canonicalIndexMap = contextEntries.mapIndexed { idx, s -> s.queueEntryId!! to idx }.toMap()

        val queue = if (shuffled) {
            QueueShuffle.startingOrder(songsWithIds, startIndex.coerceIn(songsWithIds.indices))
        } else {
            songsWithIds
        }
        val mediaItems = queue.map { song ->
            val item = song.toMediaItem()
            val cIndex = if (song.queueTier == QueueTier.CONTEXT) {
                canonicalIndexMap[song.queueEntryId]
            } else null
            if (cIndex != null) QueueShuffle.withQueueMetadata(item, newCanonicalIndex = cIndex) else item
        }

        val canonicalMediaItems = contextEntries.mapIndexed { idx, s ->
            QueueShuffle.withQueueMetadata(s.toMediaItem(), newCanonicalIndex = idx)
        }
        QueueShuffle.setCanonicalContext(canonicalMediaItems)

        mediaItems
    }
    setMediaItems(items, queueStartIndex(startIndex, items.size, shuffled), 0L)
    prepare()
    play()
}

/**
 * The selected track is moved to the head when a new queue is shuffled, so
 * playback must begin there rather than at its index in the unshuffled list.
 */
internal fun queueStartIndex(requestedIndex: Int, itemCount: Int, shuffled: Boolean): Int =
    if (shuffled) 0 else requestedIndex.coerceIn(0, itemCount - 1)
