package com.music.bitchord.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.themes.InstalledTheme
import com.music.bitchord.themes.ThemeSource
import com.music.bitchord.themes.ThemeStore
import com.music.bitchord.themes.parseHexColor

/**
 * La galeria de temas: los que trae la app, los que importo el usuario, y el
 * boton para traer uno nuevo.
 *
 * Se abre desde Ajustes > Apariencia. Es una pantalla entera y no una hoja
 * porque cada tema tiene que poder verse con sus colores, su nombre y quien lo
 * hizo, y porque importar abre el selector de archivos del sistema, que encima
 * de una hoja se pelea con el gesto de cerrar.
 */
@Composable
fun ThemeGallery(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val themes by ThemeStore.themes.collectAsStateWithLifecycle()
    val active by ThemeStore.active.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<InstalledTheme?>(null) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            ThemeStore.import(context, uri)
                .onSuccess { theme ->
                    ThemeStore.apply(context, theme.spec.id)
                    Toast.makeText(
                        context,
                        context.getString(R.string.theme_imported, theme.spec.displayName),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                .onFailure { error ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.theme_import_failed, error.message ?: ""),
                        Toast.LENGTH_LONG,
                    ).show()
                }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.themes),
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close))
                    }
                }

                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item {
                        SettingsRow(
                            icon = Icons.Rounded.RestartAlt,
                            title = stringResource(R.string.theme_default_look),
                            subtitle = stringResource(R.string.theme_default_look_subtitle),
                            value = if (active == null) stringResource(R.string.theme_active) else null,
                            onClick = {
                                ThemeStore.clear(context)
                                Toast.makeText(context, R.string.theme_default_look, Toast.LENGTH_SHORT).show()
                            },
                        )
                        HorizontalDivider()
                    }

                    items(themes, key = { it.spec.id }) { theme ->
                        ThemeRow(
                            theme = theme,
                            isActive = active?.spec?.id == theme.spec.id,
                            onApply = {
                                ThemeStore.apply(context, theme.spec.id)
                                onDismiss()
                            },
                            onShare = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, theme.spec.displayName)
                                    putExtra(Intent.EXTRA_TEXT, ThemeStore.exportText(theme))
                                }
                                context.startActivity(Intent.createChooser(send, theme.spec.displayName))
                            },
                            onDelete = { pendingDelete = theme },
                        )
                        HorizontalDivider()
                    }

                    item {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Text(
                                text = stringResource(R.string.theme_help),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null)
                                Spacer(Modifier.width(10.dp))
                                Text(stringResource(R.string.theme_import))
                            }
                            Spacer(Modifier.height(10.dp))
                            FilledTonalButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(ThemeStore.template()))
                                    Toast.makeText(context, R.string.theme_template_copied, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                Spacer(Modifier.width(10.dp))
                                Text(stringResource(R.string.theme_copy_template))
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { theme ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.theme_delete_title)) },
            text = { Text(stringResource(R.string.theme_delete_message, theme.spec.displayName)) },
            confirmButton = {
                TextButton(onClick = {
                    ThemeStore.delete(context, theme.spec.id)
                    pendingDelete = null
                    Toast.makeText(context, R.string.theme_deleted, Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ThemeRow(
    theme: InstalledTheme,
    isActive: Boolean,
    onApply: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val byAuthor = theme.spec.author.takeIf { it.isNotBlank() }
        ?.let { stringResource(R.string.theme_by_author, it) }
    val included = if (theme.source == ThemeSource.BUILTIN) stringResource(R.string.theme_included) else null
    val subtitle = listOfNotNull(
        theme.spec.description.takeIf { it.isNotBlank() },
        byAuthor,
        included,
    ).joinToString(" · ")
    SettingsRow(
        title = theme.spec.displayName,
        subtitle = subtitle,
        iconContent = { ThemeSwatches(theme) },
        value = if (isActive) stringResource(R.string.theme_active) else null,
        onClick = onApply,
        trailing = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = null)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.theme_share)) },
                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onShare()
                        },
                    )
                    if (theme.canDelete) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.theme_delete)) },
                            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        },
    )
}

/** Tres muestras del tema: acento, fondo y superficie, que es lo que lo define. */
@Composable
private fun ThemeSwatches(theme: InstalledTheme) {
    val colors = theme.spec.colors
    val scheme = theme.spec.toColorScheme()
    val accent = colors["primary"]?.let(::parseHexColor) ?: scheme.primary
    val back = colors["background"]?.let(::parseHexColor) ?: scheme.background
    val surface = colors["surfaceVariant"]?.let(::parseHexColor) ?: scheme.surfaceVariant
    Row(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(back),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Spacer(Modifier.width(3.dp))
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(surface),
        )
    }
}
