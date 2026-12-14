package com.music.bitchord.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.ConfirmationAlert
import dev.chrisbanes.haze.HazeState

/**
 * Settings' question before Karaoke (beta) goes on: Automix stops, the phone may run hot,
 * and a slower phone may not manage it. Raised from Settings, drawn at the app's root where
 * the frosted alerts are; an object rather than state in the root composable, which is as
 * large as the JVM lets a method be.
 */
object KaraokeAlert {
    var asking by mutableStateOf(false)
}

@Composable
fun KaraokeAlertHost(hazeState: HazeState) {
    if (!KaraokeAlert.asking) return
    ConfirmationAlert(
        hazeState = hazeState,
        title = stringResource(R.string.karaoke_enable_title),
        description = stringResource(R.string.karaoke_enable_warning),
        confirmLabel = stringResource(R.string.karaoke_enable),
        onConfirm = {
            KaraokeAlert.asking = false
            AppSettings.setKaraokeFeature(true)
        },
        onDismiss = { KaraokeAlert.asking = false },
    )
}
