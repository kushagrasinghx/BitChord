package com.music.bitchord.ui.lockscreen

import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

/**
 * What the phone has to allow before the lock screen player can stand over the
 * keyguard, and where each of those switches lives.
 *
 * Two things, both outside the app's own say:
 *
 * - **Display over other apps.** The player is an activity started by the
 *   playback service the moment the screen goes off — a start from the
 *   background, which Android 10 and later refuse unless the app holds this
 *   access. It is the documented exemption, and the one a music app can ask
 *   for; a full-screen-intent notification is reserved for calls and alarms.
 * - **MIUI / HyperOS's own two switches**, "Show on lock screen" and "Display
 *   pop-up windows while running in the background". Off for every app until
 *   someone turns them on, and while they are off `setShowWhenLocked` and a
 *   background start both quietly do nothing.
 */
internal object LockScreenAccess {

    /** MIUI's private app-op behind "Show on lock screen". */
    private const val MIUI_OP_SHOW_WHEN_LOCKED = 10020

    /** MIUI's private app-op behind "Display pop-up windows while running in the background". */
    private const val MIUI_OP_BACKGROUND_START = 10021

    /** Whether every switch the player needs is on. */
    fun granted(context: Context): Boolean = canDrawOverlays(context) && miuiAllows(context)

    fun canDrawOverlays(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)

    /** Opens the page for the first switch still off, so each tap moves one step along. */
    fun openNextMissing(context: Context) {
        when {
            !canDrawOverlays(context) -> open(
                context,
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null)),
            )
            !miuiAllows(context) -> openMiuiPermissions(context)
        }
    }

    private val isMiui: Boolean by lazy {
        val maker = Build.MANUFACTURER.lowercase()
        maker == "xiaomi" || maker == "redmi" || maker == "poco" || !systemProperty("ro.miui.ui.version.name").isNullOrBlank()
    }

    private fun miuiAllows(context: Context): Boolean =
        !isMiui || (miuiOpAllowed(context, MIUI_OP_SHOW_WHEN_LOCKED) && miuiOpAllowed(context, MIUI_OP_BACKGROUND_START))

    private fun miuiOpAllowed(context: Context, op: Int): Boolean = try {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val check = AppOpsManager::class.java.getMethod(
            "checkOpNoThrow",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
        )
        check.invoke(ops, op, Process.myUid(), context.packageName) as Int == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        // A ROM that hides the op cannot be read. Assume it allows rather than
        // leave a switch in Settings that nothing can ever satisfy.
        true
    }

    /** MIUI's own permission editor if it can be found, the app's info page otherwise. */
    private fun openMiuiPermissions(context: Context) {
        val pkg = context.packageName
        val editors = listOf(
            "com.miui.permcenter.permissions.PermissionsEditorActivity",
            "com.miui.permcenter.permissions.AppPermissionsEditorActivity",
        ).map { page ->
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName("com.miui.securitycenter", page)
                .putExtra("extra_pkgname", pkg)
        }
        val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        for (intent in editors + appInfo) {
            if (open(context, intent)) return
        }
    }

    private fun open(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun systemProperty(name: String): String? = runCatching {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, name) as? String
    }.getOrNull()
}
