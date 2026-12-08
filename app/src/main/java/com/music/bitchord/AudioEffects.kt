package com.music.azmusic

import android.app.Activity
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.azmusic.data.model.artworkAt
import com.music.azmusic.playback.rememberMediaController
import com.music.azmusic.playback.rememberPlayerState
import com.music.azmusic.data.settings.AppSettings
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Opens the sound styles over the app. The dialog is its own window, so the host view is a speck. */
fun Activity.showSoundEffects() = addOverlay(fullScreen = false) { SoundEffectsDialog(it) }

/** Opens ambient mode: the song playing, full screen and quiet, until it is tapped. */
fun Activity.showAmbientMode() = addOverlay(fullScreen = true) { AmbientMode(it) }

private fun Activity.addOverlay(fullScreen: Boolean, content: @Composable (dismiss: () -> Unit) -> Unit) {
    val overlay = ComposeView(this)
    val dismiss: () -> Unit = { (overlay.parent as? ViewGroup)?.removeView(overlay) }
    overlay.setContent { content(dismiss) }
    val size = if (fullScreen) ViewGroup.LayoutParams.MATCH_PARENT else 1
    addContentView(overlay, ViewGroup.LayoutParams(size, size))
}

private fun indonesian() = Locale.getDefault().language == "id"

private class SoundStyle(
    val nameId: String,
    val nameEn: String,
    val hintId: String,
    val hintEn: String,
    val speed: Float,
    val pitch: Float,
)

private val SOUND_STYLES = listOf(
    SoundStyle("Normal", "Normal", "Lagu apa adanya", "The song as it is", 1f, 1f),
    SoundStyle("Sped up", "Sped up", "Lebih cepat dan tinggi", "Faster and higher", 1.2f, 1.2f),
    SoundStyle("Slowed", "Slowed", "Lebih pelan dan rendah", "Slower and lower", 0.85f, 0.85f),
    SoundStyle("Nightcore", "Nightcore", "Jauh lebih cepat dan tinggi, 1.4x", "Much faster and higher, 1.4x", 1.4f, 1.4f),
)

private fun near(a: Float, b: Float) = kotlin.math.abs(a - b) < 0.005f

@Composable
internal fun SoundEffectsDialog(onDismiss: () -> Unit) {
    val id = indonesian()
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val pitch by AppSettings.playbackPitch.collectAsStateWithLifecycle()
    val semitones = (12.0 * ln(pitch.toDouble()) / ln(2.0)).roundToInt()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (id) "Efek suara" else "Sound effects") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SOUND_STYLES.forEach { style ->
                    val selected = near(speed, style.speed) && near(pitch, style.pitch)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected, role = Role.RadioButton) {
                                AppSettings.setPlaybackSpeed(style.speed)
                                AppSettings.setPlaybackPitch(style.pitch)
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(if (id) style.nameId else style.nameEn, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (id) style.hintId else style.hintEn,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Stepper(
                    label = if (id) "Tempo" else "Tempo",
                    value = "x" + String.format(Locale.US, "%.2f", speed),
                    onMinus = { AppSettings.setPlaybackSpeed((((speed * 20f).roundToInt() - 1) / 20f).coerceIn(0.5f, 2f)) },
                    onPlus = { AppSettings.setPlaybackSpeed((((speed * 20f).roundToInt() + 1) / 20f).coerceIn(0.5f, 2f)) },
                )
                Stepper(
                    label = if (id) "Nada" else "Pitch",
                    value = (if (semitones > 0) "+" else "") + semitones,
                    onMinus = { AppSettings.setPlaybackPitch(2.0.pow((semitones - 1).coerceIn(-12, 12) / 12.0).toFloat()) },
                    onPlus = { AppSettings.setPlaybackPitch(2.0.pow((semitones + 1).coerceIn(-12, 12) / 12.0).toFloat()) },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = {
                AppSettings.setPlaybackSpeed(1f)
                AppSettings.setPlaybackPitch(1f)
            }) { Text(if (id) "Atur ulang" else "Reset") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        TextButton(onClick = onMinus) { Text("\u2212", style = MaterialTheme.typography.titleLarge) }
        Text(value, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 6.dp))
        TextButton(onClick = onPlus) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }
}

@Composable
private fun AmbientMode(onExit: () -> Unit) {
    val activity = LocalContext.current as Activity
    val controller = rememberMediaController()
    val song = rememberPlayerState(controller).song
    BackHandler(onBack = onExit)

    DisposableEffect(Unit) {
        val window = activity.window
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val clock by produceState("") {
        val format = java.text.SimpleDateFormat("HH.mm", Locale.getDefault())
        while (true) {
            value = format.format(java.util.Date())
            delay(1_000)
        }
    }
    val drift by rememberInfiniteTransition(label = "ambient").animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(40_000, easing = LinearEasing), RepeatMode.Reverse),
        label = "drift",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0B1B24), Color(0xFF04090D))))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onExit),
    ) {
        Text(
            text = clock,
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 28.sp,
            fontWeight = FontWeight.Light,
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 24.dp, end = 28.dp),
        )
        Column(
            modifier = Modifier.align(Alignment.Center).offset(x = (drift * 6f).dp, y = (drift * 4f).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AsyncImage(
                model = song?.thumbnailUrl.artworkAt(800),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth(0.84f).aspectRatio(1f).clip(RoundedCornerShape(32.dp)),
            )
            Spacer(Modifier.height(36.dp))
            Text(
                text = song?.title.orEmpty(),
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = song?.artist.orEmpty(),
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
        }
    }
}
