package com.music.azmusic

import android.app.Activity
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.music.azmusic.ui.theme.rememberArtworkPalette
import com.music.azmusic.ui.theme.AzmusicTheme
import com.music.azmusic.data.settings.ThemeMode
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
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
import kotlinx.coroutines.isActive
import com.music.azmusic.ui.rememberIsForeground
import androidx.compose.ui.graphics.lerp
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Opens the sound styles over the app. The dialog is its own window, so the host view is a speck. */
fun Activity.showSoundEffects() = addOverlay(fullScreen = false) { SoundEffectsDialog(it) }

/** Opens ambient mode: the song playing, full screen and quiet, until explicitly exited. */
fun Activity.showAmbientMode() = addOverlay(fullScreen = true) { AmbientMode(it) }

private fun Activity.addOverlay(fullScreen: Boolean, content: @Composable (dismiss: () -> Unit) -> Unit) {
    val overlayTag = "bitchord-audio-overlay"
    val root = window.decorView as? ViewGroup
    // Repeated menu taps must not stack fullscreen overlays or retain players.
    root?.findViewWithTag<ComposeView>(overlayTag)?.let { previous ->
        (previous.parent as? ViewGroup)?.removeView(previous)
        previous.disposeComposition()
    }
    val overlay = ComposeView(this).apply { tag = overlayTag }
    overlay.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    val dismiss: () -> Unit = {
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        overlay.disposeComposition()
    }
    overlay.setContent {
        val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
        val font by AppSettings.appFont.collectAsStateWithLifecycle()
        val accent by AppSettings.accentColor.collectAsStateWithLifecycle()
        val dark = when (theme) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
        val adaptive by AppSettings.adaptiveTheme.collectAsStateWithLifecycle()
        val cover by AppSettings.nowPlayingArtwork.collectAsStateWithLifecycle()
        val palette = rememberArtworkPalette(if (adaptive) cover else null, dark = dark, animate = false)
        val themeAccent = if (adaptive && cover != null) palette.accent else accent.takeIf { it != 0 }?.let { Color(it) }
        AzmusicTheme(darkTheme = dark, font = font, accent = themeAccent) {
            content(dismiss)
        }
    }
    val size = if (fullScreen) ViewGroup.LayoutParams.MATCH_PARENT else 1
    addContentView(overlay, ViewGroup.LayoutParams(size, size))
}

@Composable
private fun indonesian() = LocalConfiguration.current.locales.get(0)?.language == "id"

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SoundEffectsDialog(onDismiss: () -> Unit) {
    val id = indonesian()
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val pitch by AppSettings.playbackPitch.collectAsStateWithLifecycle()
    val semitones = (12.0 * ln(pitch.toDouble()) / ln(2.0)).roundToInt()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                Text(if (id) "Studio suara" else "Sound studio", style = MaterialTheme.typography.headlineLarge)
                Text(if (id) "Sesuaikan nuansa lagu favoritmu" else "Make your favourites feel like you",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))
                SOUND_STYLES.forEach { style ->
                    val selected = near(speed, style.speed) && near(pitch, style.pitch)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected, role = Role.RadioButton) {
                                AppSettings.setPlaybackSpeed(style.speed)
                                AppSettings.setPlaybackPitch(style.pitch)
                            }
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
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
                Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        AppSettings.setPlaybackSpeed(1f)
                        AppSettings.setPlaybackPitch(1f)
                    }) { Text(if (id) "Atur ulang" else "Reset") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(if (id) "Selesai" else "Done") }
                }
            }
    }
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
    val foreground = rememberIsForeground()
    val palette = rememberArtworkPalette(song?.thumbnailUrl, dark = true, animate = false)
    var confirmExit by remember { mutableStateOf(false) }
    BackHandler { confirmExit = true }
    if (confirmExit) AlertDialog(
        onDismissRequest = { confirmExit = false },
        title = { Text(if (indonesian()) "Keluar dari mode ambient?" else "Exit ambient mode?") },
        text = { Text(if (indonesian()) "Musik akan tetap diputar." else "Your music will keep playing.") },
        confirmButton = { TextButton(onClick = onExit) { Text(if (indonesian()) "Keluar" else "Exit") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text(if (indonesian()) "Tetap di sini" else "Stay here") } },
    )

    DisposableEffect(activity, foreground) {
        // An overlay composition can survive onStop. Do not leave its window
        // overrides active, or keep its clock running, while the app is hidden.
        if (!foreground) return@DisposableEffect onDispose { }
        val window = activity.window
        val keptScreenOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        val originalBehavior = WindowCompat.getInsetsController(window, window.decorView).systemBarsBehavior
        val originalBrightness = window.attributes.screenBrightness
        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
        val statusVisible = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) ?: true
        val navigationVisible = insets?.isVisible(WindowInsetsCompat.Type.navigationBars()) ?: true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val systemBrightness = android.provider.Settings.System.getInt(
            activity.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128,
        ) / 255f
        val currentBrightness = originalBrightness.takeIf { it >= 0f } ?: systemBrightness
        // Dimming must not brighten a device already below the ambient target.
        window.attributes = window.attributes.apply { screenBrightness = currentBrightness.coerceIn(0f, 0.12f) }
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val lightStatusIcons = bars.isAppearanceLightStatusBars
        val lightNavigationIcons = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            if (!keptScreenOn) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
            bars.systemBarsBehavior = originalBehavior
            bars.isAppearanceLightStatusBars = lightStatusIcons
            bars.isAppearanceLightNavigationBars = lightNavigationIcons
            if (statusVisible) bars.show(WindowInsetsCompat.Type.statusBars()) else bars.hide(WindowInsetsCompat.Type.statusBars())
            if (navigationVisible) bars.show(WindowInsetsCompat.Type.navigationBars()) else bars.hide(WindowInsetsCompat.Type.navigationBars())
        }
    }

    val clock by produceState("", foreground) {
        if (!foreground) return@produceState
        val format = android.text.format.DateFormat.getTimeFormat(activity)
        while (isActive) {
            value = format.format(java.util.Date())
            delay(60_000 - System.currentTimeMillis() % 60_000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(
                lerp(Color(0xFF0B1018), palette.accent, 0.22f), Color(0xFF040609),
            )))
            // Consume stray taps without exiting or activating the page underneath.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
    ) {
        TextButton(onClick = { confirmExit = true }, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(bottom = 20.dp).heightIn(min = 48.dp)) {
            Text(if (indonesian()) "Keluar dari ambient" else "Exit ambient", color = Color.White.copy(alpha = 0.7f))
        }
        Text(
            text = clock,
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 28.sp,
            fontWeight = FontWeight.Light,
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 24.dp, end = 28.dp),
        )
        Column(
            modifier = Modifier.align(Alignment.Center).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AsyncImage(
                model = song?.thumbnailUrl.artworkAt(800),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth(0.65f).sizeIn(maxWidth = 360.dp, maxHeight = 360.dp).aspectRatio(1f).clip(RoundedCornerShape(32.dp)),
            )
            Spacer(Modifier.height(36.dp))
            Text(
                text = song?.title ?: if (indonesian()) "Belum ada musik" else "Nothing playing",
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
