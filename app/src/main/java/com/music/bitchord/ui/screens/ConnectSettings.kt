package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.content.Intent
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.connect.LanConnect
import com.music.bitchord.connect.PairedDevice
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.components.PillTextField
import com.music.bitchord.ui.icons.SfIcons

/**
 * Settings' way in to BitChord Connect, under Listen Together: the PCs this
 * phone plays with, and how many of them are here right now.
 */
@Composable
internal fun ConnectSettingsRow(onClick: () -> Unit) {
    val enabled by LanConnect.enabled.collectAsStateWithLifecycle()
    val peers by LanConnect.peers.collectAsStateWithLifecycle()
    val paired by LanConnect.paired.collectAsStateWithLifecycle()
    SettingsRow(
        icon = Icons.Rounded.Laptop,
        title = stringResource(R.string.connect_to_pc),
        subtitle = when {
            !enabled -> stringResource(R.string.connect_off)
            peers.isNotEmpty() -> stringResource(R.string.connect_connected_to, peers.joinToString { it.name })
            paired.isNotEmpty() -> stringResource(R.string.connect_paired_count, paired.size)
            else -> stringResource(R.string.connect_subtitle)
        },
        onClick = onClick,
    )
}

/**
 * Settings → Connect to PC: whether the BitChord desktop app on this network
 * can find this phone, what it calls the phone, and the PCs paired with it.
 *
 * Pairing starts on the PC (Devices → Pair a phone): the phone is the one that
 * listens, so it is the PC that knows where to knock. The code it shows comes
 * up here as an alert, from anywhere in the app.
 */
@Composable
fun ConnectScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val enabled by LanConnect.enabled.collectAsStateWithLifecycle()
    val name by LanConnect.name.collectAsStateWithLifecycle()
    val peers by LanConnect.peers.collectAsStateWithLifecycle()
    val paired by LanConnect.paired.collectAsStateWithLifecycle()
    val speakerPeer by LanConnect.speakerPeer.collectAsStateWithLifecycle()
    // Read so an addon added from a PC's list shows as Added straight away.
    @Suppress("UNUSED_VARIABLE")
    val sources by com.music.bitchord.data.sources.SourceRegistry.configs.collectAsStateWithLifecycle()
    var editingName by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.connect_to_pc))

        SettingsGroup {
            SettingsRow(
                icon = SfIcons.Wifi,
                title = stringResource(R.string.connect_visible),
                subtitle = stringResource(R.string.connect_visible_subtitle),
                trailing = { IosSwitch(checked = enabled, onCheckedChange = LanConnect::setEnabled) },
                onClick = { LanConnect.setEnabled(!enabled) },
            )
            RowDivider()
            val editing = editingName
            if (editing == null) {
                SettingsRow(
                    icon = SfIcons.Phone,
                    title = stringResource(R.string.connect_this_phone),
                    value = name,
                    onClick = { editingName = name },
                )
            } else {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    PillTextField(
                        value = editing,
                        onValueChange = { editingName = it.take(60) },
                        placeholder = stringResource(R.string.connect_this_phone),
                    )
                    TextButton(onClick = {
                        LanConnect.rename(editing.takeIf { it.isNotBlank() })
                        editingName = null
                    }) { Text(stringResource(R.string.save)) }
                }
            }
        }

        SettingsGroup(header = stringResource(R.string.connect_your_pcs)) {
            if (paired.isEmpty()) {
                SettingsRow(
                    icon = Icons.Rounded.Computer,
                    title = stringResource(R.string.connect_no_pcs),
                    subtitle = stringResource(R.string.connect_how_to_pair),
                )
            } else {
                paired.forEachIndexed { index, device ->
                    if (index > 0) RowDivider()
                    val peer = peers.firstOrNull { it.id == device.id }
                    PairedRow(
                        device = device,
                        addons = peer?.addons.orEmpty(),
                        subtitle = when {
                            speakerPeer == device.id -> stringResource(R.string.connect_playing_on, peer?.name ?: device.name)
                            peer != null -> peer.state?.track?.takeIf { peer.state?.active == true }
                                ?.let { stringResource(R.string.connect_peer_playing, it.title) }
                                ?: stringResource(R.string.connect_peer_connected)
                            else -> stringResource(R.string.connect_peer_away)
                        },
                    )
                }
            }
        }

        // No PC app yet: where to get it.
        val context = LocalContext.current
        SettingsGroup {
            SettingsRow(
                icon = SfIcons.Download,
                title = stringResource(R.string.connect_download_pc),
                subtitle = stringResource(R.string.connect_download_pc_subtitle),
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, PC_APP_URL.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }

        Text(
            text = stringResource(R.string.connect_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
        )
    }
}

/** The BitChord desktop app: its releases are on this page. */
private const val PC_APP_URL = "https://github.com/TeamBitChord/BitChord-PC"

@Composable
private fun PairedRow(device: PairedDevice, addons: List<com.music.bitchord.connect.ConnectAddon>, subtitle: String) {
    Column {
    SettingsRow(
        icon = if (device.form == "desktop") Icons.Rounded.Computer else Icons.Rounded.Laptop,
        title = device.name,
        subtitle = subtitle,
        trailing = {
            TextButton(onClick = { LanConnect.forget(device.id) }) {
                Text(stringResource(R.string.connect_forget))
            }
        },
    )
    // The PC's addons, to add here: the same URLs work on both, and each
    // device gets its own token from the addon auth service.
    if (addons.isNotEmpty()) {
        Text(
            text = stringResource(R.string.connect_addons_on, device.name),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 56.dp, top = 2.dp),
        )
        addons.forEach { addon ->
            androidx.compose.foundation.layout.Row(
                modifier = Modifier.fillMaxWidth().padding(start = 56.dp, end = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    text = addon.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                if (LanConnect.hasAddon(addon.url)) {
                    Text(
                        stringResource(R.string.connect_addon_added_short),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                } else {
                    TextButton(onClick = { LanConnect.installAddon(addon) }) {
                        Text(stringResource(R.string.connect_addon_add))
                    }
                }
            }
        }
    }
    }
}
