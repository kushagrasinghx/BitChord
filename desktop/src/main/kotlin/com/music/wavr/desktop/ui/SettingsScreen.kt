package com.music.wavr.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.wavr.desktop.player.MpvStatus
import com.music.wavr.desktop.storage.DesktopSettings
import com.music.wavr.desktop.storage.WavrThemeMode
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens

@Composable
fun SettingsScreen(
    settings: DesktopSettings,
    mpvStatus: MpvStatus,
    onSelectTheme: (WavrThemeMode) -> Unit,
    onSelectQuality: (Int) -> Unit,
    onMpvPathChange: (String) -> Unit,
    onRedetectMpv: () -> Unit,
    onToggleGapless: (Boolean) -> Unit,
    onToggleAutoplay: (Boolean) -> Unit,
    onToggleHideAiSongs: (Boolean) -> Unit,
) {
    val colors = WavrThemeTokens.colors

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 36.dp, end = 36.dp, top = 12.dp, bottom = 100.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Appearance: Obsidian vs Bone
        item {
            SettingsCard(title = "Appearance") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ThemePreviewCard(
                        name = "Obsidian",
                        subtitle = "Pure black · warm champagne",
                        bgColor = Color(0xFF09090B),
                        accentColor = Color(0xFFD8C3A5),
                        textColor = Color(0xFFF6F3EC),
                        selected = settings.theme == WavrThemeMode.OBSIDIAN,
                        onClick = { onSelectTheme(WavrThemeMode.OBSIDIAN) },
                        modifier = Modifier.weight(1f),
                    )
                    ThemePreviewCard(
                        name = "Bone",
                        subtitle = "Warm cream · charcoal ink",
                        bgColor = Color(0xFFF6F3EC),
                        accentColor = Color(0xFF9B7E52),
                        textColor = Color(0xFF141413),
                        selected = settings.theme == WavrThemeMode.BONE,
                        onClick = { onSelectTheme(WavrThemeMode.BONE) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Audio Engine (mpv) & Quality
        item {
            SettingsCard(title = "Playback & mpv Engine") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.backgroundElevated)
                        .border(1.dp, colors.divider, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (mpvStatus.available) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = if (mpvStatus.available) colors.success else colors.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (mpvStatus.available) "mpv ready" else "mpv not detected",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = mpvStatus.versionLine ?: mpvStatus.installHint,
                            fontSize = 11.sp,
                            color = colors.textSecondary,
                        )
                    }
                    Text(
                        text = "Re-check",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentMuted)
                            .clickable(onClick = onRedetectMpv)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text("Custom mpv executable path (optional)", fontSize = 12.sp, color = colors.textSecondary)
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceElevated)
                        .border(1.dp, colors.divider, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (settings.mpvCustomPath.isEmpty()) {
                        Text("Auto-detected from app bundle or PATH", fontSize = 12.sp, color = colors.textTertiary)
                    }
                    BasicTextField(
                        value = settings.mpvCustomPath,
                        onValueChange = onMpvPathChange,
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = WavrFonts.sans, fontSize = 12.sp, color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(16.dp))

                Text("Audio Quality", fontSize = 12.sp, color = colors.textSecondary)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        128 to "128 kbps",
                        256 to "256 kbps",
                        Int.MAX_VALUE to "Best Available",
                    ).forEach { (kbps, label) ->
                        val active = settings.audioQualityKbps == kbps
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) colors.accent else colors.pillBackground)
                                .border(1.dp, if (active) colors.accent else colors.divider, CircleShape)
                                .clickable { onSelectQuality(kbps) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) colors.onAccent else colors.textSecondary,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                SettingsSwitchRow(
                    title = "Gapless playback",
                    subtitle = "Seamless track transitions inside mpv",
                    checked = settings.gaplessEnabled,
                    onCheckedChange = onToggleGapless,
                )
                SettingsSwitchRow(
                    title = "Autoplay radio",
                    subtitle = "Extend queue with related YouTube Music tracks via QueueBuilder",
                    checked = settings.autoplayEnabled,
                    onCheckedChange = onToggleAutoplay,
                )
                SettingsSwitchRow(
                    title = "Hide AI songs",
                    subtitle = "Keeps songs from AI channels (AiSList) out of search, quick picks and radio, and marks the rest with an AI badge. Topic channels cannot be caught",
                    checked = settings.hideAiSongs,
                    onCheckedChange = onToggleHideAiSongs,
                )
            }
        }

        // Keyboard shortcuts
        item {
            SettingsCard(title = "Keyboard Shortcuts") {
                val shortcuts = listOf(
                    "Space" to "Play / Pause",
                    "←  /  →" to "Seek backward / forward 5 seconds",
                    "↑  /  ↓" to "Volume up / down",
                    "Ctrl / ⌘ + F" to "Jump to Search",
                    "L" to "Toggle Now Playing & Word-Synced Lyrics",
                    "Q" to "Toggle Queue drawer",
                    "M" to "Mute / Unmute",
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    shortcuts.forEach { (key, desc) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(desc, fontSize = 13.sp, color = colors.textSecondary)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.pillBackground)
                                    .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(key, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                            }
                        }
                    }
                }
            }
        }

        // About, GPL-3.0 & BitChord Credit
        item {
            SettingsCard(title = "About & License") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WavrWordmark(fontSize = 26.sp)
                    Text("Desktop v1.10.1", fontSize = 13.sp, color = colors.textSecondary)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "wavr is a free, open-source music player released under the GNU General Public License v3.0 (GPL-3.0). It is a fork of BitChord by kushagrasinghx — all upstream credit for the YouTube Music client, 27-provider synced lyrics engine, Spotify playlist matcher, and playback architecture belongs to BitChord and its contributors.",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Repo: github.com/flamex111/wavr  ·  Upstream: github.com/kushagrasinghx/BitChord  ·  Discord: discord.gg/s6CJGHwfEP",
                    fontSize = 11.sp,
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Column(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(colors.surface)
            .border(1.dp, colors.divider, RoundedCornerShape(22.dp))
            .padding(22.dp),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun ThemePreviewCard(
    name: String,
    subtitle: String,
    bgColor: Color,
    accentColor: Color,
    textColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(bgColor)
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.accent else colors.divider, shape)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = textColor)
            Text(subtitle, fontSize = 11.sp, color = textColor.copy(alpha = 0.68f))
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(accentColor),
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = WavrThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Text(subtitle, fontSize = 11.sp, color = colors.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.textSecondary,
                uncheckedTrackColor = colors.pillBackground,
            ),
        )
    }
}
