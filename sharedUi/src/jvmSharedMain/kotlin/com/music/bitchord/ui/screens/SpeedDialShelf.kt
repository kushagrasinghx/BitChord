package com.music.bitchord.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.SearchPlayingBars
import com.music.bitchord.ui.components.SectionHeaderSkeleton
import com.music.bitchord.ui.components.ShimmerBox
import com.music.bitchord.ui.components.ShelfRow
import com.music.bitchord.ui.components.contextClick
import com.music.bitchord.ui.components.longPressMenuClickable
import com.music.bitchord.ui.components.thumbnailBorder

/** Tiles stacked in each column of the grid. */
private const val SPEED_DIAL_ROWS = 3

/**
 * How many columns a phone's row is wide: three whole ones and a sliver of
 * the fourth at the edge, which is what says the row goes on sideways.
 */
private const val SPEED_DIAL_COLUMNS_IN_VIEW = 3.35f

private val SPEED_DIAL_GAP = 8.dp
private val SPEED_DIAL_TILE_SHAPE = RoundedCornerShape(10.dp)

/**
 * The largest a tile is let get. A phone in portrait never reaches it; on a
 * tablet, or a phone on its side, tiles stop here and the row shows more
 * columns instead of each cover growing — three rows of full-width thirds ran
 * far below the fold on a tablet.
 */
private val SPEED_DIAL_TILE_MAX = 132.dp

/** YouTube Home shelves replaced by the locally curated grid when Speed dial is enabled. */
private val SPEED_DIAL_SOURCE_TITLES = listOf(
    "Speed dial",
    "Discagem rápida",
    "Marcación rápida",
    "Numérotation rapide",
    "Selezione rapida",
    "Kurzwahl",
    "Szybkie wybieranie",
    "Быстрый набор",
    "Panggilan cepat",
    "Quay số nhanh",
    "Hızlı arama",
    "חיוג מהיר",
    "شمارهٔ سریع",
    "स्पीड डायल",
    "สปีดไดอัล",
    "Snabbval",
    "快速拨号",
    "快速撥號",
    "スピードダイヤル",
    "스피드 다이얼",
    "Listen again",
    "Erneut anhören",
    "Ascolta di nuovo",
    "Escuchar de nuevo",
    "Réécouter",
    "Lyssna igen",
    "Tekrar dinle",
    "再次收听",
    "再次收聽",
    "再聽一次",
    "Posłuchaj ponownie",
    "Послушайте снова",
    "Ouvir novamente",
    "फिर से सुनें",
    "האזן שוב",
    "دوباره گوش دهید",
    "Nghe lại",
    "もう一度聴く",
    "Dengarkan lagi",
    "Putar ulang",
    "다시 듣기",
)

/** Whether a Home shelf is the old Listen again / Speed dial row. */
fun isSpeedDialSource(title: String): Boolean {
    val trimmed = title.trim()
    return SPEED_DIAL_SOURCE_TITLES.any { it.equals(trimmed, ignoreCase = true) }
}

/** A tile's side in a row [available] wide: see [SPEED_DIAL_COLUMNS_IN_VIEW] and [SPEED_DIAL_TILE_MAX]. */
private fun speedDialTileSize(available: Dp): Dp {
    val inView = available - PAGE_GUTTER - SPEED_DIAL_GAP * SPEED_DIAL_COLUMNS_IN_VIEW
    return minOf(inView / SPEED_DIAL_COLUMNS_IN_VIEW, SPEED_DIAL_TILE_MAX)
}

/**
 * Speed dial: the listener's most-played and recently-played items, displayed
 * as a three-row grid that scrolls sideways a column at a time.
 *
 * A song starts a station, as any song card on Home does; an album, artist or
 * playlist opens its page. A hold opens the card's menu.
 */
@Composable
internal fun SpeedDialShelf(
    shelf: HomeShelf,
    /** The heading, "Speed dial" in the app's language; [shelf] is still titled as YouTube sent it. */
    title: String,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
) {
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(title, large = true)
        val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
        val columns = remember(shelf.items) { shelf.items.chunked(SPEED_DIAL_ROWS) }
        BoxWithConstraints {
            val tile = speedDialTileSize(maxWidth)
            ShelfRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(SPEED_DIAL_GAP),
            ) {
                items(columns, contentType = { "speed-dial-column" }) { column ->
                    Column(verticalArrangement = Arrangement.spacedBy(SPEED_DIAL_GAP)) {
                        column.forEach { item ->
                            SpeedDialTile(
                                item = item,
                                size = tile,
                                onClick = { onItemClick(item) },
                                onLongPress = onItemLongPress?.let { { it(item) } },
                                showPlaying = isCurrentItem(item) && isPlaying,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Speed dial's place at the head of Home while the feed loads, to the grid's
 * own metrics so the covers land where the tiles stood. Four columns: the
 * three in view and the sliver of the next.
 */
fun LazyListScope.speedDialSkeleton() {
    item(key = "skeleton:speed-dial") {
        Column(Modifier.padding(bottom = 26.dp)) {
            SectionHeaderSkeleton()
            BoxWithConstraints {
                val tile = speedDialTileSize(maxWidth)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(SPEED_DIAL_GAP),
                    userScrollEnabled = false,
                ) {
                    items(4) {
                        Column(verticalArrangement = Arrangement.spacedBy(SPEED_DIAL_GAP)) {
                            repeat(SPEED_DIAL_ROWS) {
                                ShimmerBox(Modifier.size(tile), SPEED_DIAL_TILE_SHAPE)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One card: its cover filling the tile, and its title along the foot over a light shade. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpeedDialTile(
    item: ShelfItem,
    size: Dp,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    showPlaying: Boolean,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(SPEED_DIAL_TILE_SHAPE)
            .thumbnailBorder(SPEED_DIAL_TILE_SHAPE)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        AsyncImage(
            model = item.thumbnailUrl.artworkAt(CARD_ART_PX),
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            text = item.title,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                .padding(start = 7.dp, end = 7.dp, top = 10.dp, bottom = 5.dp),
        )
        if (showPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
    }
}

/**
 * The Speed dial switch in Content Preferences, which the app plugs in at start.
 * Home reads it from here rather than through its caller, the app's root
 * composable, which is already as large as the JVM allows one method to be.
 * Off until then, and on platforms without the setting.
 */
object SpeedDialSetting {
    var enabled: StateFlow<Boolean> = MutableStateFlow(false)
}
