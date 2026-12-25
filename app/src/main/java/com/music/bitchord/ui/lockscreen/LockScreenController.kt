package com.music.bitchord.ui.lockscreen

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.music.bitchord.data.settings.AppSettings

/**
 * When the lock screen player comes up, driven by the playback service's
 * screen receiver.
 *
 * Android has no API for replacing the keyguard, so the player is an activity
 * that stands *over* it ([LockScreenActivity], `showWhenLocked`): the system
 * lock screen is still there underneath, still holding the PIN, the pattern and
 * the fingerprint, and swiping the player away hands over to it.
 *
 * Started on screen-off rather than screen-on so the player is already drawn
 * by the time the screen lights up, with no frame of the system lock screen
 * first. Screen-on covers the cases screen-off missed: a keyguard that locks a
 * few seconds after the screen goes dark, or a start the system deferred.
 */
internal object LockScreenController {

    /** The player is on screen. */
    @Volatile
    var isVisible: Boolean = false

    /**
     * The listener swiped the player away to the system lock screen and has
     * not unlocked since. Holds it down for the rest of this lock, so waking
     * the screen again doesn't put back what they just put away.
     */
    @Volatile
    var dismissedWhileLocked: Boolean = false

    /** The lock screen player's lyrics were up when it last closed; they come back up with it. */
    @Volatile
    var lyricsOpen: Boolean = false

    /** Closes the player, while there is one. Set by [LockScreenActivity]. */
    var closePlayer: (() -> Unit)? = null

    /**
     * Whether the player needs [UnlockSignalActivity] to hear about an unlock.
     * Realme UI and ColorOS leave most apps out of `ACTION_USER_PRESENT`, so a
     * fingerprint unlocks the phone and the player stays up over it.
     */
    val needsUnlockSignal: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isOplusMaker(Build.MANUFACTURER)

    internal fun isOplusMaker(manufacturer: String?): Boolean =
        manufacturer?.lowercase() in setOf("realme", "oppo", "oneplus")

    private fun wanted(context: Context): Boolean =
        AppSettings.lockScreenPlayer.value && LockScreenAccess.granted(context)

    fun onScreenOff(context: Context, playing: Boolean) {
        dismissedWhileLocked = false
        if (!playing || !wanted(context) || alreadyUnlocked(context)) return
        launch(context)
    }

    /**
     * The screen-off broadcast can arrive late, after a fingerprint on the
     * power button has already turned the screen back on and unlocked it.
     */
    private fun alreadyUnlocked(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return power?.isInteractive == true && keyguard?.isKeyguardLocked == false
    }

    fun onScreenOn(context: Context, playing: Boolean) {
        if (!playing || dismissedWhileLocked || isVisible || !wanted(context)) return
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked != true) return
        launch(context)
    }

    fun onUserPresent() {
        dismissedWhileLocked = false
    }

    private fun launch(context: Context) {
        val player = Intent(context, LockScreenActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        runCatching {
            if (needsUnlockSignal) {
                val signal = Intent(context, UnlockSignalActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
                // In one call, so no other app's window can land between the
                // two and keep the signal covered.
                context.startActivities(arrayOf(signal, player))
            } else {
                context.startActivity(player)
            }
        }.onFailure { Log.d(TAG, "Lock screen player start refused", it) }
    }

    private const val TAG = "LockScreenPlayer"
}
