package com.music.azmusic.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.azmusic.data.settings.HiddenSongs

/** Songs hidden or snoozed from Home, with a way to bring each back. */
@Composable
internal fun HiddenSongsDialog(onDismiss: () -> Unit) {
    val indonesian = java.util.Locale.getDefault().language == "id"
    val version by HiddenSongs.version.collectAsStateWithLifecycle()
    val entries = remember(version) { HiddenSongs.list() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (indonesian) "Lagu tersembunyi" else "Hidden songs") },
        text = {
            if (entries.isEmpty()) {
                Text(
                    if (indonesian) "Belum ada lagu yang disembunyikan atau ditunda."
                    else "No songs are hidden or snoozed.",
                )
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(entries, key = { it.videoId }) { entry ->
                        val until = if (entry.until == HiddenSongs.FOREVER) {
                            if (indonesian) "Selamanya" else "For good"
                        } else {
                            val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                                .format(java.util.Date(entry.until))
                            if (indonesian) "Sampai $date" else "Until $date"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = entry.title.ifBlank { entry.videoId },
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = listOf(entry.artist, until).filter { it.isNotBlank() }.joinToString(" \u00b7 "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { HiddenSongs.unhide(entry.videoId) }) {
                                Text(if (indonesian) "Kembalikan" else "Restore")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (indonesian) "Tutup" else "Close") } },
    )
}
