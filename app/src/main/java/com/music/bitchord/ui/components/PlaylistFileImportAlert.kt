package com.music.bitchord.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.importer.ImportedPlaylist
import com.music.bitchord.data.importer.ImportedTrack
import com.music.bitchord.data.importer.PlaylistFileException
import com.music.bitchord.data.importer.PlaylistFileParser
import com.music.bitchord.data.importer.PlaylistFileResolver
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.Song
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * A playlist file the listener picked: say what is in it, let them name it,
 * match its songs, keep the result. The file counterpart of
 * [SpotifyImportAlert], on the same card.
 */
@Composable
fun PlaylistFileImportAlert(
    uri: Uri,
    hazeState: HazeState,
    signedIn: Boolean,
    /** Called once the songs are matched; [privacy] is meaningful only when signed in. */
    onImported: (title: String, privacy: PlaylistPrivacy, songs: List<Song>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by remember(uri) { mutableStateOf<ImportedPlaylist?>(null) }
    var title by remember(uri) { mutableStateOf("") }
    var privacy by remember(uri) { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    var working by remember(uri) { mutableStateOf(false) }
    var status by remember(uri) { mutableStateOf<String?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    var unmatched by remember(uri) { mutableStateOf<List<ImportedTrack>?>(null) }

    fun fail(message: Int) {
        status = context.getString(message)
        failed = true
    }

    LaunchedEffect(uri) {
        try {
            val read = withContext(Dispatchers.IO) { readPlaylistFile(context, uri) }
            file = read
            title = read.name
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlaylistFileException) {
            fail(
                when (e.reason) {
                    PlaylistFileException.Reason.UNSUPPORTED -> R.string.playlist_file_unsupported
                    PlaylistFileException.Reason.EMPTY -> R.string.playlist_file_empty
                    PlaylistFileException.Reason.TOO_LARGE -> R.string.playlist_file_too_large
                },
            )
        } catch (e: Exception) {
            fail(R.string.playlist_file_unreadable)
        }
    }

    fun start(playlist: ImportedPlaylist) {
        working = true
        failed = false
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    PlaylistFileResolver.resolve(playlist.tracks) { done, total ->
                        status = context.getString(R.string.spotify_import_matching, done, total)
                    }
                }
                if (result.songs.isEmpty()) {
                    fail(R.string.playlist_file_none)
                } else {
                    onImported(title.trim().ifBlank { playlist.name }, privacy, result.songs)
                    if (result.unmatched.isEmpty()) onDismiss() else unmatched = result.unmatched
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(R.string.playlist_file_none)
            }
            working = false
        }
    }

    AlertScaffold(hazeState = hazeState, onDismiss = { if (!working) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.playlist_file_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            val missed = unmatched
            val playlist = file
            Text(
                text = when {
                    missed != null -> stringResource(R.string.spotify_import_unmatched, missed.size)
                    status != null -> status.orEmpty()
                    playlist != null -> pluralStringResource(
                        R.plurals.playlist_file_found, playlist.tracks.size, playlist.tracks.size,
                    )
                    else -> stringResource(R.string.playlist_file_reading)
                },
                modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (missed != null) {
                ImportUnmatchedList(
                    missed.map { if (it.artist.isBlank()) it.title else "${it.title} · ${it.artist}" },
                )
            } else if (playlist != null) {
                PillTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = stringResource(R.string.playlist_file_name_hint),
                    enabled = !working,
                )
                if (signedIn) {
                    ImportPrivacyPicker(selected = privacy, enabled = !working) { privacy = it }
                }
            }
        }
        AlertRule()
        if (unmatched != null) {
            AlertAction(label = stringResource(R.string.done), emphasised = true, onClick = onDismiss)
        } else {
            AlertAction(
                label = stringResource(R.string.spotify_import_button),
                emphasised = true,
                onClick = { file?.let(::start) },
                enabled = file != null && !working,
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.cancel),
                emphasised = false,
                onClick = onDismiss,
                enabled = !working,
            )
        }
    }
}

private fun readPlaylistFile(context: Context, uri: Uri): ImportedPlaylist {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        ?: uri.lastPathSegment.orEmpty()
    // Read one byte past the limit at most: enough for the parser to refuse it.
    val bytes = ByteArrayOutputStream()
    (resolver.openInputStream(uri) ?: throw IOException("No stream for $uri")).use { input ->
        val buffer = ByteArray(16 * 1024)
        while (bytes.size() <= PlaylistFileParser.MAX_BYTES) {
            val read = input.read(buffer)
            if (read < 0) break
            bytes.write(buffer, 0, read)
        }
    }
    return PlaylistFileParser.parse(name, bytes.toByteArray())
}
