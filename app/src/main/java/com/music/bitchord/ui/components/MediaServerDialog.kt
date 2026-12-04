package com.music.bitchord.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.sources.servers.JellyfinClient
import com.music.bitchord.data.sources.servers.MediaServerConfig
import com.music.bitchord.data.sources.servers.MediaServerRepository
import com.music.bitchord.data.sources.servers.MediaServerType
import com.music.bitchord.data.sources.servers.OpenSubsonicClient
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun MediaServerManagerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { MediaServerRepository(File(context.filesDir, "media_servers.json")) }
    var servers by remember { mutableStateOf(repo.loadServers()) }
    var adding by remember { mutableStateOf(false) }

    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(MediaServerType.NAVIDROME) }
    var baseUrl by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Navidrome & Jellyfin Servers") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (servers.isEmpty() && !adding) {
                    Text(
                        "No self-hosted music servers added yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                servers.forEach { srv ->
                    Surface(
                        tonalElevation = 2.dp,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(srv.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${srv.type.name} · ${srv.baseUrl}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    val next = servers.filterNot { it.id == srv.id }
                                    repo.saveServers(next)
                                    servers = next
                                },
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Remove server")
                            }
                        }
                    }
                }

                if (adding) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = type == MediaServerType.NAVIDROME,
                            onClick = { type = MediaServerType.NAVIDROME },
                            label = { Text("Navidrome") },
                        )
                        FilterChip(
                            selected = type == MediaServerType.JELLYFIN,
                            onClick = { type = MediaServerType.JELLYFIN },
                            label = { Text("Jellyfin") },
                        )
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Display Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Server URL (https://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = secret,
                        onValueChange = { secret = it },
                        label = { Text(if (type == MediaServerType.NAVIDROME) "Password" else "Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        enabled = !testing && name.isNotBlank() && baseUrl.startsWith("http") && username.isNotBlank(),
                        onClick = {
                            testing = true
                            scope.launch {
                                val draft = MediaServerConfig(
                                    name = name.trim(),
                                    type = type,
                                    baseUrl = baseUrl.trim().trimEnd('/'),
                                    username = username.trim(),
                                    secret = secret,
                                )
                                val savedCfg = runCatching {
                                    when (type) {
                                        MediaServerType.NAVIDROME -> {
                                            val ok = OpenSubsonicClient(draft).ping()
                                            if (!ok) error("Navidrome ping failed")
                                            draft
                                        }
                                        MediaServerType.JELLYFIN -> JellyfinClient(draft).authenticate(secret)
                                    }
                                }
                                testing = false
                                savedCfg.onSuccess { cfg ->
                                    val next = servers + cfg
                                    repo.saveServers(next)
                                    servers = next
                                    adding = false
                                    name = ""
                                    secret = ""
                                    Toast.makeText(context, "Connected to ${cfg.name}", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Connection failed", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (testing) "Connecting…" else "Test & Save Server")
                    }
                }
            }
        },
        confirmButton = {
            if (!adding) {
                TextButton(onClick = { adding = true }) { Text("Add Server") }
            } else {
                TextButton(onClick = { adding = false }) { Text("Cancel") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
