package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.Http
import com.music.bitchord.data.lyrics.CustomLyricsKind
import com.music.bitchord.data.lyrics.CustomLyricsProvider
import com.music.bitchord.data.lyrics.CustomLyricsProviderError
import com.music.bitchord.data.lyrics.LyricsManifest
import com.music.bitchord.data.settings.AppSettings
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * The listener's own lyrics providers: any endpoint speaking the LRCLIB API.
 * They race after the built-ins on every lookup, and a win is credited to
 * the provider's name on the lyric panel.
 *
 * A server that is asleep is still worth storing — reachability is a Test,
 * not a gate — but nothing here is ever contacted until it is switched on.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun CustomLyricsProvidersDialog(hazeState: HazeState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val providers by AppSettings.customLyricsProviders.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(CustomLyricsKind.LRCLIB) }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reached by remember { mutableStateOf(false) }

    fun clearStatus() {
        status = null
        failed = false
        reached = false
    }

    suspend fun probe(url: String): Int? =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "BitChord lyrics probe")
                    .build()
                Http.transportClient.newCall(request).execute().use { it.code }
            }.getOrNull()
        }

    fun test() {
        working = true
        failed = false
        reached = false
        status = null
        scope.launch {
            try {
                val probeUrl = if (kind == CustomLyricsKind.LRCLIB) {
                    val base = CustomLyricsProvider.normalizeBaseUrl(baseUrl)
                    "$base/get".toHttpUrl().newBuilder()
                        .addQueryParameter("track_name", "test")
                        .addQueryParameter("artist_name", "test")
                        .addQueryParameter("duration", "180")
                        .build().toString()
                } else {
                    val provider = CustomLyricsProvider.fromManifest(baseUrl, label)
                    if (label.isBlank()) label = provider.label
                    LyricsManifest.queryUrl(provider.baseUrl, "test", "test", null, 180_000L)
                }
                // Either endpoint answers 404 when nothing matches: either
                // way the host speaks an API. Only silence is failure.
                val code = probe(probeUrl)
                if (code == 200 || code == 404) {
                    reached = true
                } else {
                    status = if (code == null) {
                        context.getString(R.string.custom_lyrics_unreachable)
                    } else {
                        context.getString(R.string.custom_lyrics_wrong_api, code)
                    }
                    failed = true
                }
            } catch (e: CustomLyricsProviderError) {
                status = e.message
                failed = true
            } catch (e: LyricsManifest.ManifestError) {
                status = e.message
                failed = true
            }
            working = false
        }
    }

    fun save() {
        if (kind == CustomLyricsKind.LRCLIB) {
            try {
                AppSettings.addCustomLyricsProvider(label, baseUrl)
            } catch (e: CustomLyricsProviderError) {
                status = e.message
                failed = true
                return
            }
            label = ""
            baseUrl = ""
            clearStatus()
            return
        }
        working = true
        failed = false
        status = null
        scope.launch {
            try {
                val provider = CustomLyricsProvider.fromManifest(baseUrl, label)
                AppSettings.setCustomLyricsProviders(AppSettings.customLyricsProviders.value + provider)
                label = ""
                baseUrl = ""
                clearStatus()
            } catch (e: CustomLyricsProviderError) {
                status = e.message
                failed = true
            } catch (e: LyricsManifest.ManifestError) {
                status = e.message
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
                text = stringResource(R.string.custom_lyrics_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = status ?: stringResource(R.string.custom_lyrics_description),
                modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = when {
                    status == null -> MaterialTheme.colorScheme.onSurface
                    failed -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                textAlign = TextAlign.Center,
            )
            providers.forEach { provider ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = provider.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = provider.host,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IosSwitch(
                        checked = provider.isEnabled,
                        onCheckedChange = { AppSettings.setCustomLyricsProviderEnabled(provider.id, it) },
                    )
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = { AppSettings.removeCustomLyricsProvider(provider.id) }) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = stringResource(R.string.remove),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                AlertRule()
            }
            if (providers.size >= CustomLyricsProvider.MAX_PROVIDERS) {
                Text(
                    text = stringResource(R.string.custom_lyrics_full),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (option in CustomLyricsKind.entries) {
                        val selected = option == kind
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(percent = 50))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                )
                                .clickable(enabled = !working) {
                                    kind = option
                                    if (failed) clearStatus()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(
                                    if (option == CustomLyricsKind.LRCLIB) R.string.custom_lyrics_kind_api
                                    else R.string.custom_lyrics_kind_manifest,
                                ),
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                PillTextField(
                    value = label,
                    onValueChange = {
                        label = it
                        if (failed) clearStatus()
                    },
                    placeholder = stringResource(R.string.custom_lyrics_name_hint),
                    enabled = !working,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                Spacer(Modifier.height(8.dp))
                PillTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        if (failed) clearStatus()
                    },
                    placeholder = stringResource(
                        if (kind == CustomLyricsKind.LRCLIB) R.string.custom_lyrics_url_hint
                        else R.string.custom_lyrics_manifest_hint,
                    ),
                    enabled = !working,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (!working) test() }),
                )
            }
            if (reached) {
                Text(
                    text = stringResource(R.string.custom_lyrics_reached),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        AlertRule()
        if (providers.size < CustomLyricsProvider.MAX_PROVIDERS) {
            // A manifest names its provider itself, so its label may be blank.
            val canSubmit = baseUrl.isNotBlank() &&
                (kind == CustomLyricsKind.MANIFEST || label.isNotBlank()) && !working
            AlertAction(
                label = stringResource(R.string.custom_lyrics_test),
                emphasised = false,
                onClick = ::test,
                enabled = canSubmit,
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.save),
                emphasised = true,
                onClick = ::save,
                enabled = canSubmit,
            )
            AlertRule()
        }
        AlertAction(
            label = stringResource(R.string.done),
            emphasised = providers.size >= CustomLyricsProvider.MAX_PROVIDERS,
            onClick = onDismiss,
            enabled = !working,
        )
    }
}
