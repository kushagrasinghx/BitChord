package com.music.bitchord.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.Http
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.catalogs.UserCatalogs
import com.music.bitchord.data.sources.AddonSource
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.catalogs.UserCatalogImporter
import com.music.bitchord.data.catalogs.parseUserCatalog
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/** Longest one addon may take resolving one catalog entry. */
private const val CATALOG_ADDON_TIMEOUT_MS = 12_000L

/**
 * Hosting entry for the catalog importer: the back handler, the dialog and
 * the done notice, kept out of the activity so its giant content composable
 * stays under the method size limit.
 */
@Composable
fun UserCatalogImportHost(
    hazeState: HazeState,
    notify: (String) -> Unit,
    onImported: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)
    UserCatalogImportDialog(
        hazeState = hazeState,
        onImported = { resolved, playlists ->
            onClose()
            onImported()
            notify(
                context.getString(
                    R.string.user_catalog_import_done,
                    resolved,
                    playlists.joinToString(", "),
                ),
            )
        },
        onDismiss = onClose,
    )
}

/**
 * Brings a curated catalog onto this device: paste its JSON, or a link to
 * the file, and each entry is matched to a stream and saved as a playlist.
 * Entries with no match are listed rather than dropped without a word.
 *
 * The same frosted card as the other importers. Nothing here is uploaded
 * anywhere — matching runs against the same search the app itself uses.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun UserCatalogImportDialog(
    hazeState: HazeState,
    onImported: (resolved: Int, playlists: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var failures by remember { mutableStateOf<List<String>?>(null) }

    fun start() {
        val fetchUrl = link.trim()
        val body = pasted.trim()
        if (fetchUrl.isEmpty() && body.isEmpty()) return
        working = true
        failed = false
        failures = null
        status = context.getString(R.string.user_catalog_import_fetching)
        scope.launch {
            try {
                val raw = if (fetchUrl.isNotEmpty()) {
                    if (!fetchUrl.startsWith("http://") && !fetchUrl.startsWith("https://")) {
                        error(context.getString(R.string.user_catalog_import_bad_link))
                    }
                    withContext(Dispatchers.IO) {
                        val request = Request.Builder()
                            .url(fetchUrl)
                            .header("User-Agent", "BitChord catalog import")
                            .build()
                        Http.transportClient.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) error("HTTP ${response.code}")
                            response.body?.string().orEmpty()
                        }
                    }
                } else {
                    body
                }
                val catalog = parseUserCatalog(raw).getOrThrow()
                // YouTube Music plus every enabled addon, so a catalog is not
                // limited to what one catalogue holds. The matcher ranks the
                // pooled candidates; the stored song keeps whichever source
                // won and streams from it at play time.
                val addons = SourceRegistry.active().filterIsInstance<AddonSource>()
                val report = UserCatalogImporter.import(
                    catalog = catalog,
                    search = { query, title, artist ->
                        val ytm = async {
                            YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
                                ?.filterIsInstance<SearchResult.Track>()
                                ?.map { it.song }
                                .orEmpty()
                        }
                        val fromAddons = addons.map { addon ->
                            async {
                                withTimeoutOrNull(CATALOG_ADDON_TIMEOUT_MS) {
                                    addon.search(
                                        query,
                                        limit = 10,
                                        waitForAll = false,
                                        request = null,
                                        target = TrackMatcher.Target(title = title, artist = artist),
                                    )
                                }.orEmpty()
                            }
                        }
                        (listOf(ytm) + fromAddons).awaitAll().flatten()
                    },
                    savePlaylist = { name, songs -> UserCatalogs.upsert(name, catalog.description, songs).id },
                    onProgress = { done, total ->
                        status = context.getString(R.string.user_catalog_import_matching, done, total)
                    },
                )
                onImported(report.resolved, report.playlistNames)
                if (report.failures.isEmpty()) onDismiss() else failures = report.failures
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                status = e.message ?: context.getString(R.string.user_catalog_import_failed)
                failed = true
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
                text = stringResource(R.string.user_catalog_import_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            val missed = failures
            if (missed != null) {
                Text(
                    text = stringResource(R.string.user_catalog_import_unmatched, missed.size),
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    missed.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Text(
                    text = status ?: stringResource(R.string.user_catalog_import_description),
                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = when {
                        status == null -> MaterialTheme.colorScheme.onSurface
                        failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    textAlign = TextAlign.Center,
                )
                PillTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        if (failed) {
                            status = null
                            failed = false
                        }
                    },
                    placeholder = stringResource(R.string.user_catalog_import_link_hint),
                    enabled = !working,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (!working) start() }),
                )
                Text(
                    text = stringResource(R.string.user_catalog_import_or),
                    modifier = Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BasicTextField(
                    value = pasted,
                    onValueChange = {
                        pasted = it
                        if (failed) {
                            status = null
                            failed = false
                        }
                    },
                    enabled = !working,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 110.dp, max = 220.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
                if (pasted.isEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.user_catalog_import_json_hint),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        AlertRule()
        if (failures != null) {
            AlertAction(label = stringResource(R.string.done), emphasised = true, onClick = onDismiss)
        } else {
            AlertAction(
                label = stringResource(R.string.user_catalog_import_button),
                emphasised = true,
                onClick = ::start,
                enabled = (link.isNotBlank() || pasted.isNotBlank()) && !working,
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
