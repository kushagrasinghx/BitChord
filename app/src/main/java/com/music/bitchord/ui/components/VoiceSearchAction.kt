package com.music.bitchord.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import com.music.bitchord.R

@Composable
internal fun VoiceSearchAction(onQuery: (String) -> Unit) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val intent = remember { voiceSearchIntent() }
    val available = remember(context, intent) { intent.resolveActivity(context.packageManager) != null }
    if (!available) return

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val alternatives = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            recognizedSearchQuery(alternatives)?.let { query ->
                focusManager.clearFocus()
                onQuery(query)
            }
        }
    }
    IconButton(
        onClick = {
            try {
                launcher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.voice_search_unavailable, Toast.LENGTH_SHORT).show()
            }
        },
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = stringResource(R.string.voice_search),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun voiceSearchIntent(): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }

internal fun recognizedSearchQuery(alternatives: List<String>?): String? =
    alternatives.orEmpty().firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
