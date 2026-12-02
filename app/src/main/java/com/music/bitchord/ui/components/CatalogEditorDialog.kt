package com.music.bitchord.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.music.bitchord.R
import com.music.bitchord.data.catalogs.CatalogSources
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.launch

/**
 * Adds a catalog file: paste its address, test that it answers with
 * catalogs, save it into [CatalogSources]. Same frosted card as the other
 * server editors; removal lives on the row, where something stored exists.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun CatalogEditorDialog(hazeState: HazeState, onSaved: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsGood by remember { mutableStateOf(false) }

    fun run(thenSave: Boolean) {
        busy = true
        status = null
        statusIsGood = false
        scope.launch {
            val found = runCatching { CatalogSources.identify(baseUrl).getOrThrow() }
            val source = found.getOrNull()
            if (source == null) {
                statusIsGood = false
                status = found.exceptionOrNull()?.message
                busy = false
                return@launch
            }
            if (thenSave) {
                CatalogSources.add(source)
                onSaved()
                onDismiss()
            } else {
                statusIsGood = true
                status = context.getString(R.string.catalog_test_ok, source.name)
            }
            busy = false
        }
    }

    ServerEditorAlert(
        hazeState = hazeState,
        title = stringResource(R.string.catalog_add),
        description = stringResource(R.string.catalog_add_detail),
        fields = listOf(
            EditorField(
                value = baseUrl,
                onChange = {
                    baseUrl = it
                    status = null
                },
                placeholder = stringResource(R.string.catalog_url_hint),
                keyboardType = KeyboardType.Uri,
            ),
        ),
        status = status,
        statusIsGood = statusIsGood,
        testing = busy,
        canSubmit = baseUrl.isNotBlank(),
        onTest = { run(false) },
        onSave = { run(true) },
        onRemove = null,
        onDismiss = onDismiss,
    )
}
