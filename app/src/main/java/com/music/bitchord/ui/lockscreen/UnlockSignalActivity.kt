package com.music.bitchord.ui.lockscreen

import android.app.Activity
import android.app.KeyguardManager

/**
 * Tells the lock screen player that the phone has been unlocked, on phones that
 * don't (see [LockScreenController.needsUnlockSignal]).
 *
 * It is empty, see-through, and waits underneath the player. Unlike the player
 * it isn't allowed over the keyguard, so the system holds it back while the
 * phone is locked and starts it the moment the keyguard goes, by fingerprint,
 * face or PIN. Being started is the signal.
 */
class UnlockSignalActivity : Activity() {

    override fun onStart() {
        super.onStart()
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked == true) return
        LockScreenController.onUserPresent()
        LockScreenController.closePlayer?.invoke()
        finish()
    }
}
