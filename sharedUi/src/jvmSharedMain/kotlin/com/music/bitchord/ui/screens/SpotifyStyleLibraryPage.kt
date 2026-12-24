package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.albums
import com.music.bitchord.sharedui.resources.artists
import com.music.bitchord.sharedui.resources.clear
import com.music.bitchord.sharedui.resources.library_item_count
import com.music.bitchord.sharedui.resources.library_kind_album
import com.music.bitchord.sharedui.resources.library_kind_playlist
import com.music.bitchord.sharedui.resources.library_search_in
import com.music.bitchord.sharedui.resources.library_search_no_matches
import com.music.bitchord.sharedui.resources.library_search_no_matches_hint
import com.music.bitchord.sharedui.resources.library_sort_alphabetical
import com.music.bitchord.sharedui.resources.library_sort_alphabetical_desc
import com.music.bitchord.sharedui.resources.library_sort_recents
import com.music.bitchord.sharedui.resources.library_view_grid
import com.music.bitchord.sharedui.resources.library_view_list
import com.music.bitchord.sharedui.resources.new_playlist
import com.music.bitchord.sharedui.resources.pinned
import com.music.bitchord.sharedui.resources.playlists
import com.music.bitchord.sharedui.resources.saved_to_youtube_music
import com.music.bitchord.ui.components.LIBRARY_GRID_SPACING
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.contextClick
import com.music.bitchord.ui.components.libraryGrid
import com.music.bitchord.ui.components.longPressMenuClickable
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The "Show all" page for the Library's Playlists and Albums shelves, laid out
// the way Spotify's "Your Library" is: a search field, a sort / view row, and
// a dense list of rows (square art, bold title, "Playlist • owner" beneath)
// that can be flipped back to the card grid.

/** The Library shelves that open onto [SpotifyStyleLibraryPage] instead of the plain grid. */
fun usesSpotifyStylePage(shelf: HomeShelf): Boolean {
    val t = shelf.title.trim()
    return t.equals("Playlists", ignoreCase = true) || t.equals("Albums", ignoreCase = true)
}

/** Whether [item] matches every word of [query] in its title or subtitle, ignoring case. */
internal fun ShelfItem.matchesLibraryQuery(query: String): Boolean {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return true
    val haystack = "$title $subtitle"
    return words.all { haystack.contains(it, ignoreCase = true) }
}

@Composable
internal fun SpotifyStyleLibraryPage(
    shelf: HomeShelf,
    gridState: LazyGridState,
    pinnedPlaylists: List<String>,
    sort: LibrarySort,
    onSortChange: ((LibrarySort) -> Unit)?,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onNewPlaylist: (() -> Unit)? = null,
) {
    var query by rememberSaveable(shelf.title) { mutableStateOf("") }
    var gridView by rememberSaveable { mutableStateOf(false) }
    val filtered = remember(shelf, query) { shelf.items.filter { it.matchesLibraryQuery(query) } }
    val shelfName = localizeShelfTitle(shelf.title)
    val isAlbums = shelf.title.trim().equals("Albums", ignoreCase = true)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = if (gridView) libraryGrid(maxWidth - PAGE_GUTTER * 2).columns else 1
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(if (gridView) LIBRARY_GRID_SPACING else 0.dp),
            // No vertical arrangement: it would space the search field and the
            // sort row too, so they jumped by its gap on every view switch.
            // Grid cards carry their row gap themselves (GRID_ROW_GAP).
            modifier = Modifier.padding(horizontal = if (gridView) PAGE_GUTTER else 0.dp),
        ) {
            val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
            item(key = "search", span = full) {
                LibrarySearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(Res.string.library_search_in, shelfName),
                    modifier = Modifier.padding(
                        horizontal = if (gridView) 0.dp else PAGE_GUTTER,
                        vertical = 8.dp,
                    ),
                )
            }
            item(key = "controls", span = full) {
                LibrarySortViewRow(
                    sort = sort,
                    onSortChange = onSortChange,
                    count = filtered.size,
                    gridView = gridView,
                    onToggleView = { gridView = !gridView },
                    modifier = Modifier.padding(horizontal = if (gridView) 0.dp else PAGE_GUTTER),
                )
            }
            if (onNewPlaylist != null && query.isBlank()) {
                item(key = "leading", span = if (gridView) null else full) {
                    if (gridView) {
                        Box(Modifier.padding(top = GRID_ROW_GAP)) {
                            NewShelfCard(
                                icon = BitChordIcons.Plus,
                                label = stringResource(Res.string.new_playlist),
                                subtitle = stringResource(Res.string.saved_to_youtube_music),
                                onClick = onNewPlaylist,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        SpotifyNewPlaylistRow(onClick = onNewPlaylist)
                    }
                }
            }
            if (filtered.isEmpty() && query.isNotBlank()) {
                item(key = "empty", span = full) { LibraryNoMatches(query) }
            }
            // Prefixed so no title can collide with the fixed rows above
            // ("search", "controls", ...): a repeated key crashes the grid.
            items(filtered, key = { "item:" + (it.browseId ?: it.title) }) { item ->
                val pinned = item.browseId != null && item.browseId in pinnedPlaylists
                if (gridView) {
                    Box(Modifier.padding(top = GRID_ROW_GAP)) {
                        ShelfCard(
                            item = item,
                            onClick = { onItemClick(item) },
                            onLongPress = { onItemLongPress(item) },
                            modifier = Modifier.fillMaxWidth(),
                            isPinned = pinned,
                        )
                    }
                } else {
                    SpotifyLibraryRow(
                        item = item,
                        kindLabel = stringResource(if (isAlbums) Res.string.library_kind_album else Res.string.library_kind_playlist),
                        isPinned = pinned,
                        onClick = { onItemClick(item) },
                        onLongPress = { onItemLongPress(item) },
                    )
                }
            }
        }
    }
}

/** A pill-shaped search field, as at the top of Spotify's library. */
@Composable
internal fun LibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val focus = LocalFocusManager.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp),
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun LibrarySortViewRow(
    sort: LibrarySort,
    onSortChange: ((LibrarySort) -> Unit)?,
    count: Int,
    gridView: Boolean,
    onToggleView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp),
    ) {
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = onSortChange != null) { menuOpen = true }
                    .padding(vertical = 6.dp, horizontal = 2.dp),
            ) {
                Icon(
                    Icons.Rounded.SwapVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = sort.spotifyLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                LibrarySort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                option.spotifyLabel(),
                                color = if (option == sort) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        onClick = {
                            onSortChange?.invoke(option)
                            menuOpen = false
                        },
                    )
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = pluralStringResource(Res.plurals.library_item_count, count, count),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        // Padded like the sort control on the left rather than as an
        // IconButton, whose 48dp box left a wider gap after the icon than the
        // gutter before the sort icon.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button, onClick = onToggleView)
                .padding(vertical = 6.dp, horizontal = 2.dp),
        ) {
            Icon(
                imageVector = if (gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                contentDescription = stringResource(
                    if (gridView) Res.string.library_view_list else Res.string.library_view_grid,
                ),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun LibrarySort.spotifyLabel(): String = when (this) {
    LibrarySort.DEFAULT -> stringResource(Res.string.library_sort_recents)
    LibrarySort.TITLE_ASC -> stringResource(Res.string.library_sort_alphabetical)
    LibrarySort.TITLE_DESC -> stringResource(Res.string.library_sort_alphabetical_desc)
}

private val ROW_ART = 64.dp

/** The gap above each row of grid cards, which the grid itself no longer adds. */
private val GRID_ROW_GAP = 20.dp

/** One Spotify-style library row: square art, bold title, "Playlist • owner" beneath. */
@Composable
private fun SpotifyLibraryRow(
    item: ShelfItem,
    kindLabel: String,
    isPinned: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(
                onClick = onClick,
                onLongClick = onLongPress,
                liftPadding = PaddingValues(horizontal = PAGE_GUTTER),
            )
            .contextClick(onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(ROW_ART)
                .clip(RoundedCornerShape(4.dp))
                .thumbnailBorder(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = item.thumbnailUrl.artworkAt(ROW_ART_PX_LIB),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isPinned) {
                    Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = stringResource(Res.string.pinned),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                val sub = localizeCardSubtitle(item.subtitle)
                val alreadyTyped = sub.startsWith(kindLabel, ignoreCase = true)
                Text(
                    text = when {
                        sub.isBlank() -> kindLabel
                        alreadyTyped -> sub
                        else -> "$kindLabel • $sub"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val ROW_ART_PX_LIB = 226

@Composable
private fun SpotifyNewPlaylistRow(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(ROW_ART)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Icon(
                Icons.Rounded.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.new_playlist),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(Res.string.saved_to_youtube_music),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LibraryNoMatches(query: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
    ) {
        Text(
            text = stringResource(Res.string.library_search_no_matches, query.trim()),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(Res.string.library_search_no_matches_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Spotify's filter chips under the Library title — "Playlists", "Albums",
 * "Artists" — each opening that shelf's full page. Only the shelves the
 * account actually has get a chip.
 */
@Composable
internal fun LibraryFilterChips(
    shelves: List<HomeShelf>,
    onOpen: (HomeShelf) -> Unit,
) {
    val wanted = listOf("Playlists", "Albums", "Artists")
    val chips = wanted.mapNotNull { name ->
        shelves.firstOrNull { it.title.trim().equals(name, ignoreCase = true) }
            ?: if (name == "Playlists") HomeShelf("Playlists", emptyList()) else null
    }
    if (chips.isEmpty()) return
    LazyRow(
        contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
    ) {
        items(chips, key = { it.title }) { shelf ->
            val label = when (shelf.title.trim().lowercase()) {
                "playlists" -> stringResource(Res.string.playlists)
                "albums" -> stringResource(Res.string.albums)
                "artists" -> stringResource(Res.string.artists)
                else -> shelf.title
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onOpen(shelf) }
                    .padding(horizontal = 16.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
