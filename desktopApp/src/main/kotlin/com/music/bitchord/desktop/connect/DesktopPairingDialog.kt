package com.music.bitchord.desktop.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.desktop.DesktopAccent
import com.music.bitchord.desktop.DesktopCardRule
import com.music.bitchord.desktop.DesktopDialogPanel
import com.music.bitchord.desktop.DesktopSecondary

@Composable
fun DesktopPairingDialog(
    onDismiss: () -> Unit
) {
    val currentPin by DesktopConnectService.currentPin.collectAsState()
    val isPaired = DesktopConnectService.isPaired
    val pairedClientName by DesktopConnectService.pairedClientName.collectAsState()
    val isConnected by DesktopConnectService.isClientConnected.collectAsState()
    val localIp = DesktopConnectService.getLocalIpAddress()

    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 440) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "Connect Mobile Phone",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            Spacer(Modifier.height(6.dp))

            Text(
                "Control this laptop's playback, volume, and queue directly from your mobile app.",
                style = MaterialTheme.typography.bodySmall,
                color = DesktopSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(16.dp))

            // Prominent 6-Digit PIN Code Box (ALWAYS visible)
            Text(
                "PAIRING CODE",
                style = MaterialTheme.typography.labelSmall,
                color = DesktopAccent,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )

            Spacer(Modifier.height(8.dp))

            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1E1E24))
                    .border(1.5.dp, DesktopAccent.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 28.dp, vertical = 14.dp)
            ) {
                Text(
                    text = "${currentPin.take(3)} - ${currentPin.takeLast(3)}",
                    color = Color.White,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 4.sp
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = "Laptop IP: $localIp:8765",
                color = DesktopSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )

            Spacer(Modifier.height(14.dp))

            // Pairing Status Badge
            if (isPaired) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isConnected) Color(0xFF152918) else Color(0xFF282315))
                        .border(
                            1.dp,
                            if (isConnected) Color(0xFF2E6E34) else Color(0xFF6E5624),
                            RoundedCornerShape(10.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(RoundedCornerShape(percent = 50))
                                .background(if (isConnected) Color(0xFF4CAF50) else Color(0xFFFFB300))
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isConnected) "Connected: $pairedClientName" else "Paired: $pairedClientName (Phone Offline)",
                            color = if (isConnected) Color(0xFF81C784) else Color(0xFFFFD54F),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { DesktopConnectService.generateNewPin() }) {
                        Text("New PIN", color = DesktopAccent, fontSize = 12.sp)
                    }
                    TextButton(onClick = { DesktopConnectService.unpair() }) {
                        Text("Unpair Device", color = Color(0xFFFF5252), fontSize = 12.sp)
                    }
                }
            } else {
                Text(
                    "Open the mobile app and enter this code to connect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DesktopSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(6.dp))

                TextButton(onClick = { DesktopConnectService.generateNewPin() }) {
                    Text("Generate New Code", color = DesktopAccent, fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(8.dp))
            DesktopCardRule()
            Spacer(Modifier.height(6.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) {
                    Text("Done", color = DesktopAccent)
                }
            }
        }
    }
}
