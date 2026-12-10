package com.dino.holeshield

import java.awt.Desktop
import java.awt.Frame
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

/** Entry point for the Windows, Linux and macOS build. */
class DesktopApp private constructor(private val prefsState: DesktopPrefs) {

    companion object {
        const val VERSION = "2.3.6"
        const val NAME = "Hole Shield"

        @JvmStatic
        fun main(args: Array<String>) {
            var headless = false
            var minimized = false
            var replace = false
            var openDashboard = false
            var dataDir: File? = null
            var dnsPort: Int? = null
            var webPort: Int? = null
            var initialPage = "Overview"
            var companionTarget: String? = null

            var i = 0
            while (i < args.size) {
                val arg = args[i]
                if (arg == "--headless") headless = true
                else if (arg == "--minimized") minimized = true
                else if (arg == "--replace") replace = true
                else if (arg == "--open-dashboard") openDashboard = true
                else if (arg == "--version") {
                    println("$NAME $VERSION")
                    return
                } else if (arg.startsWith("--data-dir=")) {
                    dataDir = File(arg.substring("--data-dir=".length))
                } else if (arg == "--data-dir" && i + 1 < args.size) {
                    i++
                    dataDir = File(args[i])
                } else if (arg.startsWith("--port=")) {
                    dnsPort = parseInt(arg.substring("--port=".length), 53)
                } else if (arg == "--port" && i + 1 < args.size) {
                    i++
                    dnsPort = parseInt(args[i], 53)
                } else if (arg.startsWith("--page=")) {
                    initialPage = arg.substring("--page=".length)
                } else if (arg == "--page" && i + 1 < args.size) {
                    i++
                    initialPage = args[i]
                } else if (arg.startsWith("--web-port=")) {
                    webPort = parseInt(arg.substring("--web-port=".length), 8080)
                } else if (arg == "--web-port" && i + 1 < args.size) {
                    i++
                    webPort = parseInt(args[i], 8080)
                } else if (arg.startsWith("--companion=")) {
                    companionTarget = arg.substring("--companion=".length).trim()
                } else if (arg == "--companion" && i + 1 < args.size) {
                    i++
                    companionTarget = args[i].trim()
                } else if (arg == "--help" || arg == "-h") {
                    println(usage())
                    return
                }
                i++
            }

            if (dataDir != null) AppDirs.setDataDir(dataDir)
            val prefs = DesktopPrefs(AppDirs.dataDir())
            prefs.load()
            dnsPort?.let { prefs.setInt("dnsPort", it) }
            webPort?.let { prefs.setInt("webPort", it) }
            if (!companionTarget.isNullOrEmpty()) {
                prefs.setBool("companionMode", true)
                prefs.set("companionServer", companionTarget)
                prefs.save()
            }

            if (!replace && !AppDirs.acquireLock()) {
                val url: String
                if (prefs.getBool("companionMode", false)) {
                    url = try {
                        CompanionClient.base(
                            prefs.get("companionServer", ""),
                            prefs.getInt("companionPort", 8080),
                        ) + "/admin/"
                    } catch (e: Exception) {
                        "the configured companion address"
                    }
                } else {
                    url = "http://127.0.0.1:${prefs.getInt("webPort", 8080)}/admin/"
                }
                if (headless) {
                    println("Hole Shield is already running: $url")
                } else {
                    AppDirs.browse(url)
                    println("Hole Shield is already running: $url")
                }
                return
            }

            val app = DesktopApp(prefs)
            app.headlessState = headless
            app.minimizedState = minimized
            app.replaceState = replace
            app.openDashboardAtStart = openDashboard
            app.initialPageState = initialPage
            if (headless) {
                System.setProperty("java.awt.headless", "true")
            } else {
                if (AppDirs.isMac()) {
                    // Must be set before the look and feel loads, otherwise the
                    // menu bar is placed inside the window instead of the screen.
                    System.setProperty("apple.laf.useScreenMenuBar", "true")
                }
                Theme.install()
                Theme.setMode(prefs.get("theme", Theme.MODE_SYSTEM), prefs.get("accent", "default"))
                if (AppDirs.isMac()) {
                    System.setProperty("apple.awt.application.name", NAME)
                    System.setProperty(
                        "apple.awt.application.appearance",
                        if (Theme.get().dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua",
                    )
                }
            }
            app.startServices()

            Runtime.getRuntime().addShutdownHook(
                Thread({ app.stopServices() }, "shutdown"),
            )

            if (headless) {
                println("$NAME $VERSION desktop")
                if (app.isCompanion()) {
                    println("Companion: ${app.companionStatus()}")
                    println("Dashboard: ${app.companion()?.dashboardUrl()}")
                } else {
                    println("DNS:       ${app.bindSummary()}")
                    println("Dashboard: http://127.0.0.1:${app.webPort()}/admin/")
                }
                println("Data:      ${AppDirs.dataDir().absolutePath}")
                try {
                    Thread.currentThread().join()
                } catch (ignored: InterruptedException) {
                }
                return
            }

            SwingUtilities.invokeLater { app.startUi() }
        }

        @JvmStatic
        fun formatNumber(value: Long): String =
            String.format(Locale.US, "%,d", value)

        private fun parseInt(value: String?, fallback: Int): Int {
            return try {
                value!!.trim().toInt()
            } catch (e: Exception) {
                fallback
            }
        }

        private fun formatDuration(seconds: Long): String {
            if (seconds <= 0) return "until resumed"
            if (seconds % 3600 == 0L) return "${seconds / 3600}h"
            if (seconds % 60 == 0L) return "${seconds / 60} min"
            return "${seconds}s"
        }

        private fun usage(): String {
            return "Hole Shield desktop $VERSION\n\n" +
                "Usage: holeshield [options]\n" +
                "  --port N            DNS port (default 53; falls back to 5354)\n" +
                "  --web-port N        Dashboard port (default 8080)\n" +
                "  --data-dir DIR      Settings and gravity directory\n" +
                "  --headless          Run DNS and dashboard without a window\n" +
                "  --minimized         Start hidden in the tray\n" +
                "  --open-dashboard    Open the web dashboard on launch\n" +
                "  --page NAME         Start on Overview, Query log, Blocklists, Rules or Settings\n" +
                "  --companion HOST    Log in to a Hole Shield dashboard on the network\n" +
                "  --replace           Start even if another instance is running\n" +
                "  --version           Print the version\n"
        }
    }

    private var filterState: FilterEngine? = null
    private var statsState: StatsStore? = null
    private var dnsState: DnsService? = null
    private var upstreamState: Upstream? = null
    private var webState: WebDashboard? = null
    private var trayState: TrayController? = null
    private var frameState: ControlPanel? = null
    private var companionState: CompanionClient? = null

    @Volatile
    private var companionSnapshotState: CompanionClient.Snapshot? = null

    @Volatile
    private var companionDashboardState: CompanionClient.Dashboard? = null

    @Volatile
    private var companionRangeState = "24h"

    @Volatile
    private var companionErrorState = ""

    @Volatile
    private var companionUpdatingState = false

    @Volatile
    private var companionGenerationState = 0

    private var companionPoller: ScheduledExecutorService? = null
    private var lastCompanionAttempt: Long = 0
    private var lastDashboardAt: Long = 0
    private var companionAuthFailed = false
    private var lastCompanionStatus = ""
    private var headlessState = false
    private var minimizedState = false
    private var replaceState = false
    private var openDashboardAtStart = false
    private var initialPageState = "Overview"
    private val applying = AtomicBoolean()
    private val stopping = AtomicBoolean()
    private val updaterState: Updater = Updater(AppDirs.dataDir())

    private fun startServices() {
        if (isCompanion()) {
            startCompanion()
            return
        }
        if (filterState == null) {
            val created = FilterEngine(prefsState, AppDirs.dataDir())
            created.load()
            filterState = created
        }
        if (statsState == null) {
            val created = StatsStore(AppDirs.dataDir())
            created.load()
            statsState = created
        }
        val filter = filterState!!
        val stats = statsState!!
        if (dnsState == null) {
            val cache = DnsCache(prefsState.getInt("cacheEntries", 5000))
            val upstream = Upstream(prefsState, cache)
            upstreamState = upstream
            val dns = DnsService(prefsState, filter, stats, upstream)
            dnsState = dns
            dns.setListener {
                frameState?.let { frame ->
                    SwingUtilities.invokeLater { frame.refreshHeader() }
                }
                trayState?.let { tray ->
                    SwingUtilities.invokeLater { tray.update() }
                }
            }
        }
        dnsState!!.start()
        if (webState == null) {
            webState = WebDashboard(prefsState, filter, stats, dnsState!!, VERSION)
        }
        webState!!.start()
        if (dnsState!!.bindError().isNotEmpty()) {
            System.err.println(dnsState!!.bindError())
        }
        if (webState!!.error().isNotEmpty()) {
            System.err.println(webState!!.error())
        }
    }

    private fun startUi() {
        val frame = ControlPanel(this)
        frameState = frame
        frame.openPage(initialPageState)
        val tray = TrayController(this)
        trayState = tray
        if (AppDirs.isMac() && Desktop.isDesktopSupported()) {
            try {
                Desktop.getDesktop().addAppEventListener(
                    java.awt.desktop.AppReopenedListener { showWindow() },
                )
            } catch (ignored: UnsupportedOperationException) {
                // The tray menu remains available when macOS reopen is unsupported.
            } catch (ignored: SecurityException) {
            }
        }
        (frame as java.awt.Window).isVisible = !minimizedState || trayState == null
        // Fill in the pages that startup skipped, once the window is up.
        SwingUtilities.invokeLater { frame.warmPages() }
        SwingUtilities.invokeLater { autoCheckUpdates() }
        if (openDashboardAtStart) openDashboard()
        if (isCompanion()) {
            frame.setStatus(
                if (companionConnected()) {
                    "Companion connected to ${companionState?.display()}"
                } else {
                    companionStatus()
                },
            )
        } else if (dnsState!!.bindError().isNotEmpty()) {
            frame.setStatus(dnsState!!.bindError())
        } else {
            frame.setStatus("DNS listening on ${bindSummary()}")
        }
    }

    // ------------------------------------------------------------- app actions

    fun toggleDns() {
        if (isCompanion()) {
            setBlocking(!isBlocking(), 0)
            return
        }
        if (applying.get()) {
            setStatus("Settings are still applying. Try again in a moment.")
            return
        }
        val dns = dnsState ?: return
        val stoppingNow = dns.running()
        setStatus(if (stoppingNow) "Stopping DNS…" else "Starting DNS…")
        inBackground(
            {
                if (stoppingNow) dns.stop() else dns.start()
            },
            {
                setStatus(
                    if (stoppingNow) {
                        "DNS stopped"
                    } else if (dns.running()) {
                        "DNS listening on ${bindSummary()}"
                    } else {
                        dns.bindError()
                    },
                )
                refreshAll()
            },
        )
    }

    /**
     * Runs slow work (disk, sockets, process spawns, list parsing) off the
     * Swing thread and then calls [done] back on it.
     */
    fun inBackground(work: Runnable, done: Runnable?) {
        val thread = Thread({
            try {
                work.run()
            } finally {
                if (done != null) SwingUtilities.invokeLater(done)
            }
        }, "hs-background")
        thread.isDaemon = true
        thread.start()
    }

    fun isApplying(): Boolean = applying.get()

    fun pause(seconds: Long) {
        if (isCompanion()) {
            setBlocking(false, seconds)
            return
        }
        prefsState.pause(seconds)
        refreshAll()
    }

    fun resume() {
        if (isCompanion()) {
            setBlocking(true, 0)
            return
        }
        prefsState.resume()
        refreshAll()
    }

    fun updateLists() {
        if (isCompanion()) {
            updateCompanionLists()
            return
        }
        val filter = filterState ?: return
        if (filter.isUpdating()) return
        setStatus("Updating blocklists…")
        filter.updateBlocklists(
            { message, _, _ ->
                SwingUtilities.invokeLater { setStatus(message) }
            },
            {
                SwingUtilities.invokeLater {
                    refreshAll()
                    setStatus(
                        if (filter.lastError().isEmpty()) {
                            "Blocklists updated · ${formatNumber(filter.gravityCount().toLong())} domains"
                        } else {
                            filter.lastError()
                        },
                    )
                    trayState?.showMessage(
                        NAME,
                        if (filter.lastError().isEmpty()) {
                            "Blocklists updated · ${formatNumber(filter.gravityCount().toLong())} domains"
                        } else {
                            filter.lastError()
                        },
                    )
                }
            },
        )
        refreshAll()
    }

    fun openDashboard() {
        if (isCompanion()) {
            val client = companionState
            if (client == null) {
                setStatus("Companion mode is not configured yet.")
                return
            }
            val url = client.dashboardUrl()
            if (url.isEmpty()) {
                setStatus("Enter the address of the Hole Shield system first.")
                return
            }
            AppDirs.browse(url)
            return
        }
        val web = webState
        if (web == null || !web.running()) {
            setStatus(web?.error() ?: "")
            return
        }
        val bind = prefsState.get("webBind", "0.0.0.0")
        val host = if (bind.isEmpty() || bind == "0.0.0.0" || bind == "*") {
            "127.0.0.1"
        } else if (bind == "::") {
            "[::1]"
        } else {
            bind
        }
        AppDirs.browse("http://$host:${web.actualPort()}/admin/")
    }

    fun flushCache() {
        if (isCompanion()) {
            val client = companionState ?: return
            setStatus("Flushing the remote DNS cache…")
            Thread({
                val message: String = try {
                    client.flushCache()
                    "Remote DNS cache flushed."
                } catch (e: Exception) {
                    "Companion: ${e.message}"
                }
                SwingUtilities.invokeLater {
                    setStatus(message)
                    refreshAll()
                }
            }, "companion-flush").start()
            return
        }
        dnsState?.let {
            it.flushCache()
            setStatus("DNS cache flushed.")
        }
    }

    fun showWindow() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { showWindow() }
            return
        }
        val frame = frameState ?: return
        (frame as java.awt.Window).isVisible = true
        (frame as Frame).extendedState =
            (frame as Frame).extendedState and Frame.ICONIFIED.inv()
        (frame as java.awt.Window).toFront()
        (frame as java.awt.Window).requestFocus()
        frame.warmPages()
        frame.refreshHeader()
    }

    fun updater(): Updater = updaterState

    fun checkForUpdates() {
        frameState?.openPage("About")
        updaterState.check()
    }

    /** Records when the manifest was last read, so the pane can show it. */
    fun noteUpdateCheck(at: Long) {
        prefsState.set("lastUpdateCheck", at.toString())
        inBackground({ prefsState.save() }, null)
    }

    /** Runs the daily check promised by the Updates pane, unless it is turned off. */
    private fun autoCheckUpdates() {
        if (!prefsState.getBool("autoUpdateCheck", true)) return
        if (updaterState.phase() != Updater.Phase.IDLE) return
        val last = prefsState.getLong("lastUpdateCheck", 0L)
        if (last > 0 && System.currentTimeMillis() - last < 24L * 60L * 60L * 1000L) return
        updaterState.check()
    }

    fun installUpdate() {
        val answer = JOptionPane.showConfirmDialog(
            frameState as java.awt.Component?,
            "Hole Shield will close, install version ${updaterState.version()} and open again.",
            NAME, JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        if (answer != JOptionPane.OK_OPTION) return
        if (updaterState.startInstaller()) shutdown()
    }

    fun openDataFolder() {
        AppDirs.open(AppDirs.dataDir())
    }

    fun applyTheme() {
        Theme.setMode(
            prefsState.get("theme", Theme.MODE_SYSTEM),
            prefsState.get("accent", "default"),
        )
        if (AppDirs.isMac()) {
            System.setProperty(
                "apple.awt.application.appearance",
                if (Theme.get().dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua",
            )
        }
        frameState?.rebuild()
        trayState?.update()
    }

    fun applySettings() {
        applySettings(null)
    }

    /**
     * Restarts the services with the saved settings. [beforeRestart] runs first
     * on the background thread, for slow work such as hashing a new password
     * that must land before the dashboard restarts.
     */
    fun applySettings(beforeRestart: Runnable?) {
        if (!applying.compareAndSet(false, true)) {
            setStatus("Settings are still applying. Try again in a moment.")
            return
        }
        Theme.setMode(
            prefsState.get("theme", Theme.MODE_SYSTEM),
            prefsState.get("accent", "default"),
        )
        if (AppDirs.isMac()) {
            System.setProperty(
                "apple.awt.application.appearance",
                if (Theme.get().dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua",
            )
        }
        val companionMode = isCompanion()
        setStatus("Applying settings…")
        inBackground(
            {
                beforeRestart?.run()
                restartServices(companionMode)
            },
            {
                try {
                    frameState?.let { frame ->
                        frame.applySettingsChanged()
                        frame.setStatus(
                            if (companionMode) {
                                if (companionConnected()) {
                                    "Companion connected to ${companionState?.display()}"
                                } else {
                                    companionStatus()
                                }
                            } else if (dnsState?.running() == true) {
                                "Settings applied · DNS on ${bindSummary()}"
                            } else {
                                dnsState?.bindError() ?: ""
                            },
                        )
                    }
                    trayState?.update()
                } finally {
                    applying.set(false)
                }
            },
        )
    }

    private fun restartServices(companionMode: Boolean) {
        stopCompanion()
        stopNetworkServices()
        upstreamState?.reset()
        if (companionMode) {
            // Companion mode is a console for another system; release the
            // local gravity index so it does not sit in memory unused.
            filterState = null
            statsState = null
            dnsState = null
            webState = null
        } else {
            filterState?.reloadRules()
        }
        startServices()
    }

    // ------------------------------------------------------ companion console

    fun isCompanion(): Boolean = prefsState.getBool("companionMode", false)

    @JvmName("companion")
    internal fun companion(): CompanionClient? = companionState

    @JvmName("companionSnapshot")
    internal fun companionSnapshot(): CompanionClient.Snapshot? = companionSnapshotState

    @JvmName("companionDashboard")
    internal fun companionDashboard(): CompanionClient.Dashboard? = companionDashboardState

    fun companionRange(): String = companionRangeState

    fun setCompanionRange(range: String) {
        companionRangeState = range
    }

    fun companionError(): String = companionErrorState

    fun companionConnected(): Boolean = companionState?.connected() == true

    fun companionStatus(): String {
        val client = companionState ?: return "Companion is not configured."
        if (companionErrorState.isNotEmpty()) return "Companion: $companionErrorState"
        return if (companionConnected()) {
            "Companion connected to ${client.display()}"
        } else {
            "Companion is offline."
        }
    }

    fun reconnectCompanion() {
        if (!isCompanion()) return
        startCompanion()
        frameState?.let { frame ->
            frame.applySettingsChanged()
            frame.setStatus(companionStatus())
        }
    }

    fun setBlocking(blocking: Boolean, seconds: Long) {
        if (!isCompanion()) {
            if (blocking) prefsState.resume() else prefsState.pause(seconds)
            refreshAll()
            return
        }
        val client = companionState ?: return
        val generation = companionGenerationState
        setStatus(
            when {
                blocking -> "Resuming remote blocking…"
                seconds > 0 -> "Pausing remote blocking for ${formatDuration(seconds)}…"
                else -> "Pausing remote filtering…"
            },
        )
        Thread({
            var message = ""
            try {
                client.setBlocking(
                    blocking,
                    minOf(Int.MAX_VALUE.toLong(), maxOf(0L, seconds)).toInt(),
                )
                if (generation == companionGenerationState) {
                    companionSnapshotState = client.snapshot()
                    companionErrorState = ""
                    message = client.display() + (if (blocking) {
                        " is blocking again."
                    } else {
                        " paused filtering."
                    })
                }
            } catch (e: Exception) {
                if (generation == companionGenerationState) {
                    companionErrorState = e.message ?: ""
                    message = "Companion: ${e.message}"
                }
            }
            val text = message
            SwingUtilities.invokeLater {
                if (generation == companionGenerationState) {
                    setStatus(text)
                    refreshAll()
                }
            }
        }, "companion-blocking").start()
    }

    // ------------------------------------------------- remote edits (mirror)

    private fun interface RemoteEdit {
        @Throws(Exception::class
        )
        fun run(client: CompanionClient)
    }

    /** Applies an edit on the remote, then reloads the mirror. */
    private fun remoteEdit(work: RemoteEdit, success: String) {
        val client = companionState
        if (client == null) {
            setStatus("Companion mode is not configured yet.")
            return
        }
        val generation = companionGenerationState
        setStatus("Sending to ${client.display()}…")
        inBackground(
            {
                var message = ""
                try {
                    work.run(client)
                    val dashboard = client.dashboard(companionRangeState)
                    if (generation == companionGenerationState) {
                        companionDashboardState = dashboard
                    }
                    message = success
                } catch (e: Exception) {
                    message = "Companion: ${e.message}"
                }
                val text = message
                SwingUtilities.invokeLater {
                    if (generation == companionGenerationState) {
                        setStatus(text)
                        refreshAll()
                    }
                }
            },
            null,
        )
    }

    fun companionAddRule(allow: Boolean, kind: String?, domain: String) {
        remoteEdit(
            RemoteEdit { client -> client.addRule(allow, kind, domain) },
            (if (allow) "Allowed " else "Blocked ") + domain + " on the remote system.",
        )
    }

    fun companionRemoveRule(allow: Boolean, kind: String?, domain: String) {
        remoteEdit(
            RemoteEdit { client -> client.removeRule(allow, kind, domain) },
            "Removed the " + (if (allow) "allow" else "block") + " rule for $domain.",
        )
    }

    fun companionAddList(address: String) {
        remoteEdit(
            RemoteEdit { client -> client.addList(address) },
            "Added $address to the remote blocklists.",
        )
    }

    fun companionRemoveList(id: Int, address: String) {
        remoteEdit(
            RemoteEdit { client -> client.removeList(id) },
            "Removed $address from the remote blocklists.",
        )
    }

    fun companionSetCategory(key: String, enabled: Boolean) {
        remoteEdit(
            RemoteEdit { client -> client.setCategory(key, enabled) },
            (if (enabled) "Enabled " else "Disabled ") + key + " on the remote system.",
        )
    }

    fun companionSetCategoryLevel(key: String, level: String?) {
        remoteEdit(
            RemoteEdit { client -> client.setCategoryLevel(key, level) },
            "Set $key to $level on the remote system.",
        )
    }

    private fun updateCompanionLists() {
        val client = companionState ?: return
        if (companionUpdatingState) return
        val generation = companionGenerationState
        companionUpdatingState = true
        setStatus("Asking ${client.display()} to update blocklists…")
        Thread({
            var message = ""
            try {
                client.updateGravity()
                if (generation != companionGenerationState) return@Thread
                message = "Remote blocklist update started on ${client.display()}."
                companionErrorState = ""
            } catch (e: Exception) {
                if (generation != companionGenerationState) return@Thread
                companionErrorState = e.message ?: ""
                message = "Companion: ${e.message}"
            }
            val text = message
            companionUpdatingState = false
            SwingUtilities.invokeLater {
                if (generation == companionGenerationState) {
                    setStatus(text)
                    refreshAll()
                }
            }
        }, "companion-gravity").start()
    }

    private fun startCompanion() {
        stopCompanion()
        companionGenerationState++
        val generation = companionGenerationState
        val client = CompanionClient(
            prefsState.get("companionServer", ""),
            prefsState.getInt("companionPort", 8080),
            prefsState.get("companionUser", ""),
            prefsState.get("companionPassword", ""),
        )
        companionState = client
        companionSnapshotState = null
        companionDashboardState = null
        companionErrorState = ""
        companionUpdatingState = false
        lastCompanionAttempt = 0L
        lastDashboardAt = 0L
        companionAuthFailed = false
        try {
            // Try once on the calling thread so the window and the headless
            // banner show a real state immediately; the poller retries later.
            client.connect()
        } catch (e: CompanionClient.AuthException) {
            companionAuthFailed = true
            lastCompanionAttempt = System.currentTimeMillis()
            companionErrorState = e.message ?: ""
        } catch (e: Exception) {
            companionErrorState = e.message ?: ""
        }
        val poller = Executors.newSingleThreadScheduledExecutor { runnable ->
            val thread = Thread(runnable, "companion-poll")
            thread.isDaemon = true
            thread
        }
        companionPoller = poller
        poller.scheduleWithFixedDelay(
            { pollCompanion(generation, client) }, 0, 2, TimeUnit.SECONDS,
        )
    }

    private fun pollCompanion(generation: Int, client: CompanionClient?) {
        if (generation != companionGenerationState || client == null) return
        val now = System.currentTimeMillis()
        try {
            if (!client.connected()) {
                // A rejected password waits for the user to press Reconnect or
                // apply new settings; retrying would keep the remote account
                // locked out.
                if (companionAuthFailed) return
                if (now - lastCompanionAttempt < 5000L) return
                lastCompanionAttempt = now
                client.connect()
                companionAuthFailed = false
            }
            run {
                val snapshot = client.snapshot()
                if (generation != companionGenerationState) return
                companionSnapshotState = snapshot
                companionErrorState = ""
                // The full dashboard mirror changes slowly; refresh it every
                // few seconds so the console does not hammer the remote.
                val dashboard = companionDashboardState
                if (now - lastDashboardAt >= 4000L || (dashboard != null &&
                    companionRangeState != dashboard.range)
                ) {
                    lastDashboardAt = now
                    try {
                        val refreshed = client.dashboard(companionRangeState)
                        if (generation == companionGenerationState) {
                            companionDashboardState = refreshed
                        }
                    } catch (e: CompanionClient.AuthException) {
                        throw e
                    } catch (ignored: Exception) {
                        // Keep the previous mirror; the summary already succeeded.
                    }
                }
            }
        } catch (e: CompanionClient.AuthException) {
            if (generation != companionGenerationState) return
            companionAuthFailed = true
            lastCompanionAttempt = now
            companionErrorState = e.message ?: ""
        } catch (e: Exception) {
            if (generation != companionGenerationState) return
            companionErrorState = e.message ?: ""
        }
        SwingUtilities.invokeLater {
            if (generation != companionGenerationState) return@invokeLater
            frameState?.let { frame ->
                frame.refreshAll()
                // Only speak up when the connection state actually changes, so a
                // result message from an action is not overwritten every two seconds.
                val status = companionStatus()
                if (status != lastCompanionStatus) {
                    lastCompanionStatus = status
                    frame.setStatus(status)
                }
            }
            trayState?.update()
        }
    }

    private fun stopCompanion() {
        companionGenerationState++
        lastCompanionStatus = ""
        companionPoller?.shutdownNow()
        companionPoller = null
        companionState = null
        companionSnapshotState = null
        companionErrorState = ""
        companionUpdatingState = false
    }

    fun restartAsAdmin() {
        val answer = JOptionPane.showConfirmDialog(
            frameState as java.awt.Component?,
            "Restart Hole Shield with administrator rights so it can bind port 53?",
            NAME, JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        if (answer != JOptionPane.OK_OPTION) return
        stopServices()
        AppDirs.releaseLock()
        val ok = SystemIntegration.relaunchAsAdmin(
            "--port=${prefsState.getInt("dnsPort", 53)}",
        )
        if (!ok) {
            AppDirs.acquireLock()
            stopping.set(false)
            startServices()
            setStatus(
                "This platform does not support automatic elevation. " +
                    "Run the app from a terminal with sudo.",
            )
            return
        }
        System.exit(0)
    }

    fun shutdown() {
        stopServices()
        AppDirs.releaseLock()
        System.exit(0)
    }

    /**
     * Stops background services exactly once. The tray icon is intentionally
     * left to the OS: removing it from a shutdown hook waits on the event
     * thread and deadlocks the quit.
     */
    private fun stopServices() {
        if (!stopping.compareAndSet(false, true)) return
        stopCompanion()
        stopNetworkServices()
    }

    private fun stopNetworkServices() {
        dnsState?.stop()
        webState?.stop()
        statsState?.save()
        prefsState.save()
    }

    private fun refreshAll() {
        frameState?.refreshAll()
        trayState?.update()
    }

    fun setStatus(text: String) {
        frameState?.setStatus(text)
    }

    // ----------------------------------------------------------------- getters

    fun prefs(): DesktopPrefs = prefsState

    @JvmName("filter")
    internal fun filter(): FilterEngine? = filterState

    @JvmName("stats")
    internal fun stats(): StatsStore? = statsState

    @JvmName("dns")
    internal fun dns(): DnsService? = dnsState

    @JvmName("web")
    internal fun web(): WebDashboard? = webState

    fun isDnsRunning(): Boolean = !isCompanion() && dnsState?.running() == true

    /** Non-empty when DoH is failing and plain DNS is being used instead. */
    fun upstreamWarning(): String = dnsState?.upstreamWarning() ?: ""

    fun isBlocking(): Boolean {
        if (isCompanion()) {
            val snapshot = companionSnapshotState
            return snapshot == null || snapshot.blocking
        }
        return prefsState.blockingActive()
    }

    fun isUpdating(): Boolean {
        if (isCompanion()) return companionUpdatingState
        return filterState?.isUpdating() == true
    }

    fun blockedToday(): Long {
        if (isCompanion()) {
            return companionSnapshotState?.blocked ?: 0L
        }
        return statsState?.todayBlocked() ?: 0L
    }

    fun dnsPort(): Int {
        if (isCompanion()) {
            try {
                val uri = URI.create(
                    CompanionClient.base(
                        prefsState.get("companionServer", ""),
                        prefsState.getInt("companionPort", 8080),
                    ),
                )
                if (uri.port > 0) return uri.port
            } catch (ignored: Exception) {
            }
            return prefsState.getInt("companionPort", 8080)
        }
        val actual = dnsState?.actualPort() ?: 0
        return if (actual > 0) actual else prefsState.getInt("dnsPort", 53)
    }

    fun webPort(): Int {
        if (isCompanion()) return prefsState.getInt("companionPort", 8080)
        val actual = webState?.actualPort() ?: 0
        return if (actual > 0) actual else prefsState.getInt("webPort", 8080)
    }

    fun dnsError(): String {
        if (isCompanion()) return companionErrorState
        return dnsState?.bindError() ?: ""
    }

    fun webError(): String {
        if (isCompanion()) return companionErrorState
        return webState?.error() ?: ""
    }

    fun bindSummary(): String {
        if (isCompanion()) {
            return companionState?.display() ?: ""
        }
        val bind = prefsState.get("bindAddress", "0.0.0.0")
        val bindText = if (bind.isEmpty()) "0.0.0.0" else bind
        return "$bindText:${dnsPort()}"
    }

    fun initialPage(): String = initialPageState

    fun headless(): Boolean = headlessState

    fun replace(): Boolean = replaceState
}
