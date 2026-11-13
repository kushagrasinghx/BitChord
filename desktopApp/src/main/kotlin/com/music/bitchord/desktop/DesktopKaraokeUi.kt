package com.music.bitchord.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.icons.BitChordIcons
import kotlin.math.roundToInt

/**
 * Floating Karaoke Sing-Along pill displayed in the enlarged player sheet.
 * Features real-time Center-Channel Vocal Attenuation with bass-crossover preservation,
 * coupled with synchronized lyrics.
 */
@Composable
internal fun DesktopKaraokeFloatingPill(modifier: Modifier = Modifier) {
    val enabled by DesktopKaraokeSetting.enabled.collectAsState()
    val vocalLevel by DesktopKaraokeSetting.vocalLevel.collectAsState()

    val pillBorder = if (enabled) Color(0xFFFF2A55).copy(alpha = 0.85f) else Color.White.copy(alpha = 0.16f)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(if (enabled) Color(0xFF260A14).copy(alpha = 0.88f) else Color.Black.copy(alpha = 0.55f))
                .border(1.dp, pillBorder, RoundedCornerShape(20.dp))
                .clickable {
                    DesktopKaraokeSetting.toggle()
                }
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                BitChordIcons.MusicNote,
                contentDescription = "Karaoke Mode",
                tint = if (enabled) Color(0xFFFF2A55) else Color.White.copy(alpha = 0.70f),
                modifier = Modifier.size(16.dp),
            )
            Text(
                if (enabled) "Karaoke Sing-Along ON" else "Karaoke",
                color = if (enabled) Color.White else Color.White.copy(alpha = 0.80f),
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
            )
            if (enabled) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFF2A55)),
                )
            }
        }

        // Expanded slider when enabled to fine-tune vocal attenuation
        if (enabled) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.80f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .width(220.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Vocals: ${(vocalLevel * 100).roundToInt()}%",
                    color = Color(0xFFFF2A55),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Slider(
                    value = vocalLevel,
                    onValueChange = { DesktopKaraokeSetting.setVocalLevel(it) },
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFFFF2A55),
                        activeTrackColor = Color(0xFFFF2A55),
                        inactiveTrackColor = Color.White.copy(alpha = 0.20f),
                    ),
                )
            }
        }
    }
}
