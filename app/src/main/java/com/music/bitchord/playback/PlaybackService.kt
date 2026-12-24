package com.music.bitchord.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.widget.Toast
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import com.music.bitchord.data.TelemetryProvenance
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.core.net.toUri
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.guava.future
import com.music.bitchord.playback.audio.DspChain
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.playback.cast.CastPlayback
import com.music.bitchord.playback.cast.CastSink
import com.music.bitchord.playback.cast.RemoteSpeaker
import com.music.bitchord.playback.cast.Speakers
import com.music.bitchord.playback.cast.CastStream
import com.music.bitchord.playback.audio.PrecisionAudioSink
import com.music.bitchord.playback.dsd.DsdExtractorsFactory
import com.music.bitchord.playback.audio.DirectAudioProbe
import com.music.bitchord.playback.audio.OutputNegotiator
import com.music.bitchord.playback.audio.PcmEncoding
import com.music.bitchord.playback.audio.SourceDescriptor
import com.music.bitchord.playback.audio.bitperfect.AndroidIdleReleaseScheduler
import com.music.bitchord.playback.audio.bitperfect.BitPerfectAudioSink
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.playback.audio.bitperfect.BitPerfectRoutingSink
import com.music.bitchord.playback.audio.bitperfect.DacVolume
import com.music.bitchord.playback.audio.bitperfect.usb.UsbDirectDevices
import com.music.bitchord.playback.audio.bluetooth.BluetoothAudioTracker
import com.music.bitchord.playback.audio.bluetooth.BluetoothTelemetry
import com.music.bitchord.MainActivity
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.partyQueueIndexOf
import com.music.bitchord.data.listentogether.partyUpcomingAfter
import com.music.bitchord.R
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.download.Downloads
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import com.music.bitchord.data.Http
import com.music.bitchord.auth.SignedIn
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.discord.discordAudioQualityLine
import com.music.bitchord.data.innertube.PlaybackTracker
import com.music.bitchord.data.stats.ListeningRecorder
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.usesDeviceLikes
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.data.remote.RemoteArtworkStore
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.scrobbling.ListenBrainzManager
import com.music.bitchord.data.scrobbling.ResonanceManager
import com.music.bitchord.data.scrobbling.ScrobbleRetry
import com.music.bitchord.data.scrobbling.ScrobbleManager
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.BitPerfectMode
import com.music.bitchord.data.settings.permits
import com.music.bitchord.data.settings.EqualizerMode
import com.music.bitchord.data.settings.OutputPcmMode
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import com.music.bitchord.playback.smart.VersionAudioAligner
import com.music.bitchord.ui.player.KaraokeStatus
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.hapticsFor
import com.music.bitchord.ui.player.clearPrefetchedPlayerArtwork
import com.music.bitchord.ui.player.discardBlockedAutoMixAmbient
import com.music.bitchord.ui.player.hasPrefetchedFullPlayerArtwork
import com.music.bitchord.ui.player.hasPreparedPlayerArtworkAmbient
import com.music.bitchord.ui.player.prefetchAutoMixMiniArtwork
import com.music.bitchord.ui.player.prefetchFullPlayerArtwork
import com.music.bitchord.ui.player.preparePlayerArtworkAmbient
import com.music.bitchord.ui.player.retainAutoMixPlayerAmbient
import com.music.bitchord.ui.player.retainAutoMixPlayerCover
import com.music.bitchord.widget.MediaWidget
import com.music.bitchord.widget.MediaWidgetSnapshot
import com.music.bitchord.wear.WearBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import com.music.bitchord.playback.karaoke.KaraokeMasks
import com.music.bitchord.playback.karaoke.TrackMasks
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.Locale
import java.util.UUID


/** Session command used by both the player UI and the media notification. */
const val ACTION_TOGGLE_AUTOPLAY = "com.music.bitchord.action.TOGGLE_AUTOPLAY"

/** Backoff before each retry of a failed bounded continuation page. */
private val BOUNDED_CONTINUATION_RETRIES_MS = longArrayOf(2_000L, 5_000L, 15_000L)

/** Session command used by album/playlist playback to install a bounded context. */
const val ACTION_START_BOUNDED_CONTEXT = "com.music.bitchord.action.START_BOUNDED_CONTEXT"
const val ACTION_CLEAR_BOUNDED_CONTEXT = "com.music.bitchord.action.CLEAR_BOUNDED_CONTEXT"
const val EXTRA_BOUNDED_CONTEXT_SONGS = "bitchord.boundedContext.songs"
const val EXTRA_BOUNDED_CONTEXT_START_INDEX = "bitchord.boundedContext.startIndex"
const val EXTRA_BOUNDED_CONTEXT_SOURCE_TITLE = "bitchord.boundedContext.sourceTitle"
const val EXTRA_BOUNDED_CONTEXT_SOURCE_TYPE = "bitchord.boundedContext.sourceType"
const val EXTRA_BOUNDED_CONTEXT_SOURCE_ID = "bitchord.boundedContext.sourceId"
const val EXTRA_BOUNDED_CONTEXT_CONTINUATION = "bitchord.boundedContext.continuation"

/** Session command used to smoothly swap the current track's version (film vs release). */
const val ACTION_SWAP_VERSION = "com.music.bitchord.action.SWAP_VERSION"
const val EXTRA_SWAP_MEDIA_ITEM = "bitchord.swap.media_item"

/** Session command used by the media notification's and the 4×1 widget's Favorite button. */
/** How long the service may stay in the foreground, paused, while the watch plays. */
private const val WATCH_SESSION_FOREGROUND_MS = 6 * 60 * 60 * 1000L

const val ACTION_TOGGLE_FAVORITE = "com.music.bitchord.action.TOGGLE_FAVORITE"

/** Session command used by the media notification's and the 4×1 widget's Shuffle button. */
const val ACTION_TOGGLE_SHUFFLE = "com.music.bitchord.action.TOGGLE_SHUFFLE"

/** Session actions exposed to Android Auto for the track that is playing. */
const val ACTION_START_STATION = "com.music.bitchord.action.START_STATION"
/** The car's Listen Together controls: start a party here, or leave the one this phone is in. */
const val ACTION_PARTY_START = "com.music.bitchord.action.PARTY_START"
const val ACTION_PARTY_LEAVE = "com.music.bitchord.action.PARTY_LEAVE"
const val ACTION_REVERT_TO_ORIGINAL = "com.music.bitchord.action.REVERT_TO_ORIGINAL"
const val ACTION_SWAP_TO_VERSION = "com.music.bitchord.action.SWAP_TO_VERSION"

/** Session commands bracketing an explicit radio queue replacement. */
const val ACTION_BEGIN_RADIO_QUEUE = "com.music.bitchord.action.BEGIN_RADIO_QUEUE"
const val ACTION_COMMIT_RADIO_QUEUE = "com.music.bitchord.action.COMMIT_RADIO_QUEUE"

/** Session command behind the player menu's "Upgrade quality". */
const val ACTION_UPGRADE_QUALITY = "com.music.bitchord.action.UPGRADE_QUALITY"

/**
 * App-side gate for explicit quality retries.
 *
 * Automatic upgrades never pass through this object. Returning the remaining
 * wait rather than a Boolean gives the log enough information to distinguish
 * a deliberate throttle from a search which failed to start.
 */
internal class ManualUpgradeThrottle(private val cooldownMs: Long) {
    private var lastAcceptedAtMs: Long? = null

    @Synchronized
    fun tryAcquire(nowMs: Long): Long {
        val previous = lastAcceptedAtMs
        if (previous != null) {
            val remaining = cooldownMs - (nowMs - previous)
            if (remaining > 0) return remaining
        }
        lastAcceptedAtMs = nowMs
        return 0L
    }
}


/**
 * Session command marking the span of a queue drag in the UI — see
 * [PartySync.beginQueueDrag]. Dragging a queue row sends a [Player.moveMediaItem]
 * per neighbour it crosses, same as before; what this brackets is only the
 * party publish those moves would otherwise trigger one at a time, so a jam
 * hears about the reorder once, when the row is dropped, not mid-drag.
 */
const val ACTION_QUEUE_DRAG = "com.music.bitchord.action.QUEUE_DRAG"
const val EXTRA_QUEUE_DRAG_ACTIVE = "bitchord.queueDrag.active"

/** Move an existing queue occurrence without resolving or copying its media source. */
const val ACTION_QUEUE_MOVE_TO_USER = "com.music.bitchord.action.QUEUE_MOVE_TO_USER"
const val EXTRA_QUEUE_MOVE_INDEX = "bitchord.queueMove.index"
const val EXTRA_QUEUE_MOVE_ENTRY = "bitchord.queueMove.entry"
const val EXTRA_QUEUE_MOVE_MEDIA = "bitchord.queueMove.media"

/**
 * Play a history row again from the queue screen, keeping later history as
 * history. Takes the same index/entry/media extras as [ACTION_QUEUE_MOVE_TO_USER].
 */
const val ACTION_QUEUE_REPLAY_HISTORY = "com.music.bitchord.action.QUEUE_REPLAY_HISTORY"

/** A full first page for an explicitly requested station. */
private const val INITIAL_STATION_TRACKS = 24

/**
 * How long a version switch will sit on a not-yet-downloaded opening before
 * it gives up on the head — [com.music.bitchord.playback.AudioCache.awaitAnalysisHead]
 * both starts the fetch and waits on it, so this is the wait a listener sees
 * with the bar running. Shared by the two heads, which are fetched in
 * parallel, so it bounds the pair rather than being paid twice.
 */
private const val ALIGNMENT_HEAD_TIMEOUT_MS = 20_000L

/**
 * How long the cross-correlation itself may take once both heads are on disk.
 * It is pure computation over two forty-five second windows, so a run that
 * takes this long has run into contention rather than hard work, and the
 * caller swaps without a shift instead of holding the track any longer.
 *
 * The margin exists because a result that arrives *after* this deadline is
 * discarded whole: the field log showed a measurement succeed 10 ms past a
 * tighter budget, and the swap still went out with no shift even though the
 * offset had been computed and cached. Better a longer bar than a wrong
 * second.
 */
private const val ALIGNMENT_MEASURE_TIMEOUT_MS = 30_000L

private fun Song.canStartStation(): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("content://") &&
        !videoId.startsWith("file://")

/**
 * Background playback via Media3. A [MediaLibraryService] gives us the media
 * notification, lockscreen/Bluetooth controls, and Android Auto surface for
 * free; UI processes attach with a MediaController.
 *
 * Queue items carry a `bitchord://watch?v=<videoId>` URI. The actual stream
 * URL is resolved lazily by [ResolvingDataSource] the moment ExoPlayer opens
 * the item — stream URLs expire after a few hours, so resolving at play time
 * (on Media3's loader thread, hence runBlocking is safe) keeps queues valid.
 *
 * A single ExoPlayer owns the queue and backs the session for the service's
 * whole life; [CrossfadeController] rides on top of it as volume automation.
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    /** Stable identity exposed to every MediaController; delegates change on handoff. */
    private var sessionFacade: StableSessionPlayer? = null
    private val searchRanked = ConcurrentHashMap<String, List<SearchResult>>()
    private val searchEmptyAt = ConcurrentHashMap<String, Long>()
    private val songCache = ConcurrentHashMap<String, Song>()

    /**
     * [YtMusicRepository.home] cached briefly for Android Auto's browse tree.
     *
     * Recents and Quick Picks each read the same home feed, and Auto re-runs
     * `onGetChildren` every time either folder is opened — including just
     * backing out and back in. Without this, one glance at Quick Picks after
     * Recents paid for the full three-way home fetch twice in a row, which is
     * most of what read as lag browsing the car UI. The window is short
     * enough that a pull-to-refresh-style wait for genuinely new content
     * never has to wait this long for it.
     */
    /**
     * [YtMusicRepository.recents] cached for Android Auto's browse tree.
     */
    private var cachedRecents: Pair<Long, List<Song>>? = null
    private var cachedRecentsCookie: String? = null
    private val recentsMutex = Mutex()
    private val RECENTS_CACHE_TTL_MS = 30_000L

    /** Null when the fetch failed or timed out, which the car must not show as "no songs". */
    private suspend fun cachedRecentsSongs(): List<Song>? = recentsMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.identity
        cachedRecents?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < RECENTS_CACHE_TTL_MS && songs.isNotEmpty() &&
                cachedRecentsCookie == cookie
            ) return songs
        }
        val songs = try {
            withTimeoutOrNull(4000L) {
                // history(), not recents(): recents() turns a failed fetch into an
                // empty success, which read as "nothing played" on weak car data.
                // The tab is signed-in only, which is all recents() adds.
                YtMusicRepository.history().getOrNull()
            }
        } catch (_: Exception) {
            null
        }
        // Fetched for an account that's no longer signed in: neither kept nor shown.
        if (cookie != com.music.bitchord.data.innertube.Innertube.identity) return null
        if (!songs.isNullOrEmpty()) {
            cachedRecents = SystemClock.elapsedRealtime() to songs
            cachedRecentsCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
        }
        songs
    }

    /**
     * [YtMusicRepository.quickPicks] cached for Android Auto's browse tree.
     * Excludes listening history songs to guarantee strictly unique data.
     */
    private var cachedQuickPicks: Pair<Long, List<Song>>? = null
    private var cachedQuickPicksCookie: String? = null
    private val quickPicksMutex = Mutex()
    private val QUICK_PICKS_CACHE_TTL_MS = 60_000L
    @Volatile private var quickPicksFailedAt = Long.MIN_VALUE / 2

    /** Null when the fetch failed or timed out, as with [cachedRecentsSongs]. */
    private suspend fun cachedQuickPicksSongs(): List<Song>? = quickPicksMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.identity
        cachedQuickPicks?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < QUICK_PICKS_CACHE_TTL_MS && songs.isNotEmpty() &&
                cachedQuickPicksCookie == cookie
            ) return songs
        }
        // The root's prewarm and the tab's own open would otherwise each wait out
        // a full timeout on a dead connection before the downloads fallback shows.
        if (SystemClock.elapsedRealtime() - quickPicksFailedAt < FAILURE_MEMO_MS) return null
        val recentsIds = snapshotRecents().mapTo(HashSet()) { it.videoId }
        val songs = try {
            withTimeoutOrNull(4000L) {
                // The FEmusic_home page the root's prewarm has just fetched, rather than a second
                // copy; without one, quickPicks fetches it. Inside the timeout, so a dead
                // connection still falls back to downloads after 4 s, not 4 s plus home's 2.5.
                val home = cachedHomeFeed()?.shelves
                YtMusicRepository.quickPicks(excludeSongIds = recentsIds, shelves = home).getOrNull()
            }
        } catch (_: Exception) {
            null
        }?.takeUnless {
            // quickPicks() hides a failed home fetch as an empty success, and a real
            // home feed is never empty: so empty is a failure, whatever the network says.
            it.isEmpty()
        }
        if (songs == null) quickPicksFailedAt = SystemClock.elapsedRealtime()
        if (cookie != com.music.bitchord.data.innertube.Innertube.identity) return null
        if (!songs.isNullOrEmpty()) {
            cachedQuickPicks = SystemClock.elapsedRealtime() to songs
            cachedQuickPicksCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
        }
        songs
    }

    /**
     * [YtMusicRepository.browseSongs] for Liked Music cached for Android Auto's browse tree.
     */
    private var cachedLiked: Pair<Long, List<Song>>? = null
    private var cachedLikedCookie: String? = null
    private var cachedLikedPage: YtMusicRepository.SongPage? = null

    private class ExpiredBrowseContextException :
        IllegalArgumentException("Browse context expired; reopen the folder")

    /** A play request that found nothing to play, e.g. a voice search with no match. */
    private class NothingToPlayException : IllegalStateException("Nothing to play")

    /** A locked party listener asked for something only the host can do. */
    private class PartyLockedException : IllegalStateException("Party controls are locked")

    /** "Play music" answered by playing the queue already loaded; nothing to replace. */
    private class PlayedInPlaceException : IllegalStateException("Already queued; playing in place")

    private data class AutoBrowseContext(
        val page: YtMusicRepository.SongPage,
        val cookie: String?,
        val source: QueueSource,
    )

    // Each browse response retains its own order, even if another client browses later.
    private val autoBrowseContexts = LinkedHashMap<String, AutoBrowseContext>()

    private fun autoBrowseItems(
        songs: List<Song>,
        source: QueueSource,
        continuation: String? = null,
        cookie: String? = com.music.bitchord.data.innertube.Innertube.identity,
        withShuffle: Boolean = false,
    ): List<MediaItem> {
        if (songs.isEmpty()) return emptyList()
        val context = AutoBrowseContext(YtMusicRepository.SongPage(songs, continuation), cookie, source)
        val token = synchronized(autoBrowseContexts) {
            val existing = autoBrowseContexts.entries.firstOrNull { it.value == context }
            if (existing != null) {
                // Re-insert to refresh MRU order in LinkedHashMap
                autoBrowseContexts.remove(existing.key)
                autoBrowseContexts[existing.key] = context
                existing.key
            } else {
                UUID.randomUUID().toString().also { key ->
                    if (autoBrowseContexts.size >= 32) autoBrowseContexts.remove(autoBrowseContexts.keys.first())
                    autoBrowseContexts[key] = context
                }
            }
        }
        val rows = songs.mapIndexed { index, song ->
            song.toMediaItem().buildUpon()
                .setMediaId(autoBrowseRowId(token, index, song.videoId, source.id))
                .build()
        }
        return if (withShuffle && songs.count { !it.isUnresolvedSpotify } >= 2) listOf(shuffleRow(autoShuffleId(token, source.id))) + rows else rows
    }

    /** Explore's categories, per account; YouTube changes them rarely, so they last the session. */
    @Volatile private var cachedExplore: Pair<String?, List<com.music.bitchord.data.model.MoodGenreSection>>? = null

    /** Null when the fetch failed or timed out, as with the other car lists. */
    private suspend fun cachedExploreSections(): List<com.music.bitchord.data.model.MoodGenreSection>? {
        val identity = com.music.bitchord.data.innertube.Innertube.identity
        cachedExplore?.takeIf { it.first == identity }?.let { return it.second }
        val sections = withTimeoutOrNull(4000L) { YtMusicRepository.moodAndGenres().getOrNull() } ?: return null
        if (identity == com.music.bitchord.data.innertube.Innertube.identity && sections.isNotEmpty()) cachedExplore = identity to sections
        return sections
    }

    /**
     * "Shuffle" at the head of a song list (#856): the whole list in random order, as the
     * Shuffle button on the phone's playlist page plays it. Android Auto draws no buttons on
     * a list (its browse actions are Automotive-only), so it's the first entry, with a red
     * tile where a song has its cover, so it reads as an action rather than a track.
     */
    private fun shuffleRow(mediaId: String): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(getString(R.string.shuffle))
                .setArtworkUri(Uri.parse("android.resource://$packageName/${R.drawable.ic_auto_shuffle_tile}"))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(
                    Bundle().apply {
                        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
                    },
                )
                .build(),
        )
        .build()
    private val likedMutex = Mutex()
    private val LIKED_CACHE_TTL_MS = 60_000L

    private suspend fun cachedLikedSongs(): List<Song>? = likedMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.identity
        if (cookie == null) {
            cachedLiked = null
            cachedLikedPage = null
            cachedLikedCookie = null
            return null
        }
        if (cachedLikedCookie != null && cachedLikedCookie != cookie) {
            cachedLikedPage = null
            cachedLiked = null
        }
        cachedLiked?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < LIKED_CACHE_TTL_MS && songs.isNotEmpty()) return songs
        }
        val page = try {
            withTimeoutOrNull(4000L) {
                val liked = YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC)
                liked.getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    ?: YtMusicRepository.browseSongs("LM").getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    ?: run {
                        val libPlaylists = YtMusicRepository.libraryPlaylists().getOrNull()
                        val likedCard = libPlaylists?.firstOrNull {
                            it.browseId == "VLLM" || it.title.contains("liked", ignoreCase = true)
                        }
                        val likedBrowseId = likedCard?.browseId
                        if (likedBrowseId != null) {
                            YtMusicRepository.browseSongs(likedBrowseId).getOrNull()?.takeIf { it.songs.isNotEmpty() }
                        } else null
                    }
                    ?: YtMusicRepository.browseSongs("FEmusic_liked_videos").getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    // Every route came back empty. If the main one failed outright that is
                    // "couldn't load" (null), not "no liked songs".
                    ?: if (liked.isFailure) null else YtMusicRepository.SongPage(emptyList(), null)
            }
        } catch (_: Exception) {
            null
        }
        // Fetched for an account that's no longer signed in: neither cached, seeded nor shown.
        if (cookie != com.music.bitchord.data.innertube.Innertube.identity) return null
        val songs = page?.songs ?: return null
        if (songs.isNotEmpty()) {
            cachedLikedPage = page
            cachedLiked = SystemClock.elapsedRealtime() to songs
            cachedLikedCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
            LikeState.seedLiked(songs.mapTo(HashSet()) { it.videoId })
        }
        songs
    }

    private var cachedHome: Pair<Long, com.music.bitchord.data.model.HomeFeed>? = null
    private var cachedHomeCookie: String? = null
    private val homeMutex = Mutex()
    private val HOME_CACHE_TTL_MS = 60_000L
    private val HOME_NETWORK_TIMEOUT_MS = 2_500L

    private suspend fun cachedHomeFeed(): com.music.bitchord.data.model.HomeFeed? = homeMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.identity
        cachedHome?.let { (at, feed) ->
            if (SystemClock.elapsedRealtime() - at < HOME_CACHE_TTL_MS && cachedHomeCookie == cookie) return feed
        }
        val feed = try {
            withTimeoutOrNull(HOME_NETWORK_TIMEOUT_MS) {
                YtMusicRepository.home().getOrNull()
            }
        } catch (_: Exception) {
            null
        } ?: return null
        if (cookie != com.music.bitchord.data.innertube.Innertube.identity) return null
        cachedHome = SystemClock.elapsedRealtime() to feed
        cachedHomeCookie = cookie
        feed
    }

    private var cachedPlaylistCards: Pair<Long, List<ShelfItem>>? = null
    private var cachedPlaylistCookie: String? = null
    private val playlistsMutex = Mutex()
    private val PLAYLISTS_CACHE_TTL_MS = 60_000L

    /** Null when the fetch failed or timed out, as with [cachedRecentsSongs]. */
    private suspend fun fetchPlaylistCards(): List<ShelfItem>? = try {
        withTimeoutOrNull(3_000L) {
            YtMusicRepository.libraryPlaylists().getOrNull()
                ?: YtMusicRepository.userPlaylists().getOrNull()?.map {
                    ShelfItem(
                        title = it.title,
                        subtitle = it.subtitle,
                        thumbnailUrl = it.thumbnailUrl,
                        videoId = null,
                        browseId = "VL${it.playlistId}",
                    )
                }
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun cachedPlaylistCards(): List<ShelfItem>? = playlistsMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.identity
        if (cookie == null) {
            cachedPlaylistCards = null
            cachedPlaylistCookie = null
            return null
        }
        if (cachedPlaylistCookie != null && cachedPlaylistCookie != cookie) {
            cachedPlaylistCards = null
        }
        cachedPlaylistCards?.let { (at, cards) ->
            if (SystemClock.elapsedRealtime() - at < PLAYLISTS_CACHE_TTL_MS && cards.isNotEmpty()) return cards
        }
        val cards = fetchPlaylistCards()
        if (cookie != com.music.bitchord.data.innertube.Innertube.identity) return null
        if (!cards.isNullOrEmpty()) {
            cachedPlaylistCards = SystemClock.elapsedRealtime() to cards
            cachedPlaylistCookie = cookie
        }
        cards
    }

    // After an account switch the old account's lists are not shown, even briefly.
    private fun snapshotRecents(): List<Song> =
        ofAccount(cachedRecents?.second, cachedRecentsCookie, com.music.bitchord.data.innertube.Innertube.identity).orEmpty()
    private fun snapshotQuickPicks(): List<Song> =
        ofAccount(cachedQuickPicks?.second, cachedQuickPicksCookie, com.music.bitchord.data.innertube.Innertube.identity).orEmpty()
    // Signed out has no Liked songs or playlists of its own.
    private fun snapshotLiked(): List<Song> =
        com.music.bitchord.data.innertube.Innertube.identity?.let { ofAccount(cachedLiked?.second, cachedLikedCookie, it) }.orEmpty()
    private fun snapshotPlaylistCards(): List<ShelfItem> =
        com.music.bitchord.data.innertube.Innertube.identity?.let { ofAccount(cachedPlaylistCards?.second, cachedPlaylistCookie, it) }.orEmpty()
    // Any age is fine for an offline fallback; another account's feed is not.
    private fun snapshotHome(): com.music.bitchord.data.model.HomeFeed? =
        ofAccount(cachedHome?.second, cachedHomeCookie, com.music.bitchord.data.innertube.Innertube.identity)

    private fun isFresh(at: Long, ttlMs: Long): Boolean =
        SystemClock.elapsedRealtime() - at < ttlMs

    private fun isRecentsFresh(): Boolean =
        cachedRecents?.let { (at, songs) -> songs.isNotEmpty() && isFresh(at, RECENTS_CACHE_TTL_MS) } ?: false

    private fun isQuickPicksFresh(): Boolean =
        cachedQuickPicks?.let { (at, songs) -> songs.isNotEmpty() && isFresh(at, QUICK_PICKS_CACHE_TTL_MS) } ?: false

    private fun isLikedFresh(): Boolean =
        snapshotLiked().isNotEmpty() && cachedLiked?.let { (at, _) -> isFresh(at, LIKED_CACHE_TTL_MS) } == true

    private fun isPlaylistsFresh(): Boolean =
        snapshotPlaylistCards().isNotEmpty() && cachedPlaylistCards?.let { (at, _) -> isFresh(at, PLAYLISTS_CACHE_TTL_MS) } == true

    private fun refreshFolderInBackground(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: LibraryParams?,
        fetch: suspend () -> Int,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val freshCount = fetch()
                if (freshCount > 0) {
                    withContext(Dispatchers.Main) { session.notifyChildrenChanged(browser, parentId, freshCount, params) }
                }
            } catch (_: Exception) {
                // The existing snapshot remains usable when revalidation fails.
            }
        }
    }

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val bluetoothTracker by lazy { BluetoothAudioTracker(this) }
    private var currentAudioInputFormat: Format? = null
    private val outputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            queueUndoRouteRevision++
            invalidateQueueUndo()
            // Plugging something in moves the music to it. Always — a choice
            // made an hour ago about the speaker is not a standing instruction
            // to ignore the headphones now going in, and there is no row in the
            // picker for "go back to following the system", so a stuck choice
            // would be a picker that had quietly broken the obvious behaviour.
            AudioRouting.forget()
            resumeAfterBluetoothAudioConnects(addedDevices)
            requestOutputReconfiguration()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            queueUndoRouteRevision++
            invalidateQueueUndo()
            // A chosen output that has been unplugged is no longer a choice.
            // Left set, its id matches nothing — and ids are reused, so it
            // would eventually match whatever device the framework hands that
            // number to next. See [AudioRouting].
            if (removedDevices.any { it.id == AudioRouting.selectedId.value }) {
                AudioRouting.forget()
            }
            removedDevices.forEach { connectedBluetoothSinks.remove(it.id) }
            requestOutputReconfiguration()
        }
    }

    /**
     * The player the session is on. Swaps with [spare] at every crossfade — see
     * [adoptPlayer] — so anything reading it must read it *now* rather than
     * capturing it.
     */
    private var player: ExoPlayer? = null

    /**
     * Whether the listener intentionally paused playback, so a Bluetooth
     * connection must not unexpectedly resume it. Programmatic pauses (such as
     * the becoming-noisy pause on a disconnect) do not set this.
     */
    private var manuallyPaused: Boolean = false

    private fun isBluetoothAudioOutput(info: AudioDeviceInfo): Boolean =
        info.isSink && AudioRouting.kindOf(info.type) == AudioRouting.Kind.BLUETOOTH

    /**
     * Bluetooth sinks already known to be connected. Registering
     * [outputDeviceCallback] reports every device that is connected at that
     * moment as "added", so without this, opening the app with headphones
     * already paired would start the restored queue on its own.
     */
    private val connectedBluetoothSinks = HashSet<Int>()

    private fun resumeAfterBluetoothAudioConnects(added: Array<out AudioDeviceInfo>) {
        val fresh = added.filter { isBluetoothAudioOutput(it) && connectedBluetoothSinks.add(it.id) }
        if (fresh.isEmpty()) return
        if (!AppSettings.autoPlayOnBluetoothConnection.value || manuallyPaused) return
        val p = mediaSession?.player ?: return
        if (p.currentMediaItem == null) return
        if (!p.isPlaying && p.playbackState != Player.STATE_ENDED) p.play()
    }

    /**
     * The idle player. Between transitions it holds nothing; to arm one,
     * [CrossfadeController] loads it with the queue positioned on the incoming
     * track.
     */
    private var spare: ExoPlayer? = null

    private var crossfade: CrossfadeController? = null

    // Owned by the main-thread crossfade controller, read by both playback threads.
    @Volatile private var needsAutoMixAudioClock = false

    /**
     * What the players currently in hand were built for.
     *
     * Read at construction rather than per buffer because it decides whether
     * Media3 may open a float AudioTrack at all, which cannot be changed under
     * a running renderer. Moving the setting therefore rebuilds both players.
     */
    private var configuredFloatOutput = false
    private var outputReconfigureJob: Job? = null

    /**
     * One audio-processor set per player, because both carry per-sink state — a
     * delay line, filter memory — that two sinks cannot share.
     *
     * The `A`/`B` pair is fixed to the players that own them; [activeFilter] and
     * [spareFilter] are the *roles*, and they trade places at every handoff
     * along with the players. Everything downstream talks in roles.
     */
    private val spatialAudioProcessorA = SpatialAudioProcessor()
    private val spatialAudioProcessorB = SpatialAudioProcessor()
    private val equalizerProcessorA = EqualizerProcessor()
    private val equalizerProcessorB = EqualizerProcessor()
    private val transitionFilterA = TransitionFilterProcessor()
    private val transitionFilterB = TransitionFilterProcessor()

    /**
     * Loudness normalization, one per player like the other stages — see
     * [LoudnessProcessor] for why it stopped being a single session effect.
     * Paired to the players through [activeFilter]'s role rather than tracked
     * as roles of their own: see [activeLoudness].
     */
    private val loudnessA = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
    private val loudnessB = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
    private val karaokeA = KaraokeProcessor()
    private val karaokeB = KaraokeProcessor()
    private val karaokeMasks by lazy { KaraokeMasks(this) }
    private var karaokeTrack: TrackMasks? = null
    private var karaokeSilentTicks = 0
    private var loudnessRetryJob: Job? = null

    /** The platform audio session currently advertised to system audio tools. */
    private var advertisedAudioEffectSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    /**
     * Whether the format currently arriving at the active player's decoder
     * is Dolby Atmos (E-AC-3 JOC). Widening a JOC stream would fight the
     * object-based mix Dolby already spatializes, so the effect is forced
     * off for as long as this is true — see [applySpatialAudioEnabled].
     */
    private var activeTrackIsDolbyAtmos = false

    private var activeFilter: TransitionFilterProcessor = transitionFilterA
    private var spareFilter: TransitionFilterProcessor = transitionFilterB

    /**
     * The loudness stage on the session player. Read off [activeFilter]'s role,
     * which every handoff, version swap and rebuild already keeps right, so the
     * two can never disagree about which sink is which.
     */
    private fun activeLoudness(): LoudnessProcessor =
        if (activeFilter === transitionFilterA) loudnessA else loudnessB

    private fun spareLoudness(): LoudnessProcessor =
        if (activeFilter === transitionFilterA) loudnessB else loudnessA

    /** Karaoke's stage on the session player, by the same role as [activeLoudness]. */
    private fun activeKaraoke(): KaraokeProcessor =
        if (activeFilter === transitionFilterA) karaokeA else karaokeB

    /**
     * Points Karaoke at the session player's track. Only the session player's deck cuts:
     * under Karaoke nothing is mixed, so the spare never plays.
     *
     * The cut stays in the chain for as long as Karaoke is on, and a track the lyrics view
     * hasn't found word-timed lyrics for plays at level 1, which is the original exactly.
     * Gliding the level rather than taking the stage out means lyrics found a second late
     * don't move the audio.
     */
    private fun syncKaraoke() {
        val exoPlayer = player ?: return
        val on = AppSettings.karaokeEnabled.value
        val active = activeKaraoke()
        val spare = if (active === karaokeA) karaokeB else karaokeA
        spare.enabled = false
        spare.setSources(null, null)
        active.enabled = on
        if (!on) {
            active.setSources(null, null)
            karaokeTrack = null
            karaokeSongId = null
            karaokeMasks.stop()
            return
        }
        val item = exoPlayer.currentMediaItem
        if (karaokeSongId == null) karaokeSongId = item?.mediaId
        active.levels = AppSettings.karaokeMix.value.stemLevels()
        // Nothing for the next track: Karaoke goes off when it starts (see karaokeSongId),
        // and its stems are the expensive part of the whole feature.
        val (current, upcoming) = karaokeMasks.follow(item?.karaokeItem(exoPlayer.duration), null)
        karaokeTrack = current
        active.setSources(current, upcoming)
    }

    /**
     * The song Karaoke was switched on for. Karaoke is a choice made for one song: when a
     * different one starts, [onTrackBecameCurrent] switches it off rather than carry the
     * cut on into whatever plays next. The same song again (repeat one) keeps it.
     */
    private var karaokeSongId: String? = null

    /** The sliders in the stem separator's order. */
    private fun com.music.bitchord.ui.player.KaraokeMix.stemLevels(): FloatArray =
        FloatArray(com.music.bitchord.playback.karaoke.StemSeparator.STEMS).also {
            it[com.music.bitchord.playback.karaoke.StemSeparator.DRUMS] = drums
            it[com.music.bitchord.playback.karaoke.StemSeparator.BASS] = bass
            it[com.music.bitchord.playback.karaoke.StemSeparator.OTHER] = other
            it[com.music.bitchord.playback.karaoke.StemSeparator.VOCALS] = vocals
        }

    private fun MediaItem.karaokeItem(durationMs: Long): KaraokeMasks.Item? {
        val uri = localConfiguration?.uri ?: return null
        val seconds = durationMs.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: 0.0
        return KaraokeMasks.Item(mediaId, uri, seconds)
    }

    /** Tells the masks where the player is and the button what Karaoke is doing. */
    private fun publishKaraoke() {
        val exoPlayer = player ?: return
        val track = karaokeTrack
        track?.playheadAt(exoPlayer.currentPosition / 1000.0)
        // A tick or two of grace: the stage only reports once audio has been through it.
        karaokeSilentTicks = if (exoPlayer.isPlaying && !activeKaraoke().running) karaokeSilentTicks + 1 else 0
        AppSettings.karaokeStatus.value = when {
            track?.failed == true -> KaraokeStatus.Failed
            karaokeSilentTicks > 2 -> KaraokeStatus.NotOnThisOutput
            track?.ready == true && !karaokeMasks.awaitingModel -> KaraokeStatus.Singing
            else -> KaraokeStatus.Preparing
        }
    }

    /** Automix's DSP analyzer — see [com.music.bitchord.playback.smart.TrackAnalyzer]. */
    private val trackAnalyzer = com.music.bitchord.playback.smart.TrackAnalyzer(this, AudioCache)

    /** Buzzes when playback pauses, resumes or moves to another track. */
    private val playbackHaptics by lazy { hapticsFor(this) }

    /** Shared with the crossfade's tail player, so both read the same disk cache. */
    private var mediaSourceFactory: DefaultMediaSourceFactory? = null

    /** Last sampled position of the playing track, in seconds. */
    private var lastPositionSeconds = 0L

    /** When the current track was chosen, for the time-to-first-audio log. */
    private var trackSelectedAt: Long? = null

    /**
     * The last track that actually made a sound, which is how [recoverFrom]
     * tells "this never started" from "this died in the middle".
     *
     * Deliberately a mediaId rather than a flag that gets cleared on every
     * transition. A retry *is* a seek, so a transition fires for it — the same
     * trap [recoveries] fell into — and a flag cleared there would make a track
     * that failed twenty seconds in look like a track that never began, which is
     * precisely the case that must not be skipped past. Holding the id instead
     * means the queue moving to a different track invalidates it for free, and
     * nothing has to be cleared anywhere.
     *
     * The one thing it is deliberately wrong about: a track played earlier in
     * the session and returned to — by repeat-one, by the previous button —
     * still counts as audible, so a later failure to start it is only retried
     * and not skipped. That errs towards leaving the listener where they are,
     * which is the safe direction for a queue.
     */
    private var audibleMediaId: String? = null

    /**
     * How many tracks in a row have been skipped for a plain playback error,
     * reset the moment anything actually plays — see [MAX_CONSECUTIVE_SKIPS].
     */
    private var consecutiveErrorSkips = 0

    private var scrobbleManager: ScrobbleManager? = null
    private var listenBrainzSong: Song? = null

    private var listenBrainzStartMs: Long = 0L

    private var listenBrainzDurationMs: Long? = null

    /**
     * The percentage-threshold scrobble timer for the current track.
     *
     * Fires [fireResonanceThreshold] once per play. [resonanceCountedStartMs]
     * is the start time ([listenBrainzStartMs]) of the play it already counted,
     * so a pause/resume cycle never counts it twice, and the end-of-track,
     * queue-end and shutdown submits skip it. The outbox cannot dedupe those:
     * a delivered listen leaves the queue, so a second copy would be sent too.
     */
    private var resonanceThresholdJob: Job? = null
    private var resonanceCountedStartMs: Long = 0L

    /** Whether the play that began at [startMs] was already counted at its threshold. */
    private fun resonanceAlreadyCounted(startMs: Long): Boolean =
        startMs > 0L && resonanceCountedStartMs == startMs

    /**
     * The gateway connection publishing what's playing to Discord, or null when
     * the feature is off or no account is connected. See [DiscordRPC].
     */
    private var discordRpc: DiscordRPC? = null

    /**
     * The in-flight presence push. Held so the next one can cancel it: the
     * pushes hit the network — the artwork has to be mirrored onto Discord's CDN
     * before the activity can name it — and a skipped-through queue would
     * otherwise land its presences in whatever order the requests happened to
     * finish in, leaving the profile on a track the listener passed seconds ago.
     */
    private var discordUpdateJob: Job? = null

    /**
     * Whether a presence has been published and not yet taken down.
     *
     * Tracked because [KizzyRPC.close] — which is what clears the card — opens a
     * gateway connection first if one isn't already up. Clearing unconditionally
     * would therefore dial Discord for the sole purpose of sending it nothing,
     * every time playback paused without a presence ever having been set.
     */
    private var discordPresenceUp = false

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /** Canonical context owner for the active local bounded album/playlist. */
    private val boundedContextRegistry = ContextRegistry { snapshot ->
        scope.launch {
            val window = boundedContextWindow ?: return@launch
            if (snapshot.contextToken != boundedContextToken) return@launch
            window.extendTo(snapshot.songs.size)
            boundedContextRequest?.let { BoundedContextRequests.publish(it, snapshot) }
            player?.let(::saveBoundedContextSnapshot)
            scheduleBoundedContextTopUp()
        }
    }

    private var boundedContextWindow: QueueWindow? = null
    private var boundedContextToken: String? = null
    private var boundedContextSource: QueueSource? = null
    private var boundedContextRequest: BoundedContextRequests.Request? = null
    private var boundedCanonicalJob: Job? = null
    private var boundedContinuationJob: Job? = null
    private var boundedTopUpJob: Job? = null
    /** Coalesced bounded edits waiting for CrossfadeController settlement. */
    private var boundedEditState = BoundedQueueEditState()

    private val localBitrateCache = ConcurrentHashMap<String, Int>()

    /** [measuredStreamKbps]'s answers, keyed by rendition URI, and the ones still being read. */
    private val measuredBitrateCache = ConcurrentHashMap<String, Int>()
    private val measuringBitrate: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * The stream resolver the player's own data source runs, kept so a Cast
     * receiver can be handed the URL it would have produced — see
     * [resolveForCast]. Null until [onCreate] has built it.
     */
    private var streamResolver: ResolvingDataSource.Resolver? = null

    /**
     * What plays on a Cast receiver, when the music is on one. The phone's
     * player keeps the queue and is held paused; this is what the session
     * player answers with in the meantime. See [CastPlayback].
     */
    private val castPlayback = CastPlayback(
        scope = scope,
        localPlayer = { player },
        resolve = ::resolveForCast,
        say = { message -> Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show() },
    )

    /**
     * The BitChord watch app as the speaker — the same model as Cast: the phone
     * keeps the queue paused, the watch plays it and owns the clock. See
     * [WearBridge.createSpeaker].
     */
    private val watchSpeaker by lazy {
        WearBridge.createSpeaker(this, scope, localPlayer = { player }, onChanged = { publishWidgetState() })
    }

    /**
     * The BitChord desktop app on the same network as the speaker — Cast's
     * model again, over BitChord Connect. See [com.music.bitchord.connect.PcSpeaker].
     */
    private val pcSpeaker by lazy {
        com.music.bitchord.connect.LanConnect.createSpeaker(localPlayer = { player }, onChanged = { publishWidgetState() })
    }

    /** Every remote speaker, as the one the session player reports. */
    private val speakers by lazy { Speakers(listOf(castPlayback, watchSpeaker, pcSpeaker)) }

    /**
     * Binds playback to a Listen Together party, when there is one.
     *
     * Here rather than in the UI because a party has to outlive the app
     * being backgrounded and the screen going off — see [PartySync].
     */
    private var partySync: PartySync? = null

    /** Commands exposed as the secondary buttons on the media notification. */
    private val boundedContextCommand = SessionCommand(ACTION_START_BOUNDED_CONTEXT, Bundle.EMPTY)
    private val clearBoundedContextCommand = SessionCommand(ACTION_CLEAR_BOUNDED_CONTEXT, Bundle.EMPTY)
    private val favoriteCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    private val autoplayCommand = SessionCommand(ACTION_TOGGLE_AUTOPLAY, Bundle.EMPTY)
    private val shuffleCommand = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
    private val startStationCommand = SessionCommand(ACTION_START_STATION, Bundle.EMPTY)
    private val partyStartCommand = SessionCommand(ACTION_PARTY_START, Bundle.EMPTY)
    private val partyLeaveCommand = SessionCommand(ACTION_PARTY_LEAVE, Bundle.EMPTY)
    private val revertToOriginalCommand = SessionCommand(ACTION_REVERT_TO_ORIGINAL, Bundle.EMPTY)
    private val swapToVersionCommand = SessionCommand(ACTION_SWAP_TO_VERSION, Bundle.EMPTY)
    private val beginRadioQueueCommand = SessionCommand(ACTION_BEGIN_RADIO_QUEUE, Bundle.EMPTY)
    private val commitRadioQueueCommand = SessionCommand(ACTION_COMMIT_RADIO_QUEUE, Bundle.EMPTY)
    private val upgradeQualityCommand = SessionCommand(ACTION_UPGRADE_QUALITY, Bundle.EMPTY)
    private val swapVersionCommand = SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY)
    private val queueDragCommand = SessionCommand(ACTION_QUEUE_DRAG, Bundle.EMPTY)
    private val queueMoveToUserCommand = SessionCommand(ACTION_QUEUE_MOVE_TO_USER, Bundle.EMPTY)
    private val queueReplayHistoryCommand = SessionCommand(ACTION_QUEUE_REPLAY_HISTORY, Bundle.EMPTY)
    private val queueMoveMutex = Mutex()
    private val queueRemoveUndoCommand = SessionCommand(ACTION_QUEUE_REMOVE_WITH_UNDO, Bundle.EMPTY)
    private val queueRemoveEntriesUndoCommand = SessionCommand(ACTION_QUEUE_REMOVE_ENTRIES_WITH_UNDO, Bundle.EMPTY)
    private val queueClearUndoCommand = SessionCommand(ACTION_QUEUE_CLEAR_WITH_UNDO, Bundle.EMPTY)
    private val queueUndoCommand = SessionCommand(ACTION_QUEUE_UNDO, Bundle.EMPTY)

    private data class QueueUndoFingerprint(
        val player: ExoPlayer,
        val items: List<MediaItem>,
        val currentIndex: Int,
        val repeatMode: Int,
        val playWhenReady: Boolean,
        val contextToken: String?,
        val contextRegistryToken: String?,
        val contextVersion: Long?,
        val window: QueueWindowSnapshot?,
        val edits: BoundedQueueEditState,
        val source: QueueSource?,
        val sourceConfigs: List<*>,
        val routeRevision: Long,
        val castActive: Boolean,
        val watchActive: Boolean,
        val outputId: Int?,
        val selectedOutputId: Int?,
        val partyCode: String?,
        val partyQueueSeq: Long,
        val partyPlaybackSeq: Long,
        val partyPlaybackQueueSeq: Long,
        val controlsLocked: Boolean,
    )

    private data class QueueUndoEdit(
        val token: String,
        val before: QueueUndoFingerprint,
        val positionMs: Long,
        val removedCurrent: Boolean,
        val after: QueueUndoFingerprint,
        val expiresAt: Long,
    )

    /** Only a matching restoration event batch may bypass pruning/cursor advancement. */
    private data class QueueUndoRestoreBatch(val player: ExoPlayer, val items: List<MediaItem>, val index: Int) {
        var applying = true
        val settled = CompletableDeferred<Unit>()
        fun matches(active: ExoPlayer): Boolean = player === active &&
            active.currentMediaItemIndex == index && active.mediaItemCount == items.size &&
            items.indices.all { active.getMediaItemAt(it) === items[it] }
    }

    private var queueUndoEdit: QueueUndoEdit? = null
    private var queueUndoExpiryJob: Job? = null
    private var queueUndoRestoreBatch: QueueUndoRestoreBatch? = null
    private var queueUndoRouteRevision = 0L
    private var queueUndoInvalidationRevision = 0L
    private var queueUndoMutationSettled: CompletableDeferred<Unit>? = null

    private var favoriteActionJob: Job? = null
    private var stationActionJob: Job? = null
    private var autoplayLoadJob: Job? = null
    /** Rate limit for listener-requested retries; automatic upgrades do not touch it. */
    private val manualUpgradeThrottle = ManualUpgradeThrottle(MANUAL_UPGRADE_COOLDOWN_MS)
    /** The upcoming ids read-ahead was last asked to warm, so an unchanged queue isn't asked again. */
    private var preferredPrefetchRequest: List<String>? = null
    private var autoplaySeed: String? = null

    /** Index in the live queue represented by entry zero of the persisted window. */
    private var persistedQueueStart = 0

    /**
     * What AutoPlay had queued when repeat-all was switched on, held so
     * switching it off again puts back the same tracks rather than a fresh
     * mix.
     *
     * Repeat-all loops the queue as it stands, so AutoPlay's endless supply of
     * new tracks comes out of it first — see [onRepeatModeChanged]. Fetching a
     * replacement mix afterwards is the obvious thing to do and the wrong one:
     * the track that was queued next has usually been analysed for the
     * transition into it by then (see
     * [com.music.bitchord.playback.smart.TrackAnalyzer]), and a different track
     * in its place means that several-second decode is spent again, on a song
     * that is now much closer than it was. Turning repeat on and back off
     * should leave the queue where it found it.
     */
    private var repeatAllStash: List<MediaItem> = emptyList()

    /**
     * The track that was playing when [repeatAllStash] was taken. The stash
     * describes what came after *that* track, so it is only put back if the
     * queue has not moved on in the meantime.
     */
    private var repeatAllStashSeed: String? = null

    /**
     * The last repeat mode seen, so [onRepeatModeChanged] can tell which
     * direction the change went in: the callback reports where the player has
     * arrived, and leaving repeat-all is the half that has to restore.
     */
    private var lastRepeatMode = Player.REPEAT_MODE_OFF

    /**
     * Every song AutoPlay has offered or played this service instance, kept
     * only so "don't repeat suggestions" has something to check against once
     * a song scrolls out of the live queue or the queue itself is replaced.
     * Never persisted — a fresh process means a fresh session.
     */
    private val sessionSongHistory = mutableListOf<Song>()

    private var serviceLyricsJob: Job? = null
    private var serviceLyrics: List<LyricLine>? = null
    /** The song [serviceLyrics] belong to: the previous track's lines never time against the next one. */
    private var serviceLyricsFor: String? = null
    private var lastPublishedSubtitle: String? = null
    private var lyricsTickerJob: Job? = null

    /**
     * Everything the service books against the player it is currently on.
     *
     * A field rather than an anonymous object registered once, because the
     * session moves between two players at every crossfade — see [adoptPlayer]
     * — and this has to move with it. It is attached to exactly one player at a
     * time: the one [player] names.
     */
    private val playbackListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val activePlayer = this@PlaybackService.player ?: return
            if (player === activePlayer) updateAudioEffectSession(activePlayer)
            if (player === activePlayer) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                    )
                ) refreshNextArtwork(activePlayer)
                queueUndoMutationSettled?.complete(Unit)
                queueUndoRestoreBatch?.takeIf { it.matches(activePlayer) }?.settled?.complete(Unit)
            }
            checkQueueUndoValidity()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // The only number that describes what a listener actually
            // waits through. Every other timing in this app measures one
            // leg of getting a track started — a resolve, a client walk, an
            // extraction — and a leg being fast has repeatedly turned out
            // to say nothing about whether sound arrived quickly, because
            // the legs that were measured were the ones running in the
            // background for tracks nobody was waiting on.
            if (isPlaying) {
                trackSelectedAt?.let {
                    TrackLog.d(
                        "BitChord",
                        "TIMING first audio: ${SystemClock.elapsedRealtime() - it}ms since track selected",
                        about = exoPlayer.currentMediaItem?.mediaId,
                    )
                    trackSelectedAt = null
                }
                // Sound is out of the speaker, so whatever happens to this track
                // from here is a failure mid-song. Also the one thing that can
                // say the queue is not simply unplayable end to end.
                audibleMediaId = exoPlayer.currentMediaItem?.mediaId
                consecutiveErrorSkips = 0
            }
            if (isPlaying) registerCurrentPlay()
            // Nothing to read ahead for while paused, and a pause is often
            // the last thing that happens before the process goes idle.
            if (isPlaying) prefetchAround(exoPlayer) else cancelPrefetch()
            if (isPlaying) lookForBetterCopy(exoPlayer)
            updateSmartBufferHold(exoPlayer)
            // Buffering begins when the track actually plays, not when it is
            // merely cued: a paused queue restored at boot should not spend
            // data on a song nobody has started.
            if (isPlaying) maybeStartSmartBuffer()
            savePlaybackState(exoPlayer)
            // Not strictly needed for the glyph — onPlayWhenReadyChanged has
            // already flipped that — but this is where hasNext/hasPrevious and
            // the artwork are known to be settled.
            publishWidgetState()

            val song = exoPlayer.currentMediaItem?.toSong()
            val durationMs = exoPlayer.duration.takeIf { it > 0 }
            scrobbleManager?.onPlayerStateChanged(isPlaying, song, durationMs)

            // The listening record has to be told a pause happened, not merely
            // stop being told about play: its sampler measures the gap between
            // ticks, and an unclosed one across a pause is an afternoon on the
            // lock screen arriving as an afternoon of listening.
            if (!isPlaying) ListeningRecorder.onStopped()
            if (!isPlaying) resonanceThresholdJob?.cancel()

            // ListenBrainz: "now playing" on play/resume too, not just on
            // transition — a track started from idle or resumed from pause
            // otherwise stays silent on the site.
            if (isPlaying && song != null) {
                if (listenBrainzSong?.videoId != song.videoId || listenBrainzStartMs == 0L) {
                    listenBrainzSong = song
                    listenBrainzStartMs = System.currentTimeMillis()
                    listenBrainzDurationMs = durationMs
                } else if (listenBrainzDurationMs == null) {
                    listenBrainzDurationMs = durationMs
                }
                submitListenBrainzPlayingNow(song, exoPlayer.currentPosition, durationMs)
                submitResonancePlayingNow(song, exoPlayer.currentPosition, durationMs)
            }

            // Discord: a pause has to clear the presence, not just stop
            // refreshing it. Discord's countdown runs on its own clock from the
            // timestamps it was given, so a presence left up while paused goes
            // on advancing through a song that has stopped — and finishes it.
            if (isPlaying) {
                pushDiscordPresence(exoPlayer)
                startLyricsTicker()
            } else {
                clearDiscordPresence()
                stopLyricsTicker()
            }
        }

        /**
         * The one callback the home-screen widget can be driven from.
         *
         * `onIsPlayingChanged` is too late by seconds: this app resolves a
         * stream before it can buffer one, and for a YouTube track that means a
         * NewPipe extraction, all of which happens with `isPlaying` still false.
         * A widget keyed on that answers a tap on play by leaving the play glyph
         * exactly where it was — the control reads as broken, and the obvious
         * response is to tap it again. `playWhenReady` flips on the command, not
         * on the audio, which is what the media notification shows too.
         */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // A pause or resume the listener asked for, or one that arrived
            // from a headset, the notification or audio focus. The queue
            // running out is not a pause: the next track is about to arrive.
            if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                playbackHaptics.playPlayback(if (playWhenReady) Haptic.Resume else Haptic.Pause)
            }
            // The audio controller may use an end-of-item hold to hand off late.
            if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                crossfade?.cancelAutoMixVisual()
            }
            // Something started the phone's own player while a receiver is the
            // speaker — an internal path, since the session player's door
            // already sends a listener's play to the receiver. The phone goes
            // quiet again and the receiver is asked instead.
            if (playWhenReady) player?.let(speakers::onLocalStartedPlaying)
            publishWidgetState(playing = playWhenReady)
            // The only place the *reason* can be read. A party has to tell a
            // pause the listener asked for from one another app imposed, and
            // [Player] does not keep the answer around to be asked later.
            partySync?.onPlayWhenReadyChanged(playWhenReady, reason)
        }

        /**
         * A seek is the one change to a playing track that no other callback
         * reports, and the only one Discord cannot work out for itself: its bar
         * is drawn from two absolute instants, so moving the playhead without
         * sending new ones leaves the profile counting down from where the
         * listener no longer is.
         */
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val exoPlayer = player ?: return
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                invalidateQueueUndo()
                lastSeekAt = SystemClock.elapsedRealtime()
                if (exoPlayer.isPlaying) pushDiscordPresence(exoPlayer)
                updateLyricSubtitle()
                // The watch extrapolates its progress ring from the last
                // position it was given, the same way Discord does.
                WearBridge.republish(this@PlaybackService, exoPlayer)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            invalidateQueueUndo()
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // The new track's subtitle and queue title now, not on the next lyric tick:
            // that ticker only runs while playing, so a change while paused kept the old ones.
            updateLyricSubtitle()
            // A quality swap replaces the playing item, which Media3
            // reports here as a playlist change — indistinguishable, from
            // this callback's point of view, from the queue moving on. It
            // is not the queue moving on: it is the same song, at the same
            // position, from a better source. Letting the bookkeeping below
            // run for it scrobbled the track twice, wrote a second history
            // entry, resubmitted it to ListenBrainz and closed out its
            // play count mid-play — all of which happened, and all of which
            // are invisible until someone reads their listening history.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                mediaItem?.mediaId != null &&
                mediaItem.mediaId == swappingMediaId
            ) {
                swappingMediaId = null
                // The track id is the same but the rendition under it is not:
                // an upgrade, revert or fallback changed the playback URI and
                // the stream. Restart the copy for the new one instead of
                // leaving the old copy registered for a stream nothing reads.
                maybeStartSmartBuffer()
                return
            }

            // A skip someone asked for: a headset button, the notification or
            // the watch (an in-app press has already buzzed, and the gate in
            // playPlayback drops this echo of it). Not the queue moving on by
            // itself or a repeat-one loop: a buzz at the end of every song is
            // the phone vibrating on the desk for no one. The first item of a
            // freshly loaded playlist is not a change, and a quality swap was
            // already sent back above.
            if (!isQueueUndoRestoring(exoPlayer) &&
                mediaItem != null &&
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
            ) {
                playbackHaptics.playPlayback(Haptic.TrackChange)
            }

            // A receiver, if it is the speaker, is put on whatever became
            // current — or it is the one that moved, and this is the phone
            // catching up, which [CastPlayback] tells apart by track.
            // A queue inverse loads the receiver explicitly with the saved clock/play state.
            // Do not let the ordinary transition path race it with a zero-position load.
            if (!isQueueUndoRestoring(exoPlayer)) speakers.onLocalTransition(mediaItem, reason)

            // No crossfade case to allow for here any more. A blended advance
            // never reaches this callback — the incoming track starts as the
            // *first* item of the other player — so it is booked by
            // [adoptPlayer] instead, and what is left arriving here is only ever
            // ExoPlayer moving the queue on by itself, a repeat, or a skip.
            onTrackBecameCurrent(
                mediaItem,
                previousEnded = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                reason = reason,
            )
            // Prune consumed USER_QUEUE entries when playback enters CONTEXT,
            // keeping the timeline clean and ensuring REPEAT_MODE_ALL loops only CONTEXT items.
            if (!isQueueUndoRestoring(exoPlayer)) QueueCoordinator.consumePlayedUserQueue(exoPlayer)

            // The queue moving on by itself. Nobody pressed anything, but it
            // is still this device deciding what the party plays next, and no
            // other path reports it: an automatic advance never passes through
            // the session wrapper. A skip does pass through it, and is reported
            // there; publishing is debounced, so being told twice costs nothing.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                partySync?.onLocalIntent()
            }
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            loadAutoplayForCurrentTrack()
            loadLyricsForCurrentTrack()
            if (exoPlayer.isPlaying) startLyricsTicker()
            refreshCustomLayouts()
        }

        /**
         * A failed stream is not a failed track: nothing else in this
         * service ever calls [Player.prepare] again, so before this
         * existed a single read error left the player in `STATE_IDLE` for
         * good. The notification kept the song on it, the play button kept
         * being pressed, and nothing happened — which is exactly what a
         * broken app looks like from the outside.
         */
        override fun onPlayerError(error: PlaybackException) {
            crossfade?.cancelAutoMixVisual()
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            recoverFrom(error, exoPlayer)
        }

        // Nothing follows the last track, so there is no transition to
        // pause on — the queue simply runs out and the timer is spent.
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_IDLE) crossfade?.cancelAutoMixVisual()
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // A stall is the one moment the background copy must get out of
            // the way; a resumed track is when it may continue.
            updateSmartBufferHold(exoPlayer)
            if (state == Player.STATE_ENDED) {
                SleepTimer.cancel()
                // The queue ran dry: this track's smart-buffered copy is done.
                // Cancel any in-flight copy and retire the current one; a
                // reader still closing keeps its pin until it does so.
                val endedId = smartBufferFor ?: exoPlayer.currentMediaItem?.mediaId
                smartBufferJob?.cancel()
                smartBufferJob = null
                smartBufferFor = null
                smartBufferUri = null
                SmartTrackBuffer.setHolding(false)
                endedId?.let { id ->
                    SmartTrackBuffer.unmarkManifestTracked(id)
                    manifestTracked.remove(id)
                }
                SmartTrackBuffer.forget(endedId)
                // The queue ran dry, so no transition will ever close the last
                // track out. Without this its history entry keeps whatever
                // watchtime the 30-second sampler happened to have reported and
                // is never marked finished — so the one play most likely to be
                // a full, deliberate listen is the one recorded as abandoned.
                PlaybackTracker.onPlaybackFinished(lastPositionSeconds)
                lastPositionSeconds = 0
                // The last track finished with nothing after it, so no
                // transition will ever close it out. Scrobble it now.
                val lastSong = listenBrainzSong
                if (lastSong != null && listenBrainzStartMs > 0L) {
                    val lastStart = listenBrainzStartMs
                    val lastDuration = listenBrainzDurationMs
                        ?: exoPlayer.duration.takeIf { it > 0 }
                    submitListenBrainzFinished(lastSong, lastStart, lastDuration)
                    if (!resonanceAlreadyCounted(lastStart)) {
                        submitResonanceFinished(lastSong, lastStart, lastDuration)
                    }
                    resonanceThresholdJob?.cancel()
                }
                listenBrainzSong = null
                listenBrainzStartMs = 0L
                listenBrainzDurationMs = null
                // A missed/empty AutoPlay response can let the last queued
                // track finish before anything is appended. There will be no
                // item transition to run the ordinary refill path, so give the
                // still-enabled empty queue another chance here.
                refreshAutoplayIfQueueEmpty()
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            invalidateQueueUndo()
            val previous = lastRepeatMode
            lastRepeatMode = repeatMode
            speakers.onLocalRepeatChanged(repeatMode)
            player?.let { WearBridge.republish(this@PlaybackService, it) }
            // Repeat-one makes the "next" track this one again.
            player?.let { activeLoudness().nextMediaId = nextMediaIdOf(it) }
            // Repeat-all loops the queue as it stands; AutoPlay's tracks are the
            // opposite of that — an endless supply of new ones — so they come
            // back out first, and native REPEAT_MODE_ALL then wraps a plain
            // queue exactly as it should. [loadAutoplayForCurrentTrack] leaves
            // it alone for as long as repeat-all stays on.
            //
            // Done here rather than in the UI that used to do it because this is
            // the only place that sees the *previous* mode, and taking the
            // tracks back is only half the job: they have to go in again when
            // the loop ends, or a listener who cycles repeat on and straight
            // back off is left with a queue that simply stops after the playing
            // track.
            when {
                repeatMode == Player.REPEAT_MODE_ALL -> {
                    stashAutoplayTracks()
                    // A bounded context may retain physical history before its
                    // final current item. Materialise the logical next cycle
                    // before native repeat-all can wrap into that history.
                    // The scheduler defers this append while crossfade owns
                    // the players and applies it at settlement.
                    if (boundedContextWindow != null) scheduleBoundedContextTopUp()
                }
                previous == Player.REPEAT_MODE_ALL -> restoreAutoplayTracks()
            }
            // Turning repeat-all back off can leave the current item at the end
            // of the queue, which is the same trigger as a normal transition.
            loadAutoplayForCurrentTrack()
        }

        /**
         * AutoPlay appends to the queue after the transition that ran it
         * dry, so the track to read ahead for often only exists once the
         * timeline has changed.
         */
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            checkQueueUndoValidity()
            syncKaraoke()
            // Whether or not it is playing: a held video buffers until this answers.
            convertVideosAround(exoPlayer)
            if (exoPlayer.isPlaying) prefetchAround(exoPlayer)
            // A queue edit can change what follows gaplessly, and the loudness
            // stage switches to that track on its own at the boundary.
            activeLoudness().nextMediaId = nextMediaIdOf(exoPlayer)
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                crossfade?.checkAutoMixVisualTimeline(exoPlayer)
                speakers.onLocalQueueChanged()
                saveQueueSnapshot(exoPlayer)
                refreshCustomLayouts()
                // Queue edits can remove AutoPlay's whole tail while leaving
                // its old seed memoized. Detect that state at its source and
                // make the current track eligible for a fresh load.
                refreshAutoplayIfQueueEmpty()
            }
        }
    }

    /** Registered alongside [playbackListener], and moved with it. */
    private val formatListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            // Taken off the event's own window rather than off the player,
            // so it names the track this format arrived for even if the
            // queue has moved on again since. See [audioFormatFor].
            audioFormatFor = eventTime.mediaId()
            // Ground truth for a real-device listening test: this is the
            // renderer's own Format, straight off the decoder with none of
            // the app's caching/upgrade logic in between, so it's the one
            // line that can prove a "hi-res" session never quietly slid
            // onto a lower-rate stream mid-track. `adb logcat -s DECODE:I`.
            val measured = format.measure()
            val khz = measured.sampleRateHz
                ?.let { "%.1fkHz".format(Locale.ROOT, it / 1000.0) } ?: "?kHz"
            val kbps = format.bitrate.takeIf { it > 0 }
                ?.let { "${it / 1000}kbps" } ?: "bitrate n/a"
            val depth = measured.bitDepth?.let { "${it}-bit" } ?: "?-bit"
            val channels = measured.channels?.let { "${it}ch" } ?: "?ch"
            TrackLog.i(
                "DECODE",
                "$audioFormatFor <- ${format.sampleMimeType} $khz $kbps $depth $channels",
                about = audioFormatFor,
            )
            activeTrackIsDolbyAtmos = NerdStats.isDolbyAtmosMime(format.sampleMimeType)
            applySpatialAudioEnabled()
            publishNerdStats()
            currentAudioInputFormat = format
            applyOutputRoute()
        }

        /**
         * The seam, measured rather than described. This fires when the
         * audio track starts putting samples out again after the sink was
         * flushed, which for a quality swap is the exact instant the music
         * comes back — and the gap between it and the swap is the only
         * number that says whether any of the work above paid off. Every
         * other timing here brackets a fetch, and a fetch being fast has
         * repeatedly said nothing about whether the listener heard a hole.
         */
        override fun onAudioPositionAdvancing(
            eventTime: AnalyticsListener.EventTime,
            playoutStartSystemTimeMs: Long,
        ) {
            val cutAt = swapCutAt ?: return
            swapCutAt = null
            TrackLog.d(
                "BitChord",
                "swap seam: ${SystemClock.elapsedRealtime() - cutAt}ms of silence",
                about = eventTime.mediaId(),
            )
        }

        /**
         * The three legs the seam breaks into, logged separately because
         * they have entirely different fixes: getting the new source
         * loaded and past the load control's gate, standing a decoder up,
         * and opening an audio track. Only the first is ours to shorten.
         */
        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            val cutAt = swapCutAt ?: return
            if (state == Player.STATE_READY) {
                TrackLog.d(
                    "BitChord",
                    "swap leg: ready ${SystemClock.elapsedRealtime() - cutAt}ms after the cut",
                    about = eventTime.mediaId(),
                )
            }
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            AudioOutputStatus.publishDecoder(decoderName)
            TrackLog.i(
                "AUDIO_OUT",
                "decoder=$decoderName initialized in ${initializationDurationMs}ms",
                about = eventTime.mediaId(),
            )
            val cutAt = swapCutAt ?: return
            TrackLog.d(
                "BitChord",
                "swap leg: $decoderName stood up in ${initializationDurationMs}ms, " +
                    "${SystemClock.elapsedRealtime() - cutAt}ms after the cut",
                about = eventTime.mediaId(),
            )
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) {
            AudioOutputStatus.publishAudioTrack(
                encoding = audioTrackConfig.encoding,
                sampleRateHz = audioTrackConfig.sampleRate,
                bufferSize = audioTrackConfig.bufferSize,
            )
            TrackLog.i(
                "AUDIO_OUT",
                "AudioTrack ${audioTrackConfig.sampleRate}Hz encoding=${audioTrackConfig.encoding}",
                about = eventTime.mediaId(),
            )
        }

    }

    /**
     * Which track an analytics event is about, taken off the event's own window.
     *
     * The player has moved on by the time some of these arrive — a format
     * change for the outgoing track lands after the transition — so its
     * `currentMediaItem` names the wrong one. The event carries the timeline it
     * was raised against, which does not.
     */
    private fun AnalyticsListener.EventTime.mediaId(): String? = timeline
        .takeIf { windowIndex < it.windowCount }
        ?.getWindow(windowIndex, Timeline.Window())
        ?.mediaItem
        ?.mediaId

    override fun onCreate() {
        super.onCreate()

        if (com.music.bitchord.data.innertube.Innertube.cookie == null) {
            com.music.bitchord.data.innertube.Innertube.cookie = com.music.bitchord.auth.AuthStore(this).cookie
        }

        // First, because everything below assumes it is standing up fresh and
        // one of the two ways this service starts does not give it that.
        //
        // A cold start runs in a new process, where the session-scoped state
        // these two hold is empty anyway. A *warm* one doesn't: closing the app
        // destroys the service while Android keeps the process to reuse, so
        // without this a second service inherits the first one's idea of what
        // was playing and what has already been asked about. That cost the
        // reported bug all three of its symptoms — a badge reading "Lossless"
        // over a player holding no bytes, and a track that had been upgraded to
        // FLAC playing its cached Opus with no second look, permanently, because
        // its id was still recorded as answered. Both are documented where the
        // state lives.
        NerdStats.forgetLastSession()
        localBitrateCache.clear()
        measuredBitrateCache.clear()
        QualityUpgrade.forgetLastSession()
        // Anything a previous service left is for the track it was playing,
        // not for this one; see [SmartTrackBuffer.init].
        SmartTrackBuffer.init(this)

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setChannelName(R.string.playback_channel_name)
                .build()
                .apply { setSmallIcon(R.drawable.ic_notification_logo) },
        )

        // Both the player screen and notification route their Shuffle command
        // here. Observe its state so either surface's icon follows the queue
        // edit once that single service-side transaction has completed.
        scope.launch {
            QueueShuffle.enabled
                .collectLatest { enabled ->
                    refreshCustomLayouts()
                    publishWidgetState()
                    activeSessionPlayer?.onShuffleChanged(enabled)
                }
        }
        // While the watch is the speaker this process serves its audio, and a
        // paused service drops out of the foreground after ten minutes — after
        // which Android may freeze the process mid-stream. Held up for the
        // length of the session instead.
        scope.launch {
            WearBridge.watchSession.collect { onWatch ->
                setForegroundServiceTimeoutMs(
                    if (onWatch) WATCH_SESSION_FOREGROUND_MS else DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS,
                )
            }
        }
        // Karaoke on and off, its slider, and the lyrics view's word on the track; while
        // on, the masks are kept ahead of the playhead and the button told what is happening.
        scope.launch {
            combine(AppSettings.karaokeEnabled, AppSettings.karaokeMix) { _, _ -> }.collectLatest {
                syncKaraoke()
                while (AppSettings.karaokeEnabled.value) {
                    publishKaraoke()
                    delay(KARAOKE_TICK_MS)
                }
                AppSettings.karaokeStatus.value = KaraokeStatus.Off
            }
        }
        // A phone found too slow for Karaoke on its first song: off, and the button says why.
        scope.launch {
            com.music.bitchord.playback.karaoke.KaraokeDevice.unsupported.collect { unsupported ->
                if (unsupported) AppSettings.karaokeEnabled.value = false
            }
        }
        // Signing in or out adds or removes Like everywhere at once.
        scope.launch {
            SignedIn.state(this@PlaybackService)
                .drop(1)
                .collectLatest {
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }
        scope.launch {
            LikeState.overrides
                .map { it[player?.currentMediaItem?.mediaId] }
                .distinctUntilChanged()
                .collectLatest {
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }
        // A device file's heart, liked from the app, the notification or a widget.
        scope.launch {
            OfflinePlaylists.liked
                .map { liked -> player?.currentMediaItem?.toSong()?.localUri?.let { it in liked } }
                .distinctUntilChanged()
                .collectLatest {
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }

        bluetoothTracker.start()
        scope.launch {
            // A codec change (LDAC 24-bit ↔ SBC) can flip float output on or off,
            // which needs a sink rebuild, not just a route refresh. Any other real
            // change — codec name, sample rate — still refreshes the route, so the
            // readout follows it; only the update timestamp is ignored, and the
            // list of codecs the headphones offer, which changes nothing that
            // plays (the pipeline reads that from [LosslessOutput] instead).
            bluetoothTracker.telemetry
                .map { it.copy(lastUpdatedMs = 0L, selectableCodecs = emptyList()) }
                .distinctUntilChanged()
                .collect { requestOutputReconfiguration() }
        }
        scope.launch {
            // Every resolve reads the ceiling afresh, but not everything that
            // plays is resolved afresh — see [onCeilingLowered].
            var previous = AppSettings.effectiveAudioQuality
            combine(
                AppSettings.audioQualityWifi,
                AppSettings.audioQualityCellular,
                AppSettings.meteredConnection,
                AppSettings.streamCeilingOverride,
            ) { _, _, _, _ -> AppSettings.effectiveAudioQuality }
                .distinctUntilChanged()
                .collect { ceiling ->
                    val lost = SourceKind.entries.filter { previous.permits(it) && !ceiling.permits(it) }
                    previous = ceiling
                    if (lost.isNotEmpty()) onCeilingLowered(ceiling, lost)
                }
        }

        val streamResolver = ResolvingDataSource.Resolver { dataSpec ->
            // Which track everything below is for, said once, because none of
            // it would otherwise know: this runs on ExoPlayer's loader thread
            // with a DataSpec and nothing else, and the work it starts — the
            // source ladder, the module sandbox, a client walk — logs from
            // places several layers deep that have no idea whose bytes they
            // are fetching. Read-ahead means the track being resolved here is
            // usually *not* the one playing, which is exactly why the lines
            // have to say. See [TrackLog.about].
            val about = TrackLog.about(mediaIdIn(dataSpec.uri))
            // A source-backed track is resolved by whichever source can serve
            // it, which is not necessarily the one it was queued from — see
            // [SourceResolver.resolve]. Handled ahead of the YouTube path
            // because these carry no `v` parameter and would otherwise fall
            // straight through unresolved.
            if (dataSpec.uri.authority == "source") {
                // Direct Source Stream: an addon row is held until it is about
                // to play, the same as a YouTube one — see [DirectSourceGate].
                mediaIdIn(dataSpec.uri)?.let { id -> runBlocking(about) { DirectSourceGate.awaitOpen(id) } }
                val directYouTube =
                    dataSpec.uri.getQueryParameter(DIRECT_YOUTUBE_PARAMETER) == "1"
                val stream = runBlocking(about) {
                    withTimeout(RESOLVE_TIMEOUT_MS) {
                        if (directYouTube) {
                            SourceResolver.youtubeFallback(SourceResolver.targetIn(dataSpec.uri))
                        } else {
                            SourceResolver.resolve(dataSpec.uri)
                        }
                    }
                } ?: throw java.io.IOException(
                    if (directYouTube) {
                        "No YouTube audio fallback matched ${dataSpec.uri.getQueryParameter("n")}"
                    } else {
                        "No enabled source could serve ${dataSpec.uri.getQueryParameter("n")}"
                    },
                )
                val configId = dataSpec.uri.getQueryParameter("s")
                val sourceName = if (directYouTube) {
                    "YouTube"
                } else {
                    stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                        ?: configId?.let { SourceRegistry.config(it)?.displayName }
                        ?: "Source"
                }
                val trackParam = dataSpec.uri.getQueryParameter("t")
                val fullMediaId = mediaIdIn(dataSpec.uri)
                NerdStats.onSourceStream(fullMediaId ?: trackParam, stream.format, sourceName)
                if (fullMediaId != null) {
                    NerdStats.recordSource(fullMediaId, sourceName)
                }
                NerdStats.recordSource(trackParam, sourceName)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(stream.url))
                    .setHttpRequestHeaders(
                        if (directYouTube) StreamResolver.mediaHeadersFor(stream.url)
                        else stream.headers,
                    )
                    .build()
            }
            val videoId = dataSpec.uri.getQueryParameter("v")
                ?: return@Resolver dataSpec
            // Direct Source Stream holds every playback open of a track that
            // is neither playing nor next inside the window: read-ahead and
            // ExoPlayer's own early preparation of the next item alike. Not
            // Automix's Opus reads, which measure the next track ahead of time
            // on purpose and never touch an addon.
            val analysisRead = AutomixAnalysisSource.requestsYouTubeOpus(
                dataSpec.uri.getQueryParameter(AutomixAnalysisSource.OPUS_QUERY_PARAMETER),
            )
            if (!analysisRead) runBlocking(about) { DirectSourceGate.awaitOpen(videoId) }
            // An explicit rollback is not a preference for a different
            // candidate: it means this exact YouTube rendition, immediately.
            // Answer it before StreamChoice, the module race and a pending
            // upgrade can put another source back under the listener.
            if (dataSpec.uri.getQueryParameter(DIRECT_YOUTUBE_PARAMETER) == "1") {
                QualityUpgrade.forget(videoId)
                StreamChoice.forget(videoId)
                NerdStats.clearDeclared(videoId)
                NerdStats.recordSource(videoId, "YouTube")
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Direct YouTube resolution timed out for $videoId", e)
                }
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                TrackLog.d("BitChord", "serving original YouTube version for $videoId", about = videoId)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            // Automix owns a base-cache Opus rendition. It must bypass the
            // playback race winner (JioSaavn, a module, or a lossless upgrade)
            // and resolve directly to YouTube for this analysis-only request.
            if (analysisRead) {
                NerdStats.recordSource(videoId, "YouTube")
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Automix Opus resolution timed out for $videoId", e)
                }
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            // An upgraded item carries a marker and its stream has already
            // been found — see [QualityUpgrade]. Answered before anything
            // else, and without re-resolving: this exact URL is what the
            // player was told it was getting when it agreed to the swap.
            QualityUpgrade.forcedStream(dataSpec.uri)?.let { upgraded ->
                // An audition opens this same stream before a note of the one
                // playing has been touched — see [auditionUpgrade] — so what it
                // is about to be handed describes a swap that has not happened
                // and may never. Recording it here would light "Lossless" over
                // the lossy stream still coming out of the speaker. The real
                // open, moments later, records it.
                val proving = QualityUpgrade.isAuditioning(videoId)
                val sourceName = upgraded.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: "Upgrade"
                if (!proving) {
                    NerdStats.onSourceStream(videoId, upgraded.format, sourceName)
                    NerdStats.recordSource(videoId, sourceName)
                }
                // Logged because the alternative — a swap that silently never
                // reached its stream — is indistinguishable in the logs from
                // one that reached it and got nothing back, and the two have
                // opposite fixes.
                TrackLog.d(
                    "BitChord",
                    "${if (proving) "auditioning" else "serving"} upgraded $videoId " +
                        "from ${Uri.parse(upgraded.url).host} " +
                        "at ${dataSpec.position} (${upgraded.format.summary})",
                    about = videoId,
                )
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(upgraded.url))
                    .setHttpRequestHeaders(upgraded.headers)
                    .build()
            }
            // A downloaded copy is *not* substituted here, deliberately. This
            // point is inside the HTTP-only half of the chain — below
            // DefaultDataSource, which has already given up on dispatching by
            // scheme, and below the cache bypass that keeps local files from
            // being written to disk a second time. A content:// URI returned
            // from here reaches OkHttp, which refuses it as a malformed URL.
            // Which copy of a track to play is settled where the item is built
            // instead: see [Song.toMediaItem].
            // Whoever is already filling this track's cache entry keeps it.
            // Everything below decides between servers holding *different
            // files*, and this method is called again for every re-open of a
            // track — including the continuation fetch when playback runs off
            // the end of the cached bytes. Deciding afresh each time is how
            // the middle of an MP4 ended up appended to a WebM. See
            // [StreamChoice].
            StreamChoice.of(videoId)?.let { serving ->
                // What the stream claims to be, restated on every open rather
                // than only on the one that chose it.
                //
                // The race below is what used to report this, and it was enough
                // while the race was the only way a substitution could be made.
                // Read-ahead now pins one before the track is reached, so a
                // warmed track arrives *here* on its very first open and never
                // reaches the race at all — leaving the player with a 320kbps
                // stream and nothing on record saying so, and the quality badge
                // reading blank until the decoder got far enough to measure it
                // for itself.
                //
                // Only when the format states something. A plain YouTube choice
                // is remembered with an empty one, and writing that over a
                // claim some other path made would be worse than saying nothing.
                val sourceName = serving.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: if (StreamChoice.isSubstitute(videoId)) "Module" else "YouTube"
                if (serving.format != StreamFormat()) {
                    NerdStats.onSourceStream(videoId, serving.format, sourceName)
                }
                NerdStats.recordSource(videoId, sourceName)
                // Read-ahead can pin JioSaavn's quick 320kbps answer before
                // this track becomes current.  It is the right answer for an
                // immediate start, but it is not the final quality verdict:
                // returning here used to bypass [resolveWithModulePriority],
                // the only path which calls [QualityUpgrade.settledForLess].
                // Consequently a warmed track displayed its high-quality
                // source but never kept the upgrading state or asked the
                // module for its lossless copy.
                //
                // Only substituted, non-lossless choices need this. A pinned
                // YouTube URL has no source result to promote, and a lossless
                // module result already satisfies the request.
                // Direct Source Stream plays the addon's answer as final: no
                // second look, no mid-song swap.
                if (!DirectSourceGate.isActive() &&
                    StreamChoice.isSubstitute(videoId) &&
                    serving.format.isLossless != true &&
                    QualityUpgrade.couldStillUpgrade(videoId, dataSpec.uri)
                ) {
                    val pending = QualityUpgrade.settledForLess(
                        mediaId = videoId,
                        target = SourceResolver.targetIn(dataSpec.uri),
                        playing = serving.format,
                        servedBy = serving.sourceConfigId,
                    )
                    if (!pending) NerdStats.onLosslessRaceEnd(videoId)
                }
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(serving.url))
                    .setHttpRequestHeaders(serving.headers)
                    .build()
            }
            // A track queued from YouTube may be held by a source the user
            // ranked above it — see [SourceResolver.substituteForYouTube] and
            // [raceYouTubeOrModule]. Only worth the extra lookup when
            // something actually outranks YouTube; otherwise this is the
            // plain resolve every build before this one made.
            if (!SourceResolver.canSubstituteForYouTube()) {
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Stream resolution timed out for $videoId", e)
                }
                // googlevideo names the client that minted the URL inside the
                // URL itself, and compares it against the request that comes
                // back for the bytes. A mismatch is answered with a throttled
                // trickle or a 403 rather than an error worth the name, so the
                // fetch is dressed as whatever the URL says it should be.
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                // Recorded even though only one server can answer here: a
                // source enabled from Settings mid-track flips the branch
                // above under a half-filled cache entry, and the entry would
                // then be finished by a different file.
                NerdStats.recordSource(videoId, "YouTube")
                StreamChoice.remember(videoId, SourceStream(streamUrl, headers = headers), substituted = false)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            // The entry already holds YouTube's own bytes, from a play nothing in
            // this process remembers — a restart, or a [StreamChoice] that has
            // expired. This open is where those bytes run out, so it is
            // YouTube's to finish: the race below can hand the rest of the file
            // to a module, streamed into the middle of a WebM. See
            // [AudioCache.heldByYouTube].
            //
            // The better copy still gets its hearing, the way every other
            // YouTube start does: marked for the second look, which swaps it in
            // under the music. Direct Source Stream has settled this before the
            // cache was read — see [AudioCache.playbackFactory].
            if (AudioCache.heldByYouTube(dataSpec.key ?: AudioCache.cacheKeyOf(dataSpec.uri))) {
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Stream resolution timed out for $videoId", e)
                }
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                NerdStats.recordSource(videoId, "YouTube")
                StreamChoice.remember(videoId, SourceStream(streamUrl, headers = headers), substituted = false)
                if (QualityUpgrade.couldStillUpgrade(videoId, dataSpec.uri)) {
                    val pending = QualityUpgrade.settledForLess(
                        mediaId = videoId,
                        target = SourceResolver.targetIn(dataSpec.uri),
                        playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
                    )
                    if (!pending) NerdStats.onLosslessRaceEnd(videoId)
                }
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            val won = runBlocking(about) {
                resolveWithModulePriority(
                    videoId = videoId,
                    target = SourceResolver.targetIn(dataSpec.uri),
                )
            }
            when (won) {
                is Resolved.Module -> {
                    val sourceName = won.stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                        ?: "Module"
                    NerdStats.onSourceStream(videoId, won.stream.format, sourceName)
                    NerdStats.recordSource(videoId, sourceName)
                    StreamChoice.remember(videoId, won.stream, substituted = true)
                    dataSpec.buildUpon()
                        .setUri(Uri.parse(won.stream.url))
                        .setHttpRequestHeaders(won.stream.headers)
                        .build()
                }
                // A module could have served this and didn't — it missed, its
                // server was slow, or the lookup ran out of budget. The last
                // of those is worth chasing rather than accepting: measured
                // here, a module's stream URL arrived 66ms after the live path
                // gave up on it, and the difference between a FLAC and a
                // YouTube Opus stream came down to that. The second look has
                // no such deadline, so what was nearly in hand is asked for
                // again while the fallback plays.
                is Resolved.YouTube -> {
                    NerdStats.recordSource(videoId, "YouTube")
                    val headers = StreamResolver.mediaHeadersFor(won.url)
                    StreamChoice.remember(videoId, SourceStream(won.url, headers = headers), substituted = false)
                    dataSpec.buildUpon()
                        .setUri(Uri.parse(won.url))
                        .setHttpRequestHeaders(headers)
                        .build()
                }
            }
        }

        this.streamResolver = streamResolver

        // No user agent on the factory: the right one depends on which client
        // minted the URL, so it is set per request below. Setting it here as
        // well would not override that — OkHttpDataSource *appends* the
        // factory's agent after the request's, and the fetch would go out
        // carrying two contradictory User-Agent headers.
        fun resolvingFactory(reopenManifests: Boolean) = ResolvingDataSource.Factory(
            // Innermost, so it chunks the real googlevideo URL the resolver
            // above has already substituted in — see [ChunkedDataSource] for
            // why an open-ended read of one is worth avoiding.
            ChunkedDataSource.Factory(OkHttpDataSource.Factory(Http.client), STREAM_CHUNK_BYTES),
        ) { dataSpec ->
            // Wrapped rather than folded into the resolver above so the record
            // is made in one place for every branch of it, and made from what
            // the resolver *returned* rather than from what each branch meant
            // to return. Nothing above this line knows what is really on the
            // end of a `bitchord://` URI and nothing below it knows which
            // track's bytes it is fetching; this is the seam where both are in
            // hand. See [StreamContainer].
            streamResolver.resolveDataSpec(dataSpec).also { resolved ->
                val resolvedUrl = resolved.uri.toString()
                val mediaId = mediaIdIn(dataSpec.uri)
                // The resolver seam is the one place where the virtual
                // playback URI and the stream the player actually opens are
                // both in hand. Smart Track Buffering copies exactly this
                // stream for this URI (including forced/automatic upgrades,
                // source-backed rows and plain URLs), and refuses to hand over
                // a copy made from any other rendition.
                val described = mediaId?.let { StreamChoice.of(it) }
                    ?.takeIf { it.url == resolvedUrl }
                    ?: QualityUpgrade.forcedStream(dataSpec.uri)
                        ?.takeIf { it.url == resolvedUrl }
                val previousResolved = SmartTrackBuffer.resolvedStreamOf(dataSpec.uri.toString())?.url
                SmartTrackBuffer.recordResolvedStream(
                    playbackUri = dataSpec.uri.toString(),
                    url = resolvedUrl,
                    headers = resolved.httpRequestHeaders,
                    format = described?.format,
                    durationSec = described?.durationSec,
                )
                if (previousResolved != resolvedUrl) {
                    TrackLog.d(
                        "BitChord",
                        "smart buffer source: ${SmartBufferProtocol.describeUrl(dataSpec.uri.toString())} -> " +
                            "${SmartBufferProtocol.describeUrl(resolvedUrl)} " +
                            "(${described?.format?.summary ?: "format unknown"})",
                        about = mediaId,
                    )
                }
                mediaId?.let {
                    StreamContainer.served(it, resolvedUrl)
                    if (reopenManifests && DirectSourceGate.isActive() &&
                        dataSpec.uri.scheme == "bitchord" && dataSpec.uri.host == "watch" &&
                        QualityUpgrade.cacheTag(dataSpec.uri) == null &&
                        !StreamContainer.hasManifestReopenMarker(dataSpec.uri.toString()) &&
                        StreamContainer.isManifest(resolvedUrl)
                    ) {
                        // Media3 has already chosen the source for the virtual URI.
                        // Rebuild it with the declared MIME before opening the URL.
                        throw ManifestSourceRequired()
                    }
                }
                // The same seam tells the cache whose file it is writing, which
                // decides whether the entry outlives the track — see
                // [AudioCache.Origin].
                AudioCache.recordServed(dataSpec, resolvedUrl)
            }
        }
        // Read-ahead resolves streams through the same chain the player does.
        // smb:// tracks read straight off the share below the cache (so they
        // cache and seek like HTTP); everything else flows as before, and the
        // YouTube resolver never sees a scheme it cannot answer.
        // The cache's own upstream reads ahead for *other* tracks (the next
        // one, automix analysis, a share), so it never files a segment under
        // the track being buffered: that would download the next track's
        // audio as if it belonged to this one.
        val defaultDataSourceFactory = SmartTrackBuffer.DataSourceFactory(
            SmbDataSource.RoutingFactory(
                DefaultDataSource.Factory(this, resolvingFactory(reopenManifests = false)),
            ),
            enabled = { AppSettings.smartTrackBuffering.value },
        )
        AudioCache.setUpstream(defaultDataSourceFactory)
        // DsdExtractorsFactory: the stock extractors plus DSF/DFF, which Media3
        // cannot open at all. A DSD file leaves the extractor as float PCM.
        val playbackDataSourceFactory = SmartTrackBuffer.DataSourceFactory(
            SmbDataSource.RoutingFactory(
                DefaultDataSource.Factory(this, resolvingFactory(reopenManifests = true)),
            ),
            mediaIdProvider = { smartBufferFor },
            renditionKeyProvider = { smartBufferUri },
            enabled = { AppSettings.smartTrackBuffering.value },
        )
        mediaSourceFactory = DefaultMediaSourceFactory(
            MusicOnlyPlayback.holdingFactory(AudioCache.playbackFactory(playbackDataSourceFactory)),
            DsdExtractorsFactory(),
        )
            .setLoadErrorHandlingPolicy(PermanentAwareLoadErrorPolicy())
        // The watch, when it is the speaker, reads tracks through this same chain.
        WearBridge.attachStreams(AudioCache.playbackFactory(defaultDataSourceFactory))

        configuredFloatOutput = shouldEnableFloatOutput()
        val exoPlayer = buildPlayer(
            spatialAudioProcessorA,
            equalizerProcessorA,
            transitionFilterA,
            loudnessA,
            karaokeA,
            ownsSession = true,
        )
        val sparePlayer = buildPlayer(
            spatialAudioProcessorB,
            equalizerProcessorB,
            transitionFilterB,
            loudnessB,
            karaokeB,
            ownsSession = false,
        )
        player = exoPlayer
        spare = sparePlayer
        // Both sinks feed the same session id, so the system equalizer and any
        // other effect attached to the app applies to whichever player happens
        // to be audible. Without it a crossfade would audibly change EQ halfway
        // through, and again at every handoff.
        sparePlayer.audioSessionId = exoPlayer.audioSessionId
        audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.filter(::isBluetoothAudioOutput)
            ?.mapTo(connectedBluetoothSinks) { it.id }
        audioManager?.registerAudioDeviceCallback(outputDeviceCallback, null)
        applyOutputRoute()

        AppSettings.audioSessionId.value = exoPlayer.audioSessionId
        applySettings(exoPlayer)
        applySettings(sparePlayer)
        observeSettings()
        observeScrobbling()
        observeDiscord()
        watchSleepTimer()
        val restored = if (PartyPersonalQueueStash.hasStash()) {
            val stashed = PartyPersonalQueueStash.load()
            PartyPersonalQueueStash.clear()
            if (stashed != null && stashed.songs.isNotEmpty()) {
                persistedQueueStart = 0
                exoPlayer.setMediaItems(stashed.songs.map { it.toMediaItem() }, stashed.index, stashed.positionMs)
                true
            } else {
                restoreLastQueue(exoPlayer)
            }
        } else {
            restoreBoundedQueueOrLast(exoPlayer)
        }
        if (restored) {
            publishWidgetState()
        } else {
            MediaWidgetSnapshot.save(this, MediaWidgetSnapshot.EMPTY)
            MediaWidget.refresh(this)
        }
        // History pings fire once a track is actually audible — both when
        // playback starts and when the queue moves on while already playing.
        lastRepeatMode = exoPlayer.repeatMode
        exoPlayer.addListener(playbackListener)
        // After the player exists and before the session is built: the
        // session's wrapper reports the user's actions to it.
        partySync = PartySync(scope) { player }.also { it.start() }
        // AutoPlay has one shared supplier in a party. The host supplies it
        // while connected; if they disappear, the lowest stable connected member
        // ID takes over. That election is deterministic on every phone, so two
        // listeners never append different recommendations at once.
        scope.launch {
            ListenTogether.state
                .map { state -> Triple(state.code, state.playback.autoplayEnabled, autoplaySupplierId(state)) }
                .distinctUntilChanged()
                .collectLatest { (code, enabled, supplierId) ->
                    if (code != null && enabled && supplierId == ListenTogether.state.value.you?.memberId) {
                        autoplayLoadJob?.cancel()
                        autoplayLoadJob = null
                        autoplaySeed = null
                        loadAutoplayForCurrentTrack()
                    }
                }
        }
        // In a car or not, from the platform: see inCar.
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            carConnectionReceiver,
            android.content.IntentFilter(CAR_CONNECTION_UPDATED),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
        refreshCarConnection()
        // The lock screen player: up over the keyguard when the screen goes off
        // mid-song, gone again once the phone unlocks. See LockScreenController.
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            screenStateReceiver,
            android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch {
            ListenTogether.state
                .map { s ->
                    listOf(s.code, s.maxMembers, s.connection == ListenTogether.Connection.LIVE) +
                        s.members.map { listOf(it.memberId, it.displayName, it.connected, it.isHost, it.avatarUrl) }
                }
                .distinctUntilChanged()
                .collect {
                    mediaSession?.notifyChildrenChanged(MEDIA_MORE_ID, Int.MAX_VALUE, null)
                    mediaSession?.notifyChildrenChanged(MEDIA_PARTY_ID, Int.MAX_VALUE, null)
                    mediaSession?.notifyChildrenChanged(MEDIA_PARTY_LISTENERS_ID, Int.MAX_VALUE, null)
                }
        }
        scope.launch {
            var wasInParty = ListenTogether.state.value.inParty
            ListenTogether.state
                .map { it.inParty }
                .distinctUntilChanged()
                .collect { inParty ->
                    if (wasInParty && !inParty) rebuildBoundedContextAfterParty()
                    // A party ended elsewhere must not leave Leave armed for the next one.
                    partyLeaveArmedUntil = 0L
                    // The car's Radio and Revert come and go with the party.
                    refreshCustomLayouts()
                    mediaSession?.notifyChildrenChanged(MEDIA_MORE_ID, Int.MAX_VALUE, null)
                    wasInParty = inParty
                }
        }
        loadAutoplayForCurrentTrack()

        // Only the analytics listener reports the format the audio renderer was
        // configured with. Treated as a trigger rather than a source: the
        // publisher reads the format off the player, so it can't go stale
        // against the track the bitrate is looked up for.
        exoPlayer.addAnalyticsListener(formatListener)

        reportProgress()
        watchDirectWindow()

        val controller = createCrossfadeController()
        crossfade = controller
        QueueShuffle.isCrossfadeTransitioning = { crossfade?.isTransitioning() == true }
        controller.start()

        val initialSessionPlayer = newSessionPlayer(exoPlayer, controller)
        val facade = StableSessionPlayer(initialSessionPlayer, artwork = ::squareStills, shownParameters = ::carSpeed, reportOwnJumps = { !inCar })
        sessionFacade = facade
        StableSessionPlayer.running = facade
        mediaSession = MediaLibrarySession.Builder(
            this,
            facade,
            MediaLibraryCallback(),
        )
            .setId(SESSION_ID)
            .setSessionActivity(sessionActivity())
            .setSessionExtras(transportSlotReservations())
            // Media3 otherwise republishes the platform playback state every 3 s while playing,
            // and Android Auto redraws its queue list from the top on each one: a driver who
            // scrolled to see what's next was thrown back up. Controllers extrapolate position
            // themselves, and seeks, track changes and pauses still send a fresh one.
            .setPeriodicPositionUpdateEnabled(false)
            .build()
        refreshCustomLayouts()

        // Last, so a receiver that outlived the app is adopted by a service
        // whose queue is already restored.
        CastController.ensureStarted(this)
        CastController.attach(castPlayback)
    }

    /**
     * Keeps Previous and Next in their places even while there is nowhere to go.
     *
     * Without these, Media3 converts the custom layout by moving its first
     * button into the Back slot when Previous is unavailable, and into the
     * Forward slot when Next is: on the last song of a queue, or a single song
     * opened from a link, that was Favorite, sitting exactly where Next was.
     * System UI follows the same two keys when it lays out the platform
     * session. Phones whose panels hold their button positions turned a tap on
     * "Next" into a Like on YouTube Music. With them set, an unavailable
     * Previous or Next just leaves its slot empty or disabled.
     *
     * Queue edits copy [MediaSession.getSessionExtras] before adding to them,
     * so these stay set for the life of the session.
     */
    private fun transportSlotReservations() = Bundle().apply {
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
    }

    /** The active deck's wrapper, behind the session's stable facade. */
    private val activeSessionPlayer: SessionPlayer?
        get() = sessionFacade?.current as? SessionPlayer

    private fun newSessionPlayer(player: Player, crossfade: CrossfadeController) = SessionPlayer(
        player,
        crossfade,
        onUserIntent = { invalidateQueueUndo(); partySync?.onLocalIntent() },
        onQueueUndoRouteChanged = { queueUndoRouteRevision++; invalidateQueueUndo() },
        onManualPlaybackState = { playing -> manuallyPaused = !playing },
        deferPlayToParty = { partySync?.shouldDeferPlay() == true },
        lockedTransport = { playing -> partySync?.onLockedTransport(playing) == true },
        cast = speakers,
        onShuffleRequest = ::toggleShuffleFromSession,
        onLockedRefusal = ::reportPartyLocked,
    ) { lastPublishedSubtitle }

    /**
     * Moves the controller-visible facade to the new deck. MediaSession keeps
     * the same Player object, so commands at the handoff boundary resolve
     * against the current delegate rather than a demoted SessionPlayer.
     */
    private fun switchSessionPlayer(player: Player, crossfade: CrossfadeController) {
        val next = newSessionPlayer(player, crossfade)
        // The incoming deck carries its own playlist metadata, the car's queue title;
        // set it right before the session first reads that deck. Callers have already
        // made it [player], which updateLyricSubtitle writes to.
        updateLyricSubtitle()
        val facade = sessionFacade
        if (facade != null) {
            facade.switchTo(next)
        } else {
            val replacement = StableSessionPlayer(next, artwork = ::squareStills, shownParameters = ::carSpeed, reportOwnJumps = { !inCar })
            sessionFacade = replacement
            StableSessionPlayer.running = replacement
            mediaSession?.player = replacement
        }
    }

    /**
     * The stream a Cast receiver can open for [item], or null when there is none
     * it can: a file on this phone, or a source that needs headers the
     * receiver cannot send. Runs the same resolver the player's own data source
     * does, so the receiver is handed the URL the phone would have played.
     */
    private suspend fun resolveForCast(item: MediaItem): CastStream? = withContext(Dispatchers.IO) {
        val uri = item.localConfiguration?.uri ?: return@withContext null
        val resolver = streamResolver ?: return@withContext null
        // Ungated: the receiver plays items this player is not on.
        val resolved = DirectSourceGate.ungated { resolver.resolveDataSpec(DataSpec(uri)) }.uri
        if (resolved.scheme == "http" || resolved.scheme == "https") {
            CastStream(resolved.toString(), CastPlayback.mimeTypeOf(resolved))
        } else {
            // The item's URI may be a local/offline path for a downloaded track.
            // Fall back to resolving the remote stream URL using the same path
            // non-downloaded tracks use, so the receiver gets an HTTP URL it can
            // reach — see #1085. Only allow this when the videoId is a known
            // downloaded YouTube id (key in Downloads.saved); reject external
            // local files whose videoId is a content:// URI that cannot resolve.
            val fallback = if (uri.scheme == "content" || uri.scheme == "file") {
                item.mediaId.takeIf { it.isNotBlank() }?.let { vid ->
                    if (Downloads.saved.value.containsKey(vid)) "bitchord://watch?v=$vid" else null
                }
            } else null
            if (fallback != null) {
                runCatching {
                    DirectSourceGate.ungated { resolver.resolveDataSpec(DataSpec(fallback.toUri())) }.uri
                        .takeIf { it.scheme == "http" || it.scheme == "https" }
                }.getOrNull()?.let { url ->
                    CastStream(url.toString(), CastPlayback.mimeTypeOf(url))
                }
            } else null
        }
    }

    private data class UpcomingArtwork(
        val windowUid: Any,
        val mediaId: String,
        val queueEntryId: String?,
        val thumbnailUrl: String?,
        val localUri: String?,
        val remoteScope: Long?,
    )

    private val nextArtwork = NextArtworkPrefetch<UpcomingArtwork>(scope) { target, isCurrent ->
        try {
            prepareNextArtwork(target, isCurrent)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional artwork work must not take down the worker or alter playback.
        }
    }

    private fun expectedNextArtwork(active: ExoPlayer): Pair<UpcomingArtwork, Song>? {
        val arming = AutoMixVisualFeed.state.value?.phase == AutoMixVisualPhase.ARMED
        val index = active.expectedArtworkIndex(arming) ?: return null
        val window = active.currentTimeline.getWindow(index, Timeline.Window())
        val song = window.mediaItem.toSong()
        val remoteScope = AppSettings.remoteArtworkScope.value.takeIf { RemoteArtworkStore.supports(song) }
        return UpcomingArtwork(window.uid, song.videoId, song.queueEntryId, song.thumbnailUrl, song.localUri, remoteScope) to song
    }

    private fun refreshNextArtwork(active: ExoPlayer) {
        nextArtwork.replace(expectedNextArtwork(active)?.first)
    }

    private fun Song.cachedCoverSource(scope: Long): AutoMixCoverSource? =
        RemoteArtworkStore.cachedArt(this, scope)?.let {
            AutoMixCoverSource(it, scope.takeIf { RemoteArtworkStore.supports(this) })
        }

    private fun autoMixCanvasAllowed(): Boolean = AppSettings.animatedCanvas.value &&
        (AppSettings.meteredConnection.value != true || AppSettings.canvasOverCellular.value)

    /** Cache-only. A possible match can settle during the existing arming/read-ahead phase. */
    private fun artworkAdmissionFor(active: ExoPlayer, nextIndex: Int): AutoMixArtworkAdmission {
        val settings = AppSettings.autoMixArtwork.value
        var from: AutoMixCoverSource? = null
        var to: AutoMixCoverSource? = null
        var fullUrl: String? = null
        return artworkAdmission(
            AppSettings.smartFadeEnabled.value, settings.artTransition, settings.miniPlayerTransition,
            matchingSources = cover@{
                if (active.expectedArtworkIndex(arming = true) != nextIndex) return@cover false
                val outgoing = active.currentMediaItem?.toSong() ?: return@cover false
                val incoming = active.getMediaItemAt(nextIndex).toSong()
                val scope = AppSettings.remoteArtworkScope.value
                from = outgoing.cachedCoverSource(scope)
                to = incoming.cachedCoverSource(scope)
                fullUrl = matchingAutoMixCover(from, to)
                fullUrl != null
            },
            prepared = {
                hasPrefetchedFullPlayerArtwork(requireNotNull(fullUrl)) &&
                    (from == to || hasPreparedPlayerArtworkAmbient(requireNotNull(to).url))
            },
            matchingPresentation = presentation@{
                val outgoing = active.currentMediaItem?.toSong() ?: return@presentation false
                val incoming = active.getMediaItemAt(nextIndex).toSong()
                // A video may cover the sleeve; do not infer its presentation from a still.
                if (outgoing.isVideo || incoming.isVideo) return@presentation false
                if (!autoMixCanvasAllowed()) return@presentation true
                val first = CanvasRepository.cachedAutoMixPresentation(outgoing) ?: return@presentation null
                val second = CanvasRepository.cachedAutoMixPresentation(incoming) ?: return@presentation null
                sameAutoMixCanvas(first, second)
            },
        )
    }

    private fun settlePendingAutoMixArtwork(generation: Long? = AutoMixVisualFeed.state.value?.generation) {
        if (generation != null && AutoMixVisualFeed.pending(generation)?.artworkDecisionPending == true) {
            player?.let { crossfade?.resolvePendingAutoMixArtwork(it, generation) }
        }
    }

    private suspend fun prepareNextArtwork(target: UpcomingArtwork, isCurrent: () -> Boolean) = coroutineScope {
        val active = player ?: return@coroutineScope
        val (expected, song) = expectedNextArtwork(active) ?: return@coroutineScope
        if (expected != target || !isCurrent()) return@coroutineScope
        fun valid() = isCurrent() && player?.let(::expectedNextArtwork)?.first == target

        val context = this@PlaybackService
        val url = if (target.remoteScope != null) {
            withTimeoutOrNull(NEXT_ARTWORK_RESOLVE_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { RemoteArtworkStore.resolveArt(context, song, target.remoteScope, speculative = true) }
            }
        } else song.thumbnailUrl
        if (url == null || !valid()) return@coroutineScope

        val cover = async {
            prefetchFullPlayerArtwork(context, url, ::valid).also { if (valid()) settlePendingAutoMixArtwork() }
        }
        val ambient = launch {
            cover.await()?.let { preparePlayerArtworkAmbient(url, it, ::valid) }
            if (valid()) settlePendingAutoMixArtwork()
        }
        AutoMixVisualFeed.state.map { visual ->
            visual?.takeIf {
                (it.phase == AutoMixVisualPhase.ARMED || it.mixActive && it.swapSeconds == null) && it.admitsArtwork &&
                    (it.remoteArtworkScope == null || it.remoteArtworkScope == AppSettings.remoteArtworkScope.value) &&
                    it.incoming.identity.mediaId == target.mediaId && it.incoming.identity.queueEntryId == target.queueEntryId &&
                    it.incoming.artworkUrl == target.thumbnailUrl &&
                    player?.nextMediaItemIndex == it.incoming.armedIndex && valid()
            }?.generation
        }.distinctUntilChanged().collectLatest { generation ->
            if (generation == null || !valid() || !isAutoMixArtworkUiVisible()) return@collectLatest
            coroutineScope {
                fun stillArmed(mini: Boolean = false): Boolean = valid() && allowsAutoMixArtwork(generation, mini) &&
                    AutoMixVisualFeed.pending(generation)?.let { visual ->
                        (visual.phase == AutoMixVisualPhase.ARMED || visual.mixActive && visual.swapSeconds == null) &&
                            (visual.remoteArtworkScope == null ||
                            visual.remoteArtworkScope == AppSettings.remoteArtworkScope.value)
                    } == true

                if (stillArmed(mini = true)) launch {
                    prefetchAutoMixMiniArtwork(context, url, generation) { stillArmed(mini = true) }
                }
                if (stillArmed()) {
                    cover.await()?.takeIf { stillArmed() }?.let { retainAutoMixPlayerCover(generation, it) }
                    ambient.join()
                    if (stillArmed()) retainAutoMixPlayerAmbient(generation, url)
                }
            }
        }
    }

    private var autoMixArtworkJob: Job? = null
    private var autoMixArtworkGeneration: Long? = null

    private fun allowsAutoMixArtwork(generation: Long, mini: Boolean = false): Boolean =
        AutoMixVisualFeed.state.value?.let { it.generation == generation && !it.admitsArtwork } != true &&
            AppSettings.autoMixArtwork.value.allows(AppSettings.smartFadeEnabled.value, generation, mini)

    private fun canPrepareAutoMixCanvas(generation: Long): Boolean =
        AutoMixVisualFeed.pending(generation)?.bypassArtwork == false &&
            AppSettings.autoMixArtwork.value.allows(AppSettings.smartFadeEnabled.value, generation)

    // Skip transition-only preparation when no BitChord screen is showing.
    private fun isAutoMixArtworkUiVisible(): Boolean =
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private fun prefetchAutoMixIncoming(item: MediaItem) {
        // The exact armed entry can attach to the existing next-track worker.
        player?.let(::refreshNextArtwork)
        autoMixArtworkJob?.cancel()
        val coverGeneration = AutoMixVisualFeed.state.value?.takeIf {
            isAutoMixArtworkUiVisible() && it.phase == AutoMixVisualPhase.ARMED && !it.bypassArtwork &&
                AppSettings.autoMixArtwork.value.allows(AppSettings.smartFadeEnabled.value, it.generation)
        }?.generation
        autoMixArtworkGeneration = coverGeneration
        if (coverGeneration == null) return
        autoMixArtworkJob = scope.launch {
            // Canvas lookup remains independent of still artwork.
            if (canPrepareAutoMixCanvas(coverGeneration) && autoMixCanvasAllowed()) {
                CanvasRepository.canvasFor(item.toSong())
                settlePendingAutoMixArtwork(coverGeneration)
            }
        }
    }

    private fun createCrossfadeController() = CrossfadeController(
            scope,
            active = { requireNotNull(player) },
            standby = { requireNotNull(spare) },
            onHandoff = ::adoptPlayer,
            analysisFor = { item -> trackAnalyzer.analysisFor(item.mediaId) },
            requestAnalysis = { item, durationMs ->
                item.localConfiguration?.uri?.let { uri ->
                    trackAnalyzer.request(item.mediaId, uri, durationMs / 1000.0)
                }
            },
            // "Incoming" and "outgoing" here are session roles, not players:
            // the session player's sink and the spare's. The controller maps
            // its two tracks onto them according to which side of the
            // mid-blend handoff it is on — so these read the role fields fresh
            // on every call rather than closing over an instance that will
            // have changed hands.
            filters = object : TransitionFilters {
                override fun incoming(lowPassHz: Float, highPassHz: Float) =
                    activeFilter.setCutoffs(lowPassHz, highPassHz)

                override fun outgoing(lowPassHz: Float, highPassHz: Float) =
                    spareFilter.setCutoffs(lowPassHz, highPassHz)

                override fun incomingLeadMs(): Long = activeFilter.leadUs / 1000

                override fun outgoingLeadMs(): Long = spareFilter.leadUs / 1000

                override fun incomingEq(lowDb: Float, midDb: Float, highDb: Float) =
                    activeFilter.setEq(lowDb, midDb, highDb)

                override fun outgoingEq(lowDb: Float, midDb: Float, highDb: Float) =
                    spareFilter.setEq(lowDb, midDb, highDb)

                override fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) =
                    activeFilter.setEcho(delaySeconds, send, dry)

                override fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) =
                    spareFilter.setEcho(delaySeconds, send, dry)

                override fun parkEchoes() {
                    transitionFilterA.parkEcho()
                    transitionFilterB.parkEcho()
                }
            },
            analysisRunningFor = { item -> trackAnalyzer.isAnalysing(item.mediaId) },
            // The standby is still the spare when this runs — it only becomes
            // the session player at the handoff — so the incoming track is
            // levelled on its own sink before it renders a frame, and the
            // outgoing track keeps its own gain for the rest of the blend.
            onArmIncoming = { item, nextId -> spareLoudness().track(item.mediaId, nextId) },
            artworkAdmissionFor = ::artworkAdmissionFor,
            onArmAutoMixIncoming = ::prefetchAutoMixIncoming,
            // Both sinks, not a role: the trim is about what the pair sums to.
            onBlendHeadroom = { trim ->
                loudnessA.setBlendTrim(trim)
                loudnessB.setBlendTrim(trim)
            },
            onSettled = {
                if (boundedEditState.hasPendingEdits) {
                    scope.launch {
                        applyDeferredBoundedQueueEdit()
                    }
                }
            },
            versionSwapActive = { versionSwapJob?.isActive == true },
            // Direct Source Stream fetches the next track only in the last
            // seconds before the blend, so the marker waits for its audio:
            // a window shown over a track that may still fall back to YouTube
            // promises a blend that could start late or not at all.
            // The same for a next track still waiting to become its audio version.
            nextStreamReady = { item ->
                !MusicOnlyPlayback.wants(item) &&
                    (!DirectSourceGate.isActive() || DirectSourceGate.isStreamReady(item))
            },
            mixWaveform = { item, durationMs, from, to, bins ->
                item.localConfiguration?.uri?.let { uri ->
                    trackAnalyzer.mixWaveform(item.mediaId, uri, durationMs / 1000.0, from, to, bins)
                }
            },
            onAutoMixAudioClockNeeded = { needsAutoMixAudioClock = it },
        )

    /**
     * Whether Like is offered for [item] — the player's own rule, so no surface
     * shows a heart the player doesn't: there has to be an account to record it
     * against, unless it uses device likes, which are kept in the
     * device's own Liked playlist instead (see [OfflinePlaylists]).
     */
    private fun canLike(item: MediaItem?): Boolean =
        item != null && (SignedIn.state(this).value || item.toSong().usesDeviceLikes(signedIn = false))

    /** Whether [item] is liked, by whichever of the two records owns it. */
    private fun isLiked(item: MediaItem?): Boolean {
        val song = item?.toSong() ?: return false
        // Downloaded YouTube tracks retain their account identity.
        return if (song.usesDeviceLikes(SignedIn.state(this).value)) {
            OfflinePlaylists.isLiked(song)
        } else {
            LikeState.overrides.value[song.videoId] == LikeStatus.LIKE
        }
    }

    /** Favorite and Shuffle: the only actions shown on the phone notification. */
    private fun notificationButtons(forCar: Boolean = false): List<CommandButton> {
        val liked = isLiked(player?.currentMediaItem)
        // The icon constant tells controllers like Android Auto what the button
        // means; the custom drawable swaps Material's sharp star for the
        // player's rounded one on the notification itself.
        val favorite = if (!canLike(player?.currentMediaItem)) null else CommandButton.Builder(
            if (liked) CommandButton.ICON_STAR_FILLED else CommandButton.ICON_STAR_UNFILLED,
        )
            .setCustomIconResId(if (liked) R.drawable.ic_notification_star_filled else R.drawable.ic_notification_star)
            .setSessionCommand(favoriteCommand)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .setDisplayName(getString(if (liked) R.string.remove_from_liked else R.string.like))
            .build()
        val shuffleEnabled = QueueShuffle.enabled.value
        val shuffle = CommandButton.Builder(
            if (shuffleEnabled) {
                CommandButton.ICON_SHUFFLE_ON
            } else {
                CommandButton.ICON_SHUFFLE_OFF
            },
        )
            // The player's own crossed strands, as with the star above; Previous
            // and Next follow it through res/drawable-anydpi-v4/media3_icon_*.
            // Android Auto dims only disabled buttons, so in the car "off" is the plain
            // strands and "on" gains a dot, as other car media apps mark a toggle.
            .setCustomIconResId(
                when {
                    forCar && shuffleEnabled -> R.drawable.ic_auto_shuffle_on
                    forCar || shuffleEnabled -> R.drawable.ic_notification_shuffle
                    else -> R.drawable.ic_notification_shuffle_off
                },
            )
            .setSessionCommand(shuffleCommand)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .setDisplayName(getString(if (shuffleEnabled) R.string.shuffle_off else R.string.shuffle_on))
            .build()
        return listOfNotNull(favorite, shuffle)
    }

    /**
     * Adds Radio and the party for Android Auto. Revert to original stays on the phone:
     * on a wide screen every button shows as an unlabelled icon, and a bare ↻ reads as
     * repeat to a driver.
     */
    private fun carButtons(): List<CommandButton> {
        // In a party the queue is shared: Radio acts on this player alone,
        // behind PartySync's back, so it's left out there.
        if (ListenTogether.state.value.inParty) {
            val armed = SystemClock.elapsedRealtime() < partyLeaveArmedUntil
            return notificationButtons(forCar = true) + CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(if (armed) R.drawable.ic_auto_party_leave_confirm else R.drawable.ic_auto_party_leave)
                .setSessionCommand(partyLeaveCommand)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .setDisplayName(getString(if (armed) R.string.auto_party_leave_confirm else R.string.listen_together_leave))
                .build()
        }
        val current = player?.currentMediaItem?.toSong()
        val station = current
            ?.takeIf { it.canStartStation() }
            ?.let {
                CommandButton.Builder(CommandButton.ICON_RADIO)
                    .setSessionCommand(startStationCommand)
                    .setSlots(CommandButton.SLOT_OVERFLOW)
                    .setDisplayName(getString(R.string.start_radio))
                    .build()
            }
        // SharePlay's place in the car: start a party from Now Playing, then passengers
        // scan its QR under Library > Listen together. Signed in only, as parties are.
        val party = if (!ListenTogether.hasServer || !ListenTogether.canJoin()) null else {
            // A sleeping party server can take a while to answer; the button shows it's on it.
            val creating = partyStartJob?.isActive == true
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(if (creating) R.drawable.ic_auto_party_creating else R.drawable.ic_auto_party_start)
                .setSessionCommand(partyStartCommand)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .setDisplayName(getString(if (creating) R.string.listen_together_creating else R.string.listen_together_create))
                .build()
        }
        return notificationButtons(forCar = true) + listOfNotNull(station, party)
    }

    /**
     * Whether this phone is in a car: projecting to Android Auto, or itself an Android
     * Automotive head unit. The platform's own answer (the car-connection provider and its
     * update broadcast, what androidx.car.app's CarConnection reads), not the session's
     * controllers: Android Auto browses through a legacy connection that never reports
     * connecting, and its controller is dropped after five idle minutes mid-drive.
     */
    @Volatile private var inCar = false

    private val carConnectionReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshCarConnection()
    }

    /** Screen off, on and unlocked, for the lock screen player. */
    private val screenStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Buffering counts as playing: the listener asked for sound. A
            // paused track counts too, if the listener asked for that.
            val playing = player?.let {
                it.mediaItemCount > 0 && (it.playWhenReady || AppSettings.lockScreenWhenPaused.value)
            } == true
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> com.music.bitchord.ui.lockscreen.LockScreenController.onScreenOff(context, playing)
                Intent.ACTION_SCREEN_ON -> com.music.bitchord.ui.lockscreen.LockScreenController.onScreenOn(context, playing)
                Intent.ACTION_USER_PRESENT -> com.music.bitchord.ui.lockscreen.LockScreenController.onUserPresent()
            }
        }
    }

    private fun refreshCarConnection() {
        scope.launch(Dispatchers.IO) {
            val connected = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE) ||
                runCatching {
                    contentResolver.query(CAR_CONNECTION_URI, arrayOf(CAR_CONNECTION_STATE), null, null, null)
                        ?.use { it.moveToFirst() && it.getInt(0) != CAR_CONNECTION_NONE }
                }.getOrNull() == true
            withContext(Dispatchers.Main) {
                if (connected == inCar) return@withContext
                inCar = connected
                // The car's buttons, and the plain artist line in place of lyrics; see updateLyricSubtitle.
                refreshCustomLayouts()
                updateLyricSubtitle()
            }
        }
    }

    /**
     * Pushes the current button state to every surface: Favorite/Shuffle on
     * the phone, plus Radio/Revert while a car is connected.
     *
     * The phone's media panel, Android Auto and a car's own media centre all
     * read the platform session's custom actions, and Media3 has one slot for
     * those that both the broadcast layout and the notification controller's
     * override write into: whichever lands last wins. So both get the same
     * list. A broadcast that always carried the car buttons put Start radio
     * and Revert on the phone's panel and made its buttons flicker between
     * two and four, depending on which write a playback update caught.
     */
    private fun refreshCustomLayouts() {
        val session = mediaSession ?: return
        val buttons = if (!inCar) notificationButtons() else carButtons()
        // Media3 republishes the platform playback state on every call, changed or not, and
        // Android Auto redraws its queue from the top on each one. This runs on every timeline
        // change and like-state lookup, several times around a song change, a mix's finish
        // among them, so a driver who had scrolled the queue was thrown back up again.
        val controller = session.getMediaNotificationControllerInfo()
        if (buttons == publishedButtons && session === publishedButtonsSession && controller === publishedButtonsController) return
        publishedButtons = buttons
        publishedButtonsSession = session
        publishedButtonsController = controller
        // Media button preferences, not the deprecated custom layout. Every button sits in
        // the overflow slot, which is what Media3 made of the custom layout here anyway:
        // Previous and Next are always reserved (see the session extras), so nothing else
        // may take the back or forward slots. Same buttons, same places, current API.
        session.setMediaButtonPreferences(buttons)
        // The broadcast reaches the notification controller and the platform
        // session too, but only this per-controller call republishes the
        // platform playback state straight away.
        controller?.let { session.setMediaButtonPreferences(it, buttons) }
    }

    /** What [refreshCustomLayouts] last published, and to which session and notification controller. */
    private var publishedButtons: List<CommandButton>? = null
    private var publishedButtonsSession: MediaSession? = null
    private var publishedButtonsController: MediaSession.ControllerInfo? = null

    /**
     * Replaces everything around the current track with its YouTube Music
     * radio. The playing item itself is retained, so asking from Android Auto
     * does not restart the song or lose the current position.
     */
    private fun startStationFromSession() {
        // A party's queue is PartySync's; a station here would only drift from it.
        if (ListenTogether.state.value.inParty) return
        val originalPlayer = player ?: return
        val currentItem = originalPlayer.currentMediaItem ?: return
        val seed = currentItem.toSong().takeIf { it.canStartStation() } ?: return
        val originalManualQueue = (0 until originalPlayer.mediaItemCount)
            .map { originalPlayer.getMediaItemAt(it) }
            .filterNot { it.fromAutoplay }
            .map { it.mediaId }

        stationActionJob?.cancel()
        stationActionJob = scope.launch {
            val radioSeed = seed.copy(radioName = seed.title)
            val related = loadAutoplayTracks(
                existing = listOf(radioSeed),
                seedSong = radioSeed,
                limit = INITIAL_STATION_TRACKS,
            ).getOrElse {
                TrackLog.w(
                    "BitChord",
                    "Android Auto station failed: ${it.message}",
                    about = seed.videoId,
                )
                return@launch
            }
            if (related.isEmpty()) return@launch

            val activePlayer = player ?: return@launch
            val activeManualQueue = (0 until activePlayer.mediaItemCount)
                .map { activePlayer.getMediaItemAt(it) }
                .filterNot { it.fromAutoplay }
                .map { it.mediaId }
            if (activePlayer.currentMediaItem?.mediaId != currentItem.mediaId ||
                activeManualQueue != originalManualQueue
            ) {
                return@launch
            }

            beginRadioQueue()
            val currentIndex = activePlayer.currentMediaItemIndex
            // Station first, old tail after, so the current track is never
            // briefly last and AutoPlay does not append this radio again.
            activePlayer.addMediaItems(currentIndex + 1, related.map { it.toMediaItem() })
            val oldTail = currentIndex + 1 + related.size
            if (oldTail < activePlayer.mediaItemCount) {
                activePlayer.removeMediaItems(oldTail, activePlayer.mediaItemCount)
            }
            if (currentIndex > 0) activePlayer.removeMediaItems(0, currentIndex)
            saveQueueSnapshotImmediately(activePlayer)
        }
    }

    private var versionSwapJob: Job? = null
    private var versionSwapGeneration = 0

    /**
     * Seamlessly transitions between two versions/sources of the same track
     * (e.g. switching between YouTube film/video audio and release FLAC/streaming audio)
     * using a smooth equal-power crossfade across the two ExoPlayers so there is zero
     * audible stutter, gap, pause or loading hiccup.
     */
    private fun smoothSwapCurrentTrackVersion(
        targetMediaItem: MediaItem,
        onSwapCommitted: (() -> Unit)? = null,
    ) {
        val activePlayer = player ?: return
        val currentIndex = activePlayer.currentMediaItemIndex
        if (currentIndex !in 0 until activePlayer.mediaItemCount) return
        val currentItem = activePlayer.currentMediaItem ?: return
        // Listen Together plays the one track every member has, and a version
        // swap is a purely local choice about which cut of it to hear — see
        // [ListenTogether]'s own note on why Automix stays off in a party for
        // the same reason. The toggle is hidden client-side for this, but the
        // command can still arrive from a controller that predates the hide.
        if (ListenTogether.state.value.inParty) {
            TrackLog.d("BitChord", "version swap ignored: in a Listen Together party", about = currentItem.mediaId)
            return
        }
        // Never while Automix is mid-blend: both fades share the same
        // active/standby pair, and starting a version swap here would tear
        // the standby player away from a transition already using it. The
        // reverse — Automix arming while a version swap is running — is
        // guarded symmetrically in [createCrossfadeController].
        if (crossfade?.isTransitioning() == true) {
            TrackLog.d("BitChord", "version swap deferred: Automix is mid-transition", about = currentItem.mediaId)
            return
        }
        // A receiver or watch owns the audio path; swapping the local player
        // underneath it would restart/desync the remote stream.
        if (shouldDeferVersionSwap(remoteSpeakerActive = speakers.active)) {
            TrackLog.d("BitChord", "version swap deferred: remote speaker is active", about = currentItem.mediaId)
            return
        }

        val sourceSong = currentItem.toSong()
        val targetSong = targetMediaItem.toSong()
        // YouTube's own map for an officially paired cut, which needs nothing
        // fetched or measured — so it is used whether or not smart alignment
        // is on, and the measurement is skipped.
        val officialMap = YtMusicRepository.versionTimeMap(sourceSong.videoId, targetSong.videoId)
        val measureAlignment = officialMap == null && AppSettings.smartVersionAlignment.value
        // The bar's sheen still covers the whole swap — standby buffering and
        // the fade — for a mapped cut. Switching back to the version a switch
        // came from has no resolve in front of it, so without this the only
        // thing on the bar would be the fade, too short to read as a switch.
        val holdsSwitchBar = measureAlignment || officialMap != null

        versionSwapJob?.cancel()
        val generation = ++versionSwapGeneration
        versionSwapJob = scope.launch(Dispatchers.Main) {
            val mediaId = targetMediaItem.mediaId
            swappingMediaId = mediaId
            if (holdsSwitchBar) {
                AppSettings.versionAlignmentInProgress.value = true
            }
            try {
                val startPosition = activePlayer.currentPosition
                val alignmentOffsetMs = if (measureAlignment) {
                    prepareVersionAlignment(sourceSong, targetSong, startPosition)
                } else {
                    0L
                }
                // Where a moment of the playing cut lands in the other one. A
                // measured offset is one shift for the whole track; YouTube's
                // map is per stretch, so a skit mid-video maps correctly too.
                val alignedPosition: (Long) -> Long = if (officialMap != null) {
                    { pos -> officialMap.map(pos).coerceAtLeast(0L) }
                } else {
                    { pos -> (pos + alignmentOffsetMs).coerceAtLeast(0L) }
                }
                if (officialMap != null) {
                    val mapped = alignedPosition(startPosition)
                    VersionAudioAligner.publishPhase(
                        VersionAudioAligner.beginAttempt(sourceSong.videoId, targetSong.videoId),
                        VersionAudioAligner.CutPhase.ALIGNED,
                        mapped - startPosition,
                    )
                    TrackLog.d(
                        "BitChord",
                        "version swap using YouTube's time map: ${startPosition}ms -> ${mapped}ms",
                        about = sourceSong.videoId,
                    )
                }

                if (player !== activePlayer ||
                    activePlayer.currentMediaItemIndex != currentIndex ||
                    activePlayer.currentMediaItem?.mediaId != sourceSong.videoId
                ) {
                    swappingMediaId = null
                    return@launch
                }

                val standbyPlayer = spare
                // Crossfade is unconditional: the setting that used to gate it
                // is gone, so the only thing that can decline the fade is having
                // no standby player to fade with.
                val canCrossfade = standbyPlayer != null &&
                    (activePlayer.isPlaying || activePlayer.playbackState == Player.STATE_READY)

                if (!canCrossfade || standbyPlayer == null) {
                    val pos = alignedPosition(activePlayer.currentPosition)
                    val wasPlaying = activePlayer.playWhenReady
                    activePlayer.replaceMediaItem(currentIndex, targetMediaItem)
                    activePlayer.seekTo(currentIndex, pos)
                    if (wasPlaying) activePlayer.play()
                    onSwapCommitted?.invoke()
                    refreshCustomLayouts()
                    swappingMediaId = null
                    return@launch
                }

                // Build replacement playlist for standby player
                val newItems = (0 until activePlayer.mediaItemCount).map { i ->
                    if (i == currentIndex) targetMediaItem else activePlayer.getMediaItemAt(i)
                }
                val wasPlaying = activePlayer.playWhenReady
                val alignedStartPos = alignedPosition(activePlayer.currentPosition)

            // Reset and configure standby player
            standbyPlayer.stop()
            standbyPlayer.clearMediaItems()
            standbyPlayer.skipSilenceEnabled = activePlayer.skipSilenceEnabled
            standbyPlayer.repeatMode = activePlayer.repeatMode
            standbyPlayer.shuffleModeEnabled = false
            // The listener's speed, not the active player's: straight after an
            // Advanced Automix blend the active player is still easing off its
            // beatmatch stretch, and copying that would keep it for good.
            standbyPlayer.setPlaybackSpeed(AppSettings.playbackSpeed.value)
            standbyPlayer.volume = 0f
            standbyPlayer.setMediaItems(newItems, currentIndex, alignedStartPos)
            spareLoudness().track(mediaId, nextMediaIdOf(standbyPlayer))
            standbyPlayer.playWhenReady = false
            standbyPlayer.prepare()

            // Wait for standby to buffer and reach STATE_READY in the background
            val timeoutAt = SystemClock.elapsedRealtime() + 7_000L
            var isReady = false
            while (isActive && SystemClock.elapsedRealtime() < timeoutAt) {
                if (player !== activePlayer ||
                    activePlayer.currentMediaItemIndex != currentIndex
                ) {
                    // Active player moved to another track or was changed
                    standbyPlayer.stop()
                    standbyPlayer.clearMediaItems()
                    standbyPlayer.volume = 1f
                    swappingMediaId = null
                    return@launch
                }

                if (standbyPlayer.playbackState == Player.STATE_READY) {
                    isReady = true
                    break
                }
                if (standbyPlayer.playbackState == Player.STATE_IDLE && standbyPlayer.playerError != null) {
                    break
                }
                delay(20)
            }

            if (!isReady) {
                TrackLog.w("BitChord", "version swap standby player failed to prepare, applying directly", about = mediaId)
                standbyPlayer.stop()
                standbyPlayer.clearMediaItems()
                standbyPlayer.volume = 1f
                swappingMediaId = null
                val pos = alignedPosition(activePlayer.currentPosition)
                activePlayer.replaceMediaItem(currentIndex, targetMediaItem)
                activePlayer.seekTo(currentIndex, pos)
                if (wasPlaying) activePlayer.play()
                onSwapCommitted?.invoke()
                onTrackBecameCurrent(
                    targetMediaItem,
                    previousEnded = false,
                    reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                    alreadyAudible = true,
                )
                refreshCustomLayouts()
                return@launch
            }

            // Sync playback position with exact live position right before starting playback on standby
            standbyPlayer.seekTo(currentIndex, alignedPosition(activePlayer.currentPosition))

            val willPlay = wasPlaying && activePlayer.playWhenReady
            if (willPlay) {
                // Start it right away rather than waiting the seek out first:
                // the outgoing player keeps running through every one of these
                // steps, so each moment the incoming one spends frozen before
                // its audio actually starts is a moment it enters the fade
                // behind — a few hundred reads as a doubled word rather than
                // as an alignment.
                standbyPlayer.play()
                val runningTimeout = SystemClock.elapsedRealtime() + 600L
                while (isActive && !standbyPlayer.isPlaying && SystemClock.elapsedRealtime() < runningTimeout) {
                    delay(10)
                }
                if (standbyPlayer.isPlaying) {
                    // Now that it is producing audio — still at zero volume —
                    // put it exactly where the outgoing player is *now*. The
                    // near-seek lands inside the buffer it already holds, so
                    // the drift accumulated above collapses to this seek's own
                    // resume time, which is the one part that cannot go.
                    standbyPlayer.seekTo(currentIndex, alignedPosition(activePlayer.currentPosition))
                    val resyncTimeout = SystemClock.elapsedRealtime() + 300L
                    while (isActive && standbyPlayer.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() < resyncTimeout) {
                        delay(10)
                    }
                }
            } else {
                // Paused swap: nothing is running on either side, so the first
                // seek is already exact — it only has to finish before the
                // fade adopts the player.
                val seekTimeout = SystemClock.elapsedRealtime() + 400L
                while (isActive && standbyPlayer.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() < seekTimeout) {
                    delay(10)
                }
            }

            // Smooth equal-power crossfade transition (~550ms audio morph)
            val swapCrossfadeMs = 550L
            val fadeStart = SystemClock.elapsedRealtime()
            if (!holdsSwitchBar) {
                AppSettings.smartMixInProgress.value = true
            }

            try {
                while (isActive) {
                    val elapsed = SystemClock.elapsedRealtime() - fadeStart
                    val progress = (elapsed.toFloat() / swapCrossfadeMs).coerceIn(0f, 1f)

                    if (player !== activePlayer || activePlayer.currentMediaItemIndex != currentIndex) {
                        standbyPlayer.stop()
                        standbyPlayer.clearMediaItems()
                        standbyPlayer.volume = 1f
                        activePlayer.volume = 1f
                        swappingMediaId = null
                        return@launch
                    }

                    if (standbyPlayer.playWhenReady != activePlayer.playWhenReady) {
                        standbyPlayer.playWhenReady = activePlayer.playWhenReady
                    }

                    val inGain = sin(progress * (PI / 2.0)).toFloat()
                    val outGain = cos(progress * (PI / 2.0)).toFloat()
                    standbyPlayer.volume = inGain
                    activePlayer.volume = outGain
                    // The same headroom a crossfade takes, and for the same
                    // reason — see [LoudnessProcessor]. More so here: two
                    // versions of one song line up peak for peak.
                    val swapTrim = 1f / sqrt((inGain + outGain).coerceAtLeast(1f))
                    loudnessA.setBlendTrim(swapTrim)
                    loudnessB.setBlendTrim(swapTrim)

                    if (progress >= 1f) break
                    delay(16)
                }

                // Adopt incoming player cleanly
                adoptPlayerForVersionSwap(outgoing = activePlayer, incoming = standbyPlayer)
                onSwapCommitted?.invoke()
            } finally {
                loudnessA.setBlendTrim(1f)
                loudnessB.setBlendTrim(1f)
                if (!holdsSwitchBar) {
                    AppSettings.smartMixInProgress.value = false
                }
            }
            } finally {
                if (generation == versionSwapGeneration) {
                    AppSettings.versionAlignmentInProgress.value = false
                }
            }
        }
    }

    /**
     * Fetches the other cut's opening and measures its offset against the
     * playing one. Playback stays on the current version until this returns.
     *
     * Returns `0` — no shift — rather than refusing the switch: a swap landing
     * on the wrong second beats staying put. What it never does is return `0`
     * silently. [VersionAudioAligner.status] walks fetch → measure → result
     * the whole way through and stays at the result once the swap lands, so
     * stats for nerds can say which of the three happened and what the shift
     * came out as.
     */
    /**
     * One measurement per pair, shared by every caller that asks for it, and
     * launched on [scope] rather than on whichever caller asked first.
     *
     * That is the whole point: [versionSwapJob] gets cancelled every time a
     * newer switch outranks it or the listener backs out, and before this the
     * FFT pass cancelled with it — so backing out of a switch and asking for
     * it again a moment later paid for the decode and the correlation twice.
     * A caller that stops waiting now only stops *waiting*; the pass keeps
     * running here and still lands in [VersionAudioAligner]'s cache for
     * whoever asks next, including a caller that never existed yet when this
     * was started.
     */
    private val versionAlignmentMeasurements = ConcurrentHashMap<Pair<String, String>, Deferred<Long?>>()

    private fun measureVersionAlignmentAsync(sourceSong: Song, targetSong: Song): Deferred<Long?> {
        val sourceId = sourceSong.videoId
        val targetId = targetSong.videoId
        val key = sourceId to targetId
        VersionAudioAligner.getCachedOffsetMs(sourceId, targetId)?.let { return CompletableDeferred(it) }
        versionAlignmentMeasurements[key]?.let { return it }
        val deferred = scope.async(Dispatchers.Main) {
            try {
                val sourceUri = Uri.parse(sourceSong.localUri ?: AutomixAnalysisSource.opusUri(sourceId))
                val targetUri = Uri.parse(targetSong.localUri ?: AutomixAnalysisSource.opusUri(targetId))
                withContext(Dispatchers.IO) {
                    // Together rather than one after the other: two independent
                    // range reads that the sequential version made the listener pay
                    // for in series, on top of a wait they were already in.
                    val sourceHead = async {
                        sourceSong.localUri != null ||
                            AudioCache.awaitAnalysisHead(sourceUri, ALIGNMENT_HEAD_TIMEOUT_MS)
                    }
                    val targetHead = async {
                        targetSong.localUri != null ||
                            AudioCache.awaitAnalysisHead(targetUri, ALIGNMENT_HEAD_TIMEOUT_MS)
                    }
                    val sourceReady = sourceHead.await()
                    val targetReady = targetHead.await()
                    if (!sourceReady || !targetReady) {
                        // Carried on to the measurement anyway: the aligner opens
                        // whatever opening is largest on disk, and a short one
                        // still correlates better than not trying at all.
                        TrackLog.w(
                            "BitChord",
                            "version alignment head short on disk (source=$sourceReady, " +
                                "target=$targetReady) for '${sourceSong.title}'",
                            sourceId,
                        )
                    }
                }
                withTimeoutOrNull(ALIGNMENT_MEASURE_TIMEOUT_MS) {
                    VersionAudioAligner.findOffsetMs(
                        context = this@PlaybackService,
                        sourceSong = sourceSong,
                        targetSong = targetSong,
                    )
                }
            } finally {
                // The cache entry [VersionAudioAligner] wrote on success is the
                // one that matters from here on; this map only exists to fold
                // concurrent askers into the one pass actually running.
                versionAlignmentMeasurements.remove(key)
            }
        }
        versionAlignmentMeasurements[key] = deferred
        return deferred
    }

    private suspend fun prepareVersionAlignment(
        sourceSong: Song,
        targetSong: Song,
        currentPosMs: Long,
    ): Long {
        val sourceId = sourceSong.videoId
        val targetId = targetSong.videoId

        VersionAudioAligner.getCachedOffsetMs(sourceId, targetId)?.let { cached ->
            val cachedToken = VersionAudioAligner.beginAttempt(sourceId, targetId)
            VersionAudioAligner.publishPhase(
                cachedToken,
                VersionAudioAligner.CutPhase.ALIGNED,
                cached,
                fromCache = true,
            )
            return cached
        }

        val token = VersionAudioAligner.beginAttempt(sourceId, targetId)
        try {
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FETCHING)
            val deferred = measureVersionAlignmentAsync(sourceSong, targetSong)
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.MEASURING)
            val measured = deferred.await()
            if (measured == null) {
                TrackLog.w(
                    "BitChord",
                    "version alignment found nothing to measure for '${sourceSong.title}'; switching with no shift",
                    sourceId,
                )
                VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FAILED)
                return 0L
            }
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.ALIGNED, measured)
            return measured
        } catch (e: CancellationException) {
            // Outranked by a second switch, or the service went away mid-measure.
            // Left as it stands, the status line would keep reporting a swap
            // that is never going to land. The measurement itself is
            // unaffected — see [measureVersionAlignmentAsync].
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FAILED)
            throw e
        }
    }

    /**
     * Credits [incoming]'s configured audio format to its own current track,
     * for a player taken over mid-play.
     *
     * [formatListener] reports a format once, when the renderer is configured,
     * and the incoming player configured its renderer during the blend, while
     * the listener was still on the outgoing one. So [audioFormatFor] went on
     * naming the outgoing track for the whole of the incoming one, and
     * [adoptCachedTrack] — which refuses any format not credited to the track
     * asking — never got past it: a track crossfaded into from the disk cache
     * never had its second look, and never showed "Upgrading quality".
     *
     * A renderer that has no format yet credits nothing; its callback is still
     * to come, and now there is a listener to hear it.
     */
    private fun adoptFormatOf(incoming: ExoPlayer) {
        if (incoming.audioFormat == null) return
        audioFormatFor = incoming.currentMediaItem?.mediaId
    }

    private fun adoptPlayerForVersionSwap(outgoing: ExoPlayer, incoming: ExoPlayer) {
        setSessionOwner(outgoing, owns = false)
        setSessionOwner(incoming, owns = true)

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)

        player = incoming
        spare = outgoing

        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter

        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)
        adoptFormatOf(incoming)

        switchSessionPlayer(incoming, requireNotNull(crossfade))
        // The version swap installs a new live player; the controller must not
        // keep listening to the retired one for seeks/errors/end-of-media.
        crossfade?.listenTo(incoming)

        incoming.volume = 1f
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f

        swappingMediaId = null
        refreshCustomLayouts()

        onTrackBecameCurrent(
            incoming.currentMediaItem,
            previousEnded = false,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            alreadyAudible = true,
        )
    }

    /** Reopens the current song through YouTube and remembers that choice. */
    private fun revertCurrentToOriginal() {
        val activePlayer = player ?: return
        val index = activePlayer.currentMediaItemIndex
        if (index !in 0 until activePlayer.mediaItemCount) return
        val song = activePlayer.currentMediaItem?.toSong() ?: return
        if (!song.hasYouTubeOriginal() ||
            song.localUri != null ||
            OriginalVersion.isPinned(song.videoId)
        ) {
            return
        }

        OriginalVersion.pin(song.videoId)
        val position = activePlayer.currentPosition
        val wasPlaying = activePlayer.isPlaying
        swappingMediaId = song.videoId
        activePlayer.replaceMediaItem(index, song.toDirectYouTubeMediaItem())
        activePlayer.seekTo(index, position)
        if (wasPlaying) activePlayer.play()
        refreshCustomLayouts()
    }

    /**
     * Swaps the current track to an alternate version (video/audio).
     * This is called from the UI when the user wants to switch between
     * video and audio versions of a track.
     */
    private fun swapCurrentToVersion(args: Bundle) {
        val activePlayer = player ?: return
        val index = activePlayer.currentMediaItemIndex
        if (index !in 0 until activePlayer.mediaItemCount) return
        val song = activePlayer.currentMediaItem?.toSong() ?: return

        val targetVideoId = args.getString("targetVideoId")
        val targetIsVideo = args.getBoolean("targetIsVideo", false)

        if (targetVideoId == null || targetVideoId == song.videoId) return

        val position = activePlayer.currentPosition
        val wasPlaying = activePlayer.isPlaying
        // The new item has a different id, so the transition callback must be
        // told to treat it as the same listen, not a new track to record.
        swappingMediaId = targetVideoId
        PlaybackTracker.onVersionSwapped(song.videoId, targetVideoId)

        // Create the target song with the appropriate flags
        val targetSong = song.copy(
            videoId = targetVideoId,
            isVideo = targetIsVideo,
            isVideoOrigin = if (targetIsVideo) false else song.isVideoOrigin,
        )

        activePlayer.replaceMediaItem(index, targetSong.toMediaItem())
        activePlayer.seekTo(index, position)
        if (wasPlaying) activePlayer.play()
        refreshCustomLayouts()
    }

    private fun queueUndoFingerprint(): QueueUndoFingerprint? {
        val raw = player ?: return null
        val party = ListenTogether.state.value
        val context = boundedContextRegistry.snapshot()
        return QueueUndoFingerprint(
            player = raw,
            items = (0 until raw.mediaItemCount).map(raw::getMediaItemAt),
            currentIndex = raw.currentMediaItemIndex,
            repeatMode = raw.repeatMode,
            playWhenReady = if (speakers.active) speakers.playWhenReady else raw.playWhenReady,
            contextToken = boundedContextToken,
            contextRegistryToken = context?.contextToken,
            contextVersion = context?.version,
            window = boundedContextWindow?.snapshot(),
            edits = boundedEditState,
            source = boundedContextSource,
            sourceConfigs = SourceRegistry.configs.value.toList(),
            routeRevision = queueUndoRouteRevision,
            castActive = castPlayback.active,
            watchActive = watchSpeaker.active,
            outputId = resolveActiveOutputDevice()?.id,
            selectedOutputId = AudioRouting.selectedId.value,
            partyCode = party.code,
            partyQueueSeq = party.queue.seq,
            partyPlaybackSeq = party.playback.seq,
            partyPlaybackQueueSeq = party.playback.queueSeq,
            controlsLocked = party.controlsLocked,
        )
    }

    private fun invalidateQueueUndo() {
        queueUndoInvalidationRevision++
        queueUndoEdit = null
        queueUndoExpiryJob?.cancel()
        queueUndoExpiryJob = null
        QueueScreenUndo.clear()
    }

    private fun checkQueueUndoValidity() {
        val edit = queueUndoEdit ?: return
        if (SystemClock.elapsedRealtime() >= edit.expiresAt ||
            crossfade?.isTransitioning() == true || versionSwapJob?.isActive == true ||
            queueUndoFingerprint() != edit.after
        ) invalidateQueueUndo()
    }

    private fun isQueueUndoRestoring(raw: ExoPlayer): Boolean = queueUndoRestoreBatch?.let {
        it.player === raw && (it.applying || it.matches(raw))
    } == true

    private suspend fun settleQueueUndoEdit(): Boolean = withTimeoutOrNull(5_000L) {
        versionSwapJob?.join()
        if (crossfade?.isTransitioning() == true) crossfade?.onSkipRequested()
        while (crossfade?.isTransitioning() == true || versionSwapJob?.isActive == true) delay(16L)
        true
    } ?: false

    private fun queueEntryIdentities(args: Bundle): List<QueueEntryIdentity>? {
        val mediaIds = args.getStringArrayList(EXTRA_QUEUE_BULK_MEDIA_IDS) ?: return null
        val entryIds = args.getStringArrayList(EXTRA_QUEUE_BULK_ENTRY_IDS) ?: return null
        val hasEntryIds = args.getBooleanArray(EXTRA_QUEUE_BULK_ENTRY_ID_PRESENT) ?: return null
        val occurrences = args.getIntArray(EXTRA_QUEUE_BULK_OCCURRENCES) ?: return null
        if (mediaIds.isEmpty() || mediaIds.size != entryIds.size ||
            mediaIds.size != hasEntryIds.size || mediaIds.size != occurrences.size
        ) return null
        if (mediaIds.indices.any {
                mediaIds[it].isBlank() || occurrences[it] < 0 ||
                    (hasEntryIds[it] && entryIds[it].isEmpty()) ||
                    (!hasEntryIds[it] && entryIds[it].isNotEmpty())
            }
        ) return null
        return mediaIds.indices.map { index ->
            QueueEntryIdentity(
                mediaIds[index],
                entryIds[index].takeIf { hasEntryIds[index] },
                occurrences[index],
            )
        }
    }

    private fun resolveQueueEntryIndices(
        before: QueueUndoFingerprint,
        identities: List<QueueEntryIdentity>,
        window: QueueWindow?,
    ): List<Int> {
        val candidates = HashMap<Pair<String, String?>, MutableList<Int>>()
        before.items.forEachIndexed { index, item ->
            candidates.getOrPut(item.mediaId to item.queueEntryId) { mutableListOf() } += index
        }
        val requested = HashSet<QueueEntryIdentity>()
        val indices = mutableListOf<Int>()
        identities.forEach { identity ->
            if (!requested.add(identity)) return@forEach
            // Keyed by both ids, so the row found is that entry's occurrence.
            val index = candidates[identity.mediaId to identity.queueEntryId]
                ?.getOrNull(identity.occurrence) ?: return@forEach
            val item = before.items[index]
            if (index > before.currentIndex && item.queueTier == QueueTier.CONTEXT) {
                val canonicalIndex = item.canonicalIndex
                val cycleId = item.contextCycleId
                if (window == null || canonicalIndex == null || cycleId == null ||
                    !window.exclude(QueueWindowEntry(canonicalIndex, cycleId))
                ) return@forEach
            }
            indices += index
        }
        return indices.sorted()
    }

    private fun sameQueueUndoRoute(
        before: QueueUndoFingerprint,
        current: QueueUndoFingerprint,
    ): Boolean = before.player === current.player &&
        before.contextToken == current.contextToken &&
        before.contextRegistryToken == current.contextRegistryToken &&
        before.source == current.source &&
        before.sourceConfigs == current.sourceConfigs &&
        before.routeRevision == current.routeRevision &&
        before.castActive == current.castActive &&
        before.watchActive == current.watchActive &&
        before.outputId == current.outputId &&
        before.selectedOutputId == current.selectedOutputId &&
        before.partyCode == current.partyCode &&
        before.controlsLocked == current.controlsLocked

    private suspend fun finishQueueUndoRemoval(
        before: QueueUndoFingerprint,
        raw: ExoPlayer,
        oldPosition: Long,
        removedCurrent: Boolean,
        mutationSettled: CompletableDeferred<Unit>,
        removedCount: Int,
        messageForCount: (Int) -> String,
    ): Boolean {
        partySync?.onLocalIntent()
        saveQueueSnapshotImmediately(raw)
        val synchronousAfter = queueUndoFingerprint() ?: return true
        val settlingRevision = queueUndoInvalidationRevision
        // Complete the transition's own bounded refill before publishing the baseline.
        // External intent, navigation, route/party/source changes still reject the inverse.
        boundedTopUpJob?.join()
        val settled = withTimeoutOrNull(1_000L) { mutationSettled.await(); true } ?: false
        if (queueUndoMutationSettled === mutationSettled) queueUndoMutationSettled = null
        if (!settled) return true
        delay(1L)
        val after = queueUndoFingerprint() ?: return true
        if (queueUndoInvalidationRevision != settlingRevision ||
            after != synchronousAfter.copy(items = after.items, window = after.window, edits = after.edits) ||
            after.edits.contextGeneration != synchronousAfter.edits.contextGeneration ||
            !isQueueUndoSubsequence(synchronousAfter.items, after.items)
        ) return true
        val token = UUID.randomUUID().toString()
        val edit = QueueUndoEdit(
            token, before, oldPosition, removedCurrent, after,
            SystemClock.elapsedRealtime() + 4_500L,
        )
        queueUndoEdit = edit
        QueueScreenUndo.publish(QueueUndoNotice(token, messageForCount(removedCount)))
        queueUndoExpiryJob = scope.launch {
            while (queueUndoEdit === edit) {
                delay(minOf(100L, (edit.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L)))
                checkQueueUndoValidity()
            }
        }
        return true
    }

    private suspend fun removeQueueEntriesWithUndo(args: Bundle): Boolean {
        if (ListenTogether.state.value.controlsLocked) return false
        val requested = queueUndoFingerprint() ?: return false
        val identities = queueEntryIdentities(args) ?: return false
        if (!settleQueueUndoEdit()) return false
        val before = queueUndoFingerprint() ?: return false
        if (!sameQueueUndoRoute(requested, before) || ListenTogether.state.value.controlsLocked) return false
        if (before.window != null &&
            (before.contextToken != before.contextRegistryToken || boundedContextWindow == null)
        ) return false

        val contextWindow = before.window?.let { QueueWindow.restore(it) }
        val indices = resolveQueueEntryIndices(before, identities, contextWindow)
        if (indices.isEmpty()) return false
        val raw = before.player
        val oldPosition = (if (speakers.active) speakers.positionMs else raw.currentPosition).coerceAtLeast(0L)
        val removedCurrent = before.currentIndex in indices
        invalidateQueueUndo()
        boundedContextWindow = contextWindow
        val mutationSettled = CompletableDeferred<Unit>()
        queueUndoMutationSettled = mutationSettled
        try {
            var end = indices.size
            while (end > 0) {
                var start = end - 1
                while (start > 0 && indices[start - 1] == indices[start] - 1) start--
                raw.removeMediaItems(indices[start], indices[end - 1] + 1)
                end = start
            }
        } catch (error: Exception) {
            queueUndoMutationSettled = null
            boundedContextWindow = before.window?.let { QueueWindow.restore(it) }
            throw error
        }
        val removedCount = before.items.size - raw.mediaItemCount
        if (removedCount <= 0) {
            queueUndoMutationSettled = null
            boundedContextWindow = before.window?.let { QueueWindow.restore(it) }
            return false
        }
        return finishQueueUndoRemoval(
            before = before,
            raw = raw,
            oldPosition = oldPosition,
            removedCurrent = removedCurrent,
            mutationSettled = mutationSettled,
            removedCount = removedCount,
            messageForCount = { count ->
                resources.getQuantityString(R.plurals.queue_removed_count, count, count)
            },
        )
    }

    /** Same native remove/clear semantics as before; only this command records an inverse. */
    private suspend fun removeQueueWithUndo(args: Bundle, clear: Boolean): Boolean {
        if (ListenTogether.state.value.controlsLocked) return false
        val requested = queueUndoFingerprint() ?: return false
        val requestedIndex = args.getInt(EXTRA_QUEUE_MOVE_INDEX, -1)
        if (!clear) {
            val item = requested.items.getOrNull(requestedIndex) ?: return false
            if (item.mediaId != args.getString(EXTRA_QUEUE_MOVE_MEDIA) ||
                item.queueEntryId != args.getString(EXTRA_QUEUE_MOVE_ENTRY)
            ) return false
        }
        if (!settleQueueUndoEdit() || queueUndoFingerprint() != requested) return false
        val before = queueUndoFingerprint() ?: return false
        if (before.window != null && before.contextToken != before.contextRegistryToken) return false
        val raw = before.player
        val indices = if (clear) {
            (before.currentIndex + 1 until before.items.size).filter {
                before.items[it].queueTier == QueueTier.USER_QUEUE
            }
        } else listOf(requestedIndex)
        if (indices.isEmpty()) return false
        val oldPosition = (if (speakers.active) speakers.positionMs else raw.currentPosition).coerceAtLeast(0L)
        val removedCurrent = before.currentIndex in indices
        invalidateQueueUndo()
        val mutationSettled = CompletableDeferred<Unit>()
        queueUndoMutationSettled = mutationSettled
        try {
            if (clear) QueueCoordinator.clearUserQueue(raw) else raw.removeMediaItem(requestedIndex)
        } catch (error: Exception) {
            queueUndoMutationSettled = null
            throw error
        }
        if (raw.mediaItemCount == before.items.size) {
            queueUndoMutationSettled = null
            boundedContextWindow = before.window?.let { QueueWindow.restore(it) }
            return false
        }
        val removedCount = before.items.size - raw.mediaItemCount
        return finishQueueUndoRemoval(
            before = before,
            raw = raw,
            oldPosition = oldPosition,
            removedCurrent = removedCurrent,
            mutationSettled = mutationSettled,
            removedCount = removedCount,
            messageForCount = {
                if (clear) getString(R.string.queue_cleared)
                else getString(
                    R.string.queue_removed_song,
                    before.items[requestedIndex].mediaMetadata.title?.toString().orEmpty(),
                )
            },
        )
    }

    /** Whether reinsertion alone can recover the snapshot without touching the decoder/clock. */
    private fun isQueueUndoSubsequence(held: List<MediaItem>, original: List<MediaItem>): Boolean {
        var next = 0
        original.forEach { if (next < held.size && held[next] === it) next++ }
        return next == held.size
    }

    private suspend fun undoQueueEdit(args: Bundle): Boolean {
        checkQueueUndoValidity()
        val edit = queueUndoEdit ?: return false
        if (args.getString(EXTRA_QUEUE_UNDO_TOKEN) != edit.token) return false
        if (!settleQueueUndoEdit()) return false
        checkQueueUndoValidity()
        if (queueUndoEdit !== edit) return false
        val raw = player ?: return false
        val before = edit.before
        val restoredWindow = before.window?.let { QueueWindow.restore(it) }
        val reinsertOnly = !edit.removedCurrent &&
            isQueueUndoSubsequence(edit.after.items, before.items)
        val position = if (edit.removedCurrent) edit.positionMs else
            (if (speakers.active) speakers.positionMs else raw.currentPosition).coerceAtLeast(0L)
        invalidateQueueUndo() // Consume before any callbacks: an inverse is never itself undoable.
        boundedTopUpJob?.cancel()
        boundedTopUpJob = null
        boundedContextWindow = restoredWindow
        boundedEditState = before.edits
        val batch = QueueUndoRestoreBatch(raw, before.items, before.currentIndex)
        queueUndoRestoreBatch = batch
        try {
            if (reinsertOnly) {
                var index = 0
                while (index < before.items.size) {
                    if (index < raw.mediaItemCount && raw.getMediaItemAt(index) === before.items[index]) {
                        index++
                    } else {
                        val start = index
                        val nextHeld = if (index < raw.mediaItemCount) raw.getMediaItemAt(index) else null
                        while (index < before.items.size && before.items[index] !== nextHeld) index++
                        raw.addMediaItems(start, before.items.subList(start, index))
                    }
                }
            } else {
                // Never use the session wrapper's indexed seek: that is a semantic jump.
                raw.setMediaItems(before.items, before.currentIndex, position)
                raw.prepare()
                raw.playWhenReady = !speakers.active && before.playWhenReady
                if (speakers.active &&
                    !speakers.restoreQueueCurrent(raw.currentMediaItem, position, before.playWhenReady)
                ) return false
            }
            // Keep the guard through the queued onEvents batch, not just the setters.
            batch.applying = false
            val settled = withTimeoutOrNull(1_000L) { batch.settled.await(); true } ?: false
            if (!settled) return false
            if (!batch.matches(raw) || player !== raw) return false
            saveQueueSnapshotImmediately(raw)
            partySync?.onLocalIntent()
            return true
        } finally {
            if (queueUndoRestoreBatch === batch) queueUndoRestoreBatch = null
        }
    }

    /**
     * A queue-screen tap on a history row. Outside a party and a bounded
     * context, the row is played again at the playhead (see
     * [QueueCoordinator.replayFromHistory]). A bounded context's cursor follows
     * its CONTEXT rows' source order and a party's queue is the server's, so
     * there it stays the plain backward seek it always was. False means the
     * row could not be found or the caller should fall back to that seek.
     */
    private suspend fun replayFromHistory(args: Bundle): Boolean {
        if (ListenTogether.state.value.controlsLocked || ListenTogether.state.value.inParty) return false
        val before = mediaSession?.player ?: return false
        val requestedIndex = args.getInt(EXTRA_QUEUE_MOVE_INDEX, -1)
        val entryId = args.getString(EXTRA_QUEUE_MOVE_ENTRY)
        val mediaId = args.getString(EXTRA_QUEUE_MOVE_MEDIA)
        val candidates = (0 until before.mediaItemCount).filter { index ->
            val candidate = before.getMediaItemAt(index)
            candidate.mediaId == mediaId && candidate.queueEntryId == entryId
        }
        val originalIndex = if (entryId != null) {
            candidates.singleOrNull() ?: candidates.firstOrNull { it == requestedIndex }
        } else candidates.firstOrNull { it == requestedIndex }
        if (originalIndex == null || originalIndex >= before.currentMediaItemIndex) return false
        val original = before.getMediaItemAt(originalIndex)
        if (boundedContextWindow != null && original.queueTier == QueueTier.CONTEXT) return false
        val contextGeneration = boundedEditState.contextGeneration
        // A standby owns a snapshot of the old running order. Settle it before
        // editing, then reacquire the player in case the handoff adopted it.
        if (!settleQueueUndoEdit() || ListenTogether.state.value.controlsLocked ||
            ListenTogether.state.value.inParty || boundedEditState.contextGeneration != contextGeneration
        ) return false
        val activePlayer = activeSessionPlayer ?: return false
        val from = (0 until activePlayer.mediaItemCount)
            .filter { activePlayer.getMediaItemAt(it) === original }.singleOrNull() ?: return false
        if (!activePlayer.replayFromHistory(from)) return false
        player?.let(::saveQueueSnapshotImmediately)
        return true
    }

    private suspend fun moveQueueEntryToUser(args: Bundle): Boolean {
        if (ListenTogether.state.value.controlsLocked) return false
        val before = mediaSession?.player ?: return false
        val requestedIndex = args.getInt(EXTRA_QUEUE_MOVE_INDEX, -1)
        val entryId = args.getString(EXTRA_QUEUE_MOVE_ENTRY)
        val mediaId = args.getString(EXTRA_QUEUE_MOVE_MEDIA)
        val candidates = (0 until before.mediaItemCount).filter { index ->
            val candidate = before.getMediaItemAt(index)
            candidate.mediaId == mediaId && candidate.queueEntryId == entryId
        }
        val originalIndex = if (entryId != null) {
            candidates.singleOrNull() ?: candidates.firstOrNull { it == requestedIndex }
        } else candidates.firstOrNull { it == requestedIndex }
        if (originalIndex == null || originalIndex == before.currentMediaItemIndex) return false
        val original = before.getMediaItemAt(originalIndex)
        val wasHistory = originalIndex < before.currentMediaItemIndex
        val contextGeneration = boundedEditState.contextGeneration
        val partyCode = ListenTogether.state.value.code
        // A standby owns a snapshot of the old running order. Settle it before
        // editing, then reacquire the player in case the handoff adopted it.
        if (!settleQueueUndoEdit() || ListenTogether.state.value.controlsLocked ||
            ListenTogether.state.value.code != partyCode || boundedEditState.contextGeneration != contextGeneration
        ) return false
        val activePlayer = mediaSession?.player ?: return false
        val from = (0 until activePlayer.mediaItemCount)
            .filter { activePlayer.getMediaItemAt(it) === original }.singleOrNull() ?: return false
        if (from == activePlayer.currentMediaItemIndex ||
            (from < activePlayer.currentMediaItemIndex) != wasHistory
        ) return false
        val item = activePlayer.getMediaItemAt(from)
        val timeline = (0 until activePlayer.mediaItemCount).map { activePlayer.getMediaItemAt(it).toSong() }
        val insertion = QueueCoordinator.findUserQueueInsertionIndex(
            timeline = timeline,
            currentIndex = activePlayer.currentMediaItemIndex,
            isNext = AppSettings.swipeToPlayNext.value,
        )
        val target = if (from < insertion) insertion - 1 else insertion
        if (item.queueTier == QueueTier.USER_QUEUE && from == target) return false
        val window = boundedContextWindow
        if (!wasHistory && item.queueTier == QueueTier.CONTEXT && window != null &&
            !ListenTogether.state.value.inParty
        ) {
            if (boundedContextToken == null ||
                boundedContextRegistry.snapshot()?.contextToken != boundedContextToken
            ) return false
            val canonicalIndex = item.canonicalIndex ?: return false
            val cycleId = item.contextCycleId ?: return false
            // The canonical index identifies this source occurrence, even when
            // other source positions have the same media id. Filtering this
            // cycle prevents refill/refresh from recreating the promoted row.
            val excluded = window.snapshot().excludedEntries
            val lastPlannedOccurrence = cycleId > window.cycleId &&
                (0 until window.canonicalSize).none { index ->
                    index != canonicalIndex && QueueWindowEntry(index, cycleId) !in excluded
                }
            // Materialization and commit admit only the immediately following
            // cycle. Retain its last source occurrence rather than strand refill;
            // the move still succeeds, so this one occurrence can appear twice.
            if (!lastPlannedOccurrence &&
                !window.exclude(QueueWindowEntry(canonicalIndex, cycleId))
            ) return false
        }
        // This is the session's native player, not a controller round-trip through
        // resolveMediaItems: retain canonical metadata, URI, and occurrence identity.
        activePlayer.replaceMediaItem(from, QueueShuffle.withQueueMetadata(item, newTier = QueueTier.USER_QUEUE))
        if (from != target) activePlayer.moveMediaItem(from, target)
        if (from == target) {
            val entryId = item.queueEntryId
            if (entryId != null) {
                mediaSession?.let { session ->
                    val extras = Bundle(session.sessionExtras)
                    val revision = extras.getLong(EXTRA_QUEUE_REFRESH_REVISION, 0L) + 1L
                    extras.putLong(EXTRA_QUEUE_REFRESH_REVISION, revision)
                    extras.putString(EXTRA_QUEUE_REFRESH_ENTRY_ID, entryId)
                    extras.putString(EXTRA_QUEUE_REFRESH_MEDIA_ID, item.mediaId)
                    extras.putString(EXTRA_QUEUE_REFRESH_TIER, QueueTier.USER_QUEUE.name)
                    session.setSessionExtras(extras)
                }
            }
        }
        // Retiering the first context row can leave its index unchanged; that
        // still counts as an explicit queue edit for a listening party.
        partySync?.onLocalIntent()
        player?.let(::saveQueueSnapshotImmediately)
        return true
    }

    private fun toggleShuffleFromSession() {
        if (ListenTogether.state.value.controlsLocked) {
            reportPartyLocked()
            return
        }
        crossfade?.cancelAutoMixVisual()
        val window = boundedContextWindow
        if (window != null && !ListenTogether.state.value.inParty) {
            val target = !(boundedEditState.desiredShuffle ?: window.isShuffleEnabled)
            boundedEditState = BoundedQueueEdits.requestShuffle(
                boundedEditState,
                desiredShuffle = target,
            )
            if (crossfade?.isTransitioning() != true) applyDeferredBoundedQueueEdit()
            return
        }
        // A party's queue is the server's, not the album last played here.
        // A stale canonical order would let turning shuffle off splice that
        // album back in whenever the party plays one of its tracks.
        if (ListenTogether.state.value.inParty) QueueShuffle.clearCanonicalContext()
        player?.let(QueueShuffle::toggle)
        refreshCustomLayouts()
    }

    /**
     * Latest desired shuffle state wins. Nothing logical is mutated until the
     * actual crossfade settlement callback; thus the outgoing and standby
     * queues cannot be based on different generations of the logical order.
     */
    private fun applyDeferredBoundedQueueEdit() {
        val exoPlayer = player ?: return
        val window = boundedContextWindow ?: return
        if (ListenTogether.state.value.inParty || crossfade?.isTransitioning() == true) return
        val settlement = BoundedQueueEdits.settle(
            state = boundedEditState,
            settledGeneration = boundedEditState.contextGeneration,
        )
        val edit = settlement.edit ?: return
        boundedEditState = settlement.state
        boundedContextAnchor(exoPlayer)?.let { anchor ->
            if (window.currentCanonicalIndex != anchor) window.jumpTo(anchor)
        }
        if (edit.desiredShuffle != null) {
            window.setShuffle(edit.desiredShuffle, shuffleSeed = Random.nextLong())
            QueueShuffle.setEnabled(edit.desiredShuffle)
            AppSettings.setShuffleEnabled(edit.desiredShuffle)
            replaceBoundedUpcoming(exoPlayer, window)
        }
        if (edit.refresh) replaceBoundedUpcoming(exoPlayer, window)
        if (edit.topUp) {
            applyBoundedContextTopUp()
        }
        refreshCustomLayouts()
    }

    /** Replace only the bounded upcoming tail, retaining current/history and tiers. */
    private fun replaceBoundedUpcoming(exoPlayer: ExoPlayer, window: QueueWindow) {
        val snapshot = boundedContextRegistry.snapshot() ?: return
        if (snapshot.contextToken != boundedContextToken) return
        window.extendTo(snapshot.songs.size)
        val from = exoPlayer.currentMediaItemIndex + 1
        if (from < 0) return
        val existing = (from until exoPlayer.mediaItemCount).map(exoPlayer::getMediaItemAt)
        val users = existing.filter { it.queueTier == QueueTier.USER_QUEUE }
        val autoplay = existing.filter { it.queueTier == QueueTier.AUTOPLAY }
        val existingContext = existing.filter { it.queueTier == QueueTier.CONTEXT }
            .associateBy { QueueWindowEntry(it.canonicalIndex ?: -1, it.contextCycleId ?: window.cycleId) }
        val context = BoundedQueuePlanner.physicalUpcoming(
            window = window,
            repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL &&
                BoundedQueuePlanner.canRepeat(snapshot.continuationState),
        ).map { entry ->
            existingContext[entry] ?: boundedMediaItem(
                snapshot.songs[entry.canonicalIndex], entry.canonicalIndex, entry.cycleId,
            )
        }
        QueueShuffle.replaceChanged(exoPlayer, from, exoPlayer.mediaItemCount, users + context + autoplay)
    }

    /**
     * Installs the first bounded window for an album/playlist request.  The
     * complete list stays in [boundedContextRegistry]; only the bounded plan is
     * converted to Media3 items.  This command is intentionally handled by the
     * service so the physical edit uses the raw ExoPlayer and never trips the
     * PartySync user-intent path.
     */
    private fun startBoundedContext(args: Bundle) {
        val requestToken = args.getString(EXTRA_BOUNDED_CONTEXT_SONGS) ?: return
        val request = BoundedContextRequests.take(requestToken) ?: return
        val result = prepareBoundedContext(request) ?: return
        val exoPlayer = player ?: return
        crossfade?.cancelAutoMixVisual()
        exoPlayer.setMediaItems(result.mediaItems, result.startIndex, result.startPositionMs)
        saveBoundedContextSnapshot(exoPlayer)
        exoPlayer.prepare()
        exoPlayer.play()
    }

    // Must run on the player/application thread. Does not set the player's queue.
    private fun prepareBoundedContext(
        request: BoundedContextRequests.Request,
    ): MediaSession.MediaItemsWithStartPosition? {
        val exoPlayer = player ?: return null
        if (CastController.state.value.casting || castPlayback.active) {
            request.handoffToken?.let(BoundedContextRequests::discard)
            return null
        }
        BoundedContextPersistence.clearImmediately()
        boundedEditState = BoundedQueueEdits.invalidateContext(boundedEditState)

        val source = request.source
        val requestedSongs = request.songs
            .filterNot { it.isUnresolvedSpotify }
            .map { it.copy(
                queueTier = QueueTier.CONTEXT,
                playbackSource = source.title,
                playbackSourceType = source.type,
                playbackSourceId = source.id,
            ) }
        if (requestedSongs.isEmpty()) return null

        // request.startIndex counts the unfiltered list; each unresolved row dropped
        // before it shifts the tapped song down one.
        val requestedIndex = request.songs.take(request.startIndex.coerceAtLeast(0))
            .count { !it.isUnresolvedSpotify }
            .coerceIn(requestedSongs.indices)
        val selectedKey = requestedSongs[requestedIndex].contextEntryKey()
        val contextToken = "${source.type.name}:${source.id.orEmpty()}:${UUID.randomUUID()}"
        val registered = boundedContextRegistry.register(
            contextToken = contextToken,
            sourceKey = "${source.type.name}:${source.id.orEmpty()}",
            browseId = source.id,
            songs = requestedSongs,
            continuationToken = request.continuationToken,
        )
        val selectedIndex = registered.songs.indexOfFirst { it.contextEntryKey() == selectedKey }
            .takeIf { it >= 0 } ?: 0
        val shuffle = request.shuffle
        // A fresh seed per start: the default one is fixed, which gave the
        // same album the same "shuffled" order every time it was played.
        val window = QueueWindow(registered.songs.size, shuffleSeed = Random.nextLong())
            .startAt(selectedIndex, shuffle)

        boundedContinuationJob?.cancel()
        boundedContextWindow = window
        boundedContextToken = contextToken
        boundedContextSource = source
        boundedContextRequest = request
        BoundedContextRequests.publish(request, registered)

        val currentIndex = exoPlayer.currentMediaItemIndex
        val upcoming = if (currentIndex in 0 until exoPlayer.mediaItemCount) {
            (currentIndex + 1 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it) }
        } else {
            emptyList()
        }
        val userQueue = upcoming.filter { it.queueTier == QueueTier.USER_QUEUE }.map(MediaItem::toSong)
        // The old queue's AutoPlay tail is not carried over, as the flat path
        // in [QueueTimeline.buildContextQueue] does not: it was suggested for
        // the music being replaced, and with ten of them already waiting at the
        // end [loadAutoplayForCurrentTrack] never asks for this context's own.
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        val repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL
        val plan = BoundedQueuePlanner.buildInitialPlan(
            contextSnapshot = registered,
            selectedIndex = selectedIndex,
            queueWindow = window,
            preservedUserQueue = userQueue,
            repeatAll = repeatAll,
        )

        // Off the main thread: this is the one step here that scales with the
        // whole list, and [toMediaItem] stats every downloaded track. Shuffle
        // toggled before it lands reads the player's own rows, then this replaces them.
        boundedCanonicalJob?.cancel()
        QueueShuffle.clearCanonicalContext()
        boundedCanonicalJob = scope.launch(Dispatchers.Default) {
            val canonicalItems = registered.songs.mapIndexed { index, song ->
                val canonical = song.copy(queueEntryId = "context:$contextToken:$index")
                QueueShuffle.withQueueMetadata(
                    canonical.toMediaItem(),
                    newEntryId = canonical.queueEntryId,
                    newCanonicalIndex = index,
                    newTier = QueueTier.CONTEXT,
                )
            }
            if (isActive) QueueShuffle.setCanonicalContext(canonicalItems)
        }

        val items = boundedMediaItems(plan, window)
        val start = plan.history.size
        startBoundedContinuationLoading(contextToken)
        return MediaSession.MediaItemsWithStartPosition(
            ImmutableList.copyOf(items), start.coerceIn(items.indices), 0L,
        )
    }

    /** Clears local bounded state before a non-context queue replaces the player. */
    private fun clearBoundedContext() {
        boundedEditState = BoundedQueueEdits.invalidateContext(boundedEditState)
        boundedContextRequest?.handoffToken?.let(BoundedContextRequests::discard)
        boundedCanonicalJob?.cancel()
        boundedCanonicalJob = null
        boundedContinuationJob?.cancel()
        boundedContinuationJob = null
        boundedTopUpJob?.cancel()
        boundedTopUpJob = null
        boundedContextRegistry.register(
            contextToken = "cleared:${UUID.randomUUID()}",
            sourceKey = "cleared",
            browseId = null,
            songs = emptyList(),
            continuationToken = null,
        )
        BoundedContextPersistence.clearImmediately()
        boundedContextWindow = null
        boundedContextToken = null
        boundedContextSource = null
        boundedContextRequest = null
        QueueShuffle.clearCanonicalContext()
    }

    /** Follows the continuation independently of the detail-page lifecycle. */
    private fun startBoundedContinuationLoading(contextToken: String) {
        boundedContinuationJob?.cancel()
        boundedContinuationJob = scope.launch {
            var failures = 0
            while (isActive && boundedContextToken == contextToken) {
                val request = boundedContextRegistry.claimContinuation(contextToken) ?: return@launch
                val page = withContext(Dispatchers.IO) {
                    YtMusicRepository.moreSongs(request.continuationToken).getOrNull()
                }
                if (page == null) {
                    // fail() leaves the token claimable. A single dropped
                    // request used to end loading for good, leaving both the
                    // queue and the page cut short; retry with backoff, then
                    // hand the walk back to the detail page.
                    boundedContextRegistry.fail(request)
                    if (++failures > BOUNDED_CONTINUATION_RETRIES_MS.size) {
                        boundedContextRequest?.handoffToken?.let(BoundedContextRequests::release)
                        return@launch
                    }
                    delay(BOUNDED_CONTINUATION_RETRIES_MS[failures - 1])
                    continue
                }
                failures = 0
                val source = boundedContextSource
                val songs = page.songs.map { song ->
                    if (source == null) song else song.copy(
                        queueTier = QueueTier.CONTEXT,
                        playbackSource = source.title,
                        playbackSourceType = source.type,
                        playbackSourceId = source.id,
                    )
                }
                val result = boundedContextRegistry.complete(
                    request,
                    ContinuationPage(songs = songs, continuationToken = page.continuation),
                )
                if (result.status != ContinuationResultStatus.COMPLETED) return@launch
            }
        }
    }

    private fun scheduleBoundedContextTopUp() {
        if (player?.let(::isQueueUndoRestoring) == true) return
        if (boundedContextWindow == null || boundedContextToken == null) return
        boundedEditState = BoundedQueueEdits.requestTopUp(boundedEditState)
        if (boundedTopUpJob?.isActive == true) return
        boundedTopUpJob = scope.launch {
            if (ListenTogether.state.value.inParty) return@launch
            if (crossfade?.isTransitioning() == true) {
                return@launch
            }
            applyBoundedContextTopUp()
            boundedEditState = boundedEditState.copy(topUpPending = false)
        }
    }

    private fun applyBoundedContextTopUp() {
        val exoPlayer = player ?: return
        val window = boundedContextWindow ?: return
        val snapshot = boundedContextRegistry.snapshot() ?: return
        if (snapshot.contextToken != boundedContextToken) return
        window.extendTo(snapshot.songs.size)
        val currentIndex = boundedContextAnchor(exoPlayer) ?: window.currentCanonicalIndex ?: return
        if (window.currentCanonicalIndex != currentIndex) {
            window.jumpTo(currentIndex)
        }
        val now = exoPlayer.currentMediaItemIndex
        val afterCurrent = if (now in 0 until exoPlayer.mediaItemCount) {
            (now + 1 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it) }
        } else emptyList()
        val existingEntries = afterCurrent
            .filter { it.queueTier == QueueTier.CONTEXT }
            .mapNotNull { item ->
                val canonicalIndex = QueueShuffle.getCanonicalIndex(item) ?: return@mapNotNull null
                QueueWindowEntry(canonicalIndex, item.contextCycleId ?: window.cycleId)
            }
        val repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL &&
            BoundedQueuePlanner.canRepeat(snapshot.continuationState)
        val additions = BoundedQueuePlanner.topUpEntries(
            window = window,
            materialized = existingEntries,
            repeatAll = repeatAll,
        )
        if (additions.isEmpty()) return
        val autoplayIndex = (now + 1 until exoPlayer.mediaItemCount)
            .firstOrNull { exoPlayer.getMediaItemAt(it).queueTier == QueueTier.AUTOPLAY }
            ?: exoPlayer.mediaItemCount
        val items = additions.map { entry ->
            boundedMediaItem(snapshot.songs[entry.canonicalIndex], entry.canonicalIndex, entry.cycleId)
        }
        exoPlayer.addMediaItems(autoplayIndex, items)
    }

    private fun boundedContextAnchor(exoPlayer: ExoPlayer): Int? {
        val current = exoPlayer.currentMediaItem
        if (current?.queueTier == QueueTier.CONTEXT) {
            QueueShuffle.getCanonicalIndex(current)?.let { return it }
        }
        val currentIndex = exoPlayer.currentMediaItemIndex
        for (index in currentIndex - 1 downTo 0) {
            val item = exoPlayer.getMediaItemAt(index)
            if (item.queueTier == QueueTier.CONTEXT) {
                QueueShuffle.getCanonicalIndex(item)?.let { return it }
            }
        }
        return null
    }

    private fun syncBoundedContextCursor(exoPlayer: ExoPlayer, mediaItem: MediaItem?) {
        if (isQueueUndoRestoring(exoPlayer)) return
        val window = boundedContextWindow ?: return
        if (ListenTogether.state.value.inParty) return
        if (mediaItem?.queueTier != QueueTier.CONTEXT) return
        val canonicalIndex = QueueShuffle.getCanonicalIndex(mediaItem) ?: return
        val cycle = mediaItem.contextCycleId
        if (cycle != null) {
            window.commit(QueueWindowEntry(canonicalIndex, cycle))
        } else if (window.currentCanonicalIndex != canonicalIndex) {
            window.jumpTo(canonicalIndex)
        }
    }

    /** Re-establishes the local bounded projection after PartySync gives up ownership. */
    private fun rebuildBoundedContextAfterParty() {
        val exoPlayer = player ?: return
        val window = boundedContextWindow ?: return
        val snapshot = boundedContextRegistry.snapshot() ?: return
        if (snapshot.contextToken != boundedContextToken) return
        val anchor = boundedContextAnchor(exoPlayer)
        if (anchor == null || anchor !in snapshot.songs.indices) {
            // The party may have replaced the queue with tracks that have no
            // local canonical identity. Preserve that queue rather than reset
            // playback into an unproven bounded reconstruction.
            clearBoundedContext()
            return
        }
        if (window.currentCanonicalIndex != anchor) window.jumpTo(anchor)
        // Shuffle toggled in the party cleared this; the projection needs it back.
        QueueShuffle.setCanonicalContext(
            snapshot.songs.mapIndexed { index, song ->
                val canonical = song.copy(queueEntryId = "context:${snapshot.contextToken}:$index")
                QueueShuffle.withQueueMetadata(
                    canonical.toMediaItem(),
                    newEntryId = canonical.queueEntryId,
                    newCanonicalIndex = index,
                    newTier = QueueTier.CONTEXT,
                )
            },
        )
        boundedEditState = BoundedQueueEdits.requestRefresh(boundedEditState)
        if (crossfade?.isTransitioning() != true) applyDeferredBoundedQueueEdit()
    }

    private fun boundedMediaItems(plan: BoundedContextPlan, window: QueueWindow): List<MediaItem> {
        val canonical = plan.canonicalContext
        val history = plan.history.map { song ->
            boundedMediaItem(song, canonical.indexOfFirst { it.contextEntryKey() == song.contextEntryKey() }, window.cycleId)
        }
        val current = boundedMediaItem(plan.current, plan.currentCanonicalIndex, window.cycleId)
        val user = plan.userQueue.map { it.copy(queueEntryId = it.queueEntryId ?: UUID.randomUUID().toString()).toMediaItem() }
        val context = plan.contextUpcoming.map { entry ->
            boundedMediaItem(canonical[entry.canonicalIndex], entry.canonicalIndex, entry.cycleId)
        }
        val autoplay = plan.autoplay.map { it.copy(queueEntryId = it.queueEntryId ?: UUID.randomUUID().toString()).toMediaItem() }
        return history + listOf(current) + user + context + autoplay
    }

    private fun boundedMediaItem(song: Song, canonicalIndex: Int, cycleId: Long): MediaItem {
        val entry = song.copy(
            queueTier = QueueTier.CONTEXT,
            queueEntryId = "window:${UUID.randomUUID()}",
        )
        return QueueShuffle.withQueueMetadata(
            entry.toMediaItem(),
            newEntryId = entry.queueEntryId,
            newCanonicalIndex = canonicalIndex,
            newTier = QueueTier.CONTEXT,
            newContextCycleId = cycleId,
        )
    }

    private fun toggleAutoplayFromNotification() {
        val party = ListenTogether.state.value
        // A locked guest's toggle would flip their own saved AutoPlay and then be refused
        // by the server; refuse it here, with the host-only notice, before either.
        if (party.controlsLocked) {
            reportPartyLocked()
            return
        }
        val enabled = if (party.inParty) !party.playback.autoplayEnabled else !AppSettings.autoplay.value
        AppSettings.setAutoplay(enabled)
        if (party.inParty) {
            // The party owns this setting while connected. The state frame
            // wakes whichever connected member currently won the supplier
            // election, including after the host has become unreachable.
            ListenTogether.setAutoplay(enabled)
            refreshCustomLayouts()
            return
        }
        if (enabled) {
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            loadAutoplayForCurrentTrack()
        } else {
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            dropAutoplayTracksFromQueue()
            // Switching AutoPlay off is the listener saying they don't want
            // those tracks; leaving a stash behind would put them back the next
            // time repeat-all ended.
            repeatAllStash = emptyList()
            repeatAllStashSeed = null
        }
        refreshCustomLayouts()
    }

    /**
     * Tops the queue back up to [MAX_QUEUED_AUTOPLAY] AutoPlay-suggested tracks
     * ahead of whatever is currently playing. Run on every track change rather
     * than only once the queue runs dry, so a freshly played suggestion is
     * replaced by a new one appended after the ones still waiting instead of
     * everything arriving in one burst at the end of the queue.
     */
    private fun loadAutoplayForCurrentTrack() {
        val exoPlayer = player ?: return
        if (isQueueUndoRestoring(exoPlayer)) return
        val party = ListenTogether.state.value
        if (!autoplayEnabled(party) ||
            exoPlayer.repeatMode == Player.REPEAT_MODE_ALL ||
            (party.inParty && autoplaySupplierId(party) != party.you?.memberId)
        ) {
            return
        }
        if (boundedContextWindow != null && !boundedAutoplayEligible(exoPlayer)) {
            return
        }
        val current = exoPlayer.currentMediaItem?.toSong() ?: return
        if (AppSettings.dontRepeatSuggestions.value) sessionSongHistory += current
        // In a party the server's queue is the one being topped up, and this
        // player's copy of it lags behind by however long reconcile is held off
        // — read from the copy, a batch that had already landed counted as
        // missing and the same station was sent again.
        val queuedAutoplay = partyAutoplayWaiting(party, current.videoId)
            ?: (exoPlayer.currentMediaItemIndex + 1 until exoPlayer.mediaItemCount)
                .count { exoPlayer.getMediaItemAt(it).fromAutoplay }
        val needed = MAX_QUEUED_AUTOPLAY - queuedAutoplay
        if (needed <= 0) return
        if (autoplaySeed == current.videoId) return
        autoplaySeed = current.videoId
        autoplayLoadJob = scope.launch {
            var remaining = needed
            var emptyRefreshesRemaining = MAX_AUTOPLAY_EMPTY_REFRESHES
            // Which song seeds the radio: this one first, then — when its radio
            // has nothing new left — the songs before it, one further back each
            // time, as the web player's watchdog does.
            var seedBack = 0
            while (isActive) {
                val activePlayer = player ?: return@launch
                val activeParty = ListenTogether.state.value
                if (!autoplayEnabled(activeParty) ||
                    activePlayer.repeatMode == Player.REPEAT_MODE_ALL ||
                    activePlayer.currentMediaItem?.mediaId != current.videoId ||
                    (activeParty.inParty && autoplaySupplierId(activeParty) != activeParty.you?.memberId)
                ) {
                    return@launch
                }
                val queueSongs = (0 until activePlayer.mediaItemCount)
                    .map { activePlayer.getMediaItemAt(it).toSong() } +
                    activeParty.queue.items.takeIf { activeParty.inParty }.orEmpty().map { it.toSong() }
                val existing = if (AppSettings.dontRepeatSuggestions.value) {
                    queueSongs + sessionSongHistory
                } else {
                    queueSongs
                }
                val seedSong = if (seedBack == 0) {
                    current
                } else {
                    val at = activePlayer.currentMediaItemIndex - seedBack
                    if (at >= 0) activePlayer.getMediaItemAt(at).toSong() else current
                }
                val result = loadAutoplayTracks(existing, seedSong, remaining)
                val resolved = result.getOrElse {
                    TrackLog.w(
                        "BitChord",
                        "notification autoplay failed: ${it.message}",
                        about = current.videoId,
                    )
                    emptyList()
                }
                val latestPlayer = player ?: return@launch
                val latestParty = ListenTogether.state.value
                if (!autoplayEnabled(latestParty) ||
                    latestPlayer.repeatMode == Player.REPEAT_MODE_ALL ||
                    latestPlayer.currentMediaItem?.mediaId != current.videoId ||
                    (latestParty.inParty && autoplaySupplierId(latestParty) != latestParty.you?.memberId)
                ) {
                    return@launch
                }
                if (resolved.isNotEmpty()) {
                    if (latestParty.inParty) {
                        // Do not mutate ExoPlayer directly here. The server's
                        // state broadcast reconciles every device atomically,
                        // including this one, and keeps the AutoPlay section
                        // identical for all listeners.
                        val landed = topUpPartyAutoplay(current.videoId, resolved)
                        if (!landed) {
                            TrackLog.w(
                                "BitChord",
                                "party did not take AutoPlay's tracks; releasing the seed to retry",
                                about = current.videoId,
                            )
                            // Nothing was queued, so these are still unheard and
                            // must not be written off as already suggested.
                            autoplaySeed = null
                            return@launch
                        }
                    } else {
                        // The queue may have changed while the radio request
                        // was out — a station landing behind it is the usual
                        // case — so check against what is queued now, not the
                        // snapshot the batch was picked against.
                        val queuedNow = (0 until latestPlayer.mediaItemCount)
                            .map { latestPlayer.getMediaItemAt(it).toSong() }
                        val room = MAX_QUEUED_AUTOPLAY -
                            (latestPlayer.currentMediaItemIndex + 1 until latestPlayer.mediaItemCount)
                                .count { latestPlayer.getMediaItemAt(it).fromAutoplay }
                        val fresh = resolved
                            .filterNot { song -> queuedNow.any { QueueBuilder.isSameRecording(it, song) } }
                            .take(room.coerceAtLeast(0))
                        if (fresh.isNotEmpty()) latestPlayer.addMediaItems(fresh.map { it.toMediaItem() })
                    }
                    if (AppSettings.dontRepeatSuggestions.value) sessionSongHistory += resolved
                    return@launch
                }

                // Empty and failed responses used to leave [autoplaySeed]
                // latched to this track, suppressing every later callback and
                // leaving AutoPlay visibly on with no queue. While the current
                // item is genuinely the end of the queue, make a delayed fresh
                // request. Keep it bounded: a radio with no usable unique songs
                // must not turn into a permanent background polling loop: it
                // asks again every [AUTOPLAY_WATCHDOG_MS] only while this song
                // plays at the end of the queue, and stops with it.
                val at = latestPlayer.currentMediaItemIndex
                if (at < 0 || at != latestPlayer.mediaItemCount - 1) return@launch
                if (emptyRefreshesRemaining-- > 0) {
                    delay(AUTOPLAY_EMPTY_REFRESH_DELAY_MS)
                } else {
                    delay(AUTOPLAY_WATCHDOG_MS)
                    // Paused: wait for play rather than asking on behalf of nobody.
                    while (isActive && player?.playWhenReady == false) delay(AUTOPLAY_WATCHDOG_MS)
                    // This song's radio came back with nothing new: seed from an earlier one.
                    seedBack = if (at - (seedBack + 1) >= 0) seedBack + 1 else 0
                }
                remaining = MAX_QUEUED_AUTOPLAY
            }
        }
    }

    /**
     * How many AutoPlay tracks the party already has waiting after [videoId],
     * or null outside a party or while its queue does not hold that track yet.
     */
    private fun partyAutoplayWaiting(party: ListenTogether.State, videoId: String): Int? {
        if (!party.inParty) return null
        if (partyQueueIndexOf(party.queue, party.playback, videoId) < 0) return null
        return partyUpcomingAfter(party.queue, party.playback, videoId).count { it.fromAutoplay }
    }

    /** One party top-up at a time; see [topUpPartyAutoplay]. */
    private val partyAutoplayLock = Mutex()

    /**
     * Sends [suggestions] to the party and waits for them to come back.
     *
     * A control is a request, not a write, and the server does refuse these: a
     * queue already at its upcoming limit, or a party locked to a host this
     * device is not. The refusal comes back on a frame nothing here is waiting
     * for, so the party's own copy of the queue is the only confirmation — and
     * what this returns.
     *
     * Serialised, and the send-and-wait not cancellable, because a track change
     * cancels the load in flight and starts another: the second used to read
     * the party before the first batch had echoed, find nothing waiting, and
     * send the same station again — every suggestion twice, on every device.
     * Holding the lock until the echo means the next top-up reads a queue that
     * already has these in it, and filters against it.
     */
    private suspend fun topUpPartyAutoplay(currentId: String, suggestions: List<Song>): Boolean =
        partyAutoplayLock.withLock {
            withContext(NonCancellable) {
                val party = ListenTogether.state.value
                val waiting = partyUpcomingAfter(party.queue, party.playback, currentId)
                val waitingIds = waiting.mapTo(HashSet()) { it.videoId }
                val room = MAX_QUEUED_AUTOPLAY - waiting.count { it.fromAutoplay }
                val fresh = suggestions.filterNot { it.videoId in waitingIds }.take(room.coerceAtLeast(0))
                if (fresh.isEmpty()) return@withContext true
                ListenTogether.queueAdd(fresh.map { it.toPartyTrack(0L) })
                val added = fresh.first().videoId
                withTimeoutOrNull(PARTY_QUEUE_ECHO_TIMEOUT_MS) {
                    ListenTogether.state.first { state -> state.queue.items.any { it.videoId == added } }
                } != null
            }
        }

    /** AutoPlay tracks ahead of the current one as of the last queue edit. */
    private var autoplayAheadSeen = 0

    /** Re-arms AutoPlay when an external queue edit empties or shrinks its tail. */
    private fun refreshAutoplayIfQueueEmpty() {
        val exoPlayer = player ?: return
        if (isQueueUndoRestoring(exoPlayer)) return
        val aheadNow = (exoPlayer.currentMediaItemIndex + 1 until exoPlayer.mediaItemCount)
            .count { exoPlayer.getMediaItemAt(it).fromAutoplay }
        // Removing some of AutoPlay's tracks leaves a non-empty tail, which the
        // empty-tail check below misses; a shrunken tail needs topping up too.
        val tailShrank = aheadNow < autoplayAheadSeen
        autoplayAheadSeen = aheadNow
        if (!autoplayQueueNeedsRefresh(
                enabled = autoplayEnabled(ListenTogether.state.value),
                repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL,
                currentIndex = exoPlayer.currentMediaItemIndex,
                itemCount = exoPlayer.mediaItemCount,
                loadInProgress = autoplayLoadJob?.isActive == true,
            ) && !(tailShrank && aheadNow < MAX_QUEUED_AUTOPLAY &&
                autoplayEnabled(ListenTogether.state.value) &&
                exoPlayer.repeatMode != Player.REPEAT_MODE_ALL &&
                autoplayLoadJob?.isActive != true)
        ) {
            return
        }
        autoplayLoadJob = null
        autoplaySeed = null
        loadAutoplayForCurrentTrack()
    }

    private fun boundedAutoplayEligible(exoPlayer: ExoPlayer): Boolean {
        val window = boundedContextWindow ?: return true
        val snapshot = boundedContextRegistry.snapshot() ?: return false
        if (snapshot.contextToken != boundedContextToken) return false
        boundedContextAnchor(exoPlayer)?.let { anchor ->
            if (window.currentCanonicalIndex != anchor) window.jumpTo(anchor)
        }
        return BoundedQueuePlanner.autoplayEligible(
            window = window,
            continuationState = snapshot.continuationState,
            repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL,
        )
    }

    /** @see autoplayEnabledFor — shared with the player, which draws the toggle. */
    private fun autoplayEnabled(party: ListenTogether.State): Boolean =
        autoplayEnabledFor(party, AppSettings.autoplay.value)

    /**
     * Takes back what AutoPlay queued and hasn't played yet — what switching
     * AutoPlay off means for a queue it has already been extending. Removed
     * from the bottom up so the indexes ahead of each removal still hold, and
     * handed back in queue order for the one caller that intends to put them
     * in again.
     */
    private fun dropAutoplayTracksFromQueue(): List<MediaItem> {
        val exoPlayer = player ?: return emptyList()
        val dropped = mutableListOf<MediaItem>()
        for (index in exoPlayer.mediaItemCount - 1 downTo exoPlayer.currentMediaItemIndex + 1) {
            val item = exoPlayer.getMediaItemAt(index)
            if (!item.fromAutoplay) continue
            dropped += item
            exoPlayer.removeMediaItem(index)
        }
        return dropped.reversed()
    }

    /** Clears the queue's AutoPlay tail for the duration of repeat-all, keeping it to put back. */
    private fun stashAutoplayTracks() {
        val exoPlayer = player ?: return
        // Only ever taken once per stretch of repeat-all: cycling
        // OFF -> ALL -> ONE -> OFF sets the mode three times, and the second
        // and third of those must not overwrite a full stash with the empty
        // queue tail the first one left behind.
        if (repeatAllStash.isNotEmpty()) return
        val dropped = dropAutoplayTracksFromQueue()
        if (dropped.isEmpty()) return
        repeatAllStash = dropped
        repeatAllStashSeed = exoPlayer.currentMediaItem?.mediaId
    }

    /**
     * Puts the stashed AutoPlay tracks back when repeat-all ends.
     *
     * Refused, rather than forced, in the cases where the stash no longer
     * describes the queue: AutoPlay switched off while the loop ran, or the
     * loop played on past the track the stash was taken behind. Both leave
     * [loadAutoplayForCurrentTrack] to fill the queue the ordinary way.
     */
    private fun restoreAutoplayTracks() {
        val exoPlayer = player ?: return
        val stashed = repeatAllStash
        val seed = repeatAllStashSeed
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        // The seed is stale now either way, so the queue can be topped up again
        // for this track — without this the guard in [loadAutoplayForCurrentTrack]
        // reads a track it has already loaded for and returns, which is how a
        // queue whose stash was refused ended up with nothing after it at all.
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        if (stashed.isEmpty() || !autoplayEnabled(ListenTogether.state.value)) return
        if (exoPlayer.currentMediaItem?.mediaId != seed) return
        // A track the listener queued by hand during the loop is not queued
        // twice for having been in the mix before it.
        val present = (0 until exoPlayer.mediaItemCount)
            .mapTo(mutableSetOf()) { exoPlayer.getMediaItemAt(it).mediaId }
        val restored = stashed.filter { it.mediaId !in present }
        if (restored.isEmpty()) return
        exoPlayer.addMediaItems(restored)
    }

    private fun toggleFavoriteFromNotification(videoId: String) {
        favoriteActionJob?.cancel()
        val previous = LikeState.overrides.value[videoId] ?: LikeStatus.INDIFFERENT
        val target = if (previous == LikeStatus.LIKE) {
            LikeStatus.INDIFFERENT
        } else {
            LikeStatus.LIKE
        }

        // Match the player UI: update both surfaces immediately, then reconcile
        // the optimistic state with YouTube in the background.
        LikeState.set(videoId, target)
        com.music.bitchord.connect.LanConnect.announceLike(videoId, target)
        refreshCustomLayouts()
        favoriteActionJob = scope.launch {
            YtMusicRepository.rate(videoId, target)
                .onFailure {
                    LikeState.set(videoId, previous)
                    com.music.bitchord.connect.LanConnect.announceLike(videoId, previous)
                    refreshCustomLayouts()
                    TrackLog.w("BitChord", "notification favorite failed: ${it.message}", about = videoId)
                }
        }
    }

    /**
     * Both players, built identically. Only [ownsSession] differs, and only at
     * construction — it moves at every handoff, see [setSessionOwner].
     *
     * They share the media source factory, so whichever one is arming reads from
     * the same on-disk cache the other is playing out of rather than
     * re-resolving a stream URL for audio that is already local.
     */
    private fun buildPlayer(
        spatial: SpatialAudioProcessor,
        equalizer: EqualizerProcessor,
        filter: TransitionFilterProcessor,
        loudness: LoudnessProcessor,
        karaoke: KaraokeProcessor,
        ownsSession: Boolean,
    ): ExoPlayer = ExoPlayer.Builder(this)
        .setRenderersFactory(silenceSkippingRenderers(spatial, equalizer, filter, loudness, karaoke))
        .setMediaSourceFactory(requireNotNull(mediaSourceFactory))
        .setLoadControl(farBufferingLoadControl())
        .setAudioAttributes(AUDIO_ATTRIBUTES, /* handleAudioFocus = */ ownsSession)
        .setHandleAudioBecomingNoisy(ownsSession)
        // Keeps the CPU awake while this player is playing. Normal output gets
        // that from Android's audio server, but direct USB and AAudio exclusive
        // feed the DAC from this process, and without it a screen-off phone
        // suspends mid-track and the stream underruns.
        .setWakeMode(C.WAKE_MODE_LOCAL)
        // Back restarts the track once you're this far into it; only a
        // press before that steps to the previous one.
        .setMaxSeekToPreviousPositionMs(BACK_RESTARTS_AFTER_MS)
        .build()

    /**
     * Moves the session onto the player the crossfade has just started the
     * incoming track on. This is the whole of the handoff: no seek, no
     * re-buffer, and no audio rendered twice.
     *
     * Order matters in one place — focus is released on the outgoing player
     * *before* the incoming one asks for it, so the app never holds two focus
     * requests at once and never briefly holds none.
     */
    private fun adoptPlayer(outgoing: ExoPlayer, incoming: ExoPlayer) {
        setSessionOwner(outgoing, owns = false)
        setSessionOwner(incoming, owns = true)

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)
        // The fields move before the listeners are attached, so anything the
        // first callback reads already describes the new arrangement.
        player = incoming
        spare = outgoing
        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter
        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)
        adoptFormatOf(incoming)

        switchSessionPlayer(incoming, requireNotNull(crossfade))

        // The queue moving on used to arrive here as an item transition on the
        // one player that owned the queue. It cannot any more — the incoming
        // track started as its own player's *first* item, which fires on a
        // player nothing was listening to yet — so the bookkeeping that hung off
        // that callback is driven explicitly instead. Without this the crossfade
        // would silently stop scrobbling, stop writing history, stop honouring
        // "sleep after this song" and stop reading ahead.
        onTrackBecameCurrent(
            incoming.currentMediaItem,
            previousEnded = true,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            alreadyAudible = true,
        )
        // A blended advance never reaches the listener-driven prune above: do
        // it here so consumed USER_QUEUE rows cannot be replayed by repeat-all.
        QueueCoordinator.consumePlayedUserQueue(incoming)

        // A crossfade starts the incoming item on the player that was idle, so
        // it never delivers onMediaItemTransition to playbackListener. Keep
        // AutoPlay's refill on the same track-change path as the ordinary
        // player transition: otherwise the initial suggestions are consumed
        // one by one and a long background session eventually runs dry.
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        loadAutoplayForCurrentTrack()
    }

    /**
     * Only one player may handle audio focus at a time.
     *
     * Two focus-handling players in one process fight each other: the standby
     * taking focus as it starts would have Media3 pause the player that lost it,
     * cutting the outgoing track dead instead of fading it. Focus follows the
     * session, and so does "becoming noisy" — unplugging headphones should pause
     * the song you are listening to, which is whichever one the session is on.
     */
    private fun setSessionOwner(target: ExoPlayer, owns: Boolean) {
        target.setAudioAttributes(AUDIO_ATTRIBUTES, /* handleAudioFocus = */ owns)
        target.setHandleAudioBecomingNoisy(owns)
    }

    /**
     * Publishes the standard music-session lifecycle used by system and
     * third-party audio controllers. Keep the session open while playback is
     * preparing as well as while it is audible, so an effect can attach before
     * the first decoded buffer reaches the output device.
     */
    private fun updateAudioEffectSession(activePlayer: ExoPlayer) {
        val sessionId = activePlayer.audioSessionId
        val shouldAdvertise = activePlayer.playWhenReady &&
            (activePlayer.playbackState == Player.STATE_BUFFERING ||
                activePlayer.playbackState == Player.STATE_READY) &&
            sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0

        if (!shouldAdvertise) {
            closeAudioEffectSession()
            return
        }
        if (advertisedAudioEffectSessionId == sessionId) return

        closeAudioEffectSession()
        advertisedAudioEffectSessionId = sessionId
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    private fun closeAudioEffectSession() {
        val sessionId = advertisedAudioEffectSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return

        advertisedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET
        sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            },
        )
    }

    /**
     * Where a tap on the session lands. Media3 uses this both as the media
     * notification's contentIntent and as the session activity handed to the
     * platform MediaSession.
     *
     * This is not cosmetic on One UI: Samsung's Now Bar / Live Notification
     * chip is a launcher for the session, so a session that advertises nowhere
     * to go is skipped and only the plain shade notification survives. Same
     * reason the notification itself was previously un-tappable.
     */
    private fun sessionActivity(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            // MainActivity is singleTask, so this resumes the existing task
            // rather than stacking a second copy of the UI.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun registerCurrentPlay() {
        player?.currentMediaItem?.mediaId?.let(PlaybackTracker::onPlaying)
    }

    /**
     * Everything that has to happen when a different song becomes the one
     * playing: history, scrobbles, ListenBrainz, the sleep timer, read-ahead
     * and the second look for a better copy.
     *
     * Called from two places, and it has to be, because there are now two ways
     * for the current song to change. ExoPlayer's own item transition covers
     * the ordinary ones — the queue advancing, a skip, a repeat. A crossfade
     * covers none of them: the incoming track starts life as the *first* item
     * of the other player, which fires a transition on a player nothing is
     * listening to yet, so [adoptPlayer] calls this by hand at the handoff.
     * Before that split existed this logic lived inside the callback, and
     * moving to two players would have silently stopped every crossfaded track
     * from being scrobbled, recorded, or read ahead for.
     *
     * @param previousEnded whether the song being replaced ran to its end, as
     *   opposed to being skipped past. Only an ended song is a listen.
     * @param alreadyAudible whether the track was already sounding when it
     *   became current, which is only true of a crossfade handoff.
     */
    private fun onTrackBecameCurrent(
        mediaItem: MediaItem?,
        previousEnded: Boolean,
        reason: Int,
        alreadyAudible: Boolean = false,
    ) {
        val exoPlayer = player ?: return
        // Another song: Karaoke goes off, and [syncKaraoke] below takes the cut out.
        if (AppSettings.karaokeEnabled.value && karaokeSongId != null && mediaItem?.mediaId != karaokeSongId) {
            AppSettings.karaokeEnabled.value = false
        }
        syncKaraoke()
        refreshNextArtwork(exoPlayer)
        syncBoundedContextCursor(exoPlayer, mediaItem)
        if (boundedContextWindow != null && !ListenTogether.state.value.inParty) {
            saveBoundedContextSnapshot(exoPlayer)
        }
        currentAudioInputFormat = null
        NerdStats.onTrackTransition(mediaItem?.mediaId)
        // A rendition discarded and fetched again comes back under the same
        // URI, so a size measured for the last track isn't kept past it.
        measuredBitrateCache.clear()
        AudioOutputStatus.onTrackTransition()
        // The entry this track is read from now counts as played — the only
        // kind the Cached songs folder lists. See [AudioCache.Origin].
        mediaItem?.let { AudioCache.notePlayed(it.toSong(), it.localConfiguration?.uri) }
        // Where the Santa cap's in-order playlist has got to, for its next tap.
        ChristmasProgress.onTrackBecameCurrent(this, mediaItem)
        scheduleForeignCachePurge()
        mediaItem?.mediaId?.let { id ->
            resolveLocalBitrate(id, mediaItem)
        }

        // A crossfade handoff never fires [formatListener] for the entering
        // track — [CrossfadeController] starts its decoder during ARMING,
        // while the listener is still on the outgoing player, and it isn't
        // reattached until this handoff, by which point the format has
        // already been reported once and won't be again. The claim from
        // source resolution stands in until the decoder itself confirms or
        // corrects it — see [formatListener]'s onAudioInputFormatChanged.
        activeTrackIsDolbyAtmos = NerdStats.declaredFormat(mediaItem?.mediaId)?.isDolbyAtmos == true
        applySpatialAudioEnabled()

        // A genuinely different track, so the gain is re-read for it. A
        // quality upgrade never reaches here — it returns early in
        // [Player.Listener.onMediaItemTransition] via [swappingMediaId] — which
        // is precisely what carries the applied gain across the swap.
        setupLoudness(mediaItem?.mediaId)
        scheduleLoudnessRetry(mediaItem?.mediaId)

        // Keep a real, bounded history in the player rather than merely hiding
        // old rows in Compose. MediaController mirrors the playlist across the
        // session boundary, persistence snapshots it, and crossfade duplicates
        // it onto the standby player, so letting completed entries accumulate
        // made every one of those paths progressively more expensive.
        val expiredHistory = queueHistoryTrimCount(exoPlayer.currentMediaItemIndex)
        if (expiredHistory > 0 && !isQueueUndoRestoring(exoPlayer)) {
            if (boundedContextWindow != null) {
                // In bounded mode the logical QueueWindow owns repeat/cycle
                // state. The player timeline only retains the recent history;
                // rotating expired rows would reintroduce them ahead of the
                // logical cursor and make a cycle look unconsumed.
                exoPlayer.removeMediaItems(0, expiredHistory)
            } else if (exoPlayer.repeatMode == Player.REPEAT_MODE_ALL) {
                // Repeat-all still means the whole queue. Rotate history that
                // has fallen out of the visible 25-song window to the end
                // instead of deleting it; it becomes upcoming again in the
                // same order and the loop can continue indefinitely.
                exoPlayer.rotateExpiredHistory(expiredHistory)
            } else {
                exoPlayer.removeMediaItems(0, expiredHistory)
            }
        }
        scheduleBoundedContextTopUp()
        // A *different* track is a clean slate for [recoverFrom], and so is the
        // same track becoming current for any reason other than that method's
        // own retry. The distinction is the whole of the reported loading loop.
        //
        // This was an unconditional clear, on the reasoning that the count exists
        // to stop one broken stream looping rather than to hold a grudge for the
        // session — and that reasoning is right about the listener pressing play
        // again, which is why it is kept below. What it missed is that "a track
        // became current" is not the same event as "something other than the
        // retry happened": ExoPlayer fires a transition for PLAYLIST_CHANGED and
        // for SEEK, and [recoverFrom]'s recovery *is* a seek — so the counter was
        // reset by the very retries it was counting. The report shows four resets
        // in 2m41s, each followed by a fresh "attempt 1", eight failures against
        // a budget of two, and roughly twenty-seven full resolve walks for one
        // unplayable track. [retryingMediaId] is the one case that must not
        // reset; everything else still does.
        val becameCurrent = mediaItem?.mediaId
        if (becameCurrent == null || becameCurrent != retryingMediaId) {
            recoveries.clear()
        }
        retryingMediaId = null

        // Where the wait starts, for the log in onIsPlayingChanged — unless
        // there was no wait. A crossfaded track has been audible for as long as
        // it has been current, so `onIsPlayingChanged` will never fire for it
        // and an armed timer would sit there until some unrelated buffering
        // blip tripped it, reporting a wait of seconds for a track that started
        // instantly. Measured one at 16871ms.
        trackSelectedAt = if (alreadyAudible) null else SystemClock.elapsedRealtime()
        if (alreadyAudible) {
            TrackLog.d(
                "BitChord",
                "TIMING first audio: 0ms, the crossfade covered it",
                about = mediaItem?.mediaId,
            )
            // The other way a track becomes audible. `onIsPlayingChanged` never
            // fires across a crossfade handoff — the incoming track has been
            // sounding since before it was current — so without this a blended
            // advance would leave every track looking like it never started.
            audibleMediaId = mediaItem?.mediaId
            consecutiveErrorSkips = 0
        }
        // And the same instant on the wall clock, which is the one
        // logcat stamps its lines with — see [TrackLog].
        mediaItem?.mediaId?.let(TrackLog::onTrackStarted)
        // A play beginning is what ends the last one's upgrade verdict. Here
        // rather than in [QualityUpgrade.forget] because that runs on the
        // failure and rollback paths, where a previous "no" is exactly what
        // should be kept.
        mediaItem?.mediaId?.let {
            QualityUpgrade.onPlaybackStarted(
                it,
                mediaItem.localConfiguration?.uri?.let(QualityUpgrade::cacheTag),
            )
        }
        TrackLog.d(
            "BitChord",
            "TIMING track selected: ${mediaItem?.mediaId} (reason=$reason)",
            about = mediaItem?.mediaId,
        )

        // currentPosition already belongs to the new item by now, so
        // the outgoing track is closed out on the last sampled value.
        PlaybackTracker.onTrackChanged(lastPositionSeconds)
        lastPositionSeconds = 0

        // Scrobbling: stop old song, start new song
        scrobbleManager?.onSongStop()
        // And the local record, which needs the transition even when the track
        // id doesn't change: repeat-one plays the same song again, and without
        // this the second play through is a continuation of the first and is
        // never counted.
        ListeningRecorder.onStopped()
        val newSong = mediaItem?.toSong()
        val durationMs = exoPlayer.duration.takeIf { it > 0 }
        if (exoPlayer.isPlaying) {
            scrobbleManager?.onSongStart(newSong, durationMs)
        }

        // ListenBrainz: submit finished for old song, playing_now for new song.
        // The finished listen only counts when the track actually ended —
        // an auto-advance, a repeat, or a crossfade at the very end. A
        // manual skip (SEEK) means the song wasn't listened to, so it must
        // not be scrobbled.
        val ended = previousEnded
        val prevSong = listenBrainzSong
        val prevStart = listenBrainzStartMs
        if (prevSong != null && ended && prevStart > 0L) {
            submitListenBrainzFinished(prevSong, prevStart, listenBrainzDurationMs)
            if (!resonanceAlreadyCounted(prevStart)) {
                submitResonanceFinished(prevSong, prevStart, listenBrainzDurationMs)
            }
        }
        listenBrainzSong = newSong
        listenBrainzStartMs = if (exoPlayer.isPlaying) System.currentTimeMillis() else 0L
        listenBrainzDurationMs = durationMs
        resonanceThresholdJob?.cancel()
        if (newSong != null && exoPlayer.isPlaying) {
            submitListenBrainzPlayingNow(newSong, 0L, durationMs)
            submitResonancePlayingNow(newSong, 0L, durationMs)
        }

        // The renderer is still configured for the track that just ended at
        // this point. Clear its measurements before Discord takes its snapshot
        // too, otherwise a new lossy track briefly inherits the previous
        // track's Lossless/Atmos line and that stale network push can win the
        // race against the decoder's correction.
        NerdStats.current.value = null

        // Discord: the whole of "live updating" for a card whose bar Discord
        // draws itself. Only a track change needs a new presence; the countdown
        // in between is Discord's own arithmetic.
        if (exoPlayer.isPlaying) pushDiscordPresence(exoPlayer)

        // "Sleep after this song": the queue moving on by itself is the
        // moment the track the user meant has finished. REPEAT counts
        // too, or the timer would never fire with repeat-one on.
        if (ended && SleepTimer.afterTrack.value) {
            pauseActiveForSleep()
            SleepTimer.cancel()
        }
        if (exoPlayer.isPlaying) registerCurrentPlay()
        savePlaybackState(exoPlayer)
        convertVideosAround(exoPlayer)
        prefetchAround(exoPlayer)
        // The second look belongs to the track it was started for; the
        // queue moving on ends it — unless it is already proving what it
        // found, see [cancelStaleUpgradeJob] — and starts the new
        // track's own, which nothing else here would. The
        // track arriving has usually been resolved already, by
        // ExoPlayer preparing the next item while this one played, so
        // it is pending by now; the ones that aren't are picked up by
        // the sampler in [reportProgress].
        cancelStaleUpgradeJob()
        lookForBetterCopy(exoPlayer)
        // Same funnel as every other per-track piece of background work, so a
        // crossfade handoff or a version swap starts a buffer exactly once.
        maybeStartSmartBuffer()
        // Covers crossfades too: a blended advance never reaches
        // onMediaItemTransition, and [adoptPlayer] calls this handler by hand.
        publishWidgetState()
        loadLyricsForCurrentTrack()
        if (exoPlayer.isPlaying) startLyricsTicker()
    }

    /** The background hunt for a better copy of whatever is playing. */
    private var upgradeJob: Job? = null

    /** Which track [upgradeJob] is hunting for — see [lookForBetterCopy]. */
    private var upgradeFor: String? = null

    /**
     * Ends [upgradeJob] because the queue has moved on — unless it has already
     * found a stream and is proving it.
     *
     * By the audition everything expensive is spent: the catalogue walk, the
     * stream lookup, and the replacement's first megabytes on disk. [swapIn]
     * knows what to do when the listener skips out from under it — see the
     * `now == null` branch there, which parks the proof with
     * [QualityUpgrade.shelve] so coming back costs nothing — and cancelling the
     * coroutine is what stopped it ever reaching that. Measured on a skip 66ms
     * into an audition: the FLAC was found, the fetch was cancelled mid-flight,
     * and the track played its 320kbps copy for the rest of the session with a
     * plain "High quality" badge over it, because [QualityUpgrade.lookAgain]
     * records a search as answered the moment it has a candidate and only
     * [QualityUpgrade.shelve] takes that back.
     *
     * A job still searching has nothing yet worth keeping, and is still cut
     * short — that is the whole of what this used to do unconditionally.
     */
    private fun cancelStaleUpgradeJob() {
        if (QualityUpgrade.isAuditioning(upgradeFor)) return
        upgradeJob?.cancel()
    }

    private class ManifestSourceRequired : java.io.IOException("Playback requires a manifest source")

    // ── Smart Track Buffering ───────────────────────────────────────────────

    /** The background copy of the playing track, if one is being filled. */
    private var smartBufferJob: Job? = null

    /** Which track [smartBufferJob] is copying. */
    private var smartBufferFor: String? = null

    /** Which playback URI [smartBufferJob] is copying; a rendition swap changes it under one track. */
    private var smartBufferUri: String? = null

    /**
     * Tracks whose buffer could not be built this session.
     *
     * A failure is not retried on every pause/resume — the next visit to the
     * track is a new decision, but the same play of the same track is not.
     */
    private val smartBufferFailed = mutableSetOf<String>()

    /**
     * Media ids whose resolved stream is a DASH or HLS manifest. Their audio
     * lives in individual segment files opened through separate
     * [DataSource.open] calls, not in the manifest URL itself. Segments for
     * these tracks are cached on first read by
     * [SmartTrackBuffer.downloadSegment] and served locally thereafter,
     * including after network loss.
     */
    private val manifestTracked = mutableSetOf<String>()

    /**
     * Starts copying the playing track, if Smart Track Buffering is on and the
     * track is not already local.
     *
     * Called from the two places a track can become current-and-playing:
     * [onTrackBecameCurrent], which covers transitions and the crossfade
     * handoff, and [onIsPlayingChanged], which covers a queue restored paused
     * and then started. The media id guard makes the second call a no-op.
     */
    private fun maybeStartSmartBuffer() {
        val currentId = player?.currentMediaItem?.mediaId
        val currentUri = player?.currentMediaItem?.localConfiguration?.uri?.toString()
        if (SmartTrackBuffer.bufferTargetChanged(smartBufferFor, smartBufferUri, currentId, currentUri)) {
            // The previous track or rendition is gone. Cancel its job and
            // retire its copy at once; a crossfade or a reader still on the
            // old file keeps its reader pin, so the file is deleted when that
            // reader closes rather than under it.
            val previous = smartBufferFor
            TrackLog.d(
                "BitChord",
                "smart buffer target changed ${smartBufferUri?.let(SmartBufferProtocol::describeUrl)}" +
                    " -> ${currentUri?.let(SmartBufferProtocol::describeUrl)}",
                about = previous,
            )
            smartBufferJob?.cancel()
            smartBufferJob = null
            SmartTrackBuffer.setHolding(false)
            SmartTrackBuffer.forget(previous)
            previous?.let { id ->
                SmartTrackBuffer.unmarkManifestTracked(id)
                manifestTracked.remove(id)
            }
            smartBufferFor = null
            smartBufferUri = null
            manifestTracked.clear()
            // A new track or rendition is a new decision; the last one's
            // failures say nothing about this one.
            smartBufferFailed.clear()
        }
        if (!AppSettings.smartTrackBuffering.value) return
        val p = player ?: return
        if (!p.playWhenReady) return
        val item = p.currentMediaItem ?: return
        val mediaId = item.mediaId.takeIf { it.isNotBlank() } ?: return
        val uri = item.localConfiguration?.uri ?: return
        val uriText = uri.toString()
        if (smartBufferFor == mediaId && smartBufferJob?.isActive == true) return
        if (smartBufferFor == mediaId && SmartTrackBuffer.hasCopy(mediaId)) return
        if (mediaId in smartBufferFailed) return
        // Local, downloaded and network-share tracks are already off the
        // internet or are faster than copying them would be.
        when (uri.scheme) {
            "file", "content", "smb" -> return
        }
        if (Downloads.verifiedSavedUri(mediaId) != null) return
        // A whole copy already in the playback cache is served from disk today;
        // there is nothing left for this to add.
        if (AudioCache.isFullyCached(uri)) return

        smartBufferFor = mediaId
        smartBufferUri = uriText
        TrackLog.d(
            "BitChord",
            "smart buffering $mediaId (${SmartBufferProtocol.describeUrl(uriText)})",
            about = mediaId,
        )
        smartBufferJob = scope.launch(TrackLog.about(mediaId)) {
            val stream = runCatching { withContext(Dispatchers.IO) { smartBufferStream(mediaId, uri) } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrNull()
            if (stream == null) {
                TrackLog.d("BitChord", "no stream to buffer for $mediaId", about = mediaId)
                smartBufferFailed += mediaId
                return@launch
            }
            TrackLog.d(
                "BitChord",
                "smart buffer stream for $mediaId: ${SmartBufferProtocol.describeUrl(stream.url)}",
                about = mediaId,
            )
            // A DASH/HLS manifest is an index, not audio: its bytes must never
            // be downloaded as an audio file. Instead the track is marked as
            // manifest-based so that individual media segments — opened through
            // separate DataSource.open calls — are cached on first read and
            // served locally thereafter, including after network loss.
            if (StreamContainer.manifestMimeOf(stream.url) != null) {
                TrackLog.d(
                    "BitChord",
                    "manifest stream for $mediaId: segments will be cached on first read",
                    about = mediaId,
                )
                SmartTrackBuffer.markManifestTracked(mediaId, smartBufferUri, stream)
                manifestTracked += mediaId
                return@launch
            }
            val file = SmartTrackBuffer.download(mediaId, uriText, stream)
            if (file == null) smartBufferFailed += mediaId
            // Nothing else to do on success: the data source hands the reads
            // over by itself once the copy is ready, so there is no item to
            // replace and no gap to hear.
        }
    }

    /**
     * The stream playback is actually reading, so the copy is the same audio
     * rather than a second resolution that could land on another rendition.
     */
    private suspend fun smartBufferStream(mediaId: String, uri: Uri): SmartTrackBuffer.Stream? {
        // The resolver seam recorded the exact stream the player is reading
        // for this playback URI, including forced/automatic upgrades and
        // source-backed rows. Copy that one rather than resolving a second
        // time and possibly landing on another rendition.
        //
        // At track start this job can run before the player has opened its
        // source at all, so wait briefly for the seam instead of racing it.
        // The wait is bounded and the job is cancelled when the track moves on.
        val playbackUri = uri.toString()
        val playerOwned = uri.authority == "watch" || uri.authority == "source"
        if (playerOwned) {
            SmartTrackBuffer.awaitResolvedStream(playbackUri)?.let { return it }
            TrackLog.d(
                "BitChord",
                "no resolved stream for ${SmartBufferProtocol.describeUrl(playbackUri)} after the wait; falling back",
                about = mediaId,
            )
        }
        SmartTrackBuffer.resolvedStreamOf(playbackUri)?.let { return it }
        // An upgrade or a revert carries its stream on the URI's marker, and
        // that is the one the player is reading.
        QualityUpgrade.forcedStream(uri)?.let {
            return SmartTrackBuffer.Stream(it.url, it.headers, it.format, it.durationSec)
        }
        // Once playback has settled on a stream, copy that one: a second
        // resolution for a source-backed track could land on another server
        // and produce a file that is a different cut of the same song.
        StreamChoice.of(mediaId)?.let {
            return SmartTrackBuffer.Stream(it.url, it.headers, it.format, it.durationSec)
        }
        val fallback = try {
            fallbackStream(mediaId, uri)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            TrackLog.w("BitChord", "fallback stream for $mediaId failed: ${e.message}", about = mediaId)
            null
        }
        // The player may have opened its real stream while the fallback above
        // resolved (that resolve can take seconds). The seam's answer is the
        // one being played, so it wins over anything resolved here.
        return SmartTrackBuffer.resolvedStreamOf(playbackUri) ?: fallback
    }

    private suspend fun fallbackStream(mediaId: String, uri: Uri): SmartTrackBuffer.Stream? =
        when (uri.authority) {
            "watch" -> {
                val videoId = uri.getQueryParameter("v") ?: return null
                val url = StreamResolver.resolve(videoId)
                SmartTrackBuffer.Stream(
                    url = url,
                    headers = StreamResolver.mediaHeadersFor(url),
                    format = SmartBufferProtocol.formatFromUrl(url),
                )
            }
            "source" -> SourceResolver.resolve(uri)?.let {
                SmartTrackBuffer.Stream(it.url, it.headers, it.format, it.durationSec)
            }
            else -> when (uri.scheme) {
                // WebDAV and other plain-URL rows; the player's own HTTP stack
                // already carries whatever auth they need.
                "http", "https" -> SmartTrackBuffer.Stream(
                    url = uri.toString(),
                    format = SmartBufferProtocol.formatFromUrl(uri.toString()),
                )
                else -> null
            }
        }

    /**
     * Tells the buffer whether playback is starving.
     *
     * While it is, the fetcher starts no new ranges: the copy is the optional
     * work and the song is not. Read at every transition too, so a stall that
     * ends without a state callback cannot leave it held forever.
     */
    private fun updateSmartBufferHold(exoPlayer: ExoPlayer) {
        val starving = exoPlayer.playWhenReady &&
            exoPlayer.playbackState == Player.STATE_BUFFERING &&
            exoPlayer.currentPosition > 0
        SmartTrackBuffer.setHolding(starving)
    }

    /**
     * Stops buffering without interrupting the track.
     *
     * A copy playback has already handed over to is left in place: deleting it
     * would cut the song off at the next read. It is removed when the queue
     * advances, like every other copy.
     */
    private fun stopSmartBuffer() {
        val current = smartBufferFor ?: player?.currentMediaItem?.mediaId
        smartBufferJob?.cancel()
        smartBufferJob = null
        smartBufferFor = null
        smartBufferUri = null
        SmartTrackBuffer.setHolding(false)
        current?.let { id ->
            SmartTrackBuffer.unmarkManifestTracked(id)
            manifestTracked.remove(id)
        }
        // Retire the copy. If playback already handed over to it, the active
        // handover source holds a reader pin and the file is deleted when that
        // source closes; otherwise it is gone now. Playback is not cut off.
        SmartTrackBuffer.forget(current)
    }

    /**
     * How many times each track has been picked up off the floor, so a stream
     * that fails the same way every time stops rather than loops. Reset when
     * the queue genuinely moves on, not when a track merely re-prepares.
     */
    private val recoveries = mutableMapOf<String, Int>()

    /**
     * The track [recoverFrom] is about to seek-and-prepare, so that the
     * transition its own retry may fire can be told from the queue moving on or
     * the listener asking again — see [onTrackBecameCurrent]. Cleared by the
     * transition it describes, the same way [swappingMediaId] is.
     */
    private var retryingMediaId: String? = null

    /**
     * Media3's retry budget, with one thing added: a load error that cannot
     * succeed on a second attempt does not get one.
     *
     * There was no policy here at all, which meant
     * [DefaultLoadErrorHandlingPolicy] — three tries at a 1s/2s/3s backoff,
     * against *any* IOException. Stacked on top of this service's own
     * [MAX_RECOVERIES] counter and read-ahead's independent resolves, that is
     * where the "infinite loading" came from: the app logged
     * "leaving it alone" after its third attempt, and then Media3 quietly
     * started a fourth on its own schedule — visible in the report as a full
     * resolve walk beginning with no track selection before it, forty seconds
     * after the app had given up. Nothing in the log named it, because nothing
     * in the app had asked for it.
     *
     * Permanently unplayable streams and requests to rebuild as a manifest
     * go straight to service recovery. The policy still retries transient I/O.
     */
    private class PermanentAwareLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (loadErrorInfo.exception is ManifestSourceRequired || isPermanent(loadErrorInfo.exception)) {
                return C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        private fun isPermanent(error: Throwable?): Boolean {
            var cause = error
            var depth = 0
            while (cause != null && depth++ < CAUSE_DEPTH) {
                if (cause is StreamResolver.PermanentlyUnplayableException) return true
                cause = cause.cause?.takeIf { it !== cause }
            }
            return false
        }

        private companion object {
            /** Media3 and the coroutine machinery both wrap; nothing nests deeper than this. */
            const val CAUSE_DEPTH = 8
        }
    }

    /** Counts every byte a player reads, cache or network, progressive or DASH. */
    private class CountingBandwidthMeter(private val delegate: BandwidthMeter) : BandwidthMeter by delegate {
        val bytes = AtomicLong()

        private val counter = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferInitializing(source, dataSpec, isNetwork)
            }

            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferStart(source, dataSpec, isNetwork)
            }

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int,
            ) {
                bytes.addAndGet(bytesTransferred.toLong())
                delegate.transferListener?.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferEnd(source, dataSpec, isNetwork)
            }
        }

        override fun getTransferListener(): TransferListener = counter
    }

    /**
     * Whether [error] was the connection's fault rather than the bytes': the
     * network failed or timed out, a URL had expired, or there was no
     * connection to begin with. Such a failure says nothing against what is
     * cached, so recovery keeps every complete entry — see [AudioCache.discard].
     */
    private fun isNetworkFault(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            AudioCache.isOffline()

    /**
     * Puts a track that died mid-read back on its feet.
     *
     * Two things get thrown away before trying again, because both have been
     * seen to be the actual fault and neither is visible from the exception:
     *
     *  - The cached bytes. An entry filled from two different files reads
     *    fine until playback reaches the seam and then throws forever, and no
     *    number of retries against the same entry will do anything else.
     *  - The choice of who serves the track. If the source that was picked is
     *    the one handing over something unreadable, resolving again from
     *    scratch is the only way to land anywhere else.
     *
     * The position is kept: this should look like a hiccup, not like the song
     * starting over.
     */
    private fun recoverFrom(error: PlaybackException, player: ExoPlayer) {
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        val uri = item.localConfiguration?.uri
        val position = player.currentPosition.coerceAtLeast(0L)
        if (error.cause is ManifestSourceRequired &&
            replayAsManifest(player, item, uri, position, beforeRead = true)
        ) return
        val attempts = recoveries.getOrDefault(mediaId, 0) + 1
        recoveries[mediaId] = attempts
        TrackLog.w(
            "BitChord",
            "playback failed for $mediaId at ${position}ms (${error.errorCodeName}), attempt $attempts",
            error,
            about = mediaId,
        )
        // A local file that is not there is the one failure retrying cannot
        // touch, and the only one where the fix is to stop asking for the file.
        //
        // Everything below this point recovers a *stream*: it discards cached
        // bytes, releases the choice of who serves the track, and prepares the
        // same item again. Against `file:///…/Drake - Janice STFU.m4a` that is
        // all wasted — the uri is baked into the item already in the timeline,
        // so `prepare()` reopens the identical dead path and fails identically.
        // Observed as eight `ERROR_CODE_IO_FILE_NOT_FOUND`s in three seconds
        // against a download whose file had been deleted from a file manager,
        // ending in a track that simply refused to play.
        //
        // Rebuilding the item without its local uri is what turns that into a
        // stream, and dropping the record is what stops the next play walking
        // into the same hole. Deliberately ahead of the verdict and the attempt
        // budget below: this is not an attempt spent, it is a different source.
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND &&
            restreamMissingLocalFile(player, item, uri, position)
        ) {
            return
        }
        // A manifest read as audio is not a broken stream, and everything below
        // this line would treat it as one. Ahead of the verdict and the attempt
        // budget for the same reason as the local-file case above: this is not
        // an attempt spent on the same stream, it is the same stream opened
        // correctly for the first time.
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
            replayAsManifest(player, item, uri, position)
        ) {
            return
        }
        // An addon/JioSaavn stream gets one chance. If it fails after selection,
        // retrying the ordinary item only lets the same deterministic lookup win
        // again. Rebuild it as an explicit YouTube request instead. This also
        // clears a DASH/HLS MIME left on an upgraded item, which otherwise makes
        // Media3 parse YouTube's WebM bytes as a manifest forever.
        if (fallbackFailedAlternativeToYouTube(item, uri, position, error)) return
        // Giving up on the *retry*, not on everything below it.
        //
        // A track that has exhausted its attempts is not finished with.
        // [recoveries] is cleared the moment any track becomes current, so the
        // listener who presses play again gets a fresh count — and used to get,
        // along with it, the exact URL that had just failed three times.
        // [StreamChoice] outlives this method by [StreamChoice.TTL_MS], and the
        // resolving factory reads it *before* it resolves anything, so the
        // replay failed instantly and in silence: no resolve logged, no lookup
        // attempted, and none of the refusals recorded below ever consulted,
        // because reaching them means getting as far as resolving. Fifteen
        // minutes of a track that cannot be played and does not even try, which
        // to the listener is a track that is permanently broken. Reported as
        // "sometimes songs don't play even if I've played it before", and the
        // 1.4 log of one shows it exactly — a selection, five seconds, a 404,
        // and not one resolver line in between.
        //
        // So everything from here to the discard runs either way, and only the
        // seek-and-prepare at the end is skipped.
        //
        // A verdict counts as exhausting the attempts immediately. The resolver
        // only throws [StreamResolver.PermanentlyUnplayableException] once it has
        // established that no client, no session and no extraction can serve the
        // track, so the two further attempts this would otherwise spend are two
        // more full walks for an answer already in hand — and in the report they
        // were exactly that, at roughly seventeen youtubei requests each.
        val verdict = permanentReason(error)
        val givingUp = verdict != null || attempts > MAX_RECOVERIES
        // A track that has never made a sound has *failed to start*, whatever
        // the error was, and the queue should move past it once the attempts are
        // spent — see [skipReason]. Read here rather than after the delay below,
        // because the seek-and-prepare of an unrelated recovery could move the
        // player on in between.
        val neverStarted = audibleMediaId != mediaId
        if (verdict != null) {
            TrackLog.w("BitChord", "$mediaId cannot be played: $verdict", about = mediaId)
        } else if (givingUp) {
            TrackLog.w("BitChord", "$mediaId has failed $attempts times; leaving it alone", about = mediaId)
        }
        // The upgraded rendition goes with the cache entry it lived in, so the
        // marker on the URI would otherwise point at nothing.
        QualityUpgrade.forget(mediaId)
        // A track that died on an upgraded URI died on the *upgrade*, and it
        // must not be offered that same swap again the moment it recovers.
        // Left unrecorded, the second look starts over on the retry, finds the
        // same FLAC at the same dead URL, cuts the audio for it again, and
        // fails again — twice more before [MAX_RECOVERIES] stops it. Observed
        // on a Tidal URL answering ERROR_CODE_IO_BAD_HTTP_STATUS.
        //
        // This is also the other half of what [StreamChoice.isSubstitute]
        // cannot see below: a track that started on YouTube and swapped to a
        // module mid-song (see [QualityUpgrade]) was remembered by
        // [StreamChoice] as an *un*substituted YouTube choice — the swap
        // never went through [StreamChoice.remember] at all — so a die on
        // this URI is invisible to the `isSubstitute` check even though it is
        // exactly the same failure: a module handed over a URL it cannot
        // actually serve. Left as it was, [resolveWithModulePriority] — the
        // only place that reads [StreamChoice.substitutesRefused] — kept
        // racing the same broken module on every single retry, because
        // nothing had ever told it to stop. Observed on a Tidal DASH manifest
        // that came back malformed 23 times in two minutes, once for every
        // tap of the play button.
        val diedOnModuleStream = uri?.let(QualityUpgrade::cacheTag)
            ?.let { it == "hifi" || it.startsWith("hifi-") } == true
        if (diedOnModuleStream) {
            QualityUpgrade.refuseUpgrades(mediaId)
        }
        // Whatever failed took its claimed format with it. The stream that
        // recovers is a different one and has not promised anything yet, so
        // leaving the old claim behind is how a badge earned by a FLAC ends up
        // sitting over the Opus that replaced it.
        NerdStats.clearDeclared(mediaId)
        // A track that died on a substituted stream died on the *substitution*,
        // and the retry must not be free to make the same one again. The lookup
        // behind it is deterministic and, by the second attempt, cached — so it
        // wins the race against YouTube by the same margin it won it the first
        // time and hands back the identical dead URL, until [MAX_RECOVERIES]
        // stops trying. That is a track that never plays at all while a working
        // YouTube URL sits in [StreamResolver]'s cache, resolved and unused.
        // The same reasoning as [QualityUpgrade.refuseUpgrades] above, for the
        // substitution that happens *before* the first note rather than after.
        // Read before the forget below, which is what clears the evidence.
        uri?.getQueryParameter("v")
            ?.takeIf { diedOnModuleStream || StreamChoice.isSubstitute(it) }
            ?.let { videoId ->
                StreamChoice.refuseSubstitutes(videoId)
                TrackLog.w(
                    "BitChord",
                    "$videoId broke on a substituted stream; YouTube serves it for now",
                    about = mediaId,
                )
                // And no swapping back to it mid-song either: the second look asks
                // the same catalogues the same question and would cut the audio that
                // just recovered to land on the same refusal.
                QualityUpgrade.refuseUpgrades(videoId)
            }
        uri?.getQueryParameter("v")?.let(StreamChoice::forget)
        // Read now, not after the delay: it describes the failure, and the
        // connection may be back by then.
        val networkFault = isNetworkFault(error)
        scope.launch(TrackLog.about(mediaId)) {
            // Long enough for the released source to let go of the cache keys
            // about to be removed, short enough to read as a stutter.
            delay(RECOVERY_DELAY_MS)
            uri?.let { withContext(Dispatchers.IO) { AudioCache.discard(it, keepComplete = networkFault) } }
            // The bytes go even when nothing is going to be prepared after
            // them. A half-filled entry whose owner has just been forgotten is
            // the seam this file's [StreamChoice] note is about: the next play
            // resolves freely, lands on a different source, and streams it into
            // the middle of the last one. Releasing the choice without dropping
            // the bytes would trade one stuck track for a corrupt one.
            if (givingUp) {
                // A track nobody can play must not leave the player parked in
                // IDLE on it. Nothing else in this service calls prepare() again,
                // so before this the queue simply stopped: the notification kept
                // showing the song, the play button kept doing nothing, and from
                // the outside that is indistinguishable from a hung app — which
                // is what the report describes and what "it was stuck on my
                // phone too" means. Moving on is the only honest answer.
                skipReason(verdict, error, neverStarted, attempts)?.let { reason ->
                    withContext(Dispatchers.Main) { skipPastUnplayable(mediaId, reason) }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val player = this@PlaybackService.player ?: return@withContext
                if (player.currentMediaItem?.mediaId != mediaId) return@withContext
                TrackLog.d("BitChord", "retrying $mediaId from ${position}ms")
                // Claimed before the seek, so the transition it may fire is
                // recognised as this retry rather than read as a fresh start and
                // handed a fresh attempt budget.
                retryingMediaId = mediaId
                player.seekTo(player.currentMediaItemIndex, position)
                player.prepare()
            }
        }
    }

    /**
     * Replaces a failed addon/JioSaavn/quality-upgrade rendition with YouTube
     * audio and never offers the failed source again during this playback.
     */
    private fun fallbackFailedAlternativeToYouTube(
        item: MediaItem,
        uri: Uri?,
        position: Long,
        error: PlaybackException,
    ): Boolean {
        val playbackUri = uri ?: return false
        // A track the listener picked from an addon is that addon's or nothing:
        // a YouTube Opus copy under it is a different, lesser recording they
        // did not ask for. Let the ordinary retry/skip path deal with it.
        if (playbackUri.authority == "source") return false
        val videoId = playbackUri.getQueryParameter("v")
        val substituted = videoId?.let(StreamChoice::isSubstitute) == true
        if (!PlaybackFallback.isAlternative(playbackUri.toString(), substituted)) return false
        return replaceWithYouTube(
            item = item,
            playbackUri = playbackUri,
            position = position,
            keepComplete = isNetworkFault(error),
            why = "failed on a higher-quality source",
        )
    }

    /**
     * Puts [item] back on YouTube's own audio at [position], and never offers
     * the source it was on again during this playback. Shared by a stream that
     * failed and one that opened fine and turned out to be the wrong length —
     * see [checkSubstituteLength].
     *
     * @param keepComplete see [AudioCache.discard]: true only when the fault
     *   was the network's, so the bytes on disk are not to blame.
     */
    private fun replaceWithYouTube(
        item: MediaItem,
        playbackUri: Uri,
        position: Long,
        keepComplete: Boolean,
        why: String,
    ): Boolean {
        val videoId = playbackUri.getQueryParameter("v")
        val fallback = item.toYouTubeFallbackMediaItem() ?: return false
        val mediaId = item.mediaId

        QualityUpgrade.forget(mediaId)
        QualityUpgrade.refuseUpgrades(mediaId)
        videoId?.let {
            StreamChoice.refuseSubstitutes(it)
            StreamChoice.forget(it)
        }
        NerdStats.clearDeclared(mediaId)
        recoveries.remove(mediaId)
        TrackLog.w(
            "BitChord",
            "$mediaId $why; falling back to YouTube audio",
            about = mediaId,
        )

        scope.launch(TrackLog.about(mediaId)) {
            delay(RECOVERY_DELAY_MS)
            withContext(Dispatchers.IO) { AudioCache.discard(playbackUri, keepComplete = keepComplete) }
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                swappingMediaId = mediaId
                live.replaceMediaItem(live.currentMediaItemIndex, fallback)
                live.seekTo(live.currentMediaItemIndex, position)
                live.prepare()
            }
        }
        return true
    }

    /**
     * Swaps a track whose downloaded file has gone missing back onto a stream,
     * in place and at the same position.
     *
     * The file was downloaded and then deleted from under the app — a file
     * manager, a cleaner, a wiped SD card — leaving [Downloads]' record pointing
     * at nothing. [Song.toMediaItem] checks that record before it builds an
     * item, but only at build time: an item already sitting in the timeline was
     * built when the file was still there can retain that stale URI while it
     * waits in the live queue. This is the other end of that, and the only one
     * that can see the file is gone rather than guess.
     *
     * The record goes first, then the item is rebuilt from its own metadata with
     * the local uri stripped, which sends [Song.toMediaItem] down its streaming
     * branch. Position is kept, so this reads as the hiccup [recoverFrom] is
     * written around rather than the song starting over.
     *
     * @return false when this is not that situation and the caller should carry
     *   on with its ordinary stream recovery — including the case where stripping
     *   the local uri changes nothing, which is a device-library track whose
     *   mediaId *is* the missing file and for which there is no stream to fall
     *   back to. Returning true there would be a swap that fixes nothing, on a
     *   loop.
     */
    private fun restreamMissingLocalFile(
        player: ExoPlayer,
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val scheme = uri?.scheme
        if (scheme != "file" && scheme != "content") return false
        val mediaId = item.mediaId

        Downloads.forgetMissing(mediaId)
        val restreamed = item.toSong().copy(localUri = null, localPath = null).toMediaItem()
        if (restreamed.localConfiguration?.uri == uri) {
            TrackLog.w(
                "BitChord",
                "$mediaId is a local file that is gone and has no stream behind it",
                about = mediaId,
            )
            return false
        }

        TrackLog.w(
            "BitChord",
            "$mediaId was downloaded but $uri is gone; streaming it instead",
            about = mediaId,
        )
        // Not claimed as [retryingMediaId], unlike the seek-and-prepare retry
        // below: that flag exists to stop a retry against the *same* stream
        // refilling its own attempt budget, and this is a different source
        // entirely. Letting the transition clear the count is the right answer
        // here — a stream that has never been tried deserves the full budget.
        recoveries.remove(mediaId)
        player.replaceMediaItem(player.currentMediaItemIndex, restreamed)
        player.seekTo(player.currentMediaItemIndex, position)
        player.prepare()
        return true
    }

    /**
     * Reopens a track whose stream turned out to be a manifest, with the type
     * declared this time.
     *
     * The net under everything else in this file that tries not to reach a
     * manifest through a progressive source — [StreamContainer] has the full
     * account of why one cannot be played that way and how it happens anyway.
     * The live path now declines to substitute one at all, but that is only the
     * `bitchord://watch?v=…` half: a track queued from a module's own search
     * results plays through `bitchord://source?…`, is resolved by that module
     * and by nothing else, and has no YouTube copy to start on. For those there
     * is no choice to make in advance, and this is the only place that can see
     * what actually came back.
     *
     * What makes it safe to act on is that the URL is not in doubt. The
     * resolving data source records what it served ([StreamContainer.served]),
     * so this is not an inference from an error code — the error only says
     * "nothing could read these bytes", and the record says the bytes were an
     * `.mpd`. Declaring the type is then most of the fix: same resolved URL,
     * same position, a `DashMediaSource` instead of a progressive one. The
     * virtual playback URI must also differ, because Media3 otherwise updates
     * the existing progressive source in place and never asks
     * [DefaultMediaSourceFactory] to build the DASH source.
     *
     * The cached bytes go first. They are the manifest, written under the
     * track's ordinary key by the read that failed, and leaving them there
     * invites the segments that follow to be appended to an index — the seam
     * this file's [StreamChoice] note is about, reached from a new direction.
     * [StreamChoice] itself is deliberately left alone: the whole point is to
     * come back to the *same* stream, and forgetting the pin would send the
     * reopen off to race for a different one.
     *
     * @return false when this is not that situation — no record, nothing
     *   manifest-shaped, or an item that already declares its type and so has
     *   failed for some other reason — and the caller should carry on with its
     *   ordinary stream recovery.
     */
    private fun replayAsManifest(
        player: ExoPlayer,
        item: MediaItem,
        uri: Uri?,
        position: Long,
        beforeRead: Boolean = false,
    ): Boolean {
        val mediaId = item.mediaId
        // Already declared, and still unreadable: this is a real failure and
        // re-preparing the identical item would only spend the budget on it.
        if (item.localConfiguration?.mimeType != null) return false
        val mime = StreamContainer.manifestServing(mediaId) ?: return false
        val playbackUri = uri ?: return false
        val reopenedUri = StreamContainer.markedForManifestReopen(playbackUri.toString(), mime)
        if (reopenedUri == playbackUri.toString()) return false

        if (beforeRead) {
            TrackLog.d("BitChord", "opening $mediaId as $mime before reading media", about = mediaId)
        } else {
            TrackLog.w(
                "BitChord",
                "$mediaId was served a manifest through a progressive source; reopening it as $mime",
                about = mediaId,
            )
        }
        // Not claimed as [retryingMediaId], on the same reasoning as
        // [restreamMissingLocalFile]: that flag stops a retry against the same
        // stream refilling its own budget, and this is the first attempt this
        // stream has had that could possibly work.
        recoveries.remove(mediaId)
        val declared = item.buildUpon()
            // MIME selects DashMediaSource/HlsMediaSource; the marker makes
            // Media3 actually rebuild rather than update ProgressiveMediaSource.
            .setUri(reopenedUri)
            .setMimeType(mime)
            .build()
        scope.launch(TrackLog.about(mediaId)) {
            withContext(Dispatchers.IO) { AudioCache.discard(playbackUri) }
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                // The queue can move while the discard runs, and replacing the
                // current item then would rewrite whatever the listener skipped
                // to instead.
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                live.replaceMediaItem(live.currentMediaItemIndex, declared)
                live.seekTo(live.currentMediaItemIndex, position)
                live.prepare()
            }
        }
        return true
    }

    /**
     * Why a track that has run out of attempts should be left behind, or null
     * to park on it as the queue used to.
     *
     * Two things get past here.
     *
     * A [verdict] always does, unconditionally and exactly as it did before this
     * function existed: the resolver has established the track cannot be served
     * by anyone, and a playlist with a run of age-gated or region-locked tracks
     * in it should walk straight through them.
     *
     * Everything else gets past only when the track never made a sound. The
     * error itself is not consulted — a 403, a dead socket, a codec that will
     * not initialise and a cache entry that will not open are all, from the
     * listener's side, the same event: they pressed play and nothing happened.
     * Waiting for a *classification* of that is what left the queue parked on
     * tracks whose only sin was an error nobody had taught the service to name.
     * What is consulted is [neverStarted], because the one failure that must not
     * move the queue is the one in the middle of a song someone is listening to:
     * the attempts are spent, the recovery has already put them back where they
     * were twice, and jumping to the next track at that point would take the
     * song away rather than rescue it.
     *
     * [MAX_CONSECUTIVE_SKIPS] is the floor under the rest. Nothing here can tell
     * a broken track from a broken network, and offline every track in the queue
     * fails identically — so without a limit a dropped connection would quietly
     * walk to the end of the queue, spending a full attempt budget per track,
     * and hand back a queue the listener no longer recognises. Stopping instead
     * leaves the error on the player, which is what puts a message on screen,
     * and leaves the queue where it was. The count only resets when something
     * actually plays, so a working track anywhere in a bad patch restores the
     * full allowance. Verdicts are exempt: they are a statement about one track
     * rather than a guess, and their skipping is behaviour that already works.
     */
    private fun skipReason(
        verdict: String?,
        error: PlaybackException,
        neverStarted: Boolean,
        attempts: Int,
    ): String? {
        if (verdict != null) return verdict
        if (!neverStarted) return null
        if (consecutiveErrorSkips >= MAX_CONSECUTIVE_SKIPS) {
            TrackLog.w(
                "BitChord",
                "$MAX_CONSECUTIVE_SKIPS tracks in a row failed to start; " +
                    "this is the queue or the connection, not the track — stopping here",
            )
            return null
        }
        consecutiveErrorSkips++
        return "failed to start after $attempts attempts (${error.errorCodeName})"
    }

    /**
     * Leave a track the resolver has ruled out and carry on down the queue.
     *
     * The item is left in place rather than removed: the listener queued it, and
     * the reason it cannot be played is usually temporary in a way this service
     * cannot see the end of — signing in clears an age gate, travelling clears a
     * region block, and a stream that 403s now resolves again in an hour.
     * Removing it would quietly rewrite a queue on the strength of a ten-minute
     * verdict.
     *
     * Whether a failure has earned this at all is [skipReason]'s decision, not
     * this method's; by here the answer is yes.
     *
     * With nothing after it there is nowhere to go, and stopping is then the
     * correct end state rather than a failure to recover: the error stays on the
     * player, which is what puts a message in front of the listener — see
     * `rememberPlayerState` in
     * [PlayerConnection][com.music.bitchord.playback.PlayerConnection].
     */
    private fun skipPastUnplayable(mediaId: String, reason: String) {
        val exoPlayer = player ?: return
        if (exoPlayer.currentMediaItem?.mediaId != mediaId) return
        if (!exoPlayer.hasNextMediaItem()) {
            TrackLog.w("BitChord", "$reason — and nothing after it in the queue", about = mediaId)
            return
        }
        TrackLog.w("BitChord", "$reason — skipping to the next track", about = mediaId)
        exoPlayer.seekToNextMediaItem()
        // No play() here: an error does not clear playWhenReady, so prepare()
        // resumes exactly as far as the listener had asked for. Calling play()
        // would un-pause a queue they had paused.
        exoPlayer.prepare()
    }

    /**
     * Why [error] means "never", or null if it only means "not just now".
     *
     * Unwrapped by hand because the classification is the resolver's and the
     * exception has been through Media3's loader by the time it arrives:
     * `ExoPlaybackException` wrapping `Loader.UnexpectedLoaderException` wrapping
     * what the resolver actually threw. A shallow `is` check sees only the
     * outermost of those three.
     */
    private fun permanentReason(error: Throwable?): String? {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < PERMANENT_CAUSE_DEPTH) {
            if (cause is StreamResolver.PermanentlyUnplayableException) {
                return cause.message ?: "This track cannot be played"
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return null
    }

    /**
     * The track whose item this service is about to replace under it, so that
     * [Player.Listener.onMediaItemTransition] can tell a quality swap from the
     * queue actually moving on. Cleared by the transition it describes.
     */
    private var swappingMediaId: String? = null

    /**
     * When the audio was last cut for a quality swap, so the analytics listener
     * can say how long it stayed cut. Null except across a swap.
     */
    private var swapCutAt: Long? = null

    /**
     * The track [ExoPlayer.getAudioFormat] is currently describing.
     *
     * `audioFormat` is a property of the *renderer*, not of the queue item, and
     * it keeps naming the outgoing track's codec until the renderer has read a
     * sample of the incoming one. Anything that asks "what is playing right
     * now" in the moments after a transition is therefore told about the track
     * before it, and [adoptCachedTrack] is asked exactly there — a queue
     * advance is one of the places [lookForBetterCopy] runs from.
     *
     * Observed: 'Harleys In Hawaii' came up fifteen milliseconds after the
     * queue moved onto it, twenty seconds after the previous track had been
     * upgraded to FLAC. The renderer still said `audio/flac`, so a WebM Opus
     * stream — verified by the `1A 45 DF A3` on its cache entry — was written
     * off as "already lossless from cache" and, because that verdict is
     * recorded once and for good, never offered an upgrade again for the rest
     * of the session.
     */
    private var audioFormatFor: String? = null

    /**
     * Starts the second look for the playing track, if it settled for less
     * than was asked for — see [QualityUpgrade].
     *
     * Runs at most once per track: [QualityUpgrade.lookAgain] drops the track
     * from its pending set whatever the answer, so the repeated calls this
     * gets cost nothing after the first. It needs to be called from several
     * places for that reason — a track becomes eligible at a different moment
     * depending on how it was reached. Called only from
     * `onIsPlayingChanged`, it fired for the first track of a session and for
     * nothing after it: the queue advancing while already playing is not a
     * change in `isPlaying`, so every track but the first kept a lookup that
     * had already found its FLAC and was never asked for it.
     *
     * Eligibility has two sources, because being resolved and being played are
     * not the same event. A track the resolver saw is already marked; a track
     * served from the disk cache was never resolved at all and is judged here
     * instead — see [adoptCachedTrack] and [QualityUpgrade.adoptUnresolved].
     */
    private fun lookForBetterCopy(player: ExoPlayer) {
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        val uri = item.localConfiguration?.uri
        val alreadyPending = QualityUpgrade.isPending(mediaId)
        val shelved = QualityUpgrade.shelvedFor(mediaId)
        if (shelved == null && !alreadyPending && !QualityUpgrade.couldStillUpgrade(mediaId, uri)) return
        if (upgradeJob?.isActive == true) {
            // Already hunting for this track. One left over from a track the
            // queue has moved past is a different matter: it can only come
            // back with an answer about a song nobody is listening to, and
            // until it does it holds the slot the current track needs.
            //
            // Unless it is proving a stream it already found, which
            // [cancelStaleUpgradeJob] leaves alone — the fields below are then
            // handed to this track while that one runs on unreferenced, which
            // is all it needs: it carries its own media id and ends itself by
            // shelving what it proved.
            if (upgradeFor == mediaId) return
            cancelStaleUpgradeJob()
        }
        upgradeFor = mediaId
        if (alreadyPending) {
            TrackLog.d("BitChord", "looking again for a better copy of $mediaId", about = mediaId)
        }
        upgradeJob = scope.launch(TrackLog.about(mediaId)) {
            // A previous visit to this track already did all the expensive
            // parts and lost the swap to a skip. Nothing about the answer has
            // gone stale — the stream is still parked and its bytes are still
            // on disk — so this goes straight to the swap and skips the ten
            // seconds of catalogue searching it would otherwise repeat.
            if (shelved != null) {
                TrackLog.d("BitChord", "re-offering the upgrade already proved for $mediaId")
                NerdStats.onLosslessRaceStart(mediaId)
                try {
                    swapIn(mediaId, shelved)
                } finally {
                    NerdStats.onLosslessRaceEnd(mediaId)
                }
                return@launch
            }
            // The runtime the decoder reports is the only measured evidence
            // about what is playing, and everything downstream weighs
            // candidates against it — so it is worth a short wait rather than
            // a null. It is genuinely not known yet at some of the moments
            // this is called from: a queue advance runs its transition before
            // the item it moved onto has finished preparing.
            val playingSeconds = withTimeoutOrNull(DURATION_SETTLE_MS) {
                while (true) {
                    val ms = withContext(Dispatchers.Main) {
                        this@PlaybackService.player
                            ?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                            ?.duration
                            ?: 0L
                    }
                    // Rounded, not truncated: catalogue runtimes are whole
                    // seconds, and truncating a 225.9s stream to 225 spent up to
                    // a second of the length tolerance before any candidate was
                    // weighed.
                    if (ms > 0) return@withTimeoutOrNull ((ms + 500) / 1000).toInt()
                    delay(UPGRADE_PROVE_STEP_MS)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
            // Re-asked rather than carried down from above, because the wait
            // is long enough for the answer to have changed: the resolver runs
            // on the loader thread and marks a track pending as it opens the
            // source, which for a track being fetched is precisely what has to
            // happen before the decoder can report the runtime waited for just
            // above. Reading the flag from before the wait meant a freshly
            // resolved track arrived here looking un-resolved, was handed to
            // the cached-track path, was refused by it for being pending, and
            // lost its upgrade until the next progress sample came round.
            if (!QualityUpgrade.isPending(mediaId) &&
                (uri == null || !adoptCachedTrack(mediaId, uri, playingSeconds))
            ) {
                return@launch
            }
            val better = withContext(Dispatchers.IO) {
                QualityUpgrade.lookAgain(mediaId, playingSeconds)
            } ?: return@launch
            try {
                swapIn(mediaId, better)
            } finally {
                // The badge comes down when the upgrade is done, not when the
                // search that found it was — including the deliberate wait in
                // [swapIn] before the audio is allowed to be cut. See
                // [QualityUpgrade.lookAgain]. In `finally` because a queue
                // that moves on cancels this job, and a cancelled swap has to
                // put the badge out as surely as a completed one.
                NerdStats.onLosslessRaceEnd(mediaId)
            }
        }
    }

    /**
     * Goes looking for a better copy of the playing track because the listener
     * asked for one — the player menu's "Upgrade quality".
     *
     * The way back from a revert, and the only thing that clears one: a track
     * pinned to YouTube's own upload is pinned against the automatic path
     * precisely so a search cannot quietly undo what the listener chose, so the
     * request to search again has to come from the same place the revert did.
     * See [OriginalVersion].
     *
     * Nothing is replaced here, and that is the whole of the design. The
     * obvious version of this rebuilt the reverted item as the ordinary,
     * substitutable entry it would have been queued as, and let the automatic
     * path take it from there. It worked, and it cost two breaks in the audio
     * where the feature only justifies one: the rebuild stopped the track and
     * started it again on the very same YouTube stream, seconds before the
     * upgrade landed and stopped it a second time. The first of those bought
     * nothing — nothing better had even been found yet.
     *
     * So the item is left exactly as it is and the search runs under it. The
     * two things standing in the way of that are handled where they live:
     * [QualityUpgrade.askByHand] exempts a reverted item's rendition marker
     * from the rule that would otherwise read it as "already upgraded", and
     * [QualityUpgrade.upgradedUri] drops `direct_youtube` from the URI it
     * builds, so the swap — when there is something worth swapping to — is
     * served the copy that was found rather than the one being replaced. The
     * listener hears one cut, for the change they asked for.
     */
    private fun upgradeQualityNow() {
        val player = player ?: return
        val mediaId = player.currentMediaItem?.mediaId ?: return
        // Do not charge the manual cooldown for a command that merely arrived
        // while this track's automatic or manual upgrade was already running.
        // The UI disables the row too, but the service is the authoritative
        // boundary for controllers which do not use that UI.
        if (mediaId in NerdStats.racingLossless.value ||
            (upgradeJob?.isActive == true && upgradeFor == mediaId)
        ) {
            TrackLog.d("BitChord", "manual upgrade ignored for $mediaId: upgrade already running", about = mediaId)
            return
        }
        val remaining = manualUpgradeThrottle.tryAcquire(SystemClock.elapsedRealtime())
        if (remaining > 0) {
            TrackLog.d(
                "BitChord",
                "manual upgrade ignored for $mediaId: ${remaining}ms cooldown remaining",
                about = mediaId,
            )
            return
        }
        OriginalVersion.unpin(mediaId)
        // A manual retry is a request for the addon's state *now*. In
        // particular, do not replay a successful empty search cached while one
        // of the addon's upstreams was unavailable or reuse an earlier stream
        // URL. Running calls are retained and joined; only completed track
        // answers are discarded. The manifest is intentionally unaffected.
        SourceRegistry.clearCompletedAddonTrackCalls()
        QualityUpgrade.askByHand(mediaId)
        TrackLog.d("BitChord", "upgrade asked for by hand for $mediaId", about = mediaId)
        lookForBetterCopy(player)
    }

    /**
     * Decides whether a track nothing resolved is worth a second look, now that
     * the decoder has settled enough to say what it is playing.
     *
     * Two questions that need the player rather than the queue entry:
     *
     *  - **What codec is actually coming out.** A cache entry can already hold
     *    the FLAC a previous session upgraded to, and hunting a lossless copy
     *    of a track that is already lossless buys a break in the audio for
     *    nothing. An unknown codec is not read as "lossy": it means the
     *    renderer has not been configured yet, so the track is left un-adopted
     *    and the progress sampler asks again a few seconds later. A codec the
     *    renderer is reporting for *some other track* gets the same treatment,
     *    and has to, because it is indistinguishable from an answer — see
     *    [audioFormatFor] for what it cost to read one on trust.
     *  - **Whether the listener owns the file.** A downloaded track resolves to
     *    its own copy on disk — see the resolving data source above, which
     *    answers it before the module race is ever reached, so a download has
     *    never been a candidate for substitution. Reproduced here because this
     *    path skips that resolver entirely; without it the second look would
     *    spend data replacing a file the user deliberately saved.
     *
     * @param durationSec the runtime the decoder reports, waited for by the
     *   caller — needed here to turn the size of the cache entry into a
     *   bitrate. See [cachedFloor].
     */
    private suspend fun adoptCachedTrack(mediaId: String, uri: Uri, durationSec: Int?): Boolean {
        val format = withContext(Dispatchers.Main) {
            player
                ?.takeIf { it.currentMediaItem?.mediaId == mediaId && audioFormatFor == mediaId }
                ?.audioFormat
        } ?: return false
        val mime = format.sampleMimeType ?: return false
        val videoId = uri.getQueryParameter("v") ?: return false
        val downloaded = com.music.bitchord.download.Downloads.savedUri(this, videoId) != null
        if (downloaded) return false
        val target = SourceResolver.targetIn(uri)
        val expectedSec = target.durationSec
        if (TrackMatcher.isSevereMismatch(expectedSec, durationSec)) {
            TrackLog.w(
                "BitChord",
                "cached rendition duration mismatch: playing ${durationSec}s vs catalogue ${expectedSec}s for $videoId; discarding cache rendition",
                about = mediaId,
            )
            withContext(Dispatchers.IO) { AudioCache.discardRendition(uri) }
        }
        return QualityUpgrade.adoptUnresolved(
            mediaId = mediaId,
            uri = uri,
            target = target,
            playingMime = mime,
            playing = withContext(Dispatchers.IO) { cachedFloor(uri, format, durationSec) },
        )
    }

    /**
     * How good the bytes already on disk are, in the only terms a track nothing
     * resolved can be measured in.
     *
     * Two measurements, in order of directness:
     *
     *  - **What the decoder says.** `Format.bitrate` is populated for the
     *    containers that carry the field, which for what BitChord plays means
     *    MP4/AAC — the 320kbps copy a module served last session reports itself
     *    exactly.
     *  - **What the cache entry weighs.** Opus in WebM, which is what YouTube
     *    serves and so what most base entries hold, states no bitrate at all;
     *    but the rendition's full length is recorded in the cache index, and
     *    bytes over seconds *is* a bitrate. Slightly high, because container
     *    overhead counts toward the byte total and not toward the audio — which
     *    errs toward leaving the track alone, the right direction for a figure
     *    that decides whether to cut into playing audio.
     *
     * Null only when neither is available: an entry whose content length was
     * never recorded, or a runtime the decoder never reported. That is the old
     * behaviour of this path, and it is now the exception rather than the rule.
     *
     * The codec is deliberately not filled in. [StreamFormat.isLossless] reads
     * it, and a name carried over from the decoder's mime type would have to be
     * translated to be recognised — where being wrong means claiming a cached
     * stream is already lossless and abandoning the upgrade. Only the bitrate
     * is wanted here; [QualityUpgrade.adoptUnresolved] settles the lossless
     * question separately, from the mime type itself.
     */
    private fun cachedFloor(uri: Uri, format: Format, durationSec: Int?): StreamFormat? {
        format.bitrate.takeIf { it != Format.NO_VALUE && it > 0 }?.let {
            return StreamFormat(kbps = it / 1000)
        }
        val seconds = durationSec?.takeIf { it > 0 } ?: return null
        val bytes = AudioCache.contentLengthOf(uri).takeIf { it > 0 } ?: return null
        return StreamFormat(kbps = (bytes * 8 / seconds / 1000).toInt())
    }

    /** Where the playing track stands, read off the player in one hop. */
    private class SwapPoint(
        val item: MediaItem,
        val uri: String,
        val position: Long,
        val duration: Long,
    )

    /**
     * Replaces the playing track's audio with [stream], keeping the position.
     *
     * The break this causes is the whole cost of the feature, so the guards
     * are worth more than the swap is:
     *
     *  - The track must still be the one the search was started for. A skip
     *    during the lookup makes the answer worthless, not merely late.
     *  - There has to be enough of it left to be worth interrupting. Cutting
     *    the last few seconds of a song to improve the last few seconds of a
     *    song is a straight loss.
     *  - **The replacement has to be ready before anything is taken away.**
     *    See [auditionUpgrade]; this is what the break costs, so it is what
     *    the cut is bought against.
     *
     * The mechanism is [MediaItem.buildUpon] with a marked URI rather than a
     * new item: Media3 only rebuilds a media source when the replacement's
     * playback URI differs, so an item rebuilt identically would be accepted
     * and quietly keep playing the old stream.
     */
    private suspend fun swapIn(mediaId: String, stream: SourceStream) {
        // A search or a shelved proof can outlive the ceiling it was made
        // under — see [onCeilingLowered]. Asked again here, where it decides
        // whether the audio is cut, rather than only where it was found.
        if (!SourceRegistry.permitsForPlayback(stream.sourceConfigId)) {
            TrackLog.d("BitChord", "upgrade dropped: the quality ceiling no longer allows its source", about = mediaId)
            return
        }
        val at = withContext(Dispatchers.Main) { swapPointFor(mediaId) } ?: return
        if (at.duration > 0 && at.duration - at.position < UPGRADE_MIN_REMAINING_MS) {
            TrackLog.d("BitChord", "upgrade abandoned: only ${at.duration - at.position}ms of the track left")
            return
        }

        val upgradedUri = QualityUpgrade.upgradedUri(at.uri)
        // Whether the rendition entry already holds *this* stream's bytes,
        // asked before [force] overwrites the record of what filled it. True
        // only for a shelved upgrade being re-offered, where throwing the entry
        // away would mean paying for the same megabytes twice — and where
        // keeping it is safe for the one reason the discard exists: the file
        // under that key came from this very URL.
        val alreadyFilled = QualityUpgrade.forcedStream(Uri.parse(upgradedUri))?.url == stream.url
        // Parked before the audition rather than at the swap: the silent player
        // reaches its bytes through the same resolving data source the real one
        // does, and that is where a marked URI is turned back into a stream.
        QualityUpgrade.force(mediaId, stream)
        val warmedThrough = auditionUpgrade(mediaId, at, upgradedUri, stream, alreadyFilled)
            // The audition takes seconds, long enough for the ceiling to drop
            // under it; treated as a failed one, so nothing is cut.
            ?.takeIf { SourceRegistry.permitsForPlayback(stream.sourceConfigId) }
        if (warmedThrough == null) {
            // Nothing was cut, so there is nothing to put back: the listener
            // keeps the stream they already had and never learns this
            // happened. Which is the point — this is the failure that used to
            // arrive as a break in the audio followed by the same lossy stream
            // returning a few seconds later. Dropping the parked stream stops
            // [QualityUpgrade.forcedStream] serving a URL that has just failed
            // to prove itself.
            QualityUpgrade.forget(mediaId)
            withContext(Dispatchers.IO) { AudioCache.discardRendition(Uri.parse(upgradedUri)) }
            return
        }

        // There used to be an unconditional five-second hold here, keyed off the
        // track's own position, so that an upgrade arriving with the first note
        // could not cut the song a millisecond in. Its own reasoning said it was
        // "almost always already past by now", and that turned out to be the
        // whole story: by the time this line is reached the search, the stream
        // lookup and the audition have all run, and the audition alone spends
        // seconds on the network. So the guard was not usually deciding to wait
        // — it was adding its five seconds to whatever the swap had already
        // cost, on exactly the tracks that had been quickest to find a better
        // copy. Removed rather than shortened: it is the crossfade grace below
        // that protects the case an upgrade can genuinely spoil, and it does so
        // by asking whether a transition actually happened rather than assuming
        // one might have.
        //
        // Never cut into a crossfade in flight. `replaceMediaItem` tears the
        // session player's source down and rebuilds it — CrossfadeController
        // is either syncing its tail player's position against that same
        // source (arming), riding a ~90ms handoff between the two (lapping),
        // or ramping volume off the incoming track's own position (fading),
        // and all three read a session-player discontinuity as either an
        // unrecognised seek (bail, with an audible ramp-out) or a progress
        // calculation reset to whatever position the new source opens at.
        // Either way the blend breaks rather than merely waits.
        //
        // Bounded so a stuck flag can never leave the upgrade waiting forever;
        // past the timeout this falls through to the same check made again,
        // authoritatively, below — so an unusually long-running crossfade
        // still gets one more look rather than being forced through.
        //
        // This loop is only the coarse wait. [crossfade] is read again inside
        // the `withContext` below with no suspension between that read and
        // `replaceMediaItem` — both run on the same single-threaded Main
        // dispatcher [scope] does — so that second check is the one this
        // logic actually depends on for correctness, not this one.
        var waitedForCrossfade = 0L
        while (withContext(Dispatchers.Main) { crossfade?.isTransitioning() } == true &&
            waitedForCrossfade < UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS
        ) {
            delay(UPGRADE_CROSSFADE_POLL_MS)
            waitedForCrossfade += UPGRADE_CROSSFADE_POLL_MS
        }

        // Nor the instant one ends. The loop above releases on the tick the
        // blend completes, and a swap made there lands its cut a few hundred
        // milliseconds after the incoming track finally stood alone: the
        // listener hears the mix land and the music stop, in that order, which
        // reads as the transition having broken rather than as a track quietly
        // getting better. This is the one delay on this path, and it is why the
        // blanket one above it could go: a hold measured from the track's own
        // start never covered this case anyway, since an Automix hands over at a
        // cue point that can be well past it.
        //
        // Keyed off when a transition last ended rather than off whether the
        // loop above actually waited, so the same grace covers an upgrade
        // shelved by the check below and re-offered moments later — the same
        // swap, the same few seconds after the same blend, arriving by a
        // different route. And nothing is held back on a track nowhere near a
        // transition: the reading is then already long past the grace.
        withContext(Dispatchers.Main) { crossfade?.msSinceTransition() }?.let { since ->
            if (since < UPGRADE_AFTER_CROSSFADE_MS) {
                val settle = UPGRADE_AFTER_CROSSFADE_MS - since
                TrackLog.d("BitChord", "upgrade for $mediaId holding ${settle}ms; a transition just ended")
                delay(settle)
            }
        }

        withContext(Dispatchers.Main) {
            val now = swapPointFor(mediaId)
            if (crossfade?.isTransitioning() == true) {
                // Caught right before the swap that would have broken it —
                // everything spent proving this stream is still worth keeping
                // for next time rather than throwing away, exactly like the
                // "queue moved on" case just below.
                QualityUpgrade.shelve(mediaId, stream)
                TrackLog.d("BitChord", "upgrade for $mediaId shelved: a crossfade was still running")
                return@withContext
            }
            if (now == null) {
                // The queue moved on between the upgrade being proved and the
                // swap being made — a skip, or a track that ran out. Everything
                // this cost is still in hand, so it goes on the shelf rather
                // than in the bin; see [QualityUpgrade.shelve]. Logged because
                // this used to be the one exit here that left no trace at all,
                // and from the logs "found a FLAC, cached it, swapped nothing"
                // was indistinguishable from never having looked.
                QualityUpgrade.shelve(mediaId, stream)
                TrackLog.d("BitChord", "upgrade for $mediaId proved but the queue moved on; shelved")
                return@withContext
            }
            val player = player ?: return@withContext
            if (now.duration > 0 && now.duration - now.position < UPGRADE_MIN_REMAINING_MS) {
                TrackLog.d("BitChord", "upgrade abandoned: only ${now.duration - now.position}ms of the track left")
                QualityUpgrade.forget(mediaId)
                return@withContext
            }
            // The parked stream can be taken away underneath a swap in flight:
            // a playback failure on the *old* stream runs [recoverFrom], which
            // forgets the pending upgrade along with everything else it clears.
            // Swapping onto a marked URI with nothing parked behind it would
            // send the resolver off to find a stream of its own and write it
            // into the rendition entry the audition just filled — two files,
            // one key, which is the corruption the audition exists to avoid.
            if (QualityUpgrade.forcedStream(Uri.parse(upgradedUri)) == null) {
                TrackLog.d("BitChord", "upgrade abandoned: its stream was dropped while it was being proved")
                return@withContext
            }
            // Not fatal, just slower than intended, and worth being able to see
            // in a log: the audition buffers ahead of a moving target and can
            // only lose that race on a connection that is barely keeping up.
            if (now.position > warmedThrough) {
                TrackLog.d(
                    "BitChord",
                    "upgrade landing at ${now.position}ms, past the ${warmedThrough}ms warmed for it",
                )
            }

            // Read before the swap overwrites it — see [watchUpgrade]'s
            // NerdStats cleanup for why the pre-upgrade claim has to be
            // captured here rather than looked up again on revert.
            val previousFormat = NerdStats.declaredFormat(mediaId)
            swappingMediaId = mediaId
            swapCutAt = SystemClock.elapsedRealtime()
            val upgradedMetadata = now.item.mediaMetadata.buildUpon()
                .setExtras(Bundle(now.item.mediaMetadata.extras ?: Bundle()).apply {
                    putBoolean(EXTRA_QUALITY_UPGRADED, true)
                })
                .build()
            player.replaceMediaItem(
                player.currentMediaItemIndex,
                now.item.buildUpon()
                    .setUri(upgradedUri)
                    .setMediaMetadata(upgradedMetadata)
                    .withResolvedStreamType(stream.url)
                    .build(),
            )
            val upgradedSourceName = stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                ?: "Upgrade"
            NerdStats.onSourceStream(mediaId, stream.format, upgradedSourceName)
            NerdStats.recordSource(mediaId, upgradedSourceName)
            player.seekTo(player.currentMediaItemIndex, now.position)
            player.prepare()
            QualityUpgrade.unshelve(mediaId)
            TrackLog.d("BitChord", "upgraded to ${stream.format.summary} at ${now.position}ms ($upgradedSourceName)")
            watchUpgrade(mediaId, now.uri, now.position, now.duration, previousFormat)
            if (QualityUpgrade.continueAfterLossySwap(mediaId)) {
                // The immediate JioSaavn improvement stays audible while a
                // slower lossless source is checked against its higher-quality
                // floor. Wait for this pass to release `upgradeJob`; otherwise
                // the second pass would see the first one as still active and
                // return without starting its lookup.
                val firstPass = upgradeJob
                scope.launch {
                    firstPass?.join()
                    lookForBetterCopy(player)
                }
            }
            // The opening again, this time sized for Automix rather than for
            // a container header.
            //
            // An upgraded rendition is only ever fetched from the swap point
            // onward, so its first seconds are the one region nothing downloads
            // on its own — [UPGRADE_HEADER_BYTES] covers the header and stops
            // well short of enough *audio* to measure. A megabyte of lossless is
            // four seconds, against the twelve the analyzer needs, so a track
            // that upgrades early could never be analysed from any rendition:
            // the lossless copy had no audio at its head and the copy it
            // replaced was discarded.
            //
            // After the swap and off the main thread, because nothing waits on
            // it — the upgrade is already audible and this only decides whether
            // the *next* transition can be a real mix.
            //
            // Which in a party it cannot be: the transition there is the plain
            // one everybody moves through together, and nothing is analysed for
            // it — see [CrossfadeController] and
            // [com.music.bitchord.playback.smart.TrackAnalyzer]. This is the one
            // fetch Automix makes that neither of those two gates, and a
            // megabyte pulled for an analysis that will not run is a megabyte
            // taken off the connection the party is syncing over.
            if (!ListenTogether.state.value.inParty) {
                launch(Dispatchers.IO) {
                    AudioCache.warmRange(Uri.parse(upgradedUri), 0, ANALYSIS_HEAD_BYTES)
                }
            }
        }
    }

    /** Main thread. Null unless [mediaId] is still current and has another upgrade slot. */
    private fun swapPointFor(mediaId: String): SwapPoint? {
        val player = player ?: return null
        val item = player.currentMediaItem ?: return null
        if (item.mediaId != mediaId) return null
        val uri = item.localConfiguration?.uri?.toString() ?: return null
        // One mid-track lossy improvement (typically Opus → JioSaavn) must not
        // prevent the requested lossless copy from replacing it. Two marked
        // URIs get distinct cache entries through [QualityUpgrade.upgradedUri].
        if (uri.contains("${QualityUpgrade.MARKER}=hifi-")) return null
        // A track the listener is holding on YouTube's own upload is not a
        // candidate for anything, whatever was already in flight for it. The
        // revert can land in the middle of a hunt — that is when the "Upgrading
        // quality" badge makes it most tempting to press — and the search
        // behind it neither knows nor can be told.
        //
        // The pin is the test rather than the item's `direct_youtube`, because
        // those two come apart in exactly the case this must not block: an
        // upgrade asked for by hand leaves the reverted item in place and
        // unpins the track, and swapping against that item is the whole point.
        // See [OriginalVersion] and [QualityUpgrade.askByHand].
        if (OriginalVersion.isPinned(mediaId)) {
            TrackLog.d("BitChord", "no swap for $mediaId: it is held on the original", about = mediaId)
            return null
        }
        return SwapPoint(item, uri, player.currentPosition, player.duration)
    }

    /**
     * Proves the upgraded stream on a second, silent player before a note of
     * the one playing is touched.
     *
     * This is the difference between a swap that is heard and one that is not.
     * `replaceMediaItem` + `prepare` tears the old source down first and builds
     * the new one from nothing: a connection to the CDN, a container header, a
     * range request for wherever the seek lands, a decoder configured, and only
     * then audio. Measured on this device that ran to about a second of silence
     * every time, and the whole of it was spent doing work that had no reason to
     * wait for the music to stop.
     *
     * So it doesn't. A throwaway player opens the same upgraded URI, seeked to
     * where the listener is, and fills the *same on-disk cache entry* the real
     * player will read from — [QualityUpgrade.MARKER] keys that entry apart from
     * the rendition being replaced, which is what makes this safe. When the swap
     * finally happens the bytes are already local, the container is already
     * known to parse, and what is left is a decoder init. The old stream plays
     * through all of it.
     *
     * The second thing it buys is that a failed upgrade stops costing anything.
     * Every way this can go wrong — a dead URL, a 403, a truncated body, a
     * catalogue that matched the wrong cut of the song, a source that promised
     * FLAC and serves Opus — now happens to a player nobody is listening to, and
     * the answer is simply that no swap occurs. Before, all of them were
     * discovered *after* the audio had been cut, and cost a break, several
     * seconds of silence in `STATE_BUFFERING`, and a second break putting the
     * old stream back. See [watchUpgrade], which is now the backstop for this
     * rather than the first line of defence.
     *
     * Silent by construction rather than by volume: with `playWhenReady` false
     * the renderers are enabled and decode — which is all the proof needed —
     * but nothing is started and no second `AudioTrack` is ever opened. It takes
     * no audio focus and backs no session, so nothing else in the app can see it.
     *
     * @return how far into the track the upgrade is buffered and ready, or null
     *   if it never got there.
     */
    private suspend fun auditionUpgrade(
        mediaId: String,
        at: SwapPoint,
        upgradedUri: String,
        stream: SourceStream,
        renditionAlreadyFilled: Boolean,
    ): Long? {
        val startedAt = SystemClock.elapsedRealtime()
        // Bytes actually read, since bufferedPosition can run far ahead of them on DASH.
        val meter = CountingBandwidthMeter(DefaultBandwidthMeter.getSingletonInstance(this))
        val manifestMime = StreamContainer.manifestMimeOf(stream.url)
        var audition: ExoPlayer? = null
        var rejected = false
        var waitingFor = "first_poll"
        QualityUpgrade.beginAudition(mediaId)
        val warmedThrough = try {
            withContext(Dispatchers.IO) {
                // A clean entry first, because `#hifi` names a *slot* and not a
                // file. Every audition is a fresh candidate — a different catalogue,
                // a different master, a different length — and anything left under
                // that key by an earlier attempt at the same track belongs to a
                // different one of those. Media3 will happily read the two as one
                // stream, which is how a whole contiguous 32MB entry ended up
                // decoding to this:
                //
                // ```
                //   Target buffer size reached with less than 500ms of buffered media
                //   IllegalStateException: Playback stuck buffering and not loading
                // ```
                //
                // — a spliced file that cost the swap, the recovery, and seven
                // seconds of silence. The cost of being wrong the other way is one
                // re-download of a track being upgraded twice in a session, which
                // is why a re-offered upgrade is exempt: there the bytes under the
                // key are known to have come from the URL about to be used again.
                if (!renditionAlreadyFilled) AudioCache.discardRendition(Uri.parse(upgradedUri))
                // Only progressive extractors need a cached byte-zero header.
                // Let the manifest source fetch its own index and segments.
                if (manifestMime == null) {
                    AudioCache.warmRange(Uri.parse(upgradedUri), 0, UPGRADE_HEADER_BYTES)
                }
            }
            val candidate = withContext(Dispatchers.Main) {
                buildAuditionPlayer(meter).also { audition = it }.apply {
                    setMediaItem(
                        at.item.buildUpon()
                            .setUri(upgradedUri)
                            .setMimeType(manifestMime)
                            .build(),
                    )
                    seekTo(at.position)
                    prepare()
                }
            }
            val result = withTimeoutOrNull(UPGRADE_AUDITION_MS) {
                while (true) {
                    val verdict = withContext(Dispatchers.Main) {
                        auditionVerdict(candidate, at.duration, stream, meter.bytes.get())
                    }
                    when (verdict) {
                        is Audition.Ready -> return@withTimeoutOrNull verdict.bufferedTo
                        is Audition.Rejected -> {
                            rejected = true
                            TrackLog.w("BitChord", "upgrade dropped before it was heard: ${verdict.why}")
                            return@withTimeoutOrNull null
                        }
                        is Audition.Waiting -> {
                            waitingFor = verdict.reason
                            delay(UPGRADE_PROVE_STEP_MS)
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE") null
            }
            if (result == null && !rejected) withContext(Dispatchers.Main) {
                TrackLog.w(
                    "BitChord",
                    "upgrade timeout for $mediaId: source=${manifestMime ?: "progressive"} " +
                        "waitingFor=$waitingFor state=${candidate.playbackState} loading=${candidate.isLoading} " +
                        "durationMs=${candidate.duration} bufferedToMs=${candidate.bufferedPosition} " +
                        "wantedThroughMs=${(player?.currentPosition ?: 0L) + UPGRADE_PREBUFFER_MS} " +
                        "sampleMime=${candidate.audioFormat?.sampleMimeType} " +
                        "bytes=${meter.bytes.get()} minBytes=$MIN_PROVEN_LOAD_BYTES " +
                        "error=${candidate.playerError?.errorCodeName ?: "none"}",
                    about = mediaId,
                )
            }
            result
        } catch (cancelled: CancellationException) {
            TrackLog.d("BitChord", "upgrade cancelled for $mediaId", about = mediaId)
            throw cancelled
        } finally {
            try {
                withContext(NonCancellable + Dispatchers.Main) { audition?.release() }
            } finally {
                QualityUpgrade.endAudition(mediaId)
            }
        }
        val took = SystemClock.elapsedRealtime() - startedAt
        if (warmedThrough == null) {
            TrackLog.d("BitChord", "upgrade for $mediaId never proved itself in ${took}ms")
            return null
        }
        TrackLog.d(
            "BitChord",
            "upgrade to ${stream.format.summary} proved in ${took}ms, buffered through ${warmedThrough}ms",
        )
        // Media3 locks a cache entry to one writer, and the audition lets go of
        // its hold as the sources are released rather than as `release()`
        // returns. Swapping onto a key still held would have the real player
        // stream bytes it has already paid to cache, or block behind the lock —
        // the stall [AudioCache]'s key factory documents. Free to wait for: the
        // old stream is still playing.
        delay(AUDITION_RELEASE_MS)
        TrackLog.d("BitChord", AudioCache.cachedSummary(Uri.parse(upgradedUri)))
        return warmedThrough
    }

    /**
     * Tells Media3 the type of a stream found behind one of our virtual
     * `bitchord://` playback URIs.
     *
     * The resolver replaces that URI with the real URL only after
     * [DefaultMediaSourceFactory] has selected a source implementation. A
     * Tidal upgrade is a manifest, but its virtual URI has no manifest suffix,
     * so the factory otherwise locks it into a progressive source and fails to
     * parse the manifest as audio bytes.
     *
     * Which manifest kind arrives is the backend's choice and it has already
     * changed once — see [StreamContainer], which holds that reasoning and the
     * test itself now that three paths need it rather than this one.
     */
    private fun MediaItem.Builder.withResolvedStreamType(streamUrl: String): MediaItem.Builder =
        StreamContainer.manifestMimeOf(streamUrl)?.let(::setMimeType) ?: this

    /** How an audition in progress is coming along — see [auditionUpgrade]. */
    private sealed interface Audition {
        class Waiting(val reason: String) : Audition

        /** Good, and buffered through this position in the track. */
        class Ready(val bufferedTo: Long) : Audition

        class Rejected(val why: String) : Audition
    }

    /** User-selected duration tolerance, exposed in seconds and applied here in milliseconds. */
    private val upgradeLengthSlackMs: Long
        get() = AppSettings.upgradeLengthSlackSeconds.value * 1_000L

    /**
     * Main thread. Everything that has to be true before the audio is cut,
     * asked of the audition player rather than of the catalogue that made the
     * claims.
     */
    private fun auditionVerdict(
        audition: ExoPlayer,
        previousDuration: Long,
        stream: SourceStream,
        bytesLoaded: Long,
    ): Audition {
        audition.playerError?.let {
            return Audition.Rejected("${it.errorCodeName} opening ${stream.format.summary}")
        }
        // The failure a mid-track swap cannot survive, and the one that never
        // raises an error: a replacement that came up short does not fail, it
        // reaches the end of what it has and reports the track as over. Caught
        // here it costs nothing at all; caught after the swap it costs the
        // listener their song. See [watchUpgrade].
        if (audition.playbackState == Player.STATE_ENDED) {
            return Audition.Rejected("replacement ended immediately")
        }
        if (audition.playbackState != Player.STATE_READY) return Audition.Waiting("player_ready")
        val length = audition.duration
        if (length <= 0) return Audition.Waiting("known_duration")
        if (previousDuration > 0 && abs(length - previousDuration) > upgradeLengthSlackMs) {
            return Audition.Rejected("replacement is ${length}ms against ${previousDuration}ms")
        }
        // What the decoder was actually configured with, against what the
        // source said it was sending. The one failure mode a claim cannot
        // catch, because the claim is the thing that is wrong: a catalogue
        // advertising FLAC and serving a transcode buys a break in the audio
        // for no gain whatsoever.
        val mime = audition.audioFormat?.sampleMimeType
        if (mime != null && stream.format.isLossless == true && !NerdStats.isLosslessMime(mime)) {
            return Audition.Rejected("promised ${stream.format.summary}, decoder was handed $mime")
        }
        val buffered = audition.bufferedPosition
        // Aimed at where the listener will be, not where they were when this
        // started: the audition buffers ahead of a track that is still playing,
        // so the window it has to cover keeps moving. On any connection worth
        // upgrading over, buffering outruns playback and this converges in a
        // couple of seconds; on one where it doesn't, the swap would have
        // stalled anyway and the timeout is the right answer.
        val wantedThrough = (player?.currentPosition ?: 0L) + UPGRADE_PREBUFFER_MS
        // The only reason to settle for less: there is no more track to buffer.
        //
        // `isLoading` was tried here as a second escape — "the loader has
        // stopped of its own accord, so this is as good as it gets" — and it
        // was wrong every single time. [ChunkedDataSource] closes and reopens
        // the upstream every two megabytes, and `isLoading` goes false in the
        // gap between one range finishing and the next being asked for. A poll
        // landing in that gap read it as a full buffer, so every upgrade was
        // declared ready with roughly one chunk in hand and the swap then
        // landed seconds past the end of it, back on the network:
        //
        // ```
        //   upgrade to FLAC proved in 8701ms, buffered through 32496ms
        //   upgrade landing at 39889ms, past the 32496ms warmed for it
        // ```
        if (buffered >= wantedThrough || audition.bufferedPercentage >= 100) {
            // Measured: "buffered through 23466ms" with 2.7kB actually cached, and the swap then looped.
            if (bytesLoaded < MIN_PROVEN_LOAD_BYTES) return Audition.Waiting("transferred_bytes")
            return Audition.Ready(buffered)
        }
        return Audition.Waiting("buffer_coverage")
    }

    /**
     * The throwaway player an upgrade is proved on.
     *
     * Shares the media source factory, and therefore the disk cache, with the
     * real one — which is the entire point: what this fetches is what the real
     * player reads a moment later. Deliberately plainer than the two players
     * [buildPlayer] builds, because nothing here is ever heard: stock
     * renderers plus the FFmpeg fallback, no spatial processor, no audio
     * session, no focus, no session. The fallback is not optional: without it
     * a rendition only FFmpeg is given (ALAC) can never leave
     * `STATE_BUFFERING`, and every upgrade to one times out unproven.
     *
     * The one thing it does not share is the load control. [farBufferingLoadControl]
     * stops at [FAR_BUFFER_BYTES], which is sized for a player that only has to
     * stay ahead of itself; this one has to buffer past a *moving* target —
     * [UPGRADE_PREBUFFER_MS] beyond wherever the listener has got to by the time
     * it finishes — and eight megabytes is under fifteen seconds of hi-res FLAC,
     * which the drift alone can eat. Held for seconds and then released with the
     * player.
     */
    private fun buildAuditionPlayer(meter: BandwidthMeter): ExoPlayer = ExoPlayer.Builder(this)
        .setRenderersFactory(FfmpegFallbackRenderersFactory(this))
        .setMediaSourceFactory(requireNotNull(mediaSourceFactory))
        .setBandwidthMeter(meter)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ AUDITION_BUFFER_MS,
                    /* maxBufferMs = */ AUDITION_BUFFER_MS,
                    /* bufferForPlaybackMs = */ START_PLAYBACK_MS,
                    /* bufferForPlaybackAfterRebufferMs = */ START_PLAYBACK_MS,
                )
                .setTargetBufferBytes(AUDITION_BUFFER_BYTES)
                .build(),
        )
        .build()
        .apply {
            playWhenReady = false
            volume = 0f
        }

    /**
     * Puts the old stream back if the upgraded one turns out to be broken.
     *
     * Learned the hard way: a swapped-in source that comes up short — a
     * truncated body, a CDN that answers a range request with something other
     * than the file — does not raise an error. It reports no duration, plays
     * for a few seconds and hits end-of-stream, and ExoPlayer does the correct
     * thing with a track that has ended, which is to advance to the next one.
     * The listener's song simply vanishes eight seconds in. That is a far worse
     * outcome than the lossy stream this was trying to improve on, so the new
     * source has to prove itself against the length the old one already knew
     * before it is allowed to keep the track.
     */
    private fun watchUpgrade(
        mediaId: String,
        previousUri: String,
        position: Long,
        previousDuration: Long,
        previousFormat: StreamFormat?,
    ) {
        if (previousDuration <= 0) return
        scope.launch(TrackLog.about(mediaId)) {
            val agreed = withTimeoutOrNull(UPGRADE_PROVE_MS) {
                while (true) {
                    val current = player?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                        ?: return@withTimeoutOrNull false
                    val now = current.duration
                    if (now > 0) return@withTimeoutOrNull abs(now - previousDuration) <= upgradeLengthSlackMs
                    // The failure this whole check exists for, caught when it
                    // happens rather than at the ceiling: a replacement that
                    // came up short does not raise an error, it reaches the
                    // end of what it has and reports the track as over. That
                    // is a decisive no, and waiting out the rest of the window
                    // for it only delays the old stream coming back.
                    if (current.playbackState == Player.STATE_ENDED) return@withTimeoutOrNull false
                    delay(UPGRADE_PROVE_STEP_MS)
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            if (agreed == true) return@launch
            val player = player ?: return@launch
            val item = player.currentMediaItem ?: return@launch
            if (item.mediaId != mediaId) return@launch
            // State and buffered position alongside the length: a replacement
            // that loaded and disagreed about the track looks identical here
            // to one that never loaded at all, and only the second is a fault
            // in the stream rather than a wrong match.
            TrackLog.w(
                "BitChord",
                "upgrade reverted: replacement reports ${player.duration}ms against " +
                    "${previousDuration}ms (state=${player.playbackState}, " +
                    "buffered=${player.bufferedPosition}ms)",
            )
            QualityUpgrade.forget(mediaId)
            // The FLAC/whatever claim recorded when the swap went out is no
            // longer what's playing — restore what was declared before it
            // (or clear it, if nothing was), so "stats for nerds" doesn't
            // keep calling the fallback lossless after the upgrade it
            // borrowed that claim from got reverted.
            if (previousFormat != null) {
                val prevSource = StreamChoice.of(mediaId)?.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: if (StreamChoice.isSubstitute(mediaId)) "Module" else "YouTube"
                NerdStats.onSourceStream(mediaId, previousFormat, prevSource)
            } else {
                NerdStats.clearDeclared(mediaId)
            }
            swappingMediaId = mediaId
            val abandoned = item.localConfiguration?.uri
            player.replaceMediaItem(
                player.currentMediaItemIndex,
                item.buildUpon()
                    .setUri(previousUri)
                    // The item being reverted may have declared DASH/HLS for
                    // its upgrade. The previous stream must be sniffed afresh.
                    .setMimeType(null)
                    .build(),
            )
            player.seekTo(player.currentMediaItemIndex, position)
            player.prepare()
            // Whatever the replacement wrote is a prefix of a file nothing will
            // ever finish, under a key the *next* upgrade of this track would
            // key to as well — see [AudioCache.discardRendition]. Off the main
            // thread and behind the same pause a recovery takes, because the
            // source just released still holds the entry for a moment.
            abandoned?.let {
                launch(Dispatchers.IO) {
                    delay(RECOVERY_DELAY_MS)
                    AudioCache.discardRendition(it)
                }
            }
        }
    }

    /** What [resolveWithModulePriority] settled on. */
    private sealed interface Resolved {
        data class Module(val stream: SourceStream) : Resolved
        data class YouTube(val url: String) : Resolved
    }

    /**
     * Resolves a YouTube-queued track by racing the higher-ranked modules
     * against YouTube itself, and handing whatever the modules are still doing
     * to [QualityUpgrade] if YouTube gets there first.
     *
     * Nobody gets a head start. An earlier version gave the modules six
     * seconds of silence to answer in before the fallback was even *asked*
     * for, on the reasoning that a module answering inside that window plays
     * with no seam in it. What that actually bought, on every track the
     * modules were slow on, was six seconds of nothing followed by a YouTube
     * client walk starting from cold — the wait and the seam, rather than one
     * or the other. Starting both at once removes the first of those: the
     * track begins as soon as *anything* can serve it.
     *
     * The speculative resolve this reinstates was dropped once before, for a
     * real reason — it is several round trips to `youtubei.googleapis.com`
     * competing for the same radio and connection pool as the lookup beside
     * it, and on a track the modules do have, that work is thrown away. What
     * changed is that it is no longer speculative: YouTube is now the expected
     * outcome for anything the modules don't answer quickly, so its walk is on
     * the critical path rather than hedging one. It is also coalesced and
     * cached — see [StreamResolver.resolve] — so even a discarded walk warms
     * the URL this track will want if the upgrade later falls through.
     *
     * A module that wins the race outright still wins the track, which is the
     * one thing worth keeping from the old head start: the lossless copy plays
     * from the first note and there is no swap at all. That is a narrower
     * window than it sounds, and deliberately so — read-ahead warms the
     * YouTube URL for the queue (see [AudioCache.prefetchQueue]), so on a
     * track that was read ahead the fallback answers in milliseconds and
     * almost always wins. The swap is the ordinary path now; playing from the
     * first note is the prize for a module quick enough to beat a cached URL.
     *
     * A lookup that loses is not cancelled. It is handed over still running,
     * because it is not wrong, only late, and the thing it is about to return
     * is exactly the stream that would have played seamlessly had it been
     * quicker. It finishes on its own time and the track swaps up to it
     * mid-song, which is the trade this whole path exists to make: a short
     * break in the audio, in exchange for the listener hearing something now
     * rather than waiting in silence for the good copy.
     */
    private suspend fun resolveWithModulePriority(
        videoId: String,
        target: TrackMatcher.Target,
    ): Resolved {
        // A substitute already broke this track once — see
        // [StreamChoice.refuseSubstitutes]. Racing the modules again would find
        // the same catalogue holding the same unplayable URL, so there is
        // nothing to race: YouTube is the one answer here that hasn't failed.
        // Skipped entirely rather than merely deprioritised, because a lookup
        // that loses is handed to [QualityUpgrade] rather than dropped, and
        // handing over the search that just cost three attempts would only
        // schedule a fourth.
        if (StreamChoice.substitutesRefused(videoId)) {
            return Resolved.YouTube(StreamResolver.resolve(videoId))
        }
        if (DirectSourceGate.isActive()) return resolveDirect(videoId, target)
        NerdStats.onLosslessRaceStart(videoId)
        // Both legs are parented to the service's scope rather than to the
        // caller, so neither inherits whose track this is — see
        // [TrackLog.about]. Without it the module walk and the client walk both
        // log from a scope that knows nothing, which is most of what a resolve
        // has to say about itself.
        val lookup = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
            withTimeoutOrNull(SUBSTITUTE_TIMEOUT_MS) { SourceResolver.substituteForYouTube(target) }
        }
        // Started now rather than after the modules have had their say, and
        // wrapped rather than thrown from: it is awaited only on the paths
        // that need it, and an async that fails without ever being awaited is
        // an unhandled exception in this service's scope.
        val fallback = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
            runCatching { StreamResolver.resolve(videoId) }
        }

        // First past the post. A null because [lookup] won is a module miss; a
        // null because [fallback] won means YouTube has a URL and the modules
        // are still looking — [lookup.isActive] below is what tells those
        // apart, which is the question the old head start answered by timing
        // out rather than by asking.
        val quick: SourceStream? = select {
            lookup.onAwait { it }
            // A fallback that finished without a URL has not won anything.
            //
            // This clause used to yield null unconditionally, which treats "the
            // YouTube walk is over" as "YouTube has a URL" — true only while
            // failing was the slow outcome. It no longer is: [StreamResolver]
            // now answers a known-unplayable track immediately, so the losing
            // leg crosses the line first and, before this, took the track down
            // with it while a module lookup that was about to succeed was still
            // running. Exactly the case in the report — an age-gated track that
            // YouTube would never serve and a catalogue that had it all along.
            fallback.onAwait { resolved -> if (resolved.isSuccess) null else lookup.await() }
        }

        // A manifest cannot be substituted here, however good it is. This
        // function runs on the loader thread, *inside* the open of a media
        // source that was built minutes ago from an extensionless
        // `bitchord://` URI — so the source is already progressive and cannot
        // be told otherwise, and handing it a manifest is a track that fails
        // at 0ms rather than a track that plays lossless. See [StreamContainer]
        // for the log of exactly that.
        //
        // Nothing is thrown away for it. What the modules found is passed to
        // the second look already answered, which is the same handover a lookup
        // that merely lost the race gets — and [QualityUpgrade]'s swap does
        // declare the type, so the manifest plays there. The cost is a seam a
        // few seconds in instead of a clean start, which is the trade this
        // whole path is built to make.
        if (quick != null && StreamContainer.isManifest(quick.url)) {
            val url = runCatching { fallback.await().getOrThrow() }.getOrNull()
            if (url != null) {
                TrackLog.d(
                    "BitChord",
                    "'${target.title}' was offered ${quick.format.summary} as a manifest; " +
                        "starting on YouTube and swapping to it under the music",
                    about = videoId,
                )
                val handed = QualityUpgrade.settledForLess(
                    mediaId = videoId,
                    target = target,
                    inFlight = CompletableDeferred(quick),
                    playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
                )
                if (!handed) NerdStats.onLosslessRaceEnd(videoId)
                return Resolved.YouTube(url)
            }
            // YouTube cannot serve it either, so there is nothing to start on
            // and nothing to swap from. The manifest goes out as it is: it will
            // fail its first read, and [replayAsManifest] rebuilds the item
            // with the type declared and prepares it again. A cut before the
            // first note beats a track that does not play at all.
            TrackLog.w(
                "BitChord",
                "'${target.title}' has only a manifest and YouTube cannot serve it; " +
                    "letting it fail once to declare its type",
                about = videoId,
            )
            NerdStats.onLosslessRaceEnd(videoId)
            return Resolved.Module(quick)
        }

        if (quick != null) {
            // The modules got there first, so the YouTube walk is genuinely
            // spare work now. Cancelling drops only this service's wait on it;
            // [StreamResolver] parents the walk itself elsewhere and lets it
            // finish into its own cache.
            fallback.cancel()
            // Everything that was asked for, ahead of the fallback: the
            // ordinary good case, and the one with no seam in it.
            if (!quick.belowRequest) {
                NerdStats.onLosslessRaceEnd(videoId)
                return Resolved.Module(quick)
            }
            // Less than was asked for — but a lossy copy from a module still
            // beats going back to YouTube for one. Worth a second look, and
            // with this lookup already finished that look starts from scratch.
            val settled = QualityUpgrade.settledForLess(
                mediaId = videoId,
                target = target,
                playing = quick.format,
                servedBy = quick.sourceConfigId,
            )
            if (!settled) NerdStats.onLosslessRaceEnd(videoId)
            return Resolved.Module(quick)
        }

        val url = fallback.await().getOrThrow()
        // Marked pending only here, with the fallback's own bitrate in hand:
        // that figure is the answer to "better than what?" the second look
        // measures candidates against, and it isn't known until the client
        // walk has picked a format. A lookup still running is handed over to
        // be waited on rather than repeated; one that already finished with
        // nothing leaves the second look to find its own candidates.
        val pending = QualityUpgrade.settledForLess(
            mediaId = videoId,
            target = target,
            inFlight = lookup.takeIf { lookup.isActive },
            playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
        )
        if (!pending) NerdStats.onLosslessRaceEnd(videoId)
        return Resolved.YouTube(url)
    }

    /**
     * Direct Source Stream's resolve: the addons first and alone, YouTube only
     * when none of them answers in time — see [DirectSourceGate].
     *
     * Nothing races. An addon's answer plays to the end, which is the point:
     * one search and one stream per track, not a YouTube start followed by a
     * swap. A YouTube start is the one case handed to [QualityUpgrade], because
     * that is the swap the addons' slowness has already made necessary.
     *
     * The playback data source requests a typed reopen for a manifest before
     * making the first media request.
     */
    private suspend fun resolveDirect(videoId: String, target: TrackMatcher.Target): Resolved {
        val direct = runCatching { DirectSourceGate.lookup(videoId, target) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (direct != null) return Resolved.Module(direct)
        val running = DirectSourceGate.stillLooking(videoId)
        TrackLog.d(
            "BitChord",
            if (running != null) {
                "no addon answered for '${target.title}' within " +
                    "${DirectSourceGate.LOOKUP_TIMEOUT_MS / 1000}s; starting it on YouTube and still looking"
            } else {
                "no addon served '${target.title}' directly; playing it from YouTube"
            },
            about = videoId,
        )
        val url = try {
            StreamResolver.resolve(videoId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // YouTube cannot serve it, so a lookup still running is all that
            // is left, and there is nothing playing for it to swap into.
            return Resolved.Module(running?.await() ?: throw e)
        }
        DirectSourceGate.startedOnYouTube(videoId, target)
        return Resolved.YouTube(url)
    }

    /**
     * Depth, rate and channel count for one stream, taken from the stream.
     *
     * Kept as a value rather than read field-by-field off [Format] because
     * for some containers the fields are not all in the same place — see
     * [measure].
     */
    private class Measured(
        val sampleRateHz: Int?,
        val channels: Int?,
        val bitDepth: Int?,
    ) {
        /**
         * What the samples cost per second once decoded, in kbps.
         *
         * `16-bit · 44.1 kHz · stereo` is 1411, `24-bit · 96 kHz · stereo` is
         * 4608 — the figures Tidal, Qobuz and Apple Music all put next to a
         * lossless track, and the only bitrate that means anything for one.
         * A FLAC's *compressed* rate is a property of how compressible that
         * particular recording was, so two copies of the same master at the
         * same quality report different numbers and the comparison the reader
         * is trying to make doesn't survive it.
         *
         * Null unless all three are known: two thirds of this product is not
         * a bitrate.
         */
        val pcmBitrateKbps: Int?
            get() {
                val depth = bitDepth ?: return null
                val rate = sampleRateHz ?: return null
                val ch = channels ?: return null
                return (depth.toLong() * rate * ch / 1000).toInt().takeIf { it > 0 }
            }
    }

    /**
     * What the renderer was handed, with the gaps its container left filled in
     * from the stream's own header.
     *
     * A container is free not to state any of this, and one in use here
     * doesn't: Tidal's FLAC arrives inside MP4, whose audio sample entry
     * carries the sample rate as a 16.16 fixed-point field and is written
     * zero, the escape the FLAC-in-ISOBMFF spec allows precisely because the
     * real figure lives in the `dfLa` box below it. Media3 passes that box
     * through as initialization data without folding it back into the
     * `Format`, so `sampleRate` reached the stats line as 0 and `pcmEncoding`
     * as unset — `audio/flac 0.0kHz ?-bit`, on a track that is plain
     * 16-bit/44.1kHz and displayed as such everywhere else.
     *
     * Every figure here still comes from the bytes being decoded. This is not
     * a fallback to what a source claimed; it is the same stream read at the
     * one layer that always states it, because a FLAC frame cannot be decoded
     * without it.
     */
    private fun Format.measure(): Measured {
        val streamInfo = flacStreamInfo()
        // The renderer's PCM encoding first: it is the one that would show a
        // 24-bit master being truncated on the way to the sink, which is the
        // whole reason the figure is on screen. STREAMINFO describes the file,
        // so it can only answer what the file holds.
        //
        // Float is the exception, and has to be, because it is a carrier
        // rather than a measurement. `MediaCodecAudioRenderer.getMediaFormat`
        // asks the decoder for float output whenever the sink reports it can
        // take one, so a plain 16-bit/44.1kHz file comes back through this
        // path reading 32-bit exactly as readily as a master does — and then
        // gets called Hi-Res Lossless, and wears the shine under the
        // transport, on the strength of the container it happened to travel
        // in. Nothing about a float buffer says how many bits were in the
        // samples poured into it, so it is not asked.
        val rendererDepth = if (pcmEncoding == C.ENCODING_PCM_FLOAT) null else bitDepthOf(pcmEncoding)
        return Measured(
            sampleRateHz = sampleRate.takeIf { it > 0 } ?: streamInfo?.sampleRateHz,
            channels = channelCount.takeIf { it > 0 } ?: streamInfo?.channels,
            bitDepth = rendererDepth ?: streamInfo?.bitDepth,
        )
    }

    /** Sample rate, channel count and bit depth as a FLAC STREAMINFO block states them. */
    private class FlacStreamInfo(val sampleRateHz: Int, val channels: Int, val bitDepth: Int)

    /**
     * The STREAMINFO block carried in this format's initialization data, for a
     * FLAC stream that has one.
     *
     * The offset is found rather than assumed. Media3 hands the block over
     * with a `fLaC` marker in front of it from both the MP4 and the raw path,
     * but that is its business and not something worth depending on, so all
     * three shapes — marker, bare block header, bare body — are recognised by
     * looking for the header itself: a metadata block type of 0 (STREAMINFO)
     * followed by a 24-bit length of 34.
     */
    private fun Format.flacStreamInfo(): FlacStreamInfo? {
        if (sampleMimeType != MimeTypes.AUDIO_FLAC) return null
        val data = initializationData.firstOrNull() ?: return null
        fun byteAt(i: Int) = data[i].toInt() and 0xFF
        fun headerAt(i: Int) = data.size > i + 3 &&
            (byteAt(i) and 0x7F) == 0 &&
            byteAt(i + 1) == 0 && byteAt(i + 2) == 0 && byteAt(i + 3) == STREAM_INFO_BYTES
        val body = when {
            data.size >= 4 && String(data, 0, 4, Charsets.US_ASCII) == "fLaC" ->
                if (headerAt(4)) 8 else 4
            headerAt(0) -> 4
            else -> 0
        }
        if (data.size < body + STREAM_INFO_BYTES) return null
        fun at(i: Int) = byteAt(body + i)
        // STREAMINFO opens with two 16-bit block sizes and two 24-bit frame
        // sizes — ten bytes — and then packs, without alignment, a 20-bit
        // sample rate, a 3-bit channel count and a 5-bit sample depth, the
        // last two both stored one less than they mean.
        val sampleRate = (at(10) shl 12) or (at(11) shl 4) or (at(12) shr 4)
        val channels = ((at(12) shr 1) and 0x07) + 1
        val bitDepth = (((at(12) and 0x01) shl 4) or (at(13) shr 4)) + 1
        return FlacStreamInfo(sampleRate, channels, bitDepth).takeIf { sampleRate > 0 }
    }

    /**
     * Publishes what the decoder is really being fed, for "stats for nerds"
     * and for the quality badge above it.
     *
     * Everything the badge is decided on is measured off the stream in hand —
     * see [Measured] and [NerdStats.Snapshot.isLossless]. What a source said
     * it was about to send is carried alongside as [NerdStats.Snapshot.claimed]
     * and used for nothing but the mismatch note, because a claim is the one
     * thing that stays true after the stream it described has stopped playing.
     *
     * Bitrate is the awkward one. A lossless stream gets the rate its samples
     * decode to, which is a product of three figures already measured and is
     * the number a listener can compare between tracks. A lossy one gets the
     * container's, when the container states it — YouTube's WebM and MP4 do
     * not, so [Format.bitrate] arrives as `NO_VALUE` and the honest figure is
     * whatever named this stream instead. The source's own figure comes ahead
     * of YouTube's because a track can have both: one resolved through YouTube
     * and then upgraded to a module stream mid-song has a stale 160 sitting in
     * [NerdStats.pickedBitrateKbps] describing audio that stopped playing
     * several seconds ago. Anything still unknown is left null for the UI to
     * omit — better a shorter line than a made-up number.
     */
    private fun isLocalPlayback(mediaId: String, mediaItem: MediaItem?): Boolean {
        if (mediaId.startsWith("content://") || mediaId.startsWith("file://") || mediaId.startsWith("/")) {
            return true
        }
        val uri = mediaItem?.localConfiguration?.uri
        if (uri != null && (uri.scheme == "file" || uri.scheme == "content")) {
            return true
        }
        val requestUri = mediaItem?.requestMetadata?.mediaUri
        if (requestUri != null && (requestUri.scheme == "file" || requestUri.scheme == "content")) {
            return true
        }
        val extras = mediaItem?.mediaMetadata?.extras
        val localUri = extras?.getString(EXTRA_LOCAL_URI)
        if (!localUri.isNullOrBlank() && (localUri.startsWith("content://") || localUri.startsWith("file://"))) {
            return true
        }
        val localPath = extras?.getString(EXTRA_LOCAL_PATH)
        if (!localPath.isNullOrBlank()) {
            return true
        }
        if (Downloads.verifiedSavedUri(mediaId) != null) {
            return true
        }
        return false
    }

    private fun currentSourceName(mediaId: String?, mediaItem: MediaItem?): String? {
        val id = mediaId ?: return null
        if (isLocalPlayback(id, mediaItem)) {
            return "Local Storage"
        }

        // 1. Forced upgrade stream on active playback URI
        val uri = mediaItem?.localConfiguration?.uri
        if (uri != null) {
            QualityUpgrade.forcedStream(uri)?.let { upgraded ->
                val name = upgraded.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                if (!name.isNullOrBlank()) return name
            }
        }

        // 2. Exact recorded source for this media item
        val exactRecorded = NerdStats.exactSourceFor(id)
        if (!exactRecorded.isNullOrBlank()) return exactRecorded

        // 3. Source-backed track key (e.g. src:<configId>::<trackId>)
        val sourceTrack = SourceRegistry.parseTrackKey(id)
        if (sourceTrack != null) {
            val config = SourceRegistry.config(sourceTrack.first)
            if (config != null) return config.displayName
            return "Unknown"
        }

        // 4. Stream substitution (e.g. YouTube substituted by addon)
        StreamChoice.of(id)?.let { serving ->
            val name = serving.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                ?: if (StreamChoice.isSubstitute(id)) "Module" else null
            if (!name.isNullOrBlank()) return name
        }

        // 5. Virtual bitchord://source?s=... playback URI
        if (uri?.authority == "source") {
            val configId = uri.getQueryParameter("s")
            val name = configId?.let { SourceRegistry.config(it)?.displayName }
            if (!name.isNullOrBlank()) return name
            return "Unknown"
        }

        // 6. Non-prefixed mediaId fallback to recorded source if any
        val recorded = NerdStats.sourceFor(id)
        if (!recorded.isNullOrBlank()) return recorded

        // 7. YouTube video ID
        if (id.length == 11 || uri?.getQueryParameter("v") != null) {
            return "YouTube"
        }

        return "Unknown"
    }

    private fun resolveLocalUri(mediaId: String, mediaItem: MediaItem?): Uri? {
        val directUriStr = when {
            mediaId.startsWith("content://") || mediaId.startsWith("file://") -> mediaId
            mediaId.startsWith("/") -> "file://$mediaId"
            else -> null
        }
        if (directUriStr != null) return Uri.parse(directUriStr)

        val localConfigUri = mediaItem?.localConfiguration?.uri
        if (localConfigUri != null && (localConfigUri.scheme == "file" || localConfigUri.scheme == "content")) {
            return localConfigUri
        }

        val requestUri = mediaItem?.requestMetadata?.mediaUri
        if (requestUri != null && (requestUri.scheme == "file" || requestUri.scheme == "content")) {
            return requestUri
        }

        val extras = mediaItem?.mediaMetadata?.extras
        val localUriStr = extras?.getString(EXTRA_LOCAL_URI)
        if (!localUriStr.isNullOrBlank()) {
            return Uri.parse(localUriStr)
        }

        val localPath = extras?.getString(EXTRA_LOCAL_PATH)
        if (!localPath.isNullOrBlank()) {
            return Uri.fromFile(java.io.File(localPath))
        }

        val downloadedUri = Downloads.verifiedSavedUri(mediaId)
        if (downloadedUri != null) {
            return Uri.parse(downloadedUri)
        }

        return null
    }

    private fun resolveLocalBitrate(mediaId: String, mediaItem: MediaItem?) {
        if (!isLocalPlayback(mediaId, mediaItem)) return
        if (localBitrateCache.containsKey(mediaId)) return

        val uri = resolveLocalUri(mediaId, mediaItem) ?: return
        scope.launch(Dispatchers.IO) {
            val kbps = runCatching {
                val retriever = MediaMetadataRetriever()
                var bps: Long? = null
                var durMs: Long? = null
                try {
                    retriever.setDataSource(this@PlaybackService, uri)
                    bps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                } finally {
                    retriever.release()
                }

                if (bps != null && bps > 0) {
                    ((bps + 500L) / 1000L).toInt()
                } else if (durMs != null && durMs > 0) {
                    val sizeBytes = when (uri.scheme) {
                        "file" -> uri.path?.let { java.io.File(it).length() }
                        "content" -> contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
                        else -> null
                    }
                    if (sizeBytes != null && sizeBytes > 0) {
                        ((sizeBytes * 8000L) / durMs / 1000L).toInt().takeIf { it > 0 }
                    } else null
                } else null
            }.getOrNull()

            if (kbps != null && kbps > 0) {
                localBitrateCache[mediaId] = kbps
                withContext(Dispatchers.Main) {
                    if (player?.currentMediaItem?.mediaId == mediaId) {
                        publishNerdStats()
                    }
                }
            }
        }
    }

    private fun publishNerdStats() {
        val player = player ?: return
        val format = player.audioFormat
        val mediaId = player.currentMediaItem?.mediaId
        val generation = NerdStats.currentGeneration
        val measured = format?.measure()
        // DSD reaches the renderer already decimated to PCM (DsdExtractor), so
        // its sample mime is `audio/raw`; the extractor leaves `dsd64` and the
        // like in `codecs`, and that is the name worth showing — with the DSD
        // stream's own bitrate and rate (2.8224 MHz for DSD64) rather than the
        // 176.4 kHz PCM it became.
        val dsd = format?.codecs?.takeIf { it.startsWith("dsd") }
        val dsdRateHz = dsd?.removePrefix("dsd")?.toIntOrNull()?.times(44_100)
        val isLossless = dsd != null || NerdStats.isLosslessMime(format?.sampleMimeType)
        val isRawPcm = NerdStats.isRawPcm(format?.sampleMimeType)
        val pcmDataRate = measured?.pcmBitrateKbps

        val (bitrate, provenance) = when {
            format?.averageBitrate != null && format.averageBitrate > 0 ->
                Pair((format.averageBitrate + 500) / 1000, TelemetryProvenance.AUTHORITATIVE)
            format?.bitrate != null && format.bitrate > 0 ->
                Pair((format.bitrate + 500) / 1000, TelemetryProvenance.AUTHORITATIVE)
            mediaId != null && localBitrateCache.containsKey(mediaId) ->
                Pair(localBitrateCache[mediaId], TelemetryProvenance.AUTHORITATIVE)
            dsd == null && isRawPcm && pcmDataRate != null ->
                Pair(pcmDataRate, TelemetryProvenance.DERIVED)
            else ->
                NerdStats.sourceBitrate(mediaId) { measuredStreamKbps(player) }
                    ?: Pair(null, TelemetryProvenance.UNKNOWN)
        }

        NerdStats.publish(NerdStats.Snapshot(
            mimeType = dsd?.let { "audio/$it" } ?: format?.sampleMimeType,
            bitrateKbps = bitrate,
            bitrateProvenance = provenance,
            pcmDataRateKbps = if (isLossless) pcmDataRate else null,
            sampleRateHz = dsdRateHz ?: measured?.sampleRateHz,
            channels = measured?.channels,
            bitDepth = if (dsd != null) 1 else if (isLossless) measured?.bitDepth else null,
            claimed = NerdStats.declaredFormat(mediaId),
            sourceName = currentSourceName(mediaId, player.currentMediaItem),
            container = when (format?.containerMimeType) {
                "audio/x-dsf" -> "DSF"
                "audio/x-dff" -> "DFF"
                else -> null
            },
            mediaId = mediaId,
        ), expectedGeneration = generation)
    }

    /**
     * The playing stream's real bitrate: its full size over its length, or
     * null until both are known.
     *
     * For an addon that didn't state a bitrate and got one guessed from the
     * tier it was asked for — see [NerdStats.sourceBitrate]. The size is what
     * the server's response said, recorded in the cache index the first time
     * the rendition was opened, so this works on a stream still downloading.
     * Slightly high, because container overhead counts toward the bytes and
     * not toward the audio. Read off the main thread, once per rendition: the
     * cache index lookup takes the cache's lock, which a loader may be holding.
     */
    private fun measuredStreamKbps(player: Player): Int? {
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return null
        val key = uri.toString()
        measuredBitrateCache[key]?.let { return it }
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return null
        if (measuringBitrate.add(key)) {
            scope.launch(Dispatchers.IO) {
                try {
                    val bytes = AudioCache.contentLengthOf(uri)
                    if (bytes > 0) {
                        val kbps = (bytes * 8 / durationMs).toInt()
                        if (kbps > 0) measuredBitrateCache[key] = kbps
                    }
                } finally {
                    measuringBitrate.remove(key)
                }
            }
        }
        return null
    }

    /** Serialize only the bounded window needed for a future cold-start resume. */
    private fun saveQueueSnapshot(player: ExoPlayer) {
        if (ListenTogether.state.value.inParty) return
        if (player.mediaItemCount == 0) {
            persistedQueueStart = 0
            LastPlayed.clear()
            BoundedContextPersistence.clear()
            return
        }
        val range = LastPlayed.window(player.mediaItemCount, player.currentMediaItemIndex)
        if (range.isEmpty()) return
        persistedQueueStart = range.first
        LastPlayed.saveQueue(
            songs = range.map { player.getMediaItemAt(it).toSong() },
            index = player.currentMediaItemIndex - range.first,
        )
        saveBoundedContextSnapshot(player)
        savePlaybackState(player)
    }

    /** Make the newly installed radio queue the durable cold-start boundary. */
    private fun saveQueueSnapshotImmediately(player: ExoPlayer) {
        if (ListenTogether.state.value.inParty) return
        if (player.mediaItemCount == 0) {
            persistedQueueStart = 0
            LastPlayed.clearImmediately()
            BoundedContextPersistence.clearImmediately()
            return
        }
        val range = LastPlayed.window(player.mediaItemCount, player.currentMediaItemIndex)
        persistedQueueStart = range.first
        LastPlayed.saveQueueImmediately(
            songs = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).toSong() },
            index = player.currentMediaItemIndex,
            positionMs = player.currentPosition,
        )
        saveBoundedContextSnapshot(player, immediately = true)
    }

    /** Capture logical state and only the materialized bounded projection. */
    private fun saveBoundedContextSnapshot(player: ExoPlayer, immediately: Boolean = false) {
        if (ListenTogether.state.value.inParty) return
        val window = boundedContextWindow ?: return
        val context = boundedContextRegistry.snapshot() ?: return
        val source = boundedContextSource ?: return
        if (context.contextToken != boundedContextToken || context.songs.isEmpty()) return
        val currentIndex = safeCurrentIndex(player.currentMediaItemIndex, player.mediaItemCount)
        val range = LastPlayed.window(player.mediaItemCount, currentIndex)
        if (range.isEmpty()) return
        val entries = range.map { index ->
            val item = player.getMediaItemAt(index)
            BoundedContextPersistence.Entry(
                song = item.toSong(),
                canonicalIndex = if (item.queueTier == QueueTier.CONTEXT) item.canonicalIndex else null,
                cycleId = if (item.queueTier == QueueTier.CONTEXT) item.contextCycleId else null,
            )
        }
        val state = BoundedContextPersistence.State(
            context = context,
            source = source,
            window = window.snapshot(),
            entries = entries,
            currentIndex = currentIndex - range.first,
            positionMs = player.currentPosition,
        )
        if (immediately) BoundedContextPersistence.saveImmediately(state) else BoundedContextPersistence.save(state)
    }

    /** Drop every service-side reference that could resurrect the former queue. */
    private fun beginRadioQueue() {
        crossfade?.onSkipRequested()
        clearBoundedContext()
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        sessionSongHistory.clear()
        persistedQueueStart = 0
        LastPlayed.clearImmediately()
    }

    /** Persist index and position without touching or serializing queue contents. */
    private fun savePlaybackState(player: ExoPlayer) {
        if (player.mediaItemCount == 0) return
        if (boundedContextWindow != null && !ListenTogether.state.value.inParty) {
            BoundedContextPersistence.savePlaybackState(
                currentEntryId = player.currentMediaItem?.queueEntryId,
                positionMs = player.currentPosition,
            )
        }
        LastPlayed.savePlaybackState(
            index = player.currentMediaItemIndex - persistedQueueStart,
            positionMs = player.currentPosition,
        )
    }

    /** Restore the bounded queue without preparing or resolving a stream. */
    private fun restoreLastQueue(player: ExoPlayer): Boolean {
        val last = LastPlayed.load() ?: return false
        persistedQueueStart = 0
        player.setMediaItems(last.songs.map { it.toMediaItem() }, last.index, last.positionMs)
        return true
    }

    /**
     * Restore the logical bounded context first, falling back to the unchanged
     * LastPlayed physical snapshot when the new record is absent or unsafe.
     */
    private fun restoreBoundedQueueOrLast(player: ExoPlayer): Boolean {
        val persisted = BoundedContextPersistence.load()
        if (persisted != null && restoreBoundedQueue(player, persisted)) return true
        if (persisted != null) BoundedContextPersistence.clearImmediately()
        return restoreLastQueue(player)
    }

    private fun restoreBoundedQueue(
        exoPlayer: ExoPlayer,
        persisted: BoundedContextPersistence.State,
    ): Boolean {
        val projected = BoundedContextPersistence.restoreProjection(
            persisted,
            repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL,
        ) ?: return false
        val restoredWindow = runCatching { QueueWindow.restore(projected.window) }.getOrNull()
            ?: return false
        if (restoredWindow.canonicalSize != projected.context.songs.size) return false
        val restoredCurrent = restoredWindow.currentCanonicalIndex ?: return false
        if (projected.currentIndex !in projected.entries.indices) return false

        val restoredContext = runCatching {
            boundedContextRegistry.restore(projected.context)
        }.getOrNull() ?: return false
        if (restoredContext.songs.isEmpty()) return false

        val contextToken = restoredContext.contextToken
        val canonicalMediaItems = restoredContext.songs.mapIndexed { index, song ->
            val canonical = song.copy(queueEntryId = "context:$contextToken:$index")
            QueueShuffle.withQueueMetadata(
                canonical.toMediaItem(),
                newEntryId = canonical.queueEntryId,
                newCanonicalIndex = index,
                newTier = QueueTier.CONTEXT,
            )
        }
        QueueShuffle.setCanonicalContext(canonicalMediaItems)

        val items = projected.entries.map { entry ->
            val canonicalIndex = entry.canonicalIndex
            if (canonicalIndex == null) {
                entry.song.toMediaItem()
            } else {
                boundedMediaItem(
                    entry.song.copy(queueTier = QueueTier.CONTEXT),
                    canonicalIndex,
                    entry.cycleId ?: restoredWindow.cycleId,
                )
            }
        }
        if (items.size != projected.entries.size) return false

        boundedContextWindow = restoredWindow
        boundedContextToken = contextToken
        boundedContextSource = persisted.source
        boundedContextRequest = BoundedContextRequests.restore(
            BoundedContextRequests.Request(
                songs = restoredContext.songs,
                startIndex = restoredCurrent,
                source = persisted.source,
                continuationToken = restoredContext.continuationToken,
                shuffle = restoredWindow.isShuffleEnabled,
            ),
        )
        boundedEditState = BoundedQueueEdits.invalidateContext(boundedEditState)
        persistedQueueStart = 0
        exoPlayer.setMediaItems(items, projected.currentIndex, projected.positionMs)
        startBoundedContinuationLoading(contextToken)
        return true
    }

    /**
     * PCM sample depth the renderer settled on, in bits.
     *
     * This is the figure that decides whether a hi-res file is being played as
     * one. A 24-bit FLAC whose renderer reports 16-bit PCM has been truncated
     * somewhere between the decoder and the sink, and no other number on the
     * stats line would show it — the sample rate and the codec both survive
     * that unharmed.
     *
     * `ENCODING_INVALID` and `NO_VALUE` mean the renderer hasn't said, which is
     * common for pass-through and for formats decoded straight to float, and
     * is reported as unknown rather than as a failure.
     */
    private fun bitDepthOf(pcmEncoding: Int): Int? = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        C.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    /**
     * Tell the home-screen widgets what is playing.
     *
     * Kept out of [saveQueue] even though every caller does both: that one also
     * runs from the per-second sampler in [reportProgress], and pushing a bitmap
     * to the launcher once a second would be a lot of work to redraw the same
     * picture.
     *
     * [playing] overrides what the player reports, for the one caller that knows
     * better than it does — teardown, where the player is still nominally set to
     * play right up to the moment it is released.
     */
    private fun publishWidgetState(playing: Boolean? = null) {
        val exoPlayer = player
        val song = exoPlayer?.currentMediaItem?.toSong()
        if (song == null) {
            // Clearing the queue is a real state: do not leave the launcher
            // and the watch showing the last track's controls forever.
            MediaWidgetSnapshot.save(this, MediaWidgetSnapshot.EMPTY)
            return
        }
        // LikeState only knows ratings this process has seen: a fresh service
        // started from the widget or a restart has none until something seeds
        // it. Unknown is not "not liked", so keep what was last published for
        // this same track rather than emptying a heart that was right.
        val liked = (if (song.usesDeviceLikes(SignedIn.state(this).value)) OfflinePlaylists.isLiked(song) else null)
            ?: LikeState.overrides.value[song.videoId]?.let { it == LikeStatus.LIKE }
            ?: MediaWidgetSnapshot.load(this).takeIf { it.mediaId == song.videoId }?.isLiked
            ?: false
        val reported: Player = mediaSession?.player ?: exoPlayer
        val snapshot = MediaWidgetSnapshot(
            mediaId = song.videoId,
            title = song.title,
            artist = song.artist,
            artworkUrl = song.thumbnailUrl,
            // playWhenReady, not isPlaying — see MediaWidgetSnapshot.isPlaying.
            // Through the session player, which answers for Cast or the watch
            // while one of them is the speaker.
            isPlaying = playing ?: reported.playWhenReady,
            hasPrevious = exoPlayer.hasPreviousMediaItem(),
            hasNext = exoPlayer.hasNextMediaItem(),
            isLiked = liked,
            canLike = canLike(exoPlayer.currentMediaItem),
            shuffleEnabled = QueueShuffle.enabled.value,
        )
        MediaWidgetSnapshot.save(this, snapshot)
        MediaWidget.refresh(this)
        // The watch app follows the widget — same moments, same snapshot.
        WearBridge.publish(this, snapshot, reported, playing)
    }

    private var foreignCachePurgeJob: Job? = null

    /**
     * Lets go of what an addon or module served that cannot be kept — a partial
     * file, an upgrade's rendition, a manifest — and whatever Automix
     * downloaded only to analyse, for tracks the queue has moved past. A whole
     * addon file stays; see [AudioCache.dropForeignEntries].
     *
     * Delayed so a crossfade has finished with the outgoing track, and a
     * run of skips collapses into one pass. The tracks around the playhead
     * are kept: they may still be read, seeked through or analysed.
     */
    private fun scheduleForeignCachePurge() {
        foreignCachePurgeJob?.cancel()
        foreignCachePurgeJob = scope.launch {
            delay(FOREIGN_CACHE_PURGE_DELAY_MS)
            val exoPlayer = player ?: return@launch
            val keep = buildSet {
                exoPlayer.currentMediaItem?.mediaId?.let(::add)
                val current = exoPlayer.currentMediaItemIndex
                if (current != C.INDEX_UNSET) {
                    val window = (current - 1)..(current + FOREIGN_CACHE_KEEP_AHEAD)
                    for (index in window) {
                        if (index in 0 until exoPlayer.mediaItemCount) add(exoPlayer.getMediaItemAt(index).mediaId)
                    }
                }
                spare?.currentMediaItem?.mediaId?.let(::add)
            }
            AudioCache.dropForeignEntries(keep)
        }
    }

    /**
     * The quality ceiling just stopped paying for [lost] — the setting was
     * lowered, the phone moved onto mobile data, or the watch took the music.
     *
     * [SourceRegistry.activeForPlayback] already keeps those sources out of
     * every resolve from here on, but a lot of playback is never resolved
     * again: read-ahead pins the next track's source ahead of time
     * ([StreamChoice]), an upgrade search started under the old ceiling can
     * still land ([QualityUpgrade]), and a partial addon file sits in the
     * cache waiting to be finished over the connection the new ceiling is
     * guarding. Each of those would keep an addon streaming after the listener
     * asked for it not to, so each is let go here. A whole addon file is not:
     * playing it off disk costs the connection nothing, which is all the
     * ceiling is about.
     *
     * Except for what is playing. Its cache entry is half filled and only its
     * own stream may finish it, so it plays out where it is and the new
     * ceiling starts with the next track. The next track is spared too once
     * the player has started loading it, for the same reason.
     */
    private fun onCeilingLowered(ceiling: AudioQuality, lost: List<SourceKind>) {
        val exoPlayer = player ?: return
        val keep = buildSet {
            exoPlayer.currentMediaItem?.mediaId?.let(::add)
            spare?.currentMediaItem?.mediaId?.let(::add)
            val duration = exoPlayer.duration
            val next = exoPlayer.nextMediaItemIndex
            if (duration != C.TIME_UNSET && next != C.INDEX_UNSET &&
                exoPlayer.totalBufferedDuration >= duration - exoPlayer.currentPosition
            ) {
                add(exoPlayer.getMediaItemAt(next).mediaId)
            }
        }
        TrackLog.d(
            "BitChord",
            "quality ceiling now ${ceiling.name}; letting go of ${lost.joinToString { it.label }} " +
                "except for ${keep.joinToString()}",
        )
        val permitted = { stream: SourceStream -> SourceRegistry.permitsForPlayback(stream.sourceConfigId) }
        cancelStaleUpgradeJob()
        cancelPrefetch()
        StreamChoice.forgetWhere(keep) { !permitted(it) }
        QualityUpgrade.onCeilingLowered(keep, permitted)
        AudioCache.dropForeignEntries(keep, keepAnalysis = true)
        prefetchAround(exoPlayer)
        lookForBetterCopy(exoPlayer)
    }

    /**
     * Hands the cache the queue ahead of the one playing: [AudioCache.QUEUE_DEPTH]
     * tracks is more than it does anything with, but it decides that, not this.
     */
    private fun prefetchAround(player: ExoPlayer) {
        // Direct Source Stream reads ahead from its own window instead — see
        // [driveDirectWindow]. Anything the ordinary read-ahead had running
        // for the old queue is dropped with it.
        if (DirectSourceGate.isActive()) {
            driveDirectWindow()
            if (preferredPrefetchRequest != null) cancelPrefetch()
            return
        }
        val nextIndex = player.nextMediaItemIndex
        val upcomingSongs = if (nextIndex != C.INDEX_UNSET) {
            val end = (nextIndex + AudioCache.QUEUE_DEPTH - 1).coerceAtMost(player.mediaItemCount - 1)
            // A video about to be converted plays under another id, so every
            // byte warmed for it now would be wasted.
            (nextIndex..end).map(player::getMediaItemAt)
                .filterNot(MusicOnlyPlayback::wants)
                .map { it.toSong() }
        } else {
            emptyList()
        }
        // So whatever read-ahead writes for these can be named in the Cached
        // songs folder; its own requests carry nothing but an id.
        AudioCache.noteSongs(upcomingSongs)
        val request = upcomingSongs.map { it.videoId }
        if (request == preferredPrefetchRequest) return
        preferredPrefetchRequest = request

        fun warm(songs: List<Song>) {
            AudioCache.prefetchQueue(
                songs.map { song ->
                    // The title, artist and runtime the item was built with —
                    // see [Song.toMediaItem]. Read from the queued item because
                    // read-ahead has no other way to reach this metadata.
                    AudioCache.Upcoming(
                        mediaId = song.videoId,
                        target = TrackMatcher.targetOf(song),
                    )
                },
            )
        }

        warm(upcomingSongs)
    }

    /** Audio-version lookups running for "Replace music videos with tracks", by video id. */
    private val musicOnlyLookups = HashMap<String, Job>()

    /**
     * Turns the playing row and the next one into their audio versions, for
     * "Replace music videos with tracks" — see [MusicOnlyPlayback]. Run whenever
     * either could have changed; a row already answered costs a map lookup.
     *
     * Not mid-blend or mid-swap, which both copy this queue onto the standby
     * player. Both end in [onTrackBecameCurrent], which comes back here.
     */
    private fun convertVideosAround(exoPlayer: ExoPlayer) {
        if (!MusicOnlyPlayback.isActive()) return
        if (crossfade?.isTransitioning() == true || versionSwapJob?.isActive == true) return
        val rows = listOf(exoPlayer.currentMediaItemIndex, exoPlayer.nextMediaItemIndex)
            .filter { it in 0 until exoPlayer.mediaItemCount }
            .distinct()
        MusicOnlyPlayback.forgetExcept(rows.map { exoPlayer.getMediaItemAt(it).mediaId }.toSet())
        for (index in rows) {
            val item = exoPlayer.getMediaItemAt(index)
            if (!MusicOnlyPlayback.wants(item)) continue
            val video = item.toSong()
            val audio = YtMusicRepository.cachedAudioVersion(video.videoId)
            when {
                audio == null -> lookUpMusicOnly(video)
                audio.videoId == video.videoId || audio.isVideo -> MusicOnlyPlayback.settle(video.videoId)
                else -> {
                    applyMusicOnly(exoPlayer, index, item, video, audio)
                    // Replacing a row can run the whole transition, which trims
                    // history, so the indexes above may no longer hold.
                    convertVideosAround(exoPlayer)
                    return
                }
            }
        }
    }

    private fun lookUpMusicOnly(video: Song) {
        if (musicOnlyLookups[video.videoId]?.isActive == true) return
        musicOnlyLookups[video.videoId] = scope.launch {
            val audio = withTimeoutOrNull(MusicOnlyPlayback.ANSWER_TIMEOUT_MS) {
                resolveMusicOnly(video)
            }
            musicOnlyLookups.remove(video.videoId)
            if (audio == null || audio.videoId == video.videoId || audio.isVideo) {
                TrackLog.d("BitChord", "music-only: no audio version, playing the original video", about = video.videoId)
                MusicOnlyPlayback.settle(video.videoId)
            } else if (audio != YtMusicRepository.cachedAudioVersion(video.videoId)) {
                // An addon match, not the repository's own answer: keep it so
                // the next queue conversion and a manual switch reuse the row.
                YtMusicRepository.rememberAudioVersion(video.videoId, audio)
            }
            val live = player ?: return@launch
            convertVideosAround(live)
            if (live.isPlaying) prefetchAround(live)
        }
    }

    /**
     * The audio row for [video] under "Replace music videos with tracks".
     *
     * An installed addon is asked first: its search runs alongside YouTube
     * Music's own version lookup, so a slow addon never delays YouTube's answer.
     * An addon that matches before [MusicOnlyPlayback.ANSWER_TIMEOUT_MS], or
     * within [MusicOnlyPlayback.ADDON_PREFERENCE_WINDOW_MS] of YouTube's, wins;
     * after that the YouTube row does. When YouTube has no audio version at all,
     * the addon gets the rest of the wait — it is the only replacement left.
     */
    private suspend fun resolveMusicOnly(video: Song): Song? {
        val hasAddons = SourceRegistry.activeForPlayback().any { it.kind == SourceKind.ADDON }
        if (!hasAddons) {
            return runCatching { YtMusicRepository.resolveAudio(video) }.getOrNull()
        }
        return coroutineScope {
            val target = TrackMatcher.targetOf(video)
            val addon = async(Dispatchers.IO + TrackLog.about(video.videoId)) {
                runCatching { SourceResolver.addonAudioFor(target) }.getOrNull()
            }
            val youtube = async(Dispatchers.IO + TrackLog.about(video.videoId)) {
                runCatching { YtMusicRepository.resolveAudio(video) }.getOrNull()
            }
            val addonFirst = select<Boolean> {
                addon.onAwait { true }
                youtube.onAwait { false }
            }
            if (addonFirst) {
                val found = addon.await()
                if (found != null) {
                    youtube.cancel()
                    TrackLog.d(
                        "BitChord",
                        "music-only: addon track '${found.title}' (${found.videoId})",
                        about = video.videoId,
                    )
                    return@coroutineScope found
                }
                return@coroutineScope youtube.await()
            }
            val fromYouTube = youtube.await()
            if (fromYouTube == null || fromYouTube.videoId == video.videoId || fromYouTube.isVideo) {
                // YouTube has nothing to offer, so wait for the only other
                // answer rather than settling on the video immediately.
                return@coroutineScope addon.await()
            }
            // YouTube has an audio row, but an addon that was already close
            // still wins. The wait is short by design: no catalogue gets to
            // hold the track open just because it was installed.
            // The timeout only stops waiting; the search itself has to be
            // cancelled too, or this scope sits on it until it finishes and
            // the outer answer timeout can turn YouTube's row into no row.
            val nearby = withTimeoutOrNull(MusicOnlyPlayback.ADDON_PREFERENCE_WINDOW_MS) { addon.await() }
            addon.cancel()
            nearby
                ?.also {
                    TrackLog.d(
                        "BitChord",
                        "music-only: addon track '${it.title}' (${it.videoId})",
                        about = video.videoId,
                    )
                }
                ?: fromYouTube
        }
    }

    private fun applyMusicOnly(exoPlayer: ExoPlayer, index: Int, item: MediaItem, video: Song, audio: Song) {
        TrackLog.d("BitChord", "music-only: playing '${audio.title}' (${audio.videoId})", about = video.videoId)
        YtMusicRepository.rememberVideoVersion(audio.videoId, video)
        val replacement = QueueShuffle.withQueueMetadata(
            audio.asMusicOnlyOf(video).toMediaItem(),
            newCanonicalIndex = item.canonicalIndex,
            newContextCycleId = item.contextCycleId,
        )
        val isCurrent = index == exoPlayer.currentMediaItemIndex
        // Only already audible when the setting was turned on with a video
        // playing: that one is switched over like the player menu's switch.
        if (isCurrent && exoPlayer.isPlaying) {
            smoothSwapCurrentTrackVersion(replacement)
            return
        }
        val position = if (isCurrent) exoPlayer.currentPosition else 0L
        exoPlayer.replaceMediaItem(index, replacement)
        // A queue restored paused part-way through a video resumes where it was.
        if (position > 0L) {
            val mapped = YtMusicRepository.versionTimeMap(video.videoId, audio.videoId)?.map(position) ?: position
            exoPlayer.seekTo(exoPlayer.currentMediaItemIndex, mapped.coerceAtLeast(0L))
        }
    }

    /** The playback URI [checkSubstituteLength] last measured, so each opened item is measured once. */
    private var lengthCheckedUri: String? = null

    /**
     * Puts a YouTube-queued track back on YouTube when the addon copy it
     * started on decodes to the wrong length — the check the upgrade path's
     * audition makes before any swap, made here for a copy that played from
     * the first note with no audition behind it.
     *
     * What it catches is what the catalogue cannot see: an addon's 30-second
     * preview, or a different cut, behind a row that claimed the right
     * runtime. [SourceResolver.directStream] already refuses what it can
     * measure up front — rows of the wrong length, files too small to hold the
     * track — and this is the guarantee behind it, since a server that will
     * not say how big its file is gets past that.
     *
     * The bar is the listener's "Track length tolerance", the same one the
     * audition and [SourceResolver.upgradeFor] use, measured against the
     * runtime the queue row carried (or the one [DirectSourceGate] looked up
     * for a row that carried none). A second is added for rounding, because
     * that runtime is whole seconds and the decoder's is not.
     *
     * Only a copy known to be an addon's is held to the tolerance. Bytes
     * already on disk from an earlier session have no record of who served
     * them, and may be YouTube's own, whose length can sit a few seconds off
     * its listing; those are refused only when they hold under half the
     * track, which is a preview played back from the cache and nothing else.
     *
     * Ticked from [driveDirectWindow], so it runs whether or not Direct Source
     * Stream is on: an addon that wins the ordinary race plays without an
     * audition too.
     */
    private fun checkSubstituteLength(exoPlayer: ExoPlayer) {
        val item = exoPlayer.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        // A track picked from an addon is that addon's or nothing, an upgrade
        // was auditioned before it was swapped in, and a revert is YouTube's
        // own audio — none of them is a substitute to measure.
        if (uri.scheme != "bitchord" || uri.authority == "source") return
        if (QualityUpgrade.cacheTag(uri) != null) return
        val key = uri.toString()
        if (key == lengthCheckedUri) return
        if (exoPlayer.playbackState != Player.STATE_READY) return
        val decodedMs = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        lengthCheckedUri = key
        val videoId = uri.getQueryParameter("v") ?: return
        val expectedSec = SourceResolver.targetIn(uri).durationSec
            ?: DirectSourceGate.knownLength(videoId)
            ?: return
        val expectedMs = expectedSec * 1_000L
        val substituted = StreamChoice.isSubstitute(videoId)
        val unattributed = StreamChoice.of(videoId) == null && SourceResolver.canSubstituteForYouTube()
        val wrong = when {
            substituted -> abs(decodedMs - expectedMs) > upgradeLengthSlackMs + 1_000L
            unattributed -> decodedMs < expectedMs / 2
            else -> false
        }
        if (!wrong) return
        TrackLog.w(
            "BitChord",
            "'${item.mediaMetadata.title}' decodes to ${decodedMs}ms against ${expectedSec}s listed " +
                "(tolerance ±${AppSettings.upgradeLengthSlackSeconds.value}s) on " +
                if (substituted) "an addon copy" else "a cached copy of unknown origin",
            about = item.mediaId,
        )
        // From the top: what played was not this recording, so where it had
        // got to says nothing about where this one should start.
        replaceWithYouTube(
            item = item,
            playbackUri = uri,
            position = 0L,
            keepComplete = false,
            why = "is the wrong length on the copy it started on",
        )
    }

    /** When the listener last seeked, so [driveDirectWindow] can tell a scrub from playback. */
    private var lastSeekAt = 0L

    /** Ticks [driveDirectWindow] for as long as the service runs. */
    private fun watchDirectWindow() {
        scope.launch {
            while (isActive) {
                driveDirectWindow()
                delay(DIRECT_WINDOW_STEP_MS)
            }
        }
    }

    /**
     * Direct Source Stream's read-ahead, and the only one it has.
     *
     * Tells [DirectSourceGate] what is audible, then opens the next track once
     * the playing one is within [DirectSourceGate.WINDOW_MS] of its transition.
     * That is the crossfade or Automix start when one is planned, otherwise the
     * end of the file. Opening it releases ExoPlayer's own preparation of the
     * next item and starts [AudioCache.prefetchDirect].
     *
     * Only while playing, and only once the playhead has run on its own for
     * [SEEK_SETTLE_MS] since the last seek, so scrubbing toward the end of a
     * track or skipping through a queue never fetches anything ahead.
     */
    private fun driveDirectWindow() {
        val exoPlayer = player ?: return
        checkSubstituteLength(exoPlayer)
        val audible = buildSet {
            exoPlayer.currentMediaItem?.mediaId?.let(::add)
            if (crossfade?.isTransitioning() == true) spare?.currentMediaItem?.mediaId?.let(::add)
        }
        if (DirectSourceGate.onPlaying(audible)) AudioCache.cancelDirect()
        if (!DirectSourceGate.isActive() || !exoPlayer.isPlaying) return
        if (SystemClock.elapsedRealtime() - lastSeekAt < SEEK_SETTLE_MS) return
        val current = exoPlayer.currentMediaItem ?: return
        val nextIndex = exoPlayer.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return
        val next = exoPlayer.getMediaItemAt(nextIndex)
        if (MusicOnlyPlayback.wants(next)) return
        val duration = exoPlayer.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return
        val boundary = crossfade?.plannedTransitionFor(current.mediaId) ?: duration
        val speed = exoPlayer.playbackParameters.speed.coerceAtLeast(MIN_WINDOW_SPEED)
        val remaining = ((boundary - exoPlayer.currentPosition) / speed).toLong()
        if (remaining > DirectSourceGate.WINDOW_MS) return
        if (!DirectSourceGate.openNext(next.mediaId)) return
        TrackLog.d(
            "BitChord",
            "direct window open: ${next.mediaId} with ${remaining}ms to the transition",
            about = next.mediaId,
        )
        val song = next.toSong()
        AudioCache.noteSongs(listOf(song))
        AudioCache.prefetchDirect(AudioCache.Upcoming(song.videoId, TrackMatcher.targetOf(song)))
    }

    /** Stops both rendition selection and byte read-ahead, and makes resume retry. */
    private fun cancelPrefetch() {
        preferredPrefetchRequest = null
        AudioCache.cancel()
    }

    /**
     * Feeds played-seconds to [PlaybackTracker]. The tracker can't read the
     * player itself — ExoPlayer is confined to this thread — and a history
     * entry with no watchtime behind it barely registers as a listen, so the
     * sampling has to come from here.
     */
    private fun reportProgress() {
        scope.launch {
            // Whether the last tick counted listening on a remote speaker: see below.
            var remoteSampling = false
            while (isActive) {
                // Re-read every tick rather than captured once: the session
                // moves between two players, and a sampler pinned to the one
                // that happened to be first would go on reporting a player that
                // has been silent since the last crossfade.
                val player = this@PlaybackService.player
                if (player != null && player.isPlaying) {
                    lastPositionSeconds = player.currentPosition / 1000
                    player.currentMediaItem?.mediaId?.let {
                        PlaybackTracker.onProgress(it, lastPositionSeconds)
                    }
                    // The device's own listening record — see [ListeningRecorder],
                    // which counts wall-clock time between ticks rather than
                    // reading the position. This loop is the only place in the app
                    // that ticks exactly while audio is coming out, which is what
                    // makes it the right place to count from.
                    player.currentMediaItem?.toSong()?.let {
                        ListeningRecorder.onSample(it, player.duration)
                    }
                    // Only two primitive preference values. Queue JSON is
                    // written from onTimelineChanged, never from this loop.
                    savePlaybackState(player)
                    // The renderer can settle on its format a moment after the
                    // track change, which no callback of ours follows up on.
                    publishNerdStats()
                    // The backstop for the second look. The callbacks that
                    // start it fire at moments a track may not be resolved
                    // yet — the resolve happens on the loader thread when the
                    // source is opened, which for a track skipped to directly
                    // is after its own transition has been and gone. Cheap to
                    // repeat: it returns immediately unless the track is
                    // pending and nothing is already looking.
                    lookForBetterCopy(player)
                } else if (speakers.active) {
                    // On a speaker (Cast, the watch) the phone's player is held paused on
                    // purpose and the receiver owns the clock, so the branch above never runs and
                    // none of that listening reached the listening record. The receiver's own
                    // isPlaying is the tick here; the phone's current item is the receiver's track
                    // (it follows the receiver), and the receiver knows the real length.
                    val playingRemotely = speakers.isPlaying
                    if (playingRemotely) {
                        player?.currentMediaItem?.toSong()?.let {
                            val length = speakers.durationMs.takeIf { d -> d != C.TIME_UNSET && d > 0 }
                                ?: (player?.duration ?: 0L)
                            ListeningRecorder.onSample(it, length)
                        }
                    } else if (remoteSampling) {
                        // Paused on the speaker: close the gap like a local pause does.
                        ListeningRecorder.onStopped()
                    }
                    remoteSampling = playingRemotely
                } else if (remoteSampling) {
                    remoteSampling = false
                    ListeningRecorder.onStopped()
                }
                delay(PROGRESS_SAMPLE_MS)
            }
        }
    }

    /**
     * Pause when the sleep timer runs out.
     *
     * `collectLatest` is what makes re-setting the timer work: the pending wait
     * is cancelled and restarted on the new deadline instead of both firing.
     */
    /**
     * Pauses through the session wrapper, so a sleep timer stops whichever
     * destination is actually sounding: the phone, Cast, or the watch.
     */
    private fun pauseActiveForSleep() {
        sleepPauseTarget(mediaSession?.player, player)?.pause()
    }

    private fun watchSleepTimer() {
        scope.launch {
            SleepTimer.deadline.collectLatest { deadline ->
                if (deadline == null) return@collectLatest
                // The player this timer turned down, if it did. Only that one
                // is turned back up: the crossfade owns both players' volume
                // the rest of the time, and resetting it whenever a timer is
                // cancelled or reset would cut into a fade it is running.
                var faded: ExoPlayer? = null
                try {
                    val fadeDurationMs = if (AppSettings.sleepTimerFadeOut.value) SleepTimer.FADE_OUT_DURATION_MS else 0L
                    val totalRemaining = deadline - SystemClock.elapsedRealtime()
                    val waitBeforeFade = (totalRemaining - fadeDurationMs).coerceAtLeast(0L)
                    if (waitBeforeFade > 0) delay(waitBeforeFade)

                    val remainingBeforeFade = deadline - SystemClock.elapsedRealtime()
                    if (fadeDurationMs > 0 && remainingBeforeFade > 0) {
                        val fadeStart = SystemClock.elapsedRealtime()
                        val actualDuration = remainingBeforeFade.coerceAtMost(fadeDurationMs)
                        while (true) {
                            val elapsed = SystemClock.elapsedRealtime() - fadeStart
                            val remaining = (actualDuration - elapsed).coerceAtLeast(0L)
                            player?.let {
                                it.volume = SleepTimer.calculateFadeVolume(remaining, actualDuration, true)
                                faded = it
                            }
                            if (elapsed >= actualDuration) break
                            delay(100L)
                        }
                    }

                    pauseActiveForSleep()
                    SleepTimer.cancel()
                } finally {
                    faded?.volume = 1f
                }
            }
        }
    }

    /**
     * Buffers as far ahead as a whole track rather than a rolling window.
     *
     * Media3's audio default stops loading at 13 buffer segments — around 830kB,
     * or 40 seconds of a 160kbps stream — and everything past that is fetched
     * only as playback consumes it. Since the data source writes through to
     * [AudioCache], how far ahead the player loads is also how much of the
     * track ends up on disk, and a seek past the buffered part is the one that
     * has to wait on the network.
     *
     * This matters for the track playback *starts* on. Everything after it is
     * on disk in full before it is reached, read ahead while it was still the
     * queued track — a first track has had no such chance.
     *
     * The byte ceiling is what governs; the duration is set past any song so
     * that it never becomes the binding constraint.
     *
     * Two further departures from the defaults, both about how long the
     * listener waits for sound:
     *
     *  - **Back buffer.** Media3 keeps nothing behind the playhead, so a seek
     *    *backwards* drops the buffer and reloads, while a seek forwards lands
     *    in samples already held. Half a minute of history closes that gap for
     *    the seek people actually make — nudging back a few seconds to catch a
     *    lyric — and it is deliberately no longer than that. The byte ceiling
     *    above counts *everything* the player holds, history included, so a
     *    back buffer wide enough to keep a whole track would spend the entire
     *    read-ahead budget on audio already heard: past the ceiling, loading
     *    stops, and since every second played moves a second from the front of
     *    the buffer to the back, the total never falls again and it never
     *    restarts. Read-ahead collapses and the track stalls every couple of
     *    seconds for the rest of its length. Seeking further back than this
     *    window is a disk read anyway, not a network one — [AudioCache] has
     *    written every byte already played.
     *  - **Thresholds to (re)start playback.** The defaults — 2.5s of audio
     *    before starting, 5s before resuming after a rebuffer — are sized for
     *    streaming video over a network that might stall again. Here the bytes
     *    are usually already on disk, so those seconds are spent waiting on a
     *    buffer that fills instantly and are simply dead air after a seek.
     *    Resuming is given more room than starting: a stall means the network
     *    is genuinely struggling, and coming back with a second of audio in
     *    hand only buys the next stall.
     */
    private fun farBufferingLoadControl() = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
            /* maxBufferMs = */ FAR_BUFFER_MS,
            /* bufferForPlaybackMs = */ START_PLAYBACK_MS,
            /* bufferForPlaybackAfterRebufferMs = */ RESUME_PLAYBACK_MS,
        )
        .setTargetBufferBytes(FAR_BUFFER_BYTES)
        .setBackBuffer(/* backBufferDurationMs = */ BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
        .build()

    /**
     * Renderers whose audio sink only skips silence worth skipping.
     *
     * Media3's stock threshold is 100ms, which eats the breaths, rests and
     * pre-chorus beats *inside* a song — the setting reads as "make the music
     * sound rushed" rather than "trim dead air". A second-long floor leaves
     * musical pauses alone and still collapses the run-in and run-out of a
     * track. Everything else about the chain stays default, so
     * `skipSilenceEnabled` keeps driving it as before.
     */
    private fun silenceSkippingRenderers(
        spatial: SpatialAudioProcessor,
        equalizer: EqualizerProcessor,
        transition: TransitionFilterProcessor,
        loudness: LoudnessProcessor,
        karaoke: KaraokeProcessor,
    ) = object : FfmpegFallbackRenderersFactory(this, needsAutoMixClock = { needsAutoMixAudioClock }) {
        init {
            // Do not force PCM_FLOAT onto an OEM speaker mixer merely because
            // the preference asks for it. The selected route must advertise
            // the format; otherwise Media3 uses its stable PCM16 path.
            //
            // Which way this cuts is worth stating, because it reads backwards:
            // float is what *preserves* a hi-res source rather than what
            // embellishes it, since it is the only AudioTrack encoding Media3
            // will open that carries a 24-bit sample intact.
            setEnableAudioFloatOutput(configuredFloatOutput)
            // c2.sec.flac.decoder produces one extra 232.2ms timestamp
            // advance per decoded buffer when Media3 requests float PCM.
            // Decode FLAC through the platform software codec on affected Samsung devices.
            setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val selector = if (mimeType == MimeTypes.AUDIO_FLAC) {
                    MediaCodecSelector.PREFER_SOFTWARE
                } else {
                    MediaCodecSelector.DEFAULT
                }
                val candidates = selector.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
                if (mimeType == MimeTypes.AUDIO_FLAC) {
                    candidates.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it.name) }
                } else {
                    candidates
                }
            }
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            val defaultSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                // Speed handled by the AudioTrack itself on a float-capable
                // route, rather than by Sonic. `DefaultAudioSink.configure`
                // appends `audioProcessorChain.getAudioProcessors()` — which is
                // where Sonic lives — only on its 16-bit branch; the float
                // branch gets the format converter and nothing else. With the
                // stock flag, changing speed on a float route therefore left
                // the audio playing at 1x while `getMediaDuration` went on
                // scaling, so the position clock drifted away from the sound.
                // AudioTrack's own playback params work on either branch.
                //
                // Silence skipping is in that same dropped chain and has no
                // such escape hatch; the equaliser screen says so, and the
                // equaliser itself is unaffected because it runs upstream in
                // [PrecisionAudioSink], not here.
                .setEnableAudioTrackPlaybackParams(
                    enableAudioTrackPlaybackParams || enableFloatOutput,
                )
                .setAudioProcessorChain(
                    DefaultAudioSink.DefaultAudioProcessorChain(
                        emptyArray<AudioProcessor>(),
                        SilenceSkippingAudioProcessor(
                            MIN_SILENCE_US,
                            SilenceSkippingAudioProcessor.DEFAULT_SILENCE_RETENTION_RATIO,
                            SilenceSkippingAudioProcessor.DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US,
                            SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
                            SilenceSkippingAudioProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL,
                        ),
                        SonicAudioProcessor(),
                    ),
                )
                .build()

            // Transition filtering last of the three: widening is a
            // property of the track, and a bass swap that ran before it
            // would have its own low end fed back in by the crossfeed —
            // or, once the equaliser is in the chain, by whatever the
            // listener's low band was set to. The equaliser sits between
            // them for the same reason: it belongs to the listener and
            // the whole session, while the transition filter belongs to
            // one handoff and has to have the last word on it.
            val dspChain = DspChain(spatial, equalizer, transition, loudness, karaoke)
            val precision = PrecisionAudioSink(
                delegate = defaultSink,
                dspChain = dspChain,
                enableFloatOutput = enableFloatOutput,
                preferredOutputEncodingProvider = { format -> resolvePreferredOutputEncoding(format) },
                // Which of the two sinks the listener can hear, told by the
                // role its transition filter currently holds — [activeFilter]
                // and [spareFilter] trade places at every handoff. Only the
                // audible one writes telemetry, so the idle player's reset
                // cannot publish "not exact" over the playing track's verdict.
                isAudible = { transition === activeFilter },
            )
            // In front of everything above: a track the bit-perfect output can
            // carry skips the DSP chain and Media3's sink altogether.
            return BitPerfectRoutingSink(precision, BitPerfectAudioSink(BitPerfectOutput.forContext(context), idleScheduler = AndroidIdleReleaseScheduler()))
        }
    }

    /**
     * Push current settings onto a player. Called for both: whichever one is
     * idle right now is the one the next transition will start a song on, so it
     * cannot be left on stale settings.
     */
    private fun applySettings(player: ExoPlayer) {
        player.skipSilenceEnabled = AppSettings.skipSilence.value
        player.setPlaybackSpeed(AppSettings.playbackSpeed.value)
        // Restore persisted shuffle and repeat states on startup. Assign both
        // values: Android can destroy and recreate the service while retaining
        // this process, so QueueShuffle's process-wide object may still hold
        // the previous service instance's value. Only assigning `true` made a
        // stale enabled state consume the first tap meant to enable Shuffle.
        QueueShuffle.setEnabled(AppSettings.shuffleEnabled.value)
        // ExoPlayer's own shuffle stays off: the app shuffles by reordering the
        // queue, and this mode would play that queue in a hidden random order.
        player.shuffleModeEnabled = false
        // The session reports the app's shuffle to controllers (see
        // SessionPlayer.getShuffleModeEnabled), and a controller predicting
        // Next walks the timeline's shuffle order. Unshuffled, that order is
        // the queue itself, which is what the app's shuffle plays.
        player.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount))
        player.repeatMode = AppSettings.repeatMode.value
    }

    /**
     * What the pipeline last reported, for when the live [Format] carries no
     * usable rate or channel count of its own. Guessing 48 kHz here is what made
     * a 176.4 kHz stream negotiate itself down, so the real last-known value is
     * worth reaching for before giving up.
     */
    private fun lastReportedSampleRateHz(): Int? {
        val status = AudioOutputStatus.current.value
        return NerdStats.current.value?.sampleRateHz?.takeIf { it > 0 }
            ?: status.actualSampleRateHz?.takeIf { it > 0 }
            ?: status.negotiationResult?.output?.sampleRateHz?.takeIf { it > 0 }
    }

    private fun lastReportedChannelCount(): Int? {
        val status = AudioOutputStatus.current.value
        return NerdStats.current.value?.channels?.takeIf { it > 0 }
            ?: status.negotiationResult?.output?.channelCount?.takeIf { it > 0 }
    }

    /**
     * Applies the user's USB-DAC preference through the public Android routing
     * API. This does not bypass the system USB driver: it intentionally lets
     * Android negotiate only formats the connected DAC actually advertises.
     */
    private fun applyOutputRoute() {
        val manager = audioManager ?: return
        val usb = preferredUsbDevice()
        val chosen = AudioRouting.infoFor(manager, AudioRouting.selectedId.value)
        val preferred = chosen ?: usb.takeIf { AppSettings.preferUsbDac.value }
        eachPlayer { it.setPreferredAudioDevice(preferred) }

        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)

        val format = currentAudioInputFormat
        val measured by lazy(LazyThreadSafetyMode.NONE) { format?.measure() }
        val sampleRate = format?.sampleRate?.takeIf { it > 0 }
            ?: measured?.sampleRateHz?.takeIf { it > 0 }
            ?: lastReportedSampleRateHz()
        val channels = format?.channelCount?.takeIf { it > 0 }
            ?: measured?.channels?.takeIf { it > 0 }
            ?: lastReportedChannelCount()
            ?: 2
        val directSupport = if (sampleRate != null) {
            DirectAudioProbe.probeDirectSupport(
                audioManager = manager,
                sampleRateHz = sampleRate,
                channelCount = channels,
                activeDevice = activeDevice,
            )
        } else {
            DirectAudioProbe.DirectSupport.NONE
        }
        val btTelemetry = if (routeKind == AudioRouting.Kind.BLUETOOTH) bluetoothTracker.telemetry.value else null

        AudioOutputStatus.publish(
            manager = manager,
            requestedPcmMode = AppSettings.outputPcmMode.value,
            preferred = activeDevice,
            floatEnabled = shouldEnableFloatOutput(),
            routeKind = routeKind,
            directSupport = directSupport,
            bluetoothTelemetry = btTelemetry,
            systemMixerRateHz = if (routeKind == AudioRouting.Kind.USB) 48000 else null,
        )

        if (format != null) {
            resolvePreferredOutputEncoding(format)
        }
    }

    private fun resolvePreferredOutputEncoding(format: Format): PcmEncoding? {
        val manager = audioManager ?: return null
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)

        if (routeKind == AudioRouting.Kind.PHONE) {
            return PcmEncoding.PCM_16BIT
        }

        val inputFormat = currentAudioInputFormat ?: format
        val measuredFormat = format.measure()
        val measuredInput by lazy(LazyThreadSafetyMode.NONE) {
            if (inputFormat === format) measuredFormat else inputFormat.measure()
        }

        // No rate from the stream and none ever reported means nothing is known
        // yet: negotiating against a guessed rate would publish that guess as
        // fact. Leave the encoding to the sink's own fallback instead.
        val sampleRate = format.sampleRate.takeIf { it > 0 }
            ?: inputFormat.sampleRate.takeIf { it > 0 }
            ?: measuredFormat.sampleRateHz?.takeIf { it > 0 }
            ?: measuredInput.sampleRateHz?.takeIf { it > 0 }
            ?: lastReportedSampleRateHz()
            ?: return null

        val channels = format.channelCount.takeIf { it > 0 }
            ?: inputFormat.channelCount.takeIf { it > 0 }
            ?: measuredFormat.channels?.takeIf { it > 0 }
            ?: measuredInput.channels?.takeIf { it > 0 }
            ?: lastReportedChannelCount()
            ?: 2
        val bitDepth = measuredFormat.bitDepth
            ?: measuredInput.bitDepth
            ?: NerdStats.current.value?.bitDepth ?: when (inputFormat.pcmEncoding) {
            C.ENCODING_PCM_32BIT -> 32
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_FLOAT -> 32
            else -> when (format.pcmEncoding) {
                C.ENCODING_PCM_32BIT -> 32
                C.ENCODING_PCM_24BIT -> 24
                C.ENCODING_PCM_FLOAT -> 32
                else -> 16
            }
        }

        val sourceEncoding = if (inputFormat.sampleMimeType != null && inputFormat.sampleMimeType != "audio/raw") {
            inputFormat.sampleMimeType!!
        } else {
            format.sampleMimeType ?: "audio/raw"
        }

        val source = SourceDescriptor(
            encoding = sourceEncoding,
            sampleRateHz = sampleRate,
            channelCount = channels,
            bitDepth = bitDepth,
        )

        val directSupport = DirectAudioProbe.probeDirectSupport(
            audioManager = manager,
            sampleRateHz = sampleRate,
            channelCount = channels,
            activeDevice = activeDevice,
        )
        val btTelemetry = if (routeKind == AudioRouting.Kind.BLUETOOTH) bluetoothTracker.telemetry.value else null

        val advertisedEncodings = activeDevice?.encodings?.toList() ?: emptyList()
        val advertisedSampleRates = activeDevice?.sampleRates?.toList() ?: emptyList()

        val negotiation = OutputNegotiator.negotiate(
            source = source,
            decoderName = AudioOutputStatus.current.value.decoderName,
            sampleRateHz = sampleRate,
            channelCount = channels,
            routeKind = routeKind,
            deviceName = activeDevice?.productName?.toString()?.ifBlank { null } ?: "System default",
            advertisedEncodings = advertisedEncodings,
            advertisedSampleRates = advertisedSampleRates,
            requestedMode = AppSettings.outputPcmMode.value,
            directSupport = directSupport,
            bluetoothTelemetry = btTelemetry,
            delegateSupportsFloat = shouldEnableFloatOutput(),
            // Never, on any route. `DefaultAudioSink.configure` inserts either
            // `ToFloatPcmAudioProcessor` or `ToInt16PcmAudioProcessor` for every
            // linear-PCM input encoding, so there is no packed-24-bit AudioTrack
            // to be had through it however loudly the device advertises one.
            // Claiming otherwise here selected a 24-bit path that Media3 then
            // silently re-converted, costing an extra quantization and leaving
            // this readout naming a bit depth that was never written.
            delegateSupportsPcm24 = false,
            knownSystemMixerRateHz = if (routeKind == AudioRouting.Kind.USB) 48000 else null,
        )

        AudioOutputStatus.publishNegotiation(negotiation)

        return negotiation.output.encoding
    }

    private fun requestOutputReconfiguration(rebuild: Boolean = false) {
        outputReconfigureJob?.cancel()
        outputReconfigureJob = scope.launch {
            // Replacing two renderers during a blend would cut one half of it.
            // Wait for the short transition to settle, then swap the engine.
            while (crossfade?.isTransitioning() == true) delay(50)
            val requestedFloat = shouldEnableFloatOutput()
            if (requestedFloat == configuredFloatOutput && !rebuild) {
                applyOutputRoute()
            } else {
                rebuildPlayersForOutput(requestedFloat)
            }
        }
    }

    /**
     * Rebuilds Media3's immutable AudioSink configuration without restarting
     * the app or service. Queue, item, position and play state are transferred
     * to the replacement player; the old AudioTrack is released only after the
     * MediaSession points at the new one.
     */
    private fun rebuildPlayersForOutput(enableFloat: Boolean) {
        val oldActive = player ?: return
        val oldSpare = spare ?: return
        val items = List(oldActive.mediaItemCount) { oldActive.getMediaItemAt(it) }
        val index = oldActive.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: 0
        val position = oldActive.currentPosition.coerceAtLeast(0L)
        val playWhenReady = oldActive.playWhenReady
        val repeatMode = oldActive.repeatMode

        oldActive.playWhenReady = false
        crossfade?.release()
        oldActive.removeListener(playbackListener)
        oldActive.removeAnalyticsListener(formatListener)

        configuredFloatOutput = enableFloat
        activeFilter = transitionFilterA
        spareFilter = transitionFilterB
        val newActive = buildPlayer(
            spatialAudioProcessorA,
            equalizerProcessorA,
            transitionFilterA,
            loudnessA,
            karaokeA,
            ownsSession = true,
        )
        val newSpare = buildPlayer(
            spatialAudioProcessorB,
            equalizerProcessorB,
            transitionFilterB,
            loudnessB,
            karaokeB,
            ownsSession = false,
        )
        player = newActive
        spare = newSpare
        newSpare.audioSessionId = newActive.audioSessionId
        AppSettings.audioSessionId.value = newActive.audioSessionId
        applySettings(newActive)
        applySettings(newSpare)
        newActive.repeatMode = repeatMode
        applyEqualizer()
        applySpatialAudioEnabled()
        if (items.isNotEmpty()) {
            newActive.setMediaItems(items, index.coerceIn(items.indices), position)
            // By hand, because the listener is attached below this: the
            // transition `setMediaItems` fires lands before anything is
            // listening, so the ordinary setup path in [onTrackBecameCurrent]
            // never runs for the track the rebuild resumes on.
            setupLoudness(items.getOrNull(index.coerceIn(items.indices))?.mediaId)
        }
        newActive.addListener(playbackListener)
        newActive.addAnalyticsListener(formatListener)

        val newCrossfade = createCrossfadeController()
        crossfade = newCrossfade
        newCrossfade.start()
        switchSessionPlayer(newActive, newCrossfade)
        applyOutputRoute()
        if (items.isNotEmpty()) newActive.prepare()
        // Retire both old focus owners before the new one starts playing.
        retireThenStart(oldActive, oldSpare, newActive, playWhenReady)
        TrackLog.i(
            "AUDIO_OUT",
            "live output switch: ${if (enableFloat) "PCM_FLOAT" else "PCM_16BIT"}",
            about = newActive.currentMediaItem?.mediaId,
        )
    }

    private fun preferredUsbDevice(): AudioDeviceInfo? = audioManager
        ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        ?.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }

    private fun resolveActiveOutputDevice(): AudioDeviceInfo? {
        val manager = audioManager ?: return null
        val infos = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        val chosen = AudioRouting.infoFor(manager, AudioRouting.selectedId.value)
        val preferred = chosen ?: preferredUsbDevice().takeIf { AppSettings.preferUsbDac.value }
        return preferred ?: AudioRouting.activeOf(infos, null)
    }

    private fun resolveActiveRouteKind(device: AudioDeviceInfo?): AudioRouting.Kind {
        if (device == null) return AudioRouting.Kind.PHONE
        return AudioRouting.kindOf(device.type) ?: AudioRouting.Kind.PHONE
    }

    private fun shouldEnableFloatOutput(): Boolean {
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)
        val advertisesFloat = activeDevice?.encodings?.contains(AudioFormat.ENCODING_PCM_FLOAT) == true
        val directFloatSupported = audioManager?.let { mgr ->
            DirectAudioProbe.probeDirectSupport(mgr, 48000, 2, activeDevice).supportsFloat
        } ?: false
        // Worth knowing which way this cuts for a hi-res stream: with float
        // off, Media3 downconverts *every* input encoding to 16-bit, because
        // float and 16-bit are the only two linear-PCM tracks its sink can
        // open. Float is what carries a 24-bit sample to the hardware intact,
        // so "32-bit float" in Output precision is the setting that preserves
        // a hi-res source, not the one that embellishes it.
        return AudioOutputPolicy.shouldUseFloatOutput(
            requestedMode = AppSettings.outputPcmMode.value,
            routeKind = routeKind,
            advertisesPcmFloat = advertisesFloat || directFloatSupported,
            bluetoothCodecBitDepth = bluetoothCodecBitDepth(routeKind),
        )
    }

    /** The negotiated A2DP bit depth, only when Android actually reported it. */
    private fun bluetoothCodecBitDepth(routeKind: AudioRouting.Kind): Int? {
        if (routeKind != AudioRouting.Kind.BLUETOOTH) return null
        val telemetry = bluetoothTracker.telemetry.value
        return telemetry.bitDepth.takeIf { telemetry.isConnected && telemetry.isAuthoritative }
    }

    /** Runs [body] against both players, in whichever roles they currently hold. */
    private inline fun eachPlayer(body: (ExoPlayer) -> Unit) {
        player?.let(body)
        spare?.let(body)
    }

    private fun observeSettings() {
        scope.launch {
            AutoMixVisualFeed.state.map { it?.phase == AutoMixVisualPhase.ARMED }.distinctUntilChanged().collect {
                // The end-of-item arm can outlive playWhenReady, but not a cancelled arm.
                player?.takeUnless { it.playWhenReady }?.let(::refreshNextArtwork)
            }
        }
        scope.launch {
            AppSettings.remoteArtworkScope.collect { player?.let(::refreshNextArtwork) }
        }
        scope.launch {
            AppSettings.autoMixArtwork.collect {
                if (autoMixArtworkGeneration?.let { !canPrepareAutoMixCanvas(it) } == true) {
                    autoMixArtworkJob?.cancel()
                    autoMixArtworkGeneration = null
                }
                discardBlockedAutoMixAmbient { allowsAutoMixArtwork(it) }
            }
        }
        scope.launch {
            AppSettings.smartFadeEnabled.collect { enabled ->
                if (!enabled) crossfade?.cancelAutoMixVisual()
            }
        }
        scope.launch {
            // The watch keeps its own copy of the switch from the now-playing
            // item, so push a fresh one when it changes rather than waiting
            // for the next track or pause.
            AppSettings.hapticFeedbackEnabled.drop(1).collect { publishWidgetState() }
        }
        scope.launch {
            AppSettings.skipSilence.collect { on -> eachPlayer { it.skipSilenceEnabled = on } }
        }
        scope.launch {
            // The queue as it stands is re-judged at once, rather than at the
            // next track, and read-ahead may have been warming a video.
            AppSettings.preferMusicOnly.drop(1).collect {
                MusicOnlyPlayback.reset()
                cancelPrefetch()
                player?.let { live ->
                    convertVideosAround(live)
                    if (live.isPlaying) prefetchAround(live)
                }
            }
        }
        scope.launch {
            AppSettings.preferUsbDac.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AudioRouting.selectedId.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AppSettings.outputPcmMode.drop(1).collect { requestOutputReconfiguration() }
        }
        // Direct USB needs Android's permission to the DAC, asked for when the
        // mode is chosen and again whenever a DAC is attached; an answer, an
        // attach or a detach all send the playing track back to be re-routed.
        UsbDirectDevices.init(this)
        BitPerfectOutput.watch(this)
        scope.launch {
            var available = false
            DacVolume.level.collect { level ->
                val now = level != null
                activeSessionPlayer?.onDacVolumeChanged(routeChanged = now != available)
                available = now
            }
        }
        UsbDirectDevices.onChanged = {
            BitPerfectOutput.refreshReady(this)
            scope.launch {
                if (AppSettings.bitPerfectMode.value == BitPerfectMode.USB_DIRECT) {
                    UsbDirectDevices.requestPermission(this@PlaybackService)
                    requestOutputReconfiguration(rebuild = true)
                }
            }
        }
        scope.launch {
            // The sinks decide per format, so the playing track only moves on
            // or off the exclusive output when its sink is configured again.
            AppSettings.bitPerfectMode.collect { mode ->
                BitPerfectOutput.refreshReady(this@PlaybackService)
                if (mode == BitPerfectMode.USB_DIRECT) UsbDirectDevices.requestPermission(this@PlaybackService)
            }
        }
        scope.launch {
            AppSettings.bitPerfectMode.drop(1).collect { requestOutputReconfiguration(rebuild = true) }
        }
        scope.launch {
            AppSettings.usbAllowFixedVolume.drop(1).collect {
                if (AppSettings.bitPerfectMode.value == BitPerfectMode.USB_DIRECT) {
                    requestOutputReconfiguration(rebuild = true)
                }
            }
        }
        scope.launch {
            AppSettings.convertForLimitedDac.drop(1).collect {
                if (AppSettings.bitPerfectMode.value != BitPerfectMode.OFF) {
                    requestOutputReconfiguration(rebuild = true)
                }
            }
        }
        scope.launch {
            // Not applied to a player mid-transition: [CrossfadeController]
            // stacks a beatmatch stretch on top of this setting, and writing the
            // raw value over it would drop the incoming track back to its own
            // tempo halfway through a blend. The controller re-reads the setting
            // when it restores the rate, so the change still lands.
            AppSettings.playbackSpeed.collect { speed ->
                if (crossfade?.isTransitioning() == true) return@collect
                crossfade?.applyPlaybackSpeed(speed) ?: eachPlayer { it.setPlaybackSpeed(speed) }
            }
        }
        scope.launch {
            lyricsSettingChanges(
                AppSettings.syncedLyrics,
                AppSettings.lyricsSources,
                AppSettings.lyricsSourceOrder,
                AppSettings.prioritizeSyllableSync,
            ).collect {
                loadLyricsForCurrentTrack()
            }
        }
        scope.launch {
            AppSettings.spatialAudio.collect { applySpatialAudioEnabled() }
        }
        scope.launch {
            // Turning the setting on starts a copy of what is playing now;
            // turning it off cancels one being filled, and leaves a copy the
            // player has already moved onto alone until the track ends.
            AppSettings.smartTrackBuffering.collect { on ->
                if (on) maybeStartSmartBuffer() else stopSmartBuffer()
            }
        }
        scope.launch {
            AppSettings.loudnessNormalization.collect {
                setupLoudness(player?.currentMediaItem?.mediaId)
            }
        }
        scope.launch {
            // Same route the player's output caption reads, so "on speaker"
            // means the same thing here as there.
            combine(
                AppSettings.loudnessOffOnSpeaker,
                AudioOutputStatus.current.map { it.routeKind == AudioRouting.Kind.PHONE }.distinctUntilChanged(),
            ) { off, onSpeaker -> off && onSpeaker }
                .distinctUntilChanged()
                .drop(1)
                .collect { setupLoudness(player?.currentMediaItem?.mediaId) }
        }
        scope.launch {
            // Explicit <Any, _>: these flows have mixed element types, and
            // letting the reified vararg combine() infer T lands on an
            // intersection type. Nothing is read out of the array — the
            // equaliser reads the settings it wants directly — because seven
            // sources of one curve is seven chances to destructure them in the
            // wrong order.
            combine<Any, Unit>(
                AppSettings.equalizerEnabled,
                AppSettings.equalizerMode,
                AppSettings.equalizerToneX,
                AppSettings.equalizerToneY,
                AppSettings.equalizerFocused,
                AppSettings.equalizerBalance,
                AppSettings.equalizerBands,
            ) { }.collect { applyEqualizer() }
        }
    }

    /**
     * Renders the equaliser settings into a curve and hands it to both
     * processors.
     *
     * Both, and not just the audible one, for the reason [applySettings] gives:
     * the idle player is the one the next transition starts a song on, and a
     * blend whose two halves were equalised differently would sweep the curve in
     * over the crossfade.
     *
     * The curve is built here rather than in the processor because working out
     * the make-up attenuation walks the whole response ([EqCurve]), and the
     * audio thread is the one place that must not do that.
     */
    private fun applyEqualizer() {
        val enabled = AppSettings.equalizerEnabled.value
        val curve = when (AppSettings.equalizerMode.value) {
            EqualizerMode.DYNAMIC -> toneCurve(
                x = AppSettings.equalizerToneX.value,
                y = AppSettings.equalizerToneY.value,
                focused = AppSettings.equalizerFocused.value,
            )
            EqualizerMode.MANUAL -> manualCurve(AppSettings.equalizerBands.value)
        }
        val balance = AppSettings.equalizerBalance.value
        equalizerProcessorA.setTuning(enabled, curve, balance)
        equalizerProcessorB.setTuning(enabled, curve, balance)
    }

    /**
     * The effective spatial-audio state: the user's toggle, unless the
     * active player's decoder is currently on a Dolby Atmos (E-AC-3 JOC)
     * stream, in which case it's forced off. [activeTrackIsDolbyAtmos] only
     * ever describes the active player — see [formatListener] — so both
     * processors are kept in lockstep rather than tracking a role swap.
     */
    private fun applySpatialAudioEnabled() {
        val enabled = AppSettings.spatialAudio.value && !activeTrackIsDolbyAtmos
        spatialAudioProcessorA.enabled = enabled
        spatialAudioProcessorB.enabled = enabled
    }

    /**
     * The linear gain [LoudnessProcessor] applies to [mediaId]: YouTube's own
     * normalization figure — see
     * [com.music.bitchord.data.innertube.StreamResolver.loudnessDbFor] —
     * bounded the way the platform effect this replaced was, or exactly 1 when
     * nothing is known yet or the setting is off.
     *
     * Called on the audio thread, so it only reads things that are safe there:
     * a StateFlow value and a ConcurrentHashMap.
     *
     * A track substituted to JioSaavn or an addon still carries a figure here
     * as long as it was queued from YouTube, because [StreamResolver] resolves
     * the YouTube stream alongside the substitute lookup rather than only when
     * one fails — see [StreamResolver.loudnessDbFor]'s own doc.
     */
    private fun loudnessGainFor(mediaId: String): Float = loudnessGainMb(mediaId)
        ?.let { 10.0.pow(it / 2000.0).toFloat() }
        ?: 1f

    private fun loudnessGainMb(mediaId: String?): Int? {
        if (!AppSettings.loudnessNormalization.value) return null
        if (AppSettings.loudnessOffOnSpeaker.value &&
            AudioOutputStatus.current.value.routeKind == AudioRouting.Kind.PHONE
        ) return null
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return null
        val loudnessDb = StreamResolver.loudnessDbFor(id) ?: return null
        return (-loudnessDb * 100.0).roundToInt().coerceIn(MIN_LOUDNESS_GAIN_MB, MAX_LOUDNESS_GAIN_MB)
    }

    /**
     * Points the session player's loudness stage at [mediaId] and the track
     * queued after it, and publishes the figure for the pipeline readout.
     *
     * Only the session player's: the spare is pointed at its own track when a
     * transition arms it — see [CrossfadeController]'s `onArmIncoming` — which
     * is the whole point of the stage being per player.
     */
    private fun setupLoudness(mediaId: String?) {
        val exoPlayer = player ?: return
        activeLoudness().track(mediaId, nextMediaIdOf(exoPlayer))
        publishLoudnessFor(mediaId)
    }

    /** The track [exoPlayer] will move onto gaplessly, if any. */
    private fun nextMediaIdOf(exoPlayer: ExoPlayer): String? {
        val next = exoPlayer.nextMediaItemIndex
        if (next == C.INDEX_UNSET || next !in 0 until exoPlayer.mediaItemCount) return null
        return exoPlayer.getMediaItemAt(next).mediaId
    }

    private fun publishLoudnessFor(mediaId: String?) {
        val gainMb = loudnessGainMb(mediaId)
        val lufs = mediaId?.takeIf { it.isNotBlank() }?.let(StreamResolver::loudnessDbFor)
        if (gainMb == null || lufs == null) {
            AudioOutputStatus.publishLoudness(gainDb = null, lufs = null)
        } else {
            AudioOutputStatus.publishLoudness(gainDb = gainMb / 100f, lufs = lufs.toFloat())
        }
    }

    /**
     * One re-read of the readout, a few seconds after a transition, for the
     * track whose YouTube figure had not resolved yet when [setupLoudness]
     * first ran — the substitute lookup that wins the race for a JioSaavn or
     * addon track is often quicker than the YouTube walk running alongside it.
     *
     * Only the readout: the gain itself is read lazily by [LoudnessProcessor]
     * and glides in on its own the moment the figure lands.
     */
    private fun scheduleLoudnessRetry(mediaId: String?) {
        loudnessRetryJob?.cancel()
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return
        if (StreamResolver.loudnessDbFor(id) != null) return
        loudnessRetryJob = scope.launch {
            delay(LOUDNESS_RETRY_MS)
            if (player?.currentMediaItem?.mediaId == id) publishLoudnessFor(id)
        }
    }

    private fun observeScrobbling() {
        // Keep the manager alive while its timing settings change, so updating
        // a preference does not cancel the current track's scrobble timer.
        scope.launch {
            // Explicit <Any, _>: these flows have mixed element types, and letting
            // the reified vararg combine() infer T lands on an intersection type.
            combine<Any, ScrobblingSnapshot>(
                AppSettings.lastfmEnabled,
                AppSettings.lastfmScrobbleEnabled,
                AppSettings.lastfmNowPlaying,
                AppSettings.lastfmPrimaryArtistOnly,
                AppSettings.lastfmSessionKey,
                AppSettings.lastfmApiKey,
                AppSettings.lastfmSecret,
                AppSettings.lastfmEndpoint,
                AppSettings.scrobbleMinDuration,
                AppSettings.scrobbleDelayPercent,
                AppSettings.scrobbleDelaySeconds,
            ) { values ->
                ScrobblingSnapshot(
                    lastfmEnabled = values[0] as Boolean,
                    scrobbleEnabled = values[1] as Boolean,
                    nowPlaying = values[2] as Boolean,
                    primaryArtistOnly = values[3] as Boolean,
                    sessionKey = values[4] as String,
                    apiKey = values[5] as String,
                    secret = values[6] as String,
                    endpoint = values[7] as String,
                    minDuration = values[8] as Int,
                    delayPercent = values[9] as Float,
                    delaySeconds = values[10] as Int,
                )
            }.collectLatest { snapshot ->
                val shouldEnable = AppSettings.scrobblingAvailable &&
                    snapshot.lastfmEnabled &&
                    snapshot.scrobbleEnabled &&
                    snapshot.sessionKey.isNotBlank() &&
                    snapshot.apiKey.isNotBlank() &&
                    snapshot.secret.isNotBlank()

                if (!shouldEnable) {
                    scrobbleManager?.destroy()
                    scrobbleManager = null
                    return@collectLatest
                }

                LastFM.configure(
                    endpoint = snapshot.endpoint.ifBlank { LastFM.DEFAULT_API_ENDPOINT },
                    apiKey = snapshot.apiKey,
                    secret = snapshot.secret,
                    sessionKey = snapshot.sessionKey,
                )
                val manager = scrobbleManager ?: ScrobbleManager(scope).also {
                    scrobbleManager = it
                }
                manager.minSongDuration = snapshot.minDuration
                manager.scrobbleDelayPercent = snapshot.delayPercent
                manager.scrobbleDelaySeconds = snapshot.delaySeconds
                manager.useNowPlaying = snapshot.nowPlaying
                manager.usePrimaryArtistOnly = snapshot.primaryArtistOnly

                player?.let { exoPlayer ->
                    if (exoPlayer.isPlaying) {
                        manager.onPlayerStateChanged(
                            isPlaying = true,
                            song = exoPlayer.currentMediaItem?.toSong(),
                            durationMs = exoPlayer.duration.takeIf { it > 0 },
                        )
                    }
                }
            }
        }
    }

    private data class ScrobblingSnapshot(
        val lastfmEnabled: Boolean,
        val scrobbleEnabled: Boolean,
        val nowPlaying: Boolean,
        val primaryArtistOnly: Boolean,
        val sessionKey: String,
        val apiKey: String,
        val secret: String,
        val endpoint: String,
        val minDuration: Int,
        val delayPercent: Float,
        val delaySeconds: Int,
    )

    // ---- Discord Rich Presence -------------------------------------------------

    /**
     * Keeps the gateway connection in step with the settings that decide whether
     * there should be one, and re-pushes the presence when the settings that
     * decide what it *says* change.
     *
     * Two collectors rather than one because the two do different work. The
     * account and the master switch can only be honoured by building or tearing
     * down a connection; everything else is a field in a payload that can be
     * re-sent over the connection already open. Combining them would reconnect
     * the socket every time the user typed a character into a button label.
     */
    private fun observeDiscord() {
        scope.launch {
            combine(
                AppSettings.discordToken,
                AppSettings.discordRpcEnabled,
            ) { token, enabled -> token.takeIf { enabled && it.isNotBlank() } }
                .distinctUntilChanged()
                .collectLatest { token ->
                    // Torn down before anything is built, so switching accounts
                    // can't leave the old one's socket up publishing under a
                    // profile the user has just disconnected.
                    discordUpdateJob?.cancel()
                    discordRpc?.let { rpc ->
                        val wasUp = discordPresenceUp
                        discordPresenceUp = false
                        // On IO, not on this collector's main thread: the
                        // teardown closes a socket, and closing one gracefully
                        // — which is what flushes the presence-clear queued on
                        // the line above — blocks until the frame is away.
                        //
                        // Bounded, and that is the point rather than a
                        // precaution. This runs on the way to *replacing*
                        // [discordRpc], so for as long as it takes the field is
                        // null and the feature is off: a teardown that hung —
                        // which one waiting on an unreachable socket did — read
                        // to the user as a switch that had stopped working
                        // altogether until the app was restarted.
                        withContext(Dispatchers.IO + NonCancellable) {
                            withTimeoutOrNull(DISCORD_TEARDOWN_TIMEOUT_MS) {
                                if (wasUp) runCatching { rpc.close() }
                            }
                            runCatching { rpc.closeRPC() }
                        }
                    }
                    discordRpc = null

                    if (token == null) return@collectLatest
                    // The user agent asks the WebView provider the first time.
                    withContext(Dispatchers.IO) { com.music.bitchord.data.discord.SuperProperties.userAgent }
                    discordRpc = DiscordRPC(this@PlaybackService, token)
                    // A presence that only appeared at the next track change
                    // would make turning the switch on look like it had done
                    // nothing for the length of a song.
                    player?.takeIf { it.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // The card's own contents, plus the playback rate — which is not
        // cosmetic here: the timestamps are wall-clock instants with the rate
        // divided out, so a change to it invalidates a presence already up.
        scope.launch {
            // Explicit <Any, _> for the same reason as [observeScrobbling]:
            // mixed element types, and the reified vararg combine() otherwise
            // infers an intersection type. Compared as a list rather than a
            // joined string so two different settings can't stringify alike.
            combine<Any, List<Any>>(
                AppSettings.discordUseDetails,
                AppSettings.discordStatus,
                AppSettings.discordActivityType,
                AppSettings.discordActivityName,
                AppSettings.discordButton1Text,
                AppSettings.discordButton1Visible,
                AppSettings.discordButton2Text,
                AppSettings.discordButton2Visible,
                AppSettings.playbackSpeed,
            ) { it.toList() }
                .distinctUntilChanged()
                // Dropped so the collector's first emission — which arrives at
                // startup, before anything is playing — isn't treated as a
                // change the user made.
                .drop(1)
                .collect {
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // The first track push usually happens before Media3 has configured
        // its decoder, so measured quality arrives just afterwards. Re-send
        // only when the rendered premium line changes; the periodic stats
        // sampler creates fresh snapshots, but must not generate a Discord
        // network update every time when their visible values are identical.
        scope.launch {
            combine(
                NerdStats.current,
                AppSettings.discordShowAudioQuality,
            ) { stats, enabled ->
                discordAudioQualityLine(stats).takeIf { enabled }
            }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // A network coming back, which is the other half of surviving a spell in
        // the background: the gateway heals itself, but its retry backoff climbs
        // to a minute, and a listener who walked back into Wi-Fi shouldn't watch
        // a blank profile for that long. Nudging it here collapses the wait.
        //
        // [AppSettings.meteredConnection] is null only while there is no active
        // network, so null -> non-null is exactly "we are online again". A
        // metered/unmetered flip is worth acting on too: the socket does not
        // survive a transport handover, and the old one may not have noticed yet.
        scope.launch {
            AppSettings.meteredConnection
                .drop(1)
                .collect { metered ->
                    if (metered == null) return@collect
                    val rpc = discordRpc ?: return@collect
                    withContext(Dispatchers.IO) { runCatching { rpc.wakeUp() } }
                    // Re-pushed rather than left to the gateway's own replay,
                    // because a handover can strand the socket in a state where
                    // it believes it is still connected: the push is what makes
                    // it prove otherwise.
                    if (discordPresenceUp) {
                        player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                    }
                }
        }
    }

    /**
     * Publishes the track [exoPlayer] is on as the user's Discord presence.
     *
     * A no-op with no connection, which is the ordinary case — most people will
     * never connect an account, and this is called from the middle of every
     * track change.
     */
    private fun pushDiscordPresence(exoPlayer: ExoPlayer) {
        val rpc = discordRpc ?: return
        val song = exoPlayer.currentMediaItem?.toSong() ?: return
        // Read on the main thread, before the push is handed to IO: by the time
        // a coroutine gets to run, the queue may have moved on, and ExoPlayer's
        // state is only legal to read from the thread it was built on.
        val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val durationMs = exoPlayer.duration.takeIf { it > 0 } ?: 0L
        // The listener's own rate, not the player's instantaneous one.
        //
        // This is called from the middle of a track change, which is exactly
        // when [CrossfadeController] has a beatmatch stretch stacked on the
        // incoming player — so the player reads back 1.06x for the couple of
        // seconds the blend lasts. Discord only hears about a track when it
        // changes, so that transient rate got stamped into the title as
        // "Song [1.06x]" and stayed there for the rest of the song, over a
        // track that had already been put back on the listener's own tempo.
        // The setting is what the track plays at for all but the handoff, so
        // it is both the honest tag and the right divisor for the countdown.
        val speed = AppSettings.playbackSpeed.value
        val audioQuality = discordAudioQualityLine(NerdStats.current.value)
            .takeIf { AppSettings.discordShowAudioQuality.value }

        discordUpdateJob?.cancel()
        discordPresenceUp = true
        discordUpdateJob = scope.launch(Dispatchers.IO) {
            rpc.updateSong(
                song = song,
                currentPlaybackTimeMillis = positionMs,
                durationMillis = durationMs,
                playbackSpeed = speed,
                useDetails = AppSettings.discordUseDetails.value,
                status = AppSettings.discordStatus.value,
                button1Text = AppSettings.discordButton1Text.value,
                button1Visible = AppSettings.discordButton1Visible.value,
                button2Text = AppSettings.discordButton2Text.value,
                button2Visible = AppSettings.discordButton2Visible.value,
                activityType = AppSettings.discordActivityType.value,
                activityName = AppSettings.discordActivityName.value,
                audioQuality = audioQuality,
            ).onFailure {
                TrackLog.d("BitChord", "Discord presence failed: ${it.message}", about = song.videoId)
            }
        }
    }

    /**
     * Takes the presence down but leaves the socket up, so resuming doesn't pay
     * for a reconnect. Discord clears the card on an activity-less presence.
     */
    private fun clearDiscordPresence() {
        val rpc = discordRpc ?: return
        if (!discordPresenceUp) return
        discordPresenceUp = false
        discordUpdateJob?.cancel()
        discordUpdateJob = scope.launch(Dispatchers.IO) {
            runCatching { rpc.close() }
        }
    }

    /**
     * Submits a finished ListenBrainz listen, but only if the service is
     * actually scrobbling — the settings are read at call time so the helper
     * stays a no-op whenever ListenBrainz is switched off.
     */
    private fun submitListenBrainzFinished(song: Song, startMs: Long, durationMs: Long?) {
        val lbEnabled = AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
        val lbToken = AppSettings.listenBrainzToken.value
        if (!lbEnabled || lbToken.isBlank()) return
        val endMs = System.currentTimeMillis()
        scope.launch {
            // Queued first, sent second: the listen survives the process now.
            ScrobbleRetry.submitListenBrainz(
                song = song,
                startMs = startMs,
                endMs = endMs,
                durationMs = durationMs,
                primaryArtistOnly = AppSettings.listenBrainzPrimaryArtistOnly.value,
            )
        }
    }

    /** Sends a ListenBrainz "now playing" update for the current track. */
    private fun submitListenBrainzPlayingNow(song: Song, positionMs: Long, durationMs: Long?) {
        val lbEnabled = AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
        val lbToken = AppSettings.listenBrainzToken.value
        if (!lbEnabled || lbToken.isBlank()) return
        scope.launch {
            ListenBrainzManager.submitPlayingNow(lbToken, song, positionMs, durationMs, AppSettings.listenBrainzPrimaryArtistOnly.value)
        }
    }

    /**
     * Queues a finished Resonance listen, but only if the service is actually
     * scrobbling to a fully configured server — the settings are read at call
     * time so the helper stays a no-op whenever Resonance is switched off or
     * its server, username or API key is missing.
     */
    private fun submitResonanceFinished(song: Song, startMs: Long, durationMs: Long?) {
        if (!isResonanceScrobbling()) return
        val endMs = System.currentTimeMillis()
        scope.launch {
            // Queued first, sent second: the listen survives the process now.
            ScrobbleRetry.submitResonance(
                song = song,
                startMs = startMs,
                endMs = endMs,
                durationMs = durationMs,
                primaryArtistOnly = AppSettings.resonancePrimaryArtistOnly.value,
            )
        }
    }

    /** Sends a Resonance "now playing" update for the current track. */
    private fun submitResonancePlayingNow(song: Song, positionMs: Long, durationMs: Long?) {
        if (!isResonanceScrobbling()) return
        val server = AppSettings.resonanceServer.value
        val username = AppSettings.resonanceUsername.value
        val apiKey = AppSettings.resonanceApiKey.value
        scope.launch {
            ResonanceManager.submitPlayingNow(
                server,
                username,
                apiKey,
                song,
                positionMs,
                durationMs,
                AppSettings.resonancePrimaryArtistOnly.value,
            )
        }
        scheduleResonanceThreshold(song, positionMs, durationMs)
    }

    /**
     * Arms the percentage-threshold scrobble: once [AppSettings.resonanceThresholdPercent]
     * of the track has actually sounded, the play counts even if the track is
     * skipped before its end. The natural-end submit stays as the backstop —
     * the queue dedupes the two, since both carry the play's start time.
     */
    private fun scheduleResonanceThreshold(song: Song, positionMs: Long, durationMs: Long?) {
        if (!isResonanceScrobbling()) return
        if (resonanceAlreadyCounted(listenBrainzStartMs)) return
        resonanceThresholdJob?.cancel()
        val thresholdMs =
            ResonanceManager.thresholdMs(
                durationMs ?: 0L,
                AppSettings.resonanceThresholdPercent.value,
            )
        if (thresholdMs < 0) {
            // Duration not known yet (the stream is still resolving): look
            // again shortly rather than giving up on the threshold for this
            // track. Any track change cancels this retry outright.
            resonanceThresholdJob =
                scope.launch {
                    delay(RESONANCE_THRESHOLD_RETRY_MS)
                    val current = player?.currentMediaItem?.toSong() ?: return@launch
                    if (current.videoId != song.videoId) return@launch
                    scheduleResonanceThreshold(
                        current,
                        player?.currentPosition ?: 0L,
                        player?.duration?.takeIf { it > 0 },
                    )
                }
            return
        }
        val remaining = thresholdMs - positionMs.coerceAtLeast(0L)
        if (remaining <= 0) {
            fireResonanceThreshold(song)
            return
        }
        resonanceThresholdJob =
            scope.launch {
                delay(remaining)
                // A pause means the position never advanced, so re-check
                // rather than firing on wall-clock time.
                val current = player?.currentMediaItem?.toSong()
                val pos = player?.currentPosition ?: 0L
                if (current?.videoId == song.videoId && pos >= thresholdMs) {
                    fireResonanceThreshold(song)
                } else if (current?.videoId == song.videoId) {
                    scheduleResonanceThreshold(song, pos, player?.duration?.takeIf { it > 0 })
                }
            }
    }

    private fun fireResonanceThreshold(song: Song) {
        val startMs = listenBrainzStartMs
        if (startMs <= 0L || resonanceAlreadyCounted(startMs)) return
        resonanceCountedStartMs = startMs
        submitResonanceFinished(song, startMs, listenBrainzDurationMs)
    }

    private fun isResonanceScrobbling(): Boolean =
        AppSettings.scrobblingAvailable &&
            AppSettings.resonanceEnabled.value &&
            ResonanceManager.isConfigured(
                AppSettings.resonanceServer.value,
                AppSettings.resonanceUsername.value,
                AppSettings.resonanceApiKey.value,
            )

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    /**
     * Called by Android when the user swipes this app's task away from the
     * recent apps screen.
     *
     * When [AppSettings.stopOnTaskRemoved] is on we stop the player and let the
     * service die naturally; otherwise we leave it running in the background so
     * music continues past the swipe, which is the default Android behaviour for
     * a foreground-service-backed media session.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (AppSettings.stopOnTaskRemoved.value) {
            crossfade?.cancelAutoMixVisual()
            // A receiver left playing with nothing on the phone to drive it
            // would run out its few queued tracks and stop on its own anyway;
            // better to say so now than leave the TV on a casting screen.
            if (castPlayback.active) CastController.disconnect(resumeHere = false)
            // Both, or a swipe-away mid-crossfade leaves the outgoing track
            // playing on its own out of a service that is on its way out.
            eachPlayer { it.stop() }
            stopSelf()
        }
    }


    override fun onDestroy() {
        runCatching { unregisterReceiver(carConnectionReceiver) }
        runCatching { unregisterReceiver(screenStateReceiver) }
        crossfade?.cancelAutoMixVisual()
        invalidateQueueUndo()
        queueUndoRestoreBatch = null
        queueUndoMutationSettled = null
        WearBridge.attachStreams(null)
        WearBridge.releaseSpeaker()
        com.music.bitchord.connect.LanConnect.releaseSpeaker()
        // Let go of the receiver's player but leave its session alone: a
        // service that idles out while casting is not the listener choosing to
        // stop, and the next one picks the session up where it was.
        CastController.detach(castPlayback)
        castPlayback.release()
        closeAudioEffectSession()
        bluetoothTracker.stop()
        audioManager?.unregisterAudioDeviceCallback(outputDeviceCallback)
        partySync?.stop()
        partySync = null
        player?.let {
            saveQueueSnapshot(it)
            savePlaybackState(it)
        }
        // And to leave the widgets showing a play button. Nothing else reports a
        // swipe-away, so a widget left on the home screen would sit there with a
        // pause glyph on a service that no longer exists.
        publishWidgetState(playing = false)
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        serviceLyricsJob?.cancel()
        serviceLyricsJob = null
        serviceLyrics = null
        cancelPrefetch()
        smartBufferJob?.cancel()
        smartBufferJob = null
        smartBufferFor = null
        smartBufferUri = null
        trackAnalyzer.release()
        loudnessRetryJob?.cancel()
        // The YouTube Music history entry for whatever was playing, closed out
        // on the same terms as the ListenBrainz submit below: a swipe-away never
        // fires STATE_ENDED, and the tracker's own scope outlives this service,
        // so the ping still goes out after the service scope is cancelled.
        PlaybackTracker.onPlaybackFinished(
            player?.currentPosition?.div(1000) ?: lastPositionSeconds,
        )
        // Also the last chance to close out the track that was playing — a
        // swipe-away or stop never fires STATE_ENDED, so the session would
        // otherwise end with an un-scrobbled song. This must not ride on the
        // service scope: it is cancelled a few lines down, and the request
        // should still reach ListenBrainz.
        val lastSong = listenBrainzSong
        if (lastSong != null && listenBrainzStartMs > 0L) {
            val lbEnabled =
                AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
            val lbToken = AppSettings.listenBrainzToken.value
            if (lbEnabled && lbToken.isNotBlank()) {
                val lastStart = listenBrainzStartMs
                val lastDuration = player?.duration?.takeIf { it > 0 }
                CoroutineScope(Dispatchers.IO).launch {
                    ScrobbleRetry.submitListenBrainz(
                        song = lastSong,
                        startMs = lastStart,
                        endMs = System.currentTimeMillis(),
                        durationMs = lastDuration,
                        primaryArtistOnly = AppSettings.listenBrainzPrimaryArtistOnly.value,
                    )
                }
            }
            if (AppSettings.scrobblingAvailable && AppSettings.resonanceEnabled.value &&
                ResonanceManager.isConfigured(
                    AppSettings.resonanceServer.value,
                    AppSettings.resonanceUsername.value,
                    AppSettings.resonanceApiKey.value,
                ) &&
                !resonanceAlreadyCounted(listenBrainzStartMs) &&
                (player?.currentPosition ?: 0L) >= ResonanceManager.thresholdMs(
                    player?.duration?.takeIf { it > 0 } ?: 0L,
                    AppSettings.resonanceThresholdPercent.value,
                )
            ) {
                // Only a play that reached its threshold counts, as everywhere
                // else; one already counted there is not sent a second time.
                val lastStart = listenBrainzStartMs
                val lastDuration = player?.duration?.takeIf { it > 0 }
                CoroutineScope(Dispatchers.IO).launch {
                    ScrobbleRetry.submitResonance(
                        song = lastSong,
                        startMs = lastStart,
                        endMs = System.currentTimeMillis(),
                        durationMs = lastDuration,
                        primaryArtistOnly = AppSettings.resonancePrimaryArtistOnly.value,
                    )
                }
            }
        }
        scrobbleManager?.destroy()
        scrobbleManager = null
        resonanceThresholdJob?.cancel()
        resonanceThresholdJob = null
        // Last chance to get the current track's minutes onto disk: the scope is
        // cancelled a few lines down and the sampler goes with it.
        ListeningRecorder.onStopped()
        // Discord, on the same terms as the ListenBrainz submit above: the
        // service scope is cancelled a few lines down, and a presence left up
        // would advertise a track that stopped when the process did — until
        // Discord noticed the socket had gone, which can take minutes.
        discordRpc?.let { rpc ->
            discordRpc = null
            val wasUp = discordPresenceUp
            discordPresenceUp = false
            CoroutineScope(Dispatchers.IO).launch {
                withTimeoutOrNull(DISCORD_TEARDOWN_TIMEOUT_MS) {
                    if (wasUp) runCatching { rpc.close() }
                }
                runCatching { rpc.closeRPC() }
            }
        }
        scope.cancel()
        clearPrefetchedPlayerArtwork()
        QueueShuffle.isCrossfadeTransitioning = null
        crossfade?.release()
        crossfade = null
        mediaSession?.release()
        mediaSession = null
        if (StableSessionPlayer.running === sessionFacade) StableSessionPlayer.running = null
        player?.removeListener(playbackListener)
        player?.removeAnalyticsListener(formatListener)
        player?.release()
        player = null
        // Released too, and not conditionally: mid-crossfade it is holding a
        // decoder and an open audio track of its own, and the service going away
        // is not a reason to leave either behind.
        spare?.release()
        spare = null
        // Every player has now closed its data sources (and released any
        // handover reader pins), so retiring the copy directory cannot unlink
        // a file anything is reading.
        manifestTracked.clear()
        SmartTrackBuffer.release()
        AudioOutputStatus.reset()
        NerdStats.forgetLastSession()
        localBitrateCache.clear()
        measuredBitrateCache.clear()
        super.onDestroy()
    }

    private fun loadLyricsForCurrentTrack() {
        val currentSong = player?.currentMediaItem?.toSong() ?: run {
            serviceLyrics = null
            stopLyricsTicker()
            return
        }

        if (!AppSettings.syncedLyrics.value) {
            serviceLyrics = null
            stopLyricsTicker()
            return
        }

        val trackDurationMs = (player?.duration ?: 0L).takeIf { it > 0 } ?: 0L

        serviceLyricsJob?.cancel()
        serviceLyricsJob = scope.launch(Dispatchers.IO) {
            val localUri = currentSong.localUri
            val embedded = localUri?.let { EmbeddedLyrics.forUri(this@PlaybackService, it) }
            // The file's plain words don't end the lookup: a source may have
            // them synced, which is all a lock-screen line can follow.
            var lines: List<LyricLine>? = embedded?.takeIf(EmbeddedLyrics::isSynced)
            if (lines == null) {
                val found = LyricsRepository.lyrics(
                    videoId = currentSong.videoId,
                    title = currentSong.title,
                    artist = currentSong.artist,
                    durationMs = trackDurationMs,
                    album = currentSong.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
                lines = found?.lines?.takeIf(EmbeddedLyrics::isSynced) ?: embedded ?: found?.lines
            }
            withContext(Dispatchers.Main) {
                serviceLyrics = lines
                serviceLyricsFor = currentSong.videoId
                // Paused too: a track chosen while paused shows its own first line now, not on Play.
                updateLyricSubtitle()
            }
        }
    }

    private fun startLyricsTicker() {
        if (lyricsTickerJob?.isActive == true) return
        lyricsTickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                updateLyricSubtitle()
                delay(500L)
            }
        }
    }

    private fun stopLyricsTicker() {
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        updateLyricSubtitle()
    }

    private fun updateLyricSubtitle() {
        val exoPlayer = player ?: return
        val currentSong = exoPlayer.currentMediaItem?.toSong() ?: return
        val lines = serviceLyrics?.takeIf { serviceLyricsFor == currentSong.videoId }
        val pos = exoPlayer.currentPosition
        // Not while a car is connected. Each line is a fresh now-playing update, every
        // couple of seconds, and Android Auto redraws Now Playing and its queue on each
        // one: a driver scrolling the queue was thrown back to the top. Lyrics streaming
        // on a car screen is the distraction its guidelines ask apps to avoid anyway.
        // The lock screen and notification read the same session, so they show the artist
        // too while a car is connected, and the lyric line again once it's gone.
        val subtitleText = if (!inCar && lines != null && lines.isNotEmpty() && AppSettings.syncedLyrics.value) {
            val idx = lines.indexOfLast { it.timeMs <= pos }
            val currentLine = lines.getOrNull(idx)
            if (currentLine != null && !currentLine.isGap && currentLine.text.isNotBlank()) {
                "♪ ${currentLine.text}"
            } else {
                currentSong.artist
            }
        } else {
            currentSong.artist
        }

        val wanted = MediaMetadata.Builder()
            .setTitle(currentSong.playbackSource)
            .setSubtitle(subtitleText)
            .build()
        // Also when the deck holds something else: each ExoPlayer deck keeps its own playlist
        // metadata, so a crossfade, a Revert or an output rebuild hands the session a stale
        // queue title even when the subtitle (in a car, the artist) hasn't moved.
        if (subtitleText != lastPublishedSubtitle || exoPlayer.playlistMetadata != wanted) {
            lastPublishedSubtitle = subtitleText
            // The playlist metadata is only the trigger here: changing it makes the
            // session re-read SessionPlayer.getMediaMetadata, which carries the line.
            // It is also the queue's title in Android Auto, so it holds the queue's
            // source (Quick picks, the playlist's name), not the track: copying the
            // track's metadata in made the car's queue header read the song title.
            // No artwork at all: re-stating one on every tick once made media3 treat
            // the cover as changed that often and crash ("cannot use a recycled
            // source in createBitmap"); a field that is never set never changes.
            exoPlayer.playlistMetadata = wanted
        }
    }

    /**
     * What the MediaSession, and so every control surface, actually talks to.
     *
     * Two behaviours are grafted onto the player here rather than left to
     * ExoPlayer's defaults:
     *
     * **Back restarts the track.** ExoPlayer already implements
     * restart-then-skip in [Player.seekToPrevious], gated on
     * `maxSeekToPreviousPosition`. External surfaces don't use it:
     * [DefaultMediaNotificationProvider] binds its previous button to
     * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM`, which skips unconditionally. So
     * that command is redirected rather than left to behave differently
     * depending on which back button was pressed.
     *
     * **A skip cancels the crossfade.** Blending is for a track running out,
     * not for one being changed: told to move on, the listener wants the song
     * they were on to stop, not to keep playing over the one they asked for.
     * So every skip tells [CrossfadeController] to drop whatever is in flight
     * and then moves the queue plainly.
     *
     * Transport command availability follows the underlying player. The one
     * consequence is the first track of a queue, where ExoPlayer withholds
     * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM` for want of a previous item: back
     * stays inert on those surfaces, exactly as it already was. In the app it
     * restarts, since that path asks for `COMMAND_SEEK_TO_PREVIOUS`.
     */
    private class SessionPlayer(
        player: Player,
        private val crossfade: CrossfadeController,
        /**
         * Reports that what just came through here was the *user's* doing.
         *
         * This wrapper is the door every external surface knocks on — the
         * app, the notification, a headset button, Android Auto — while the
         * service's own programmatic moves go straight to the ExoPlayer
         * underneath it. That asymmetry is the whole reason a party can tell
         * a listener's action from its own corrections. See [PartySync].
         */
        private val onUserIntent: () -> Unit,
        /** Reports whether playback was just started (true) or paused (false) by the user. */
        private val onManualPlaybackState: (Boolean) -> Unit = {},
        /** @see PartySync.shouldDeferPlay */
        private val deferPlayToParty: () -> Boolean,
        /** @see PartySync.onLockedTransport */
        private val lockedTransport: (Boolean) -> Boolean,
        /** Cast or the watch, whichever is the speaker — its clock is what this reports. */
        private val cast: RemoteSpeaker,
        private val onQueueUndoRouteChanged: () -> Unit,
        /** Flips the app's own shuffle — the queue edit in [QueueShuffle]. */
        private val onShuffleRequest: () -> Unit,
        /** A locked listener's action was refused here; tell them why. */
        private val onLockedRefusal: () -> Unit,
        private val getSubtitle: () -> String?,
    ) : ForwardingPlayer(player), CastSink {

        // The listeners registered through this wrapper, kept so the receiver's
        // changes can be announced to them. The phone's own player never
        // announces them — it is paused, and as far as it knows nothing is
        // happening.
        private val listeners = CopyOnWriteArraySet<Player.Listener>()
        private var reportedPlayWhenReady = false
        private var reportedPlaybackState = Player.STATE_IDLE
        private var reportedIsPlaying = false

        init {
            cast.sink = this
        }

        private companion object {
            val CAST_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
                .setMinVolume(0)
                .setMaxVolume(100)
                .build()

            /** A hardware key press, as a share of the receiver's range. */
            const val VOLUME_STEP = 0.05f

            /**
             * A DAC on direct USB output, whose volume is its own hardware
             * attenuator: remote, as far as Android's volume keys are
             * concerned, since the music stream no longer reaches it.
             */
            val DAC_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
                .setMinVolume(0)
                .setMaxVolume(100)
                .build()

            val DEVICE_VOLUME_COMMANDS = intArrayOf(
                Player.COMMAND_GET_DEVICE_VOLUME,
                Player.COMMAND_SET_DEVICE_VOLUME,
                Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_ADJUST_DEVICE_VOLUME,
                Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            )
        }

        /** The DAC's own volume stands in for the device's, unless a receiver is the speaker. */
        private val dac: Boolean get() = !cast.active && DacVolume.level.value != null

        private fun dacVolume(): Int = ((DacVolume.level.value ?: 0f) * 100).roundToInt()

        // Media3 creates a fixed-volume provider for remote routes without
        // adjustment commands, even when the player implements the setters.
        private val hasRemoteVolume: Boolean get() = cast.active || dac

        override fun getAvailableCommands(): Player.Commands =
            if (hasRemoteVolume) super.getAvailableCommands().buildUpon().addAll(*DEVICE_VOLUME_COMMANDS).build()
            else super.getAvailableCommands()

        override fun isCommandAvailable(command: Int): Boolean =
            (hasRemoteVolume && command in DEVICE_VOLUME_COMMANDS) || super.isCommandAvailable(command)

        /**
         * The DAC volume came or went ([routeChanged]), or moved. Told by the
         * service, since this wrapper is replaced at every handoff.
         */
        fun onDacVolumeChanged(routeChanged: Boolean) {
            if (cast.active) return
            if (routeChanged) {
                onRemoteRouteChanged()
            } else {
                onRemoteVolumeChanged()
            }
        }

        override fun addListener(listener: Player.Listener) {
            listeners += listener
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners -= listener
            super.removeListener(listener)
        }

        // While a receiver is the speaker the phone's player is paused and its
        // clock is stale, so everything that describes playback is the
        // receiver's. The queue, the metadata and the commands stay the
        // phone's.
        override fun getPlayWhenReady() = if (cast.active) cast.playWhenReady else super.getPlayWhenReady()

        override fun isPlaying() = if (cast.active) cast.isPlaying else super.isPlaying()

        override fun getPlaybackState() = if (cast.active) cast.playbackState else super.getPlaybackState()

        override fun getCurrentPosition() =
            if (cast.active) cast.positionMs else super.getCurrentPosition()

        override fun getContentPosition() =
            if (cast.active) cast.positionMs else super.getContentPosition()

        override fun getBufferedPosition() = if (cast.active) cast.positionMs else super.getBufferedPosition()

        override fun getContentBufferedPosition() =
            if (cast.active) cast.positionMs else super.getContentBufferedPosition()

        override fun getDuration(): Long =
            if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getDuration()

        override fun getContentDuration(): Long =
            if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getContentDuration()

        // The receiver is a remote output with a volume of its own, which is
        // what makes the hardware keys move it instead of the phone's.
        override fun getDeviceInfo(): DeviceInfo = when {
            cast.active -> CAST_DEVICE
            dac -> DAC_DEVICE
            else -> super.getDeviceInfo()
        }

        override fun getDeviceVolume(): Int = when {
            cast.active -> cast.deviceVolume
            dac -> dacVolume()
            else -> super.getDeviceVolume()
        }

        override fun isDeviceMuted(): Boolean = if (cast.active || dac) false else super.isDeviceMuted()

        override fun setDeviceVolume(volume: Int, flags: Int) {
            when {
                cast.active -> cast.setVolume(volume / 100f)
                dac -> DacVolume.set(volume / 100f)
                else -> super.setDeviceVolume(volume, flags)
            }
        }

        @Suppress("DEPRECATION")
        override fun setDeviceVolume(volume: Int) {
            when {
                cast.active -> cast.setVolume(volume / 100f)
                dac -> DacVolume.set(volume / 100f)
                else -> super.setDeviceVolume(volume)
            }
        }

        override fun increaseDeviceVolume(flags: Int) {
            when {
                cast.active -> nudgeReceiverVolume(+VOLUME_STEP)
                dac -> DacVolume.step(+1)
                else -> super.increaseDeviceVolume(flags)
            }
        }

        @Suppress("DEPRECATION")
        override fun increaseDeviceVolume() {
            when {
                cast.active -> nudgeReceiverVolume(+VOLUME_STEP)
                dac -> DacVolume.step(+1)
                else -> super.increaseDeviceVolume()
            }
        }

        override fun decreaseDeviceVolume(flags: Int) {
            when {
                cast.active -> nudgeReceiverVolume(-VOLUME_STEP)
                dac -> DacVolume.step(-1)
                else -> super.decreaseDeviceVolume(flags)
            }
        }

        @Suppress("DEPRECATION")
        override fun decreaseDeviceVolume() {
            when {
                cast.active -> nudgeReceiverVolume(-VOLUME_STEP)
                dac -> DacVolume.step(-1)
                else -> super.decreaseDeviceVolume()
            }
        }

        override fun setDeviceMuted(muted: Boolean, flags: Int) {
            if (!cast.active && !dac) super.setDeviceMuted(muted, flags)
        }

        @Suppress("DEPRECATION")
        override fun setDeviceMuted(muted: Boolean) {
            if (!cast.active && !dac) super.setDeviceMuted(muted)
        }

        private fun nudgeReceiverVolume(delta: Float) =
            cast.setVolume(cast.deviceVolume / 100f + delta)

        override fun onRemotePlaybackChanged() {
            val flags = FlagSet.Builder()
            val playWhenReady = getPlayWhenReady()
            val state = getPlaybackState()
            val playing = isPlaying()
            if (playWhenReady != reportedPlayWhenReady) {
                reportedPlayWhenReady = playWhenReady
                flags.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                listeners.forEach {
                    it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
                }
            }
            if (state != reportedPlaybackState) {
                reportedPlaybackState = state
                flags.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
                listeners.forEach { it.onPlaybackStateChanged(state) }
            }
            if (playing != reportedIsPlaying) {
                reportedIsPlaying = playing
                flags.add(Player.EVENT_IS_PLAYING_CHANGED)
                listeners.forEach { it.onIsPlayingChanged(playing) }
            }
            // Always: a controller extrapolates the position from the last one
            // it was given, and has to be re-anchored whenever the receiver
            // has been seeked, stalled or resumed.
            flags.add(Player.EVENT_POSITION_DISCONTINUITY)
            val position = Player.PositionInfo(
                null,
                currentMediaItemIndex,
                currentMediaItem,
                null,
                currentPeriodIndex,
                currentPosition,
                contentPosition,
                C.INDEX_UNSET,
                C.INDEX_UNSET,
            )
            listeners.forEach {
                it.onPositionDiscontinuity(position, position, Player.DISCONTINUITY_REASON_INTERNAL)
            }
            val events = Player.Events(flags.build())
            listeners.forEach { it.onEvents(this, events) }
        }

        override fun onRemoteRouteChanged() {
            onQueueUndoRouteChanged()
            // Publish capabilities before Media3 rebuilds the volume provider.
            val commands = availableCommands
            listeners.forEach { it.onAvailableCommandsChanged(commands) }
            val info = getDeviceInfo()
            listeners.forEach { it.onDeviceInfoChanged(info) }
            val events = Player.Events(
                FlagSet.Builder()
                    .add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
                    .add(Player.EVENT_DEVICE_INFO_CHANGED)
                    .build()
            )
            listeners.forEach { it.onEvents(this, events) }
            onRemoteVolumeChanged()
        }

        override fun onRemoteVolumeChanged() {
            val volume = getDeviceVolume()
            val muted = isDeviceMuted()
            listeners.forEach { it.onDeviceVolumeChanged(volume, muted) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_DEVICE_VOLUME_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
        }

        /** Back, on a receiver: restart past the first seconds, else the previous track. */
        private fun castPrevious() {
            if (cast.positionMs > wrappedPlayer.maxSeekToPreviousPosition || !wrappedPlayer.hasPreviousMediaItem()) {
                cast.seekTo(0L)
            } else {
                wrappedPlayer.seekToPreviousMediaItem()
            }
        }

        /**
         * Whether this device is a listener in a party its host has taken
         * control of — see [ListenTogether.State.controlsLocked].
         *
         * Checked here, at the door, rather than only in the app: the
         * notification, a headset button and Android Auto all arrive through
         * this wrapper too, and a listener who can skip the party's track from
         * their lock screen is not restricted at all.
         *
         * What this is not is the enforcement. The server refuses these actions
         * from a listener independently; this is what stops a surface from
         * appearing to work and then being silently overruled.
         */
        private fun locked(): Boolean = ListenTogether.state.value.controlsLocked

        /** [locked], for an action being refused: the surface that asked hears why. */
        private fun refused(): Boolean = locked().also { if (it) onLockedRefusal() }

        /** A locked play while the host has paused does nothing here; say so, as the phone does. */
        private fun explainLockedPlay() {
            if (locked() && !ListenTogether.state.value.playback.isPlaying) onLockedRefusal()
        }

        override fun play() {
            // Locked, this plays only here — the party carries on untouched and
            // this device rejoins it wherever it has got to. See
            // [PartySync.onLockedTransport], which owns that catch-up.
            if (lockedTransport(true)) {
                explainLockedPlay()
                return
            }
            onUserIntent()
            onManualPlaybackState(true)
            // Held back only when a party will schedule the start for everyone
            // at once — see [PartySync.shouldDeferPlay], which starts the player
            // itself on the party's instant, and starts it anyway if the party
            // never answers. Outside a party this is an ordinary play().
            if (deferPlayToParty()) return
            if (cast.active) {
                cast.play()
                return
            }
            super.play()
        }

        override fun pause() {
            if (lockedTransport(false)) return
            onAutoMixInterruptingIntent()
            onManualPlaybackState(false)
            if (cast.active) {
                cast.pause()
                return
            }
            super.pause()
        }

        // Not blocked when locked: stopping is this device going quiet, which
        // is the listener's own business, and the lifecycle paths that call it
        // are not asking to move the party.
        override fun stop() {
            crossfade.cancelAutoMixVisual()
            if (locked()) { super.stop(); return }
            onUserIntent()
            onManualPlaybackState(false)
            super.stop()
        }

        /**
         * A shuffle button outside the app — a car, a Bluetooth headset,
         * Android Auto, another app's controller — asks for ExoPlayer's own
         * shuffle mode. That mode plays the queue in a hidden random order while
         * the queue and the app's button still show it in order, so it is never
         * passed down: the request becomes the app's shuffle instead, which
         * rearranges the queue itself (see [QueueShuffle]).
         */
        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            if (shuffleModeEnabled != QueueShuffle.enabled.value) onShuffleRequest()
        }

        /**
         * The app's shuffle, not ExoPlayer's (always off): what an outside
         * controller draws its button from. Reporting ExoPlayer's left a car
         * showing shuffle off, so its next tap asked for "on" again and shuffle
         * could be turned on from the car but never off.
         */
        override fun getShuffleModeEnabled(): Boolean = QueueShuffle.enabled.value

        /** [QueueShuffle] changed; tell the controllers, which never hear it from ExoPlayer. */
        fun onShuffleChanged(enabled: Boolean) {
            listeners.forEach { it.onShuffleModeEnabledChanged(enabled) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (lockedTransport(playWhenReady)) {
                if (playWhenReady) explainLockedPlay()
                return
            }
            if (playWhenReady) onUserIntent() else onAutoMixInterruptingIntent()
            onManualPlaybackState(playWhenReady)
            if (playWhenReady && deferPlayToParty()) return
            if (cast.active) {
                if (playWhenReady) cast.play() else cast.pause()
                return
            }
            super.setPlayWhenReady(playWhenReady)
        }

        private fun onAutoMixInterruptingIntent() {
            crossfade.cancelAutoMixVisual()
            onUserIntent()
        }

        // The playhead belongs to the party while locked: it goes where the
        // host puts it, and a local seek would only be dragged back by the next
        // reconcile anyway.
        override fun seekTo(positionMs: Long) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(positionMs)
                return
            }
            super.seekTo(positionMs)
        }

        override fun seekBack() {
            if (refused()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(cast.positionMs - seekBackIncrement)
                return
            }
            super.seekBack()
        }

        override fun seekForward() {
            if (refused()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(cast.positionMs + seekForwardIncrement)
                return
            }
            super.seekForward()
        }

        override fun seekToPrevious() {
            if (refused()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                castPrevious()
                return
            }
            super.seekToPrevious()
        }

        override fun seekToDefaultPosition() {
            if (refused()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(0L)
                return
            }
            super.seekToDefaultPosition()
        }

        override fun seekToDefaultPosition(mediaItemIndex: Int) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.seekToDefaultPosition(mediaItemIndex)
        }

        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.setMediaItems(mediaItems, resetPosition)
        }

        override fun setMediaItems(
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.setMediaItems(mediaItems, startIndex, startPositionMs)
        }

        // Every other way the running order can change from outside: Play next,
        // Add to queue, removing a row, dragging one. None of these move the
        // playhead, so before they were reported the party's copy of the queue
        // silently went stale and only caught up at the next track change.
        //
        // All refused while locked: the queue is what plays next, so a listener
        // who can reorder it is still choosing the music.
        override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.addMediaItems(index, mediaItems)
        }

        override fun addMediaItems(mediaItems: List<MediaItem>) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.addMediaItems(mediaItems)
        }

        override fun removeMediaItem(index: Int) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.removeMediaItem(index)
        }

        override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.removeMediaItems(fromIndex, toIndex)
        }

        override fun moveMediaItem(currentIndex: Int, newIndex: Int) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.moveMediaItem(currentIndex, newIndex)
        }

        override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.moveMediaItems(fromIndex, toIndex, newIndex)
        }

        override fun replaceMediaItems(
            fromIndex: Int,
            toIndex: Int,
            mediaItems: List<MediaItem>,
        ) {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.replaceMediaItems(fromIndex, toIndex, mediaItems)
        }

        override fun clearMediaItems() {
            if (refused()) return
            onAutoMixInterruptingIntent()
            super.clearMediaItems()
        }

        override fun getMediaMetadata(): MediaMetadata {
            val base = wrappedPlayer.mediaMetadata
            // Nothing queued, nothing to caption: the last track's line stays with it.
            val subtitle = getSubtitle()?.takeIf { wrappedPlayer.currentMediaItem != null }
            return if (!subtitle.isNullOrBlank()) {
                base.buildUpon().setSubtitle(subtitle).build()
            } else {
                base
            }
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (refused()) return
            onUserIntent()
            crossfade.onSkipRequested()
            if (mediaItemIndex !in 0 until wrappedPlayer.mediaItemCount) return
            // The track already on the receiver: a position in it is the
            // receiver's to seek, not the paused phone's.
            if (cast.active && mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                cast.seekTo(positionMs)
                return
            }
            if (mediaItemIndex <= wrappedPlayer.currentMediaItemIndex) {
                wrappedPlayer.seekTo(mediaItemIndex, positionMs)
                return
            }
            // A direct choice of a later queue row bypasses items between
            // current and target (and an AutoPlay row, even the next one,
            // becomes the new context). The in-app queue tap lands here too (as a
            // controller seek), so the notification, Auto, Wear and the app
            // all follow the one plan in [QueueTimeline.computeJumpOrder] —
            // in particular, bypassed USER_QUEUE rows are re-pinned after the
            // target rather than left behind the playhead, where
            // [QueueCoordinator.consumePlayedUserQueue] would delete them.
            QueueCoordinator.jumpToQueueItem(
                wrappedPlayer,
                mediaItemIndex,
                positionMs = positionMs,
                play = false,
            )
        }

        /**
         * The queue screen's history tap: [QueueCoordinator.replayFromHistory]
         * on the native player, so the moved row keeps its source and metadata.
         * Not a [seekTo] override, which every surface shares and which keeps
         * an earlier index a plain backward seek.
         */
        fun replayFromHistory(index: Int): Boolean {
            if (refused()) return false
            if (index !in 0 until wrappedPlayer.currentMediaItemIndex) return false
            onUserIntent()
            crossfade.onSkipRequested()
            return QueueCoordinator.replayFromHistory(wrappedPlayer, index)
        }

        override fun seekToPreviousMediaItem() {
            if (refused()) return
            onUserIntent()
            crossfade.onSkipRequested()
            if (cast.active) {
                castPrevious()
                return
            }
            wrappedPlayer.seekToPrevious()
        }

        override fun seekToNextMediaItem() {
            if (refused()) return
            onUserIntent()
            crossfade.onSkipRequested()
            wrappedPlayer.seekToNextMediaItem()
        }

        override fun seekToNext() {
            if (refused()) return
            onUserIntent()
            crossfade.onSkipRequested()
            wrappedPlayer.seekToNext()
        }
    }

    /**
     * Handles browsing and content resolution for Android Auto and other MediaBrowser clients.
     */
    private inner class MediaLibraryCallback : MediaLibrarySession.Callback {

        /**
         * A song tapped in the car's queue plays, as it does in every other car music app.
         * Android Auto only asks to move to the row (skip to queue item), so while paused
         * the driver saw the new song and still had to find Play.
         */
        override fun onPlayerInteractionFinished(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            playerCommands: Player.Commands,
        ) {
            if (playerCommands.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM) &&
                (session.isAutoCompanionController(controllerInfo) || session.isAutomotiveController(controllerInfo)) &&
                !session.player.playWhenReady
            ) {
                session.player.play()
            }
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (!isControllerAllowed(
                    packageName = controller.packageName,
                    ownPackage = packageName,
                    trusted = controller.isTrusted,
                    automotive = session.isAutomotiveController(controller),
                    autoCompanion = session.isAutoCompanionController(controller),
                    mediaControlGranted = holdsMediaControlGrant(controller),
                )
            ) {
                return MediaSession.ConnectionResult.reject()
            }
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(favoriteCommand)
                .add(boundedContextCommand)
                .add(clearBoundedContextCommand)
                .add(autoplayCommand)
                .add(shuffleCommand)
                .add(startStationCommand)
                .add(partyStartCommand)
                .add(partyLeaveCommand)
                .add(revertToOriginalCommand)
                .add(swapToVersionCommand)
                .add(beginRadioQueueCommand)
                .add(commitRadioQueueCommand)
                .add(upgradeQualityCommand)
                .add(swapVersionCommand)
                .add(queueDragCommand)
                .add(queueMoveToUserCommand)
                .add(queueReplayHistoryCommand)
                .add(queueRemoveUndoCommand)
                .add(queueRemoveEntriesUndoCommand)
                .add(queueClearUndoCommand)
                .add(queueUndoCommand)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_QUEUE_REMOVE_WITH_UNDO, ACTION_QUEUE_REMOVE_ENTRIES_WITH_UNDO,
                ACTION_QUEUE_CLEAR_WITH_UNDO, ACTION_QUEUE_UNDO -> {
                    val editArgs = Bundle(args)
                    return scope.future {
                        queueMoveMutex.withLock {
                            val success = when (customCommand.customAction) {
                                ACTION_QUEUE_UNDO -> undoQueueEdit(editArgs)
                                ACTION_QUEUE_REMOVE_ENTRIES_WITH_UNDO ->
                                    removeQueueEntriesWithUndo(editArgs)
                                else -> removeQueueWithUndo(
                                    editArgs,
                                    customCommand.customAction == ACTION_QUEUE_CLEAR_WITH_UNDO,
                                )
                            }
                            SessionResult(if (success) SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE)
                        }
                    }
                }
                ACTION_QUEUE_MOVE_TO_USER -> {
                    val moveArgs = Bundle(args)
                    return scope.future {
                        queueMoveMutex.withLock {
                            SessionResult(
                                if (moveQueueEntryToUser(moveArgs)) SessionResult.RESULT_SUCCESS
                                else SessionError.ERROR_INVALID_STATE,
                            )
                        }
                    }
                }
                ACTION_QUEUE_REPLAY_HISTORY -> {
                    val replayArgs = Bundle(args)
                    return scope.future {
                        queueMoveMutex.withLock {
                            SessionResult(
                                if (replayFromHistory(replayArgs)) SessionResult.RESULT_SUCCESS
                                else SessionError.ERROR_INVALID_STATE,
                            )
                        }
                    }
                }
                ACTION_START_BOUNDED_CONTEXT -> startBoundedContext(args)
                ACTION_CLEAR_BOUNDED_CONTEXT -> clearBoundedContext()
                ACTION_TOGGLE_AUTOPLAY -> toggleAutoplayFromNotification()
                ACTION_TOGGLE_SHUFFLE -> toggleShuffleFromSession()
                ACTION_START_STATION -> startStationFromSession()
                ACTION_PARTY_START -> startPartyFromCar()
                ACTION_PARTY_LEAVE -> leavePartyFromCar()
                ACTION_REVERT_TO_ORIGINAL -> revertCurrentToOriginal()
                ACTION_SWAP_TO_VERSION -> swapCurrentToVersion(args)
                ACTION_BEGIN_RADIO_QUEUE -> beginRadioQueue()
                ACTION_COMMIT_RADIO_QUEUE -> player?.let(::saveQueueSnapshotImmediately)
                ACTION_UPGRADE_QUALITY -> upgradeQualityNow()
                ACTION_SWAP_VERSION -> {
                    val bundle = args.getBundle(EXTRA_SWAP_MEDIA_ITEM)
                    if (bundle != null) {
                        val targetSong = songFromBundle(bundle)
                        // The listener's own choice outranks the video-to-track setting.
                        if (targetSong.isVideo) {
                            MusicOnlyPlayback.keep(targetSong.videoId)
                        } else {
                            session.player.currentMediaItem?.mediaId?.let(MusicOnlyPlayback::letGo)
                        }
                        smoothSwapCurrentTrackVersion(targetSong.toMediaItem())
                    }
                }
                ACTION_QUEUE_DRAG -> {
                    if (args.getBoolean(EXTRA_QUEUE_DRAG_ACTIVE, false)) {
                        partySync?.beginQueueDrag()
                    } else {
                        partySync?.endQueueDrag()
                    }
                }
                // A widget or watch drawn before the track changed can still
                // send this for one the player offers no Like on.
                ACTION_TOGGLE_FAVORITE -> session.player.currentMediaItem
                    ?.takeIf(::canLike)
                    ?.let { item ->
                        val song = item.toSong()
                        // Device likes do not send a YouTube rating.
                        if (song.usesDeviceLikes(SignedIn.state(this@PlaybackService).value)) {
                            OfflinePlaylists.toggleLike(song)
                        } else {
                            toggleFavoriteFromNotification(item.mediaId)
                        }
                    }
                else -> return Futures.immediateFuture(
                    SessionResult(SessionError.ERROR_NOT_SUPPORTED),
                )
            }
            // The actual YouTube rating is asynchronous. The command itself has been accepted;
            // the notification is refreshed when the network write completes.
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val isRecent = params?.isRecent == true ||
                params?.extras?.getBoolean("android.service.media.extra.RECENT") == true ||
                params?.extras?.getBoolean("androidx.media.MediaBrowserCompat.EXTRA_RECENT") == true

            val rootId = if (isRecent) MEDIA_RESUME_ID else MEDIA_ROOT_ID
            // The car's size hint only ever raises the cover size. Android Auto sends its own
            // key (BrowserIconSize, 196 on a head unit), which undershoots the tiles it draws
            // on a dense screen, so covers never go below the player's own size.
            (params?.extras?.getInt(MEDIA_ART_SIZE_HINT, 0)?.takeIf { it > 0 }
                ?: params?.extras?.getInt(AUTO_BROWSER_ICON_SIZE, 0)?.takeIf { it > 0 })?.let {
                CarArtwork.sizePx = it.coerceIn(NOTIFICATION_ART_PX, CarArtwork.MAX_SIZE_PX)
            }
            val rootExtras = buildContentStyleBundle(
                CONTENT_STYLE_GRID_ITEM_HINT_VALUE,
                CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
            )
            val rootItem = MediaItem.Builder()
                .setMediaId(rootId)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(getString(R.string.app_name))
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .setExtras(rootExtras)
                        .build(),
                )
                .build()
            val rootParams = LibraryParams.Builder()
                .setExtras(rootExtras)
                .setRecent(isRecent)
                .build()
            // System UI asks for the recent root at boot; it needs nothing from the network.
            if (!isRecent) scope.launch(Dispatchers.IO) {
                try {
                    cachedHomeFeed()
                    // Quick picks is the tab the car opens first, and it has its own fetch.
                    cachedQuickPicksSongs()
                } catch (_: Exception) {}
            }

            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
            val isGridFolder = parentId == MEDIA_ROOT_ID || parentId == MEDIA_PLAYLISTS_ID || parentId == MEDIA_PARTY_ID ||
                parseMoodMediaId(parentId) != null
            val items: List<MediaItem> = when (parentId) {
                // Four, because Android Auto draws the root as tabs and drops
                // every child past KEY_ROOT_CHILDREN_LIMIT (4): a fifth tab took
                // Downloads, the one folder that plays with no signal, with it.
                MEDIA_ROOT_ID -> listOf(
                    createFolderItem(MEDIA_QUICK_PICKS_ID, getString(R.string.shelf_quick_picks), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                    createFolderItem(MEDIA_RECENTS_ID, getString(R.string.shelf_recents), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                    createFolderItem(MEDIA_LIKED_ID, getString(R.string.auto_liked), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                    createFolderItem(MEDIA_MORE_ID, getString(R.string.library), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                )
                MEDIA_MORE_ID -> listOfNotNull(
                    // Only while a party is on, and first: its QR to scan and who's listening.
                    partyFolderItem(),
                    createFolderItem(MEDIA_PLAYLISTS_ID, getString(R.string.playlists), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true),
                    // YouTube's moods & genres (#1059), under the phone's name for them.
                    createFolderItem(MEDIA_EXPLORE_ID, getString(R.string.explore), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    createFolderItem(MEDIA_DOWNLOADS_ID, getString(R.string.downloads), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    createFolderItem(MEDIA_LOCAL_MUSIC_ID, getString(R.string.local_music), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                )
                MEDIA_PARTY_ID -> partyItems()
                MEDIA_PARTY_LISTENERS_ID -> if (ListenTogether.state.value.inParty) partyListeners()
                    else listOf(createInfoItem("msg:party_ended", getString(R.string.auto_party_ended)))
                // Categories as rows under YouTube's own headings; a cover each would cost a request each.
                MEDIA_EXPLORE_ID -> {
                    val sections = cachedExploreSections()
                    when {
                        sections == null -> listOf(loadFailedItem(parentId))
                        sections.none { it.items.isNotEmpty() } -> listOf(createInfoItem("msg:empty_explore", getString(R.string.nothing_to_explore)))
                        else -> sections.flatMap { section ->
                            section.items.map { mood ->
                                createFolderItem(moodMediaId(mood.browseId, mood.params), mood.title, mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true)
                                    .inGroup(section.title)
                            }
                        }
                    }
                }
                // System UI's resume card: one playable item, what was last playing.
                // Empty when nothing has played, which is how it knows to show no card.
                MEDIA_RESUME_ID -> listOfNotNull(resumeItem())
                // Recent is the account's listening history: nothing to show signed out.
                MEDIA_RECENTS_ID -> if (com.music.bitchord.data.innertube.Innertube.identity == null) {
                    listOf(createLoginPromptItem()).also { promptSignIn() }
                } else {
                    val snapshot = snapshotRecents()
                    val songs = if (snapshot.isNotEmpty()) {
                        if (!isRecentsFresh()) {
                            refreshFolderInBackground(session, browser, parentId, params) {
                                cachedRecentsSongs()?.size ?: 0
                            }
                        }
                        snapshot
                    } else {
                        val asked = com.music.bitchord.data.innertube.Innertube.identity
                        cachedRecentsSongs() ?: if (asked != com.music.bitchord.data.innertube.Innertube.identity && com.music.bitchord.data.innertube.Innertube.identity != null) cachedRecentsSongs() else null
                    }
                    songs?.forEach { songCache[it.videoId] = it }
                    if (songs == null && com.music.bitchord.data.innertube.Innertube.identity == null) listOf(createLoginPromptItem()).also { promptSignIn() }
                    else if (songs == null) listOf(loadFailedItem(parentId)) else if (songs.isNotEmpty()) autoBrowseItems(songs, QueueSource(getString(R.string.shelf_recents), PlaybackSourceType.BROWSE, parentId)) else listOf(
                        createInfoItem(
                            "msg:empty_recents",
                            getString(R.string.auto_empty_recents_title),
                            getString(R.string.auto_empty_recents_subtitle),
                        ),
                    )
                }
                MEDIA_QUICK_PICKS_ID -> {
                    val snapshot = snapshotQuickPicks()
                    val songs = if (snapshot.isNotEmpty()) {
                        if (!isQuickPicksFresh()) {
                            refreshFolderInBackground(session, browser, parentId, params) {
                                cachedQuickPicksSongs()?.size ?: 0
                            }
                        }
                        snapshot
                    } else {
                        val asked = com.music.bitchord.data.innertube.Innertube.identity
                        val fetched = cachedQuickPicksSongs() ?: if (asked != com.music.bitchord.data.innertube.Innertube.identity) cachedQuickPicksSongs() else null
                        if (fetched == null) {
                            // Showing a fallback: try once more after the failure memo, and
                            // put real picks in place if the signal has come back.
                            refreshFolderInBackground(session, browser, parentId, params) {
                                delay(FAILURE_MEMO_MS)
                                cachedQuickPicksSongs()?.size ?: 0
                            }
                        }
                        fetched.orEmpty().ifEmpty {
                            snapshotHome()?.shelves?.flatMap { it.items }
                                ?.mapNotNull { it.toSongOrNull() }
                                ?.distinctBy { it.videoId }
                                .orEmpty()
                        }.ifEmpty {
                            // No signal on a cold start: the first tab still plays, from downloads.
                            // Unshuffled, so reopening the tab reuses one browse context.
                            Downloads.getDownloadedSongs(this@PlaybackService).take(MAX_AUTO_PAGE_SIZE)
                        }
                    }
                    songs.forEach { songCache[it.videoId] = it }
                    // A real home feed is never empty, so nothing here means nothing loaded
                    // and nothing is downloaded either.
                    if (songs.isNotEmpty()) autoBrowseItems(songs, QueueSource(getString(R.string.shelf_quick_picks), PlaybackSourceType.BROWSE, parentId)) else listOf(loadFailedItem(parentId))
                }
                MEDIA_LIKED_ID -> {
                    if (com.music.bitchord.data.innertube.Innertube.identity == null) {
                        listOf(createLoginPromptItem()).also { promptSignIn() }
                    } else {
                        val snapshot = snapshotLiked()
                        // Read before a refresh starts: it holds likedMutex for its whole
                        // network fetch, so waiting on the lock here stalled the tab.
                        var page = cachedLikedPage
                        var pageCookie = cachedLikedCookie
                        val songs = if (snapshot.isNotEmpty()) {
                            if (!isLikedFresh()) {
                                refreshFolderInBackground(session, browser, parentId, params) {
                                    cachedLikedSongs()?.size ?: 0
                                }
                            }
                            snapshot
                        } else {
                            val asked = com.music.bitchord.data.innertube.Innertube.identity
                            (cachedLikedSongs() ?: if (asked != com.music.bitchord.data.innertube.Innertube.identity && com.music.bitchord.data.innertube.Innertube.identity != null) cachedLikedSongs() else null).also {
                                page = cachedLikedPage
                                pageCookie = cachedLikedCookie
                            }
                        }
                        songs?.forEach { songCache[it.videoId] = it }
                        if (songs == null && com.music.bitchord.data.innertube.Innertube.identity == null) {
                            listOf(createLoginPromptItem()).also { promptSignIn() }
                        } else if (songs == null) {
                            listOf(loadFailedItem(parentId))
                        } else if (songs.isNotEmpty()) {
                            if (pageCookie != com.music.bitchord.data.innertube.Innertube.identity) listOf(unavailableItem(parentId))
                            else autoBrowseItems(
                                page?.songs ?: songs,
                                QueueSource(getString(R.string.auto_liked), PlaybackSourceType.BROWSE, YtMusicRepository.LIKED_MUSIC),
                                page?.continuation,
                                pageCookie,
                                withShuffle = true,
                            )
                        } else {
                            listOf(
                                createInfoItem(
                                    "msg:empty_liked",
                                    getString(R.string.auto_empty_liked_title),
                                    getString(R.string.auto_empty_liked_subtitle),
                                ),
                            )
                        }
                    }
                }
                MEDIA_DOWNLOADS_ID -> {
                    val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
                    downloaded.forEach { songCache[it.videoId] = it }
                    if (downloaded.isNotEmpty()) autoBrowseItems(downloaded, QueueSource(getString(R.string.downloads), PlaybackSourceType.BROWSE, parentId), cookie = null, withShuffle = true) else listOf(
                        createInfoItem(
                            "msg:empty_downloads",
                            getString(R.string.auto_empty_offline_title),
                            getString(R.string.auto_empty_offline_subtitle),
                        ),
                    )
                }
                MEDIA_PLAYLISTS_ID -> {
                    if (com.music.bitchord.data.innertube.Innertube.identity == null) {
                        listOf(createLoginPromptItem()).also { promptSignIn() }
                    } else {
                        val snapshot = snapshotPlaylistCards()
                        val playlists = if (snapshot.isNotEmpty()) {
                            if (!isPlaylistsFresh()) {
                                refreshFolderInBackground(session, browser, parentId, params) {
                                    cachedPlaylistCards()?.size ?: 0
                                }
                            }
                            snapshot
                        } else {
                            val asked = com.music.bitchord.data.innertube.Innertube.identity
                            cachedPlaylistCards() ?: if (asked != com.music.bitchord.data.innertube.Innertube.identity && com.music.bitchord.data.innertube.Innertube.identity != null) cachedPlaylistCards() else null
                        }
                        if (playlists == null && com.music.bitchord.data.innertube.Innertube.identity == null) {
                            listOf(createLoginPromptItem()).also { promptSignIn() }
                        } else if (playlists == null) {
                            listOf(loadFailedItem(parentId))
                        } else if (playlists.any { !it.isLikedMusic() }) {
                            // Liked Music is the Liked songs tab already, under that name.
                            playlists.filterNot { it.isLikedMusic() }.map(::shelfToGridPlaylistItem)
                        } else {
                            // Loaded, and there are none: no "check your connection" here.
                            listOf(createInfoItem("msg:empty_playlists", getString(R.string.auto_empty_playlists_title)))
                        }
                    }
                }
                MEDIA_LOCAL_MUSIC_ID -> {
                    val local = LocalMediaRepository.getLocalMusic(this@PlaybackService)
                    local.forEach { songCache[it.videoId] = it }
                    if (local.isNotEmpty()) {
                        autoBrowseItems(local, QueueSource(getString(R.string.local_music), PlaybackSourceType.BROWSE, parentId), cookie = null, withShuffle = true)
                    } else if (!LocalMediaRepository.hasStoragePermission(this@PlaybackService)) {
                        // Without the permission the scan sees nothing, which isn't "no files".
                        listOf(
                            createInfoItem(
                                "msg:local_permission",
                                getString(R.string.auto_local_permission_title),
                                getString(R.string.auto_local_permission_subtitle),
                            ),
                        )
                    } else {
                        listOf(
                            createInfoItem(
                                "msg:empty_local",
                                // Device files, not downloads: "download songs" was the wrong advice here.
                                getString(R.string.no_local_audio_found),
                            ),
                        )
                    }
                }
                else -> {
                    when {
                        // A mood or genre: its playlists as covers, one heading per YouTube shelf.
                        parseMoodMediaId(parentId) != null -> {
                            val (browseId, moodParams) = parseMoodMediaId(parentId)!!
                            val shelves = withTimeoutOrNull(4000L) { YtMusicRepository.moodGenreShelves(browseId, moodParams).getOrNull() }
                            val rows = shelves?.flatMap { shelf ->
                                // "Playlist • YouTube Music" on every tile only gets cut off; the title is enough.
                                shelf.items.filter { it.browseId != null }.map { shelfToGridPlaylistItem(it.copy(subtitle = "")).inGroup(shelf.title) }
                            }
                            when {
                                rows == null -> listOf(loadFailedItem(parentId))
                                rows.isEmpty() -> listOf(createInfoItem("msg:empty|$parentId", getString(R.string.nothing_to_explore)))
                                else -> rows
                            }
                        }
                        parentId.startsWith("playlist:") || parentId.startsWith("browse:") -> {
                            val id = parentId.substringAfter(':')
                            val browseId = if (parentId.startsWith("playlist:")) "VL$id" else id
                            val cookie = com.music.bitchord.data.innertube.Innertube.identity
                            val (songPage, artistName) = browsePage(id, browseId)
                            val rows = songPage?.let {
                                it.songs.forEach { song -> songCache[song.videoId] = song }
                                val source = QueueSource(
                                    artistName ?: it.header?.title ?: getString(R.string.playlists),
                                    PlaybackSourceType.BROWSE,
                                    browseId,
                                )
                                autoBrowseItems(it.songs, source, it.continuation, cookie, withShuffle = true).let { rows ->
                                    if (artistName == null) rows else rows.map { row ->
                                        // The Shuffle row leads, so a song row's index comes from its id.
                                        val index = parseAutoBrowseRowId(row.mediaId)?.index
                                        index?.let { i -> row.onArtistPage(it.songs[i], artistName) } ?: row
                                    }
                                }
                            }
                            // A blank list reads as broken; say what happened instead.
                            when {
                                rows == null -> listOf(loadFailedItem(parentId))
                                rows.isEmpty() -> listOf(
                                    createInfoItem(
                                        "msg:empty|$parentId",
                                        getString(if (parentId.startsWith("playlist:")) R.string.spotify_empty_tracks else R.string.no_results),
                                    ),
                                )
                                else -> rows
                            }
                        }
                        else -> {
                            val cachedSong = songCache[parentId]
                            if (cachedSong != null) {
                                listOf(cachedSong.toMediaItem())
                            } else {
                                listOf(unavailableItem(parentId))
                            }
                        }
                    }
                }
            }
            val returnParams = LibraryParams.Builder().setExtras(
                buildContentStyleBundle(
                    if (isGridFolder) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                    playableStyleFor(parentId),
                ),
            ).build()
            LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize).withInlineCovers().map { it.forCar() }), returnParams)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future(Dispatchers.IO) {
            if (mediaId.startsWith(AUTO_SHUFFLE_PREFIX)) {
                return@future LibraryResult.ofItem(shuffleRow(mediaId), null)
            }
            if (mediaId.startsWith("auto-browse:")) {
                val selection = runCatching { autoBrowseSelection(mediaId) }.getOrNull()
                if (selection != null) {
                    val (context, index) = selection
                    return@future LibraryResult.ofItem(
                        context.page.songs[index].toMediaItem().buildUpon().setMediaId(mediaId).build().forCar(), null,
                    )
                }
            }
            val item = when (mediaId) {
                MEDIA_ROOT_ID -> MediaItem.Builder()
                    .setMediaId(MEDIA_ROOT_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(getString(R.string.app_name))
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                            .build(),
                    ).build()
                MEDIA_RECENTS_ID -> createFolderItem(MEDIA_RECENTS_ID, getString(R.string.shelf_recents), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                MEDIA_QUICK_PICKS_ID -> createFolderItem(MEDIA_QUICK_PICKS_ID, getString(R.string.shelf_quick_picks), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                MEDIA_PLAYLISTS_ID -> createFolderItem(MEDIA_PLAYLISTS_ID, getString(R.string.playlists), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true)
                MEDIA_EXPLORE_ID -> createFolderItem(MEDIA_EXPLORE_ID, getString(R.string.explore), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                MEDIA_MORE_ID -> createFolderItem(MEDIA_MORE_ID, getString(R.string.library), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                MEDIA_LIKED_ID -> createFolderItem(MEDIA_LIKED_ID, getString(R.string.auto_liked), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                MEDIA_DOWNLOADS_ID -> createFolderItem(MEDIA_DOWNLOADS_ID, getString(R.string.downloads))
                MEDIA_LOCAL_MUSIC_ID -> createFolderItem(MEDIA_LOCAL_MUSIC_ID, getString(R.string.local_music))
                "msg:login_required" -> createLoginPromptItem()
                MEDIA_RESUME_ID -> resumeItem() ?: unavailableItem(mediaId)
                MEDIA_PARTY_ID -> partyFolderItem() ?: unavailableItem(mediaId)
                MEDIA_PARTY_LISTENERS_ID -> partyInviteTile() ?: unavailableItem(mediaId)
                else -> {
                    if (mediaId.startsWith("msg:")) {
                        createInfoItem(
                            mediaId,
                            getString(R.string.auto_unavailable_title),
                            getString(R.string.auto_unavailable_subtitle),
                        )
                    } else {
                        val cached = songCache[mediaId]
                        if (cached != null) {
                            cached.toMediaItem()
                        } else if (mediaId.startsWith("playlist:") || mediaId.startsWith("browse:")) {
                            // The folder's real name when this session has shown it, from search or the playlist grid.
                            val browseId = mediaId.substringAfter(':')
                            searchRanked.values.asSequence().flatten().mapNotNull { (it as? SearchResult.Browse)?.item }.firstOrNull { it.browseId == browseId }
                                ?.let(::browseItemToGridItem)
                                ?: snapshotPlaylistCards().map(::shelfToGridPlaylistItem).firstOrNull { it.mediaId == mediaId }
                                ?: createGridPlaylistItem(
                                mediaId = mediaId,
                                title = getString(if (mediaId.contains("MPREb_")) R.string.song_info_album else R.string.playlists),
                                mediaType = if (mediaId.contains("MPREb_")) MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS else MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                            )
                        } else if (parseMoodMediaId(mediaId) != null) {
                            val title = cachedExplore?.second?.flatMap { it.items }
                                ?.firstOrNull { moodMediaId(it.browseId, it.params) == mediaId }?.title
                            createFolderItem(mediaId, title ?: getString(R.string.explore), mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, isGrid = true)
                        } else {
                            unavailableItem(mediaId)
                        }
                    }
                }
            }
            LibraryResult.ofItem(item.forCar(), null)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future(Dispatchers.IO) {
            // 1. If player currently holds items in its queue, resume from it.
            // On Main: ExoPlayer throws when read off its own thread, which
            // failed this whole callback before any fallback below could run.
            val fromQueue = withContext(Dispatchers.Main) {
                val activePlayer = player
                if (activePlayer == null || activePlayer.mediaItemCount == 0) return@withContext null
                // A head unit gets the same bounded window used for queue
                // restoration, not a multi-megabyte Binder payload of thousands
                // of fully-described MediaItems.
                val count = activePlayer.mediaItemCount
                val currentIndex = activePlayer.currentMediaItemIndex.coerceIn(0, count - 1)
                val window = LastPlayed.window(count, currentIndex)
                MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(window.map { activePlayer.getMediaItemAt(it) }),
                    currentIndex - window.first,
                    activePlayer.currentPosition.coerceAtLeast(0L),
                )
            }
            if (fromQueue != null) return@future fromQueue

            // 2. Fallback to local downloaded songs (offline-ready). Capped, as is
            // the device library below: this answers a headset's play button
            // with nothing queued, which has no use for the whole collection.
            val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
            if (downloaded.isNotEmpty()) {
                val items = downloaded.take(BoundedQueuePlanner.MAX_PHYSICAL_CONTEXT).map { it.toMediaItem() }
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(items),
                    0,
                    0L,
                )
            }

            // 3. Fallback to device local music
            val localSongs = LocalMediaRepository.getLocalMusic(this@PlaybackService)
            if (localSongs.isNotEmpty()) {
                val items = localSongs.take(BoundedQueuePlanner.MAX_PHYSICAL_CONTEXT).map { it.toMediaItem() }
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(items),
                    0,
                    0L,
                )
            }

            // 4. Fallback to Quick Picks / Home shelves. Not for System UI's resume card,
            // which only wants something to show: no network fetch until someone presses play.
            val fallbackSongs = if (!isForPlayback) emptyList() else try {
                withTimeoutOrNull(2500L) {
                    // Songs only: a shelf's album or artist card has no stream, and the
                    // player rejects an item without one.
                    cachedHomeFeed()?.shelves?.flatMap { shelf ->
                        shelf.items.mapNotNull { it.toSongOrNull()?.toMediaItem() }
                    }?.distinctBy { it.mediaId }
                } ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }

            if (fallbackSongs.isNotEmpty()) {
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(fallbackSongs),
                    0,
                    0L,
                )
            }

            // Return empty instead of throwing an unhandled exception to prevent crash
            MediaSession.MediaItemsWithStartPosition(
                ImmutableList.of(),
                0,
                0L,
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future(Dispatchers.IO) {
            val ranked = searchAll(query)
            storeSearchResults(query, ranked)
            // A hint only; the offline scan behind an empty result runs once, in onGetSearchResult.
            val count = ranked.size.coerceAtLeast(1)
            withContext(Dispatchers.Main) { session.notifySearchResultChanged(browser, query, count, params) }
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
            val justEmpty = SystemClock.elapsedRealtime() - (searchEmptyAt[query] ?: Long.MIN_VALUE / 2) < FAILURE_MEMO_MS
            val ranked = searchRanked[query]
                ?: if (justEmpty) emptyList() else searchAll(query).also { storeSearchResults(query, it) }
            val items = searchItems(query, ranked)
            LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize).withInlineCovers().map { it.forCar() }), params)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future(Dispatchers.IO) {
            try {
                setMediaItemsFor(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: PlayedInPlaceException) {
                // Not a failure: the queue is playing. Failing the request only stops
                // Media3 from replacing that queue with a copy of itself.
                throw e
            } catch (e: Exception) {
                // A failed request keeps the queue as it was; without this the car just did nothing.
                if (e is PartyLockedException) {
                    reportPartyLocked()
                    throw e
                }
                reportCarError(
                    getString(
                        when (e) {
                            is ExpiredBrowseContextException -> R.string.auto_unavailable_subtitle
                            is NothingToPlayException -> R.string.no_results
                            else -> R.string.auto_unavailable_title
                        },
                    ),
                )
                throw e
            }
        }

        private suspend fun setMediaItemsFor(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): MediaSession.MediaItemsWithStartPosition {
            val selected = (if (startIndex in mediaItems.indices) mediaItems[startIndex] else null)
                ?: mediaItems.singleOrNull()
                ?: mediaItems.firstOrNull { it.mediaId.startsWith("auto-browse:") || it.mediaId.startsWith(AUTO_SHUFFLE_PREFIX) }
            // The resume card picks up the queue where it stopped, not that one track alone;
            // so does a voice "play music", which arrives as one item with no id and no query.
            if (selected?.mediaId == MEDIA_RESUME_ID ||
                (
                    mediaItems.size == 1 && selected?.mediaId.isNullOrEmpty() &&
                        selected?.requestMetadata?.searchQuery.isNullOrBlank() &&
                        selected?.requestMetadata?.mediaUri == null && selected?.localConfiguration == null
                    )
            ) {
                // onCreate restores the saved queue, so there usually is one: just play it.
                // Handing Media3 a copy would reload the current track and cut the queue
                // down to its resumption window.
                val restarted = withContext(Dispatchers.Main) {
                    val active = mediaSession.player
                    if (active.mediaItemCount == 0) return@withContext null
                    // "Play music" on an ended queue starts it again from the top. The player
                    // keeps only 25 songs behind the current one, so a context is rebuilt from
                    // its registry record. The resume card instead replays the song it shows,
                    // which is what Media3's play-button handling does on its own.
                    if (active.playbackState == Player.STATE_ENDED && selected?.mediaId != MEDIA_RESUME_ID) {
                        restartEndedContext()?.let { return@withContext it }
                        active.seekToDefaultPosition(0)
                    }
                    androidx.media3.common.util.Util.handlePlayButtonAction(active)
                    throw PlayedInPlaceException()
                }
                if (restarted != null) return restarted
                return onPlaybackResumption(mediaSession, controller, isForPlayback = true).await()
                    .also { if (it.mediaItems.isEmpty()) throw NothingToPlayException() }
            }
            // A party guest whose host locked the controls can't replace the queue. Refused
            // here, before any path below prepares a context or clears the one the guest
            // returns to after the party; the wrapped player would only drop it silently.
            if (controller.packageName != packageName && ListenTogether.state.value.controlsLocked) {
                throw PartyLockedException()
            }
            val shuffleAll = selected?.mediaId?.startsWith(AUTO_SHUFFLE_PREFIX) == true
            if (selected?.mediaId?.startsWith("auto-browse:") == true || shuffleAll) {
                // An expired row throws here; onSetMediaItems reports it and the
                // failed future keeps the active queue.
                val (context, index) = try {
                    if (shuffleAll) autoShuffleSelection(selected!!.mediaId) else autoBrowseSelection(selected!!.mediaId)
                } catch (expired: ExpiredBrowseContextException) {
                    // A row from a list this run no longer holds: the Google app's "For you"
                    // card keeps rows across restarts. Its list is loaded again, and the same
                    // row played from that.
                    val fresh = refreshedRow(mediaSession, controller, selected!!.mediaId) ?: throw expired
                    return setMediaItemsFor(mediaSession, controller, listOf(fresh), 0, startPositionMs)
                }
                require(!context.page.songs[index].isUnresolvedSpotify) { "Selected track is unavailable" }
                val bounded = withContext(Dispatchers.Main) {
                    if (context.cookie != null && context.cookie != com.music.bitchord.data.innertube.Innertube.identity) throw ExpiredBrowseContextException()
                    // As the phone's playlist Shuffle button: shuffle on, for the queue about to start.
                    if (shuffleAll) QueueShuffle.enableForNextQueue()
                    if (CastController.state.value.casting || castPlayback.active) return@withContext null
                    val token = BoundedContextRequests.put(
                        BoundedContextRequests.Request(
                            songs = context.page.songs,
                            startIndex = index,
                            source = context.source,
                            continuationToken = context.page.continuation,
                            shuffle = QueueShuffle.enabled.value,
                        ),
                    )
                    val request = checkNotNull(BoundedContextRequests.take(token))
                    val result = prepareBoundedContext(request)
                    if (result == null) {
                        BoundedContextRequests.discard(token)
                        error("Player unavailable or browse context contains no playable tracks")
                    }
                    MediaSession.MediaItemsWithStartPosition(
                        result.mediaItems, result.startIndex, startPositionMs.coerceAtLeast(0L),
                    )
                }
                if (bounded != null) return bounded
                // Cast uses an explicit queue. Resolve browser-only ids to real tracks.
                val songs = context.page.songs
                val castIndex = if (shuffleAll) 0 else (0 until index).count { !songs[it].isUnresolvedSpotify }
                val items = songs.filterNot { it.isUnresolvedSpotify }.map { it.toMediaItem() }
                    .let { if (shuffleAll) it.shuffled() else it }
                withContext(Dispatchers.Main) { clearBoundedContext() }
                return MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(items), castIndex, startPositionMs.coerceAtLeast(0L),
                )
            }
            val resolved = resolveMediaItems(mediaItems)
            // Nothing playable (offline voice, an empty search): fail and keep the queue,
            // rather than hand the player items with no stream.
            if (resolved.isEmpty()) throw NothingToPlayException()
            // A new plain queue replaces whatever album was playing, as the phone's own
            // playSongs does; left registered, that album topped itself up behind it.
            // Not for the app itself: playSongs has cleared it already and set up the
            // canonical order a second clear would wipe.
            if (controller.packageName != packageName) {
                withContext(Dispatchers.Main) { clearBoundedContext() }
            }
            val validIndex = startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0))
            return MediaSession.MediaItemsWithStartPosition(
                ImmutableList.copyOf(resolved),
                validIndex,
                startPositionMs.coerceAtLeast(0L),
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = scope.future(Dispatchers.IO) {
            resolveMediaItems(mediaItems).also {
                if (it.isEmpty() && mediaItems.isNotEmpty()) {
                    val first = mediaItems.first()
                    reportCarError(
                        getString(
                            when {
                                !first.requestMetadata.searchQuery.isNullOrBlank() -> R.string.no_results
                                first.mediaId.startsWith("playlist:") || first.mediaId.startsWith("browse:") ->
                                    R.string.auto_empty_playlists_subtitle
                                else -> R.string.auto_unavailable_subtitle
                            },
                        ),
                    )
                }
            }
        }

        private fun autoBrowseSelection(mediaId: String): Pair<AutoBrowseContext, Int> {
            val row = requireNotNull(parseAutoBrowseRowId(mediaId)) { "Invalid browse id" }
            val context = synchronized(autoBrowseContexts) { autoBrowseContexts[row.token] }
            if (context == null) throw ExpiredBrowseContextException()
            if (context.cookie != null && context.cookie != com.music.bitchord.data.innertube.Innertube.identity) throw ExpiredBrowseContextException()
            val index = row.index
            require(index in context.page.songs.indices) { "Invalid browse index" }
            return context to index
        }

        /**
         * [mediaId]'s row again, from its list loaded afresh under the account signed in now:
         * the Shuffle row, or the row for the same song. A song no longer in that list plays on
         * its own if this run knows it; null when there's nothing to recover.
         */
        private suspend fun refreshedRow(session: MediaSession, controller: MediaSession.ControllerInfo, mediaId: String): MediaItem? {
            val library = session as? MediaLibrarySession ?: return null
            val shuffle = parseAutoShuffleId(mediaId)
            val row = parseAutoBrowseRowId(mediaId)
            val rows = (shuffle?.second ?: row?.parentId)?.let { parent ->
                runCatching { onGetChildren(library, controller, parent, 0, Int.MAX_VALUE, null).await().value }.getOrNull()
            }.orEmpty()
            if (shuffle != null) return rows.firstOrNull { parseAutoShuffleId(it.mediaId) != null }
            val videoId = row?.videoId ?: return null
            return rows.firstOrNull { parseAutoBrowseRowId(it.mediaId)?.videoId == videoId }
                ?: songCache[videoId]?.toMediaItem()
        }

        /** A Shuffle row's list, and the random song it starts from. */
        private fun autoShuffleSelection(mediaId: String): Pair<AutoBrowseContext, Int> {
            val token = requireNotNull(parseAutoShuffleId(mediaId)) { "Invalid shuffle id" }.first
            val context = synchronized(autoBrowseContexts) { autoBrowseContexts[token] }
                ?: throw ExpiredBrowseContextException()
            if (context.cookie != null && context.cookie != com.music.bitchord.data.innertube.Innertube.identity) throw ExpiredBrowseContextException()
            val index = shuffleStartIndex(context.page.songs) ?: throw NothingToPlayException()
            return context to index
        }

        private suspend fun resolveMediaItems(mediaItems: List<MediaItem>): List<MediaItem> {
            val resolved = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                val id = item.mediaId
                val searchQuery = item.requestMetadata.searchQuery
                when {
                    // Adding one browsed track to an existing queue must resolve
                    // the browser-only id too, without replacing that queue.
                    id.startsWith("auto-browse:") -> {
                        val selection = runCatching { autoBrowseSelection(id) }.getOrNull()
                        if (selection != null) {
                            val (context, index) = selection
                            resolved.add(context.page.songs[index].toMediaItem())
                        }
                    }
                    !searchQuery.isNullOrBlank() -> {
                        resolved.addAll(voiceSongs(searchQuery).map { it.toMediaItem() })
                    }
                    id.startsWith("playlist:") -> {
                        val playlistId = id.removePrefix("playlist:")
                        val songs = try {
                            withTimeoutOrNull(3000L) {
                                YtMusicRepository.browseSongs("VL$playlistId").getOrNull()?.songs
                                    ?: YtMusicRepository.browseSongs(playlistId).getOrNull()?.songs
                            } ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id.startsWith("browse:") -> {
                        val browseId = id.removePrefix("browse:")
                        val songs = try {
                            withTimeoutOrNull(3000L) {
                                YtMusicRepository.browseSongs(browseId).getOrNull()?.songs
                            } ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_RESUME_ID -> {
                        LastPlayed.load()?.let { resolved.add(it.songs[it.index].toMediaItem()) }
                    }
                    id == MEDIA_ROOT_ID || id == MEDIA_RECENTS_ID -> {
                        val songs = cachedRecentsSongs().orEmpty()
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_QUICK_PICKS_ID -> {
                        val songs = cachedQuickPicksSongs().orEmpty()
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_LIKED_ID -> {
                        val songs = cachedLikedSongs().orEmpty()
                        if (songs.isNotEmpty()) {
                            resolved.addAll(songs.map { it.toMediaItem() })
                        }
                    }
                    id == MEDIA_DOWNLOADS_ID -> {
                        val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
                        downloaded.forEach { songCache[it.videoId] = it }
                        resolved.addAll(downloaded.map { it.toMediaItem() })
                    }
                    id == MEDIA_PLAYLISTS_ID -> {
                        val songs = try {
                            withTimeoutOrNull(2500L) {
                                val playlists = YtMusicRepository.userPlaylists().getOrNull() ?: emptyList()
                                val first = playlists.firstOrNull()
                                if (first != null) {
                                    YtMusicRepository.browseSongs("VL${first.playlistId}").getOrNull()?.songs
                                        ?: YtMusicRepository.browseSongs(first.playlistId).getOrNull()?.songs
                                } else null
                            } ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_LOCAL_MUSIC_ID -> {
                        val local = LocalMediaRepository.getLocalMusic(this@PlaybackService)
                        local.forEach { songCache[it.videoId] = it }
                        resolved.addAll(local.map { it.toMediaItem() })
                    }
                    // A fully described queue item from the app itself: keep its tier, entry id
                    // and source instead of rebuilding it from what car browsing cached.
                    item.mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID) != null -> {
                        resolved.add(if (item.localConfiguration != null) item else item.toSong().toMediaItem())
                    }
                    songCache.containsKey(id) -> {
                        resolved.add(songCache[id]!!.toMediaItem())
                    }
                    item.localConfiguration != null -> {
                        resolved.add(item)
                    }
                    item.requestMetadata.mediaUri != null -> {
                        val uri = item.requestMetadata.mediaUri!!
                        val videoId = uri.getQueryParameter("v") ?: uri.lastPathSegment.orEmpty()
                        if (videoId.isNotEmpty() && !videoId.startsWith("http")) {
                            val cached = songCache[videoId]
                            if (cached != null) {
                                resolved.add(cached.toMediaItem())
                            } else {
                                resolved.add(Song(videoId = videoId, title = item.mediaMetadata.title?.toString() ?: videoId, artist = item.mediaMetadata.artist?.toString() ?: getString(R.string.unknown_artist), thumbnailUrl = null).toMediaItem())
                            }
                        } else {
                            resolved.add(item.buildUpon().setUri(uri).build())
                        }
                    }
                    else -> {
                        val cached = songCache[id]
                        if (cached != null) {
                            resolved.add(cached.toMediaItem())
                        } else {
                            val song = item.toSong()
                            resolved.add(song.toMediaItem())
                        }
                    }
                }
            }
            // Never the unresolved originals: they carry no stream, so the player would just stall.
            return resolved
        }
    }

    private fun buildContentStyleBundle(browsableHint: Int, playableHint: Int): Bundle =
        Bundle().apply {
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY, playableHint)
            putInt("android.media.extras.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.extras.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED_AX, true)
        }

    private fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (page < 0 || pageSize <= 0 || items.isEmpty()) return emptyList()
        val safePageSize = pageSize.coerceAtMost(MAX_AUTO_PAGE_SIZE)
        // Offsets follow the size asked for, so a client paging by 100 never gets
        // overlapping pages; it gets the first MAX_AUTO_PAGE_SIZE of each.
        val fromLong = page.toLong() * pageSize.toLong()
        if (fromLong >= items.size.toLong()) return emptyList()
        val from = fromLong.toInt()
        val to = (fromLong + safePageSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(from, to)
    }

    private fun createGridPlaylistItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUrl: String? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtworkUri(artworkUrl?.artworkAt(NOTIFICATION_ART_PX)?.let(Uri::parse))
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(mediaType)
                .setExtras(buildContentStyleBundle(CONTENT_STYLE_GRID_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                .build(),
        )
        .build()

    /**
     * Under an artist's own name every row saying that name again is noise: the album
     * says more, and a collaboration keeps its credits.
     */
    private fun MediaItem.onArtistPage(song: Song, artistName: String): MediaItem {
        val subtitle = song.albumName?.takeIf { it.isNotBlank() && it != song.title }
            ?: song.artist.takeUnless { it.equals(artistName, ignoreCase = true) }
        // Without a display title Media3 fills the row from title, artist and album in turn,
        // so the artist (or a single's own name) would come back as the subtitle.
        return buildUpon().setMediaMetadata(
            mediaMetadata.buildUpon().setDisplayTitle(song.title).setSubtitle(subtitle).build(),
        ).build()
    }

    private fun ShelfItem.isLikedMusic(): Boolean = browseId == "VLLM" || browseId == "LM"

    private fun shelfToGridPlaylistItem(playlist: ShelfItem): MediaItem {
        val browseId = playlist.browseId ?: "VL${playlist.videoId}"
        val mediaId = if (browseId.startsWith("VL")) "playlist:${browseId.removePrefix("VL")}" else "browse:$browseId"
        return createGridPlaylistItem(
            mediaId = mediaId,
            title = playlist.title,
            subtitle = playlist.subtitle,
            artworkUrl = playlist.thumbnailUrl,
        )
    }

    /** Songs and albums/artists/playlists in YouTube's own ranking, so a top-hit artist leads. */
    private suspend fun searchAll(query: String): List<SearchResult> {
        val safeQuery = query.trim().take(MAX_AUTO_SEARCH_QUERY_CHARS)
        if (safeQuery.isEmpty()) return emptyList()
        val results = try {
            withTimeoutOrNull(3_500L) {
                YtMusicRepository.search(safeQuery, SearchFilter.ALL).getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        return results.filter { it.song != null || it is SearchResult.Browse }
            .distinctBy { it.song?.videoId ?: (it as SearchResult.Browse).item.browseId }
    }

    private val SearchResult.song: Song?
        get() = (this as? SearchResult.Track)?.song ?: (this as? SearchResult.TopTrack)?.song

    private fun storeSearchResults(query: String, ranked: List<SearchResult>) {
        // An empty result is usually no signal: not cached (that would hide the real
        // one later), only remembered briefly so the result page doesn't search again.
        if (ranked.isEmpty()) {
            if (searchEmptyAt.size >= MAX_AUTO_SEARCH_CACHE_ENTRIES) searchEmptyAt.clear()
            searchEmptyAt[query] = SystemClock.elapsedRealtime()
            return
        }
        while (searchRanked.size >= MAX_AUTO_SEARCH_CACHE_ENTRIES) {
            searchRanked.remove(searchRanked.keys.firstOrNull() ?: break)
        }
        searchRanked[query] = ranked
        ranked.forEach { r -> r.song?.let { songCache[it.videoId] = it } }
    }

    /**
     * What the car lists for a search: YouTube's results, else matching downloads
     * and device files (which play with no signal), else a "No results" row.
     *
     * Sectioned with a header each; a header groups only consecutive rows, so results are
     * gathered by kind. A top artist or album leads on its own, then Songs, since a driver
     * mostly searches to play; the other kinds follow in YouTube's ranking. Gathering every
     * artist into the top hit's section put look-alike artists above the songs.
     */
    private suspend fun searchItems(query: String, ranked: List<SearchResult>): List<MediaItem> {
        val top = (ranked.firstOrNull() as? SearchResult.Browse)?.takeIf { it.song == null }
        val topTitle = when (top?.item?.type) {
            BrowseType.ARTIST -> R.string.top_artist
            BrowseType.ALBUM -> R.string.top_album
            else -> null
        }
        val lead = if (topTitle != null) listOf(topTitle to listOf<SearchResult>(top!!)) else emptyList()
        val rest = (if (topTitle != null) ranked.drop(1) else ranked).groupBy(::searchSectionOf).toList()
            .sortedBy { (section, _) -> if (section == R.string.songs) 0 else 1 }
        return (lead + rest).flatMap { (section, results) ->
            results.map { r ->
                val item = r.song?.toMediaItem() ?: browseItemToGridItem((r as SearchResult.Browse).item)
                section?.let { item.inGroup(getString(it)) } ?: item
            }
        }
            .ifEmpty { offlineMatches(query).map { it.toMediaItem() } }
            .ifEmpty { listOf(createInfoItem("msg:no_results", getString(R.string.no_results))) }
    }

    /** The section a search result is listed under; null for kinds with no heading of their own. */
    private fun searchSectionOf(result: SearchResult): Int? = when {
        result.song?.isPodcast == true -> R.string.episodes
        result.song != null -> R.string.songs
        else -> when ((result as SearchResult.Browse).item.type) {
            BrowseType.ARTIST -> R.string.artists
            BrowseType.ALBUM -> R.string.albums
            BrowseType.PLAYLIST -> R.string.playlists
            else -> null
        }
    }

    /** Android Auto's section header for consecutive rows sharing [title]. */
    private fun MediaItem.inGroup(title: String): MediaItem = buildUpon().setMediaMetadata(
        mediaMetadata.buildUpon().setExtras(
            Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply { putString(CONTENT_STYLE_GROUP_TITLE, title) },
        ).build(),
    ).build()

    /** Downloads and device files whose title and artist hold every word of [query]. */
    private suspend fun offlineMatches(query: String): List<Song> {
        if (query.isBlank()) return emptyList()
        return (Downloads.getDownloadedSongs(this) + LocalMediaRepository.getLocalMusic(this))
            .filter { offlineQueryMatches(query, it.title, it.artist) }
            // Best first: voice plays the top row, and "One by U2" should mean U2's One.
            .sortedByDescending { offlineMatchScore(query, it.title, it.artist) }
            .distinctBy { it.videoId }
            .take(MAX_AUTO_PAGE_SIZE)
            .onEach { songCache[it.videoId] = it }
    }

    /**
     * A voice request's queue. "Play <artist|album|playlist>" plays that top hit's
     * songs; anything else, a song search; with no signal, matching offline songs.
     */
    private suspend fun voiceSongs(query: String): List<Song> = coroutineScope {
        val songSearch = async {
            withTimeoutOrNull(3000L) {
                runCatching { YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull() }.getOrNull()
                    ?.mapNotNull { (it as? SearchResult.Track)?.song }
            }.orEmpty()
        }
        val ranked = searchRanked[query] ?: searchAll(query).also { storeSearchResults(query, it) }
        val topHit = (ranked.firstOrNull() as? SearchResult.Browse)?.item
        val fromTopHit = topHit?.let { browsePage(it.browseId).first?.songs }.orEmpty()
        if (fromTopHit.isNotEmpty()) songSearch.cancel()
        fromTopHit.ifEmpty { songSearch.await() }
            .ifEmpty { offlineMatches(query) }
            .onEach { songCache[it.videoId] = it }
    }

    private val browsePages = ShortLivedCache<String, Pair<YtMusicRepository.SongPage, String?>>(
        ttlMs = 60_000L,
        maxEntries = 8,
        now = SystemClock::elapsedRealtime,
    )

    /** [fetchBrowsePage], served again for a minute: the car often goes back and reopens a list. */
    private suspend fun browsePage(id: String, browseId: String = id): Pair<YtMusicRepository.SongPage?, String?> {
        // Keyed by account too, so a switch never shows the last account's list (VLLM, private
        // playlists); and only kept if the account didn't change during the fetch.
        val identity = com.music.bitchord.data.innertube.Innertube.identity
        val key = "$identity|$id|$browseId"
        browsePages.get(key)?.let { return it }
        val (page, artistName, complete) = fetchBrowsePage(id, browseId)
        // A blip's empty page or an artist's top-songs fallback is worth retrying on the next open.
        if (complete && page != null && page.songs.isNotEmpty() &&
            identity == com.music.bitchord.data.innertube.Innertube.identity
        ) {
            browsePages.put(key, page to artistName)
        }
        return page to artistName
    }

    /**
     * A browse folder's first page of songs, plus the artist's name when [id] is
     * an artist; a null page when it didn't load in time.
     */
    /** The page, the artist's name for an artist, and false when the page is only a fallback. */
    private suspend fun fetchBrowsePage(id: String, browseId: String): Triple<YtMusicRepository.SongPage?, String?, Boolean> {
        var artistName: String? = null
        var complete = true
        val page = withTimeoutOrNull(2500L) {
            // An artist has no track list of its own: its landing page links one,
            // and carries its top songs meanwhile.
            if (id.startsWith("UC")) {
                val landing = YtMusicRepository.artistLanding(id).getOrNull() ?: return@withTimeoutOrNull null
                artistName = landing.name
                landing.moreSongsBrowseId
                    ?.let { withTimeoutOrNull(1500L) { YtMusicRepository.browseSongs(it).getOrNull() } }
                    ?.takeIf { it.songs.isNotEmpty() }
                    ?: YtMusicRepository.SongPage(landing.songs, null).also { complete = false }
            } else {
                YtMusicRepository.browseSongs(browseId).getOrNull()
                    ?: if (browseId != id) YtMusicRepository.browseSongs(id).getOrNull() else null
            }
        }
        return Triple(page, artistName, complete)
    }

    private fun browseItemToGridItem(item: BrowseItem): MediaItem = createGridPlaylistItem(
        mediaId = "browse:${item.browseId}",
        title = item.title,
        subtitle = item.subtitle,
        artworkUrl = item.thumbnailUrl,
        mediaType = when (item.type) {
            BrowseType.ALBUM -> MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS
            BrowseType.ARTIST -> MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS
            else -> MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
        },
    )

    /**
     * How a folder's songs are laid out. Quick picks and Recents are for browsing by eye,
     * so a grid of large covers; everything long (Liked songs, playlists, downloads)
     * stays a list, which reads and scrolls better past a screenful.
     */
    private fun playableStyleFor(folderId: String): Int =
        if (folderId == MEDIA_QUICK_PICKS_ID || folderId == MEDIA_RECENTS_ID) CONTENT_STYLE_GRID_ITEM_HINT_VALUE
        else CONTENT_STYLE_LIST_ITEM_HINT_VALUE

    private fun createFolderItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        isGrid: Boolean = false,
    ): MediaItem {
        val style = if (isGrid) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE
        val extras = buildContentStyleBundle(style, playableStyleFor(mediaId))
        // Root tabs and Library's rows draw an icon beside their label on the head unit.
        val icon = when (mediaId) {
            MEDIA_QUICK_PICKS_ID -> R.drawable.ic_auto_tab_quick_picks
            MEDIA_RECENTS_ID -> R.drawable.ic_auto_tab_recent
            MEDIA_LIKED_ID -> R.drawable.ic_auto_tab_liked
            MEDIA_MORE_ID -> R.drawable.ic_auto_tab_library
            MEDIA_PLAYLISTS_ID -> R.drawable.ic_auto_row_playlists
            MEDIA_EXPLORE_ID -> R.drawable.ic_auto_row_explore
            MEDIA_DOWNLOADS_ID -> R.drawable.ic_auto_row_downloads
            MEDIA_LOCAL_MUSIC_ID -> R.drawable.ic_auto_row_on_device
            MEDIA_PARTY_ID -> R.drawable.ic_auto_row_party
            else -> null
        }
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(icon?.let { Uri.parse("android.resource://$packageName/$it") })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(if (isGrid && mediaType == MediaMetadata.MEDIA_TYPE_FOLDER_MIXED) MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS else mediaType)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private fun ShelfItem.toSongOrNull(): Song? {
        val id = videoId ?: return null
        return Song(
            videoId = id,
            title = title,
            artist = InnertubeParser.artistFromSubtitle(subtitle),
            thumbnailUrl = thumbnailUrl,
        )
    }

    private fun createLoginPromptItem(): MediaItem =
        createInfoItem("msg:login_required", getString(R.string.auto_login_title), getString(R.string.auto_login_subtitle))

    private fun createInfoItem(mediaId: String, title: String, subtitle: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .setExtras(
                        buildContentStyleBundle(CONTENT_STYLE_LIST_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE).apply {
                            // Always a row, even in a grid folder (Quick picks, the party): as a tile
                            // it's a cover-sized warning sign with its words cut off.
                            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
                        },
                    )
                    .build(),
            )
            .build()

    /**
     * The ended bounded context played again from its first song, rebuilt from the
     * registry's full record rather than the player's trimmed window. Main thread.
     */
    private fun restartEndedContext(): MediaSession.MediaItemsWithStartPosition? {
        // In a party the shared queue is PartySync's to change, not this request's.
        if (ListenTogether.state.value.inParty) return null
        val context = boundedContextRegistry.snapshot()
            ?.takeIf { it.contextToken == boundedContextToken && it.songs.isNotEmpty() } ?: return null
        val first = context.songs.first()
        val source = boundedContextSource ?: QueueSource(
            first.playbackSource ?: return null,
            first.playbackSourceType ?: return null,
            first.playbackSourceId,
        )
        val token = BoundedContextRequests.put(
            BoundedContextRequests.Request(
                songs = context.songs,
                startIndex = 0,
                source = source,
                continuationToken = context.continuationToken,
                shuffle = QueueShuffle.enabled.value,
            ),
        )
        val result = prepareBoundedContext(checkNotNull(BoundedContextRequests.take(token)))
        if (result == null) {
            BoundedContextRequests.discard(token)
            return null
        }
        return MediaSession.MediaItemsWithStartPosition(result.mediaItems, result.startIndex, 0L)
    }

    /**
     * The party, SharePlay-style: first a large tile with the invite QR, so a passenger
     * can scan it off the car screen and join from their own phone; then who's listening.
     */
    private fun partyItems(): List<MediaItem> =
        if (!ListenTogether.state.value.inParty) listOf(createInfoItem("msg:party_ended", getString(R.string.auto_party_ended)))
        else listOfNotNull(partyInviteTile()) + partyListeners()

    /** Library's party row, with how many are listening; null when there's no party. */
    private fun partyFolderItem(): MediaItem? {
        val state = ListenTogether.state.value
        if (!state.inParty) return null
        val listening = if (state.connection != ListenTogether.Connection.LIVE) {
            getString(R.string.listen_together_reconnecting)
        } else {
            getString(R.string.listen_together_listening, state.members.size, state.maxMembers)
        }
        return createFolderItem(MEDIA_PARTY_ID, getString(R.string.listen_together), subtitle = listening, mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, isGrid = true)
    }

    private fun partyInviteTile(): MediaItem? {
        val code = ListenTogether.state.value.code ?: return null
        return MediaItem.Builder()
            .setMediaId(MEDIA_PARTY_LISTENERS_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    // Short enough not to be cut off under a grid tile.
                    .setTitle(getString(R.string.listen_together_scan_qr))
                    .setSubtitle(code)
                    .setArtworkUri(Uri.parse(CarArtwork.QR_PREFIX + ListenTogether.inviteLink(code)))
                    // Browsable so the car draws it as a grid tile, big enough to scan; it opens the listeners.
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(buildContentStyleBundle(CONTENT_STYLE_LIST_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                    .build(),
            )
            .build()
    }

    /** Who's in the party: Host, You and Away as the phone's member list shows them. */
    private fun partyListeners(): List<MediaItem> {
        val state = ListenTogether.state.value
        if (!state.inParty) return emptyList()
        return state.members.map { member ->
            val tags = listOfNotNull(
                getString(R.string.listen_together_host).takeIf { member.isHost },
                getString(R.string.listen_together_you).takeIf { member.memberId == state.you?.memberId },
                getString(R.string.listen_together_away).takeIf { !member.connected },
            )
            val row = createInfoItem("msg:party_member|${member.memberId}", member.displayName, tags.joinToString(" · ").ifEmpty { null })
            // An info row, so a list row under the QR's tile: a name with a small avatar.
            row.buildUpon()
                .setMediaMetadata(row.mediaMetadata.buildUpon().setArtworkUri(member.avatarUrl?.let(Uri::parse)).build())
                .build()
        }
    }

    /** Now Playing's "Create a party": the same party the phone's Listen together starts. */
    private fun startPartyFromCar() {
        if (ListenTogether.state.value.inParty || partyStartJob?.isActive == true) return
        if (!ListenTogether.canJoin()) {
            promptSignIn()
            return
        }
        partyStartJob = scope.launch {
            try {
                ListenTogether.createParty().onFailure { e ->
                    if ((e as? ListenTogether.PartyException)?.code == "not_signed_in") promptSignIn()
                    else reportCarError(getString(R.string.auto_unavailable_title))
                }
            } finally {
                partyStartJob = null
                refreshCustomLayouts()
            }
        }
        refreshCustomLayouts()
    }

    private var partyStartJob: Job? = null

    /**
     * Leaving takes two taps a few seconds apart: the car has no way back in (no join,
     * and the QR goes with the party), and the button sits beside Like and Shuffle.
     */
    private fun leavePartyFromCar() {
        if (!ListenTogether.state.value.inParty) return
        val now = SystemClock.elapsedRealtime()
        if (now < partyLeaveArmedUntil) {
            partyLeaveArmedUntil = 0L
            refreshCustomLayouts()
            scope.launch { ListenTogether.leaveParty() }
            return
        }
        partyLeaveArmedUntil = now + PARTY_LEAVE_CONFIRM_MS
        refreshCustomLayouts()
        // The icon swap alone is easy to miss at a glance; the car says it in words too.
        reportCarError(getString(R.string.auto_party_leave_confirm))
        scope.launch {
            delay(PARTY_LEAVE_CONFIRM_MS)
            refreshCustomLayouts()
        }
    }

    private var partyLeaveArmedUntil = 0L

    private fun resumeItem(): MediaItem? = LastPlayed.load()?.let {
        it.songs[it.index].toMediaItem().buildUpon().setMediaId(MEDIA_RESUME_ID).build()
    }

    /**
     * Sign-in as a button the car can show: Android Auto reads error-resolution
     * extras off the platform session, which only the notification controller reaches.
     */
    private fun promptSignIn() {
        // Once a minute at most: the car may load several signed-out tabs at once.
        val now = SystemClock.elapsedRealtime()
        if (now - lastSignInPromptAt < SIGN_IN_PROMPT_INTERVAL_MS) return
        lastSignInPromptAt = now
        val extras = Bundle().apply {
            putString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT, getString(R.string.sign_in))
            putParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT, sessionActivity())
        }
        reportCarError(getString(R.string.auto_login_title), SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, extras)
    }

    @Volatile private var lastSignInPromptAt = Long.MIN_VALUE / 2

    /**
     * "Only the host can control the music": what the phone says, for a refusal at the
     * session's door. At most every few seconds: a held skip or a scrub refuses many times.
     */
    private fun reportPartyLocked() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPartyLockedReportAt < PARTY_LOCKED_REPORT_INTERVAL_MS) return
        lastPartyLockedReportAt = now
        reportCarError(getString(R.string.listen_together_host_only_notice))
    }

    private var lastPartyLockedReportAt = Long.MIN_VALUE / 2

    /** A non-fatal error the car shows the driver; it reads errors off the platform session. */
    private fun reportCarError(message: String, code: Int = SessionError.ERROR_UNKNOWN, extras: Bundle = Bundle.EMPTY) {
        scope.launch(Dispatchers.Main) {
            val session = mediaSession ?: return@launch
            val controller = session.getMediaNotificationControllerInfo() ?: return@launch
            session.sendError(controller, SessionError(code, message, extras))
        }
    }

    private fun loadFailedItem(id: String): MediaItem = createInfoItem(
        "msg:load_failed|$id",
        getString(R.string.auto_unavailable_title),
        getString(R.string.auto_empty_playlists_subtitle),
    )

    private fun unavailableItem(id: String): MediaItem = createInfoItem(
        "msg:unavailable|$id",
        getString(R.string.auto_unavailable_title),
        getString(R.string.auto_unavailable_subtitle),
    )

    /**
     * A music video's still as the session shows it: [CarArtworkProvider]'s square crop. The car
     * loads its player's and queue's artwork from this URI itself, and a still drawn whole sits
     * letterboxed there; the app's own controllers read the original back through [CarArtwork.original].
     */
    private fun squareStills(metadata: MediaMetadata): MediaMetadata =
        metadata.artworkUri?.toString()?.let { CarArtwork.squareStill(it, "$packageName.carart") }
            ?.let { metadata.buildUpon().setArtworkUri(Uri.parse(it)).build() }
            ?: metadata

    /**
     * The speed the session shows: in a car, the listener's own, not the tempo match's.
     * After a mixed song change CrossfadeController eases the new song's speed back a step
     * a beat, each step a fresh playback state, and Android Auto redraws its queue from the
     * top on every one: a driver scrolling it was thrown back up for the length of the ease.
     * The car's progress bar runs up to about a second behind until the next skip or seek.
     */
    private fun carSpeed(parameters: PlaybackParameters): PlaybackParameters =
        if (inCar) parameters.withSpeed(AppSettings.playbackSpeed.value) else parameters

    /** A remote cover swapped for [CarArtworkProvider]'s, the only kind a car's browse screen draws. */
    /**
     * The first [INLINE_COVERS] rows with their cover inside them, [INLINE_COVER_PX] square.
     * Android Auto draws a row's own bitmap at full size, but a cover it loads from a URI (the
     * provider's) comes out at about a third of the tile: blocky in its grids, whatever size the
     * provider serves. A cover not ready within [INLINE_COVER_TIMEOUT_MS] leaves its row with
     * the URI alone, as before.
     */
    private suspend fun List<MediaItem>.withInlineCovers(): List<MediaItem> = coroutineScope {
        mapIndexed { index, item ->
            val url = item.mediaMetadata.artworkUri?.toString()?.takeIf {
                index < INLINE_COVERS && !it.startsWith(CarArtwork.QR_PREFIX) && CarArtwork.register(it) != null
            }
            async {
                val bytes = url?.let {
                    withTimeoutOrNull(INLINE_COVER_TIMEOUT_MS) {
                        runCatching { CarArtwork.coverBytes(this@PlaybackService, it, INLINE_COVER_PX) }.getOrNull()
                    }
                }
                if (bytes == null) item
                else item.buildUpon()
                    .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build())
                    .build()
            }
        }.awaitAll()
    }

    private fun MediaItem.forCar(): MediaItem {
        val key = mediaMetadata.artworkUri?.toString()?.let { it.artworkAt(CarArtwork.sizePx) ?: it }
            ?.let(CarArtwork::register)
        val explicit = mediaMetadata.extras?.getBoolean(EXTRA_EXPLICIT) == true
        // toMediaItem points a track that is on disk at its file, so this means "plays with no
        // signal" wherever the row came from: Downloads, device files, offline Quick picks, search.
        val offline = localConfiguration?.uri?.scheme.let { it == "file" || it == "content" }
        if (key == null && !explicit && !offline) return this
        val metadata = mediaMetadata.buildUpon()
        if (key != null) metadata.setArtworkUri(Uri.parse("content://$packageName.carart/$key"))
        // The car's own badges; it can't read the app's private extras.
        if (explicit || offline) {
            metadata.setExtras(
                Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply {
                    if (explicit) putLong(MediaConstants.EXTRAS_KEY_IS_EXPLICIT, MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT)
                    if (offline) putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS, MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED)
                },
            )
        }
        return buildUpon().setMediaMetadata(metadata.build()).build()
    }

    private companion object {
        /** How often Karaoke's masks hear the playhead and its button its status. */
        const val KARAOKE_TICK_MS = 250L

        const val MEDIA_ROOT_ID = "root"
        const val MEDIA_RECENTS_ID = "recents"
        const val MEDIA_QUICK_PICKS_ID = "quick_picks"
        const val MEDIA_PLAYLISTS_ID = "playlists"
        const val MEDIA_MORE_ID = "more"
        const val MEDIA_LIKED_ID = "liked"
        const val MEDIA_RESUME_ID = "resume"
        /** A song list's Shuffle row: this prefix and the list's browse-context token. */
        const val AUTO_SHUFFLE_PREFIX = "auto-shuffle:"
        /** Rows per page that carry their cover inline; a car's first screens, not a whole library. */
        const val INLINE_COVERS = 20
        /** Fills a grid tile at 160 and 240 dpi: Android Auto draws a 256px cover short of a 166px tile. */
        const val INLINE_COVER_PX = 320
        const val INLINE_COVER_TIMEOUT_MS = 1_500L
        /** Library's Explore: YouTube's moods & genres. */
        const val MEDIA_EXPLORE_ID = "explore"
        /** androidx.car.app's car-connection contract: provider, column, "not connected", and its broadcast. */
        val CAR_CONNECTION_URI: Uri = Uri.parse("content://androidx.car.app.connection")
        const val CAR_CONNECTION_STATE = "CarConnectionState"
        const val CAR_CONNECTION_NONE = 0
        const val CAR_CONNECTION_UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
        /** Android Auto's root hint: the pixel size it draws browse artwork at. */
        const val MEDIA_ART_SIZE_HINT = "android.media.extras.MEDIA_ART_SIZE_HINT_PIXELS"
        /** Android Auto's own version of that hint, which is what it actually sends. */
        const val AUTO_BROWSER_ICON_SIZE = "com.google.android.gms.car.media.BrowserIconSize"
        /** Android Auto's section header for consecutive browse rows. */
        const val CONTENT_STYLE_GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
        const val MEDIA_PARTY_ID = "party"
        const val MEDIA_PARTY_LISTENERS_ID = "party_listeners"
        const val PARTY_LEAVE_CONFIRM_MS = 4_000L
        const val PARTY_LOCKED_REPORT_INTERVAL_MS = 5_000L
        const val SIGN_IN_PROMPT_INTERVAL_MS = 60_000L
        /** How long a failed fetch is trusted before trying again. */
        const val FAILURE_MEMO_MS = 15_000L
        /** See [scheduleForeignCachePurge]: comfortably past the longest crossfade. */
        const val FOREIGN_CACHE_PURGE_DELAY_MS = 30_000L
        /** How many upcoming tracks [scheduleForeignCachePurge] leaves alone for read-ahead and Automix. */
        const val FOREIGN_CACHE_KEEP_AHEAD = 3
        const val MEDIA_DOWNLOADS_ID = "downloads"
        const val MEDIA_LOCAL_MUSIC_ID = "local_music"
        const val MAX_AUTO_PAGE_SIZE = 50
        const val MAX_AUTO_SEARCH_QUERY_CHARS = 200
        const val MAX_AUTO_SEARCH_CACHE_ENTRIES = 20

        // Android Auto Content Style Hints
        const val EXTRA_CONTENT_STYLE_SUPPORTED = "android.media.browse.extra.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_SUPPORTED_AX = "androidx.media.contentstyle.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1
        const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 4
        /**
         * Shared by both players. Identical on purpose: they take turns being
         * the session, and a difference here would be an audible change of
         * routing at the handoff.
         */
        val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        /** Length of a FLAC STREAMINFO block, which the format fixes at 34 bytes. */
        const val STREAM_INFO_BYTES = 34

        const val CHANNEL_ID = "bitchord_playback"
        const val SESSION_ID = "BitChordPlayback"

        /** How often played-seconds are sampled off the player. */
        const val PROGRESS_SAMPLE_MS = 5_000L

        /** How often [driveDirectWindow] checks whether the next track's window has opened. */
        const val DIRECT_WINDOW_STEP_MS = 500L

        /**
         * How long the playhead has to run on its own after a seek before the
         * direct window may open. Long enough that a scrub, which is a burst
         * of seeks, never counts as having reached the end of a track.
         */
        const val SEEK_SETTLE_MS = 2_000L

        /** Floor on the speed the window divides by, so a near-zero speed cannot stretch it to forever. */
        const val MIN_WINDOW_SPEED = 0.25f

        /** Bounds on a track's normalization gain, in millibels: the range the platform LoudnessEnhancer this replaced accepted. */
        const val MIN_LOUDNESS_GAIN_MB = -1500
        const val MAX_LOUDNESS_GAIN_MB = 300

        /** How long [scheduleLoudnessRetry] waits for a still-resolving figure. */
        const val LOUDNESS_RETRY_MS = 6_000L

        /**
         * How long [scheduleResonanceThreshold] waits before looking again when
         * the track's duration is not known yet.
         */
        const val RESONANCE_THRESHOLD_RETRY_MS = 10_000L

        /**
         * How long a Discord teardown may spend clearing the presence before the
         * socket is closed out from under it.
         *
         * Closing the gateway ends the session, which clears the card on
         * Discord's side anyway — the explicit clear only makes it immediate. So
         * this is a bound on politeness, not on correctness, and it is short
         * because whatever is tearing down is waiting on it.
         */
        const val DISCORD_TEARDOWN_TIMEOUT_MS = 3_000L
        private const val NEXT_ARTWORK_RESOLVE_TIMEOUT_MS = 5_000L

        /** Upper bound per range; [PlayerClient.rangeBytesFor] narrows it per client. */
        const val STREAM_CHUNK_BYTES = 1L * 1024 * 1024

        /** Shortest gap "skip silence" is allowed to touch. */
        const val MIN_SILENCE_US = 1_000_000L

        /** Past any song, so the byte ceiling is what stops loading. */
        const val FAR_BUFFER_MS = 15 * 60 * 1000

        /** ~6 minutes at 160kbps: a whole track, for all but the longest. */
        const val FAR_BUFFER_BYTES = 8 * 1024 * 1024

        /**
         * A short nudge backwards, and no more: this shares the byte ceiling
         * above with the read-ahead it would otherwise starve.
         */
        const val BACK_BUFFER_MS = 30 * 1000

        /** Enough to cover the decoder's own latency, not seconds of dead air. */
        const val START_PLAYBACK_MS = 500

        /** More room after a stall than at the start — see the load control. */
        const val RESUME_PLAYBACK_MS = 2_000

        /**
         * Outer cap on stream resolution. Individual client calls and probes
         * have their own timeouts, but iterating all seven plus the NewPipe
         * fallback can accumulate far beyond what a listener should wait.
         *
         * The NewPipe fallback alone — a scrape of the watch page, shaped
         * harder than anything else this app asks Google for — routinely
         * takes 45-90s on its own when every player client is bot-checked, a
         * state that has become the common case rather than the rare one. A
         * cap shorter than that doesn't bound the wait; it cancels the
         * resolve just as it was about to succeed, and the retry that
         * follows restarts the same slow walk from zero, so the listener
         * waits *longer* under a tighter cap than a looser one.
         */
        const val RESOLVE_TIMEOUT_MS = 120_000L

        /**
         * Cap on offering a YouTube track to a higher-ranked source.
         *
         * Nothing like [RESOLVE_TIMEOUT_MS], because the two are not the same
         * kind of wait: that one bounds the only way to hear the track, this
         * one bounds an optional upgrade over a stream YouTube will serve
         * anyway. Generous enough for a cold module — index fetch, JS
         * download, engine init, search, then the stream URL — and short
         * enough that a dead server costs a pause rather than a stall.
         */
        const val SUBSTITUTE_TIMEOUT_MS = 20_000L

        /**
         * How much of a track has to be left for a mid-track quality swap to
         * be worth the break in the audio it costs.
         */
        const val UPGRADE_MIN_REMAINING_MS = 20_000L

        /** Minimum interval between accepted listener-requested quality retries. */
        const val MANUAL_UPGRADE_COOLDOWN_MS = 30_000L

        /** How often to recheck [CrossfadeController.isTransitioning] while an upgrade waits on one. */
        const val UPGRADE_CROSSFADE_POLL_MS = 250L

        /**
         * Longest an upgrade waits on a crossfade before giving up and
         * checking once more, authoritatively, right at the swap point. Well
         * past the longest transition either mode plans — 12s for a manual
         * crossfade, or a Automix's own beat-bounded overlap, plus its arm
         * lead — so this is a guard against something stuck, not a limit
         * expected to bind in the ordinary case.
         */
        const val UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS = 20_000L

        /**
         * How long a transition has to have been over before an upgrade may cut
         * into the track it handed to.
         *
         * Not a second guard on the same thing as
         * [UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS]'s loop, which only keeps the swap
         * out of a blend *in flight*. This is about the moment just after one:
         * the mix resolves, and the music stops a quarter of a second later for
         * a rebuild the listener has no reason to connect to bitrate. Long
         * enough for the new track to have established itself as the thing
         * playing, short enough that an upgrade is not being meaningfully
         * delayed — and it applies only where a transition actually ran, so the
         * ordinary swap, minutes from any blend, is as immediate as it was.
         */
        const val UPGRADE_AFTER_CROSSFADE_MS = 5_000L

        /**
         * How long a replacement gets to report a length before it is
         * disbelieved.
         *
         * This is silence, not patience: the swap has already cut the audio,
         * and the track sits in `STATE_BUFFERING` for the whole of it before
         * the old stream comes back. It was cut from eight seconds to two and
         * a half on the strength of "a replacement that works reports its
         * length in well under a tenth of this" — which was true of what the
         * swap landed on at the time, and is not true of a FLAC. Measured
         * here, an upgrade to a 16-bit Qobuz stream was still buffering its
         * first chunk when the window closed:
         *
         * ```
         *   upgrade reverted: replacement reports -9223372036854775807ms
         *     against 259141ms (state=2, buffered=5002ms)
         * ```
         *
         * — a working FLAC thrown away for being slower to open than a lossy
         * MP4, which is the one thing this feature exists to fetch. The
         * failure the short window was protecting against is caught by state
         * now rather than by the clock (see [watchUpgrade]), so the ceiling
         * only bounds the genuinely stuck case, and can afford to be long
         * enough for a large file over a phone connection.
         */
        const val UPGRADE_PROVE_MS = 10_000L
        const val UPGRADE_PROVE_STEP_MS = 200L

        /**
         * How long an upgrade gets to prove itself before the swap is dropped.
         *
         * Nothing like [UPGRADE_PROVE_MS], and for one reason: that window is
         * silence and this one is music. The audition runs on a player nobody
         * is listening to while the old stream plays through the whole of it,
         * so the only thing a longer ceiling costs is a decoder held open a
         * few seconds more. Generous enough for a cold hi-res FLAC over a
         * phone connection, since a stream slow to open is exactly the one
         * this feature exists to fetch and exactly the one the old
         * cut-then-wait order threw away.
         */
        const val UPGRADE_AUDITION_MS = 25_000L

        /**
         * How far past the listener an upgrade has to be buffered before it is
         * allowed to take over.
         *
         * This is the number that makes the swap inaudible. Everything inside
         * this window is on disk by the time the real player asks for it, so
         * the seam is a decoder init rather than a round trip to a CDN. It has
         * to cover the drift as well: the track keeps playing while the
         * audition buffers, so the swap lands some seconds past where the
         * audition started, and a window shorter than the audition takes would
         * put the swap point back on the network. Twelve seconds is comfortably
         * more than either.
         */
        const val UPGRADE_PREBUFFER_MS = 12_000L

        /**
         * How much of the upgraded file's opening is fetched before the
         * audition starts — see [AudioCache.warmRange] for why the audition
         * cannot be relied on to leave it behind.
         *
         * A megabyte because a FLAC header is not a header: STREAMINFO is 34
         * bytes, but the seek table, the tags and an embedded cover in front of
         * the first audio frame routinely run to hundreds of kilobytes, and a
         * range that stops short of the first frame buys nothing at all.
         */
        const val UPGRADE_HEADER_BYTES = 1L * 1024 * 1024

        /** Loaded media bytes an audition needs before its buffered position is believed. */
        const val MIN_PROVEN_LOAD_BYTES = UPGRADE_HEADER_BYTES

        /**
         * Opening fetched after an upgrade so the track stays analysable. Four
         * megabytes is a little over twelve seconds of lossless — the shortest
         * window Automix's head pass accepts — and many times that for a
         * compressed rendition, which simply finishes sooner.
         */
        const val ANALYSIS_HEAD_BYTES = 4L * 1024 * 1024

        /**
         * The audition's own buffer, in time and in bytes.
         *
         * Both well past [FAR_BUFFER_MS]'s byte ceiling, and deliberately: this
         * player has to end up [UPGRADE_PREBUFFER_MS] ahead of a position that
         * keeps moving while it works, so what it needs is the window plus
         * however long it took to fill — and at 4.6Mbit/s a hi-res FLAC eats
         * eight megabytes in under fifteen seconds. Transient, and freed with
         * the player a moment later.
         */
        const val AUDITION_BUFFER_MS = 40_000

        const val AUDITION_BUFFER_BYTES = 24 * 1024 * 1024

        /**
         * The pause between releasing the audition player and swapping onto
         * what it cached. Same reason as [RECOVERY_DELAY_MS] — Media3 lets go
         * of a cache entry as the source is released, not as the call returns —
         * and free here, because the old stream is still playing.
         */
        const val AUDITION_RELEASE_MS = 250L

        /**
         * How long the second look waits for the playing track to report its
         * own length before giving up and going on the claimed one.
         *
         * Costs nothing when it isn't needed — a prepared track answers on the
         * first poll — and it runs with the music still playing, so what it
         * spends is patience rather than silence.
         */
        const val DURATION_SETTLE_MS = 8_000L

        /** How many times one track is picked up off the floor — see [recoverFrom]. */
        const val MAX_RECOVERIES = 2

        /**
         * How many tracks in a row may be skipped for a plain playback error
         * before the queue is left alone — see [skipReason]. Sized to walk a
         * short run of broken tracks without walking an entire queue that is
         * only failing because there is no connection behind it.
         */
        const val MAX_CONSECUTIVE_SKIPS = 4

        /**
         * How far into an exception's causes a resolver verdict is looked for.
         * Media3 wraps twice on this path and the coroutine machinery may add
         * one; nothing nests deeper. See [permanentReason].
         */
        const val PERMANENT_CAUSE_DEPTH = 8

        /**
         * The pause before a retry. Media3 refuses to remove a cache entry a
         * reader still holds, and the reader is let go asynchronously as the
         * failed source is released, so the discard needs a moment to land
         * before the same track is asked for again.
         */
        const val RECOVERY_DELAY_MS = 350L

        /** Avoid hammering the radio endpoint while an empty AutoPlay queue heals. */
        const val AUTOPLAY_EMPTY_REFRESH_DELAY_MS = 2_000L

        /** One quick fresh request first; then the watchdog below. */
        const val MAX_AUTOPLAY_EMPTY_REFRESHES = 1

        /**
         * With nothing after the playing song, AutoPlay asks again this often
         * (seeding from earlier songs once this one's radio is spent), for as
         * long as the song plays. The web player's watchdog does the same.
         */
        const val AUTOPLAY_WATCHDOG_MS = 15_000L

        /**
         * How long AutoPlay waits for the party to echo back the tracks it just
         * sent, before assuming they were refused.
         *
         * A queue control is applied and broadcast in the same handler, so the
         * echo is one round trip — generous here because the cost of being
         * wrong is only a retry, while being impatient on a slow connection
         * would throw away a top-up that did land.
         */
        const val PARTY_QUEUE_ECHO_TIMEOUT_MS = 5_000L
    }
}

/**
 * The stock renderers, plus FFmpeg after the MediaCodec one.
 *
 * FFmpeg comes last so it only gets a track no platform decoder takes: AC-4
 * and Dolby Digital (Plus, Atmos) on phones without Dolby's own decoder. Atmos
 * then plays as its 5.1 bed, folded down to stereo — the object layer needs
 * Dolby's decoder, which is the only thing that can read it. Same sink as the
 * MediaCodec renderer, so the DSP chain and the precision path see no
 * difference between the two.
 *
 * ALAC goes to FFmpeg on every device, because MediaCodec is never offered
 * it ([withoutUnreliablePlatformDecoders]). AC-4 tries the platform decoder
 * first, Dolby's where the phone has it, and falls to FFmpeg only where none
 * claims it. Samsung ships no ALAC codec, which is where FFmpeg
 * was proved; Qualcomm vendor images ship `c2.qti.alac.sw.decoder`, which
 * released itself on its first input buffer (realme RMX3842, Android 16) and
 * misreports position on the tracks it does play. A codec that fails mid-
 * playback is never retried on the next renderer — the track just falls to
 * YouTube — so the only fix is not to start there. Nothing is given up: the
 * vendor codec is software as well, and lossless decoders agree to the bit.
 *
 * Shared by the real players and the upgrade audition, which must be able to
 * decode whatever it is auditioning or it can never prove it — and with the
 * same decoder, or the proof is of something else.
 */
private open class FfmpegFallbackRenderersFactory(
    context: Context,
    private val needsAutoMixClock: (() -> Boolean)? = null,
) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val firstAudioRenderer = out.size
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            withoutUnreliablePlatformDecoders(mediaCodecSelector),
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
        if (needsAutoMixClock != null) {
            for (index in firstAudioRenderer until out.size) {
                out[index] = AutoMixAudioClockRenderer(out[index], needsAutoMixClock)
            }
        }
    }
}

/**
 * [selector] with no decoders for ALAC, so `MediaCodecAudioRenderer` reports
 * it unsupported and the track selector hands it to FFmpeg — unless this
 * build's FFmpeg cannot decode it (an ABI it was not built for), where a
 * vendor codec is still better than none. Wraps rather than replaces, so a
 * subclass's own selector (the FLAC one) keeps working underneath.
 *
 * AC-4 is deliberately not excluded: it goes to Android's own AC-4 decoder
 * for Dolby, which is what renders its Atmos. The platform decoders that
 * claim ALAC misbehave mid-track, and a codec that fails mid-playback is
 * never retried on the next renderer — that reasoning never covered AC-4's
 * Dolby decoder.
 */
private fun withoutUnreliablePlatformDecoders(selector: MediaCodecSelector) =
    MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        if (mimeType == MimeTypes.AUDIO_ALAC && ffmpegDecodesAlac) {
            emptyList()
        } else {
            selector.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        }
    }

/**
 * Asked once per process, and only when such a track is first looked at: the
 * native library then loads on the playback thread, as it did before, rather
 * than on the main thread while a player is built.
 */
private val ffmpegDecodesAlac by lazy { FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_ALAC) }

/**
 * Every lyric setting the service's lyrics depend on, emitting once per real
 * change. The order and the syllable preference pick a different answer from
 * the same providers, so each of them is a reload as much as the switch is.
 */
internal fun lyricsSettingChanges(
    synced: Flow<Boolean>,
    sources: Flow<Set<LyricsSource>>,
    order: Flow<List<LyricsSource>>,
    prioritizeSyllableSync: Flow<Boolean>,
): Flow<List<Any>> = combine(synced, sources, order, prioritizeSyllableSync) { s, src, o, p ->
    listOf(s, src, o, p)
}.distinctUntilChanged()

/** The session wrapper when present, because it routes pause to the active speaker. */
internal fun sleepPauseTarget(sessionPlayer: Player?, localPlayer: Player?): Player? = sessionPlayer ?: localPlayer

/** A valid index even when the player is empty. */
internal fun safeCurrentIndex(current: Int, count: Int): Int =
    if (count <= 0) 0 else current.coerceIn(0, count - 1)

/** Version swaps are local-only; a remote speaker would be left playing the old cut. */
internal fun shouldDeferVersionSwap(remoteSpeakerActive: Boolean): Boolean = remoteSpeakerActive

/** Releases old focus owners before starting the replacement player. */
internal fun retireThenStart(oldActive: ExoPlayer, oldSpare: ExoPlayer, newActive: ExoPlayer, playWhenReady: Boolean) {
    oldActive.release()
    oldSpare.release()
    newActive.playWhenReady = playWhenReady
}

/**
 * Whether the user or the platform has granted [controller] media control: an
 * enabled notification listener (Dynamic Island, edge panel and game-booster
 * apps reach the session through getActiveSessions, which requires it) or a
 * holder of MEDIA_CONTENT_CONTROL / STATUS_BAR_SERVICE.
 *
 * Media3 computes the same thing for [MediaSession.ControllerInfo.isTrusted],
 * but it first calls PackageManager.getApplicationInfo on the caller, which
 * throws under Android 11+ package visibility (we declare no <queries>), so
 * every third-party controller comes back untrusted. The listener list and a
 * uid permission check need no package visibility.
 */
private fun Context.holdsMediaControlGrant(controller: MediaSession.ControllerInfo): Boolean {
    if (controller.packageName in NotificationManagerCompat.getEnabledListenerPackages(this)) return true
    // pid is not exposed on ControllerInfo; the check is uid based. Never pass our own pid.
    return listOf(
        "android.permission.MEDIA_CONTENT_CONTROL",
        "android.permission.STATUS_BAR_SERVICE",
    ).any { checkPermission(it, -1, controller.uid) == PackageManager.PERMISSION_GRANTED }
}

/** System/companion controllers that legitimately drive the media session. */
private val TRUSTED_CONTROLLER_PACKAGES = setOf(
    "android",
    "com.android.systemui",
    "com.android.bluetooth",
    "com.google.android.gms",
    "com.google.android.googlequicksearchbox",
    "com.google.android.projection.gearhead",
    "com.google.android.wearable.app",
)

private const val MOOD_PREFIX = "mood:"

/**
 * [value] when it was cached for the account signed in now ([current]; null is signed out),
 * else null: after an account switch the car never shows the previous account's lists.
 */
internal fun <T> ofAccount(value: T?, cachedFor: String?, current: String?): T? = value.takeIf { cachedFor == current }

/**
 * A car list row: [token] and [index] point into the in-memory list it was browsed from;
 * [videoId] and [parentId] are what finds it again once that list is gone. The Google app's
 * "For you" card keeps rows across BitChord restarts, and a row that only pointed into a list
 * from an earlier run played nothing. Null for ids made before they were carried.
 */
internal data class AutoBrowseRowId(val token: String, val index: Int, val videoId: String?, val parentId: String?)

private fun String.idPart() = java.net.URLEncoder.encode(this, "UTF-8")
private fun String.fromIdPart() = takeIf { it.isNotEmpty() }?.let { java.net.URLDecoder.decode(it, "UTF-8") }

internal fun autoBrowseRowId(token: String, index: Int, videoId: String, parentId: String?): String =
    "auto-browse:$token:$index:${videoId.idPart()}:${parentId.orEmpty().idPart()}"

internal fun parseAutoBrowseRowId(id: String): AutoBrowseRowId? {
    val parts = id.split(':')
    if (parts.size !in setOf(3, 5) || parts[0] != "auto-browse") return null
    val index = parts[2].toIntOrNull() ?: return null
    return AutoBrowseRowId(parts[1], index, parts.getOrNull(3)?.fromIdPart(), parts.getOrNull(4)?.fromIdPart())
}

/** A Shuffle row: the list it shuffles, and that list's browse id to load it again by. */
internal fun autoShuffleId(token: String, parentId: String?): String =
    "auto-shuffle:$token:${parentId.orEmpty().idPart()}"

internal fun parseAutoShuffleId(id: String): Pair<String, String?>? {
    val parts = id.split(':')
    if (parts.size !in 2..3 || parts[0] != "auto-shuffle") return null
    return parts[1] to parts.getOrNull(2)?.fromIdPart()
}

/** A mood or genre category's car id; its params token is base64, which never holds '|'. */
internal fun moodMediaId(browseId: String, params: String?): String = "$MOOD_PREFIX$browseId|${params.orEmpty()}"

/** [moodMediaId]'s browse id and params (null when it had none); null for any other id. */
internal fun parseMoodMediaId(id: String): Pair<String, String?>? {
    if (!id.startsWith(MOOD_PREFIX)) return null
    val browseId = id.removePrefix(MOOD_PREFIX).substringBefore('|', missingDelimiterValue = "")
    if (browseId.isEmpty()) return null
    return browseId to id.substringAfter('|').ifEmpty { null }
}

/** Where a shuffled list starts: any row that plays, at random; null when none does. */
internal fun shuffleStartIndex(songs: List<Song>, random: kotlin.random.Random = kotlin.random.Random): Int? =
    songs.indices.filter { !songs[it].isUnresolvedSpotify }.randomOrNull(random)

/**
 * Whether an offline song answers a spoken or typed [query]: every word of it
 * appears in the title or artist, so "Hello by Adele" finds Hello by Adele.
 * Words under three letters ("by") are skipped unless they are all there is.
 * Split on whitespace and Unicode punctuation, so non-Latin titles match too.
 */
internal fun offlineQueryMatches(query: String, title: String, artist: String): Boolean {
    val words = query.foldForMatch().split(MATCH_SEPARATORS).filter { it.isNotEmpty() }
    val needles = words.filter { it.length > 2 }.ifEmpty { words }
    if (needles.isEmpty()) return false
    val haystack = "$title $artist".foldForMatch()
    val haystackWords = haystack.split(MATCH_SEPARATORS)
    // A word must start a word ("one" is not "someone"); scripts written without
    // spaces have no words to start, so there it is anywhere in the text.
    return needles.all { needle ->
        if (needle.writtenWithoutSpaces()) needle in haystack else haystackWords.any { it.startsWith(needle) }
    }
}

/**
 * How well an offline song answers [query], for ordering matches: each query
 * word (short ones too) found at the start of a word scores one, and an exact
 * title scores one more. "One by U2" ranks U2's One over One Kiss.
 */
internal fun offlineMatchScore(query: String, title: String, artist: String): Int {
    val words = query.foldForMatch().split(MATCH_SEPARATORS).filter { it.isNotEmpty() }
    val haystackWords = "$title $artist".foldForMatch().split(MATCH_SEPARATORS)
    val wordHits = words.count { word -> haystackWords.any { it.startsWith(word) } }
    val titleWords = title.foldForMatch().split(MATCH_SEPARATORS).filter { it.isNotEmpty() }.joinToString(" ")
    val asked = words.joinToString(" ")
    val titleIsAsked = titleWords.isNotEmpty() && (asked == titleWords || asked.startsWith("$titleWords "))
    return wordHits + if (titleIsAsked) 1 else 0
}

private val MATCH_SEPARATORS = Regex("[\\s\\p{P}]+")
private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val UNSPACED_SCRIPTS = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
    Character.UnicodeScript.MYANMAR,
)

/** Lowercase with accents dropped, so "beyonce" finds "Beyoncé". */
private fun String.foldForMatch(): String =
    java.text.Normalizer.normalize(lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")

private fun String.writtenWithoutSpaces(): Boolean = any { Character.UnicodeScript.of(it.code) in UNSPACED_SCRIPTS }

/**
 * Only this app, its system media surfaces, the automotive/assistant
 * controllers, and apps the user granted media control (notification access)
 * may connect. A random installed app must not be able to browse
 * the library or send transport/custom commands.
 */
internal fun isControllerAllowed(
    packageName: String,
    ownPackage: String,
    trusted: Boolean,
    automotive: Boolean,
    autoCompanion: Boolean,
    mediaControlGranted: Boolean = false,
): Boolean = packageName == ownPackage ||
    trusted ||
    mediaControlGranted ||
    automotive ||
    autoCompanion ||
    packageName in TRUSTED_CONTROLLER_PACKAGES
