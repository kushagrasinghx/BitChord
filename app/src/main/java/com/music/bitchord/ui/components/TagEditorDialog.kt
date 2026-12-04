package com.music.bitchord.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.local.AudioTags
import com.music.bitchord.data.local.LocalTagEditor
import java.io.File

@Composable
fun TagEditorDialog(
    filePath: String,
    onDismiss: () -> Unit,
    onSaved: (AudioTags) -> Unit = {},
) {
    val context = LocalContext.current
    val file = remember(filePath) { File(filePath) }
    val initial = remember(filePath) { LocalTagEditor.readTags(file) }
    var title by remember(filePath) { mutableStateOf(initial.title) }
    var artist by remember(filePath) { mutableStateOf(initial.artist) }
    var album by remember(filePath) { mutableStateOf(initial.album) }
    var year by remember(filePath) { mutableStateOf(initial.year) }
    var genre by remember(filePath) { mutableStateOf(initial.genre) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Local Tags") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true)
                OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Album") }, singleLine = true)
                OutlinedTextField(value = year, onValueChange = { year = it }, label = { Text("Year") }, singleLine = true)
                OutlinedTextField(value = genre, onValueChange = { genre = it }, label = { Text("Genre") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val tags = AudioTags(title.trim(), artist.trim(), album.trim(), year.trim(), genre.trim())
                    val ok = LocalTagEditor.writeTags(file, tags, context)
                    Toast.makeText(
                        context,
                        if (ok) "Tags saved" else "Unsupported format or read-only file",
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (ok) onSaved(tags)
                    onDismiss()
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
