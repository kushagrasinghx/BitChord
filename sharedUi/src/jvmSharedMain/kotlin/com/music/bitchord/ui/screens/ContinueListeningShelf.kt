package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.podcast.EpisodeMark
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.continue_listening
import com.music.bitchord.sharedui.resources.episode_time_left
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.ShelfRow
import com.music.bitchord.ui.components.rememberEpisodeMark
import com.music.bitchord.ui.player.formatTime
import org.jetbrains.compose.resources.stringResource

/**
 * Continue listening: the episodes a tap resumes, newest first, each with its
 * bar and the time still to hear. Home and Library draw the same row; with
 * nothing in [episodes] the caller draws nothing.
 */
@Composable
internal fun ContinueListeningShelf(
    episodes: List<Song>,
    onClick: (Song) -> Unit,
    onLongPress: ((Song) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
) {
    Column(Modifier.padding(bottom = 26.dp)) {
        Box(Modifier.semantics(mergeDescendants = true) { heading() }) {
            SectionHeader(stringResource(Res.string.continue_listening), large = true)
        }
        ShelfRow(
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(episodes, key = { it.videoId }) { song ->
                val mark = rememberEpisodeMark(song)
                val left = (mark as? EpisodeMark.Started)?.let {
                    stringResource(Res.string.episode_time_left, formatTime(it.leftMs))
                }
                ShelfCard(
                    item = ShelfItem(
                        title = song.title,
                        subtitle = listOfNotNull(song.artist.takeIf { it.isNotBlank() }, left).joinToString(" • "),
                        thumbnailUrl = song.thumbnailUrl,
                        videoId = song.videoId,
                        browseId = null,
                    ),
                    onClick = { onClick(song) },
                    onLongPress = onLongPress?.let { { it(song) } },
                    mark = mark,
                    isCurrent = currentSong?.videoId == song.videoId,
                    isPlaying = isPlaying,
                )
            }
        }
    }
}
