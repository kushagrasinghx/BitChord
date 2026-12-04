package com.music.bitchord.ui.preview

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.ui.components.HoldPreview
import com.music.bitchord.ui.components.PreviewAudio
import com.music.bitchord.ui.replay.year.BestPart
import com.music.bitchord.ui.replay.year.BestPartStart
import com.music.bitchord.ui.replay.year.BestParts
import com.music.bitchord.ui.replay.year.YearClipPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The app's own player, as far as a preview needs to touch it. */
interface MainPlayback {
    val isPlaying: Boolean
    fun pause()
    fun play()
}

/**
 * Quiets the app's player for a preview and hands it back after.
 *
 * Only what was playing comes back: a song that was paused before the hold
 * stays paused after it, instead of a preview starting it up.
 */
class MainPlaybackHold(private val main: MainPlayback) {
    private var resume = false

    fun begin() {
        resume = main.isPlaying
        if (resume) main.pause()
    }

    fun finish() {
        if (resume) main.play()
        resume = false
    }
}

/** Where a preview of a song starts: its best part when that is known, else the usual fixed point. */
internal fun previewStartMs(found: BestPartStart?, durationMs: Long): Long =
    found?.startMs ?: BestPart.fallbackMs(durationMs)

/**
 * Previews through the Replay year story's clip player, which plays off the
 * shared audio cache into players of its own: a preview leaves nothing in the
 * queue or history, scrobbles nothing, and never reaches the notification.
 *
 * A player per hold, released at the end of it, so nothing is held open while
 * nobody is previewing.
 */
private class ClipPreviewAudio(
    private val context: Context,
    private val scope: CoroutineScope,
    main: MainPlayback,
) : PreviewAudio {

    private val hold = MainPlaybackHold(main)
    private var player: YearClipPlayer? = null
    private var pending: Job? = null

    override fun canPlay(song: Song): Boolean {
        if (song.isUnresolvedSpotify) return false
        val id = song.videoId
        return BestParts.isYouTubeId(id) || id.startsWith("content://") || id.startsWith("file://")
    }

    override fun begin() {
        hold.begin()
        player = YearClipPlayer(context, scope)
    }

    override fun play(song: Song) {
        val player = player ?: return
        pending?.cancel()
        pending = scope.launch {
            val start = previewStartMs(bestPartSoon(song), song.durationMillis())
            if (this@ClipPreviewAudio.player === player) player.play(player.clipFor(song, start))
        }
    }

    override fun finish() {
        pending?.cancel()
        pending = null
        player?.release()
        player = null
        hold.finish()
    }

    /**
     * The best part, if it is known or turns up quickly. The lookup can take
     * seconds (a web fetch, then lyrics), far longer than a finger will wait,
     * so it is only waited on briefly; it keeps running on a scope of its own
     * so the answer is cached for the next hold on the same song.
     */
    private suspend fun bestPartSoon(song: Song): BestPartStart? {
        BestParts.known(song.videoId)?.let { return it }
        if (!BestParts.isYouTubeId(song.videoId)) return null
        val lookup = lookups.async { BestParts.startFor(context, song) }
        return withTimeoutOrNull(START_WAIT_MS) { lookup.await() }
            ?.takeIf { it.source != BestPartStart.Source.FALLBACK }
    }

    private companion object {
        const val START_WAIT_MS = 700L
        val lookups = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * The [HoldPreview] the song lists use, or null while the setting is off.
 * A hold still in progress when this leaves composition is ended, so the
 * app's song comes back rather than staying paused.
 *
 * Reads the setting itself so the app's body, already near the JVM's size
 * limit for one method, gains a single call.
 */
@Composable
fun rememberHoldPreview(controller: MediaController?): HoldPreview? {
    val enabled by AppSettings.holdToPreview.collectAsStateWithLifecycle()
    if (!enabled || controller == null) return null
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val preview = remember(controller) {
        val main = object : MainPlayback {
            override val isPlaying: Boolean get() = controller.isPlaying
            override fun pause() = controller.pause()
            override fun play() = controller.play()
        }
        HoldPreview(ClipPreviewAudio(context, scope, main))
    }
    DisposableEffect(preview) { onDispose { preview.end() } }
    return preview
}
