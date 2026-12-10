package com.dino.holeshield

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build

/** Small runtime helpers for the shared TV/phone application. */
object Device {

    @JvmStatic
    fun isTv(c: Context?): Boolean {
        if (c == null) return false
        val mode = c.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return mode == Configuration.UI_MODE_TYPE_TELEVISION ||
            c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    @JvmStatic
    fun appName(c: Context?): String = if (isTv(c)) "Hole Shield TV" else "Hole Shield"

    @JvmStatic
    fun clientName(c: Context?): String = if (isTv(c)) "this TV" else "this phone"

    /** Version code from the installed package. */
    @JvmStatic
    fun versionCode(c: Context): Int {
        return try {
            val info = c.packageManager.getPackageInfo(c.packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
        } catch (e: Exception) {
            0
        }
    }

    /** Version name from the installed package, avoiding duplicated strings. */
    @JvmStatic
    fun versionName(c: Context): String {
        return try {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }
}
