package com.dino.holeshield

import com.dino.holeshield.prototype.DesktopQueryLogPanel
import com.dino.holeshield.prototype.QueryRow
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagLayout
import java.awt.GridLayout
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.function.BooleanSupplier
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.ImageIcon
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JPopupMenu
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.JViewport
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.border.EmptyBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer

/** Native Swing control panel for the desktop resolver. */
class ControlPanel(private val app: DesktopApp) : JFrame(DesktopApp.NAME) {

    private val prefs: DesktopPrefs = app.prefs()
    private var filter: FilterEngine? = app.filter()
    private var stats: StatsStore? = app.stats()
    private var dns: DnsService? = app.dns()

    private val navItems: MutableMap<String, Widgets.NavItem> = LinkedHashMap()
    private val pages: MutableMap<String, Page> = LinkedHashMap()
    private val placeholders: MutableMap<String, JComponent> = LinkedHashMap()
    private val pageNameList: MutableList<String> = ArrayList()
    private lateinit var content: JPanel
    private lateinit var cards: CardLayout
    private var currentPage: String = "Overview"
    private var warming = false
    private var warmGeneration = 0
    private var builtCompanion = false
    private var builtDark = false
    private var notedCheckTime: Long = 0

    private var statusText: JLabel? = null
    private var statusDot: JLabel? = null
    private var startStop: Widgets.PillButton? = null
    private var footerLeft: JLabel? = null
    private var footerRight: JLabel? = null
    private var versionLabel: JLabel? = null
    private var statusPill: Widgets.RoundedPanel? = null
    private var menu: AppMenu? = null
    private var timer: Timer? = null
    private var tick = 0

    companion object {
        private const val CAP_MIN = 100000
        private const val CAP_STEP = 10000
        private const val CAP_MAX = 5000000
        private const val CAP_STEPS = (CAP_MAX - CAP_MIN) / CAP_STEP
        private const val CAP_NO_LIMIT = CAP_STEPS + 1

        /** Space kept free above the header for the macOS traffic lights. */
        private val MERGED_TITLE_INSET: Int = if (AppDirs.isMac()) 32 else 13

        private fun capProgress(cap: Int): Int {
            if (cap <= 0) return CAP_NO_LIMIT
            val step = (cap - CAP_MIN) / CAP_STEP
            return maxOf(0, minOf(CAP_STEPS, step))
        }

        private fun capFromProgress(progress: Int): Int {
            if (progress >= CAP_NO_LIMIT) return -1
            return CAP_MIN + maxOf(0, minOf(CAP_STEPS, progress)) * CAP_STEP
        }

        private fun capLabel(cap: Int): String {
            if (cap <= 0) return "No limit"
            if (cap >= 1000000) {
                return String.format(Locale.US, "%.2fM", cap / 1000000.0)
            }
            return "${cap / 1000}K"
        }
    }

    init {
        // Land on the requested page so only one page is built at startup.
        currentPage = app.initialPage()

        defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        minimumSize = Dimension(1000, 680)
        size = Dimension(1180, 820)
        setLocationRelativeTo(null)
        iconImage = Icons.image("shield-fill", 64, Theme.get().accent)
        styleWindowChrome()
        val windowEvents = object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                if (prefs.getBool("closeToTray", true) && SystemTray.isSupported()) {
                    this@ControlPanel.isVisible = false
                } else {
                    app.shutdown()
                }
            }

            override fun windowStateChanged(e: WindowEvent?) {
                val page = pages["Query log"]
                if (page is ComposeQueriesPage) page.refresh()
            }
        }
        addWindowListener(windowEvents)
        addWindowStateListener(windowEvents)
        build()
        app.updater().setListener { SwingUtilities.invokeLater { onUpdateChanged() } }
        refreshAll()
        timer = Timer(1500) {
            if (isVisible && !app.isApplying()) {
                tick++
                refreshHeader()
                pages[currentPage]?.refresh()
            }
        }
        timer?.start()
    }

    // ------------------------------------------------------------------- shell

    /**
     * Merges the native title bar into the app header on macOS: the window
     * content paints behind the traffic lights and no title text is drawn, so
     * the top of the window reads as one continuous surface.
     */
    private fun styleWindowChrome() {
        if (!AppDirs.isMac()) return
        val pane = rootPane
        pane.putClientProperty("apple.awt.fullWindowContent", true)
        pane.putClientProperty("apple.awt.transparentTitleBar", true)
        pane.putClientProperty("apple.awt.windowTitleVisible", false)
    }

    private fun build() {
        filter = app.filter()
        stats = app.stats()
        dns = app.dns()
        pages.clear()
        placeholders.clear()
        pageNameList.clear()
        navItems.clear()
        warming = false
        warmGeneration++
        val root = JPanel(BorderLayout())
        root.background = Theme.get().bg
        contentPane = root

        root.add(buildHeader(), BorderLayout.NORTH)
        root.add(buildNav(), BorderLayout.WEST)

        cards = CardLayout()
        content = JPanel(cards)
        content.isOpaque = false
        content.border = EmptyBorder(0, 0, 0, 0)

        val names: Array<String> = if (app.isCompanion()) {
            arrayOf("Companion", "Query log", "Blocklists", "Rules", "Settings", "About")
        } else {
            arrayOf("Overview", "Query log", "Blocklists", "Rules", "Settings", "About")
        }
        for (name in names) {
            pageNameList.add(name)
            // Pages are built on demand: only the landing page is constructed
            // here, the rest are filled in after the window is on screen.
            val placeholder = JPanel()
            placeholder.isOpaque = false
            placeholders[name] = placeholder
            content.add(placeholder, name)
        }
        if (currentPage !in pageNameList) currentPage = pageNameList[0]
        builtCompanion = app.isCompanion()
        builtDark = Theme.get().dark
        root.add(content, BorderLayout.CENTER)
        root.add(buildFooter(), BorderLayout.SOUTH)
        installMenu()
        selectPage(currentPage)
    }

    /** Builds the native menu bar; macOS moves it to the screen menu bar. */
    private fun installMenu() {
        val created = AppMenu(app, this)
        menu = created
        jMenuBar = created.component()
    }

    private fun onUpdateChanged() {
        val page = pages["About"]
        if (page is AboutPage) page.syncUpdate()
        // A settled check is the moment the pane's "Last checked" line changes.
        val updater = app.updater()
        val checkedAt = updater.checkedAt()
        if (checkedAt > 0 && checkedAt != notedCheckTime &&
            updater.phase() != Updater.Phase.CHECKING
        ) {
            notedCheckTime = checkedAt
            app.noteUpdateCheck(checkedAt)
        }
    }

    private fun createPage(name: String): Page? {
        if (app.isCompanion()) {
            return when (name) {
                "Companion" -> CompanionPage()
                "Query log" -> ComposeQueriesPage(true)
                "Blocklists" -> CompanionListsPage()
                "Rules" -> CompanionRulesPage()
                "Settings" -> SettingsPage()
                "About" -> AboutPage()
                else -> null
            }
        }
        return when (name) {
            "Companion" -> CompanionPage()
            "Overview" -> OverviewPage()
            "Query log" -> ComposeQueriesPage(false)
            "Blocklists" -> ListsPage()
            "Rules" -> RulesPage()
            "Settings" -> SettingsPage()
            "About" -> AboutPage()
            else -> null
        }
    }

    /** Builds a page the first time it is needed and swaps it in. */
    private fun ensurePage(name: String): Page? {
        val existing = pages[name]
        if (existing != null) return existing
        val page = createPage(name) ?: return null
        placeholders.remove(name)?.let { placeholder -> content.remove(placeholder) }
        pages[name] = page
        content.add(page.scroll(), name)
        content.revalidate()
        content.repaint()
        return page
    }

    /**
     * Builds the pages that were skipped at startup, one per event-loop turn,
     * so the window appears immediately and never blocks for long.
     */
    fun warmPages() {
        if (warming || !isShowing) return
        warming = true
        warmNext(ArrayList(pageNameList), warmGeneration)
    }

    private fun warmNext(queue: MutableList<String>, generation: Int) {
        if (generation != warmGeneration) return
        if (queue.isEmpty()) {
            warming = false
            return
        }
        SwingUtilities.invokeLater {
            if (generation == warmGeneration) {
                val name = queue.removeAt(0)
                if (name != "Query log" && !pages.containsKey(name)) ensurePage(name)
                warmNext(queue, generation)
            }
        }
    }

    private fun buildHeader(): JPanel {
        val t = Theme.get()
        val header = JPanel(BorderLayout(18, 0))
        header.background = t.surface
        header.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, t.border),
            EmptyBorder(MERGED_TITLE_INSET, 20, 10, 24),
        )

        val brand = JPanel(FlowLayout(FlowLayout.LEFT, 12, 0))
        brand.isOpaque = false
        val mark = Widgets.RoundedPanel(BorderLayout())
        mark.setFill(t.accent)
        mark.setBorderColor(t.accent)
        mark.setRadius(13)
        mark.preferredSize = Dimension(40, 40)
        val icon = JLabel(Icons.icon("shield-check", 24, 4))
        icon.horizontalAlignment = SwingConstants.CENTER
        mark.add(icon, BorderLayout.CENTER)
        brand.add(mark)

        val copy = JPanel()
        copy.isOpaque = false
        copy.alignmentX = Component.LEFT_ALIGNMENT
        copy.layout = BoxLayout(copy, BoxLayout.Y_AXIS)
        copy.add(Widgets.label(DesktopApp.NAME, 17f, Font.BOLD, 0))
        copy.add(
            Widgets.label(
                if (app.isCompanion()) "Companion console" else "Desktop DNS filter",
                11.5f, Font.PLAIN, 1,
            ),
        )
        brand.add(copy)
        header.add(brand, BorderLayout.WEST)

        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        right.isOpaque = false

        val pill = Widgets.RoundedPanel(FlowLayout(FlowLayout.LEFT, 7, 0))
        pill.setRadius(18)
        pill.setFill(t.accentSoft)
        pill.setBorderColor(t.accentSoft)
        pill.border = EmptyBorder(7, 13, 7, 13)
        statusPill = pill
        val dot = JLabel("●")
        dot.font = Theme.font(9f)
        dot.foreground = t.accent
        statusDot = dot
        val status = Widgets.label("Starting…", 11.5f, Font.BOLD, 5)
        statusText = status
        pill.add(dot)
        pill.add(status)
        right.add(pill)

        // Companion mode already offers a labelled "Open dashboard" action in
        // the console, so the header only carries the icon in local mode.
        if (!app.isCompanion()) {
            val dashboard = Widgets.IconButton("external", "Open the web dashboard", Widgets.TONAL)
            dashboard.addActionListener { app.openDashboard() }
            right.add(dashboard)
        }

        val button = Widgets.PillButton("Start DNS", "power", Widgets.PRIMARY)
        button.addActionListener { app.toggleDns() }
        startStop = button
        right.add(button)
        header.add(right, BorderLayout.EAST)
        return header
    }

    private fun buildNav(): JPanel {
        val t = Theme.get()
        val nav = JPanel(BorderLayout())
        nav.background = t.surface
        nav.preferredSize = Dimension(186, 100)
        nav.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 0, 1, t.border),
            EmptyBorder(20, 12, 16, 12),
        )
        val items = JPanel()
        items.isOpaque = false
        items.layout = BoxLayout(items, BoxLayout.Y_AXIS)
        items.add(Widgets.section("MONITOR"))
        val entries: Array<Array<String>> = if (app.isCompanion()) {
            arrayOf(
                arrayOf("Companion", "server"),
                arrayOf("Query log", "list"),
                arrayOf("Blocklists", "shield"),
                arrayOf("Rules", "rules"),
                arrayOf("Settings", "settings"),
                arrayOf("About", "info"),
            )
        } else {
            arrayOf(
                arrayOf("Overview", "dashboard"),
                arrayOf("Query log", "list"),
                arrayOf("Blocklists", "shield"),
                arrayOf("Rules", "rules"),
                arrayOf("Settings", "settings"),
                arrayOf("About", "info"),
            )
        }
        for (i in entries.indices) {
            val entry = entries[i]
            if (i == 2 || i == 4) {
                items.add(Box.createVerticalStrut(12))
                items.add(Widgets.section(if (i == 2) "FILTERING" else "APPLICATION"))
            }
            val item = Widgets.NavItem(entry[0], entry[1])
            item.setOnClick { selectPage(entry[0]) }
            navItems[entry[0]] = item
            items.add(item)
            items.add(Box.createVerticalStrut(4))
        }
        items.add(Box.createVerticalGlue())
        nav.add(items, BorderLayout.CENTER)

        val foot = JPanel()
        foot.isOpaque = false
        foot.layout = BoxLayout(foot, BoxLayout.Y_AXIS)
        foot.border = EmptyBorder(12, 4, 2, 4)
        foot.add(Widgets.divider())
        foot.add(Box.createVerticalStrut(8))
        val version = Widgets.label("Version ${DesktopApp.VERSION}", 10.5f, Font.PLAIN, 1)
        versionLabel = version
        foot.add(version)
        foot.add(
            Widgets.label(
                if (app.isCompanion()) "Remote dashboard" else "Local DNS · no cloud",
                10.5f, Font.PLAIN, 2,
            ),
        )
        nav.add(foot, BorderLayout.SOUTH)
        return nav
    }

    private fun buildFooter(): JPanel {
        val t = Theme.get()
        val footer = JPanel(BorderLayout(12, 0))
        footer.background = t.surface
        footer.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, t.border),
            EmptyBorder(8, 24, 8, 24),
        )
        val left = Widgets.label("Starting…", 11f, Font.PLAIN, 1)
        footerLeft = left
        val rightLabel = Widgets.label("", 11f, Font.PLAIN, 2)
        footerRight = rightLabel
        footer.add(left, BorderLayout.WEST)
        footer.add(rightLabel, BorderLayout.EAST)
        return footer
    }

    private fun selectPage(name: String) {
        if (!pageNameList.contains(name)) return
        ensurePage(name)
        currentPage = name
        cards.show(content, name)
        menu?.syncPage(name)
        for ((pageName, item) in navItems) {
            item.setSelected(pageName == name)
        }
        val page = pages[name]
        if (page != null) {
            val view = page.scroll().viewport.view
            if (view is VerticalPanel) view.playEnter()
            page.refresh()
        }
    }

    // ----------------------------------------------------------------- refresh

    fun refreshHeader() {
        val t = Theme.get()
        menu?.update()
        if (app.isCompanion()) {
            val connected = app.companionConnected()
            val healthy = connected && app.companionError().isEmpty()
            val blocking = app.isBlocking()
            startStop?.let { button ->
                button.text = if (blocking) "Pause blocking" else "Resume blocking"
                button.isEnabled = connected
            }
            statusPill?.let { pill ->
                val color = if (healthy) t.accentSoft else t.dangerSoft
                pill.setFill(color)
                pill.setBorderColor(color)
            }
            statusDot?.foreground = if (!healthy) t.danger else if (blocking) t.accent else t.warn
            statusText?.text = if (!connected) {
                "Companion offline"
            } else if (!healthy) {
                "Companion error"
            } else if (blocking) {
                "Companion connected"
            } else {
                "Remote blocking paused"
            }
            footerRight?.text =
                "Remote ${app.bindSummary()}   ·   Companion mode   ·   v${DesktopApp.VERSION}"
            versionLabel?.text = "Version ${DesktopApp.VERSION}"
            return
        }
        val running = app.isDnsRunning()
        val blocking = app.isBlocking()
        startStop?.let { button ->
            button.text = if (running) "Stop DNS" else "Start DNS"
        }
        statusPill?.let { pill ->
            val color = if (blocking) t.accentSoft else t.dangerSoft
            pill.setFill(color)
            pill.setBorderColor(color)
        }
        statusDot?.foreground = if (!running) t.danger else if (blocking) t.accent else t.warn
        statusText?.text = if (!running) {
            "DNS stopped"
        } else if (blocking) {
            "Blocking enabled"
        } else {
            "Blocking paused"
        }
        footerRight?.text =
            "DNS ${app.bindSummary()}   ·   Dashboard ${app.webPort()}   ·   v${DesktopApp.VERSION}"
        versionLabel?.text = "Version ${DesktopApp.VERSION}"
        val page = pages[currentPage]
        if (page is OverviewPage) page.refreshHeaderOnly()
    }

    fun refreshAll() {
        refreshHeader()
        pages[currentPage]?.refresh()
        val left = footerLeft
        if (left != null && left.text.isNullOrEmpty()) {
            left.text = if (app.isCompanion()) {
                app.companionStatus()
            } else if (app.isDnsRunning()) {
                "DNS listening on ${app.bindSummary()}"
            } else {
                app.dnsError()
            }
        }
    }

    fun refreshCurrentPageNow() {
        refreshAll()
        val page = pages[currentPage]
        if (page is ComposeQueriesPage) page.panel.refreshNow()
    }

    fun setStatus(text: String) {
        footerLeft?.text = text
    }

    fun openPage(name: String) {
        if (pageNameList.contains(name)) selectPage(name)
    }

    /** The pages currently in the window, in navigation order. */
    fun pageNames(): List<String> {
        return ArrayList(pageNameList)
    }

    fun currentPageName(): String {
        return currentPage
    }

    /** Closes the window exactly like the close button does. */
    fun hideWindow() {
        if (prefs.getBool("closeToTray", true) && SystemTray.isSupported()) {
            isVisible = false
        } else {
            app.shutdown()
        }
    }

    fun rebuild() {
        val page = currentPage
        val windowSize = size
        contentPane.removeAll()
        build()
        size = windowSize
        selectPage(page)
        refreshAll()
        revalidate()
        repaint()
        warmPages()
    }

    /**
     * Updates the window after settings are applied. A rebuild is only needed
     * when the window structure or the palette changed; otherwise refreshing
     * keeps the current page, scroll position and selection intact.
     */
    fun applySettingsChanged() {
        if (builtCompanion != app.isCompanion() || builtDark != Theme.get().dark) {
            rebuild()
            return
        }
        refreshAll()
        revalidate()
        repaint()
    }

    // ------------------------------------------------------------------- pages

    private abstract class Page {
        abstract fun scroll(): JScrollPane
        abstract fun refresh()
    }

    private inner class ComposeQueriesPage(private val remote: Boolean) : Page() {
        val panel = DesktopQueryLogPanel()
        private val scrollPane = JScrollPane(
            panel,
            JScrollPane.VERTICAL_SCROLLBAR_NEVER, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
        )
        private var displayedClient: CompanionClient? = null
        private var initialized = false
        private var displayedTheme: Theme? = null

        init {
            scrollPane.border = null
            refresh()
        }

        override fun scroll(): JScrollPane = scrollPane

        override fun refresh() {
            panel.setRefreshEnabled((extendedState and JFrame.ICONIFIED) == 0)
            val theme = Theme.get()
            if (theme !== displayedTheme) {
                displayedTheme = theme
                panel.setPalette(
                    theme.dark, theme.bg.rgb, theme.card.rgb,
                    theme.cardHover.rgb, theme.text.rgb, theme.muted.rgb,
                    theme.accent.rgb, theme.onAccent.rgb, theme.border.rgb,
                    theme.danger.rgb, theme.warn.rgb,
                )
            }
            val client: CompanionClient? = if (remote) app.companion() else null
            if (initialized && displayedClient === client) return
            initialized = true
            displayedClient = client
            val store = stats
            panel.setData(
                object : DesktopQueryLogPanel.Data {
                    override fun page(
                        offset: Int, length: Int, filter: Int, search: String,
                    ): List<QueryRow> {
                        if (!remote) return localQueryRows(store, offset, length, filter, search)
                        if (!connected(client)) {
                            throw IllegalStateException("Waiting for the remote resolver…")
                        }
                        val remoteClient = client
                            ?: throw IllegalStateException("Waiting for the remote resolver…")
                        try {
                            return remoteClient.queries(offset, length, filter, search).map { row ->
                                QueryRow(
                                    row.domain, row.at,
                                    if (row.clientName.isEmpty()) row.client else row.clientName,
                                    row.client, row.type, row.status, row.blocked, row.upstream,
                                    row.category, row.ms, row.rule, "",
                                )
                            }
                        } catch (e: Exception) {
                            throw IllegalStateException(e.message, e)
                        }
                    }

                    override fun export(filter: Int, search: String) {
                        SwingUtilities.invokeLater { exportQueries(client, filter, search) }
                    }

                    override fun copy(domain: String) {
                        SystemIntegration.copy(domain)
                        this@ControlPanel.setStatus("Copied $domain")
                    }

                    override fun rule(domain: String, allow: Boolean) {
                        if (remote) {
                            if (connected(client)) {
                                app.companionAddRule(allow, "exact", domain)
                            }
                        } else {
                            filter?.addRule(allow, FilterEngine.EXACT, domain)
                            this@ControlPanel.setStatus(
                                (if (allow) "Allowed " else "Blocked ") + domain,
                            )
                        }
                    }
                },
                if (remote) "Remote resolver · 30 days of history" else "This device · 30 days of history",
                if (remote) "Export" else "Export CSV",
            )
        }

        private fun connected(client: CompanionClient?): Boolean {
            return client != null && client === app.companion() && app.companionConnected()
        }

        private fun localQueryRows(
            store: StatsStore?, offset: Int, length: Int, mode: Int, search: String,
        ): List<QueryRow> {
            if (store == null) return emptyList()
            val needle = search.lowercase(Locale.US)
            return store.logPage(offset, length) { entry ->
                (mode != 1 || entry.blocked) && (mode != 2 || !entry.blocked) &&
                    (needle.isEmpty() ||
                        entry.domain.lowercase(Locale.US).contains(needle) ||
                        entry.client.lowercase(Locale.US).contains(needle) ||
                        DnsService.clientName(entry.client).lowercase(Locale.US).contains(needle))
            }.map { entry ->
                QueryRow(
                    entry.domain, entry.at,
                    DnsService.clientName(entry.client), entry.client, entry.typeName(),
                    entry.status, entry.blocked, entry.upstream, entry.category,
                    entry.ms.toDouble(), entry.rule, DnsPacket.rcodeName(entry.rcode),
                )
            }
        }

        private fun exportQueries(client: CompanionClient?, mode: Int, search: String) {
            if (remote && !connected(client)) return
            var json = false
            if (remote) {
                val format = JOptionPane.showOptionDialog(
                    this@ControlPanel,
                    "Export filtered queries as:", "Export queries", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.PLAIN_MESSAGE, null, arrayOf<Any>("CSV", "JSON"), "CSV",
                )
                if (format < 0) return
                json = format == 1
            }
            val chooser = JFileChooser()
            chooser.selectedFile = File(
                if (remote) {
                    "holeshield-remote-queries." + (if (json) "json" else "csv")
                } else {
                    "holeshield-queries.csv"
                },
            )
            if (chooser.showSaveDialog(this@ControlPanel) != JFileChooser.APPROVE_OPTION) return
            val file = chooser.selectedFile
            val exportJson = json
            val store = stats
            app.inBackground(
                {
                    try {
                        val data = if (remote) {
                            client?.exportQueries(exportJson, mode, search) ?: ""
                        } else {
                            store?.exportCsv(mode, search) ?: ""
                        }
                        Files.writeString(file.toPath(), data)
                        SwingUtilities.invokeLater {
                            this@ControlPanel.setStatus("Exported ${file.name}")
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater {
                            SystemIntegration.showError(
                                this@ControlPanel,
                                "Could not export queries: ${e.message}",
                            )
                        }
                    }
                },
                null,
            )
        }
    }

    private class VerticalPanel(private val fillViewport: Boolean = false) :
        JPanel(), Scrollable {

        private var enterOffset = 0.0
        private var enterTween: Motion.Tween? = null

        init {
            isOpaque = false
            layout = if (fillViewport) BorderLayout(0, 12) else BoxLayout(this, BoxLayout.Y_AXIS)
            border = EmptyBorder(20, 24, 22, 24)
        }

        /** Eases the page content up into place after a navigation change. */
        fun playEnter() {
            enterTween?.stop()
            if (!isShowing) {
                enterOffset = 0.0
                repaint()
                return
            }
            enterOffset = ENTER_DISTANCE
            enterTween = Motion.tween(ENTER_DISTANCE, 0.0, 220, Motion.EASE_OUT) { value ->
                enterOffset = value
                repaint()
            }
        }

        override fun paintChildren(g: Graphics?) {
            if (enterOffset < 0.05) {
                super.paintChildren(g)
                return
            }
            val g2 = g?.create() as? Graphics2D ?: return
            g2.translate(0.0, enterOffset)
            super.paintChildren(g2)
            g2.dispose()
        }

        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

        override fun getScrollableUnitIncrement(
            visibleRect: Rectangle, orientation: Int, direction: Int,
        ): Int {
            return 18
        }

        override fun getScrollableBlockIncrement(
            visibleRect: Rectangle, orientation: Int, direction: Int,
        ): Int {
            return maxOf(100, visibleRect.height - 40)
        }

        override fun getScrollableTracksViewportWidth(): Boolean {
            return true
        }

        override fun getScrollableTracksViewportHeight(): Boolean {
            return fillViewport
        }

        companion object {
            /** Distance the page starts below its resting slot when it enters. */
            private const val ENTER_DISTANCE = 12.0
        }
    }

    private fun pageScroll(panel: VerticalPanel): JScrollPane {
        val scroll = Widgets.scroll(panel)
        scroll.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        scroll.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        scroll.verticalScrollBar.unitIncrement = 18
        return scroll
    }

    private fun add(page: VerticalPanel, component: JComponent, height: Int, gap: Int) {
        component.alignmentX = Component.LEFT_ALIGNMENT
        if (height > 0) {
            component.preferredSize = Dimension(100, height)
            component.maximumSize = Dimension(Int.MAX_VALUE, height)
            component.minimumSize = Dimension(100, height)
        } else {
            component.maximumSize =
                Dimension(Int.MAX_VALUE, component.preferredSize.height)
        }
        page.add(component)
        if (gap > 0) page.add(Box.createVerticalStrut(gap))
    }

    private fun card(top: Int, left: Int, bottom: Int, right: Int): Widgets.RoundedPanel {
        val panel = Widgets.RoundedPanel(BorderLayout())
        panel.border = EmptyBorder(top, left, bottom, right)
        return panel
    }

    private fun pageHeading(title: String, caption: String): JComponent {
        val heading = JPanel()
        heading.isOpaque = false
        heading.alignmentX = Component.LEFT_ALIGNMENT
        heading.layout = BoxLayout(heading, BoxLayout.Y_AXIS)
        heading.add(Widgets.label(title, 24f, Font.BOLD, 0))
        heading.add(Box.createVerticalStrut(3))
        heading.add(Widgets.label(caption, 12f, Font.PLAIN, 1))
        heading.maximumSize = Dimension(Int.MAX_VALUE, heading.preferredSize.height)
        return heading
    }

    private fun queryToolbar(
        search: JTextField, filterCombo: JComboBox<String>,
        refreshAction: Runnable, exportAction: Runnable,
    ): JComponent {
        val header = JPanel(BorderLayout(0, 12))
        header.isOpaque = false
        header.add(
            pageHeading(
                "Query log",
                if (app.isCompanion()) {
                    "Inspect lookups reported by the connected resolver."
                } else {
                    "Inspect DNS lookups recorded by this resolver."
                },
            ),
            BorderLayout.NORTH,
        )
        val toolbar = card(10, 12, 10, 12)
        val controls = JPanel(BorderLayout(10, 0))
        controls.isOpaque = false
        search.accessibleContext.accessibleName = "Search domain or client"
        controls.add(search, BorderLayout.CENTER)
        val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        actions.isOpaque = false
        filterCombo.accessibleContext.accessibleName = "Query status filter"
        actions.add(filterCombo)
        val refresh = Widgets.IconButton("refresh", "Refresh queries", Widgets.TONAL)
        refresh.addActionListener { refreshAction.run() }
        actions.add(refresh)
        val export = Widgets.PillButton(
            if (app.isCompanion()) "Export" else "Export CSV",
            "download", Widgets.OUTLINE,
        )
        export.addActionListener { exportAction.run() }
        actions.add(export)
        controls.add(actions, BorderLayout.EAST)
        toolbar.add(controls, BorderLayout.CENTER)
        header.add(toolbar, BorderLayout.CENTER)
        return header
    }

    private fun queryResults(table: JTable, count: JLabel): JComponent {
        val panel = card(0, 0, 0, 0)
        panel.setClipChildren(true)
        panel.add(Widgets.scrollSurface(table), BorderLayout.CENTER)
        val bar = JPanel(BorderLayout())
        bar.background = Theme.get().card
        bar.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.get().border),
            EmptyBorder(8, 14, 8, 14),
        )
        bar.add(count, BorderLayout.WEST)
        panel.add(bar, BorderLayout.SOUTH)
        return panel
    }

    /** The application icon, read from the jar so the About pane needs no path. */
    private fun appIcon(size: Int): ImageIcon? {
        var stream: InputStream? = null
        try {
            val input = javaClass.getResourceAsStream("/icon-master.png") ?: return null
            stream = input
            val source = ImageIO.read(input) ?: return null
            val scaled = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g = scaled.createGraphics()
            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            g.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_QUALITY,
            )
            g.drawImage(source, 0, 0, size, size, null)
            g.dispose()
            return ImageIcon(scaled)
        } catch (e: Exception) {
            return null
        } finally {
            try {
                stream?.close()
            } catch (ignored: Exception) {
            }
        }
    }

    /** Pins a fully built card to its natural height so its rows cannot be clipped. */
    private fun fitCard(card: Widgets.RoundedPanel) {
        val height = card.preferredSize.height
        card.preferredSize = Dimension(100, height)
        card.maximumSize = Dimension(Int.MAX_VALUE, height)
        relayout(card)
    }

    /** Re-measures a card whose content changed after it was first fitted. */
    private fun refit(card: Widgets.RoundedPanel) {
        card.preferredSize = null
        card.maximumSize = null
        SwingUtilities.invokeLater {
            card.revalidate()
            val height = card.preferredSize.height
            card.preferredSize = Dimension(100, height)
            card.maximumSize = Dimension(Int.MAX_VALUE, height)
            card.parent?.revalidate()
            card.repaint()
        }
    }

    /** Revalidates after the current event so a grown card is never clipped. */
    private fun relayout(card: JComponent) {
        SwingUtilities.invokeLater {
            card.revalidate()
            card.parent?.revalidate()
            card.repaint()
        }
    }

    // ------------------------------------------------------------------ overview

    private inner class OverviewPage : Page() {
        private val heroTitle = Widgets.label("Checking DNS protection…", 19f, Font.BOLD, 0)
        private val heroSub = Widgets.label("", 12f, Font.PLAIN, 1)
        private val upstreamChip = Widgets.label("", 10.5f, Font.BOLD, 1)
        private val portChip = Widgets.label("", 10.5f, Font.BOLD, 1)
        private val scheduleChip = Widgets.label("Always on", 10.5f, Font.BOLD, 1)
        private val pauseButton = Widgets.PillButton("Pause", "pause", Widgets.TONAL)
        private val totalCard = Widgets.StatCard("Total queries", "chart", 0)
        private val blockedCard = Widgets.StatCard("Blocked", "shield-check", 1)
        private val rateCard = Widgets.StatCard("Blocked rate", "filter", 2)
        private val gravityCard = Widgets.StatCard("Blocklist domains", "server", 0)
        private val chart = Widgets.ChartPanel()
        private val chartTitle = Widgets.label("Query activity", 15f, Font.BOLD, 0)
        private val chartSummary = Widgets.label("", 11.5f, Font.PLAIN, 1)
        private val topBlocked = Widgets.BarList()
        private val topClients = Widgets.BarList()
        private val types = Widgets.BarList()
        private val categories = Widgets.BarList()
        private var bottomRow: JPanel? = null
        private var categoryPanel: Widgets.RoundedPanel? = null
        private var range = "24h"
        private var chartTick = 0
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()
            page.add(pageHeading("Overview", "DNS protection and activity for this resolver."))
            page.add(Box.createVerticalStrut(16))
            page.add(hero())
            page.add(Box.createVerticalStrut(18))
            page.add(Widgets.section("ACTIVITY · LAST 30 DAYS"))
            page.add(Box.createVerticalStrut(6))
            page.add(stats())
            page.add(Box.createVerticalStrut(14))
            page.add(chartCard())
            page.add(Box.createVerticalStrut(14))
            page.add(bottom())
            page.add(Box.createVerticalStrut(14))
            page.add(categoryCard())
            scrollPane = pageScroll(page)
        }

        private fun hero(): JComponent {
            val card = card(16, 18, 16, 18)
            val left = JPanel()
            left.isOpaque = false
            left.alignmentX = Component.LEFT_ALIGNMENT
            left.layout = BoxLayout(left, BoxLayout.Y_AXIS)
            heroTitle.horizontalAlignment = SwingConstants.LEFT
            heroSub.horizontalAlignment = SwingConstants.LEFT
            left.add(flowLeft(heroTitle))
            heroSub.border = EmptyBorder(4, 0, 12, 0)
            left.add(flowLeft(heroSub))
            val chips = JPanel(FlowLayout(FlowLayout.LEFT, 7, 0))
            chips.isOpaque = false
            chips.add(chip("lock", upstreamChip))
            chips.add(chip("server", portChip))
            chips.add(chip("clock", scheduleChip))
            left.add(chips)
            card.add(left, BorderLayout.CENTER)

            val actions = JPanel()
            actions.isOpaque = false
            actions.layout = BoxLayout(actions, BoxLayout.Y_AXIS)
            actions.border = EmptyBorder(4, 0, 0, 0)
            pauseButton.alignmentX = Component.RIGHT_ALIGNMENT
            pauseButton.addActionListener { pauseAction() }
            actions.add(pauseButton)
            card.add(actions, BorderLayout.EAST)
            return card
        }

        private fun flowLeft(component: JComponent): JComponent {
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
            row.isOpaque = false
            row.add(component)
            return row
        }

        private fun chip(icon: String, label: JLabel): JComponent {
            val chip = Widgets.RoundedPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
            chip.setRadius(14)
            chip.setFill(Theme.get().surfaceAlt)
            chip.setBorderColor(Theme.get().border)
            chip.border = EmptyBorder(5, 10, 5, 10)
            chip.add(JLabel(Icons.icon(icon, 13, 2)))
            chip.add(label)
            return chip
        }

        private fun stats(): JComponent {
            val row = JPanel(GridLayout(1, 4, 14, 0))
            row.isOpaque = false
            row.alignmentX = Component.LEFT_ALIGNMENT
            row.add(totalCard)
            row.add(blockedCard)
            row.add(rateCard)
            row.add(gravityCard)
            row.preferredSize = Dimension(100, 112)
            row.maximumSize = Dimension(Int.MAX_VALUE, 112)
            return row
        }

        private fun chartCard(): JComponent {
            val card = card(18, 20, 14, 20)
            val head = JPanel(BorderLayout(10, 0))
            head.isOpaque = false
            val copy = JPanel()
            copy.isOpaque = false
            copy.layout = BoxLayout(copy, BoxLayout.Y_AXIS)
            copy.add(chartTitle)
            chartSummary.border = EmptyBorder(2, 0, 0, 0)
            copy.add(chartSummary)
            head.add(copy, BorderLayout.CENTER)

            val ranges = Widgets.SegmentedControl(arrayOf("Live", "24h", "Week", "Month"), 1)
            ranges.setOnChange { index ->
                range = if (index == 0) {
                    "live"
                } else if (index == 1) {
                    "24h"
                } else if (index == 2) {
                    "week"
                } else {
                    "month"
                }
                refreshChart()
            }
            head.add(ranges, BorderLayout.EAST)
            card.add(head, BorderLayout.NORTH)
            chart.border = EmptyBorder(8, 0, 0, 0)
            card.add(chart, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 258)
            card.maximumSize = Dimension(Int.MAX_VALUE, 280)
            return card
        }

        private fun bottom(): JComponent {
            val row = JPanel(GridLayout(1, 3, 14, 0))
            row.isOpaque = false
            row.alignmentX = Component.LEFT_ALIGNMENT
            row.add(listCard("Top blocked", "Most blocked lookups", topBlocked))
            row.add(listCard("Top clients", "Devices using this resolver", topClients))
            row.add(listCard("Query types", "A, AAAA, HTTPS and more", types))
            row.preferredSize = Dimension(100, 236)
            row.maximumSize = Dimension(Int.MAX_VALUE, 236)
            bottomRow = row
            return row
        }

        private fun listCard(title: String, subtitle: String, list: Widgets.BarList): JComponent {
            val card = card(18, 20, 14, 20)
            card.add(Widgets.header(title, subtitle, null), BorderLayout.NORTH)
            list.border = EmptyBorder(10, 0, 0, 0)
            card.add(list, BorderLayout.CENTER)
            return card
        }

        private fun categoryCard(): JComponent {
            val card = card(18, 20, 16, 20)
            card.add(
                Widgets.header(
                    "Blocked by category",
                    "Categories matched by gravity and custom rules", null,
                ),
                BorderLayout.NORTH,
            )
            categories.border = EmptyBorder(10, 0, 0, 0)
            card.add(categories, BorderLayout.CENTER)
            fitCard(card)
            categoryPanel = card
            return card
        }

        private fun pauseAction() {
            if (!app.isBlocking()) {
                app.resume()
                return
            }
            val popup = JPopupMenu()
            addPause(popup, "Pause 5 minutes", 5 * 60)
            addPause(popup, "Pause 30 minutes", 30 * 60)
            addPause(popup, "Pause 1 hour", 60 * 60)
            addPause(popup, "Pause until resumed", -1)
            popup.show(pauseButton, 0, pauseButton.height + 4)
        }

        private fun addPause(menu: JPopupMenu, label: String, seconds: Long) {
            val item = JMenuItem(label)
            item.addActionListener {
                if (seconds < 0) app.pause(0) else app.pause(seconds)
            }
            menu.add(item)
        }

        fun refreshHeaderOnly() {
            val running = app.isDnsRunning()
            val blocking = app.isBlocking()
            if (!running) {
                heroTitle.text = "DNS is stopped"
                heroSub.text = "Start the resolver to filter lookups on this network."
            } else if (blocking) {
                heroTitle.text = "Protection is active"
                heroSub.text = "Every lookup is checked against gravity and your rules."
            } else {
                heroTitle.text = "Blocking is paused"
                heroSub.text = "DNS still resolves, but filtering is temporarily off."
            }
            pauseButton.text = if (blocking) "Pause" else "Resume"
            pauseButton.isEnabled = running
            val warning = app.upstreamWarning()
            upstreamChip.text = if (warning.isEmpty()) prefs.upstreamLabel() else "Plain DNS fallback"
            upstreamChip.toolTipText = if (warning.isEmpty()) null else warning
            portChip.text = "Port ${app.dnsPort()}"
            scheduleChip.text = "Always on"
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            refreshHeaderOnly()
            val store = stats ?: return
            val engine = filter ?: return
            totalCard.setValue(DesktopApp.formatNumber(store.queries()))
            blockedCard.setValue(DesktopApp.formatNumber(store.blocked()))
            rateCard.setValue(String.format(Locale.US, "%.1f%%", store.rate()))
            gravityCard.setValue(DesktopApp.formatNumber(engine.blockedCount().toLong()))
            totalCard.setHint("${DesktopApp.formatNumber(store.uniqueDomains().toLong())} unique domains")
            blockedCard.setHint("By gravity and rules")
            rateCard.setHint("Share of all queries")
            gravityCard.setHint("Across ${engine.listUrls().size} sources")
            topBlocked.setData(store.topDomains(true, 6), "No blocked lookups yet.")
            topBlocked.setDanger(true)
            val clients = mutableListOf<StatsStore.Top>()
            for (top in store.topClients(6)) {
                val name = DnsService.clientName(top.key)
                clients.add(
                    StatsStore.Top(
                        if (name == top.key) top.key else name + " · " + top.key,
                        top.count,
                    ),
                )
            }
            topClients.setData(clients, "No clients yet.")
            types.setData(store.queryTypes(), "No queries yet.")
            categories.setData(store.categoryCounts(), "No blocked lookups yet.")
            resizeListCards()
            if (chartTick++ % 2 == 0) refreshChart()
        }

        /** Keeps the bar cards tall enough for every row they now show. */
        private fun resizeListCards() {
            bottomRow?.let { row ->
                var height = 236
                for (child in row.components) {
                    if (child is Widgets.RoundedPanel) {
                        fitCard(child)
                        height = maxOf(height, child.preferredSize.height)
                    }
                }
                row.preferredSize = Dimension(100, height)
                row.maximumSize = Dimension(Int.MAX_VALUE, height)
                row.revalidate()
                row.parent?.revalidate()
            }
            categoryPanel?.let { panel -> fitCard(panel) }
        }

        private fun refreshChart() {
            val store = stats ?: return
            val data = store.chart(range)
            chart.setData(data, range)
            var total = 0L
            var blocked = 0L
            for (bucket in data) {
                total += bucket.queries
                blocked += bucket.blocked
            }
            chartTitle.text = when (range) {
                "live" -> "Live · last 30 minutes"
                "week" -> "Last 7 days"
                "month" -> "Last 30 days"
                else -> "Last 24 hours"
            }
            chartSummary.text = "${DesktopApp.formatNumber(total)} queries · " +
                "${DesktopApp.formatNumber(blocked)} blocked · " +
                String.format(
                    Locale.US, "%.1f%%",
                    if (total == 0L) 0.0 else blocked * 100.0 / total,
                )
        }
    }

    // ---------------------------------------------------------------- companion

    private inner class CompanionPage : Page() {
        private val heroTitle = Widgets.label("Companion console", 22f, Font.BOLD, 0)
        private val heroSub = Widgets.label("", 12f, Font.PLAIN, 1)
        private val serverChip = Widgets.label("", 10.5f, Font.BOLD, 1)
        private val accountChip = Widgets.label("", 10.5f, Font.BOLD, 1)
        private val modeChip = Widgets.label("Remote dashboard", 10.5f, Font.BOLD, 1)
        private val totalCard = Widgets.StatCard("Queries", "chart", 0)
        private val blockedCard = Widgets.StatCard("Blocked", "shield-check", 1)
        private val allowedCard = Widgets.StatCard("Allowed", "shield-check", 0)
        private val clientsCard = Widgets.StatCard("Active clients", "server", 0)
        private val rateCard = Widgets.StatCard("Blocked rate", "filter", 2)
        private val gravityCard = Widgets.StatCard("Domains blocked", "server", 0)
        private val blockingButton =
            Widgets.PillButton("Pause blocking", "pause", Widgets.TONAL)
        private val updateButton =
            Widgets.PillButton("Update blocklists", "refresh", Widgets.OUTLINE)
        private val categories = Widgets.BarList()
        private var companionCategoryPanel: Widgets.RoundedPanel? = null
        private val details = Widgets.label("", 12f, Font.PLAIN, 1)
        private val state = Widgets.label("", 11.5f, Font.PLAIN, 2)
        private val chart = Widgets.ChartPanel()
        private val chartSummary = Widgets.label("", 11.5f, Font.PLAIN, 1)
        private val topBlocked = Widgets.BarList()
        private val topAllowed = Widgets.BarList()
        private val topClients = Widgets.BarList()
        private val types = Widgets.BarList()
        private val upstreams = Widgets.BarList()
        private val coverage = Widgets.label("", 11.5f, Font.PLAIN, 1)
        private var coveragePanel: Widgets.RoundedPanel? = null
        private var topsRowPanel: JPanel? = null
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()
            page.add(hero())
            page.add(Box.createVerticalStrut(14))
            page.add(stats())
            page.add(Box.createVerticalStrut(14))
            page.add(controls())
            page.add(Box.createVerticalStrut(14))
            page.add(chartCard())
            page.add(Box.createVerticalStrut(14))
            page.add(topsRow())
            page.add(Box.createVerticalStrut(14))
            page.add(categoryCard())
            page.add(Box.createVerticalStrut(14))
            page.add(coverageCard())
            page.add(Box.createVerticalStrut(14))
            page.add(detailsCard())
            scrollPane = pageScroll(page)
        }

        private fun chartCard(): JComponent {
            val card = card(18, 20, 14, 20)
            val head = JPanel(BorderLayout(10, 0))
            head.isOpaque = false
            val copy = JPanel()
            copy.isOpaque = false
            copy.layout = BoxLayout(copy, BoxLayout.Y_AXIS)
            copy.add(Widgets.label("Query activity", 15f, Font.BOLD, 0))
            chartSummary.border = EmptyBorder(2, 0, 0, 0)
            copy.add(chartSummary)
            head.add(copy, BorderLayout.CENTER)
            val ranges = listOf("live", "24h", "week", "month")
            val rangeControl = Widgets.SegmentedControl(
                arrayOf("Live", "24h", "Week", "Month"),
                ranges.indexOf(app.companionRange()),
            )
            rangeControl.setOnChange { index ->
                app.setCompanionRange(ranges[index])
                refreshMirror(app.companionDashboard())
            }
            head.add(rangeControl, BorderLayout.EAST)
            card.add(head, BorderLayout.NORTH)
            card.add(chart, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 330)
            card.maximumSize = Dimension(Int.MAX_VALUE, 340)
            return card
        }

        private fun topsRow(): JComponent {
            val row = JPanel(GridLayout(0, 3, 14, 12))
            row.isOpaque = false
            row.alignmentX = Component.LEFT_ALIGNMENT
            row.add(barCard("Top blocked", "Most blocked lookups", topBlocked, true))
            row.add(barCard("Top permitted", "Non-blocked lookups", topAllowed, false))
            row.add(barCard("Top clients", "Devices using the resolver", topClients, false))
            row.add(barCard("Query types", "A, AAAA, HTTPS and more", types, false))
            row.add(barCard("Upstreams", "Where lookups were answered", upstreams, false))
            row.preferredSize = Dimension(100, 236)
            row.maximumSize = Dimension(Int.MAX_VALUE, 236)
            topsRowPanel = row
            return row
        }

        /** Grows the four top cards to fit their longest list, so no row is cut off. */
        private fun fitTops() {
            val row = topsRowPanel ?: return
            var tallest = 0
            for (list in arrayOf(topBlocked, topAllowed, topClients, types, upstreams)) {
                tallest = maxOf(tallest, list.preferredSize.height)
            }
            val height = 2 * maxOf(200, tallest + 92) + 12
            row.preferredSize = Dimension(100, height)
            row.maximumSize = Dimension(Int.MAX_VALUE, height)
            relayout(row)
        }

        private fun barCard(
            title: String, sub: String, list: Widgets.BarList, danger: Boolean,
        ): JComponent {
            val card = card(16, 17, 14, 17)
            card.add(Widgets.header(title, sub, null), BorderLayout.NORTH)
            list.setDanger(danger)
            list.border = EmptyBorder(8, 0, 0, 0)
            card.add(list, BorderLayout.CENTER)
            return card
        }

        private fun coverageCard(): JComponent {
            val panel = card(16, 18, 16, 18)
            coveragePanel = panel
            panel.add(
                Widgets.header("List coverage", "Loaded gravity domains by category", null),
                BorderLayout.NORTH,
            )
            coverage.border = EmptyBorder(8, 2, 0, 0)
            coverage.verticalAlignment = SwingConstants.TOP
            panel.add(coverage, BorderLayout.CENTER)
            panel.preferredSize = Dimension(100, 244)
            panel.maximumSize = Dimension(Int.MAX_VALUE, 244)
            return panel
        }

        private fun hero(): JComponent {
            val card = card(22, 24, 22, 32)
            card.setShadow(true)
            val left = JPanel()
            left.isOpaque = false
            left.alignmentX = Component.LEFT_ALIGNMENT
            left.layout = BoxLayout(left, BoxLayout.Y_AXIS)
            left.add(Box.createVerticalGlue())
            heroTitle.horizontalAlignment = SwingConstants.LEFT
            heroSub.horizontalAlignment = SwingConstants.LEFT
            left.add(flowLeft(heroTitle))
            heroSub.border = EmptyBorder(4, 0, 12, 0)
            left.add(flowLeft(heroSub))
            val chips = JPanel(FlowLayout(FlowLayout.LEFT, 7, 0))
            chips.isOpaque = false
            chips.add(chip("server", serverChip))
            chips.add(chip("lock", accountChip))
            chips.add(chip("external", modeChip))
            left.add(chips)
            left.add(Box.createVerticalGlue())
            card.add(left, BorderLayout.CENTER)

            val actions = JPanel()
            actions.isOpaque = false
            actions.layout = BoxLayout(actions, BoxLayout.Y_AXIS)
            actions.border = EmptyBorder(4, 0, 0, 0)
            val openButton = Widgets.PillButton("Open dashboard", "external", Widgets.PRIMARY)
            val openSize = openButton.preferredSize
            openSize.width += 24
            openButton.preferredSize = openSize
            openButton.minimumSize = openSize
            openButton.maximumSize = openSize
            openButton.alignmentX = Component.RIGHT_ALIGNMENT
            openButton.addActionListener { app.openDashboard() }
            actions.add(Box.createVerticalGlue())
            actions.add(openButton)
            actions.add(Box.createVerticalStrut(8))
            val reconnect = Widgets.PillButton("Reconnect", "refresh", Widgets.OUTLINE)
            val reconnectSize = reconnect.preferredSize
            reconnectSize.width += 24
            reconnect.preferredSize = reconnectSize
            reconnect.minimumSize = reconnectSize
            reconnect.maximumSize = reconnectSize
            reconnect.alignmentX = Component.RIGHT_ALIGNMENT
            reconnect.addActionListener { app.reconnectCompanion() }
            actions.add(reconnect)
            actions.add(Box.createVerticalGlue())
            card.add(actions, BorderLayout.EAST)
            // Two stacked buttons need more height than the hero text, or the
            // top pill ends up hard against the rounded corner.
            card.preferredSize = Dimension(100, 170)
            card.maximumSize = Dimension(Int.MAX_VALUE, 170)
            return card
        }

        private fun flowLeft(component: JComponent): JComponent {
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
            row.isOpaque = false
            row.add(component)
            return row
        }

        private fun chip(icon: String, label: JLabel): JComponent {
            val chip = Widgets.RoundedPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
            chip.setRadius(14)
            chip.setFill(Theme.get().surfaceAlt)
            chip.setBorderColor(Theme.get().border)
            chip.border = EmptyBorder(5, 10, 5, 10)
            chip.add(JLabel(Icons.icon(icon, 13, 2)))
            chip.add(label)
            return chip
        }

        private fun stats(): JComponent {
            val row = JPanel(GridLayout(2, 3, 14, 12))
            row.isOpaque = false
            row.alignmentX = Component.LEFT_ALIGNMENT
            row.add(totalCard)
            row.add(blockedCard)
            row.add(allowedCard)
            row.add(rateCard)
            row.add(gravityCard)
            row.add(clientsCard)
            row.preferredSize = Dimension(100, 230)
            row.maximumSize = Dimension(Int.MAX_VALUE, 230)
            return row
        }

        private fun controls(): JComponent {
            val card = card(17, 18, 16, 18)
            card.add(
                Widgets.header(
                    "Remote controls",
                    "Changes are sent to the connected system, not to this computer",
                    null,
                ),
                BorderLayout.NORTH,
            )
            val body = JPanel()
            body.isOpaque = false
            body.layout = BoxLayout(body, BoxLayout.Y_AXIS)
            body.border = EmptyBorder(12, 0, 0, 0)
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
            row.isOpaque = false
            blockingButton.addActionListener {
                if (!app.isBlocking()) {
                    app.resume()
                } else {
                    val choices = JPopupMenu()
                    val labels = arrayOf(
                        "5 minutes", "30 minutes", "1 hour", "2 hours",
                        "6 hours", "12 hours", "24 hours", "Until resumed",
                    )
                    val durations = intArrayOf(300, 1800, 3600, 7200, 21600, 43200, 86400, 0)
                    for (i in durations.indices) {
                        val duration = durations[i]
                        val option = JMenuItem("Pause ${labels[i]}")
                        option.addActionListener { app.pause(duration.toLong()) }
                        choices.add(option)
                    }
                    choices.show(blockingButton, 0, blockingButton.height)
                }
            }
            row.add(blockingButton)
            val flush = Widgets.PillButton("Flush DNS cache", "trash", Widgets.OUTLINE)
            flush.addActionListener { app.flushCache() }
            row.add(flush)
            updateButton.addActionListener { app.updateLists() }
            row.add(updateButton)
            body.add(row)
            state.border = EmptyBorder(10, 4, 0, 0)
            body.add(state)
            card.add(body, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 156)
            card.maximumSize = Dimension(Int.MAX_VALUE, 176)
            return card
        }

        private fun categoryCard(): JComponent {
            val card = card(16, 17, 14, 17)
            companionCategoryPanel = card
            card.add(
                Widgets.header(
                    "Blocked by category",
                    "Category counts reported by the remote dashboard", null,
                ),
                BorderLayout.NORTH,
            )
            categories.setDanger(true)
            categories.border = EmptyBorder(10, 0, 0, 0)
            card.add(categories, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 210)
            card.maximumSize = Dimension(Int.MAX_VALUE, 230)
            return card
        }

        private fun detailsCard(): JComponent {
            val card = card(18, 20, 18, 20)
            card.add(
                Widgets.header(
                    "Connected system",
                    "Live details from the remote Hole Shield", null,
                ),
                BorderLayout.NORTH,
            )
            details.border = EmptyBorder(10, 2, 0, 0)
            card.add(details, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 300)
            card.maximumSize = Dimension(Int.MAX_VALUE, 360)
            return card
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            val client = app.companion()
            val snapshot = app.companionSnapshot()
            val connected = app.companionConnected()
            val address = if (client == null) {
                "not configured"
            } else if (client.display().isEmpty()) {
                "not configured"
            } else {
                client.display()
            }
            serverChip.text = address
            accountChip.text = if (connected) "signed in" else "not signed in"
            modeChip.text = "Remote dashboard"
            val blocking = app.isBlocking()
            blockingButton.text = if (blocking) "Pause blocking" else "Resume blocking"
            blockingButton.isEnabled = connected
            val dash = app.companionDashboard()
            val updating = app.isUpdating() || (dash != null && dash.listsUpdating)
            updateButton.isEnabled = connected && !updating
            refreshMirror(dash)

            if (snapshot == null) {
                heroTitle.text = if (connected) "Companion console" else "Companion offline"
                val error = app.companionError()
                heroSub.text = if (error.isEmpty()) {
                    "Connecting to the Hole Shield system on your network…"
                } else {
                    error
                }
                totalCard.setValue("—")
                blockedCard.setValue("—")
                allowedCard.setValue("—")
                clientsCard.setValue("—")
                rateCard.setValue("—")
                gravityCard.setValue("—")
                totalCard.setHint("")
                blockedCard.setHint("")
                rateCard.setHint("")
                gravityCard.setHint("")
                categories.setData(ArrayList(), "Waiting for the remote dashboard…")
                details.text = "No summary yet."
                state.text = if (connected) {
                    "Connected, waiting for the first summary."
                } else if (error.isEmpty()) {
                    "Connecting…"
                } else {
                    error
                }
                return
            }

            heroTitle.text = if (blocking) {
                "Remote protection is active"
            } else if (snapshot.scheduleEnabled && !snapshot.scheduleActive) {
                "Outside blocking hours"
            } else {
                "Remote blocking is paused"
            }
            val liveError = app.companionError()
            heroSub.text = if (liveError.isEmpty()) {
                "This console mirrors $address. " +
                    "Local DNS and the local dashboard stay off in companion mode."
            } else {
                liveError
            }
            totalCard.setValue(DesktopApp.formatNumber(snapshot.queries))
            blockedCard.setValue(DesktopApp.formatNumber(snapshot.blocked))
            allowedCard.setValue(
                snapshot.allowed?.let { DesktopApp.formatNumber(it) } ?: "—",
            )
            clientsCard.setValue(DesktopApp.formatNumber(snapshot.clients.toLong()))
            rateCard.setValue(String.format(Locale.US, "%.1f%%", snapshot.rate))
            gravityCard.setValue(DesktopApp.formatNumber(snapshot.gravityDomains))
            totalCard.setHint("${snapshot.uniqueDomains} domains")
            blockedCard.setHint("${snapshot.cached} cached")
            rateCard.setHint("${snapshot.errors} errors")
            gravityCard.setHint("${snapshot.categories.size} categories")

            val rows = mutableListOf<StatsStore.Top>()
            val order = arrayOf(
                "ads", "malware", "trackers", "adult",
                "piracy", "gambling", "dating", "social", "other",
            )
            for (key in order) {
                val count = snapshot.categories[key] ?: continue
                rows.add(
                    StatsStore.Top(
                        categoryLabel(key),
                        minOf(Int.MAX_VALUE.toLong(), count).toInt(),
                    ),
                )
            }
            coverage.text = categoryCoverage(rows)
            categories.setData(
                if (dash != null) tops(dash.blockedCategories) else ArrayList(),
                "No blocked category counts reported.",
            )
            val categoryHeight = maxOf(210, categories.preferredSize.height + 90)
            companionCategoryPanel?.let { panel ->
                if (panel.preferredSize.height != categoryHeight) {
                    panel.preferredSize = Dimension(100, categoryHeight)
                    panel.maximumSize = Dimension(Int.MAX_VALUE, categoryHeight)
                    relayout(panel)
                }
            }

            val updated = if (snapshot.lastUpdate > 0) relative(snapshot.lastUpdate) else "never"
            val host = dash?.host
            val info = StringBuilder("<html><body style='width:520px'>")
            info.append("Server: <b>").append(html(address)).append("</b><br>")
            info.append("Software: ").append(
                html(if (snapshot.name.isEmpty()) "Hole Shield" else snapshot.name),
            )
            info.append(if (snapshot.version.isEmpty()) "" else " " + html(snapshot.version))
            info.append("<br>")
            info.append("Clients seen: ").append(snapshot.clients)
            info.append(" · Gravity updated: ").append(updated).append("<br>")
            info.append("Schedule: ").append(
                if (snapshot.scheduleEnabled) html(snapshot.scheduleLabel) else "Always on",
            )
            info.append(" · Blocking: ").append(if (blocking) "enabled" else "paused")
            if (host != null && (host.hostname.isNotEmpty() || host.ip.isNotEmpty())) {
                info.append("<br>Host: ").append(html(host.hostname))
                    .append(if (host.ip.isEmpty()) "" else " · " + html(host.ip))
                    .append(" · web ").append(host.webPort)
                    .append(" · DNS ").append(host.dnsPort)
                    .append(if (host.dnsRunning) " (running)" else " (stopped)")
                info.append("<br>Dashboard: ")
                    .append(html(client?.dashboardUrl() ?: ""))
                info.append("<br>Web login: ").append(html(host.login))
                info.append("<br>Upstream: ").append(html(host.upstream))
                info.append("<br>Blocked response: ").append(html(host.blockedResponse))
                info.append(" · SafeSearch: ").append(if (host.safeSearch) "On" else "Off")
                if (host.upstreamWarning.isNotEmpty()) {
                    info.append("<br>Upstream note: ").append(html(host.upstreamWarning))
                }
                if (host.dnsNote.isNotEmpty()) {
                    info.append("<br>").append(html(host.dnsNote))
                }
            }
            if (snapshot.historyLoss > 0) {
                info.append("<br>Query history incomplete: ")
                    .append(DesktopApp.formatNumber(snapshot.historyLoss))
                    .append(" records not saved.")
            }
            details.text = info.append("</body></html>").toString()
            state.text = if (updating) {
                "Remote blocklist update in progress…"
            } else if (liveError.isNotEmpty()) {
                liveError
            } else if (!blocking && snapshot.blockingTimer > 0) {
                "Blocking resumes in ${(snapshot.blockingTimer + 59) / 60} min."
            } else {
                "Live view · updates automatically."
            }
        }

        private fun categoryLabel(key: String): String {
            if (key.isEmpty()) return "Other"
            return key[0].uppercaseChar().toString() + key.substring(1)
        }

        /** Draws the chart, top lists, coverage and host rows of the mirror. */
        private fun refreshMirror(dash: CompanionClient.Dashboard?) {
            val points = mutableListOf<StatsStore.Bucket>()
            var blockedRows: List<StatsStore.Top> = ArrayList()
            var clientRows: List<StatsStore.Top> = ArrayList()
            var typeRows: List<StatsStore.Top> = ArrayList()
            var upstreamRows: List<StatsStore.Top> = ArrayList()
            var total = 0L
            var blockedCount = 0L
            val rangeReady = dash != null && app.companionRange() == dash.range
            if (dash != null) {
                val history: List<CompanionClient.Point> =
                    if (rangeReady) dash.history else emptyList()
                for (point in history) {
                    points.add(StatsStore.Bucket(point.time, point.queries, point.blocked))
                    total += point.queries
                    blockedCount += point.blocked
                }
                blockedRows = tops(dash.topBlocked)
                topAllowed.setData(tops(dash.topAllowed), "No permitted lookups yet.")
                clientRows = tops(dash.topClients)
                typeRows = tops(dash.types)
                upstreamRows = tops(dash.upstreams)
            }
            chart.setData(points, app.companionRange())
            chartSummary.text = if (!rangeReady) {
                "Loading the selected range…"
            } else {
                "${DesktopApp.formatNumber(total)} queries · " +
                    "${DesktopApp.formatNumber(blockedCount)} blocked · " +
                    String.format(
                        Locale.US, "%.1f%%",
                        if (total == 0L) 0.0 else blockedCount * 100.0 / total,
                    )
            }
            topBlocked.setData(blockedRows, "No blocked lookups yet.")
            topClients.setData(clientRows, "No clients yet.")
            types.setData(typeRows, "No queries yet.")
            upstreams.setData(upstreamRows, "No upstream data yet.")
            fitTops()
        }

        private fun tops(source: List<CompanionClient.Top>): List<StatsStore.Top> {
            val rows = mutableListOf<StatsStore.Top>()
            for (top in source) {
                rows.add(
                    StatsStore.Top(
                        top.key,
                        minOf(Int.MAX_VALUE.toLong(), top.count).toInt(),
                    ),
                )
            }
            return rows
        }

        private fun categoryCoverage(rows: List<StatsStore.Top>): String {
            if (rows.isEmpty()) return "No blocklist coverage reported."
            val out = StringBuilder("<html>")
            for (row in rows) {
                out.append(html(row.key)).append(": <b>")
                    .append(DesktopApp.formatNumber(row.count.toLong())).append("</b><br>")
            }
            return out.append("</html>").toString()
        }

        private fun html(value: String?): String {
            if (value == null) return ""
            return value.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;")
        }
    }

    // ------------------------------------------------------ companion queries

    /** Remote query log, mirroring the web dashboard's query table. */
    private inner class CompanionQueriesPage : Page() {
        private val PAGE_SIZE = 150
        private val search = Widgets.field("Search domain or client", 24)
        private val filterCombo = Widgets.combo(
            arrayOf("All queries", "Blocked only", "Allowed only"), "All queries",
        )
        private val count = Widgets.label("", 11.5f, Font.PLAIN, 1)
        private val model = CompanionQueryModel()
        private var filterMode = 0
        private val table = JTable(model)
        private val debounce: Timer
        private val newer = Widgets.PillButton("Newer", null, Widgets.OUTLINE)
        private val older = Widgets.PillButton("Older", null, Widgets.OUTLINE)
        private var offset = 0
        private var request: Long = 0
        private var lastLoad: Long = 0
        private var loading = false
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel(true)
            page.add(queryToolbar(search, filterCombo, { load(false) }, { export() }), BorderLayout.NORTH)
            Widgets.styleTable(table)
            table.autoResizeMode = JTable.AUTO_RESIZE_ALL_COLUMNS
            val widths = intArrayOf(82, 128, 250, 84, 62, 112, 132, 58, 160)
            for (i in 0 until table.columnCount) {
                table.columnModel.getColumn(i).preferredWidth = widths[i]
                table.columnModel.getColumn(i).cellRenderer = QueryRenderer(i)
            }
            page.add(queryResults(table, count), BorderLayout.CENTER)
            val pagination = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
            pagination.isOpaque = false
            newer.isEnabled = false
            older.isEnabled = false
            newer.addActionListener {
                offset = maxOf(0, offset - PAGE_SIZE)
                load(false)
            }
            older.addActionListener {
                offset += PAGE_SIZE
                load(false)
            }
            pagination.add(newer)
            pagination.add(older)
            page.add(pagination, BorderLayout.SOUTH)
            scrollPane = pageScroll(page)
            table.addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent?) {
                    if (e != null) queryMenu(e)
                }

                override fun mouseReleased(e: MouseEvent?) {
                    if (e != null) queryMenu(e)
                }
            })

            debounce = Timer(280) { load(false) }
            debounce.isRepeats = false
            search.document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) {
                    searchChanged()
                }

                override fun removeUpdate(e: DocumentEvent?) {
                    searchChanged()
                }

                override fun changedUpdate(e: DocumentEvent?) {
                    searchChanged()
                }
            })
            filterCombo.addActionListener {
                filterMode = filterCombo.selectedIndex
                offset = 0
                load(false)
            }
        }

        private fun searchChanged() {
            request++
            loading = false
            offset = 0
            newer.isEnabled = false
            older.isEnabled = false
            debounce.restart()
        }

        private fun queryMenu(event: MouseEvent) {
            if (!event.isPopupTrigger) return
            val row = table.rowAtPoint(event.point)
            if (row < 0) return
            val query = model.rows[table.convertRowIndexToModel(row)]
            val popup = JPopupMenu()
            val action = JMenuItem(if (query.blocked) "Allow domain" else "Block domain")
            action.addActionListener {
                app.companionAddRule(query.blocked, "exact", query.domain)
            }
            popup.add(action)
            val copy = JMenuItem("Copy domain")
            copy.addActionListener { SystemIntegration.copy(query.domain) }
            popup.add(copy)
            popup.show(table, event.x, event.y)
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            load(true)
        }

        private fun load(automatic: Boolean) {
            val client = app.companion()
            if (client == null || !app.companionConnected()) {
                count.text = "Waiting for the remote resolver…"
                return
            }
            val viewport = table.parent as JViewport
            if (automatic && (currentPage != "Query log" || offset != 0 || loading ||
                    debounce.isRunning || viewport.viewPosition.y > 0 ||
                    System.currentTimeMillis() - lastLoad < 4000L)
            ) {
                return
            }
            debounce.stop()
            val token = ++request
            val start = offset
            val filter = filterMode
            val term = search.text.trim()
            loading = true
            lastLoad = System.currentTimeMillis()
            if (!automatic) {
                count.text = "Loading queries…"
                newer.isEnabled = false
                older.isEnabled = false
            }
            app.inBackground(
                {
                    try {
                        val rows = client.queries(start, PAGE_SIZE, filter, term)
                        SwingUtilities.invokeLater {
                            if (token == request && client === app.companion()) {
                                loading = false
                                if (!(automatic && viewport.viewPosition.y > 0)) {
                                    model.setRows(rows)
                                    if (!automatic) viewport.viewPosition = Point()
                                    count.text = if (rows.isEmpty()) {
                                        "No matching queries"
                                    } else {
                                        "Showing ${start + 1}–${start + rows.size}"
                                    }
                                    newer.isEnabled = start > 0
                                    older.isEnabled = rows.size == PAGE_SIZE
                                }
                            }
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater {
                            if (token == request && client === app.companion()) {
                                loading = false
                                count.text = "Could not load queries: ${e.message}"
                                newer.isEnabled = start > 0
                            }
                        }
                    }
                },
                null,
            )
        }

        private fun export() {
            val client = app.companion()
            if (client == null || !app.companionConnected()) return
            val format = JOptionPane.showOptionDialog(
                this@ControlPanel, "Export filtered queries as:",
                "Export queries", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE,
                null, arrayOf<Any>("CSV", "JSON"), "CSV",
            )
            if (format < 0) return
            val json = format == 1
            val chooser = JFileChooser()
            chooser.selectedFile =
                File("holeshield-remote-queries." + (if (json) "json" else "csv"))
            if (chooser.showSaveDialog(this@ControlPanel) != JFileChooser.APPROVE_OPTION) {
                return
            }
            val file = chooser.selectedFile
            val term = search.text.trim()
            val filter = filterMode
            app.inBackground(
                {
                    try {
                        Files.writeString(file.toPath(), client.exportQueries(json, filter, term))
                        SwingUtilities.invokeLater {
                            this@ControlPanel.setStatus("Exported ${file.name}")
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater {
                            SystemIntegration.showError(
                                this@ControlPanel,
                                "Could not export queries: ${e.message}",
                            )
                        }
                    }
                },
                null,
            )
        }
    }

    /** Table model over the remote query log. */
    private class CompanionQueryModel : AbstractTableModel() {
        var rows: List<CompanionClient.Query> = ArrayList()

        @JvmName("updateRows")
        fun setRows(rows: List<CompanionClient.Query>?) {
            val next: List<CompanionClient.Query> = rows ?: ArrayList()
            if (sameRows(next)) return
            this.rows = next
            fireTableDataChanged()
        }

        /** IDs are page positions, not stable row identifiers. */
        private fun sameRows(next: List<CompanionClient.Query>): Boolean {
            if (next.size != rows.size) return false
            for (i in next.indices) {
                val a = next[i]
                val b = rows[i]
                if (a.at != b.at || a.blocked != b.blocked || a.ms != b.ms ||
                    a.domain != b.domain || a.client != b.client ||
                    a.type != b.type || a.status != b.status ||
                    a.clientName != b.clientName || a.category != b.category ||
                    a.upstream != b.upstream || a.rule != b.rule
                ) {
                    return false
                }
            }
            return true
        }

        override fun getRowCount(): Int = rows.size

        override fun getColumnCount(): Int = COLUMNS.size

        override fun getColumnName(column: Int): String = COLUMNS[column]

        override fun getValueAt(row: Int, column: Int): Any? {
            val q = rows[row]
            return when (column) {
                0 -> CLOCK.format(Date(q.at))
                1 -> if (q.clientName.isEmpty() || q.clientName == q.client) {
                    q.client
                } else {
                    q.clientName + " · " + q.client
                }
                2 -> q.domain
                3 -> if (q.category.isEmpty()) {
                    if (q.blocked) "Gravity" else "—"
                } else {
                    q.category
                }
                4 -> q.type
                5 -> q.status
                6 -> if (q.upstream.isEmpty()) "—" else q.upstream
                7 -> String.format(Locale.US, "%.1f", q.ms)
                8 -> if (q.rule.isEmpty()) "—" else q.rule
                else -> ""
            }
        }

        companion object {
            private val COLUMNS = arrayOf(
                "Time", "Client", "Domain", "Category", "Type", "Status",
                "Upstream", "ms", "Rule",
            )
            private val CLOCK = SimpleDateFormat("HH:mm:ss", Locale.US)
        }
    }

    // --------------------------------------------------- companion blocklists

    /** Remote blocklists: gravity, categories and sources. */
    private inner class CompanionListsPage : Page() {
        private val gravityLine = Widgets.label("", 12f, Font.PLAIN, 1)
        private val gravityHint = Widgets.label("", 11f, Font.PLAIN, 6)
        private val update = Widgets.PillButton("Update now", "refresh", Widgets.PRIMARY)
        private val categoryRows = JPanel()
        private val sourceModel = SourceModel()
        private val sourceTable = JTable(sourceModel)
        private val categoryToggles: MutableMap<String, Widgets.ToggleSwitch> = LinkedHashMap()
        private val categoryLevels: MutableMap<String, JComboBox<String>> = LinkedHashMap()
        private val newSource = Widgets.field("https://example.com/hosts.txt", 30)
        private var sourceSignature = ""
        private var updatingCategories = false
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()
            page.add(gravityCard())
            page.add(Box.createVerticalStrut(14))
            page.add(categoriesCard())
            page.add(Box.createVerticalStrut(14))
            page.add(sourcesCard())
            page.add(Box.createVerticalStrut(14))
            page.add(addSourceCard())
            scrollPane = pageScroll(page)
        }

        private fun gravityCard(): JComponent {
            val card = card(18, 18, 18, 26)
            card.add(
                Widgets.header(
                    "Gravity database",
                    "The remote system's merged blocklist index", null,
                ),
                BorderLayout.NORTH,
            )
            val body = JPanel(BorderLayout(10, 0))
            body.isOpaque = false
            body.border = EmptyBorder(12, 0, 0, 0)
            val copy = JPanel()
            copy.isOpaque = false
            copy.layout = BoxLayout(copy, BoxLayout.Y_AXIS)
            copy.add(gravityLine)
            gravityHint.border = EmptyBorder(4, 0, 0, 0)
            copy.add(gravityHint)
            body.add(copy, BorderLayout.CENTER)
            update.addActionListener { app.updateLists() }
            body.add(update, BorderLayout.EAST)
            card.add(body, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 120)
            card.maximumSize = Dimension(Int.MAX_VALUE, 130)
            return card
        }

        private fun categoriesCard(): JComponent {
            val card = card(18, 18, 18, 18)
            card.add(
                Widgets.header(
                    "Categories",
                    "Turn a remote category on or off without rebuilding the index", null,
                ),
                BorderLayout.NORTH,
            )
            categoryRows.isOpaque = false
            categoryRows.layout = BoxLayout(categoryRows, BoxLayout.Y_AXIS)
            categoryRows.border = EmptyBorder(10, 0, 0, 0)
            val labels = arrayOf(
                "Ads", "Trackers", "Malware", "Adult",
                "Piracy", "Gambling", "Dating", "Social media",
            )
            for (i in Blocklists.CATEGORY_KEYS.indices) {
                val key = Blocklists.CATEGORY_KEYS[i]
                val toggle = Widgets.ToggleSwitch(false)
                toggle.setOnChange { value -> app.companionSetCategory(key, value) }
                categoryToggles[key] = toggle
                val level = Widgets.combo(arrayOf("Lite", "Medium", "Maximum"), "Maximum")
                level.preferredSize = Dimension(118, 28)
                level.addActionListener {
                    if (!updatingCategories) {
                        val choice = level.selectedItem?.toString() ?: "Maximum"
                        app.companionSetCategoryLevel(
                            key,
                            if (choice == "Lite") "lite" else if (choice == "Medium") "medium" else "max",
                        )
                    }
                }
                categoryLevels[key] = level

                val row = JPanel(BorderLayout(10, 0))
                row.isOpaque = false
                row.alignmentX = Component.LEFT_ALIGNMENT
                row.maximumSize = Dimension(Int.MAX_VALUE, 40)
                row.border = EmptyBorder(5, 0, 5, 0)
                val left = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0))
                left.isOpaque = false
                left.add(toggle)
                left.add(Widgets.label(labels[i], 12.5f, Font.BOLD, 0))
                row.add(left, BorderLayout.WEST)
                row.add(level, BorderLayout.EAST)
                categoryRows.add(row)
            }
            card.add(categoryRows, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 400)
            card.maximumSize = Dimension(Int.MAX_VALUE, 420)
            return card
        }

        private fun sourcesCard(): JComponent {
            val card = card(18, 18, 18, 18)
            card.add(
                Widgets.header("Blocklist sources", "Lists the remote system downloads", null),
                BorderLayout.NORTH,
            )
            Widgets.styleTable(sourceTable)
            val widths = intArrayOf(430, 90, 220)
            for (i in 0 until sourceTable.columnCount) {
                sourceTable.columnModel.getColumn(i).preferredWidth = widths[i]
                sourceTable.columnModel.getColumn(i).cellRenderer = SourceRenderer(i)
            }
            val list = Widgets.scroll(sourceTable)
            list.preferredSize = Dimension(100, 280)
            card.add(list, BorderLayout.CENTER)
            val footer = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 6))
            footer.isOpaque = false
            val remove = Widgets.PillButton("Remove selected", "trash", Widgets.GHOST)
            remove.addActionListener { removeSelectedSource() }
            footer.add(remove)
            card.add(footer, BorderLayout.SOUTH)
            card.preferredSize = Dimension(100, 390)
            card.maximumSize = Dimension(Int.MAX_VALUE, 390)
            return card
        }

        private fun removeSelectedSource() {
            val row = sourceTable.selectedRow
            if (row < 0) {
                setStatus("Select a blocklist source first.")
                return
            }
            val source = sourceModel.rows[sourceTable.convertRowIndexToModel(row)]
            app.companionRemoveList(source.id, source.address)
        }

        /** The add field lives in its own card so a long list cannot clip it. */
        private fun addSourceCard(): JComponent {
            val card = card(18, 18, 18, 18)
            card.add(
                Widgets.header("Add a source", "Downloads start on the next update", null),
                BorderLayout.NORTH,
            )
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            row.isOpaque = false
            row.add(newSource)
            val add = Widgets.PillButton("Add source", "plus", Widgets.TONAL)
            add.addActionListener {
                val value = newSource.text.trim()
                if (!value.startsWith("http://") && !value.startsWith("https://")) {
                    setStatus("Enter an http(s) blocklist URL.")
                } else {
                    app.companionAddList(value)
                    newSource.text = ""
                }
            }
            row.add(add)
            card.add(row, BorderLayout.CENTER)
            card.preferredSize = Dimension(100, 118)
            card.maximumSize = Dimension(Int.MAX_VALUE, 128)
            return card
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            val dash = app.companionDashboard()
            val snapshot = app.companionSnapshot()
            val updating = app.isUpdating() || (dash != null && dash.listsUpdating)
            update.isEnabled = app.companionConnected() && !updating
            if (snapshot != null) {
                gravityLine.text = "${DesktopApp.formatNumber(snapshot.gravityDomains)} domains · " +
                    "${snapshot.categories.size} categories"
                gravityHint.text = if (updating) {
                    "Fetching remote blocklists…"
                } else if (snapshot.lastUpdate > 0) {
                    "Last updated ${relative(snapshot.lastUpdate)}"
                } else {
                    "No update has run yet."
                }
            } else {
                gravityLine.text = "Waiting for the remote dashboard…"
                gravityHint.text = ""
            }
            if (dash == null) return
            for ((key, toggle) in categoryToggles) {
                val on = dash.categories[key]
                toggle.setSelected(on == true)
            }
            updatingCategories = true
            try {
                for ((key, combo) in categoryLevels) {
                    val level = dash.levels[key]
                    val label = when (level) {
                        "lite" -> "Lite"
                        "medium" -> "Medium"
                        else -> "Maximum"
                    }
                    if (label != combo.selectedItem) {
                        combo.selectedItem = label
                    }
                }
            } finally {
                updatingCategories = false
            }
            val signature = signature(dash.sources)
            if (signature != sourceSignature) {
                val selected = sourceTable.selectedRow
                val address = if (selected < 0) {
                    ""
                } else {
                    sourceModel.rows[sourceTable.convertRowIndexToModel(selected)].address
                }
                sourceSignature = signature
                sourceModel.setRows(dash.sources)
                for (i in dash.sources.indices) {
                    if (dash.sources[i].address != address) continue
                    val view = sourceTable.convertRowIndexToView(i)
                    if (view >= 0) sourceTable.setRowSelectionInterval(view, view)
                    break
                }
            }
        }

        private fun signature(sources: List<CompanionClient.Source>): String {
            val out = StringBuilder()
            for (source in sources) {
                out.append(source.id).append(source.address).append(source.checked)
                    .append(source.ok).append(source.count).append(source.progress)
                    .append(source.error).append('|')
            }
            return out.toString()
        }
    }

    /** Table model over the remote blocklist sources. */
    private class SourceModel : AbstractTableModel() {
        var rows: List<CompanionClient.Source> = ArrayList()

        @JvmName("updateRows")
        fun setRows(rows: List<CompanionClient.Source>?) {
            this.rows = rows ?: ArrayList()
            fireTableDataChanged()
        }

        override fun getRowCount(): Int = rows.size

        override fun getColumnCount(): Int = COLUMNS.size

        override fun getColumnName(column: Int): String = COLUMNS[column]

        override fun getValueAt(row: Int, column: Int): Any? {
            val source = rows[row]
            return when (column) {
                0 -> source.address
                1 -> if (source.checked && source.ok) {
                    DesktopApp.formatNumber(source.count)
                } else {
                    "—"
                }
                2 -> if (source.progress.isNotEmpty()) {
                    val state = source.progress.lowercase(Locale.US)
                    state[0].uppercaseChar().toString() + state.substring(1)
                } else if (!source.checked) {
                    "Not fetched"
                } else if (source.ok) {
                    "OK"
                } else if (source.error.isEmpty()) {
                    "Failed"
                } else {
                    "Failed · " + source.error
                }
                else -> ""
            }
        }

        companion object {
            private val COLUMNS = arrayOf("Address", "Domains", "Status")
        }
    }

    private class SourceRenderer(private val column: Int) : DefaultTableCellRenderer() {

        init {
            isOpaque = true
            border = EmptyBorder(0, 11, 0, 8)
        }

        override fun getTableCellRendererComponent(
            table: JTable?, value: Any?, selected: Boolean, focus: Boolean, row: Int, column: Int,
        ): Component {
            super.getTableCellRendererComponent(table, value, selected, focus, row, column)
            val t = Theme.get()
            background = if (selected) {
                t.accentSoft
            } else if (row % 2 == 0) {
                t.surface
            } else {
                t.surfaceAlt
            }
            foreground = t.text
            font = if (this.column == 0) Theme.mono(11.5f) else Theme.font(11.5f)
            if (this.column == 1) foreground = t.muted
            if (this.column == 2) {
                font = Theme.font(10.5f, Font.BOLD)
                val status = value?.toString() ?: ""
                foreground = if (status.startsWith("Failed")) {
                    t.danger
                } else if (status == "OK" || status == "Fetching") {
                    t.accent
                } else {
                    t.muted
                }
            }
            toolTipText = value?.toString()
            return this
        }
    }

    // -------------------------------------------------------- companion rules

    /** Remote allow and block rules. */
    private inner class CompanionRulesPage : Page() {
        private val domain = Widgets.field("example.com", 24)
        private val kind = Widgets.combo(
            arrayOf("Exact domain", "Wildcard", "Regex"), "Exact domain",
        )
        private val action = Widgets.combo(arrayOf("Block", "Allow"), "Block")
        private val allowRows = JPanel()
        private val blockRows = JPanel()
        private var ruleSignature = ""
        private var allowPanel: Widgets.RoundedPanel? = null
        private var blockPanel: Widgets.RoundedPanel? = null
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()
            page.add(addCard())
            page.add(Box.createVerticalStrut(14))
            page.add(listsRow())
            scrollPane = pageScroll(page)
        }

        private fun addCard(): JComponent {
            val card = card(18, 18, 18, 18)
            card.add(
                Widgets.header("Add a rule", "Rules are applied on the remote system", null),
                BorderLayout.NORTH,
            )
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            row.isOpaque = false
            row.add(domain)
            row.add(kind)
            row.add(action)
            val add = Widgets.PillButton("Add rule", "plus", Widgets.PRIMARY)
            add.addActionListener {
                val value = domain.text.trim()
                if (value.isEmpty()) {
                    setStatus("Enter a domain or pattern first.")
                } else {
                    app.companionAddRule(action.selectedItem == "Allow", kindOf(), value)
                    domain.text = ""
                }
            }
            row.add(add)
            card.add(row, BorderLayout.CENTER)
            fitCard(card)
            return card
        }

        private fun kindOf(): String {
            val value = kind.selectedItem?.toString() ?: ""
            return if (value == "Wildcard") "wildcard" else if (value == "Regex") "regex" else "exact"
        }

        private fun listsRow(): JComponent {
            val row = JPanel(GridLayout(1, 2, 14, 0))
            row.isOpaque = false
            row.alignmentX = Component.LEFT_ALIGNMENT
            val allowed = ruleCard("Allowed domains", "Never filtered", allowRows)
            allowPanel = allowed
            val blocked = ruleCard("Blocked domains", "Always sinkholed", blockRows)
            blockPanel = blocked
            row.add(allowed)
            row.add(blocked)
            row.preferredSize = Dimension(100, 360)
            row.maximumSize = Dimension(Int.MAX_VALUE, 380)
            return row
        }

        private fun ruleCard(title: String, sub: String, rows: JPanel): Widgets.RoundedPanel {
            val card = card(18, 18, 18, 18)
            card.add(Widgets.header(title, sub, null), BorderLayout.NORTH)
            rows.isOpaque = false
            rows.layout = BoxLayout(rows, BoxLayout.Y_AXIS)
            rows.border = EmptyBorder(10, 0, 0, 0)
            card.add(rows, BorderLayout.CENTER)
            return card
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            val dash = app.companionDashboard() ?: return
            val signature = signature(dash)
            if (signature == ruleSignature) return
            ruleSignature = signature
            rebuild(allowRows, dash.allowed, true)
            rebuild(blockRows, dash.blocked, false)
            allowPanel?.let { panel -> fitCard(panel) }
            blockPanel?.let { panel -> fitCard(panel) }
        }

        private fun signature(dash: CompanionClient.Dashboard): String {
            val out = StringBuilder()
            for (rule in dash.allowed) {
                out.append('a').append(rule.kind).append(rule.domain).append('|')
            }
            for (rule in dash.blocked) {
                out.append('b').append(rule.kind).append(rule.domain).append('|')
            }
            return out.toString()
        }

        private fun rebuild(container: JPanel, rules: List<CompanionClient.Rule>, allow: Boolean) {
            container.removeAll()
            if (rules.isEmpty()) {
                container.add(Widgets.hint(if (allow) "No allow rules." else "No block rules."))
            }
            for (rule in rules) {
                val row = JPanel(BorderLayout(8, 0))
                row.isOpaque = false
                row.alignmentX = Component.LEFT_ALIGNMENT
                row.maximumSize = Dimension(Int.MAX_VALUE, 34)
                row.border = EmptyBorder(3, 0, 3, 0)
                val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
                left.isOpaque = false
                left.add(Widgets.label(rule.kind, 10f, Font.BOLD, 0))
                left.add(Widgets.label(rule.domain, 11.5f, Font.PLAIN, 0))
                row.add(left, BorderLayout.CENTER)
                val remove = Widgets.PillButton("", "trash", Widgets.GHOST)
                remove.preferredSize = Dimension(34, 30)
                remove.addActionListener {
                    app.companionRemoveRule(allow, rule.kind, rule.domain)
                }
                row.add(remove, BorderLayout.EAST)
                container.add(row)
            }
            container.revalidate()
            container.repaint()
        }
    }

    // ----------------------------------------------------------------- queries

    /** Table that explains itself when there is nothing to show. */
    private inner class QueryTable(model: QueryModel, private val unfiltered: BooleanSupplier) :
        JTable(model) {

        override fun paintComponent(g: Graphics?) {
            super.paintComponent(g)
            if (rowCount > 0) return
            val t = Theme.get()
            val message = if (unfiltered.getAsBoolean()) {
                "No queries yet. Lookups appear here while DNS is running."
            } else {
                "No queries match this filter."
            }
            val g2 = g?.create() as? Graphics2D ?: return
            g2.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
            )
            g2.setFont(Theme.font(12f))
            g2.setColor(t.faint)
            val fm: FontMetrics = g2.fontMetrics
            val y = maxOf(
                fm.ascent + 8,
                height / 2 - fm.height / 2 + fm.ascent,
            )
            g2.drawString(message, maxOf(12, (width - fm.stringWidth(message)) / 2), y)
            g2.dispose()
        }
    }

    private inner class QueriesPage : Page() {
        private val search = Widgets.field("Search domain or client", 24)
        private val filterCombo = Widgets.combo(
            arrayOf("All queries", "Blocked only", "Allowed only"), "All queries",
        )
        private val count = Widgets.label("", 11.5f, Font.PLAIN, 1)
        private val model = QueryModel()
        private var filterMode = 0
        private val table = QueryTable(model) {
            search.text.trim().isEmpty() && filterMode == 0
        }
        private val debounce: Timer
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel(true)
            page.add(queryToolbar(search, filterCombo, { refresh() }, { export() }), BorderLayout.NORTH)
            Widgets.styleTable(table)
            table.autoResizeMode = JTable.AUTO_RESIZE_ALL_COLUMNS
            table.columnModel.getColumn(0).preferredWidth = 82
            table.columnModel.getColumn(1).preferredWidth = 130
            table.columnModel.getColumn(2).preferredWidth = 250
            table.columnModel.getColumn(3).preferredWidth = 92
            table.columnModel.getColumn(4).preferredWidth = 62
            table.columnModel.getColumn(5).preferredWidth = 90
            table.columnModel.getColumn(6).preferredWidth = 96
            table.columnModel.getColumn(7).preferredWidth = 58
            table.columnModel.getColumn(8).preferredWidth = 160
            for (i in 0 until table.columnCount) {
                table.columnModel.getColumn(i).cellRenderer = QueryRenderer(i)
            }
            page.add(queryResults(table, count), BorderLayout.CENTER)

            table.addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent?) {
                    if (e != null) maybePopup(e)
                }

                override fun mouseReleased(e: MouseEvent?) {
                    if (e != null) maybePopup(e)
                }
            })
            table.addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent?) {
                    if (e != null && e.clickCount == 2) copySelectedDomain()
                }
            })

            debounce = Timer(280) { refresh() }
            debounce.isRepeats = false
            search.document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) {
                    debounce.restart()
                }

                override fun removeUpdate(e: DocumentEvent?) {
                    debounce.restart()
                }

                override fun changedUpdate(e: DocumentEvent?) {
                    debounce.restart()
                }
            })
            filterCombo.addActionListener {
                filterMode = filterCombo.selectedIndex
                refresh()
            }
            scrollPane = pageScroll(page)
        }

        private fun maybePopup(e: MouseEvent) {
            if (!e.isPopupTrigger) return
            val row = table.rowAtPoint(e.point)
            if (row < 0) return
            table.setRowSelectionInterval(row, row)
            val entry = model.rows[table.convertRowIndexToModel(row)]
            val popup = JPopupMenu()
            val allow = JMenuItem("Allow ${entry.domain}")
            allow.addActionListener {
                filter?.addRule(true, FilterEngine.EXACT, entry.domain)
                setStatus("Allowed ${entry.domain}")
                refresh()
            }
            val block = JMenuItem("Block ${entry.domain}")
            block.addActionListener {
                filter?.addRule(false, FilterEngine.EXACT, entry.domain)
                setStatus("Blocked ${entry.domain}")
                refresh()
            }
            val copy = JMenuItem("Copy domain")
            copy.addActionListener { SystemIntegration.copy(entry.domain) }
            popup.add(allow)
            popup.add(block)
            popup.addSeparator()
            popup.add(copy)
            popup.show(table, e.x, e.y)
        }

        private fun copySelectedDomain() {
            val row = table.selectedRow
            if (row < 0) return
            val entry = model.rows[table.convertRowIndexToModel(row)]
            SystemIntegration.copy(entry.domain)
            setStatus("Copied ${entry.domain}")
        }

        private fun export() {
            val chooser = JFileChooser()
            chooser.selectedFile = File("holeshield-queries.csv")
            if (chooser.showSaveDialog(this@ControlPanel) != JFileChooser.APPROVE_OPTION) {
                return
            }
            val file = chooser.selectedFile
            val store = stats ?: return
            try {
                val csv = store.exportCsv(filterMode, search.text.trim())
                Files.write(file.toPath(), csv.toByteArray(StandardCharsets.UTF_8))
                setStatus("Exported ${file.name}")
            } catch (e: Exception) {
                SystemIntegration.showError(
                    this@ControlPanel,
                    "Could not write the export: ${e.message}",
                )
            }
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            val store = stats ?: return
            val needle = search.text.trim().lowercase(Locale.US)
            val rows = mutableListOf<StatsStore.Entry>()
            for (entry in store.log(600)) {
                if (filterMode == 1 && !entry.blocked) continue
                if (filterMode == 2 && entry.blocked) continue
                if (needle.isNotEmpty() &&
                    !entry.domain.lowercase(Locale.US).contains(needle) &&
                    !entry.client.lowercase(Locale.US).contains(needle) &&
                    !DnsService.clientName(entry.client).lowercase(Locale.US).contains(needle)
                ) {
                    continue
                }
                rows.add(entry)
            }
            if (!sameRows(rows)) {
                val selected = selectedEntry()
                model.setRows(rows)
                restoreSelection(selected)
            }
            count.text = "${rows.size} shown"
        }

        /** Entries are shared with the log, so identity tells us what changed. */
        private fun sameRows(rows: List<StatsStore.Entry>): Boolean {
            val current = model.rows
            if (current.size != rows.size) return false
            for (i in rows.indices) {
                if (current[i] !== rows[i]) return false
            }
            return true
        }

        private fun selectedEntry(): StatsStore.Entry? {
            val row = table.selectedRow
            if (row < 0) return null
            return model.rows[table.convertRowIndexToModel(row)]
        }

        private fun restoreSelection(entry: StatsStore.Entry?) {
            if (entry == null) return
            for (i in model.rows.indices) {
                if (model.rows[i] === entry) {
                    val view = table.convertRowIndexToView(i)
                    table.setRowSelectionInterval(view, view)
                    return
                }
            }
        }
    }

    private class QueryModel : AbstractTableModel() {
        var rows: List<StatsStore.Entry> = ArrayList()

        @JvmName("updateRows")
        fun setRows(rows: List<StatsStore.Entry>?) {
            this.rows = rows ?: ArrayList()
            fireTableDataChanged()
        }

        override fun getRowCount(): Int = rows.size

        override fun getColumnCount(): Int = COLUMNS.size

        override fun getColumnName(column: Int): String = COLUMNS[column]

        override fun getValueAt(row: Int, column: Int): Any? {
            val e = rows[row]
            return when (column) {
                0 -> CLOCK.format(Date(e.at))
                1 -> {
                    val name = DnsService.clientName(e.client)
                    if (name == e.client) e.client else name
                }
                2 -> e.domain
                3 -> if (e.category.isEmpty()) {
                    if (e.blocked) "Gravity" else "—"
                } else {
                    e.category
                }
                4 -> e.typeName()
                5 -> e.status
                6 -> if (e.upstream.isEmpty()) "—" else e.upstream
                7 -> String.format(Locale.US, "%.1f", e.ms / 1000.0)
                8 -> if (e.rule.isEmpty()) "—" else e.rule
                else -> ""
            }
        }

        companion object {
            private val COLUMNS = arrayOf(
                "Time", "Client", "Domain", "Category", "Type", "Status",
                "Upstream", "ms", "Rule",
            )
            private val CLOCK = SimpleDateFormat("HH:mm:ss", Locale.US)
        }
    }

    private class QueryRenderer(private val column: Int) : DefaultTableCellRenderer() {

        init {
            isOpaque = true
            border = EmptyBorder(0, 11, 0, 8)
        }

        override fun getTableCellRendererComponent(
            table: JTable?, value: Any?, selected: Boolean, focus: Boolean, row: Int, column: Int,
        ): Component {
            super.getTableCellRendererComponent(table, value, selected, focus, row, column)
            val t = Theme.get()
            background = if (selected) t.accentSoft else if (row % 2 == 0) t.surface else t.surfaceAlt
            foreground = t.text
            font = Theme.font(12f)
            if (this.column == 0 || this.column == 7) {
                font = Theme.mono(11f)
                foreground = t.muted
            } else if (this.column == 2) {
                font = Theme.mono(11.5f)
            } else if (this.column == 3 || this.column == 4 || this.column == 8) {
                font = Theme.font(10.5f, Font.BOLD)
                foreground = t.muted
            } else if (this.column == 5) {
                val status = value?.toString() ?: ""
                font = Theme.font(10.5f, Font.BOLD)
                if (status == "BLOCKED") foreground = t.danger
                else if (status == "ALLOWED") foreground = t.accent
                else if (status == "ERROR") foreground = t.warn
                else foreground = t.muted
            } else if (this.column == 1) {
                foreground = t.muted
            }
            return this
        }
    }

    // ------------------------------------------------------------------- lists

    private inner class ListsPage : Page() {
        private val sourceCount = Widgets.label("", 11f, Font.PLAIN, 1)
        private val updateLabel = Widgets.label("", 11f, Font.PLAIN, 1)
        private val progress = JProgressBar()
        private val update = Widgets.PillButton("Update now", "refresh", Widgets.PRIMARY)
        private val url = Widgets.field("https://example.com/hosts.txt", 30)
        private val sources = JPanel()
        private val health = JPanel()
        private val categorySwitches: MutableMap<String, Widgets.ToggleSwitch> = LinkedHashMap()
        private val categoryCounts: MutableMap<String, JLabel> = LinkedHashMap()
        private var signature = ""
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()

            val updateCard = card(17, 18, 17, 26)
            val left = JPanel()
            left.isOpaque = false
            left.layout = BoxLayout(left, BoxLayout.Y_AXIS)
            left.add(Widgets.label("Gravity database", 15f, Font.BOLD, 0))
            updateLabel.border = EmptyBorder(2, 0, 0, 0)
            left.add(updateLabel)
            progress.isIndeterminate = true
            progress.isVisible = false
            progress.preferredSize = Dimension(280, 6)
            progress.isBorderPainted = false
            progress.maximumSize = Dimension(280, 6)
            val progressWrap = JPanel(FlowLayout(FlowLayout.LEFT, 0, 8))
            progressWrap.isOpaque = false
            progressWrap.add(progress)
            left.add(progressWrap)
            updateCard.add(left, BorderLayout.CENTER)
            update.addActionListener { app.updateLists() }
            val updateWrap = JPanel(GridBagLayout())
            updateWrap.isOpaque = false
            updateWrap.add(update)
            updateCard.add(updateWrap, BorderLayout.EAST)
            updateCard.preferredSize = Dimension(100, 100)
            updateCard.maximumSize = Dimension(Int.MAX_VALUE, 100)
            page.add(updateCard)
            page.add(Box.createVerticalStrut(14))

            val capCard = card(16, 17, 14, 24)
            val capBox = JPanel()
            capBox.isOpaque = false
            capBox.layout = BoxLayout(capBox, BoxLayout.Y_AXIS)

            val capHead = JPanel(BorderLayout(10, 0))
            capHead.isOpaque = false
            val capText = JPanel()
            capText.isOpaque = false
            capText.layout = BoxLayout(capText, BoxLayout.Y_AXIS)
            capText.add(Widgets.label("Limit gravity size", 13.5f, Font.BOLD, 0))
            capText.add(Widgets.hint("Cap the loaded index. Run Update now to apply."))
            val capToggle = Widgets.ToggleSwitch(prefs.getBool("gravityCapEnabled", true))
            capHead.add(capText, BorderLayout.CENTER)
            capHead.add(capToggle, BorderLayout.EAST)
            capBox.add(capHead)

            val sliderRow = JPanel(BorderLayout(10, 0))
            sliderRow.isOpaque = false
            sliderRow.border = EmptyBorder(8, 0, 0, 0)
            val capNow = prefs.getInt("gravityCap", 1510000)
            val capSlider = JSlider(0, CAP_NO_LIMIT, capProgress(capNow))
            Widgets.styleSlider(capSlider)
            capSlider.paintTicks = false
            capSlider.paintLabels = false
            val capValue = Widgets.label(capLabel(capNow), 12f, Font.BOLD, 0)
            capValue.preferredSize = Dimension(72, 20)
            capValue.horizontalAlignment = SwingConstants.RIGHT
            sliderRow.add(capSlider, BorderLayout.CENTER)
            sliderRow.add(capValue, BorderLayout.EAST)
            val capOn = prefs.getBool("gravityCapEnabled", true)
            sliderRow.isVisible = capOn
            capBox.add(sliderRow)
            capCard.add(capBox, BorderLayout.CENTER)
            capCard.preferredSize = Dimension(100, if (capOn) 128 else 82)
            capCard.maximumSize = Dimension(Int.MAX_VALUE, if (capOn) 140 else 92)

            capToggle.setOnChange { value ->
                prefs.setBool("gravityCapEnabled", value)
                if (value && prefs.getInt("gravityCap", 1510000) <= 0) {
                    prefs.setInt("gravityCap", 1510000)
                    capSlider.value = capProgress(1510000)
                    capValue.text = capLabel(1510000)
                }
                app.inBackground({ prefs.save() }, null)
                sliderRow.isVisible = value
                capCard.preferredSize = Dimension(100, if (value) 128 else 82)
                capCard.maximumSize = Dimension(Int.MAX_VALUE, if (value) 140 else 92)
                capCard.revalidate()
                capCard.repaint()
                setStatus(
                    if (value) {
                        "Gravity limit enabled. Run Update now to apply."
                    } else {
                        "Gravity limit off. Run Update now to load every domain."
                    },
                )
            }
            capSlider.addChangeListener {
                val cap = capFromProgress(capSlider.value)
                prefs.setInt("gravityCap", cap)
                capValue.text = capLabel(cap)
                if (!capSlider.valueIsAdjusting) {
                    app.inBackground({ prefs.save() }, null)
                }
            }

            page.add(capCard)
            page.add(Box.createVerticalStrut(14))

            val cats = card(16, 17, 14, 17)
            cats.add(
                Widgets.header(
                    "Categories",
                    "Turn a category off without rebuilding the database", null,
                ),
                BorderLayout.NORTH,
            )
            val rows = JPanel()
            rows.isOpaque = false
            rows.layout = BoxLayout(rows, BoxLayout.Y_AXIS)
            rows.border = EmptyBorder(10, 0, 0, 0)
            addCategory(rows, "Ads", "categoryAds")
            addCategory(rows, "Trackers", "categoryTrackers")
            addCategory(rows, "Malware", "categoryMalware")
            addCategory(rows, "Adult", "categoryAdult")
            addCategory(rows, "Piracy", "categoryPiracy")
            addCategory(rows, "Gambling", "categoryGambling")
            addCategory(rows, "Dating", "categoryDating")
            addCategory(rows, "Social media", "categorySocial")
            addCategory(rows, "Other", "categoryOther")
            cats.add(rows, BorderLayout.CENTER)
            cats.preferredSize = Dimension(100, 482)
            cats.maximumSize = Dimension(Int.MAX_VALUE, 520)
            page.add(cats)
            page.add(Box.createVerticalStrut(14))

            val addCard = card(16, 17, 16, 17)
            val addCopy = JPanel()
            addCopy.isOpaque = false
            addCopy.layout = BoxLayout(addCopy, BoxLayout.Y_AXIS)
            addCopy.add(Widgets.label("Blocklist sources", 15f, Font.BOLD, 0))
            sourceCount.border = EmptyBorder(2, 0, 0, 0)
            addCopy.add(sourceCount)
            val addTop = JPanel()
            addTop.isOpaque = false
            addTop.layout = BoxLayout(addTop, BoxLayout.Y_AXIS)
            addTop.add(addCopy)
            val addRow = JPanel(BorderLayout(8, 0))
            addRow.isOpaque = false
            addRow.border = EmptyBorder(12, 0, 12, 0)
            addRow.add(url, BorderLayout.CENTER)
            val add = Widgets.PillButton("Add source", "plus", Widgets.TONAL)
            add.addActionListener { addSource() }
            addRow.add(add, BorderLayout.EAST)
            addTop.add(addRow)
            addCard.add(addTop, BorderLayout.NORTH)
            sources.isOpaque = false
            sources.layout = BoxLayout(sources, BoxLayout.Y_AXIS)
            val sourceScroll = Widgets.scroll(sources)
            sourceScroll.preferredSize = Dimension(100, 190)
            addCard.add(sourceScroll, BorderLayout.CENTER)
            addCard.preferredSize = Dimension(100, 360)
            addCard.maximumSize = Dimension(Int.MAX_VALUE, 420)
            page.add(addCard)
            page.add(Box.createVerticalStrut(14))

            val healthCard = card(16, 17, 14, 17)
            healthCard.add(
                Widgets.header(
                    "Download health",
                    "Results from the most recent gravity update", null,
                ),
                BorderLayout.NORTH,
            )
            health.isOpaque = false
            health.layout = BoxLayout(health, BoxLayout.Y_AXIS)
            health.border = EmptyBorder(10, 0, 0, 0)
            val healthScroll = Widgets.scroll(health)
            healthScroll.preferredSize = Dimension(100, 190)
            healthCard.add(healthScroll, BorderLayout.CENTER)
            healthCard.preferredSize = Dimension(100, 260)
            healthCard.maximumSize = Dimension(Int.MAX_VALUE, 320)
            page.add(healthCard)
            scrollPane = pageScroll(page)
        }

        private fun addCategory(parent: JPanel, label: String, key: String) {
            val row = JPanel(BorderLayout(10, 0))
            row.isOpaque = false
            row.border = EmptyBorder(6, 0, 6, 0)
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 9, 0))
            left.isOpaque = false
            val fallback = !(key == "categoryAdult" ||
                key == "categoryPiracy" ||
                key == "categoryGambling" ||
                key == "categoryDating" ||
                key == "categorySocial")
            val levelKey = key.substring("category".length).lowercase(Locale.ROOT)
            var supportsLevels = false
            for (candidate in Blocklists.CATEGORY_KEYS) {
                if (candidate == levelKey) supportsLevels = true
            }
            val hasLevels = supportsLevels
            val toggle = Widgets.ToggleSwitch(prefs.getBool(key, fallback))
            toggle.setOnChange { value ->
                prefs.setBool(key, value)
                if (value && hasLevels) {
                    prefs.set(
                        "blocklistUrls",
                        Blocklists.applyLevel(
                            prefs.blocklistUrls(), levelKey, prefs.categoryLevel(levelKey),
                        ),
                    )
                }
                app.inBackground(
                    {
                        prefs.save()
                        filter?.reloadRules()
                    },
                    {
                        refresh()
                        if (value) app.updateLists()
                    },
                )
            }
            left.add(toggle)
            left.add(Widgets.label(label, 12.5f, Font.BOLD, 0))
            row.add(left, BorderLayout.WEST)
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
            right.isOpaque = false
            val count = Widgets.label("0 domains", 11f, Font.PLAIN, 1)
            right.add(count)
            if (hasLevels) {
                val current = prefs.categoryLevel(levelKey)
                val selected = when (current) {
                    "lite" -> "Lite"
                    "medium" -> "Medium"
                    else -> "Maximum"
                }
                val level = Widgets.combo(arrayOf("Lite", "Medium", "Maximum"), selected)
                level.preferredSize = Dimension(118, 28)
                level.addActionListener {
                    val choice = level.selectedItem?.toString() ?: "Maximum"
                    val value = when (choice) {
                        "Lite" -> "lite"
                        "Medium" -> "medium"
                        else -> "max"
                    }
                    prefs.setCategoryLevel(levelKey, value)
                    if (prefs.getBool(key, fallback)) {
                        prefs.set(
                            "blocklistUrls",
                            Blocklists.applyLevel(prefs.blocklistUrls(), levelKey, value),
                        )
                    }
                    val enabled = prefs.getBool(key, fallback)
                    app.inBackground(
                        {
                            prefs.save()
                            filter?.reloadRules()
                        },
                        {
                            refresh()
                            if (enabled && filter?.isUpdating() == false) {
                                app.updateLists()
                            }
                        },
                    )
                }
                right.add(level)
            }
            row.add(right, BorderLayout.EAST)
            categorySwitches[key] = toggle
            categoryCounts[key] = count
            parent.add(row)
        }

        private fun addSource() {
            val value = url.text.trim()
            if (!value.startsWith("http://") && !value.startsWith("https://")) {
                setStatus("Enter an http(s) blocklist URL.")
                return
            }
            val engine = filter ?: return
            if (engine.listUrls().contains(value)) {
                setStatus("That source is already configured.")
                return
            }
            engine.addListUrl(value)
            url.text = ""
            signature = ""
            setStatus("Source added. Run Update now to download it.")
            refresh()
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            val engine = filter ?: return
            sourceCount.text = "${engine.listUrls().size} configured sources · " +
                "${DesktopApp.formatNumber(engine.gravityCount().toLong())} domains"
            updateLabel.text = if (engine.isUpdating()) {
                "Downloading lists…"
            } else if (engine.lastUpdate() == 0L) {
                "No update has run yet."
            } else {
                "Updated ${relative(engine.lastUpdate())} · " +
                    "${DesktopApp.formatNumber(engine.gravityCount().toLong())} domains"
            }
            progress.isVisible = engine.isUpdating()
            update.isEnabled = !engine.isUpdating()
            update.text = if (engine.isUpdating()) "Updating…" else "Update now"
            categoryCounts["categoryAds"]?.text =
                "${DesktopApp.formatNumber(engine.adsCount().toLong())} domains"
            categoryCounts["categoryTrackers"]?.text =
                "${DesktopApp.formatNumber(engine.trackerCount().toLong())} domains"
            categoryCounts["categoryMalware"]?.text =
                "${DesktopApp.formatNumber(engine.malwareCount().toLong())} domains"
            categoryCounts["categoryAdult"]?.text =
                "${DesktopApp.formatNumber(engine.adultCount().toLong())} domains"
            categoryCounts["categoryPiracy"]?.text =
                "${DesktopApp.formatNumber(engine.piracyCount().toLong())} domains"
            categoryCounts["categoryGambling"]?.text =
                "${DesktopApp.formatNumber(engine.gamblingCount().toLong())} domains"
            categoryCounts["categoryDating"]?.text =
                "${DesktopApp.formatNumber(engine.datingCount().toLong())} domains"
            categoryCounts["categorySocial"]?.text =
                "${DesktopApp.formatNumber(engine.socialCount().toLong())} domains"
            categoryCounts["categoryOther"]?.text =
                "${DesktopApp.formatNumber(engine.otherCount().toLong())} domains"

            val next = engine.listUrls().joinToString("|")
            if (next != signature) {
                signature = next
                rebuildSources()
            }
            rebuildHealth()
        }

        private fun rebuildSources() {
            val engine = filter ?: return
            sources.removeAll()
            val urls = engine.listUrls()
            for (i in urls.indices) {
                val index = i
                val value = urls[i]
                val row = JPanel(BorderLayout(8, 0))
                row.isOpaque = false
                row.border = EmptyBorder(5, 0, 5, 0)
                val label = Widgets.label(value, 11.5f, Font.PLAIN, 1)
                label.toolTipText = value
                row.add(label, BorderLayout.CENTER)
                val remove = Widgets.IconButton("trash", "Remove source", Widgets.GHOST)
                remove.addActionListener {
                    filter?.removeListUrl(index)
                    signature = ""
                    setStatus("Source removed.")
                    refresh()
                }
                row.add(remove, BorderLayout.EAST)
                sources.add(row)
            }
            if (urls.isEmpty()) {
                sources.add(Widgets.label("No sources configured.", 11.5f, Font.PLAIN, 2))
            }
            sources.revalidate()
            sources.repaint()
        }

        private fun rebuildHealth() {
            val engine = filter ?: return
            health.removeAll()
            val rows = engine.health()
            if (rows.isEmpty()) {
                health.add(Widgets.label("No download results yet.", 11.5f, Font.PLAIN, 2))
            } else {
                for (h in rows) {
                    val row = JPanel(BorderLayout(8, 0))
                    row.isOpaque = false
                    row.border = EmptyBorder(5, 0, 5, 0)
                    val badge = Widgets.label(
                        if (h.ok) "OK" else "FAIL", 10.5f, Font.BOLD, if (h.ok) 3 else 4,
                    )
                    badge.preferredSize = Dimension(46, 20)
                    row.add(badge, BorderLayout.WEST)
                    val name = Widgets.label(stripScheme(h.url), 11.5f, Font.PLAIN, 1)
                    name.toolTipText = h.url
                    row.add(name, BorderLayout.CENTER)
                    val eastText = if (h.ok) {
                        "${DesktopApp.formatNumber(h.count.toLong())} domains"
                    } else {
                        h.error
                    }
                    row.add(Widgets.label(eastText, 10.5f, Font.PLAIN, 2), BorderLayout.EAST)
                    health.add(row)
                }
            }
            health.revalidate()
            health.repaint()
        }
    }

    // ------------------------------------------------------------------- rules

    private inner class RulesPage : Page() {
        private val domain = Widgets.field("example.com", 26)
        private val kind = Widgets.combo(
            arrayOf("Exact domain", "Wildcard subdomains", "Regular expression"),
            "Exact domain",
        )
        private val action = Widgets.combo(arrayOf("Block", "Allow"), "Block")
        private val allowList = JPanel()
        private val blockList = JPanel()
        private val allowCount = Widgets.label("", 11f, Font.PLAIN, 1)
        private val blockCount = Widgets.label("", 11f, Font.PLAIN, 1)
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()
            val addCard = card(16, 17, 16, 17)
            addCard.add(
                Widgets.header(
                    "Add a rule",
                    "Allow rules always win. Wildcards match subdomains only.", null,
                ),
                BorderLayout.NORTH,
            )
            val row = JPanel(BorderLayout(8, 0))
            row.isOpaque = false
            row.border = EmptyBorder(12, 0, 0, 0)
            row.add(domain, BorderLayout.CENTER)
            val controls = JPanel(FlowLayout(FlowLayout.RIGHT, 7, 0))
            controls.isOpaque = false
            controls.add(kind)
            controls.add(action)
            val add = Widgets.PillButton("Add rule", "plus", Widgets.PRIMARY)
            add.addActionListener { addRule() }
            controls.add(add)
            row.add(controls, BorderLayout.EAST)
            addCard.add(row, BorderLayout.CENTER)
            addCard.preferredSize = Dimension(100, 116)
            addCard.maximumSize = Dimension(Int.MAX_VALUE, 116)
            page.add(addCard)
            page.add(Box.createVerticalStrut(14))

            val columns = JPanel(GridLayout(1, 2, 14, 0))
            columns.isOpaque = false
            columns.alignmentX = Component.LEFT_ALIGNMENT
            columns.add(rulesCard("Allowed domains", "Never filtered", allowList, allowCount, true))
            columns.add(rulesCard("Blocked domains", "Always sinkholed", blockList, blockCount, false))
            columns.preferredSize = Dimension(100, 470)
            columns.maximumSize = Dimension(Int.MAX_VALUE, 620)
            page.add(columns)
            scrollPane = pageScroll(page)
        }

        private fun rulesCard(
            title: String, subtitle: String, list: JPanel, count: JLabel, allow: Boolean,
        ): JComponent {
            val card = card(16, 17, 14, 17)
            card.add(Widgets.header(title, subtitle, count), BorderLayout.NORTH)
            list.isOpaque = false
            list.layout = BoxLayout(list, BoxLayout.Y_AXIS)
            list.border = EmptyBorder(10, 0, 0, 0)
            val listScroll = Widgets.scroll(list)
            listScroll.preferredSize = Dimension(100, 380)
            card.add(listScroll, BorderLayout.CENTER)
            return card
        }

        private fun addRule() {
            val value = domain.text.trim()
            if (value.isEmpty()) {
                setStatus("Enter a domain or pattern first.")
                return
            }
            val kindValue = when (kind.selectedIndex) {
                1 -> FilterEngine.WILDCARD
                2 -> FilterEngine.REGEX
                else -> FilterEngine.EXACT
            }
            val allow = action.selectedIndex == 1
            val added = filter?.addRule(allow, kindValue, value) ?: false
            if (!added) {
                setStatus("That domain or pattern is not valid.")
                return
            }
            domain.text = ""
            setStatus((if (allow) "Allowed " else "Blocked ") + value)
            refresh()
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            val engine = filter ?: return
            rebuild(allowList, engine.rules(true), true)
            rebuild(blockList, engine.rules(false), false)
            val allowed = engine.rules(true).size
            val blocked = engine.rules(false).size
            allowCount.text = if (allowed == 1) "1 rule" else "$allowed rules"
            blockCount.text = if (blocked == 1) "1 rule" else "$blocked rules"
        }

        private fun rebuild(panel: JPanel, rules: List<FilterEngine.Rule>, allow: Boolean) {
            panel.removeAll()
            if (rules.isEmpty()) {
                panel.add(
                    Widgets.label(
                        if (allow) "No allow rules." else "No block rules.",
                        11.5f, Font.PLAIN, 2,
                    ),
                )
            } else {
                for (rule in rules) {
                    val row = JPanel(BorderLayout(8, 0))
                    row.isOpaque = false
                    row.alignmentX = Component.LEFT_ALIGNMENT
                    row.border = EmptyBorder(5, 0, 5, 0)
                    row.maximumSize = Dimension(Int.MAX_VALUE, 38)
                    val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
                    left.isOpaque = false
                    left.add(Widgets.label(rule.kindName(), 10f, Font.BOLD, 2))
                    left.add(Widgets.label(rule.value, 11.5f, Font.PLAIN, 0))
                    row.add(left, BorderLayout.CENTER)
                    val remove = Widgets.IconButton("trash", "Remove rule", Widgets.GHOST)
                    remove.addActionListener {
                        filter?.removeRule(allow, rule.kind, rule.value)
                        setStatus("Rule removed.")
                        refresh()
                    }
                    row.add(remove, BorderLayout.EAST)
                    panel.add(row)
                }
            }
            panel.revalidate()
            panel.repaint()
        }
    }

    /** A labelled switch row, shared by the Settings and About pages. */
    private fun toggleRow(label: String, toggle: Widgets.ToggleSwitch, hint: String?): JComponent {
        val row = JPanel(BorderLayout(14, 0))
        row.isOpaque = false
        row.border = EmptyBorder(6, 0, 6, 0)
        val copy = JPanel()
        copy.isOpaque = false
        copy.layout = BoxLayout(copy, BoxLayout.Y_AXIS)
        copy.add(Widgets.label(label, 12f, Font.PLAIN, 0))
        if (hint != null) copy.add(Widgets.label(hint, 10.5f, Font.PLAIN, 2))
        row.add(copy, BorderLayout.CENTER)
        val control = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 2))
        control.isOpaque = false
        control.add(toggle)
        row.add(control, BorderLayout.EAST)
        return row
    }

    // ---------------------------------------------------------------- settings

    private inner class SettingsPage : Page() {
        private val dnsPort = Widgets.field("53", 7)
        private val bind = Widgets.field("0.0.0.0", 14)
        private val upstream = Widgets.combo(arrayOf("Encrypted DoH", "Plain DNS"), "Encrypted DoH")
        private val dohUrl = Widgets.field("https://cloudflare-dns.com/dns-query", 28)
        private val plain = Widgets.field("1.1.1.1", 16)
        private val blockedResponse = Widgets.combo(
            arrayOf("0.0.0.0 sinkhole", "NXDOMAIN", "NODATA"), "0.0.0.0 sinkhole",
        )
        private val blockSubdomains = Widgets.ToggleSwitch(prefs.getBool("blockSubdomains", true))
        private val blockCname = Widgets.ToggleSwitch(prefs.getBool("blockCname", true))
        private val webPort = Widgets.field("8080", 7)
        private val webBind = Widgets.field("0.0.0.0", 14)
        private val webUser = Widgets.field("optional username", 16)
        private val webPassword = Widgets.passwordField(16)
        private val loginState = Widgets.label("", 11f, Font.PLAIN, 1)
        private val upstreamNote = Widgets.label("", 11f, Font.PLAIN, 6)
        private val companionMode = Widgets.ToggleSwitch(prefs.getBool("companionMode", false))
        private val companionServer = Widgets.field("192.168.2.133", 18)
        private val companionPort = Widgets.field("8080", 7)
        private val companionUser = Widgets.field("optional username", 16)
        private val companionPassword = Widgets.passwordField(16)
        private val companionState = Widgets.label("", 11f, Font.PLAIN, 1)

        @Volatile
        private var companionMessageAt: Long = 0
        private val launchAtLogin = Widgets.ToggleSwitch(prefs.getBool("launchAtLogin", false))
        private val closeToTray = Widgets.ToggleSwitch(prefs.getBool("closeToTray", true))
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()

            // Companion
            val companionCard = card(18, 18, 18, 18)
            companionCard.add(
                Widgets.header(
                    "Companion mode",
                    "Log in to a Hole Shield system that is already running on your network",
                    null,
                ),
                BorderLayout.NORTH,
            )
            val companionForm = JPanel()
            companionForm.isOpaque = false
            companionForm.layout = BoxLayout(companionForm, BoxLayout.Y_AXIS)
            companionForm.border = EmptyBorder(12, 0, 0, 0)
            companionForm.add(
                toggleRow(
                    "Use companion mode", companionMode,
                    "This console mirrors another system and does not start a local resolver or dashboard.",
                ),
            )
            val connectionFields = JPanel()
            connectionFields.isOpaque = false
            connectionFields.layout = BoxLayout(connectionFields, BoxLayout.Y_AXIS)
            connectionFields.add(
                formRow("Server", companionServer, "Host, host:port, or a full http:// address."),
            )
            connectionFields.add(
                formRow(
                    "Port", companionPort,
                    "Used when the server address has no port of its own.",
                ),
            )
            connectionFields.add(
                formRow(
                    "Username", companionUser,
                    "Only needed when the remote dashboard has a login.",
                ),
            )
            connectionFields.add(
                formRow(
                    "Password", companionPassword,
                    "Stored in this computer's local settings file.",
                ),
            )
            companionForm.add(connectionFields)
            val companionActions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            companionActions.isOpaque = false
            val test = Widgets.PillButton("Test connection", "wifi", Widgets.TONAL)
            test.addActionListener { testCompanion() }
            companionActions.add(test)
            val applyCompanion = Widgets.PillButton("Apply settings", "check", Widgets.PRIMARY)
            applyCompanion.addActionListener { apply() }
            companionActions.add(applyCompanion)
            val openCompanion = Widgets.PillButton("Open dashboard", "external", Widgets.OUTLINE)
            openCompanion.addActionListener { app.openDashboard() }
            companionActions.add(openCompanion)
            companionForm.add(companionActions)
            val updateCompanionFields = Runnable {
                val enabled = companionMode.isSelected()
                connectionFields.isVisible = enabled
                test.isVisible = enabled
                openCompanion.isVisible = enabled
                applyCompanion.isVisible = enabled
                companionActions.isVisible = enabled
                companionCard.preferredSize = null
                fitCard(companionCard)
                updateCompanionState()
            }
            companionMode.setOnChange { selected ->
                if (!selected && prefs.getBool("companionMode", false)) {
                    if (app.isApplying()) {
                        companionMode.setSelected(true)
                        setStatus("Settings are still applying. Try again in a moment.")
                    } else {
                        prefs.setBool("companionMode", false)
                        app.applySettings { prefs.save() }
                    }
                }
                updateCompanionFields.run()
            }
            companionState.border = EmptyBorder(0, 4, 0, 0)
            companionForm.add(companionState)
            companionCard.add(companionForm, BorderLayout.CENTER)
            updateCompanionFields.run()
            page.add(companionCard)
            page.add(Box.createVerticalStrut(14))

            // Resolver
            val resolver = card(18, 18, 18, 18)
            resolver.add(
                Widgets.header(
                    "DNS resolver",
                    "Local UDP and TCP DNS with a DoH or plain upstream", null,
                ),
                BorderLayout.NORTH,
            )
            val form = JPanel()
            form.isOpaque = false
            form.layout = BoxLayout(form, BoxLayout.Y_AXIS)
            form.border = EmptyBorder(12, 0, 0, 0)
            form.add(
                formRow(
                    "DNS port", dnsPort,
                    "Port 53 filters this computer; 5354 needs no admin rights.",
                ),
            )
            form.add(
                formRow(
                    "Bind address", bind,
                    "0.0.0.0 serves the LAN. 127.0.0.1 is local only.",
                ),
            )
            form.add(formRow("Upstream", upstream, null))
            upstreamNote.border = EmptyBorder(0, 156, 6, 0)
            upstreamNote.isVisible = false
            form.add(upstreamNote)
            form.add(formRow("DoH URL", dohUrl, null))
            form.add(formRow("Plain DNS", plain, null))
            form.add(formRow("Blocked response", blockedResponse, null))
            form.add(
                toggleRow(
                    "Block subdomains", blockSubdomains,
                    "Match a listed parent for every subdomain.",
                ),
            )
            form.add(
                toggleRow(
                    "Inspect CNAME targets", blockCname,
                    "Block a response whose CNAME points at a listed domain.",
                ),
            )
            val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            actions.isOpaque = false
            val apply = Widgets.PillButton("Apply settings", "check", Widgets.PRIMARY)
            apply.addActionListener { apply() }
            actions.add(apply)
            if (!app.isCompanion() && (AppDirs.isMac() || AppDirs.isLinux())) {
                val admin = Widgets.PillButton("Restart as administrator", "lock", Widgets.OUTLINE)
                admin.addActionListener { app.restartAsAdmin() }
                actions.add(admin)
            }
            form.add(actions)
            resolver.add(form, BorderLayout.CENTER)
            fitCard(resolver)
            page.add(resolver)
            page.add(Box.createVerticalStrut(14))

            // Dashboard
            val dashboard = card(18, 18, 18, 18)
            dashboard.add(
                Widgets.header(
                    "Web dashboard",
                    "Optional login for the embedded LAN dashboard", null,
                ),
                BorderLayout.NORTH,
            )
            val dashForm = JPanel()
            dashForm.isOpaque = false
            dashForm.layout = BoxLayout(dashForm, BoxLayout.Y_AXIS)
            dashForm.border = EmptyBorder(12, 0, 0, 0)
            dashForm.add(formRow("Dashboard port", webPort, null))
            dashForm.add(
                formRow(
                    "Bind address", webBind,
                    "Use 127.0.0.1 to keep the dashboard on this computer.",
                ),
            )
            dashForm.add(formRow("Username", webUser, "Only enforced when a password is set."))
            dashForm.add(
                formRow(
                    "New password", webPassword,
                    "Leave blank to keep the current password.",
                ),
            )
            val dashActions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            dashActions.isOpaque = false
            val setPassword = Widgets.PillButton("Set password", "lock", Widgets.TONAL)
            setPassword.addActionListener { setPassword() }
            dashActions.add(setPassword)
            val removePassword = Widgets.PillButton("Remove password", "x", Widgets.GHOST)
            removePassword.addActionListener {
                prefs.set("webPassword", "")
                app.inBackground({ prefs.save() }, null)
                webPassword.text = ""
                loginState.text = "Dashboard login is off."
                setStatus("Dashboard password removed.")
            }
            dashActions.add(removePassword)
            val open = Widgets.PillButton("Open dashboard", "external", Widgets.OUTLINE)
            open.addActionListener { app.openDashboard() }
            dashActions.add(open)
            dashForm.add(dashActions)
            loginState.border = EmptyBorder(0, 4, 0, 0)
            dashForm.add(loginState)
            dashboard.add(dashForm, BorderLayout.CENTER)
            fitCard(dashboard)
            page.add(dashboard)
            page.add(Box.createVerticalStrut(14))

            // Appearance
            val appearance = card(18, 18, 18, 18)
            appearance.add(
                Widgets.header("Appearance", "Follow the operating system or pin a theme", null),
                BorderLayout.NORTH,
            )
            val appearanceRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            appearanceRow.isOpaque = false
            val themes = arrayOf("System", "Dark", "Light")
            val themeName = prefs.get("theme", Theme.MODE_SYSTEM)
            val selectedTheme = when (themeName) {
                Theme.MODE_DARK -> 1
                Theme.MODE_LIGHT -> 2
                else -> 0
            }
            val theme = Widgets.SegmentedControl(themes, selectedTheme)
            theme.setOnChange { index ->
                val mode = when (index) {
                    1 -> Theme.MODE_DARK
                    2 -> Theme.MODE_LIGHT
                    else -> Theme.MODE_SYSTEM
                }
                prefs.set("theme", mode)
                app.inBackground({ prefs.save() }, null)
                app.applyTheme()
            }
            appearanceRow.add(theme)
            val accentButton = Widgets.PillButton("Accent color", null, Widgets.TONAL)
            accentButton.addActionListener {
                DesktopAccentPicker.show(
                    accentButton,
                    AccentPalette.fromId(prefs.get("accent", "default")),
                ) { id ->
                    prefs.set("accent", id)
                    app.inBackground({ prefs.save() }, null)
                    app.applyTheme()
                }
            }
            appearanceRow.add(accentButton)
            appearance.add(appearanceRow, BorderLayout.CENTER)
            fitCard(appearance)
            page.add(appearance)
            page.add(Box.createVerticalStrut(14))

            // System
            val system = card(18, 18, 18, 18)
            system.add(
                Widgets.header("System", "Startup, tray and platform helpers", null),
                BorderLayout.NORTH,
            )
            val systemForm = JPanel()
            systemForm.isOpaque = false
            systemForm.layout = BoxLayout(systemForm, BoxLayout.Y_AXIS)
            systemForm.border = EmptyBorder(12, 0, 0, 0)
            systemForm.add(
                toggleRow(
                    "Launch at login", launchAtLogin,
                    "Starts minimized in the tray when you sign in.",
                ),
            )
            systemForm.add(
                toggleRow(
                    "Keep running when the window closes", closeToTray,
                    "The DNS resolver and dashboard keep serving.",
                ),
            )
            val systemActions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 10))
            systemActions.isOpaque = false
            val copy = if (app.isCompanion()) {
                Widgets.PillButton("Copy dashboard address", "copy", Widgets.TONAL)
            } else {
                Widgets.PillButton("Copy DNS setup commands", "copy", Widgets.TONAL)
            }
            copy.addActionListener {
                if (app.isCompanion()) {
                    val url = app.companion()?.dashboardUrl() ?: ""
                    if (url.isEmpty()) {
                        setStatus("Enter the companion server address first.")
                    } else {
                        SystemIntegration.copy(url)
                        setStatus("Dashboard address copied.")
                    }
                } else {
                    SystemIntegration.copy(SystemIntegration.dnsCommandText(app.dnsPort()))
                    setStatus("DNS setup commands copied.")
                }
            }
            systemActions.add(copy)
            val folder = Widgets.PillButton("Open data folder", "folder", Widgets.OUTLINE)
            folder.addActionListener { app.openDataFolder() }
            systemActions.add(folder)
            systemForm.add(systemActions)
            system.add(systemForm, BorderLayout.CENTER)
            fitCard(system)
            page.add(system)
            page.add(Box.createVerticalStrut(14))

            scrollPane = pageScroll(page)
            loadValues()
        }

        private fun formRow(label: String, field: JComponent, hint: String?): JComponent {
            val row = JPanel(BorderLayout(14, 0))
            row.isOpaque = false
            row.border = EmptyBorder(6, 0, 6, 0)
            val name = Widgets.label(label, 12f, Font.PLAIN, 1)
            name.preferredSize = Dimension(142, 30)
            row.add(name, BorderLayout.WEST)
            val value = JPanel()
            value.isOpaque = false
            value.layout = BoxLayout(value, BoxLayout.Y_AXIS)
            field.alignmentX = Component.LEFT_ALIGNMENT
            field.maximumSize = Dimension(420, 34)
            value.alignmentX = Component.LEFT_ALIGNMENT
            value.add(field)
            if (hint != null) {
                val note = Widgets.label(hint, 10.5f, Font.PLAIN, 2)
                note.border = EmptyBorder(3, 1, 0, 0)
                value.add(note)
            }
            row.add(value, BorderLayout.CENTER)
            return row
        }

        private fun loadValues() {
            dnsPort.text = prefs.getInt("dnsPort", 53).toString()
            bind.text = prefs.get("bindAddress", "0.0.0.0")
            upstream.selectedIndex = if (prefs.get("upstreamMode", "doh") == "plain") 1 else 0
            dohUrl.text = prefs.get("dohUrl", DesktopPrefs.DEFAULT_DOH)
            plain.text = prefs.get("plainUpstream", DesktopPrefs.DEFAULT_PLAIN)
            blockedResponse.selectedIndex = prefs.blockedResponseMode()
            webPort.text = prefs.getInt("webPort", 8080).toString()
            webBind.text = prefs.get("webBind", "0.0.0.0")
            webUser.text = prefs.webUsername()
            webPassword.text = ""
            loginState.text = if (prefs.hasWebPassword()) {
                "Login is on" + (
                    if (prefs.webUsername().isEmpty()) " (password only)" else " (user + password)"
                    )
            } else {
                "Dashboard login is off."
            }
            companionMode.setSelected(prefs.getBool("companionMode", false))
            companionServer.text = prefs.get("companionServer", "")
            companionPort.text = prefs.getInt("companionPort", 8080).toString()
            companionUser.text = prefs.get("companionUser", "")
            companionPassword.text = prefs.get("companionPassword", "")
            updateCompanionState()
        }

        private fun updateCompanionState() {
            val saved = prefs.getBool("companionMode", false)
            val selected = companionMode.isSelected()
            if (selected != saved) {
                companionState.text = if (selected) {
                    "Companion mode will start when you apply settings."
                } else {
                    "Companion mode will stop when you apply settings."
                }
            } else if (selected) {
                companionState.text = app.companionStatus()
            } else {
                companionState.text = "Companion mode is off. " +
                    "Turn it on and apply settings to mirror another system."
            }
        }

        private fun apply() {
            if (app.isApplying()) {
                setStatus("Settings are still applying. Try again in a moment.")
                return
            }
            val dnsValue = parsePort(dnsPort.text, 53)
            val webValue = parsePort(webPort.text, 8080)
            if (dnsValue < 1 || dnsValue > 65535) {
                setStatus("DNS port must be between 1 and 65535.")
                return
            }
            if (webValue < 1 || webValue > 65535) {
                setStatus("Dashboard port must be between 1 and 65535.")
                return
            }
            val companionValue = parsePort(companionPort.text, 8080)
            if (companionValue < 1 || companionValue > 65535) {
                setStatus("Companion port must be between 1 and 65535.")
                return
            }
            val companionAddress = companionServer.text.trim()
            if (companionMode.isSelected() && companionAddress.isEmpty()) {
                setStatus("Enter the address of the Hole Shield system.")
                return
            }
            prefs.setBool("companionMode", companionMode.isSelected())
            prefs.set("companionServer", companionAddress)
            prefs.setInt("companionPort", companionValue)
            prefs.set("companionUser", companionUser.text.trim())
            val companionSecret = companionPassword.password
            prefs.set("companionPassword", String(companionSecret))
            Arrays.fill(companionSecret, '\u0000')
            prefs.setInt("dnsPort", dnsValue)
            val bindText = bind.text.trim()
            prefs.set("bindAddress", if (bindText.isEmpty()) "0.0.0.0" else bindText)
            prefs.set("upstreamMode", if (upstream.selectedIndex == 1) "plain" else "doh")
            prefs.set("dohUrl", dohUrl.text.trim())
            prefs.set("plainUpstream", plain.text.trim())
            prefs.set("blockedResponse", blockedResponse.selectedIndex.toString())
            prefs.setBool("blockSubdomains", blockSubdomains.isSelected())
            prefs.setBool("blockCname", blockCname.isSelected())
            prefs.setInt("webPort", webValue)
            val webBindText = webBind.text.trim()
            prefs.set("webBind", if (webBindText.isEmpty()) "0.0.0.0" else webBindText)
            prefs.set("webUsername", webUser.text.trim())
            prefs.setBool("launchAtLogin", launchAtLogin.isSelected())
            prefs.setBool("closeToTray", closeToTray.isSelected())
            val launchNow = launchAtLogin.isSelected()
            app.inBackground({ SystemIntegration.setLaunchAtLogin(launchNow) }, null)
            val password = webPassword.password
            val newPassword: String? = if (password.isNotEmpty()) String(password) else null
            Arrays.fill(password, '\u0000')
            if (newPassword != null) {
                webPassword.text = ""
                loginState.text = "Login is on."
            }
            app.applySettings {
                newPassword?.let { secret -> prefs.setWebPassword(secret) }
                prefs.save()
            }
            loadValues()
        }

        private fun testCompanion() {
            val server = companionServer.text.trim()
            val port = parsePort(companionPort.text, 8080)
            if (server.isEmpty()) {
                companionState.text = "Enter the server address first."
                return
            }
            if (port < 1 || port > 65535) {
                companionState.text = "Companion port must be between 1 and 65535."
                return
            }
            val user = companionUser.text.trim()
            val password = String(companionPassword.password)
            companionState.text = "Connecting to $server…"
            Thread(
                {
                    var message = ""
                    try {
                        val client = CompanionClient(server, port, user, password)
                        client.connect()
                        val snapshot = client.snapshot()
                        message = "Connected to " + client.display() +
                            (if (client.version().isEmpty()) "" else " · Hole Shield ${client.version()}") +
                            " · ${DesktopApp.formatNumber(snapshot.gravityDomains)} domains blocked" +
                            (if (prefs.getBool("companionMode", false)) {
                                ""
                            } else {
                                " · Press Apply settings to use it"
                            })
                    } catch (e: Exception) {
                        message = e.message ?: ""
                    }
                    val text = message
                    SwingUtilities.invokeLater {
                        companionMessageAt = System.currentTimeMillis()
                        companionState.text = text
                    }
                },
                "companion-test",
            ).start()
        }

        private fun setPassword() {
            val password = webPassword.password
            if (password.isEmpty()) {
                setStatus("Enter a new password first.")
                return
            }
            val value = String(password)
            Arrays.fill(password, '\u0000')
            val user = webUser.text.trim()
            setStatus("Saving dashboard password…")
            app.inBackground(
                {
                    prefs.setWebPassword(value)
                    prefs.set("webUsername", user)
                    prefs.save()
                },
                {
                    webPassword.text = ""
                    loginState.text = "Login is on."
                    setStatus("Dashboard password updated.")
                },
            )
        }

        private fun parsePort(value: String, fallback: Int): Int {
            return try {
                value.trim().toInt()
            } catch (e: Exception) {
                fallback
            }
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            // Settings are form fields; do not overwrite what the user is typing.
            val warning = app.upstreamWarning()
            upstreamNote.text = warning
            upstreamNote.isVisible = warning.isNotEmpty()
            if (System.currentTimeMillis() - companionMessageAt > 30000L) {
                updateCompanionState()
            }
            if (!loginState.text.isNullOrEmpty()) return
            loadValues()
        }
    }

    // ------------------------------------------------------------------- about

    private inner class AboutPage : Page() {
        private val updateNotes = Widgets.label("", 11.5f, Font.PLAIN, 1)
        private val updateBar = JProgressBar(0, 1000)
        private val updateCheck = Widgets.PillButton("Check now", "refresh", Widgets.OUTLINE)
        private val updateAction =
            Widgets.PillButton("Download and install", "download", Widgets.PRIMARY)
        private val autoUpdate = Widgets.ToggleSwitch(prefs.getBool("autoUpdateCheck", true))
        private val showNotes = Widgets.ToggleSwitch(prefs.getBool("showUpdateNotes", true))
        private val updateSubtitle = Widgets.hint("")
        private val updateError = Widgets.label("", 11.5f, Font.PLAIN, 2)
        private var updateCardPanel: Widgets.RoundedPanel? = null
        private var updateExtra: JPanel? = null
        private var updateShownPhase: Updater.Phase? = null
        private var updateShownNotes = false
        private val scrollPane: JScrollPane

        init {
            val page = VerticalPanel()

            val about = card(26, 20, 24, 20)
            val hero = JPanel()
            hero.isOpaque = false
            hero.layout = BoxLayout(hero, BoxLayout.Y_AXIS)
            val appIconLabel = JLabel(appIcon(76))
            appIconLabel.alignmentX = Component.CENTER_ALIGNMENT
            hero.add(appIconLabel)
            val aboutName = Widgets.label(DesktopApp.NAME, 21f, Font.BOLD, 0)
            aboutName.alignmentX = Component.CENTER_ALIGNMENT
            aboutName.horizontalAlignment = SwingConstants.CENTER
            aboutName.border = EmptyBorder(12, 0, 0, 0)
            hero.add(aboutName)
            val aboutVersion = Widgets.label("Version ${DesktopApp.VERSION}", 11.5f, Font.PLAIN, 1)
            aboutVersion.alignmentX = Component.CENTER_ALIGNMENT
            aboutVersion.border = EmptyBorder(4, 0, 0, 0)
            hero.add(aboutVersion)
            val aboutBlurb = Widgets.label(
                "<html><div style='text-align:center'>" +
                    "Local DNS filtering for Windows, Linux and macOS.<br>" +
                    "Blocks ads, trackers and malware for every device on your network." +
                    "</div></html>",
                12f, Font.PLAIN, 1,
            )
            aboutBlurb.alignmentX = Component.CENTER_ALIGNMENT
            aboutBlurb.horizontalAlignment = SwingConstants.CENTER
            aboutBlurb.border = EmptyBorder(12, 0, 0, 0)
            hero.add(aboutBlurb)
            val aboutActions = JPanel(FlowLayout(FlowLayout.CENTER, 8, 0))
            aboutActions.isOpaque = false
            aboutActions.alignmentX = Component.CENTER_ALIGNMENT
            aboutActions.border = EmptyBorder(16, 0, 0, 0)
            val notes = Widgets.PillButton("Release notes", "list", Widgets.OUTLINE)
            notes.addActionListener {
                AppDirs.browse("https://dinosnore1.github.io/holeshield/")
            }
            aboutActions.add(notes)
            val privacy = Widgets.PillButton("Privacy", "globe", Widgets.OUTLINE)
            privacy.addActionListener {
                AppDirs.browse("https://dinosnore1.github.io/holeshield/privacy.html")
            }
            aboutActions.add(privacy)
            hero.add(aboutActions)
            val copyright = Widgets.label(
                "© 2026 Dino · Hole Shield is free and open source",
                10.5f, Font.PLAIN, 2,
            )
            copyright.alignmentX = Component.CENTER_ALIGNMENT
            copyright.horizontalAlignment = SwingConstants.CENTER
            copyright.border = EmptyBorder(18, 0, 0, 0)
            hero.add(copyright)
            about.add(hero, BorderLayout.CENTER)
            fitCard(about)
            page.add(about)
            page.add(Box.createVerticalStrut(14))

            val updates = updatesCard()
            syncUpdate()
            fitCard(updates)
            page.add(updates)

            scrollPane = pageScroll(page)
        }

        override fun scroll(): JScrollPane {
            return scrollPane
        }

        override fun refresh() {
            syncUpdate()
        }

        /** The updater's preferences, state and actions, directly below About. */
        private fun updatesCard(): Widgets.RoundedPanel {
            val card = card(18, 20, 18, 20)
            updateCardPanel = card

            // The actions sit in the header so the state block below stays quiet.
            val headerActions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
            headerActions.isOpaque = false
            headerActions.add(updateCheck)
            headerActions.add(updateAction)
            val header = JPanel(BorderLayout(12, 0))
            header.isOpaque = false
            val headCopy = JPanel()
            headCopy.isOpaque = false
            headCopy.layout = BoxLayout(headCopy, BoxLayout.Y_AXIS)
            headCopy.add(Widgets.label("Updates", 15f, Font.BOLD, 0))
            headCopy.add(updateSubtitle)
            header.add(headCopy, BorderLayout.CENTER)
            header.add(headerActions, BorderLayout.EAST)
            card.add(header, BorderLayout.NORTH)

            val body = JPanel()
            body.isOpaque = false
            body.layout = BoxLayout(body, BoxLayout.Y_AXIS)
            body.border = EmptyBorder(10, 0, 0, 0)

            autoUpdate.setSelected(prefs.getBool("autoUpdateCheck", true))
            autoUpdate.setOnChange { value ->
                prefs.setBool("autoUpdateCheck", value)
                app.inBackground({ prefs.save() }, null)
            }
            showNotes.setSelected(prefs.getBool("showUpdateNotes", true))
            showNotes.setOnChange { value ->
                prefs.setBool("showUpdateNotes", value)
                app.inBackground({ prefs.save() }, null)
                syncUpdate()
            }
            body.add(
                toggleRow(
                    "Check for updates automatically", autoUpdate,
                    "Looks for a new release once a day.",
                ),
            )
            body.add(
                toggleRow(
                    "Show what's new before updating", showNotes,
                    "Lists the changes in the installer.",
                ),
            )
            // Kept in one panel so a quick check does not leave empty space.
            val extra = JPanel()
            updateExtra = extra
            extra.isOpaque = false
            extra.layout = BoxLayout(extra, BoxLayout.Y_AXIS)
            extra.alignmentX = Component.LEFT_ALIGNMENT
            extra.border = EmptyBorder(14, 0, 0, 0)
            updateBar.isBorderPainted = false
            updateBar.alignmentX = Component.LEFT_ALIGNMENT
            updateBar.preferredSize = Dimension(100, 8)
            updateBar.maximumSize = Dimension(Int.MAX_VALUE, 8)
            extra.add(updateBar)
            updateNotes.alignmentX = Component.LEFT_ALIGNMENT
            extra.add(updateNotes)
            updateError.alignmentX = Component.LEFT_ALIGNMENT
            updateError.border = EmptyBorder(8, 0, 0, 0)
            extra.add(updateError)
            extra.isVisible = false
            body.add(extra)
            card.add(body, BorderLayout.CENTER)

            updateCheck.addActionListener { app.checkForUpdates() }
            updateAction.addActionListener {
                if (app.updater().phase() == Updater.Phase.READY) {
                    app.installUpdate()
                } else {
                    app.updater().prepare()
                }
            }
            return card
        }

        /** Shows the updater's current phase inside the Check now button. */
        fun syncUpdate() {
            val panel = updateCardPanel ?: return
            val updater = app.updater()
            val phase = updater.phase()
            val spinning = phase == Updater.Phase.CHECKING ||
                phase == Updater.Phase.DOWNLOADING ||
                phase == Updater.Phase.VERIFYING ||
                phase == Updater.Phase.INSTALLING
            var label = "Check now"
            var icon = "refresh"
            var role = -1
            when (phase) {
                Updater.Phase.CHECKING -> {
                    label = "Checking…"
                    icon = "refresh"
                }
                Updater.Phase.CURRENT -> {
                    label = "Up to date"
                    icon = "check"
                    role = 6
                }
                Updater.Phase.AVAILABLE -> {
                    label = "Check again"
                    icon = "refresh"
                }
                Updater.Phase.DOWNLOADING -> {
                    label = "Downloading…"
                    icon = "refresh"
                }
                Updater.Phase.VERIFYING -> {
                    label = "Verifying…"
                    icon = "refresh"
                }
                Updater.Phase.READY -> {
                    label = "Check again"
                    icon = "refresh"
                }
                Updater.Phase.INSTALLING -> {
                    label = "Installing…"
                    icon = "refresh"
                }
                Updater.Phase.FAILED -> {
                    label = "Retry check"
                    icon = "alert"
                    role = 3
                }
                Updater.Phase.UNSUPPORTED -> {
                    label = "Check now"
                    icon = "info"
                    role = 2
                }
                else -> {
                    label = "Check now"
                    icon = "refresh"
                }
            }
            updateCheck.text = label
            updateCheck.setIconName(icon)
            updateCheck.setIconRole(role)
            updateCheck.setSpinning(spinning)
            updateCheck.isEnabled = !spinning
            updateCheck.toolTipText = updater.message()

            val notesVisible = showNotes.isSelected() && showsNotes(phase) &&
                updater.notes().isNotEmpty()
            updateNotes.isVisible = notesVisible
            if (notesVisible) {
                updateNotes.text = "<html><body style='width:500px'>" +
                    escape(updater.notes()) + "</body></html>"
            }
            val currentCheck = updater.checkedAt()
            val checkedAt = if (currentCheck > 0) {
                currentCheck
            } else {
                prefs.getLong("lastUpdateCheck", 0L)
            }
            val total = updater.total()
            val barVisible = phase == Updater.Phase.DOWNLOADING
            updateBar.isVisible = barVisible
            updateBar.value = if (total > 0) (updater.done() * 1000 / total).toInt() else 0
            updateBar.maximum = 1000
            updateNotes.border = EmptyBorder(if (barVisible) 10 else 0, 0, 0, 0)

            val errorVisible = phase == Updater.Phase.FAILED ||
                phase == Updater.Phase.UNSUPPORTED
            updateError.isVisible = errorVisible
            if (errorVisible) {
                updateError.text = "<html><body style='width:640px'>" +
                    escape(updater.message()) + "</body></html>"
            }
            updateExtra?.let { extra ->
                extra.isVisible = barVisible || notesVisible || errorVisible
            }
            updateSubtitle.text = subtitleText(checkedAt)

            val details = if (phase == Updater.Phase.CURRENT) "" else detailsText(updater, phase)

            val canAct = phase == Updater.Phase.AVAILABLE || phase == Updater.Phase.READY ||
                (phase == Updater.Phase.FAILED && updater.hasRelease())
            updateAction.isVisible = canAct
            updateAction.isEnabled = !spinning
            updateAction.text =
                if (phase == Updater.Phase.READY) "Install and restart" else "Download and install"
            updateAction.toolTipText = if (details.isEmpty()) null else details
            if (phase != updateShownPhase || notesVisible != updateShownNotes) {
                if (phase == Updater.Phase.CURRENT && updateShownPhase != Updater.Phase.CURRENT) {
                    updateCheck.popIcon()
                }
                updateShownPhase = phase
                updateShownNotes = notesVisible
                refit(panel)
            } else {
                panel.repaint()
            }
        }

        /** Keeps the recency of the check in the card header, out of the body. */
        private fun subtitleText(checkedAt: Long): String {
            val base = "Installers are checked against the published SHA-256"
            if (checkedAt <= 0) return base + " before they run"
            return base + " · " + lastCheckedText(checkedAt)
        }

        private fun lastCheckedText(checkedAt: Long): String {
            if (checkedAt <= 0) return "Last checked: never"
            val minutes = maxOf(
                0,
                (System.currentTimeMillis() - checkedAt) / 60000L,
            )
            if (minutes < 1) return "Last checked: just now"
            if (minutes < 60) return "Last checked: $minutes min ago"
            val hours = minutes / 60
            if (hours < 24) {
                return "Last checked: $hours " + (if (hours == 1L) "hour ago" else "hours ago")
            }
            val days = hours / 24
            if (days < 7) {
                return "Last checked: $days " + (if (days == 1L) "day ago" else "days ago")
            }
            return "Last checked: " + SimpleDateFormat(
                "d MMM yyyy", Locale.getDefault(),
            ).format(Date(checkedAt))
        }

        private fun showsNotes(phase: Updater.Phase): Boolean {
            return when (phase) {
                Updater.Phase.AVAILABLE, Updater.Phase.READY,
                Updater.Phase.DOWNLOADING, Updater.Phase.INSTALLING,
                -> true
                else -> false
            }
        }

        /** The installer this build would fetch, or a note when the release has none. */
        private fun detailsText(updater: Updater, phase: Updater.Phase): String {
            if (!updater.hasRelease()) return ""
            val asset = updater.assetName()
            if (asset.isNotEmpty()) {
                return asset + (if (updater.size() > 0) " · ${megabytes(updater.size())}" else "")
            }
            // When the installed build is current the missing desktop asset is not
            // actionable, so the pane stays quiet instead of flagging an old manifest.
            return if (phase == Updater.Phase.CURRENT) "" else "No installer for this system"
        }

        private fun megabytes(bytes: Long): String {
            if (bytes >= 1024L * 1024L) return "${bytes / (1024L * 1024L)} MB"
            return "${maxOf(1L, bytes / 1024L)} KB"
        }

        private fun escape(value: String): String {
            return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        }
    }

    // -------------------------------------------------------------------- utils

    private fun stripScheme(url: String?): String {
        if (url == null) return ""
        return url.replaceFirst("^https?://", "")
    }

    private fun relative(at: Long): String {
        val seconds = maxOf(0, (System.currentTimeMillis() - at) / 1000)
        if (seconds < 60) return "${seconds}s ago"
        if (seconds < 3600) return "${seconds / 60}m ago"
        if (seconds < 86400) return "${seconds / 3600}h ago"
        return "${seconds / 86400}d ago"
    }
}
