package com.music.bitchord.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.icons.BitChordIcons
import kotlin.math.roundToInt

/**
 * Audio output routing dialog.
 * Supports primary output device selection and simultaneous multi-device output
 * (up to 3 simultaneous devices) with independent per-device volume and delay compensation.
 */
@Composable
internal fun DesktopAudioOutputDialog(onDismiss: () -> Unit) {
    val selectedPrimary by DesktopAudioDevices.selected.collectAsState()
    val secondarySelected by DesktopAudioDevices.secondarySelected.collectAsState()
    val deviceVolumes by DesktopAudioDevices.deviceVolumes.collectAsState()
    val deviceDelays by DesktopAudioDevices.deviceDelays.collectAsState()
    val deviceStatuses by DesktopAudioDevices.deviceStatuses.collectAsState()
    val changes by DesktopAudioDevices.changes.collectAsState()
    val devices = remember(changes) { DesktopAudioDevices.available() }

    val totalActive = 1 + secondarySelected.size
    val canAddMoreSecondary = secondarySelected.size < DesktopAudioDevices.MAX_SECONDARY_DEVICES

    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 520) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = panelInset(24.dp), vertical = 22.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        DesktopStrings["audio_output", "Audio output"],
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (totalActive > 1) {
                            "Multi-output active: $totalActive devices simultaneous playback"
                        } else {
                            "Select primary device or enable multi-output (up to 3 devices)"
                        },
                        color = DesktopSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(DesktopAccent.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        "$totalActive / ${DesktopAudioDevices.MAX_TOTAL_DEVICES} Active",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            // Primary Default Option
            val isDefaultPrimary = selectedPrimary == DesktopAudioDevices.SYSTEM_DEFAULT
            OutputPrimaryRow(
                name = DesktopStrings["d_system_default", "System default"],
                description = "Follows Windows active sound endpoint",
                isPrimary = isDefaultPrimary,
                onClick = { DesktopAudioDevices.select(DesktopAudioDevices.SYSTEM_DEFAULT) },
            )

            // Hardware Devices List
            devices.forEach { device ->
                val isPrimary = selectedPrimary == device.id
                val isSecondary = device.id in secondarySelected
                val status = deviceStatuses[device.id] ?: DeviceOutputStatus.DISCONNECTED

                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isPrimary || isSecondary) Color.White.copy(alpha = 0.04f) else Color.Transparent)
                        .padding(4.dp),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .desktopRowClickable(onClick = { DesktopAudioDevices.select(device.id) })
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    device.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (isPrimary || isSecondary) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                if (isPrimary) {
                                    Badge(text = "Primary", background = DesktopAccent.copy(alpha = 0.2f), textColor = Color.White)
                                } else if (isSecondary) {
                                    Badge(
                                        text = when (status) {
                                            DeviceOutputStatus.ACTIVE -> "Secondary · Active"
                                            DeviceOutputStatus.CONNECTING -> "Connecting..."
                                            DeviceOutputStatus.ERROR -> "Error"
                                            DeviceOutputStatus.DISCONNECTED -> "Secondary"
                                        },
                                        background = if (status == DeviceOutputStatus.ERROR) DesktopDestructive.copy(alpha = 0.2f) else DesktopAccent.copy(alpha = 0.15f),
                                        textColor = if (status == DeviceOutputStatus.ERROR) DesktopDestructive else Color.White,
                                    )
                                }
                            }
                            if (device.description.isNotBlank()) {
                                Text(
                                    device.description,
                                    color = DesktopSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (isPrimary) {
                            Icon(BitChordIcons.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        } else {
                            // Multi-output action chip
                            if (isSecondary) {
                                TextButton(
                                    onClick = { DesktopAudioDevices.removeSecondary(device.id) },
                                    colors = ButtonDefaults.textButtonColors(contentColor = DesktopDestructive),
                                    modifier = Modifier.height(32.dp),
                                ) {
                                    Icon(Icons.Rounded.Close, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Remove", fontSize = 12.sp)
                                }
                            } else if (canAddMoreSecondary) {
                                TextButton(
                                    onClick = { DesktopAudioDevices.toggleSecondary(device.id) },
                                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                                    modifier = Modifier.height(32.dp),
                                ) {
                                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("+ Output", fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    // Secondary controls: volume and delay compensation
                    if (isSecondary) {
                        val volume = deviceVolumes[device.id] ?: 1.0f
                        val delayMs = deviceDelays[device.id] ?: 0L

                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .desktopCardInset(RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Volume control
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = DesktopSecondary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Volume", style = MaterialTheme.typography.labelSmall, color = DesktopSecondary)
                                Spacer(Modifier.weight(1f))
                                Text("${(volume * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            }
                            Slider(
                                value = volume,
                                onValueChange = { DesktopAudioDevices.setDeviceVolume(device.id, it) },
                                valueRange = 0f..1f,
                                modifier = Modifier.height(24.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                ),
                            )

                            // Delay compensation control
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.GraphicEq, null, tint = DesktopSecondary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Delay compensation", style = MaterialTheme.typography.labelSmall, color = DesktopSecondary)
                                Spacer(Modifier.weight(1f))
                                Text("${delayMs} ms", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            }
                            Slider(
                                value = delayMs.toFloat(),
                                onValueChange = { DesktopAudioDevices.setDeviceDelay(device.id, it.toLong()) },
                                valueRange = 0f..500f,
                                steps = 49,
                                modifier = Modifier.height(24.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                ),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Synchronization & Architecture Note
            Box(
                Modifier
                    .fillMaxWidth()
                    .desktopCardInset(RoundedCornerShape(10.dp))
                    .padding(12.dp),
            ) {
                Text(
                    "Multi-output routes the same decoded audio stream across hardware endpoints. Independent crystal oscillators exhibit gradual clock drift; use delay compensation to balance Bluetooth or external DAC latency.",
                    color = DesktopSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
    }
}

@Composable
private fun OutputPrimaryRow(
    name: String,
    description: String,
    isPrimary: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .desktopRowClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Normal)
                if (isPrimary) {
                    Badge(text = "Primary", background = DesktopAccent.copy(alpha = 0.2f), textColor = Color.White)
                }
            }
            if (description.isNotBlank()) {
                Text(
                    description,
                    color = DesktopSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isPrimary) {
            Icon(BitChordIcons.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun Badge(text: String, background: Color, textColor: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text, color = textColor, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}
