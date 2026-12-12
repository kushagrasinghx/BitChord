package com.music.azmusic.ui.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.music.azmusic.data.chords.*
import kotlinx.coroutines.CancellationException
import java.util.Locale

/** Searches only when requested; never adds network work to startup or audio playback. */
@Composable
internal fun GuitarChordPanel(trackKey: String, title: String, artist: String) {
    val id = Locale.getDefault().language == "id"
    val uriHandler = LocalUriHandler.current
    var open by rememberSaveable(trackKey) { mutableStateOf(false) }
    var shift by rememberSaveable(trackKey) { mutableIntStateOf(0) }
    var retry by remember(trackKey) { mutableIntStateOf(0) }
    var versions by remember(trackKey, title, artist) { mutableStateOf<List<ChordVersion>>(emptyList()) }
    var unavailable by remember(trackKey, title, artist) { mutableStateOf<List<ChordSource>>(emptyList()) }
    var selected by remember(trackKey, title, artist) { mutableStateOf<ChordVersion?>(null) }
    var chart by remember(trackKey, title, artist) { mutableStateOf<OnlineChordChart?>(null) }
    var searching by remember(trackKey) { mutableStateOf(false) }
    var loading by remember(trackKey) { mutableStateOf(false) }
    var failed by remember(trackKey) { mutableStateOf(false) }
    var searched by remember(trackKey, title, artist) { mutableStateOf(false) }

    LaunchedEffect(open, trackKey, title, artist, retry) {
        if (!open || searched) return@LaunchedEffect
        searching = true
        failed = false
        try {
            val result = OnlineChords.search(title, artist)
            versions = result.versions
            unavailable = result.unavailable
            failed = result.unavailable.size == ChordSource.entries.size
            selected = bestChordMatch(versions, title, artist)
            searched = true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { searching = false }
    }
    LaunchedEffect(open, selected, retry) {
        val version = selected ?: return@LaunchedEffect
        if (!open || chart?.version == version) return@LaunchedEffect
        loading = true
        failed = false
        chart = null
        shift = 0
        try { chart = OnlineChords.chart(version) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    TextButton(onClick = { open = true }) {
        Text(if (id) "Chord gitar · Cari online" else "Guitar chords · Find online")
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(if (id) "Chord gitar" else "Guitar chords") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text("$title · $artist", style = MaterialTheme.typography.titleSmall)
                Text(if (id) "Pencarian multi-sumber · Versi komunitas, tidak tersinkron dengan audio."
                    else "Multi-source search · Community versions, not synced to audio.",
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                if (searching || loading) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(if (id) "Mencari chord…" else "Finding chords…")
                }
                if (failed) Text(if (id) "Tidak dapat memuat chord. Periksa koneksi atau coba lagi; sumber mungkin sedang membatasi akses."
                    else "Could not load chords. Check your connection or retry; the source may be restricting access.")
                if (unavailable.isNotEmpty() && !searching) Text(
                    (if (id) "Sumber tidak tersedia: " else "Unavailable sources: ") + unavailable.joinToString { it.label },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (searched && versions.isEmpty() && !failed) Text(if (id) "Chord belum ditemukan untuk lagu ini."
                    else "No chord versions found for this song.")
                if (!searching && versions.isNotEmpty()) {
                    Text(if (id) "Pilih versi" else "Choose version", style = MaterialTheme.typography.labelLarge)
                    versions.forEach { version ->
                        TextButton(onClick = { selected = version }) {
                            Text("${if (selected == version) "✓ " else ""}${version.artist} — ${version.title} · ${version.source.label}${if (version.version.isNotBlank()) " · v${version.version}" else ""}")
                        }
                    }
                }
                chart?.let { result ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { shift-- }, enabled = shift > -12) { Text("−") }
                        TextButton(onClick = { shift = 0 }) { Text("${if (shift > 0) "+" else ""}$shift st · Reset") }
                        TextButton(onClick = { shift++ }, enabled = shift < 12) { Text("+") }
                    }
                    Text(if (id) "Transpose hanya mengubah chord, bukan audio." else "Transpose changes chords, not audio.",
                        style = MaterialTheme.typography.bodySmall)
                    SelectionContainer {
                        Text(remember(result.text, shift) { transposeChordPro(result.text, shift) },
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 12.dp))
                    }
                }
                selected?.let { version ->
                    TextButton(onClick = { uriHandler.openUri(version.url) }) {
                        Text((if (id) "Sumber / kredit: " else "Source / credits: ") + version.source.label)
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (chart == null && selected != null) { retry++ }
                else { searched = false; selected = null; chart = null; retry++ }
            }, enabled = !searching && !loading) { Text(if (id) "Coba lagi" else "Retry") }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(if (id) "Selesai" else "Done") } },
    )
}
