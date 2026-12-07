package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.ArtistPortraits
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.icons.SfIcons
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Which of a collaboration's credited artists to open.
 *
 * The track menu's "Open artist" row has one slot but a byline can carry many
 * channels, so a song that credits more than one artist hands the whole list
 * here instead of silently opening the lead. Each row is the name and, once
 * its page has answered, that page's own header picture; the placeholder stands
 * in while it loads and for artists whose page has none.
 *
 * Picking an artist closes the sheet before navigating, the way the playlist
 * picker does, so the page arrives without a sheet sliding away over it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistPickerSheet(
    song: Song,
    artists: List<ArtistRef>,
    onPick: (ArtistRef) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // A tap already on its way to a page must not also file a second one.
    var closing by remember { mutableStateOf(false) }
    val pick: (ArtistRef) -> Unit = { artist ->
        if (!closing) {
            closing = true
            scope.launch { sheetState.hide() }.invokeOnCompletion { onPick(artist) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetTrackHeader(song)
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            SheetHeading(stringResource(R.string.open_artist).uppercase(Locale.getDefault()))
            artists.forEach { artist ->
                ArtistRow(artist = artist) { pick(artist) }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ArtistRow(artist: ArtistRef, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtistAvatar(artist)
        Spacer(Modifier.width(16.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistAvatar(artist: ArtistRef) {
    val browseId = artist.browseId
    val portrait by produceState(
        initialValue = browseId?.let(ArtistPortraits::cached),
        browseId,
    ) {
        if (browseId != null && value == null) value = ArtistPortraits.load(browseId)
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val url = portrait
        if (url != null) {
            AsyncImage(
                model = url.artworkAt(ROW_ART_PX),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = SfIcons.Artist,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
