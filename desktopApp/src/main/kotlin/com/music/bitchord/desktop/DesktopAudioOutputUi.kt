package com.music.bitchord.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Clean Windows Media Output Dialog featuring native Master System Volume Control,
 * App Volume Control, and clean single-device playback routing.
 */
@Composable
internal fun DesktopAudioOutputDialog(onDismiss: () -> Unit) {
    val selectedPrimary by DesktopAudioDevices.selected.collectAsState()
    val secondarySelected by DesktopAudioDevices.secondarySelected.collectAsState()
    val deviceVolumes by DesktopAudioDevices.deviceVolumes.collectAsState()
    val deviceStatuses by DesktopAudioDevices.deviceStatuses.collectAsState()
    val changes by DesktopAudioDevices.changes.collectAsState()
    val devices = remember(changes) { DesktopAudioDevices.available() }

    val masterVol by DesktopSystemVolume.masterVolume.collectAsState()
    val isMasterMuted by DesktopSystemVolume.isMuted.collectAsState()

    LaunchedEffect(Unit) {
        DesktopSystemVolume.refresh()
    }

    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 540) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = panelInset(24.dp), vertical = 22.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(DesktopAccent.copy(alpha = 0.20f))
                            .border(1.dp, DesktopAccent.copy(alpha = 0.40f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Headphones,
                            contentDescription = null,
                            tint = Color(0xFF00E5FF),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column {
                        Text(
                            "Media Output & Dual Audio",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            "Control master system volume and multi-device playback",
                            style = MaterialTheme.typography.bodySmall,
                            color = DesktopSecondary,
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = DesktopSecondary)
                }
            }

            Spacer(Modifier.height(4.dp))

            // Section 1: Windows Master System Volume
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(
                        0.5.dp,
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.08f)),
                        ),
                        RoundedCornerShape(16.dp),
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Rounded.Speaker,
                            contentDescription = null,
                            tint = Color(0xFF00E5FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            "Windows Master Volume",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = Color.White,
                        )
                    }
                    Text(
                        if (isMasterMuted) "Muted" else "${(masterVol * 100).roundToInt()}%",
                        color = if (isMasterMuted) DesktopAccent else Color(0xFF00E5FF),
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconButton(
                        onClick = { DesktopSystemVolume.toggleMute() },
                        modifier = Modifier.size(36.dp),
                    ) {
                        val icon = when {
                            isMasterMuted || masterVol <= 0.01f -> Icons.AutoMirrored.Rounded.VolumeOff
                            masterVol < 0.5f -> Icons.AutoMirrored.Rounded.VolumeDown
                            else -> Icons.AutoMirrored.Rounded.VolumeUp
                        }
                        Icon(
                            icon,
                            contentDescription = "Mute Toggle",
                            tint = if (isMasterMuted) DesktopAccent else Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Slider(
                        value = if (isMasterMuted) 0f else masterVol,
                        onValueChange = {
                            if (isMasterMuted) DesktopSystemVolume.setMute(false)
                            DesktopSystemVolume.setVolume(it)
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF00E5FF),
                            activeTrackColor = Color(0xFF00E5FF),
                            inactiveTrackColor = Color.White.copy(alpha = 0.20f),
                        ),
                    )
                }
            }

            // Section 2: Audio Output Devices & Multi-Device Dual Audio
            Row(
                Modifier.fillMaxWidth().padding(start = 2.dp, top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Connected Output Devices",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                if (devices.size > 1) {
                    Text(
                        "Dual audio ready",
                        color = Color(0xFFFF4081),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Default System Route Card
                val isDefaultSelected = selectedPrimary.isNullOrEmpty() || selectedPrimary == DesktopAudioDevices.SYSTEM_DEFAULT
                DeviceOutputCard(
                    device = null,
                    isPrimary = isDefaultSelected,
                    isSecondary = false,
                    secondaryVolume = 1.0f,
                    status = null,
                    onSelectPrimary = { DesktopAudioDevices.select(DesktopAudioDevices.SYSTEM_DEFAULT) },
                    onToggleSecondary = {},
                    onVolumeChange = {},
                )

                // Available Physical Audio Devices
                for (device in devices) {
                    val isSelectedPrimary = selectedPrimary == device.id
                    val isSecondary = device.id in secondarySelected
                    val volume = deviceVolumes[device.id] ?: 1.0f
                    val status = deviceStatuses[device.id]

                    DeviceOutputCard(
                        device = device,
                        isPrimary = isSelectedPrimary,
                        isSecondary = isSecondary,
                        secondaryVolume = volume,
                        status = status,
                        onSelectPrimary = { DesktopAudioDevices.select(device.id) },
                        onToggleSecondary = { DesktopAudioDevices.toggleSecondary(device.id) },
                        onVolumeChange = { DesktopAudioDevices.setDeviceVolume(device.id, it) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceOutputCard(
    device: DesktopAudioDevice?,
    isPrimary: Boolean,
    isSecondary: Boolean,
    secondaryVolume: Float,
    status: DeviceOutputStatus?,
    onSelectPrimary: () -> Unit,
    onToggleSecondary: () -> Unit,
    onVolumeChange: (Float) -> Unit,
) {
    val name = device?.name ?: "Windows Default Audio Device"
    val subtitle = when {
        isPrimary -> "Primary Output"
        isSecondary -> "Dual Audio (${status ?: DeviceOutputStatus.ACTIVE})"
        else -> "Playback Device"
    }
    val icon = when {
        device == null -> Icons.Rounded.Computer
        name.contains("Headphone", ignoreCase = true) || name.contains("Earphone", ignoreCase = true) -> Icons.Rounded.Headphones
        else -> Icons.Rounded.Speaker
    }

    val shape = RoundedCornerShape(14.dp)
    val cardBackground = when {
        isPrimary -> Color(0xFF00E5FF).copy(alpha = 0.12f)
        isSecondary -> Color(0xFFFF4081).copy(alpha = 0.12f)
        else -> Color.White.copy(alpha = 0.05f)
    }
    val cardBorder = when {
        isPrimary -> Color(0xFF00E5FF).copy(alpha = 0.50f)
        isSecondary -> Color(0xFFFF4081).copy(alpha = 0.50f)
        else -> Color.White.copy(alpha = 0.10f)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBackground)
            .border(0.5.dp, cardBorder, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isPrimary -> Color(0xFF00E5FF).copy(alpha = 0.25f)
                            isSecondary -> Color(0xFFFF4081).copy(alpha = 0.25f)
                            else -> Color.White.copy(alpha = 0.08f)
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = when {
                        isPrimary -> Color(0xFF00E5FF)
                        isSecondary -> Color(0xFFFF4081)
                        else -> DesktopSecondary
                    },
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(
                Modifier
                    .weight(1f)
                    .clickable(onClick = onSelectPrimary),
            ) {
                Text(
                    name,
                    fontWeight = if (isPrimary || isSecondary) FontWeight.SemiBold else FontWeight.Normal,
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    color = when {
                        isPrimary -> Color(0xFF00E5FF)
                        isSecondary -> Color(0xFFFF4081)
                        else -> DesktopSecondary
                    },
                    fontSize = 12.sp,
                )
            }

            if (isPrimary) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF00E5FF)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = "Primary",
                        tint = Color.Black,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else if (device != null) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSecondary) Color(0xFFFF4081).copy(alpha = 0.20f)
                            else Color.White.copy(alpha = 0.08f)
                        )
                        .border(
                            1.dp,
                            if (isSecondary) Color(0xFFFF4081) else Color.White.copy(alpha = 0.20f),
                            RoundedCornerShape(8.dp),
                        )
                        .clickable(onClick = onToggleSecondary)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (isSecondary) "Dual Audio ON" else "+ Dual Audio",
                        color = if (isSecondary) Color(0xFFFF4081) else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Secondary volume slider if actively routed as dual output
        if (isSecondary && device != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 48.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Vol: ${(secondaryVolume * 100).roundToInt()}%",
                    color = Color(0xFFFF4081),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Slider(
                    value = secondaryVolume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFFFF4081),
                        activeTrackColor = Color(0xFFFF4081),
                        inactiveTrackColor = Color.White.copy(alpha = 0.20f),
                    ),
                )
            }
        }
    }
}
