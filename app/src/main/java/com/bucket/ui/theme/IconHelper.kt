package com.bucket.ui.theme

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

object IconHelper {
    fun setLauncherIcon(context: Context, mode: String) {
        val pm = context.packageManager
        val pkg = context.packageName
        val dark = ComponentName(pkg, "$pkg.MainActivityDark")
        val light = ComponentName(pkg, "$pkg.MainActivityLight")
        runCatching {
            if (mode == "light") {
                pm.setComponentEnabledSetting(dark, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(light, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            } else {
                pm.setComponentEnabledSetting(dark, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                pm.setComponentEnabledSetting(light, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
        }
    }
}
