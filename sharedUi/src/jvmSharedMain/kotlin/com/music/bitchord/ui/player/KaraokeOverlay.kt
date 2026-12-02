package com.music.bitchord.ui.player

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

@Composable
internal fun KaraokeOverlay(
    hazeState: HazeState,
    isVisible: Boolean,
    currentPercentage: Float,
    separationProgress: Float?,
    separationMessage: String?,
    onVocalRemovalChanged: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!isVisible) return
    PlayerBackHandler(enabled = true, onBack = onDismiss)
    PlayerDrawer(hazeState = hazeState, title = "Sing", onDismiss = onDismiss) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Vocal removal", color = Color.White, style = MaterialTheme.typography.bodyLarge)
            Text("${(currentPercentage * 100).roundToInt()}%", color = Color.White)
        }
        Slider(value = currentPercentage, onValueChange = onVocalRemovalChanged)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, level) in listOf("Off" to 0f, "Half" to 0.5f, "Full" to 1f)) {
                FilterChip(selected = currentPercentage == level,
                    onClick = { onVocalRemovalChanged(level) }, label = { Text(label) })
            }
        }
        if (separationMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(separationMessage, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
        if (separationProgress != null && separationProgress < 1f) {
            LinearProgressIndicator(progress = { separationProgress }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun KaraokeToggleButton(isActive: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(Icons.Rounded.Mic, contentDescription = "Sing controls",
            tint = if (isActive) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.72f))
    }
}
