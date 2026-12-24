package com.music.bitchord.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.playback.dlna.DlnaOutput
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import dev.chrisbanes.haze.HazeState

/**
 * Where to send the music: the receivers on this network, opened from the
 * output drawer's Cast row.
 *
 * Drawn in [AudioPopupCard], the card the audio pipeline readout uses, so the
 * two popups off the same drawer are visibly one family. The list is live —
 * receivers are found, and lost, while it is open — and the router is asked to
 * scan for as long as it is, which is the only time that is worth its cost.
 */
@Composable
fun CastDialog(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cast by CastController.state.collectAsStateWithLifecycle()
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    remember(appContext) { DlnaOutput.bindSettings(appContext) }
    val network by DlnaOutput.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { DlnaOutput.refresh() }
    val haptics = rememberHaptics()
    // Set by tapping a receiver, so the popup closes itself when that receiver
    // connects — but not when somebody opens it while already casting.
    var picked by remember { mutableStateOf(false) }

    DisposableEffect(cast.supported) {
        val stop = CastController.discover(active = true)
        onDispose(stop)
    }
    LaunchedEffect(cast.connectedName, picked) {
        if (picked && cast.connectedName != null) onDismiss()
    }

    AudioPopupCard(
        hazeState = hazeState,
        title = stringResource(R.string.cast_dialog_title),
        subtitle = stringResource(R.string.cast_dialog_subtitle),
        doneLabel = stringResource(R.string.done),
        onDismiss = onDismiss,
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth()) {
            PipelineRule(Modifier)
            network.devices.forEach { room ->
                CastDeviceRow(
                    sonos = room.id.contains("RINCON_", true),
                    name = room.name, connecting = false, connected = room.id == network.activeId,
                    onClick = {
                        if (network.activeId != room.id) {
                            haptics.play(Haptic.Select)
                            if (cast.casting) CastController.disconnect(resumeHere = true)
                            com.music.bitchord.wear.WearBridge.leaveWatchOutput()
                            com.music.bitchord.connect.LanConnect.leavePeer(resumeHere = true)
                            DlnaOutput.select(room.id)
                            onDismiss()
                        }
                    },
                )
                PipelineRule(Modifier.padding(start = 56.dp))
            }
            if (cast.devices.isEmpty() && network.devices.isEmpty()) {
                SearchingRow()
            } else {
                cast.devices.forEach { device ->
                    CastDeviceRow(
                        name = device.name,
                        connecting = device.connecting,
                        connected = cast.casting && device.connected,
                        onClick = {
                            if (!device.connected) {
                                haptics.play(Haptic.Select)
                                picked = true
                                DlnaOutput.leave(resumeHere = true)
                                CastController.connect(device.id)
                            }
                        },
                    )
                    PipelineRule(Modifier.padding(start = 56.dp))
                }
            }
            PipelineRule(Modifier)
            val ko = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "ko"
            SonosOption("auto", if (ko) "첫 재생 시 마지막으로 사용한 스피커에 연결" else "Reconnect to the last speaker on first play")
            SonosOption("flac", if (ko) "FLAC 음원 우선 시도" else "Prefer FLAC when available")
            SonosOption("full", if (ko) "AAC 전체 로딩 후 재생" else "Fully buffer AAC before playing")
            if (cast.casting || network.active) {
                CastActionRow(
                    label = stringResource(R.string.cast_stop),
                    onClick = {
                        haptics.play(Haptic.Select)
                        if (network.active) DlnaOutput.leave(resumeHere = true)
                        else CastController.disconnect(resumeHere = true)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
private fun CastDeviceRow(
    name: String,
    sonos: Boolean = false,
    connecting: Boolean,
    connected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (pressed) Color.White.copy(alpha = 0.09f) else Color.Transparent)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (sonos) {
                Canvas(Modifier.size(22.dp)) {
                    val w = size.width
                    val tint = if (connected) Color(0xFF98E2C4) else Color.White
                    drawRoundRect(tint, androidx.compose.ui.geometry.Offset(w*.14f, w*.09f),
                        androidx.compose.ui.geometry.Size(w*.72f, w*.82f),
                        androidx.compose.ui.geometry.CornerRadius(w*.22f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(w*.07f))
                    for (i in -2..2) {
                        val x = w * (.5f + i * .105f)
                        val dy = w * (.21f - kotlin.math.abs(i)*.06f)
                        drawLine(tint, androidx.compose.ui.geometry.Offset(x,w*.5f-dy),
                            androidx.compose.ui.geometry.Offset(x,w*.5f+dy), w*.054f)
                    }
                }
            } else Icon(
                imageVector = if (connected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                contentDescription = null,
                tint = Color.White.copy(alpha = if (connected) 1f else 0.8f),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = if (connected) FontWeight.W600 else FontWeight.Normal,
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (connecting || connected) {
                Text(
                    text = stringResource(
                        if (connecting) R.string.cast_device_connecting else R.string.cast_device_connected,
                    ),
                    modifier = Modifier.padding(top = 1.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = Color.White.copy(alpha = 0.6f),
                )
            }
        }
        when {
            connecting -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = Color.White.copy(alpha = 0.8f),
                strokeWidth = 1.75.dp,
            )
            connected -> Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Shown until the first receiver turns up; it is also what an empty network looks like. */
@Composable
private fun SearchingRow() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            color = Color.White.copy(alpha = 0.7f),
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.cast_searching),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
            color = Color.White,
        )
        Text(
            text = stringResource(R.string.cast_searching_hint),
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
            color = Color.White.copy(alpha = 0.6f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun CastActionRow(label: String, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (pressed) Color.White.copy(alpha = 0.09f) else Color.Transparent)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.W600,
            ),
            color = Color(0xFFFF6B63),
        )
    }
}

@Composable
private fun SonosOption(key: String, title: String) {
    var enabled by remember(key) { mutableStateOf(DlnaOutput.option(key)) }
    Row(Modifier.fillMaxWidth().clickable {
        enabled = !enabled
        DlnaOutput.change(key, enabled)
    }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), color = Color.White, fontSize = 13.sp)
        androidx.compose.material3.Switch(checked = enabled,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFF50545C),
                uncheckedBorderColor = Color(0xFF9298A2),
                checkedThumbColor = Color(0xFF14392D),
                checkedTrackColor = Color(0xFF98E2C4),
                checkedBorderColor = Color.Transparent,
            ),
            onCheckedChange = {
            enabled = it
            DlnaOutput.change(key, it)
        })
    }
}
