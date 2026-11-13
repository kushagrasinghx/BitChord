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
    val changes by DesktopAudioDevices.changes.collectAsState()
    val devices = remember(changes) { DesktopAudioDevices.available() }

    val masterVol by DesktopSystemVolume.masterVolume.collectAsState()
    val isMasterMuted by DesktopSystemVolume.isMuted.collectAsState()

    LaunchedEffect(Unit) {
        DesktopSystemVolume.refresh()
    }

    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 520) {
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
                            "Media Output & System Volume",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            "Control Windows system audio and playback devices",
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

            // Section 2: Audio Output Devices
            Text(
                "Connected Output Devices",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.padding(start = 2.dp, top = 6.dp),
            )

            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Default System Route Card
                val isDefaultSelected = selectedPrimary.isNullOrEmpty() || selectedPrimary == DesktopAudioDevices.SYSTEM_DEFAULT
                DeviceOutputRow(
                    name = "Windows Default Audio Device",
                    subtitle = "System Output",
                    icon = Icons.Rounded.Computer,
                    isSelected = isDefaultSelected,
                    onClick = { DesktopAudioDevices.select(DesktopAudioDevices.SYSTEM_DEFAULT) },
                )

                // Available Physical Audio Devices
                for (device in devices) {
                    val isSelected = selectedPrimary == device.id
                    val icon = if (device.name.contains("Headphone", ignoreCase = true) || device.name.contains("Earphone", ignoreCase = true)) {
                        Icons.Rounded.Headphones
                    } else {
                        Icons.Rounded.Speaker
                    }
                    DeviceOutputRow(
                        name = device.name,
                        subtitle = "Playback Device",
                        icon = icon,
                        isSelected = isSelected,
                        onClick = { DesktopAudioDevices.select(device.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceOutputRow(
    name: String,
    subtitle: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isSelected) Color(0xFF00E5FF).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.05f))
            .border(
                0.5.dp,
                if (isSelected) Color(0xFF00E5FF).copy(alpha = 0.50f) else Color.White.copy(alpha = 0.10f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (isSelected) Color(0xFF00E5FF).copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (isSelected) Color(0xFF00E5FF) else DesktopSecondary,
                modifier = Modifier.size(18.dp),
            )
        }

        Column(Modifier.weight(1f)) {
            Text(
                name,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                color = if (isSelected) Color(0xFF00E5FF).copy(alpha = 0.8f) else DesktopSecondary,
                fontSize = 12.sp,
            )
        }

        if (isSelected) {
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF00E5FF)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = Color.Black,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
