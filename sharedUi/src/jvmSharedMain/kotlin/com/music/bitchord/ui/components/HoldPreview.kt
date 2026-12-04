package com.music.bitchord.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics

/**
 * What a hold-to-preview plays through. The platform's half: this side only
 * decides which song, when.
 */
interface PreviewAudio {
    /** Whether [song] has anything to preview. Rows that don't keep their usual menu. */
    fun canPlay(song: Song): Boolean

    /** A hold has started: quiet whatever the app is playing. */
    fun begin()

    /** Preview [song], replacing any song being previewed. */
    fun play(song: Song)

    /** The hold is over: stop, and give the app back whatever it was playing. */
    fun finish()
}

/**
 * Touch-and-hold previews across a list: hold a song row to hear it, slide the
 * finger to hear the row under it instead, let go to stop.
 *
 * The rows say where they are ([track]) rather than the list saying what it
 * holds, because the finger never leaves the row it started on as far as the
 * pointer system is concerned: that row keeps receiving the moves, in window
 * coordinates, and asks this which row they are over now.
 *
 * Main thread only, as Compose state is.
 */
class HoldPreview(private val audio: PreviewAudio) {

    private class Row(val bounds: Rect, val song: Song)

    private val rows = LinkedHashMap<Any, Row>()

    /** The song being heard, for its row to show; null outside a hold. */
    var previewing: Song? by mutableStateOf(null)
        private set

    private var active = false

    fun canPlay(song: Song): Boolean = audio.canPlay(song)

    /** Where the row [key] is on screen now, and which song it is. */
    fun track(key: Any, bounds: Rect, song: Song) {
        rows[key] = Row(bounds, song)
    }

    fun untrack(key: Any) {
        rows.remove(key)
    }

    /** A hold landed on [song]. A second finger during a hold is ignored. */
    fun start(song: Song) {
        if (active || !audio.canPlay(song)) return
        active = true
        audio.begin()
        show(song)
    }

    /**
     * The finger is at [windowPoint]. Over another playable row, that row's
     * song takes over; between rows, or over one with nothing to play, the
     * song already playing carries on rather than cutting to silence.
     */
    fun moveTo(windowPoint: Offset) {
        if (!active) return
        val song = rows.values.lastOrNull { windowPoint in it.bounds }?.song ?: return
        if (audio.canPlay(song)) show(song)
    }

    /** The finger lifted, or the gesture was taken away. Safe to call twice. */
    fun end() {
        if (!active) return
        active = false
        previewing = null
        audio.finish()
    }

    private fun show(song: Song) {
        if (song.videoId == previewing?.videoId) return
        previewing = song
        audio.play(song)
    }
}

/** The list's [HoldPreview], when hold-to-preview is turned on and the platform can play one. */
val LocalHoldPreview = staticCompositionLocalOf<HoldPreview?> { null }

/** Where the row is, kept by reference so the gesture reads it without recomposing. */
private class RowPlace {
    var coordinates: LayoutCoordinates? = null
}

/**
 * Makes this row a hold-to-preview target: holding it previews [song], and
 * the same finger sliding onto other rows previews theirs.
 *
 * Once the hold lands, every change of that finger is consumed in the
 * initial pass, before anything else sees it: the list does not scroll under
 * the finger, the row's swipe-to-queue doesn't start, and the row's click
 * reads the lift as a cancelled press rather than a tap that plays the song.
 */
@Composable
internal fun Modifier.holdToPreview(preview: HoldPreview, song: Song): Modifier {
    val key = remember { Any() }
    val place = remember { RowPlace() }
    val currentSong by rememberUpdatedState(song)
    val haptics = rememberHaptics()
    DisposableEffect(preview, key) { onDispose { preview.untrack(key) } }
    return this
        .onGloballyPositioned { coordinates ->
            place.coordinates = coordinates
            preview.track(key, coordinates.boundsInWindow(), currentSong)
        }
        .pointerInput(preview) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                haptics.play(Haptic.Resume)
                preview.start(currentSong)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == held.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        val coordinates = place.coordinates?.takeIf { it.isAttached } ?: continue
                        val before = preview.previewing
                        preview.moveTo(coordinates.localToWindow(change.position))
                        if (preview.previewing !== before) haptics.play(Haptic.Tick)
                    }
                } finally {
                    preview.end()
                }
            }
        }
}
