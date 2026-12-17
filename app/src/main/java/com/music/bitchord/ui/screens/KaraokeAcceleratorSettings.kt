package com.music.bitchord.ui.screens

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.karaoke.*
import com.music.bitchord.ui.icons.SfIcons

@Composable
private fun MdxMode.label() = if (this == MdxMode.AUTO) stringResource(R.string.karaoke_auto) else name.replace('_', ' ')

@Composable
private fun MdxUiState.summary(): String {
    val running = testingMode
    return when {
        stopping -> stringResource(R.string.karaoke_stopping)
        testing && running == null -> stringResource(R.string.karaoke_loading_model)
        testing && running != null -> stringResource(
            if (pass == 0) R.string.karaoke_warmup else R.string.karaoke_measuring,
            running.label(), pass,
        )
        failed -> stringResource(R.string.karaoke_bench_error)
        fallback != null -> stringResource(R.string.karaoke_fallback, fallback.label())
        interrupted != null -> stringResource(R.string.karaoke_interrupted, interrupted.label())
        choice == MdxMode.AUTO && calibrated -> stringResource(R.string.karaoke_auto_best, selected.label())
        choice == MdxMode.AUTO -> stringResource(R.string.karaoke_auto_first)
        else -> choice.label()
    }
}

@Composable
internal fun KaraokeAcceleratorRow(onOpen: () -> Unit) {
    val state by KaraokeAcceleration.state.collectAsStateWithLifecycle()
    SettingsRow(
        icon = SfIcons.Tune,
        title = stringResource(R.string.karaoke_accelerator),
        subtitle = state.summary(),
        onClick = onOpen,
    )
}

@Composable
internal fun KaraokeAcceleratorSettings() {
    val state by KaraokeAcceleration.state.collectAsStateWithLifecycle()
    val playing by AppSettings.karaokeEnabled.collectAsStateWithLifecycle()
    ChoiceGroup(
        options = MdxMode.entries,
        selected = state.choice,
        label = { it.label() },
        detail = { mode ->
            when (mode) {
                MdxMode.AUTO -> if (state.calibrated) stringResource(R.string.karaoke_auto_best, fastest(state.scores).label())
                    else stringResource(R.string.karaoke_auto_first)
                MdxMode.GPU_FP16 -> stringResource(R.string.karaoke_fp16_detail)
                MdxMode.GPU -> stringResource(R.string.karaoke_gpu_detail)
                MdxMode.NNAPI -> stringResource(R.string.karaoke_nnapi_detail)
                MdxMode.CPU -> stringResource(R.string.karaoke_cpu_detail)
            }
        },
        enabled = { mode -> !state.testing &&
            (mode != MdxMode.GPU_FP16 || (state.scores[mode] ?: 0L) > 0L) },
        footer = stringResource(R.string.karaoke_mode_note),
        onSelect = KaraokeAcceleration::select,
    )
    SettingsGroup(
        header = stringResource(R.string.karaoke_bench),
        footer = stringResource(R.string.karaoke_bench_note),
    ) {
        SettingsRow(
            icon = SfIcons.Clock,
            title = stringResource(when {
                state.testing -> R.string.karaoke_cancel_test
                state.calibrated -> R.string.karaoke_repeat_test
                else -> R.string.karaoke_start_test
            }),
            subtitle = when {
                state.testing || state.failed || state.fallback != null || state.interrupted != null -> state.summary()
                playing -> stringResource(R.string.karaoke_stop_first)
                !KaraokeDevice.mayRun -> stringResource(R.string.karaoke_setting_unsupported)
                state.calibrated -> stringResource(R.string.karaoke_best, fastest(state.scores).label())
                else -> stringResource(R.string.karaoke_bench_intro)
            },
            enabled = !state.stopping && (state.testing || (!playing && KaraokeDevice.mayRun)),
            trailing = { if (state.testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) },
            onClick = { if (state.testing) KaraokeAcceleration.cancelTest() else KaraokeAcceleration.startTest() },
        )
        for (mode in MdxMode.testOrder) {
            RowDivider()
            val ms = state.scores[mode]
            SettingsRow(
                title = mode.label(),
                subtitle = if (ms != null && ms > 0) stringResource(
                    if (ms < 5000) R.string.karaoke_realtime else R.string.karaoke_slower
                ) else null,
                trailing = {
                    androidx.compose.material3.Text(
                        text = when (ms) {
                            null -> if (state.testingMode == mode) "…" else "—"
                            UNAVAILABLE -> stringResource(R.string.karaoke_unavailable)
                            INVALID_AUDIO -> stringResource(R.string.karaoke_bad_audio)
                            else -> stringResource(R.string.karaoke_timing, ms / 1000.0, 5000.0 / ms)
                        },
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    )
                },
            )
        }
    }
}
