package com.music.bitchord.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.playback.split.EarSide
import com.music.bitchord.playback.split.SplitEarbudRelay
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

private val ACCENT_RED = Color(0xFFFA2D48)

/**
 * Frosted popup card for configuring **Split Earbud Mode** and sharing the
 * local Wi-Fi / Hotspot QR code with a friend's browser.
 */
@Composable
fun SplitEarbudDialog(
    hazeState: HazeState,
    onEnsureService: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by SplitEarbudRelay.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = rememberHaptics()

    LaunchedEffect(state.enabled) {
        if (state.enabled) {
            onEnsureService()
            SplitEarbudRelay.refreshAddresses()
        }
    }

    AudioPopupCard(
        hazeState = hazeState,
        title = stringResource(R.string.split_dialog_title),
        subtitle = stringResource(R.string.split_dialog_subtitle),
        doneLabel = stringResource(R.string.done),
        onDismiss = onDismiss,
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth()) {
            PipelineRule(Modifier)

            // Master enable toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        haptics.play(Haptic.Select)
                        val next = !state.enabled
                        if (next) onEnsureService()
                        SplitEarbudRelay.setEnabled(next, context)
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.split_enable_title),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.W600,
                        ),
                        color = Color.White,
                    )
                    Text(
                        text = stringResource(R.string.split_enable_subtitle),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = Color.White.copy(alpha = 0.6f),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = state.enabled,
                    onCheckedChange = { checked ->
                        haptics.play(Haptic.Select)
                        if (checked) onEnsureService()
                        SplitEarbudRelay.setEnabled(checked, context)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = ACCENT_RED,
                        uncheckedThumbColor = Color.White.copy(alpha = 0.8f),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
                    ),
                )
            }

            if (state.enabled) {
                PipelineRule(Modifier)

                val leftOwner = if (state.hostSide == EarSide.LEFT) {
                    stringResource(R.string.split_ear_you)
                } else {
                    stringResource(R.string.split_ear_friend)
                }
                val rightOwner = if (state.hostSide == EarSide.LEFT) {
                    stringResource(R.string.split_ear_friend)
                } else {
                    stringResource(R.string.split_ear_you)
                }

                // Ear assignment + Swap L <-> R
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EarBadge(
                        side = stringResource(R.string.split_ear_left),
                        owner = leftOwner,
                        isHost = state.hostSide == EarSide.LEFT,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable {
                                haptics.play(Haptic.Select)
                                SplitEarbudRelay.swapSides()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = stringResource(R.string.split_swap_ears),
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    EarBadge(
                        side = stringResource(R.string.split_ear_right),
                        owner = rightOwner,
                        isHost = state.hostSide == EarSide.RIGHT,
                        modifier = Modifier.weight(1f),
                    )
                }

                PipelineRule(Modifier)

                // Independent software gains
                val hostSideLabel = stringResource(
                    if (state.hostSide == EarSide.LEFT) R.string.split_ear_left else R.string.split_ear_right,
                )
                val friendSideLabel = stringResource(
                    if (state.friendSide == EarSide.LEFT) R.string.split_ear_left else R.string.split_ear_right,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    ChannelVolumeRow(
                        label = stringResource(R.string.split_your_volume, hostSideLabel),
                        value = state.hostVolume,
                        onChange = { SplitEarbudRelay.setHostVolume(it) },
                    )
                    Spacer(Modifier.height(4.dp))
                    ChannelVolumeRow(
                        label = stringResource(R.string.split_friend_volume, friendSideLabel),
                        value = state.friendVolume,
                        onChange = { SplitEarbudRelay.setFriendVolume(it) },
                    )
                }

                PipelineRule(Modifier)

                // Friend playback status & quick controls
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.split_friend_header),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.weight(1f),
                        )
                        if (state.friendConnectedCount > 0) {
                            Text(
                                text = stringResource(R.string.split_friend_connected_count, state.friendConnectedCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF4ADE80),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    val track = state.friendTrack
                    if (track != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (track.artist.isNotBlank()) {
                                    Text(
                                        text = track.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.6f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TransportMiniIcon(Icons.Rounded.SkipPrevious) {
                                SplitEarbudRelay.sendFriendControl("previous")
                            }
                            TransportMiniIcon(
                                if (state.friendPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                emphasized = true,
                            ) {
                                SplitEarbudRelay.toggleFriendPlayPause()
                            }
                            TransportMiniIcon(Icons.Rounded.SkipNext) {
                                SplitEarbudRelay.sendFriendControl("next")
                            }
                            TransportMiniIcon(Icons.Rounded.Clear) {
                                SplitEarbudRelay.clearFriendQueue()
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.split_friend_idle),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.55f),
                        )
                    }
                    state.friendError?.let { err ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFF8091),
                        )
                    }
                }

                PipelineRule(Modifier)

                // QR code & local hotspot link
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.split_join_title),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.W600,
                        ),
                        color = Color.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.split_join_hint),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                        color = Color.White.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.height(12.dp))

                    val url = state.primaryUrl
                    if (url != null) {
                        QrCode(content = url, size = 148.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = url,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.joinToken.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.split_join_code, state.joinToken),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.5.sp,
                                ),
                                color = Color.White,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ActionPill(
                                icon = Icons.Rounded.ContentCopy,
                                label = stringResource(R.string.split_copy_link),
                                onClick = {
                                    copyUrlToClipboard(context, url)
                                },
                            )
                            ActionPill(
                                icon = Icons.Rounded.Refresh,
                                label = stringResource(R.string.split_refresh_ip),
                                onClick = { SplitEarbudRelay.refreshAddresses() },
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.split_join_no_network),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFFB454),
                        )
                        Spacer(Modifier.height(8.dp))
                        ActionPill(
                            icon = Icons.Rounded.Refresh,
                            label = stringResource(R.string.split_refresh_ip),
                            onClick = { SplitEarbudRelay.refreshAddresses() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EarBadge(
    side: String,
    owner: String,
    isHost: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isHost) Color.White.copy(alpha = 0.12f) else ACCENT_RED.copy(alpha = 0.22f),
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = side,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.65f),
        )
        Text(
            text = owner,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
            color = Color.White,
        )
    }
}

@Composable
private fun ChannelVolumeRow(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.8f),
            )
            Text(
                text = "${(value * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.6f),
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
            ),
        )
    }
}

@Composable
private fun TransportMiniIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    emphasized: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .padding(start = 4.dp)
            .size(30.dp)
            .clip(CircleShape)
            .background(if (emphasized) ACCENT_RED else Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(17.dp),
        )
    }
}

@Composable
private fun ActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
        )
    }
}

private fun copyUrlToClipboard(context: Context, url: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("BitChord Split URL", url))
    Toast.makeText(context, R.string.split_copied, Toast.LENGTH_SHORT).show()
}
