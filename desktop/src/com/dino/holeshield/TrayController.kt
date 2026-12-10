package com.dino.holeshield

import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon

/** Menu-bar / notification-area controls. */
class TrayController(private val app: DesktopApp) {

    private var trayIcon: TrayIcon? = null
    private var status: MenuItem? = null
    private var startStop: MenuItem? = null
    private var pause5: MenuItem? = null
    private var pause30: MenuItem? = null
    private var resume: MenuItem? = null
    private var update: MenuItem? = null

    init {
        install()
    }

    private fun install() {
        if (!SystemTray.isSupported()) return
        val menu = PopupMenu()

        val open = MenuItem("Open dashboard")
        open.addActionListener { app.openDashboard() }
        menu.add(open)

        val show = MenuItem("Show control panel")
        show.addActionListener { app.showWindow() }
        menu.add(show)

        menu.addSeparator()
        val statusItem = MenuItem("DNS starting…")
        statusItem.isEnabled = false
        status = statusItem
        menu.add(statusItem)

        val startStopItem = MenuItem("Start DNS")
        startStopItem.addActionListener { app.toggleDns() }
        startStop = startStopItem
        menu.add(startStopItem)

        val pause5Item = MenuItem("Pause 5 minutes")
        pause5Item.addActionListener { app.pause(5 * 60) }
        pause5 = pause5Item
        menu.add(pause5Item)

        val pause30Item = MenuItem("Pause 30 minutes")
        pause30Item.addActionListener { app.pause(30 * 60) }
        pause30 = pause30Item
        menu.add(pause30Item)

        val resumeItem = MenuItem("Resume blocking")
        resumeItem.addActionListener { app.resume() }
        resume = resumeItem
        menu.add(resumeItem)

        menu.addSeparator()
        val updateItem = MenuItem("Update blocklists")
        updateItem.addActionListener { app.updateLists() }
        update = updateItem
        menu.add(updateItem)

        menu.addSeparator()
        val quit = MenuItem("Quit Hole Shield")
        quit.addActionListener { app.shutdown() }
        menu.add(quit)

        val icon = TrayIcon(
            Icons.image("shield-fill", 22, Theme.get().accent),
            "Hole Shield", menu,
        )
        trayIcon = icon
        icon.setImageAutoSize(true)
        icon.addActionListener { app.showWindow() }
        try {
            SystemTray.getSystemTray().add(icon)
        } catch (e: Exception) {
            trayIcon = null
        }
        update()
    }

    fun update() {
        val icon = trayIcon ?: return
        val statusItem = status ?: return
        val startStopItem = startStop ?: return
        val pause5Item = pause5 ?: return
        val pause30Item = pause30 ?: return
        val resumeItem = resume ?: return
        val updateItem = update ?: return
        if (app.isCompanion()) {
            val connected = app.companionConnected()
            val blocking = app.isBlocking()
            statusItem.label = if (connected) {
                "Companion · ${app.bindSummary()}"
            } else {
                "Companion offline"
            }
            startStopItem.label = if (blocking) "Pause blocking" else "Resume blocking"
            startStopItem.isEnabled = connected
            pause5Item.isEnabled = connected && blocking
            pause30Item.isEnabled = connected && blocking
            resumeItem.isEnabled = connected && !blocking
            updateItem.isEnabled = connected && !app.isUpdating()
            icon.toolTip = "Hole Shield Companion · " + (if (connected) {
                if (blocking) "connected" else "paused"
            } else {
                "offline"
            })
            return
        }
        val running = app.isDnsRunning()
        val blocking = app.isBlocking()
        statusItem.label = if (running) {
            "DNS on port ${app.dnsPort()}"
        } else {
            "DNS stopped" + (if (app.dnsError().isEmpty()) "" else " · ${app.dnsError()}")
        }
        startStopItem.label = if (running) "Stop DNS" else "Start DNS"
        pause5Item.isEnabled = blocking
        pause30Item.isEnabled = blocking
        resumeItem.isEnabled = !blocking
        updateItem.isEnabled = !app.isUpdating()
        icon.toolTip = "Hole Shield · " + (if (blocking) "blocking" else "paused") +
            " · ${app.blockedToday()} blocked"
    }

    fun showMessage(title: String, text: String) {
        val icon = trayIcon ?: return
        try {
            icon.displayMessage(title, text, TrayIcon.MessageType.INFO)
        } catch (ignored: Exception) {
        }
    }
}
