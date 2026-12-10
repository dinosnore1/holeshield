package com.dino.holeshield

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews

/** Home-screen widget: status plus pause/resume and open actions. */
class ShieldWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_PAUSE = "com.dino.holeshield.WIDGET_PAUSE"
        const val ACTION_TOGGLE = "com.dino.holeshield.WIDGET_TOGGLE"

        @JvmStatic
        fun updateAll(context: Context?) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val name = ComponentName(context!!, ShieldWidget::class.java)
                val ids = manager.getAppWidgetIds(name)
                for (id in ids) update(context, manager, id)
            } catch (ignored: Exception) {
            }
        }

        private fun update(context: Context, manager: AppWidgetManager, id: Int) {
            val prefs = Prefs.load(context!!)
            val running = DnsVpnService.running
            val blocking = running && prefs.blockingActive()
            val status: String
            val sub: String
            if (running && blocking) {
                status = "Protected"
                sub = "${Stats.todayBlocked()} blocked today"
            } else if (running && prefs.scheduleEnabled && !prefs.scheduleActiveNow()) {
                status = "Outside hours"
                sub = "Blocking resumes at ${Prefs.timeLabel(prefs.scheduleStart)}"
            } else if (running) {
                status = "Paused"
                sub = "Tap Resume to block again"
            } else {
                status = "Protection off"
                sub = "Tap to turn on"
            }

            val views = RemoteViews(context.packageName, R.layout.shield_widget)
            views.setTextViewText(R.id.widgetStatus, status)
            views.setTextViewText(R.id.widgetSub, sub)
            views.setTextViewText(R.id.widgetPause, if (blocking) "Pause 30 min" else "Resume")

            val open = Intent(context, MainActivity::class.java)
            views.setOnClickPendingIntent(
                R.id.widgetOpen,
                PendingIntent.getActivity(
                    context, 11, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            val pause = Intent(context, ShieldWidget::class.java)
                .setAction(if (blocking) ACTION_PAUSE else ACTION_TOGGLE)
            views.setOnClickPendingIntent(
                R.id.widgetPause,
                PendingIntent.getBroadcast(
                    context, 12, pause,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )

            manager.updateAppWidget(id, views)
        }
    }

    override fun onUpdate(context: Context?, manager: AppWidgetManager?, appWidgetIds: IntArray?) {
        updateAll(context)
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        super.onReceive(context, intent)
        val action = intent?.action
        if (ACTION_PAUSE == action) {
            val service = Intent(context, DnsVpnService::class.java)
            service.setAction(DnsVpnService.ACTION_PAUSE_30)
            context!!.startService(service)
        } else if (ACTION_TOGGLE == action) {
            val prefs = Prefs.load(context!!)
            if (DnsVpnService.running && !prefs.blockingActive()) {
                val service = Intent(context, DnsVpnService::class.java)
                service.setAction(DnsVpnService.ACTION_RESUME)
                context!!.startService(service)
            } else if (DnsVpnService.running) {
                val service = Intent(context, DnsVpnService::class.java)
                service.setAction(DnsVpnService.ACTION_STOP)
                context!!.startService(service)
            } else if (VpnService.prepare(context) != null) {
                val open = Intent(context, MainActivity::class.java)
                    .putExtra("start_protection", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context!!.startActivity(open)
            } else {
                prefs.protectionWanted = true
                prefs.save(context)
                context!!.startForegroundService(Intent(context, DnsVpnService::class.java))
            }
        }
        updateAll(context)
    }
}
