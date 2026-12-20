package com.music.wavr.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.music.wavr.desktop.storage.DesktopOs
import com.music.wavr.desktop.storage.DesktopPaths
import com.music.wavr.desktop.theme.WavrFonts
import com.music.wavr.desktop.theme.WavrThemeTokens
import com.music.wavr.desktop.update.DesktopUpdate
import com.music.wavr.desktop.update.UpdateState

/** One-line status for the Settings "Software update" row. */
fun updateStatusText(state: UpdateState, runningVersion: String): String = when (state) {
    UpdateState.Idle -> "Not checked yet · running v$runningVersion"
    UpdateState.Checking -> "Checking for updates…"
    is UpdateState.UpToDate -> "wavr is up to date (v$runningVersion)"
    is UpdateState.Available -> "Update available: v${state.update.version}"
    is UpdateState.Downloading -> {
        val total = state.totalBytes
        if (total > 0) {
            val pct = (state.receivedBytes * 100 / total).coerceIn(0, 100)
            "Downloading update… $pct%"
        } else {
            "Downloading update… ${state.receivedBytes / 1_048_576} MB"
        }
    }
    is UpdateState.Verifying -> "Verifying download (SHA-256)…"
    is UpdateState.ReadyToInstall -> "v${state.update.version} downloaded and verified"
    is UpdateState.Failed -> state.message
}

/**
 * The update prompt family (available / downloading / verifying / ready /
 * failed), styled as the same floating glass the bottom player bar uses:
 * theme glass fill + hairline rim, soft 24dp corners, SF type, champagne
 * accent on Obsidian, deep-gold accent on Bone. No stock dialog surfaces.
 */
@Composable
fun UpdateDialog(
    state: UpdateState,
    runningVersion: String,
    onDownload: (DesktopUpdate) -> Unit,
    onInstall: (UpdateState.ReadyToInstall) -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        is UpdateState.Available -> {
            val u = state.update
            GlassUpdateDialog(
                title = "Update available",
                onDismiss = onDismiss,
                primaryLabel = "Download & install",
                onPrimary = { onDownload(u) },
                secondaryLabel = "Later",
            ) {
                DialogBody(
                    buildString {
                        append("wavr Desktop v${u.version} is available (you have v$runningVersion).")
                        if (u.prerelease) append(" This is a pre-release build.")
                        append("\n\nDownload ${u.asset.name} and update in place? Your library and settings stay untouched.")
                    },
                )
            }
        }
        is UpdateState.Downloading -> {
            GlassUpdateDialog(
                title = "Downloading update",
                onDismiss = onDismiss,
                secondaryLabel = "Hide",
            ) {
                val total = state.totalBytes
                DialogBody(
                    if (total > 0) {
                        "${state.receivedBytes / 1_048_576} MB of ${total / 1_048_576} MB"
                    } else {
                        "${state.receivedBytes / 1_048_576} MB"
                    },
                )
                Spacer(Modifier.height(12.dp))
                val colors = WavrThemeTokens.colors
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { (state.receivedBytes.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        color = colors.accent,
                        trackColor = colors.pillBackground,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        color = colors.accent,
                        trackColor = colors.pillBackground,
                    )
                }
            }
        }
        is UpdateState.Verifying -> {
            GlassUpdateDialog(title = "Verifying download", onDismiss = onDismiss) {
                DialogBody("Checking the SHA-256 checksum against the release sidecar…")
            }
        }
        is UpdateState.ReadyToInstall -> {
            val installLabel: String
            val note: String
            when (DesktopPaths.os) {
                DesktopOs.WINDOWS -> {
                    installLabel = "Install now"
                    note = "The verified installer will open and wavr will close so it can update."
                }
                DesktopOs.MACOS -> {
                    installLabel = "Open installer"
                    note = "The DMG will open; drag wavr into Applications to finish updating. wavr will close."
                }
                DesktopOs.LINUX -> {
                    installLabel = "Open installer"
                    note = "The downloaded .deb opens in your system's software installer; wavr keeps running."
                }
            }
            GlassUpdateDialog(
                title = "Ready to install",
                onDismiss = onDismiss,
                primaryLabel = installLabel,
                onPrimary = { onInstall(state) },
                secondaryLabel = "Later",
            ) {
                DialogBody("v${state.update.version} downloaded and checksum-verified. $note")
            }
        }
        is UpdateState.Failed -> {
            GlassUpdateDialog(
                title = "Update failed",
                onDismiss = onDismiss,
                secondaryLabel = "Close",
            ) {
                DialogBody(state.message, isError = true)
            }
        }
        else -> Unit
    }
}

@Composable
private fun DialogBody(text: String, isError: Boolean = false) {
    val colors = WavrThemeTokens.colors
    Text(
        text = text,
        fontFamily = WavrFonts.sans,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = if (isError) colors.error else colors.textSecondary,
    )
}

@Composable
private fun GlassUpdateDialog(
    title: String,
    onDismiss: () -> Unit,
    primaryLabel: String? = null,
    onPrimary: () -> Unit = {},
    secondaryLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(24.dp)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 430.dp)
                .clip(shape)
                .background(colors.glassBackground)
                .border(0.5.dp, colors.glassBorder, shape)
                .padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            Text(
                text = title,
                fontFamily = WavrFonts.sans,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(12.dp))
            content()
            if (primaryLabel != null || secondaryLabel != null) {
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (secondaryLabel != null) {
                        Text(
                            text = secondaryLabel,
                            fontFamily = WavrFonts.sans,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.textSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                    if (primaryLabel != null) {
                        Text(
                            text = primaryLabel,
                            fontFamily = WavrFonts.sans,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent,
                            modifier = Modifier
                                .padding(start = 10.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.accentMuted)
                                .border(1.dp, colors.accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .clickable(onClick = onPrimary)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}
