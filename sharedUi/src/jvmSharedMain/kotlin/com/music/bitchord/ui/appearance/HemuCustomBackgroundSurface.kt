package com.music.bitchord.ui.appearance

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.graphics.decodeFileToImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders the custom wallpaper behind application screens with full responsiveness,
 * user-configurable fitting, opacity, blur, and dark overlay scrim.
 *
 * If no custom background is configured for the target screen (or inherited from Global),
 * gracefully renders the existing [fallbackContent].
 */
@Composable
fun HemuCustomBackgroundSurface(
    screen: BackgroundScreen,
    modifier: Modifier = Modifier,
    fallbackContent: @Composable () -> Unit = {},
) {
    val configs by HemuBackgroundState.configs.collectAsState()
    val effective = HemuBackgroundState.resolve(screen)
    var bitmap by remember(effective?.imageFile?.absolutePath, effective?.imageFile?.lastModified()) {
        mutableStateOf<ImageBitmap?>(null)
    }

    LaunchedEffect(effective?.imageFile?.absolutePath, effective?.imageFile?.lastModified()) {
        val file = effective?.imageFile
        if (file != null && file.exists() && file.isFile && file.length() > 0) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { decodeFileToImageBitmap(file) }.getOrNull()
            }
            bitmap = loaded
        } else {
            bitmap = null
        }
    }

    Box(modifier.fillMaxSize()) {
        val validBitmap = bitmap
        if (effective != null && validBitmap != null) {
            val contentScale = when (effective.fitMode) {
                BackgroundFitMode.COVER -> ContentScale.Crop
                BackgroundFitMode.FIT -> ContentScale.Fit
                BackgroundFitMode.FILL_BOUNDS -> ContentScale.FillBounds
            }
            val alignment = when (effective.alignment) {
                BackgroundAlignment.CENTER -> Alignment.Center
                BackgroundAlignment.TOP -> Alignment.TopCenter
                BackgroundAlignment.BOTTOM -> Alignment.BottomCenter
            }

            val imageModifier = Modifier
                .fillMaxSize()
                .then(
                    if (effective.blurRadiusDp > 0.5f) {
                        Modifier.blur(effective.blurRadiusDp.dp)
                    } else {
                        Modifier
                    },
                )

            Image(
                bitmap = validBitmap,
                contentDescription = null,
                contentScale = contentScale,
                alignment = alignment,
                alpha = effective.opacity,
                modifier = imageModifier,
            )

            if (effective.darkOverlayAlpha > 0.01f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = effective.darkOverlayAlpha)),
                )
            }
        } else {
            fallbackContent()
        }
    }
}
