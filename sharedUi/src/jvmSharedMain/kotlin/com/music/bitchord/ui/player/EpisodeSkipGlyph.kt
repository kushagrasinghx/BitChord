package com.music.bitchord.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.ic_player_replay
import org.jetbrains.compose.resources.painterResource

/**
 * A podcast skip: the circular arrow with its seconds inside, as podcast apps
 * draw it. One arrow serves both ways, mirrored for [forward]; the number stays
 * unmirrored. Decorative: the button around it carries the label.
 */
@Composable
fun EpisodeSkipGlyph(seconds: Int, forward: Boolean, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Icon(
            painter = painterResource(Res.drawable.ic_player_replay),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(size).graphicsLayer { if (forward) scaleX = -1f },
        )
        // The arrow's circle sits a little low in its box; so does the number.
        Text(
            text = seconds.toString(),
            color = tint,
            fontSize = (size.value * 0.28f).sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.offset(y = size * 0.08f),
        )
    }
}
