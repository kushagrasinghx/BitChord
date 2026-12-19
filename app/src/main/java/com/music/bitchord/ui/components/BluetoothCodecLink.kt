package com.music.bitchord.ui.components

import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.playback.audio.LosslessOutput

/** Ask only on a tap, and only for the connected headset whose codec query failed. */
@Suppress("DEPRECATION") // The Handler overload and onDeviceFound also work before API 33.
@Composable
internal fun BluetoothCodecLink(modifier: Modifier = Modifier, offerNearbyPermission: Boolean = false) {
    val candidate by LosslessOutput.associationAddress.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Sources already has a Nearby devices request. The pipeline can be
    // opened before either Sources or the output picker has ever been used.
    if (offerNearbyPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && candidate == null) {
        val permission = android.Manifest.permission.BLUETOOTH_CONNECT
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                if (it) LosslessOutput.refresh()
            }
            TextButton(onClick = { ask.launch(permission) }) {
                Text(stringResource(R.string.lossless_output_permission))
            }
            return
        }
    }
    val address = candidate ?: return
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) return
    val manager = context.getSystemService(CompanionDeviceManager::class.java) ?: return
    var pending by remember(address) { mutableStateOf(false) }
    var failed by remember(address) { mutableStateOf(false) }
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        pending = false
        if (it.resultCode == Activity.RESULT_OK) LosslessOutput.refresh()
        failed = it.resultCode != Activity.RESULT_OK
    }
    val linked = remember(address, pending) {
        runCatching { address in manager.associations }.getOrDefault(false)
    }
    Column(modifier) {
        if (!linked) {
            TextButton(enabled = !pending, onClick = {
                pending = true
                failed = false
                val request = AssociationRequest.Builder()
                    .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build())
                    .setSingleDevice(true)
                    .build()
                val callback = object : CompanionDeviceManager.Callback() {
                    override fun onAssociationCreated(associationInfo: AssociationInfo) {
                        // Android may approve an association without a chooser.
                        pending = false
                        LosslessOutput.refresh()
                    }

                    override fun onDeviceFound(chooserLauncher: IntentSender) {
                        if (LosslessOutput.associationAddress.value != address) return
                        runCatching { confirm.launch(IntentSenderRequest.Builder(chooserLauncher).build()) }
                            .onFailure { onFailure(null) }
                    }

                    override fun onFailure(error: CharSequence?) {
                        pending = false
                        failed = true
                    }
                }
                runCatching { manager.associate(request, callback, Handler(Looper.getMainLooper())) }
                    .onFailure { callback.onFailure(null) }
            }) {
                Text(stringResource(R.string.bt_codec_associate))
            }
        }
        Text(
            stringResource(if (failed || linked) R.string.bt_codec_unavailable else R.string.bt_codec_associate_detail),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
