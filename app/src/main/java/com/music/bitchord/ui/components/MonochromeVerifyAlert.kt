package com.music.bitchord.ui.components

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.monochrome.MonochromeClient
import com.music.bitchord.data.sources.monochrome.MonochromeEndpoints
import com.music.bitchord.data.sources.monochrome.MonochromeSession
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

/**
 * Coordinates startup/expiry verification prompts and hosts [MonochromeVerifyAlert]
 * in its own composable scope to keep `BitChordApp`'s bytecode size small.
 */
@Composable
fun MonochromeVerificationHost(hazeState: HazeState) {
    val sourceConfigs by SourceRegistry.configs.collectAsStateWithLifecycle()
    val needsVerify by MonochromeSession.needsVerification.collectAsStateWithLifecycle()
    val verified by MonochromeSession.verified.collectAsStateWithLifecycle()
    val verifyRequested by MonochromeSession.verifyRequested.collectAsStateWithLifecycle()
    var promptedThisLaunch by rememberSaveable { mutableStateOf(false) }
    var lastNeedsVerify by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(sourceConfigs, needsVerify, verified) {
        val newlyExpired = needsVerify && !lastNeedsVerify
        lastNeedsVerify = needsVerify
        val hasActiveMonochromeSt = sourceConfigs.any {
            it.enabled &&
                it.kind == SourceKind.MONOCHROME &&
                MonochromeClient.isMonochromeStBase(it.baseUrl)
        }
        if (!hasActiveMonochromeSt) return@LaunchedEffect
        val missingOrExpired = needsVerify || MonochromeSession.currentSession() == null
        if (missingOrExpired && (!promptedThisLaunch || newlyExpired) && !verifyRequested) {
            promptedThisLaunch = true
            MonochromeSession.requestVerification()
        }
    }

    BackHandler(enabled = verifyRequested) { MonochromeSession.clearVerificationRequest() }

    if (verifyRequested) {
        MonochromeVerifyAlert(
            hazeState = hazeState,
            onVerified = {
                promptedThisLaunch = false
                MonochromeSession.clearVerificationRequest()
            },
            onDismiss = { MonochromeSession.clearVerificationRequest() },
        )
    }
}

/**
 * Visible WebView dialog for `monochrome.st`'s interactive Cloudflare Turnstile
 * check (`https://monochrome.st/challenge`).
 *
 * The user completes the check directly in the visible WebView; BitChord never
 * automates or bypasses it. On completion, the Turnstile token is exchanged
 * for a temporary `?s=` session token via [MonochromeSession.exchangeTurnstileToken].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MonochromeVerifyAlert(
    hazeState: HazeState,
    onVerified: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var exchanging by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("MonochromeBridge")
                destroy()
            }
            webViewRef = null
        }
    }

    AlertScaffold(
        hazeState = hazeState,
        onDismiss = { if (!exchanging) onDismiss() },
        width = 332.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.monochrome_verify_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = status ?: stringResource(R.string.monochrome_verify_description),
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp),
                factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean = false
                        }
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onChallenge(state: String, token: String) {
                                    post {
                                        when (state) {
                                            "interactive" -> {
                                                statusIsError = false
                                                status = null
                                            }
                                            "error" -> {
                                                statusIsError = true
                                                status = context.getString(R.string.monochrome_verify_failed)
                                            }
                                            "done" -> {
                                                if (token.isNotBlank() && !exchanging) {
                                                    exchanging = true
                                                    statusIsError = false
                                                    status = context.getString(R.string.checking)
                                                    scope.launch {
                                                        val res = MonochromeSession.exchangeTurnstileToken(token)
                                                        exchanging = false
                                                        res.onSuccess {
                                                            SourceRegistry.clearCompletedAddonTrackCalls()
                                                            onVerified()
                                                        }.onFailure { err ->
                                                            statusIsError = true
                                                            status = err.message
                                                                ?: context.getString(R.string.monochrome_verify_failed)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                            "MonochromeBridge",
                        )
                        loadDataWithBaseURL(
                            MonochromeSession.CHALLENGE_EMBED_ORIGIN,
                            challengeWrapperHtml(
                                challengeUrl = MonochromeEndpoints.challengeUrl(),
                                challengeOrigin = MonochromeEndpoints.challengeOrigin(),
                            ),
                            "text/html",
                            "utf-8",
                            null,
                        )
                        webViewRef = this
                    }
                },
            )
        }
        AlertRule()
        AlertAction(
            label = stringResource(R.string.cancel),
            emphasised = false,
            onClick = { if (!exchanging) onDismiss() },
        )
    }
}

private fun challengeWrapperHtml(challengeUrl: String, challengeOrigin: String): String = """
<!doctype html>
<html>
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width,initial-scale=1" />
  </head>
  <body style="margin:0;background:transparent;display:flex;justify-content:center;align-items:center;min-height:84px;">
    <iframe
      src="$challengeUrl"
      title="Monochrome Verification"
      style="border:0;width:300px;height:65px;background:transparent;overflow:hidden;"
      scrolling="no"
    ></iframe>
    <script>
      window.addEventListener('message', function(e) {
        if (e.origin !== '$challengeOrigin') return;
        var d = e.data;
        if (!d || d.type !== 'monochrome-challenge') return;
        if (window.MonochromeBridge) {
          window.MonochromeBridge.onChallenge(String(d.state || ''), d.token ? String(d.token) : '');
        }
      });
    </script>
  </body>
</html>
"""
