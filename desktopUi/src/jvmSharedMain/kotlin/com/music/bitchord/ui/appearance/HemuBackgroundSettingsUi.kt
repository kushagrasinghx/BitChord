package com.music.bitchord.ui.appearance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.graphics.decodeFileToImageBitmap
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

data class WallpaperPreset(val id: String, val name: String, val filename: String, val subtitle: String)

val PRESET_WALLPAPERS = listOf(
    WallpaperPreset("aurora", "Glass Aurora", "glass_aurora.jpg", "Cyan & Violet"),
    WallpaperPreset("sunset", "Liquid Sunset", "liquid_sunset.jpg", "Magenta & Glow"),
    WallpaperPreset("nebula", "Deep Nebula", "deep_nebula.jpg", "Cosmic Teal & Indigo"),
    WallpaperPreset("emerald", "Emerald Mist", "emerald_mist.jpg", "Forest Teal & Mint"),
)

/**
 * Settings UI panel for managing Custom Backgrounds across all screens.
 */
@Composable
fun HemuBackgroundSettingsPanel(
    onPickImage: (BackgroundScreen) -> Unit,
    onSelectPreset: (BackgroundScreen, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val configs by HemuBackgroundState.configs.collectAsState()
    var selectedScreen by remember { mutableStateOf(BackgroundScreen.GLOBAL) }
    var appliedNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(appliedNotice) {
        if (appliedNotice != null) {
            delay(3000)
            appliedNotice = null
        }
    }

    val activeConfig = HemuBackgroundState.getConfig(selectedScreen)
    val effective = HemuBackgroundState.resolve(selectedScreen)

    val hasSpecificConfig = configs.containsKey(selectedScreen)
    val hasValidImage = activeConfig.hasValidImage
    val isOverridden = selectedScreen != BackgroundScreen.GLOBAL && (hasValidImage || hasSpecificConfig)
    val isInherited = selectedScreen != BackgroundScreen.GLOBAL && !hasValidImage && effective?.isInherited == true

    val currentOpacity = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) activeConfig.opacity else (effective?.opacity ?: activeConfig.opacity)
    val currentDarkOverlay = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) activeConfig.darkOverlayAlpha else (effective?.darkOverlayAlpha ?: activeConfig.darkOverlayAlpha)
    val currentBlur = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) activeConfig.blurRadiusDp else (effective?.blurRadiusDp ?: activeConfig.blurRadiusDp)
    val currentFit = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) activeConfig.fitMode else (effective?.fitMode ?: activeConfig.fitMode)
    val currentAlignment = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) activeConfig.alignment else (effective?.alignment ?: activeConfig.alignment)

    val cardShape = RoundedCornerShape(20.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(Color(0x18FFFFFF))
            .border(
                0.5.dp,
                Brush.verticalGradient(
                    listOf(Color(0x38FFFFFF), Color(0x10FFFFFF)),
                ),
                cardShape,
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Section Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Custom Backgrounds & Wallpapers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = "Global Default cascades to all sections (Home, Library, Settings, Player). Tap any screen to override.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
            if (configs.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        HemuBackgroundState.resetAll()
                        appliedNotice = "Reset to default Hemu appearance"
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFFF8A80),
                    ),
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Reset All", fontSize = 11.sp)
                }
            }
        }

        // Target Screen Chips
        Column {
            Text(
                text = "TARGET SCREEN",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BackgroundScreen.entries.forEach { screen ->
                    val hasOverride = screen != BackgroundScreen.GLOBAL && configs[screen]?.hasValidImage == true
                    val isGlobalActive = screen == BackgroundScreen.GLOBAL && configs[screen]?.hasValidImage == true
                    val isSelected = selectedScreen == screen

                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedScreen = screen },
                        label = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(screen.label)
                                if (hasOverride || isGlobalActive) {
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(Color.Cyan),
                                    )
                                }
                            }
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                            selectedLabelColor = Color.White,
                            containerColor = Color.White.copy(alpha = 0.06f),
                            labelColor = Color.White.copy(alpha = 0.85f),
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = Color.White.copy(alpha = 0.15f),
                            selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                        ),
                    )
                }
            }
        }

        // Preset Wallpapers Row (Live Demo / One-Tap Selection)
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = Color(0xFF00E5FF),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "PRESET WALLPAPERS (ONE-TAP DEMO)",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF00E5FF),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PRESET_WALLPAPERS.forEach { preset ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White.copy(alpha = 0.08f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                        modifier = Modifier
                            .clickable {
                                onSelectPreset(selectedScreen, preset.filename)
                                appliedNotice = "Preset '${preset.name}' loaded for ${selectedScreen.label}!"
                            }
                            .padding(1.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            Text(
                                text = preset.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.65f),
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }
        }

        // Live Interactive Preview & Mockup Card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color.Black.copy(alpha = 0.40f),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "LIVE PREVIEW: ${selectedScreen.label}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = when {
                                hasValidImage && selectedScreen != BackgroundScreen.GLOBAL -> "Custom Screen Wallpaper"
                                isOverridden -> "Override active"
                                isInherited -> "Inherited from Global"
                                effective != null -> "Global Wallpaper"
                                else -> "Default Ambient Glass"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isOverridden || hasValidImage) Color(0xFF64B5F6) else Color.White.copy(alpha = 0.65f),
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onPickImage(selectedScreen) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (hasValidImage) "Change Image" else "Choose Image", fontSize = 12.sp)
                        }
                        if (isOverridden) {
                            OutlinedButton(
                                onClick = {
                                    HemuBackgroundState.resetScreen(selectedScreen)
                                    appliedNotice = "Restored inheritance from Global"
                                },
                            ) {
                                Text("Reset to Global", fontSize = 11.sp, color = Color.White)
                            }
                        }
                        if (hasValidImage || isOverridden) {
                            OutlinedButton(
                                onClick = {
                                    HemuBackgroundState.setScreenImage(selectedScreen, null)
                                    HemuBackgroundState.resetScreen(selectedScreen)
                                    appliedNotice = "Removed wallpaper for ${selectedScreen.label}"
                                },
                            ) {
                                Text("Remove", fontSize = 11.sp, color = Color(0xFFFF8A80))
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                HemuBackgroundState.resetAll()
                                appliedNotice = "All backgrounds reset to default ambient glass"
                            },
                        ) {
                            Text("Reset All", fontSize = 11.sp, color = Color.White.copy(alpha = 0.7f))
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // The Simulated Device Frame with Live Glassmorphism
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0A0C14))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (effective != null) {
                        val previewBitmap = remember(effective.imageFile.absolutePath, effective.imageFile.lastModified()) {
                            runCatching { decodeFileToImageBitmap(effective.imageFile) }.getOrNull()
                        }
                        if (previewBitmap != null) {
                            val contentScale = when (currentFit) {
                                BackgroundFitMode.COVER -> ContentScale.Crop
                                BackgroundFitMode.FIT -> ContentScale.Fit
                                BackgroundFitMode.FILL_BOUNDS -> ContentScale.FillBounds
                            }
                            val alignment = when (currentAlignment) {
                                BackgroundAlignment.CENTER -> Alignment.Center
                                BackgroundAlignment.TOP -> Alignment.TopCenter
                                BackgroundAlignment.BOTTOM -> Alignment.BottomCenter
                            }
                            Image(
                                bitmap = previewBitmap,
                                contentDescription = null,
                                contentScale = contentScale,
                                alignment = alignment,
                                alpha = currentOpacity,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(if (currentBlur > 0.5f) Modifier.blur(currentBlur.dp) else Modifier),
                            )
                            if (currentDarkOverlay > 0.01f) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = currentDarkOverlay)),
                                )
                            }
                        }
                    } else {
                        // Ambient fallback gradient
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(0xFF1E2846), Color(0xFF0A0C14)),
                                    ),
                                ),
                        )
                    }

                    // Simulated Glass App Surface over the Wallpaper
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        // Simulated Header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Hemu · ${selectedScreen.label}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }

                        // Simulated Glass Mini Player
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.16f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.30f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color.Cyan.copy(alpha = 0.4f)),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Now Playing on Glass",
                                    fontSize = 10.sp,
                                    color = Color.White,
                                )
                            }
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        // Adjustments: Sliders & Fitting (Active whenever an image is in effect)
        if (effective != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.04f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Opacity Slider
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Image Opacity", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        Text("${(currentOpacity * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
                    }
                    Slider(
                        value = currentOpacity,
                        onValueChange = { newVal ->
                            HemuBackgroundState.updateConfig(selectedScreen) { old ->
                                old.copy(
                                    opacity = newVal,
                                    darkOverlayAlpha = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.darkOverlayAlpha else (effective.darkOverlayAlpha),
                                    blurRadiusDp = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.blurRadiusDp else (effective.blurRadiusDp),
                                    fitMode = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.fitMode else (effective.fitMode),
                                    alignment = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.alignment else (effective.alignment),
                                )
                            }
                        },
                        valueRange = 0.1f..1.0f,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                // Dark Dimming Overlay Slider
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Dark Overlay Dimming", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        Text("${(currentDarkOverlay * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
                    }
                    Slider(
                        value = currentDarkOverlay,
                        onValueChange = { newVal ->
                            HemuBackgroundState.updateConfig(selectedScreen) { old ->
                                old.copy(
                                    darkOverlayAlpha = newVal,
                                    opacity = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.opacity else (effective.opacity),
                                    blurRadiusDp = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.blurRadiusDp else (effective.blurRadiusDp),
                                    fitMode = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.fitMode else (effective.fitMode),
                                    alignment = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.alignment else (effective.alignment),
                                )
                            }
                        },
                        valueRange = 0.0f..0.9f,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                // Background Blur Slider
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Background Blur", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        Text("${currentBlur.roundToInt()} dp", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
                    }
                    Slider(
                        value = currentBlur,
                        onValueChange = { newVal ->
                            HemuBackgroundState.updateConfig(selectedScreen) { old ->
                                old.copy(
                                    blurRadiusDp = newVal,
                                    opacity = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.opacity else (effective.opacity),
                                    darkOverlayAlpha = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.darkOverlayAlpha else (effective.darkOverlayAlpha),
                                    fitMode = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.fitMode else (effective.fitMode),
                                    alignment = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.alignment else (effective.alignment),
                                )
                            }
                        },
                        valueRange = 0f..30f,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }

                // Image Fitting Chips
                Column {
                    Text("IMAGE FITTING", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BackgroundFitMode.entries.forEach { fit ->
                            FilterChip(
                                selected = currentFit == fit,
                                onClick = {
                                    HemuBackgroundState.updateConfig(selectedScreen) { old ->
                                        old.copy(
                                            fitMode = fit,
                                            opacity = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.opacity else (effective.opacity),
                                            darkOverlayAlpha = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.darkOverlayAlpha else (effective.darkOverlayAlpha),
                                            blurRadiusDp = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.blurRadiusDp else (effective.blurRadiusDp),
                                            alignment = if (hasSpecificConfig || selectedScreen == BackgroundScreen.GLOBAL) old.alignment else (effective.alignment),
                                        )
                                    }
                                },
                                label = { Text(fit.label, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                    selectedLabelColor = Color.White,
                                ),
                            )
                        }
                    }
                }

                // Prominent Dual Action Buttons: Apply to All Sections OR Current Screen Only
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            HemuBackgroundState.applyScreenToAll(selectedScreen)
                            appliedNotice = "✓ Wallpaper applied to ALL SECTIONS (Home, Player, Library, Settings, etc.)!"
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00E5FF),
                            contentColor = Color.Black,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Apply Wallpaper to ALL Sections",
                            fontWeight = FontWeight.Black,
                            fontSize = 14.sp,
                        )
                    }

                    if (selectedScreen != BackgroundScreen.GLOBAL) {
                        OutlinedButton(
                            onClick = {
                                appliedNotice = "✓ Background saved for ${selectedScreen.label} only!"
                            },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = Color.White,
                            ),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(42.dp),
                        ) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Apply to ${selectedScreen.label} Only",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            }
        }

        // Applied Confirmation Banner
        AnimatedVisibility(visible = appliedNotice != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0x3300E5FF),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x6600E5FF)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.Cyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = appliedNotice ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                }
            }
        }
    }
}
