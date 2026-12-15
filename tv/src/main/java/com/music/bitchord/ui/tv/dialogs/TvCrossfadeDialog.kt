package com.music.bitchord.ui.tv.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.CrossfadeLength
import com.music.bitchord.ui.tv.components.TvButton
import com.music.bitchord.ui.tv.components.TvDialog
import com.music.bitchord.ui.tv.components.TvDialogButton
import com.music.bitchord.ui.tv.components.tvInitialFocus
import com.music.bitchord.ui.tv.theme.TvGlass
import com.music.bitchord.ui.tv.theme.TvType

/**
 * Crossfade length from off to twelve seconds, a second at a time, as the
 * phone's slider offers it. Applies on each press. The buttons stay focusable
 * at either end and simply stop there, so focus never jumps away mid-press.
 */
@Composable
fun TvCrossfadeDialog(onDismiss: () -> Unit) {
    val seconds by AppSettings.crossfadeSeconds.collectAsState()
    val current = CrossfadeLength.step(seconds, 0)
    val oneSecond = stringResource(R.string.seconds_short, 1)

    TvDialog(
        title = stringResource(R.string.crossfade),
        message = stringResource(R.string.crossfade_subtitle),
        onDismissRequest = onDismiss,
    ) {
        Text(
            text = crossfadeLabel(current),
            style = TvType.Title.copy(fontSize = 40.sp, lineHeight = 48.sp),
            color = TvGlass.TextPrimary,
            textAlign = TextAlign.Center,
            // TalkBack reads the new length after each press.
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(modifier = Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val shorter = stringResource(R.string.crossfade_shorter, oneSecond)
            val longer = stringResource(R.string.crossfade_longer, oneSecond)
            TvButton(
                text = "− $oneSecond",
                onClick = { AppSettings.setCrossfadeSeconds(CrossfadeLength.step(current, -1)) },
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = shorter },
            )
            TvButton(
                text = "+ $oneSecond",
                onClick = { AppSettings.setCrossfadeSeconds(CrossfadeLength.step(current, +1)) },
                modifier = Modifier
                    .weight(1f)
                    .tvInitialFocus()
                    .semantics { contentDescription = longer },
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        TvDialogButton(text = stringResource(R.string.done), onClick = onDismiss)
    }
}

/** "Off", or "6 s". */
@Composable
fun crossfadeLabel(seconds: Int): String =
    if (seconds <= 0) stringResource(R.string.off) else stringResource(R.string.seconds_short, seconds)
