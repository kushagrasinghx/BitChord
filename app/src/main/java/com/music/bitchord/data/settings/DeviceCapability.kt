package com.music.azmusic.data.settings

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * Whether this phone is likely to run liquid glass and a cover-following theme smoothly. It
 * decides only what is on the first time the app opens; anyone can switch either on or off
 * in Settings afterwards, and what they choose is kept.
 *
 * The glass needs Android 12 (its shader and blur are not there before), and it redraws
 * behind every button, so a phone that is short on memory or cores spends its smoothness on it.
 */
object DeviceCapability {
    private const val MIN_RAM_GB = 3.3 // a "4 GB" phone reports about 3.6 to 3.9
    private const val MIN_CORES = 6

    fun canHandleEffects(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        if (activityManager.isLowRamDevice) return false
        val memory = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val gigabytes = memory.totalMem / (1024.0 * 1024.0 * 1024.0)
        if (gigabytes < MIN_RAM_GB) return false
        return Runtime.getRuntime().availableProcessors() >= MIN_CORES
    }
}
