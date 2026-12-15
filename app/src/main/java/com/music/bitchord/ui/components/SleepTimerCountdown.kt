package com.music.bitchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.playback.SleepTimer
import kotlinx.coroutines.delay

/**
 * Live countdown until the sleep timer pauses playback ("14:05", "2:15:00"),
 * or null when no timed sleep is running. Shared by the phone's player menu
 * and the TV's song menu, which both show how long is left.
 */
@Composable
fun sleepTimerCountdown(): String? {
    val deadline by SleepTimer.deadline.collectAsStateWithLifecycle()
    val remaining by produceState<Long?>(initialValue = SleepTimer.remainingMs(), deadline) {
        while (deadline != null) {
            value = SleepTimer.remainingMs()
            delay(1_000)
        }
        value = null
    }
    return remaining?.let(SleepTimer::formatRemaining)
}

/** A sleep duration as "45 min", or "1h 25m" from an hour up. */
@Composable
fun sleepDuration(minutes: Int): String = if (minutes >= 60) {
    stringResource(R.string.hours_minutes_short, minutes / 60, minutes % 60)
} else {
    stringResource(R.string.minutes_short, minutes)
}
