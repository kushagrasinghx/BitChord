package com.music.azmusic.ui.screens

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.azmusic.data.model.HomeShelf
import com.music.azmusic.data.model.ROW_ART_PX
import com.music.azmusic.data.model.ShelfItem
import com.music.azmusic.data.model.ShelfLayout
import com.music.azmusic.data.model.Song
import com.music.azmusic.data.model.TopPickMood
import com.music.azmusic.data.model.artworkAt
import com.music.azmusic.ui.components.PAGE_GUTTER
import com.music.azmusic.ui.components.ShelfRow
import com.music.azmusic.ui.components.contextClick
import com.music.azmusic.ui.components.longPressMenuClickable
import com.music.azmusic.ui.components.thumbnailBorder
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import java.util.Calendar
import java.util.Locale

/**
 * Home, simplified: greeting, what you played last, your streak, a few moods,
 * "continue", and a handful of recommendation shelves. Flip to false to get the
 * old feed (Top Picks, Find Your Mood, every shelf, endless paging) back.
 */
internal const val SIMPLE_HOME = true

/**
 * How Home draws a tile, chip or card. The host supplies liquid glass when it is on;
 * this default is the plain filled surface.
 */
val LocalHomeSurface = staticCompositionLocalOf<@Composable (Modifier, CornerBasedShape) -> Modifier> {
    { modifier, shape ->
        modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant, shape)
    }
}

private const val QUICK_TILES = 6
private const val CONTINUE_ITEMS = 10
private const val RECOMMENDATION_SHELVES = 4
private const val STREAK_GOAL_MS = 10 * 60_000L

private val HOME_MOODS = listOf(
    TopPickMood.FEEL_GOOD,
    TopPickMood.CHILL,
    TopPickMood.ENERGY,
    TopPickMood.FOCUS,
    TopPickMood.LOVE,
    TopPickMood.FEELING_BLUE,
)

private fun isIndonesian(): Boolean = Locale.getDefault().language == "id"

private fun tr(id: String, en: String): String = if (isIndonesian()) id else en

/** The shelf of what the listener played, falling back to a track-row shelf. */
private fun List<HomeShelf>.playedShelf(): HomeShelf? =
    firstOrNull { it.title.equals("Recents", ignoreCase = true) }
        ?: firstOrNull { it.layout == ShelfLayout.LIST && it.items.isNotEmpty() }

private fun HomeShelf.playableItems(): List<ShelfItem> =
    items.filter { it.videoId != null || it.browseId != null }
        .distinctBy { it.videoId ?: it.browseId }

/** The few shelves left under "Continue" — music videos and the long tail are dropped. */
// azmusic-reco-v2
// Rak yang dibuat YouTube dari kebiasaan dengarmu didahulukan; tangga lagu, tren,
// podcast, dan siaran langsung diturunkan. Urutan asli dijaga di dalam tiap golongan.
private val PERSONAL_KEYS = listOf(
    "mixed for you", "for you", "daily discover", "similar to", "forgotten",
    "from your library", "your library", "based on", "more like", "your mix",
    "campuran", "untuk anda", "untukmu", "mirip", "terlupakan", "perpustakaan",
    "berdasarkan", "lagi seperti", "mix mu",
)
private val GENERIC_KEYS = listOf(
    "chart", "trending", "podcast", "radio", "live perf", "video",
    "tangga", "tren", "siaran", "langsung",
)

private fun HomeShelf.relevance(): Int {
    val t = title.lowercase()
    return when {
        PERSONAL_KEYS.any { t.contains(it) } -> 0
        GENERIC_KEYS.any { t.contains(it) } -> 2
        else -> 1
    }
}

internal fun List<HomeShelf>.recommendationShelves(): List<HomeShelf> {
    val played = playedShelf()
    val seen = HashSet<String>()
    played?.items?.forEach { item ->
        val id = item.videoId ?: item.browseId
        if (id != null) seen.add(id)
    }
    return filter { it !== played && it.layout != ShelfLayout.VIDEO && it.items.size >= 3 }
        .sortedBy { it.relevance() }
        .mapNotNull { shelf ->
            val fresh = shelf.items.filter { item ->
                val id = item.videoId ?: item.browseId
                id == null || seen.add(id)
            }
            if (fresh.size >= 3) shelf.copy(items = fresh) else null
        }
        .take(RECOMMENDATION_SHELVES)
}

internal fun LazyListScope.homeDashboardItems(
    shelves: List<HomeShelf>,
    streakDays: Int?,
    streakTodayMs: Long,
    onItemClick: (ShelfItem, String) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    onMoodClick: ((TopPickMood, String) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
) {
    item(key = "home-greeting", contentType = "home-greeting") { HomeGreeting() }

    val played = shelves.playedShelf()?.playableItems().orEmpty()
    val quick = played.take(QUICK_TILES)
    if (quick.size >= 2) {
        item(key = "home-quick", contentType = "home-quick") {
            Column(
                modifier = Modifier.padding(horizontal = PAGE_GUTTER).padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                quick.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { item ->
                            QuickTile(
                                item = item,
                                onClick = { onItemClick(item, "Recents") },
                                onLongPress = onItemLongPress?.let { { it(item) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    if (streakDays != null) {
        item(key = "home-streak", contentType = "home-streak") { StreakCard(streakDays, streakTodayMs) }
    }

    if (onMoodClick != null) {
        item(key = "home-moods", contentType = "home-moods") {
            ShelfRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(bottom = 22.dp),
            ) {
                items(HOME_MOODS) { mood ->
                    val title = stringResource(mood.titleRes())
                    val surface = LocalHomeSurface.current
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        modifier = Modifier
                            .then(surface(Modifier, RoundedCornerShape(50)))
                            .longPressMenuClickable(onClick = { onMoodClick(mood, title) }, onLongClick = null)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }

    val more = played.drop(QUICK_TILES).take(CONTINUE_ITEMS)
    if (more.size >= 2) {
        item(key = "home-continue", contentType = "home-continue") {
            val shelf = HomeShelf(
                title = tr("Lanjutkan", "Continue listening"),
                items = more,
                layout = ShelfLayout.CARDS,
            )
            Shelf(
                shelf = shelf,
                onItemClick = { onItemClick(it, "Recents") },
                onItemLongPress = onItemLongPress,
                currentSong = currentSong,
                isPlaying = isPlaying,
            )
        }
    }
}

@Composable
private fun HomeGreeting() {
    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val text = when (hour) {
        in 4..10 -> tr("Selamat pagi", "Good morning")
        in 11..14 -> tr("Selamat siang", "Good afternoon")
        in 15..17 -> tr("Selamat sore", "Good evening")
        else -> tr("Selamat malam", "Good night")
    }
    Text(
        text = text,
        style = MaterialTheme.typography.headlineLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(horizontal = PAGE_GUTTER).padding(top = 4.dp, bottom = 16.dp),
    )
}

@Composable
private fun QuickTile(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .height(56.dp)
            .then(LocalHomeSurface.current(Modifier, shape))
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = item.thumbnailUrl.artworkAt(ROW_ART_PX),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(56.dp).thumbnailBorder(shape),
        )
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
        )
    }
}

@Composable
private fun StreakCard(days: Int, todayMs: Long) {
    val doneToday = todayMs >= STREAK_GOAL_MS
    val minutes = (todayMs / 60_000L).toInt().coerceAtMost(10)
    val flame = if (days > 0) Color(0xFFFF9800) else MaterialTheme.colorScheme.onSurfaceVariant
    val headline = when {
        days > 0 -> tr("$days hari berturut-turut", "$days day streak")
        else -> tr("Mulai streak-mu", "Start your streak")
    }
    val detail = when {
        doneToday -> tr("Target hari ini tercapai. Pertahankan besok!", "Today's goal is done. Keep it going tomorrow!")
        days > 0 -> tr(
            "Dengarkan 10 menit hari ini untuk menjaga apimu ($minutes / 10 menit)",
            "Listen 10 minutes today to keep your flame ($minutes / 10 min)",
        )
        else -> tr(
            "Dengarkan 10 menit hari ini untuk memulai ($minutes / 10 menit)",
            "Listen 10 minutes today to get started ($minutes / 10 min)",
        )
    }
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = 18.dp)
            .fillMaxWidth()
            .then(LocalHomeSurface.current(Modifier, shape))
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = flame,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = headline,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth((todayMs.toFloat() / STREAK_GOAL_MS).coerceIn(0.02f, 1f))
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFF9800)),
                )
            }
        }
    }
}
