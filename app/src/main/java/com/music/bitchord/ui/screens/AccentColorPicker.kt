package com.music.azmusic.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.music.azmusic.ui.theme.AccentPresets

/**
 * Deretan warna siap pakai ditambah penggeser warna bebas.
 * [selected] berisi ARGB, atau 0 untuk warna bawaan aplikasi.
 */
@Composable
fun AccentColorPicker(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val startHue = remember {
        if (selected == 0) 200f else FloatArray(3).also { android.graphics.Color.colorToHSV(selected, it) }[0]
    }
    var hue by remember { mutableStateOf(startHue) }
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccentSwatch(color = null, isSelected = selected == 0) { onSelect(0) }
            AccentPresets.forEach { argb ->
                AccentSwatch(color = Color(argb), isSelected = selected == argb) { onSelect(argb) }
            }
        }
        Slider(
            value = hue,
            onValueChange = { value -> hue = value },
            onValueChangeFinished = {
                onSelect(android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.95f)))
            },
            valueRange = 0f..360f,
        )
    }
}

@Composable
private fun AccentSwatch(color: Color?, isSelected: Boolean, onClick: () -> Unit) {
    val ring = MaterialTheme.colorScheme.onBackground
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(color ?: MaterialTheme.colorScheme.surfaceVariant)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) ring else ring.copy(alpha = 0.25f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
    )
}
