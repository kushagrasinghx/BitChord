package com.music.azmusic.ui.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import com.music.azmusic.ui.rememberIsForeground
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.music.azmusic.data.chords.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import java.util.Locale

/** Searches only when requested; never adds network work to startup or audio playback. */
@Composable
internal fun GuitarChordPanel(trackKey: String, title: String, artist: String, showButton: Boolean = true, enabled: Boolean? = null, onScrollingChange: (Boolean) -> Unit = {}) {
    val id = Locale.forLanguageTag(appLanguageTag()).language == "id"
    val uriHandler = LocalUriHandler.current
    val foreground = rememberIsForeground()
    val density = LocalDensity.current.density
    var autoScroll by remember(trackKey) { mutableStateOf(false) }
    var readerSize by rememberSaveable { mutableIntStateOf(14) }
    var scrollSpeed by rememberSaveable { mutableIntStateOf(1) }
    val readerScroll = rememberScrollState()
    val readerDragged by readerScroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(readerDragged, foreground) {
        // Reading manually, or leaving the app, takes priority over auto-scroll.
        if (readerDragged || !foreground) autoScroll = false
    }
    val scrollingCallback by rememberUpdatedState(onScrollingChange)
    LaunchedEffect(readerScroll) {
        snapshotFlow { readerScroll.isScrollInProgress }.collect { scrollingCallback(it) }
    }
    DisposableEffect(Unit) { onDispose { scrollingCallback(false) } }
    var showTools by remember(trackKey) { mutableStateOf(false) }
    var localOpen by rememberSaveable(trackKey) { mutableStateOf(false) }
    val open = enabled ?: localOpen
    var shift by rememberSaveable(trackKey) { mutableIntStateOf(0) }
    var queryTitle by rememberSaveable(trackKey, title, artist) { mutableStateOf(title) }
    var queryArtist by rememberSaveable(trackKey, title, artist) { mutableStateOf(artist) }
    var activeTitle by rememberSaveable(trackKey, title, artist) { mutableStateOf(title) }
    var activeArtist by rememberSaveable(trackKey, title, artist) { mutableStateOf(artist) }
    var editQuery by rememberSaveable(trackKey) { mutableStateOf(false) }
    var sourceFilter by remember(trackKey) { mutableStateOf<ChordSource?>(null) }
    var showVersions by remember(trackKey) { mutableStateOf(false) }
    var pending by remember(trackKey) { mutableStateOf<List<ChordSource>>(emptyList()) }
    var searchFailed by remember(trackKey) { mutableStateOf(false) }
    var retry by remember(trackKey) { mutableIntStateOf(0) }
    var versions by remember(trackKey, title, artist) { mutableStateOf<List<ChordVersion>>(emptyList()) }
    var unavailable by remember(trackKey, title, artist) { mutableStateOf<List<ChordSource>>(emptyList()) }
    var selected by remember(trackKey, title, artist) { mutableStateOf<ChordVersion?>(null) }
    var automaticSelection by remember(trackKey, title, artist) { mutableStateOf(true) }
    var attemptedVersions by remember(trackKey, title, artist) { mutableStateOf<Set<String>>(emptySet()) }
    var chart by remember(trackKey, title, artist) { mutableStateOf<OnlineChordChart?>(null) }
    var searching by remember(trackKey) { mutableStateOf(false) }
    var loading by remember(trackKey) { mutableStateOf(false) }
    var failed by remember(trackKey) { mutableStateOf(false) }
    var searched by remember(trackKey, title, artist) { mutableStateOf(false) }
    var sourceOpenFailed by remember(trackKey) { mutableStateOf(false) }

    LaunchedEffect(open, trackKey, activeTitle, activeArtist, retry) {
        if (!open || searched) return@LaunchedEffect
        searching = true
        searchFailed = false
        versions = emptyList()
        unavailable = emptyList()
        try {
            OnlineChords.searchUpdates(activeTitle, activeArtist, forceRefresh = retry > 0).collect { progress ->
                versions = progress.versions
                unavailable = progress.unavailable
                pending = progress.pending
                if (selected == null && automaticSelection) {
                    selected = bestChordMatch(versions.filter { it.url !in attemptedVersions }, activeTitle, activeArtist)
                }
                searched = progress.pending.isEmpty()
                searchFailed = searched && progress.unavailable.size == ChordSource.entries.size
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { searchFailed = true }
        finally { searching = false }
    }

    LaunchedEffect(open, selected, retry) {
        val version = selected ?: return@LaunchedEffect
        if (!open || chart?.version == version) return@LaunchedEffect
        readerScroll.scrollTo(0)
        loading = true
        sourceOpenFailed = false
        autoScroll = false
        failed = false
        chart = null
        shift = 0
        try { chart = OnlineChords.chart(version, forceRefresh = retry > 0) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            failed = true
            // Only exact automatic matches may fall back silently. A manually
            // selected arrangement must never be replaced by a different one.
            if (automaticSelection) {
                attemptedVersions = attemptedVersions + version.url
                selected = bestChordMatch(versions.filter { it.url !in attemptedVersions }, activeTitle, activeArtist)
            }
        }
        finally { loading = false }
    }
    LaunchedEffect(open, autoScroll, foreground, chart?.version?.url, scrollSpeed, density) {
        if (!open || !autoScroll || !foreground || chart == null) return@LaunchedEffect
        while (isActive) {
            delay(50)
            if (readerScroll.value >= readerScroll.maxValue) {
                autoScroll = false
                break
            }
            // Gentle, density-independent reading speed; not tied to audio timestamps.
            readerScroll.scrollBy(density * scrollSpeed * 0.6f)
        }
    }
    if (showButton) TextButton(onClick = { localOpen = !localOpen }) {
        Text(if (id) "Chord gitar" else "Guitar chords", color = chromeWhite(0.85f))
    }
    if (open) {
        CompositionLocalProvider(LocalContentColor provides chromeWhite(0.9f)) {
            Column(Modifier.fillMaxSize().verticalScroll(readerScroll).padding(horizontal = 16.dp)) {
                Text("$title · $artist", style = MaterialTheme.typography.titleSmall)
                Text(if (id) "Pencarian multi-sumber · Versi komunitas, tidak tersinkron dengan audio."
                    else "Multi-source search · Community versions, not synced to audio.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { showTools = !showTools }) {
                    Text(if (id) "Versi & pengaturan chord" else "Versions & chord settings")
                }
                if (chart == null || showTools) {
                    TextButton(onClick = { editQuery = !editQuery }) {
                        Text(if (id) "Koreksi judul / artis" else "Correct title / artist")
                    }
                    if (editQuery) {
                        OutlinedTextField(value = queryTitle, onValueChange = { queryTitle = it.take(200) },
                            label = { Text(if (id) "Judul" else "Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = queryArtist, onValueChange = { queryArtist = it.take(100) },
                            label = { Text(if (id) "Artis" else "Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = {
                            activeTitle = queryTitle.trim(); activeArtist = queryArtist.trim()
                            searched = false; selected = null; chart = null; failed = false
                            sourceFilter = null; shift = 0; retry++; editQuery = false
                            automaticSelection = true; attemptedVersions = emptySet()
                        }, enabled = queryTitle.isNotBlank()) { Text(if (id) "Cari" else "Search") }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (searching || loading) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(if (loading) { if (id) "Memuat versi chord…" else "Loading chord version…" }
                            else (if (id) "Mencari: " else "Searching: ") + pending.joinToString { it.label })
                    }
                    if (failed || searchFailed) Text(if (id) "Tidak dapat memuat chord. Periksa koneksi atau coba lagi; sumber mungkin sedang membatasi akses."
                        else "Could not load chords. Check your connection or retry; the source may be restricting access.")
                    if (unavailable.isNotEmpty()) Text(
                        (if (id) "Sumber tidak tersedia: " else "Unavailable sources: ") + unavailable.joinToString { it.label },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (searched && versions.isEmpty() && !searchFailed) Text(if (id) "Chord belum ditemukan untuk lagu ini."
                        else "No chord versions found for this song.")
                    if (versions.isNotEmpty()) {
                        TextButton(onClick = { showVersions = !showVersions }) {
                            Text((if (id) "Versi tersedia" else "Available versions") + " (${versions.size})")
                        }
                        if (showVersions || chart == null) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = sourceFilter == null, onClick = { sourceFilter = null },
                                    label = { Text(if (id) "Semua" else "All") })
                                ChordSource.entries.forEach { source ->
                                    FilterChip(selected = sourceFilter == source, onClick = { sourceFilter = source },
                                        label = { Text("${source.label} (${versions.count { it.source == source }})") })
                                }
                            }
                            versions.filter { sourceFilter == null || it.source == sourceFilter }.forEach { version ->
                                TextButton(onClick = { automaticSelection = false; selected = version; showVersions = false }) {
                                    Text("${if (selected == version) "✓ " else ""}${version.artist} — ${version.title} · ${version.source.label}${if (version.version.isNotBlank()) " · v${version.version}" else ""}")
                                }
                            }
                        }
                    }
                }
                chart?.let { result ->
                    if (showTools) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { shift-- }, enabled = shift > -12,
                                modifier = Modifier.semantics { contentDescription = if (id) "Turunkan chord satu semitone" else "Transpose chords down one semitone" }) { Text("−") }
                            TextButton(onClick = { shift = 0 }) { Text("${if (shift > 0) "+" else ""}$shift st · Reset") }
                            TextButton(onClick = { shift++ }, enabled = shift < 12,
                                modifier = Modifier.semantics { contentDescription = if (id) "Naikkan chord satu semitone" else "Transpose chords up one semitone" }) { Text("+") }
                        }
                        Text(if (id) "Transpose hanya mengubah chord, bukan audio." else "Transpose changes chords, not audio.",
                            style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { readerSize-- }, enabled = readerSize > 12,
                                modifier = Modifier.semantics { contentDescription = if (id) "Perkecil teks chord" else "Decrease chord text size" }) { Text("A−") }
                            TextButton(onClick = { readerSize++ }, enabled = readerSize < 24,
                                modifier = Modifier.semantics { contentDescription = if (id) "Perbesar teks chord" else "Increase chord text size" }) { Text("A+") }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { scrollSpeed = scrollSpeed % 3 + 1 }) { Text(if (id) "Kecepatan ${scrollSpeed}×" else "Speed ${scrollSpeed}×") }
                            TextButton(onClick = { autoScroll = !autoScroll }, enabled = readerScroll.maxValue > 0) {
                                Text(if (autoScroll) { if (id) "Jeda" else "Pause" }
                                    else { if (id) "Gulir" else "Scroll" })
                            }
                        }
                    }
                    SelectionContainer {
                        val reading = remember(result.text, shift) {
                            buildAnnotatedString {
                                chordProReadingLines(transposeChordPro(result.text, shift)).forEachIndexed { index, line ->
                                    if (index > 0) append("\n")
                                    if (line.isChord) withStyle(SpanStyle(
                                        color = Color(0xFFFFD68A), fontWeight = FontWeight.SemiBold,
                                    )) { append(line.text) }
                                    else append(line.text)
                                }
                            }
                        }
                        Text(reading,
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
                            fontSize = readerSize.sp, lineHeight = (readerSize * 1.5f).sp,
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 64.dp))
                    }
                }
                if (sourceOpenFailed) Text(if (id) "Tidak ada aplikasi yang dapat membuka tautan sumber."
                    else "No application could open the source link.", style = MaterialTheme.typography.bodySmall)
                selected?.let { version ->
                    TextButton(onClick = { sourceOpenFailed = runCatching { uriHandler.openUri(version.url) }.isFailure }) {
                        Text((if (id) "Sumber / kredit: " else "Source / credits: ") + version.source.label)
                    }
                }
                TextButton(onClick = {
                    if (chart == null && selected != null) retry++
                    else {
                        searched = false; selected = null; chart = null; retry++
                        automaticSelection = true; attemptedVersions = emptySet()
                    }
                }, enabled = !searching && !loading) { Text(if (id) "Coba lagi" else "Retry") }
            }
        }
    }
}

/** Companion to the Latin/translation controls; toggles the inline lyric reader. */
@Composable
internal fun GuitarChordToggleButton(selected: Boolean, onClick: () -> Unit) {
    val id = Locale.forLanguageTag(appLanguageTag()).language == "id"
    FilledTonalIconToggleButton(checked = selected, onCheckedChange = { onClick() },
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = if (id) "Chord gitar" else "Guitar chords"
        }) {
        Text("Chord", style = MaterialTheme.typography.labelSmall)
    }
}
