package com.music.bitchord.ui.launch

import android.os.Build
import android.view.View
import android.window.SplashScreenView
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Owns the platform exit view until the existing Compose overlay can take over. */
internal class ColdBootSplashHandoff {
    private val arrived = CompletableDeferred<Unit>()
    private val poseRecorded = CompletableDeferred<Boolean>()
    private var cancelDrawSignal: (() -> Unit)? = null
    private var release: (() -> Unit)? = null
    private var fade: (() -> Unit)? = null
    private var dismissed = false
    var startBounds by mutableStateOf<Rect?>(null)
        private set

    @RequiresApi(Build.VERSION_CODES.S)
    fun receive(view: SplashScreenView, active: Boolean) {
        val icon = view.iconView
        // The static icon and Compose must draw into the same window buffer.
        // Do not try this handoff if an OEM supplies a separate surface.
        if (!active || arrived.isCompleted || icon !is ImageView || icon.width == 0 || icon.height == 0) {
            view.remove()
            arrived.complete(Unit)
            return
        }
        val location = IntArray(2).also(icon::getLocationInWindow)
        val centerX = location[0] + icon.width / 2f
        val centerY = location[1] + icon.height / 2f
        // The insets in ic_cold_boot_splash are applied after the platform's
        // 1.5x foreground expansion. Measure the real slot rather than assume dp.
        val halfWidth = icon.width * 0.15975f
        val halfHeight = icon.height * 0.10275f
        startBounds = Rect(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
        release = {
            view.animate().cancel()
            view.remove()
        }
        fade = { view.animate().alpha(0f).setDuration(90L).start() }
        arrived.complete(Unit)
    }

    fun onPoseDrawn(host: View) {
        if (fade == null || poseRecorded.isCompleted || cancelDrawSignal != null) return
        // Wait until after this draw traversal. Fading the transferred view and
        // revealing the recorded Compose pose affect the same window buffer:
        // a skipped frame leaves both unchanged on screen.
        val signal = Runnable { poseRecorded.complete(true) }
        if (host.post(signal)) {
            cancelDrawSignal = { host.removeCallbacks(signal) }
        } else {
            poseRecorded.complete(false)
        }
    }

    suspend fun reveal(): Boolean {
        // Never take off underneath a missing or late platform splash. A failed
        // transfer ends the intro instead, and any late exit view is removed.
        val ready = withTimeoutOrNull(300L) {
            arrived.await()
            fade != null && poseRecorded.await()
        }
        val beginFade = fade
        if (ready != true || beginFade == null) {
            dismiss()
            return false
        }
        beginFade()
        // Keep the existing centered hold and ensure the native view is gone
        // at takeoff, even when system animator duration is scaled up.
        delay(140L)
        removeNativeView()
        return !dismissed
    }

    fun dismiss() {
        dismissed = true
        arrived.complete(Unit)
        poseRecorded.complete(false)
        removeNativeView()
    }

    private fun removeNativeView() {
        cancelDrawSignal?.invoke()
        cancelDrawSignal = null
        fade = null
        val remove = release
        release = null
        remove?.invoke()
    }
}
