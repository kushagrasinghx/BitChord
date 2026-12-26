package com.music.bitchord.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.*
import kotlinx.coroutines.*

internal data class ArtistTile(val pick: TopPick, val songs: List<Song>? = null)
internal data class DiscoverySeed(val id: String, val name: String, val photo: String?, val page: ArtistPage)


internal data class DiscoveryData(
    val artists: List<DiscoverySeed> = emptyList(),
    val albums: Map<String, List<ArtistTile>> = emptyMap(),
)

internal suspend fun buildDiscovery(pool: List<ArtistRef>, emit: (DiscoveryData) -> Unit) = coroutineScope {
    val pages = mutableMapOf<String, ArtistPage?>()
    suspend fun fetch(ids: List<String>) {
        ids.distinct().filterNot { pages.containsKey(it) }.chunked(3).forEach { batch ->
            batch.map { id -> async(Dispatchers.IO) {
                id to withTimeoutOrNull(9000L) { YtMusicRepository.artistLanding(id).getOrNull() }
            } }.awaitAll().forEach { (id, page) -> pages[id] = page }
        }
    }
    val selected = mutableListOf<DiscoverySeed>()
    for (batch in pool.chunked(3)) {
        fetch(batch.mapNotNull { it.browseId })
        for (ref in batch) {
            val id = ref.browseId ?: continue
            val page = pages[id] ?: continue
            val name = page.name ?: ref.name
            if (page.songs.isEmpty() || selected.any { it.name.equals(name, true) }) continue
            selected.add(DiscoverySeed(id, name, page.thumbnailUrl ?: page.songs.first().thumbnailUrl, page))
            if (selected.size == 15) break
        }
        if (selected.isNotEmpty()) emit(DiscoveryData(selected.toList()))
        if (selected.size == 15 || pages.values.none { it != null } && pages.size >= 6) break
    }
    val albums = mutableMapOf<String, List<ArtistTile>>()
    for (seed in selected.filter { it.page.radio != null }.take(4)) {
        val related = seed.page.sections.flatMap { it.items }
            .filter { it.browseId?.startsWith("UC") == true && it.browseId != seed.id }
            .distinctBy { it.browseId }.take(4)
        fetch(related.mapNotNull { it.browseId })
        albums[seed.id] = related.mapNotNull { ref ->
            val other = pages[ref.browseId ?: return@mapNotNull null] ?: return@mapNotNull null
            val record = other.sections.asSequence().flatMap { it.items.asSequence() }
                .firstOrNull { it.browseId?.startsWith("MPRE") == true } ?: return@mapNotNull null
            ArtistTile(TopPick(kind = TopPickKind.LATEST_RELEASE, title = record.title,
                subtitle = ref.title, artistName = ref.title, browseId = record.browseId,
                images = listOfNotNull(record.thumbnailUrl)))
        }.distinctBy { it.pick.browseId }
        emit(DiscoveryData(selected.toList(), albums.toMap()))
    }
}

@Composable
internal fun ArtistDiscovery(data: DiscoveryData, play: (TopPick, String, List<Song>?) -> Unit) {
    val artists = data.artists
    Column {
        val essentials = artists.filter { it.page.songs.isNotEmpty() }.map { artist ->
            ArtistTile(TopPick(kind = TopPickKind.FEATURED_ARTIST, title = artist.name,
                artistBrowseId = artist.id, artistName = artist.name, images = listOfNotNull(artist.photo),
                subtitle = stringResource(R.string.discovery_essentials)), artist.page.songs.distinctBy { it.videoId })
        }
        DiscoveryRow(stringResource(R.string.discovery_artists), essentials, play)
        for (seed in artists.filter { it.page.radio != null }.take(4)) {
            val records = data.albums[seed.id].orEmpty()
            val station = ArtistTile(TopPick(kind = TopPickKind.ARTIST_AND_SIMILAR,
                title = seed.name, subtitle = stringResource(R.string.discovery_station),
                artistName = seed.name, artistBrowseId = seed.id, images = listOfNotNull(seed.photo),
                watch = seed.page.radio))
            DiscoveryRow(stringResource(R.string.discovery_related, seed.name), listOf(station) + records, play)
        }
    }
}

@Composable
private fun DiscoveryRow(label: String, tiles: List<ArtistTile>, play: (TopPick, String, List<Song>?) -> Unit) {
    if (tiles.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(label, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(tiles) { tile ->
                val pick = tile.pick
                Column(Modifier.width(154.dp).clip(RoundedCornerShape(12.dp)).clickable {
                    play(pick, pick.title + " · " + pick.subtitle, tile.songs)
                }) {
                    AsyncImage(model = pick.images.firstOrNull(), contentDescription = null,
                        modifier = Modifier.size(154.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                    Text(pick.title, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    Text(pick.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
