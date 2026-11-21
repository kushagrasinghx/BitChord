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

    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 420) {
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

            Spacer(Modifier.height(8.dp))

            Text(
                "Control this laptop's playback, volume, and queue directly from your mobile app.",
                style = MaterialTheme.typography.bodySmall,
                color = DesktopSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(20.dp))

            if (isPaired) {
                // Connected status card
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1B281B))
                        .border(1.dp, Color(0xFF2E5E2E), RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (isConnected) "● Connected to Phone" else "○ Paired (Phone Offline)",
                            color = if (isConnected) Color(0xFF4CAF50) else Color(0xFFFFB300),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        if (pairedClientName.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                pairedClientName,
                                color = Color.White,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                TextButton(
                    onClick = { DesktopConnectService.unpair() }
                ) {
                    Text("Unpair Device & Reset PIN", color = Color(0xFFFF5252), fontSize = 13.sp)
                }
            } else {
                // Display 6-digit PIN
                Text(
                    "PAIRING CODE",
                    style = MaterialTheme.typography.labelSmall,
                    color = DesktopSecondary,
                    letterSpacing = 2.sp
                )

                Spacer(Modifier.height(10.dp))

                Box(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E1E24))
                        .border(1.5.dp, DesktopAccent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = "${currentPin.take(3)} - ${currentPin.takeLast(3)}",
                        color = Color.White,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 4.sp
                    )
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    "Enter this code on your mobile phone to connect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DesktopSecondary,
                    fontSize = 12.sp
                )

                Spacer(Modifier.height(8.dp))

                TextButton(
                    onClick = { DesktopConnectService.generateNewPin() }
                ) {
                    Text("Generate New Code", color = DesktopAccent, fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(12.dp))
            DesktopCardRule()
            Spacer(Modifier.height(8.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) {
                    Text("Done", color = DesktopAccent)
                }
            }
        }
    }
}
