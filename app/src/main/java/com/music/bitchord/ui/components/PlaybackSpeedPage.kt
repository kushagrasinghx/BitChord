package com.music.bitchord.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.PlaybackSpeed
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.player.ThinSlider
import com.music.bitchord.ui.theme.ArtworkPalette

/**
 * Half to double speed, set the way the custom sleep timer is: a large
 * readout over the player's thin slider, with − and + for one 0.05 notch
 * either way. Applies as it moves, so the change is heard at once; a row
 * resets to normal speed.
 *
 * Automix can't loop-mix two songs at any speed but 1× (CrossfadeController
 * refuses the plan and blends them instead), so while Automix is on and the
 * speed is off normal, the page says so.
 */
@Composable
internal fun PlaybackSpeedPage(palette: ArtworkPalette, onBack: () -> Unit) {
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val automix by AppSettings.smartFadeEnabled.collectAsStateWithLifecycle()
    val foreground = MaterialTheme.colorScheme.onBackground
    val colors = iosMenuColors()
    val title = stringResource(R.string.playback_speed)
    val label = PlaybackSpeed.label(speed)
    val normal = PlaybackSpeed.isNormal(speed)

    Column(Modifier.fillMaxWidth()) {
        SleepTimerHeader(
            title = title,
            subtitle = stringResource(R.string.playback_speed_subtitle),
            onBack = onBack,
        )
        HorizontalDivider(thickness = 0.5.dp, color = palette.divider)

        Text(
            text = label,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.label,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 8.dp)
                // TalkBack reads the new speed after each press.
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StepButton(
                label = "−",
                contentDescription = stringResource(R.string.playback_speed_slower),
                enabled = speed > PlaybackSpeed.MIN,
            ) { AppSettings.setPlaybackSpeed(PlaybackSpeed.step(speed, -1)) }
            ThinSlider(
                value = PlaybackSpeed.fractionOf(speed),
                onValueChange = { AppSettings.setPlaybackSpeed(PlaybackSpeed.speedAt(it)) },
                idleHeight = 6.dp,
                activeHeight = 10.dp,
                activeColor = foreground.copy(alpha = 0.92f),
                inactiveColor = foreground.copy(alpha = 0.26f),
                // ThinSlider draws itself and has no semantics of its own: give
                // TalkBack a named, adjustable control with the speed as its state.
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = title
                        stateDescription = label
                        progressBarRangeInfo = ProgressBarRangeInfo(PlaybackSpeed.fractionOf(speed), 0f..1f, steps = 29)
                        setProgress { target ->
                            AppSettings.setPlaybackSpeed(PlaybackSpeed.speedAt(target))
                            true
                        }
                    },
            )
            StepButton(
                label = "+",
                contentDescription = stringResource(R.string.playback_speed_faster),
                enabled = speed < PlaybackSpeed.MAX,
            ) { AppSettings.setPlaybackSpeed(PlaybackSpeed.step(speed, +1)) }
        }

        if (automix && !normal) {
            Text(
                text = stringResource(R.string.playback_speed_automix_note),
                fontSize = 14.sp,
                lineHeight = 18.sp,
                color = colors.secondaryLabel,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
        ActionRow(
            icon = SfIcons.Cached,
            label = stringResource(R.string.playback_speed_reset),
            accent = palette.accent,
            enabled = !normal,
        ) { AppSettings.setPlaybackSpeed(PlaybackSpeed.NORMAL) }
    }
}
