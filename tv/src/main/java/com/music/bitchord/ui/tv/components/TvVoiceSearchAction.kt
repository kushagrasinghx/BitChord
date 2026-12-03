package com.music.bitchord.ui.tv.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.R
import com.music.bitchord.ui.components.recognizedSearchQuery
import com.music.bitchord.ui.components.voiceSearchIntent

@Composable
internal fun TvVoiceSearchAction(onQuery: (String) -> Unit) {
    val context = LocalContext.current
    val available = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    if (!available) return

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val keyboard = LocalSoftwareKeyboardController.current
    val submitQuery by rememberUpdatedState(onQuery)
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    fun stopRecognition() {
        val active = recognizer ?: return
        recognizer = null
        active.destroy()
    }

    fun showUnavailable() {
        Toast.makeText(context, R.string.voice_search_unavailable, Toast.LENGTH_SHORT).show()
    }

    fun startRecognition() {
        if (recognizer != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        try {
            val active = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = active
            active.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (recognizer !== active) return
                    stopRecognition()
                    val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    recognizedSearchQuery(alternatives)?.let(submitQuery)
                }

                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    stopRecognition()
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        Toast.makeText(context, R.string.no_results, Toast.LENGTH_SHORT).show()
                    } else {
                        showUnavailable()
                    }
                }

                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            active.startListening(voiceSearchIntent())
        } catch (_: SecurityException) {
            stopRecognition()
            showUnavailable()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecognition() else showUnavailable()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) stopRecognition()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stopRecognition()
        }
    }
    val listening = recognizer != null
    BackHandler(enabled = listening, onBack = ::stopRecognition)
    TvButton(
        text = stringResource(if (listening) R.string.activity_listening else R.string.voice_search),
        icon = if (listening) Icons.Rounded.Close else Icons.Rounded.Mic,
        onClick = {
            if (listening) {
                stopRecognition()
            } else {
                keyboard?.hide()
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    startRecognition()
                } else {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
    )
}
