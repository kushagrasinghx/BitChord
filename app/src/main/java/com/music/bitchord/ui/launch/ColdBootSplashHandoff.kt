package com.music.bitchord.ui.launch

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.os.Build
import android.view.View
import android.view.animation.PathInterpolator
import android.window.SplashScreenView
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect

/** Owns the platform exit view until the existing Compose overlay can take over. */
internal class ColdBootSplashHandoff {
    private val exit = ColdBootSplashExit()
    private var cancelDrawSignal: (() -> Unit)? = null
    private var removeView: (() -> Unit)? = null
    private var fadeView: (() -> Unit)? = null
    private var exitPending by mutableStateOf(false)
    var startBounds by mutableStateOf<Rect?>(null)
        private set

    @RequiresApi(Build.VERSION_CODES.S)
    fun receive(view: SplashScreenView, active: Boolean) {
        if (!active || exit.released || removeView != null) {
            view.remove()
            return
        }
        val icon = view.iconView
        if (icon != null && icon.width > 0 && icon.height > 0) {
            val location = IntArray(2).also(icon::getLocationInWindow)
            val centerX = location[0] + icon.width / 2f
            val centerY = location[1] + icon.height / 2f
            // Insets from ic_cold_boot_splash after Android's 1.5x foreground expansion.
            val halfWidth = icon.width * 0.15975f
            val halfHeight = icon.height * 0.10275f
            startBounds = Rect(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
        }
        val animator = if (icon is ImageView) {
            // The static icon is in the same window buffer. Match Storm's exit fade.
            ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0f).apply {
                duration = 90L
                interpolator = PathInterpolator(0.4f, 0f, 1f, 1f)
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = dismiss()
                })
            }
        } else null
        removeView = {
            animator?.removeAllListeners()
            animator?.cancel()
            view.remove()
        }
        // A surface-backed or absent icon isn't proof that the Compose intro
        // cannot run. Swap it without relying on native alpha compositing.
        fadeView = { if (animator != null) animator.start() else dismiss() }
        exitPending = true
    }

    fun onPoseDrawn(host: View, drawnBounds: Rect?) {
        // Read the pending flag in the Compose draw phase so even an exit
        // without measurable icon bounds requests another centered draw.
        if (!exitPending || startBounds != drawnBounds || cancelDrawSignal != null) return
        val signal = Runnable { fadeView?.invoke() }
        if (host.post(signal)) cancelDrawSignal = { host.removeCallbacks(signal) }
    }

    suspend fun awaitRemoval() = exit.awaitRemoval(::removeNativeView)

    fun dismiss() = exit.release(::removeNativeView)

    private fun removeNativeView() {
        exitPending = false
        cancelDrawSignal?.invoke()
        cancelDrawSignal = null
        fadeView = null
        val remove = removeView
        removeView = null
        remove?.invoke()
    }
}
