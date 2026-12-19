package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.podcast.EpisodeMark
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.episode_played
import com.music.bitchord.sharedui.resources.episode_time_left
import com.music.bitchord.ui.AppUi
import com.music.bitchord.ui.player.formatTime
import org.jetbrains.compose.resources.stringResource

/** Where a podcast episode was left, for its row; [EpisodeMark.None] for music. */
@Composable
internal fun rememberEpisodeMark(song: Song): EpisodeMark =
    if (song.isPodcast) AppUi.host.episodeMark(song.videoId) else EpisodeMark.None

/** What a screen reader adds to the row: "Played", or the time still to hear. */
@Composable
internal fun episodeMarkDescription(mark: EpisodeMark): String? = when (mark) {
    EpisodeMark.Played -> stringResource(Res.string.episode_played)
    is EpisodeMark.Started -> stringResource(Res.string.episode_time_left, formatTime(mark.leftMs))
    EpisodeMark.None -> null
}

/** Says [description] as the row's state; the bar and tick themselves stay silent. */
internal fun Modifier.episodeMarkSemantics(description: String?): Modifier =
    if (description == null) this else semantics { stateDescription = description }

/** A started episode's bar, along the bottom of the artwork it is drawn over. */
@Composable
internal fun BoxScope.EpisodeProgressBar(mark: EpisodeMark) {
    if (mark !is EpisodeMark.Started) return
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = 5.dp, vertical = 5.dp)
            .fillMaxWidth()
            .height(3.dp)
            .clip(CircleShape)
            // Dark under-track: the fill must read over light artwork too.
            .background(Color.Black.copy(alpha = 0.55f))
            .clearAndSetSemantics {},
    ) {
        Box(
            Modifier
                .fillMaxWidth(mark.fraction)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

/** A played episode's tick, beside its title like the downloaded badge. */
@Composable
internal fun PlayedTick(mark: EpisodeMark, tint: Color) {
    if (mark != EpisodeMark.Played) return
    Spacer(Modifier.width(8.dp))
    Icon(Icons.Rounded.Check, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
}
