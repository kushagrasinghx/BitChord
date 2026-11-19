package com.music.bitchord

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The home-screen icon choices. Each is an `<activity-alias>` in the manifest
 * carrying the launcher intent filter; exactly one is enabled at a time.
 * Default is Liquid Glass Dark (shipped as LauncherDefault).
 */
enum class AppIcon(val alias: String, val iconRes: Int, val labelRes: Int, val previewRes: Int? = null) {
    LiquidGlassDark("LauncherDefault", R.mipmap.ic_liquid_glass_dark, R.string.app_icon_default, R.mipmap.ic_liquid_glass_dark_foreground),
    Classic("LauncherClassic", R.mipmap.ic_classic_launcher, R.string.app_icon_classic, R.mipmap.ic_classic_launcher),
    LiquidGlass("LauncherGlassLight", R.mipmap.ic_liquid_glass, R.string.app_icon_liquid_glass, R.mipmap.ic_liquid_glass_foreground),
    LiquidGlassClear("LauncherGlassClear", R.mipmap.ic_liquid_glass_clear, R.string.app_icon_liquid_glass_clear, R.mipmap.ic_liquid_glass_clear_foreground),
    LiquidGlassClean("LauncherGlassClearDark", R.mipmap.ic_liquid_glass_clear_dark, R.string.app_icon_liquid_glass_clean, R.mipmap.ic_liquid_glass_clear_dark_foreground);

    private fun component(context: Context) =
        ComponentName(context.packageName, "com.music.bitchord.$alias")

    companion object {
        fun current(context: Context): AppIcon {
            val pm = context.packageManager
            val nonDefault = entries.filter { it != LiquidGlassDark }.firstOrNull {
                try {
                    pm.getComponentEnabledSetting(it.component(context)) ==
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } catch (_: Exception) {
                    false
                }
            }
            if (nonDefault != null) return nonDefault

            return LiquidGlassDark
        }

        /** Enables [icon] before disabling the rest safely without restarting or killing the running task. */
        fun apply(context: Context, icon: AppIcon) {
            val pm = context.packageManager
            if (current(context) == icon) return

            pm.setComponentEnabledSetting(
                icon.component(context),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )

            val allAliases = listOf(
                "LauncherDefault",
                "LauncherClassic",
                "LauncherGlassLight",
                "LauncherGlassDark",
                "LauncherGlassClear",
                "LauncherGlassClearDark",
                "LauncherSamsungGlass",
                "LauncherSamsungGlassDark",
                "LauncherPixelGlass",
                "LauncherPixelGlassDark",
            )
            allAliases.filter { it != icon.alias }.forEach { alias ->
                try {
                    val comp = ComponentName(context.packageName, "com.music.bitchord.$alias")
                    val state = pm.getComponentEnabledSetting(comp)
                    if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                        (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && alias != "LauncherDefault")
                    ) {
                        pm.setComponentEnabledSetting(
                            comp,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                } catch (_: Exception) {}
            }
        }
    }
}
