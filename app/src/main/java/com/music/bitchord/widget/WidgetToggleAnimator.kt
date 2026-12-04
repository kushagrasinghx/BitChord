package com.music.bitchord.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.music.bitchord.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Gives the widget Play/Pause button clear active feedback and a lightweight
 * crossfade transition between states without any background CPU usage at rest.
 */
internal object WidgetToggleAnimator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lastPlaying = ConcurrentHashMap<Int, Boolean>()
    private val lastLayout = ConcurrentHashMap<Int, Int>()
    private val activeJobs = ConcurrentHashMap<Int, Job>()

    fun recordLayout(id: Int, layoutId: Int) {
        lastLayout[id] = layoutId
    }

    fun applyToggleAppearance(
        views: RemoteViews,
        context: Context,
        hasTrack: Boolean,
        isPlaying: Boolean,
    ) {
        views.setImageViewResource(
            R.id.widget_toggle,
            if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )
        views.setContentDescription(
            R.id.widget_toggle,
            context.getString(if (isPlaying) R.string.widget_pause else R.string.widget_play),
        )
        views.setInt(
            R.id.widget_toggle,
            "setBackgroundResource",
            if (hasTrack && isPlaying) R.drawable.widget_toggle_on else R.drawable.widget_transport_button,
        )
    }

    /**
     * Returns the previous playing state when a visible Play/Pause transition
     * just occurred for [id], updating the tracked state.
     */
    fun consumeFlip(id: Int, hasTrack: Boolean, isPlaying: Boolean, visibleControls: Boolean): Boolean? {
        val previous = lastPlaying.put(id, isPlaying)
        if (!hasTrack || !visibleControls || previous == null || previous == isPlaying) {
            return null
        }
        return previous
    }

    /**
     * Runs a brief 3-step alpha transition on `R.id.widget_toggle` via
     * `partiallyUpdateAppWidget` so artwork bitmaps are never re-sent.
     */
    fun animateFlip(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        layoutId: Int,
        fromPlaying: Boolean,
        toPlaying: Boolean,
    ) {
        activeJobs[id]?.cancel()
        activeJobs[id] = scope.launch {
            val fadeOut = RemoteViews(context.packageName, layoutId).apply {
                setImageViewResource(
                    R.id.widget_toggle,
                    if (fromPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                )
                setInt(R.id.widget_toggle, "setImageAlpha", 45)
            }
            delay(40L)
            runCatching { manager.partiallyUpdateAppWidget(id, fadeOut) }

            delay(45L)
            val fadeIn = RemoteViews(context.packageName, layoutId).apply {
                applyToggleAppearance(this, context, hasTrack = true, isPlaying = toPlaying)
                setInt(R.id.widget_toggle, "setImageAlpha", 145)
            }
            runCatching { manager.partiallyUpdateAppWidget(id, fadeIn) }

            delay(45L)
            val settle = RemoteViews(context.packageName, layoutId).apply {
                applyToggleAppearance(this, context, hasTrack = true, isPlaying = toPlaying)
                setInt(R.id.widget_toggle, "setImageAlpha", 255)
            }
            runCatching { manager.partiallyUpdateAppWidget(id, settle) }
        }
    }

    /** Immediate tap feedback while MediaController finishes binding to PlaybackService. */
    fun pulseTap(context: Context) {
        val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return
        val targets = listOf(
            MediaWidgetSquare::class.java to R.layout.widget_media_compact,
            MediaWidgetWide::class.java to R.layout.widget_media_wide,
            MediaWidgetPill::class.java to R.layout.widget_media_pill,
        )
        for ((provider, layoutId) in targets) {
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(context, provider))
            }.getOrNull() ?: continue
            for (id in ids) {
                if (activeJobs[id]?.isActive == true) continue
                val actualLayout = lastLayout[id] ?: layoutId
                val pulse = RemoteViews(context.packageName, actualLayout).apply {
                    setInt(R.id.widget_toggle, "setImageAlpha", 140)
                }
                runCatching { manager.partiallyUpdateAppWidget(id, pulse) }
            }
        }
    }

    fun clear(id: Int) {
        lastPlaying.remove(id)
        lastLayout.remove(id)
        activeJobs.remove(id)?.cancel()
    }

    fun clearAll() {
        lastPlaying.clear()
        lastLayout.clear()
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }
}
