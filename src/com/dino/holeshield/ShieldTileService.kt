package com.dino.holeshield

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile that mirrors the protection state. */
class ShieldTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        val prefs = Prefs.load(this)
        if (DnsVpnService.running && !prefs.blockingActive()) {
            val service = Intent(this, DnsVpnService::class.java)
            service.setAction(DnsVpnService.ACTION_RESUME)
            startService(service)
        } else if (DnsVpnService.running) {
            val service = Intent(this, DnsVpnService::class.java)
            service.setAction(DnsVpnService.ACTION_STOP)
            startService(service)
        } else if (VpnService.prepare(this) != null) {
            val open = Intent(this, MainActivity::class.java)
                .putExtra("start_protection", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivityAndCollapse(open)
        } else {
            prefs.protectionWanted = true
            prefs.save(this)
            startForegroundService(Intent(this, DnsVpnService::class.java))
        }
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        if (DnsVpnService.running) {
            val prefs = Prefs.load(this)
            tile.state = if (prefs.blockingActive()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = if (prefs.blockingActive()) "Hole Shield" else "Hole Shield paused"
        } else if (DnsVpnService.starting) {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.label = "Hole Shield starting"
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = "Hole Shield off"
        }
        tile.updateTile()
    }
}
