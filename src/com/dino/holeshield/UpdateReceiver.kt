package com.dino.holeshield

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives the install result from PackageInstaller for the in-app updater. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent != null && UpdateEngine.ACTION_STATUS == intent.action) {
            UpdateEngine.onInstallStatus(context, intent)
        }
    }
}
