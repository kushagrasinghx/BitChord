package com.music.bitchord.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.auth.TidalAuth
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.tidal.TidalAuthApi
import com.music.bitchord.data.sources.tidal.TidalClient
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Tidal account dialog: the device-code sign-in when signed out, or the
 * connected account and sign-out action when signed in.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun TidalAccountAlert(
    hazeState: HazeState,
    config: SourceConfig,
    onSignedIn: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by TidalAuth.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var login by remember { mutableStateOf<TidalAuthApi.DeviceLogin?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt, state.isSignedIn) {
        if (state.isSignedIn) {
            login = null
            status = null
            starting = false
            return@LaunchedEffect
        }
        starting = true
        login = null
        status = null
        val result = TidalAuth.beginLogin()
        result.fold(
            onSuccess = { login = it },
            onFailure = { status = it.message ?: "Could not start Tidal sign-in" },
        )
        starting = false
    }

    val activeLogin = login
    LaunchedEffect(activeLogin?.deviceCode) {
        val current = activeLogin ?: return@LaunchedEffect
        var waitSec = current.intervalSec
        while (isActive && !TidalAuth.isSignedIn) {
            delay(waitSec * 1000L)
            when (val poll = TidalAuth.pollLogin(current.deviceCode)) {
                is TidalAuthApi.PollResult.Ready -> {
                    TidalAuth.saveSession(poll.refreshToken)
                    TidalClient.reset()
                    onSignedIn()
                    return@LaunchedEffect
                }
                TidalAuthApi.PollResult.Pending -> Unit
                TidalAuthApi.PollResult.SlowDown -> waitSec = (waitSec + 5).coerceAtMost(60)
                TidalAuthApi.PollResult.Expired -> {
                    status = context.getString(R.string.tidal_expired)
                    login = null
                    return@LaunchedEffect
                }
                TidalAuthApi.PollResult.Denied -> {
                    status = context.getString(R.string.tidal_denied)
                    login = null
                    return@LaunchedEffect
                }
                is TidalAuthApi.PollResult.Failed -> {
                    status = poll.reason
                    login = null
                    return@LaunchedEffect
                }
            }
        }
    }

    AlertScaffold(hazeState = hazeState, onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(
                    if (state.isSignedIn) R.string.tidal_account_title else R.string.tidal_sign_in_title,
                ),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (state.isSignedIn) {
                val detail = stringResource(R.string.tidal_signed_in_detail)
                val country = state.countryCode?.takeIf { it.isNotBlank() }
                Text(
                    text = if (country != null) "$detail\nRegion: $country" else detail,
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                Text(
                    text = stringResource(R.string.tidal_sign_in_description),
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                when {
                    activeLogin != null -> {
                        Text(
                            text = stringResource(R.string.tidal_code_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = activeLogin.userCode,
                            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 5.sp,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.tidal_waiting),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    starting -> Text(
                        text = stringResource(R.string.tidal_starting),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    else -> status?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        if (state.isSignedIn) {
            AlertRule()
            AlertAction(
                label = stringResource(R.string.done),
                emphasised = true,
                onClick = onDismiss,
            )
            AlertRule()
            AlertAction(
                label = stringResource(R.string.sign_out),
                emphasised = false,
                destructive = true,
                onClick = {
                    SourceRegistry.setEnabled(config.id, false)
                    TidalAuth.signOut()
                    TidalClient.reset()
                    onDismiss()
                },
            )
        } else {
            if (activeLogin != null) {
                AlertRule()
                AlertAction(
                    label = stringResource(R.string.tidal_open_page),
                    emphasised = true,
                    onClick = {
                        val target = activeLogin.verificationUriComplete ?: activeLogin.link
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                        } catch (_: Exception) {
                            login = null
                            status = context.getString(
                                R.string.tidal_no_browser,
                                activeLogin.verificationUri,
                                activeLogin.userCode,
                            )
                        }
                    },
                )
            } else if (!starting) {
                AlertRule()
                AlertAction(
                    label = stringResource(R.string.tidal_try_again),
                    emphasised = true,
                    onClick = { attempt += 1 },
                )
            }
            AlertRule()
            AlertAction(
                label = stringResource(R.string.cancel),
                emphasised = false,
                onClick = onDismiss,
            )
        }
    }
}
