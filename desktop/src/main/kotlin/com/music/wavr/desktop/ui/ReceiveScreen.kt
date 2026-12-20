package com.music.wavr.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.wavr.desktop.party.HandoffReceiver
import com.music.wavr.desktop.theme.WavrThemeTokens

/**
 * "Receive from phone": hosts a private two-seat party and waits for the
 * phone to hand its current song over. The phone keeps playing until this
 * side answers handoff.ack, so the code below is all the user needs to share.
 */
@Composable
fun ReceiveScreen(receiver: HandoffReceiver) {
    val colors = WavrThemeTokens.colors
    val state by receiver.state.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ReceiveCard(title = "Receive from phone") {
            Text(
                "Start listening here, then choose \"Send to desktop\" on your phone and enter this code. " +
                    "Your phone keeps playing until this computer takes over the song.",
                color = colors.textSecondary,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(16.dp))

            OutlinedTextField(
                value = state.server,
                onValueChange = { receiver.serverUrl = it },
                label = { Text("Relay server") },
                singleLine = true,
                enabled = !state.running,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { receiver.start() },
                    enabled = !state.running,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) { Text("Start listening") }
                Button(
                    onClick = { receiver.stop() },
                    enabled = state.running,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.pillBackground,
                        contentColor = colors.textPrimary,
                    ),
                ) { Text("Stop") }
            }

            if (state.code != null) {
                Spacer(Modifier.height(22.dp))
                Text("Party code", color = colors.textSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.pillBackground)
                        .border(1.dp, colors.divider, RoundedCornerShape(18.dp))
                        .padding(horizontal = 28.dp, vertical = 18.dp),
                ) {
                    Text(
                        state.code!!,
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = colors.accent,
                        letterSpacing = 8.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (state.connected) "Connected - waiting for your phone" else "Connecting to relay ...",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        ReceiveCard(title = "Status") {
            Text(state.status, color = colors.textPrimary, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "Devices in party: ${state.members}",
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
            if (state.log.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.log.takeLast(12).forEach { line ->
                        Text(
                            line,
                            color = colors.textTertiary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiveCard(title: String, content: @Composable () -> Unit) {
    val colors = WavrThemeTokens.colors
    Column(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .glassFill()
            .border(1.dp, glassEdge(), RoundedCornerShape(22.dp))
            .padding(22.dp),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
        Spacer(Modifier.height(14.dp))
        content()
    }
}
