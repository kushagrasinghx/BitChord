package com.music.bitchord.ui.lockscreen

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color as AndroidColor
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.theme.BitChordTheme

/**
 * The lock screen player's window: drawn over the keyguard
 * (`showWhenLocked`), never in place of it.
 *
 * Its own task, out of Recents, and never a way into the rest of the app: the
 * library stays behind the lock. It closes itself the moment the phone is
 * unlocked by any route — the swipe, a fingerprint, a face — and Back puts the
 * system lock screen back on top for the rest of this lock.
 */
class LockScreenActivity : ComponentActivity() {

    /** Bumped when an unlock that was asked for is called off, so the player settles back down. */
    private var unlockCancels by mutableIntStateOf(0)

    /** The keyguard has been asked to step aside and hasn't answered yet; its answer closes the player. */
    private var unlockRequested = false

    private val onUnlockSignal: () -> Unit = { if (!unlockRequested) finishQuietly() }

    private var torchOn by mutableStateOf(false)
    private var torchCamera: String? = null
    private val cameraManager by lazy { getSystemService(CAMERA_SERVICE) as? CameraManager }
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCamera) torchOn = enabled
        }
    }

    private var receiverRegistered = false
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                LockScreenController.onUserPresent()
                finishQuietly()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        window.setBackgroundDrawableResource(android.R.color.black)
        // The player draws its own home indicator, as the lock screen it is
        // modelled on does; the system's bar comes back with an edge swipe.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }

        // Already unlocked by the time it got here (a lock that waits a few
        // seconds, or a fast fingerprint): nothing to stand over.
        if (!keyguardLocked()) {
            finishQuietly()
            return
        }

        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
        if (LockScreenController.needsUnlockSignal && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // An activity under an opaque one is never started. The player
            // still paints the whole screen, so nothing shows through.
            setTranslucent(true)
            LockScreenController.closePlayer = onUnlockSignal
        }
        torchCamera = findTorchCamera()
        if (torchCamera != null) {
            cameraManager?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
        }

        setContent {
            val appFont by AppSettings.appFont.collectAsStateWithLifecycle()
            val enabled by AppSettings.lockScreenPlayer.collectAsStateWithLifecycle()
            val keepAwake by AppSettings.lockScreenKeepAwake.collectAsStateWithLifecycle()
            val quickActions by AppSettings.lockScreenQuickActions.collectAsStateWithLifecycle()
            LaunchedEffect(enabled) { if (!enabled) finishQuietly() }
            DisposableEffect(keepAwake) {
                if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            BackHandler { dismissToSystemLockScreen() }
            BitChordTheme(darkTheme = true, font = appFont) {
                LockScreenPlayer(
                    unlockCancels = unlockCancels,
                    onUnlock = ::requestUnlock,
                    quickActions = quickActions,
                    torchAvailable = torchCamera != null,
                    torchOn = torchOn,
                    onToggleTorch = ::toggleTorch,
                    onOpenApp = ::openApp,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        LockScreenController.isVisible = true
    }

    override fun onResume() {
        super.onResume()
        if (!keyguardLocked()) finishQuietly()
    }

    override fun onStop() {
        LockScreenController.isVisible = false
        unlockRequested = false
        super.onStop()
    }

    override fun onDestroy() {
        LockScreenController.isVisible = false
        // A newer player may already have put its own in place.
        if (LockScreenController.closePlayer === onUnlockSignal) LockScreenController.closePlayer = null
        if (receiverRegistered) {
            runCatching { unregisterReceiver(unlockReceiver) }
            receiverRegistered = false
        }
        if (torchCamera != null) runCatching { cameraManager?.unregisterTorchCallback(torchCallback) }
        super.onDestroy()
    }

    private fun keyguardLocked(): Boolean =
        (getSystemService(KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    /**
     * The swipe up: asks the keyguard to step aside. A secure lock brings up
     * its own PIN, pattern or biometric prompt; a swipe lock just opens. The
     * player only goes once the keyguard says it has — called off, it settles
     * back into place and stays.
     */
    private fun requestUnlock() = requestUnlock(then = null)

    /**
     * The BitChord button: unlocks as the swipe does, then opens the app.
     * Where the keyguard won't step aside for this window, the app is started
     * anyway — it waits behind the system lock screen until that is unlocked.
     */
    private fun openApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: return
        requestUnlock(then = { runCatching { startActivity(launch) } })
    }

    private fun requestUnlock(then: (() -> Unit)?) {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1 || keyguard == null || !keyguard.isKeyguardLocked) {
            then?.invoke()
            dismissToSystemLockScreen()
            return
        }
        unlockRequested = true
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    LockScreenController.onUserPresent()
                    then?.invoke()
                    finishQuietly()
                }

                override fun onDismissCancelled() {
                    unlockRequested = false
                    unlockCancels++
                }

                override fun onDismissError() {
                    // Some ROMs refuse to dismiss from an activity over the
                    // keyguard at all. Their own lock screen is the way in.
                    then?.invoke()
                    dismissToSystemLockScreen()
                }
            },
        )
    }

    private fun dismissToSystemLockScreen() {
        LockScreenController.dismissedWhileLocked = true
        finishQuietly()
    }

    private fun findTorchCamera(): String? = runCatching {
        val manager = cameraManager ?: return null
        manager.cameraIdList.firstOrNull { id ->
            val traits = manager.getCameraCharacteristics(id)
            traits.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                traits.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    }.getOrNull()

    private fun toggleTorch() {
        val id = torchCamera ?: return
        runCatching { cameraManager?.setTorchMode(id, !torchOn) }
    }

    private fun finishQuietly() {
        if (isFinishing || isDestroyed) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
