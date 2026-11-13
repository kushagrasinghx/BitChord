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
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Speaker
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.icons.BitChordIcons
import kotlin.math.roundToInt

/**
 * Samsung Media Output-style audio routing dialog.
 * Supports multi-device simultaneous playback with independent per-device volume controls
 * and audio synchronization / delay compensation.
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

    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 540) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = panelInset(24.dp), vertical = 22.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header: Samsung Media Output Style
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(DesktopAccent.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Headphones,
                            contentDescription = null,
                            tint = Color(0xFF00E5FF),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column {
                        Text(
                            "Media Output",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (totalActive > 1) {
                                "Playing simultaneously on $totalActive devices"
                            } else {
                                "Select output devices for simultaneous playback"
                            },
                            color = DesktopSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (totalActive > 1) Color(0xFF00E5FF).copy(alpha = 0.2f) else DesktopAccent.copy(alpha = 0.12f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        "$totalActive / ${DesktopAudioDevices.MAX_TOTAL_DEVICES} Active",
                        color = if (totalActive > 1) Color(0xFF00E5FF) else Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            // Primary System Default Option
            val isDefaultPrimary = selectedPrimary == DesktopAudioDevices.SYSTEM_DEFAULT
            SamsungDeviceRow(
                name = DesktopStrings["d_system_default", "Windows Default Output"],
                description = "Follows active system audio endpoint",
                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                isActive = isDefaultPrimary,
                isPrimary = isDefaultPrimary,
                badgeText = if (isDefaultPrimary) "Primary" else null,
                onSelectPrimary = { DesktopAudioDevices.select(DesktopAudioDevices.SYSTEM_DEFAULT) },
                onToggleSecondary = null,
                volume = 1.0f,
                onVolumeChange = null,
                delayMs = 0L,
                onDelayChange = null,
            )

            // Detected Hardware Devices List
            devices.forEach { device ->
                val isPrimary = selectedPrimary == device.id
                val isSecondary = device.id in secondarySelected
                val isActive = isPrimary || isSecondary
                val status = deviceStatuses[device.id] ?: DeviceOutputStatus.DISCONNECTED
                val volume = deviceVolumes[device.id] ?: 1.0f
                val delayMs = deviceDelays[device.id] ?: 0L

                val devIcon = resolveDeviceIcon(device.name)

                SamsungDeviceRow(
                    name = device.name,
                    description = device.description.ifBlank { "Hardware audio device" },
                    icon = devIcon,
                    isActive = isActive,
                    isPrimary = isPrimary,
                    badgeText = when {
                        isPrimary -> "Primary"
                        isSecondary && status == DeviceOutputStatus.ACTIVE -> "Active Multi-Out"
                        isSecondary && status == DeviceOutputStatus.CONNECTING -> "Connecting…"
                        isSecondary && status == DeviceOutputStatus.ERROR -> "Error"
                        isSecondary -> "Multi-Out"
                        else -> null
                    },
                    onSelectPrimary = { DesktopAudioDevices.select(device.id) },
                    onToggleSecondary = {
                        if (isSecondary) {
                            DesktopAudioDevices.removeSecondary(device.id)
                        } else if (!isPrimary && canAddMoreSecondary) {
                            DesktopAudioDevices.toggleSecondary(device.id)
                        }
                    },
                    volume = volume,
                    onVolumeChange = if (isSecondary) {
                        { DesktopAudioDevices.setDeviceVolume(device.id, it) }
                    } else null,
                    delayMs = delayMs,
                    onDelayChange = if (isSecondary) {
                        { DesktopAudioDevices.setDeviceDelay(device.id, it) }
                    } else null,
                )
            }

            Spacer(Modifier.height(6.dp))

            // Informational tip box
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.04f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(16.dp).padding(top = 2.dp),
                    )
                    Text(
                        "Multi-device simultaneous playback sends synchronised PCM streams to each chosen device. Adjust individual volume sliders for perfect balance across headphones, speakers, and external DACs.",
                        color = DesktopSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun SamsungDeviceRow(
    name: String,
    description: String,
    icon: ImageVector,
    isActive: Boolean,
    isPrimary: Boolean,
    badgeText: String?,
    onSelectPrimary: () -> Unit,
    onToggleSecondary: (() -> Unit)?,
    volume: Float,
    onVolumeChange: ((Float) -> Unit)?,
    delayMs: Long,
    onDelayChange: ((Long) -> Unit)?,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isActive) Color(0xFF1E2436).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.04f))
            .border(
                1.dp,
                if (isActive) Color(0xFF00E5FF).copy(alpha = 0.45f) else Color.White.copy(alpha = 0.09f),
                RoundedCornerShape(14.dp),
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Device Type Icon
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (isActive) Color(0xFF00E5FF).copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (isActive) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(Modifier.width(12.dp))

            // Name & Description
            Column(
                Modifier
                    .weight(1f)
                    .clickable(onClick = onSelectPrimary),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = Color.White,
                    )
                    if (badgeText != null) {
                        Badge(
                            text = badgeText,
                            background = if (isPrimary) DesktopAccent.copy(alpha = 0.25f) else Color(0xFF00E5FF).copy(alpha = 0.20f),
                            textColor = if (isPrimary) Color.White else Color(0xFF80D8FF),
                        )
                    }
                }
                Text(
                    description,
                    color = DesktopSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 11.sp,
                )
            }

            // Samsung-style checkbox / multi-device toggle
            if (onToggleSecondary != null) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (isActive) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.10f))
                        .clickable(onClick = onToggleSecondary),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isActive) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "Active",
                            tint = Color.Black,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else if (isPrimary) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(DesktopAccent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = "Primary",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Per-device individual volume slider (Samsung Style)
        if (onVolumeChange != null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.AutoMirrored.Rounded.VolumeUp,
                        null,
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Device Volume", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${(volume * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF00E5FF),
                    )
                }
                Slider(
                    value = volume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f,
                    modifier = Modifier.height(22.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF00E5FF),
                        activeTrackColor = Color(0xFF00E5FF),
                        inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                    ),
                )

                if (onDelayChange != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.GraphicEq,
                            null,
                            tint = DesktopSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Sync Delay", style = MaterialTheme.typography.labelSmall, color = DesktopSecondary, fontSize = 10.sp)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "${delayMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 10.sp,
                        )
                    }
                    Slider(
                        value = delayMs.toFloat(),
                        onValueChange = { onDelayChange(it.toLong()) },
                        valueRange = 0f..500f,
                        steps = 49,
                        modifier = Modifier.height(20.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White.copy(alpha = 0.7f),
                            inactiveTrackColor = Color.White.copy(alpha = 0.15f),
                        ),
                    )
                }
            }
        }
    }
}

private fun resolveDeviceIcon(name: String): ImageVector {
    val lower = name.lowercase()
    return when {
        lower.contains("headphone") || lower.contains("headset") || lower.contains("earphone") || lower.contains("buds") || lower.contains("airpod") -> Icons.Rounded.Headphones
        lower.contains("speaker") || lower.contains("realtek") || lower.contains("audio") || lower.contains("sound") -> Icons.Rounded.Speaker
        else -> Icons.Rounded.GraphicEq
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
        Text(text, color = textColor, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}
