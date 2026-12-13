package com.music.bitchord.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.canvas.CustomArtworkEntry
import com.music.bitchord.data.canvas.CustomArtworkKind
import com.music.bitchord.data.canvas.CustomArtworkStore
import com.music.bitchord.ui.icons.SfIcons
import kotlinx.coroutines.launch

/**
 * Settings → Custom artwork.
 *
 * The four things a listener can supply are one list rather than four screens:
 * they are added by the same form, differ only in what they are matched
 * against, and are removed from the same place. Canvases are videos; signatures
 * and album logos are images.
 */
@Composable
internal fun CustomArtworkSettings() {
    val entries by CustomArtworkStore.entries.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<CustomArtworkKind?>(null) }
    var removing by remember { mutableStateOf<CustomArtworkEntry?>(null) }

    SettingsGroup(
        header = stringResource(R.string.custom_artwork_add),
        footer = stringResource(R.string.custom_artwork_local_note),
    ) {
        CustomArtworkKind.entries.forEachIndexed { index, kind ->
            if (index > 0) RowDivider()
            SettingsRow(
                icon = kind.icon,
                title = stringResource(kind.labelRes),
                subtitle = stringResource(kind.subtitleRes),
                onClick = { editing = kind },
            )
        }
    }

    if (entries.isNotEmpty()) {
        SettingsGroup(header = stringResource(R.string.custom_artwork_saved)) {
            entries.forEachIndexed { index, entry ->
                if (index > 0) RowDivider()
                val kindLabel = stringResource(entry.kind.labelRes)
                SettingsRow(
                    icon = entry.kind.icon,
                    title = entry.title,
                    subtitle = if (entry.artist.isNotBlank()) "$kindLabel · ${entry.artist}" else kindLabel,
                    trailing = {
                        IconButton(onClick = { removing = entry }) {
                            androidx.compose.material3.Icon(
                                imageVector = SfIcons.Trash,
                                contentDescription = stringResource(R.string.remove),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }
        }
    } else {
        SettingsGroup {
            Text(
                text = stringResource(R.string.custom_artwork_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            )
        }
    }

    editing?.let { kind ->
        CustomArtworkDialog(kind = kind, onDismiss = { editing = null })
    }

    removing?.let { entry ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.custom_artwork_remove_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.custom_artwork_remove_message,
                        entry.title,
                        stringResource(entry.kind.labelRes).lowercase(),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        CustomArtworkStore.remove(entry.id)
                        removing = null
                    },
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun CustomArtworkDialog(kind: CustomArtworkKind, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember(kind) { mutableStateOf("") }
    var artist by remember(kind) { mutableStateOf("") }
    var picked by remember(kind) { mutableStateOf<Uri?>(null) }
    var pickedName by remember(kind) { mutableStateOf<String?>(null) }
    var error by remember(kind) { mutableStateOf<String?>(null) }
    var saving by remember(kind) { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            picked = uri
            pickedName = displayName(context, uri) ?: uri.lastPathSegment?.substringAfterLast('/')
            error = null
        }
    }

    val isAlbumKeyed = kind == CustomArtworkKind.ALBUM_CANVAS || kind == CustomArtworkKind.ALBUM_LOGO
    val effectiveArtist = if (kind == CustomArtworkKind.ARTIST_SIGNATURE) title else artist
    val titleLabel = when {
        kind == CustomArtworkKind.ARTIST_SIGNATURE -> stringResource(R.string.custom_artwork_artist)
        isAlbumKeyed -> stringResource(R.string.custom_artwork_album)
        else -> stringResource(R.string.custom_artwork_song_title)
    }
    val canSave = !saving && picked != null && effectiveArtist.isNotBlank() &&
        (kind == CustomArtworkKind.ARTIST_SIGNATURE || title.isNotBlank())

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(kind.labelRes)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(kind.subtitleRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it; error = null },
                    label = { Text(titleLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (kind != CustomArtworkKind.ARTIST_SIGNATURE) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = artist,
                        onValueChange = { artist = it; error = null },
                        label = { Text(stringResource(R.string.custom_artwork_artist)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = { picker.launch(if (kind.isVideo) arrayOf("video/*") else arrayOf("image/*")) },
                    enabled = !saving,
                ) {
                    Text(
                        pickedName ?: stringResource(
                            if (kind.isVideo) R.string.custom_artwork_choose_video else R.string.custom_artwork_choose_image,
                        ),
                    )
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    val source = picked ?: return@TextButton
                    saving = true
                    error = null
                    scope.launch {
                        val result = CustomArtworkStore.add(
                            kind = kind,
                            songTitle = if (kind == CustomArtworkKind.ARTIST_SIGNATURE) effectiveArtist else title,
                            artist = effectiveArtist,
                            album = if (isAlbumKeyed) title else "",
                            source = source,
                        )
                        saving = false
                        result.fold(
                            onSuccess = { onDismiss() },
                            onFailure = { failure ->
                                error = context.getString(
                                    R.string.custom_artwork_save_failed,
                                    failure.message ?: context.getString(R.string.unknown_error),
                                )
                            },
                        )
                    }
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.cancel)) }
        },
    )
}

private val CustomArtworkKind.labelRes: Int
    get() = when (this) {
        CustomArtworkKind.SONG_CANVAS -> R.string.custom_artwork_song_canvas
        CustomArtworkKind.ALBUM_CANVAS -> R.string.custom_artwork_album_canvas
        CustomArtworkKind.ARTIST_SIGNATURE -> R.string.custom_artwork_artist_signature
        CustomArtworkKind.ALBUM_LOGO -> R.string.custom_artwork_album_logo
    }

private val CustomArtworkKind.subtitleRes: Int
    get() = when (this) {
        CustomArtworkKind.SONG_CANVAS -> R.string.custom_artwork_song_canvas_subtitle
        CustomArtworkKind.ALBUM_CANVAS -> R.string.custom_artwork_album_canvas_subtitle
        CustomArtworkKind.ARTIST_SIGNATURE -> R.string.custom_artwork_artist_signature_subtitle
        CustomArtworkKind.ALBUM_LOGO -> R.string.custom_artwork_album_logo_subtitle
    }

private val CustomArtworkKind.icon: ImageVector
    get() = when (this) {
        CustomArtworkKind.SONG_CANVAS -> SfIcons.Animation
        CustomArtworkKind.ALBUM_CANVAS -> SfIcons.Video
        CustomArtworkKind.ARTIST_SIGNATURE -> SfIcons.Draw
        CustomArtworkKind.ALBUM_LOGO -> SfIcons.Album
    }

private fun displayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
}.getOrNull()
