package com.music.bitchord.ui.screens

import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.auth.clearSpotifyWebSession
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.spotify_logo
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import com.music.bitchord.ui.components.IosSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.sync.ExternalHistorySync
import com.music.bitchord.data.sync.LovedSync
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.scrobbling.ResonanceManager
import com.music.bitchord.data.settings.AppSettings
import kotlin.math.roundToInt

@Composable
fun AccountAndScrobblingScreen(
    signedIn: Boolean,
    account: Account?,
    channelName: String?,
    onSignIn: () -> Unit,
    onSwitchChannel: () -> Unit,
    onSignOut: () -> Unit,
    onOpenListenBrainzLogin: () -> Unit,
    onOpenLastfmLogin: () -> Unit,
    onOpenResonanceLogin: () -> Unit,
    onOpenDiscord: () -> Unit,
    onOpenSpotify: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val lastfmEnabled by AppSettings.lastfmEnabled.collectAsStateWithLifecycle()
    val lastfmUsername by AppSettings.lastfmUsername.collectAsStateWithLifecycle()
    val lastfmSessionKey by AppSettings.lastfmSessionKey.collectAsStateWithLifecycle()
    val lastfmScrobbleEnabled by AppSettings.lastfmScrobbleEnabled.collectAsStateWithLifecycle()
    val lastfmNowPlayingEnabled by AppSettings.lastfmNowPlaying.collectAsStateWithLifecycle()
    val lastfmPrimaryArtistOnly by AppSettings.lastfmPrimaryArtistOnly.collectAsStateWithLifecycle()
    val scrobbleMinDuration by AppSettings.scrobbleMinDuration.collectAsStateWithLifecycle()
    val scrobbleDelayPercent by AppSettings.scrobbleDelayPercent.collectAsStateWithLifecycle()
    val scrobbleDelaySeconds by AppSettings.scrobbleDelaySeconds.collectAsStateWithLifecycle()
    val listenBrainzEnabled by AppSettings.listenBrainzEnabled.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    val listenBrainzPrimaryArtistOnly by AppSettings.listenBrainzPrimaryArtistOnly.collectAsStateWithLifecycle()
    val resonanceEnabled by AppSettings.resonanceEnabled.collectAsStateWithLifecycle()
    val resonanceServer by AppSettings.resonanceServer.collectAsStateWithLifecycle()
    val resonanceUsername by AppSettings.resonanceUsername.collectAsStateWithLifecycle()
    val resonanceApiKey by AppSettings.resonanceApiKey.collectAsStateWithLifecycle()
    val resonancePrimaryArtistOnly by AppSettings.resonancePrimaryArtistOnly.collectAsStateWithLifecycle()
    val resonanceThresholdPercent by AppSettings.resonanceThresholdPercent.collectAsStateWithLifecycle()
    val resonanceConfigured = ResonanceManager.isConfigured(resonanceServer, resonanceUsername, resonanceApiKey)
    val discordToken by AppSettings.discordToken.collectAsStateWithLifecycle()
    val discordUsername by AppSettings.discordUsername.collectAsStateWithLifecycle()
    val discordRpcEnabled by AppSettings.discordRpcEnabled.collectAsStateWithLifecycle()
    val spotifyConnected by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val youtubePremiumAudio by AppSettings.youtubePremiumAudio.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lbHistoryStatus by remember { mutableStateOf<String?>(null) }
    var lbLovedStatus by remember { mutableStateOf<String?>(null) }
    var lastfmHistoryStatus by remember { mutableStateOf<String?>(null) }
    var lastfmLovedStatus by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.account_integrations))

        // One card: who is signed in, which profile is listening, and the way
        // out, with the explanation of profiles underneath.
        SettingsGroup(
            footer = if (signedIn) stringResource(R.string.account_profiles_help) else null,
            topSpacing = 0.dp,
        ) {
            AccountCard(
                signedIn = signedIn,
                account = account,
                onSignIn = onSignIn,
                onClick = onSwitchChannel,
                grouped = true,
            )
            if (signedIn) {
                FullWidthDivider()
                SettingsRow(
                    icon = SfIcons.SwitchAccount,
                    title = stringResource(R.string.listen_as),
                    subtitle = channelName ?: stringResource(R.string.default_youtube_profile),
                    onClick = onSwitchChannel,
                )
                // With the account because it is a claim about the account: only a
                // signed-in Premium session is offered the higher Opus rung.
                RowDivider()
                SettingsRow(
                    icon = SfIcons.AutoAwesome,
                    title = stringResource(R.string.youtube_premium_audio),
                    subtitle = stringResource(R.string.youtube_premium_audio_subtitle),
                    trailing = {
                        IosSwitch(
                            checked = youtubePremiumAudio,
                            onCheckedChange = AppSettings::setYoutubePremiumAudio,
                        )
                    },
                    onClick = { AppSettings.setYoutubePremiumAudio(!youtubePremiumAudio) },
                )
                FullWidthDivider()
                DestructiveRow(label = stringResource(R.string.sign_out), onClick = onSignOut)
            }
        }

        SettingsGroup(
            header = stringResource(R.string.spotify),
            footer = stringResource(R.string.spotify_connect_subtitle),
        ) {
            SettingsRow(
                iconPainter = painterResource(Res.drawable.spotify_logo),
                title = stringResource(R.string.spotify),
                subtitle = stringResource(
                    if (spotifyConnected.isNotBlank()) R.string.connected else R.string.tap_to_connect,
                ),
                onClick = onOpenSpotify,
            )
            if (spotifyConnected.isNotBlank()) {
                FullWidthDivider()
                DestructiveRow(
                    label = stringResource(R.string.spotify_disconnect),
                    onClick = {
                        clearSpotifyWebSession()
                        AppSettings.setSpotifySpdcToken("")
                    },
                )
            }
        }

        SettingsGroup(
            header = stringResource(R.string.rich_presence),
            footer = stringResource(R.string.rich_presence_footer),
        ) {
            SettingsRow(
                icon = ImageVector.vectorResource(R.drawable.ic_discord),
                title = "Discord",
                subtitle = when {
                    discordToken.isEmpty() -> stringResource(R.string.tap_to_connect)
                    !discordRpcEnabled -> stringResource(R.string.connected_presence_off)
                    discordUsername.isNotEmpty() -> stringResource(R.string.sharing_as, discordUsername)
                    else -> stringResource(R.string.sharing_listens)
                },
                onClick = onOpenDiscord,
            )
        }

        if (AppSettings.scrobblingAvailable) {
            SettingsGroup(
                header = stringResource(R.string.scrobbling),
                footer = stringResource(R.string.scrobbling_footer),
            ) {
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = "ListenBrainz",
                    subtitle = if (listenBrainzEnabled && listenBrainzToken.isNotBlank()) {
                        stringResource(R.string.connected)
                    } else {
                        stringResource(R.string.enter_token_to_enable)
                    },
                    trailing = {
                        IosSwitch(
                            checked = listenBrainzEnabled,
                            onCheckedChange = { checked ->
                                if (checked && listenBrainzToken.isBlank()) {
                                    onOpenListenBrainzLogin()
                                } else {
                                    AppSettings.setListenBrainzEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = onOpenListenBrainzLogin,
                )
                if (listenBrainzEnabled && listenBrainzToken.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = listenBrainzPrimaryArtistOnly,
                                onCheckedChange = AppSettings::setListenBrainzPrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setListenBrainzPrimaryArtistOnly(!listenBrainzPrimaryArtistOnly) },
                    )
                }
                if (listenBrainzToken.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.History,
                        title = stringResource(R.string.import_history_title) + " · ListenBrainz",
                        subtitle = lbHistoryStatus ?: stringResource(R.string.import_history_subtitle),
                        onClick = {
                            lbHistoryStatus = context.getString(R.string.import_history_export_waiting)
                            scope.launch {
                                ExternalHistorySync.importListenBrainz(
                                    context = context,
                                    onProgress = { done, total ->
                                        scope.launch {
                                            lbHistoryStatus = context.getString(R.string.import_history_running, done, total)
                                        }
                                    },
                                    onStage = { stage ->
                                        scope.launch {
                                            lbHistoryStatus = when (stage) {
                                                ExternalHistorySync.Stage.REQUESTING_EXPORT,
                                                ExternalHistorySync.Stage.WAITING_EXPORT -> context.getString(R.string.import_history_export_waiting)
                                                ExternalHistorySync.Stage.DOWNLOADING_EXPORT,
                                                ExternalHistorySync.Stage.READING_EXPORT -> context.getString(R.string.import_history_export_reading)
                                                ExternalHistorySync.Stage.IMPORTING -> context.getString(R.string.import_history_running, 0, 0)
                                            }
                                        }
                                    },
                                ).fold(
                                    onSuccess = { result ->
                                        lbHistoryStatus = if (result.plays == 0) {
                                            context.getString(R.string.import_history_empty)
                                        } else {
                                            context.getString(R.string.import_history_done, result.plays, result.months)
                                        }
                                    },
                                    onFailure = {
                                        lbHistoryStatus = context.getString(
                                            R.string.import_history_failed,
                                            it.message ?: context.getString(R.string.unknown_error),
                                        )
                                    },
                                )
                            }
                        },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.Heart,
                        title = stringResource(R.string.sync_loved_title) + " · ListenBrainz",
                        subtitle = lbLovedStatus ?: stringResource(R.string.sync_loved_subtitle, "ListenBrainz"),
                        onClick = {
                            lbLovedStatus = context.getString(R.string.sync_loved_running, 0, 0)
                            scope.launch {
                                LovedSync.pushToListenBrainz(context) { done, total ->
                                    scope.launch {
                                        lbLovedStatus = context.getString(R.string.sync_loved_running, done, total)
                                    }
                                }.fold(
                                    onSuccess = { result ->
                                        lbLovedStatus = context.getString(
                                            R.string.sync_loved_done,
                                            result.pushed,
                                            result.skipped,
                                            result.failed,
                                        )
                                    },
                                    onFailure = {
                                        lbLovedStatus = context.getString(
                                            R.string.sync_loved_failed,
                                            it.message ?: context.getString(R.string.unknown_error),
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
                RowDivider()
                SettingsRow(
                    icon = SfIcons.History,
                    title = "Last.fm",
                    subtitle = if (lastfmSessionKey.isNotBlank()) {
                        stringResource(R.string.signed_in_as, lastfmUsername)
                    } else {
                        stringResource(R.string.tap_to_sign_in)
                    },
                    trailing = {
                        IosSwitch(
                            checked = lastfmEnabled,
                            onCheckedChange = { checked ->
                                if (checked && lastfmSessionKey.isBlank()) {
                                    onOpenLastfmLogin()
                                } else {
                                    AppSettings.setLastfmEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = {
                        if (lastfmSessionKey.isNotBlank()) {
                            AppSettings.setLastfmSessionKey("")
                            AppSettings.setLastfmUsername("")
                            AppSettings.setLastfmEnabled(false)
                            AppSettings.setLastfmScrobbleEnabled(false)
                            AppSettings.setLastfmNowPlaying(false)
                        } else {
                            onOpenLastfmLogin()
                        }
                    },
                )
                if (lastfmEnabled && lastfmSessionKey.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_tracks),
                        subtitle = stringResource(R.string.scrobble_tracks_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmScrobbleEnabled,
                                onCheckedChange = AppSettings::setLastfmScrobbleEnabled,
                            )
                        },
                        onClick = { AppSettings.setLastfmScrobbleEnabled(!lastfmScrobbleEnabled) },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmPrimaryArtistOnly,
                                onCheckedChange = AppSettings::setLastfmPrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setLastfmPrimaryArtistOnly(!lastfmPrimaryArtistOnly) },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.now_playing),
                        subtitle = stringResource(R.string.lastfm_now_playing_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmNowPlayingEnabled,
                                onCheckedChange = AppSettings::setLastfmNowPlaying,
                            )
                        },
                        onClick = { AppSettings.setLastfmNowPlaying(!lastfmNowPlayingEnabled) },
                    )
                }
                if (lastfmUsername.isNotBlank() && LastFM.currentConfig().apiKey.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.History,
                        title = stringResource(R.string.import_history_title) + " · Last.fm",
                        subtitle = lastfmHistoryStatus ?: stringResource(R.string.import_history_subtitle),
                        onClick = {
                            lastfmHistoryStatus = context.getString(R.string.import_history_running, 0, 0)
                            scope.launch {
                                ExternalHistorySync.importLastFm(context) { done, total ->
                                    scope.launch {
                                        lastfmHistoryStatus = context.getString(R.string.import_history_running, done, total)
                                    }
                                }.fold(
                                    onSuccess = { result ->
                                        lastfmHistoryStatus = if (result.plays == 0) {
                                            context.getString(R.string.import_history_empty)
                                        } else {
                                            context.getString(R.string.import_history_done, result.plays, result.months)
                                        }
                                    },
                                    onFailure = {
                                        lastfmHistoryStatus = context.getString(
                                            R.string.import_history_failed,
                                            it.message ?: context.getString(R.string.unknown_error),
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
                if (lastfmSessionKey.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.Heart,
                        title = stringResource(R.string.sync_loved_title) + " · Last.fm",
                        subtitle = lastfmLovedStatus ?: stringResource(R.string.sync_loved_subtitle, "Last.fm"),
                        onClick = {
                            lastfmLovedStatus = context.getString(R.string.sync_loved_running, 0, 0)
                            scope.launch {
                                LovedSync.pushToLastFm(context) { done, total ->
                                    scope.launch {
                                        lastfmLovedStatus = context.getString(R.string.sync_loved_running, done, total)
                                    }
                                }.fold(
                                    onSuccess = { result ->
                                        lastfmLovedStatus = context.getString(
                                            R.string.sync_loved_done,
                                            result.pushed,
                                            result.skipped,
                                            result.failed,
                                        )
                                    },
                                    onFailure = {
                                        lastfmLovedStatus = context.getString(
                                            R.string.sync_loved_failed,
                                            it.message ?: context.getString(R.string.unknown_error),
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
                RowDivider()
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = stringResource(R.string.resonance),
                    subtitle = if (resonanceConfigured) {
                        stringResource(R.string.signed_in_as, resonanceUsername)
                    } else {
                        stringResource(R.string.resonance_enter_details)
                    },
                    trailing = {
                        IosSwitch(
                            checked = resonanceEnabled,
                            onCheckedChange = { checked ->
                                if (checked && !resonanceConfigured) {
                                    onOpenResonanceLogin()
                                } else {
                                    AppSettings.setResonanceEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = {
                        if (resonanceConfigured) {
                            AppSettings.clearResonance()
                        } else {
                            onOpenResonanceLogin()
                        }
                    },
                )
                if (resonanceEnabled && resonanceConfigured) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = resonancePrimaryArtistOnly,
                                onCheckedChange = AppSettings::setResonancePrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setResonancePrimaryArtistOnly(!resonancePrimaryArtistOnly) },
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.resonance_threshold),
                        subtitle = stringResource(R.string.resonance_threshold_subtitle),
                        value = "$resonanceThresholdPercent%",
                        sliderValue = resonanceThresholdPercent.toFloat(),
                        onSliderValue = { AppSettings.setResonanceThresholdPercent(it.roundToInt()) },
                        valueRange = 10f..100f,
                        steps = 17,
                    )
                }
            }

            if (lastfmEnabled && lastfmSessionKey.isNotBlank()) {
                SettingsGroup(header = stringResource(R.string.scrobble_timing)) {
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.min_song_duration),
                        subtitle = stringResource(R.string.min_song_duration_subtitle),
                        value = "${scrobbleMinDuration}s",
                        sliderValue = scrobbleMinDuration.toFloat(),
                        onSliderValue = { AppSettings.setScrobbleMinDuration(it.roundToInt()) },
                        valueRange = 15f..120f,
                        steps = 20,
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.scrobble_delay),
                        subtitle = stringResource(R.string.scrobble_delay_subtitle),
                        value = "${(scrobbleDelayPercent * 100).roundToInt()}%",
                        sliderValue = scrobbleDelayPercent,
                        onSliderValue = { AppSettings.setScrobbleDelayPercent(it) },
                        valueRange = 0.1f..1.0f,
                        steps = 8,
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.max_delay),
                        subtitle = stringResource(R.string.max_delay_subtitle),
                        value = "${scrobbleDelaySeconds}s",
                        sliderValue = scrobbleDelaySeconds.toFloat(),
                        onSliderValue = { AppSettings.setScrobbleDelaySeconds(it.roundToInt()) },
                        valueRange = 30f..300f,
                        steps = 26,
                    )
                }
            }
        } else {
            // Left in place rather than dropped: a section that simply vanishes
            // reads as a feature that never existed, and this one is coming back.
            // The rows are dimmed and inert via `enabled = false`.
            SettingsGroup(
                header = stringResource(R.string.scrobbling),
                footer = stringResource(R.string.scrobbling_paused_footer),
            ) {
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = "ListenBrainz",
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.History,
                    title = "Last.fm",
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = stringResource(R.string.resonance),
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

/** A hairline across the whole card, for setting a destructive row apart from the rows above it. */
@Composable
private fun FullWidthDivider() {
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
}
