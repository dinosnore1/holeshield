package com.dino.holeshield

import java.awt.Font
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.ButtonGroup
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JRadioButtonMenuItem
import javax.swing.KeyStroke

/**
 * Native menu bar with the same controls as the tray menu. macOS places it in
 * the screen menu bar; Windows and Linux show it above the window content.
 * Accelerators use the platform shortcut key, so every command is reachable
 * from the keyboard.
 */
internal class AppMenu(
    private val app: DesktopApp,
    private val panel: ControlPanel,
) {

    private val bar = JMenuBar()
    private val pageItems: MutableMap<String, JRadioButtonMenuItem> = LinkedHashMap()

    private val startStop: JMenuItem
    private val pause5: JMenuItem
    private val pause30: JMenuItem
    private val resume: JMenuItem
    private val update: JMenuItem
    private val flush: JMenuItem
    private val reconnect: JMenuItem

    init {
        bar.isOpaque = true
        bar.border = javax.swing.BorderFactory.createMatteBorder(
            0, 0, 1, 0, Theme.get().border,
        )

        startStop = item("Start DNS", KeyEvent.VK_D) { app.toggleDns() }
        pause5 = item("Pause for 5 minutes", 0) { app.pause(5 * 60) }
        pause30 = item("Pause for 30 minutes", 0) { app.pause(30 * 60) }
        resume = item("Resume blocking", 0) { app.resume() }
        update = item("Update blocklists", KeyEvent.VK_U) { app.updateLists() }
        flush = item("Flush DNS cache", KeyEvent.VK_R, true) { app.flushCache() }
        reconnect = item("Reconnect to companion", 0) { app.reconnectCompanion() }

        bar.add(fileMenu())
        bar.add(viewMenu())
        bar.add(controlsMenu())
        bar.add(helpMenu())
        update()
    }

    fun component(): JMenuBar = bar

    // ------------------------------------------------------------------- menus

    private fun fileMenu(): JMenu {
        val menu = menu("File")
        menu.add(item("Show control panel", KeyEvent.VK_0) { app.showWindow() })
        menu.add(item("Open web dashboard", KeyEvent.VK_O) { app.openDashboard() })
        menu.add(item("Open data folder", KeyEvent.VK_O, true) { app.openDataFolder() })
        menu.addSeparator()
        menu.add(item("Close window", KeyEvent.VK_W) { panel.hideWindow() })
        menu.add(item("Quit " + DesktopApp.NAME, KeyEvent.VK_Q) { app.shutdown() })
        return menu
    }

    private fun viewMenu(): JMenu {
        val menu = menu("View")
        val group = ButtonGroup()
        var index = 1
        for (name in panel.pageNames()) {
            val page = JRadioButtonMenuItem(name)
            page.accelerator = shortcut(KeyEvent.VK_0 + index)
            page.addActionListener { panel.openPage(name) }
            group.add(page)
            menu.add(page)
            pageItems[name] = page
            index++
        }
        menu.addSeparator()
        menu.add(item("Refresh now", KeyEvent.VK_R) {
            panel.refreshCurrentPageNow()
            app.setStatus("Refreshed.")
        })
        return menu
    }

    private fun controlsMenu(): JMenu {
        val menu = menu("Controls")
        menu.add(startStop)
        menu.addSeparator()
        menu.add(pause5)
        menu.add(pause30)
        menu.add(resume)
        menu.addSeparator()
        menu.add(update)
        menu.add(flush)
        menu.add(reconnect)
        if (!app.isCompanion()) {
            menu.addSeparator()
            menu.add(item("Restart with administrator rights", 0) { app.restartAsAdmin() })
        }
        return menu
    }

    private fun helpMenu(): JMenu {
        val menu = menu("Help")
        menu.add(
            item("Documentation", 0) {
                AppDirs.browse("https://dinosnore1.github.io/holeshield/")
            },
        )
        menu.add(item("Check for updates…", 0) { app.checkForUpdates() })
        menu.addSeparator()
        menu.add(item("About " + DesktopApp.NAME, 0) { showAbout() })
        return menu
    }

    private fun showAbout() {
        panel.openPage("About")
    }

    // ------------------------------------------------------------------ state

    /** Mirrors the resolver state so menu labels and enablement stay truthful. */
    fun update() {
        val companion = app.isCompanion()
        val connected = !companion || app.companionConnected()
        val blocking = app.isBlocking()
        val applying = app.isApplying()

        if (companion) {
            startStop.text = if (blocking) "Pause blocking" else "Resume blocking"
            startStop.isEnabled = connected && !applying
            pause5.isEnabled = connected && blocking
            pause30.isEnabled = connected && blocking
            // The first item already resumes blocking in companion mode.
            resume.isVisible = false
            reconnect.isEnabled = true
        } else {
            val running = app.isDnsRunning()
            startStop.text = if (running) "Stop DNS" else "Start DNS"
            startStop.isEnabled = !applying
            pause5.isEnabled = running && blocking
            pause30.isEnabled = running && blocking
            resume.isVisible = true
            resume.isEnabled = running && !blocking
            reconnect.isEnabled = false
        }
        update.isEnabled = connected && !app.isUpdating()
        flush.isEnabled = connected
        syncPage(panel.currentPageName())
    }

    /** Selects the menu entry for a page without firing its action. */
    fun syncPage(name: String?) {
        val page = pageItems[name] ?: return
        if (!page.isSelected) page.isSelected = true
    }

    // ---------------------------------------------------------------- helpers

    private fun menu(text: String): JMenu {
        val menu = JMenu(text)
        menu.font = Theme.font(12.5f, Font.PLAIN)
        return menu
    }

    private fun item(text: String, key: Int, action: Runnable): JMenuItem =
        item(text, key, false, action)

    private fun item(text: String, key: Int, shift: Boolean, action: Runnable): JMenuItem {
        val item = JMenuItem(text)
        if (key != 0) {
            item.accelerator = if (shift) {
                KeyStroke.getKeyStroke(key, shortcutMask() or InputEvent.SHIFT_DOWN_MASK)
            } else {
                shortcut(key)
            }
        }
        item.addActionListener { action.run() }
        return item
    }

    private fun shortcut(key: Int): KeyStroke = KeyStroke.getKeyStroke(key, shortcutMask())

    private fun shortcutMask(): Int =
        Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()
}
