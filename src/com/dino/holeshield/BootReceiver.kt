package com.dino.holeshield

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Resumes protection after a reboot, and after this app is updated, when the
 * user asked for it.
 *
 * Two things this TV does make that unreliable without help (VU/Hisense
 * Android 11, 2026-10-29):
 * - it queues BOOT_COMPLETED receivers behind its own boot work
 *   (HiActivityManagerService), so the start here can land ~50 s after
 *   power-on or be refused outright on a busy boot;
 * - updating the app kills its process and leaves the VPN down until someone
 *   opens the app.
 *
 * So: try now, and on a boot that did not take, try once more a little later.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        /** Second attempt at a boot whose first start was refused or killed; DnsVpnService.running tells. */
        private const val ACTION_RETRY = "com.dino.holeshield.BOOT_RETRY"
        private const val RETRY_MS = 60_000L
        private const val RETRY_REQUEST = 1

        private fun scheduleRetry(context: Context?) {
            if (context == null) return
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val retry = PendingIntent.getBroadcast(
                context, RETRY_REQUEST,
                Intent(context, BootReceiver::class.java).setAction(ACTION_RETRY),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                // Inexact on purpose: no SCHEDULE_EXACT_ALARM needed, and a minute either way is fine here.
                am.set(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + RETRY_MS, retry,
                )
            } catch (ignored: Exception) {
            }
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action
        val boot = Intent.ACTION_BOOT_COMPLETED == action
        val p = Prefs.load(context!!)
        if (!p.protectionWanted || !p.startOnBoot) return
        if (DnsVpnService.running) return

        try {
            context!!.startForegroundService(Intent(context, DnsVpnService::class.java))
        } catch (ignored: Exception) {
            // Refused on some firmware; the alarm below is the second try.
        }
        // The first start can be refused, or killed while the TV is still booting: a boot gets one more go.
        // A package replacement is already the retry after an update, so it never schedules one.
        if (boot) scheduleRetry(context)
    }
}
