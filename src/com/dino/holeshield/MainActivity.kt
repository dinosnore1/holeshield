package com.dino.holeshield

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Insets
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.function.Consumer

/**
 * One activity, a handful of screens, no fragments and no libraries. Every
 * action is a focusable row or button, so the same UI works with a TV remote,
 * a D-pad and touch. The layout compacts itself on phones and uses a
 * fullscreen immersive presentation only on television devices.
 */
class MainActivity : Activity() {

    private enum class Screen { HOME, SETTINGS, LISTS, SERVER, LOG, NETWORK, ABOUT }

    companion object {
        private const val REQ_VPN = 41
        private const val REQ_NOTIFICATION = 42
        private const val REQ_BACKUP_SAVE = 43
        private const val REQ_BACKUP_OPEN = 44
        private val TV_SAFE_VALUES = intArrayOf(0, 5, 10, 12, 15)

        private const val GRAVITY_CAP_MIN = 100000
        private const val GRAVITY_CAP_STEP = 10000
        private const val GRAVITY_CAP_MAX = 5000000
        private const val GRAVITY_CAP_STEPS =
            (GRAVITY_CAP_MAX - GRAVITY_CAP_MIN) / GRAVITY_CAP_STEP
        private const val GRAVITY_CAP_NO_LIMIT = GRAVITY_CAP_STEPS + 1

        /** Query-log rows are built per page: building all 200 at once stalled navigation. */
        private const val LOG_PAGE = 25
        private const val LOG_MAX = 200

        /** Inputs that change what the cached screens show. Prefs and rule edits bump the revision. */
        private fun screenKey(): Any {
            return listOf<Any>(
                Blocklist.revision(), DnsVpnService.running,
                DnsVpnService.starting, Blocklist.isUpdating(), Blocklist.blockedCount(),
            )
        }

        /** Finds the setting-row tag around the currently focused view. */
        private fun focusTag(view: View?): String? {
            var current: View? = view
            while (current != null) {
                val tag = current.tag
                if (tag is String) return tag
                current = current.parent as? View
            }
            return null
        }

        /** Removes the trailing gap so a stat row lines up with the card edge below it. */
        private fun trimLastMargin(row: LinearLayout) {
            val last = row.getChildAt(row.childCount - 1) ?: return
            val lp = last.layoutParams as? LinearLayout.LayoutParams ?: return
            lp.rightMargin = 0
            last.layoutParams = lp
        }

        private fun levelLabel(level: String?): String = when (level) {
            "lite" -> "Lite"
            "medium" -> "Medium"
            else -> "Maximum"
        }

        /** A short, distinguishable label for a blocklist URL. */
        private fun healthLabel(url: String?): String {
            return try {
                val parsed = URL(url)
                val path = parsed.path
                val slash = path?.lastIndexOf('/') ?: -1
                val tail = if (slash >= 0) path!!.substring(slash + 1) else path
                if (tail.isNullOrEmpty()) parsed.host ?: "" else tail
            } catch (e: Exception) {
                Prefs.hostOf(url)
            }
        }

        private fun listUrlCount(text: String?): Int {
            if (text == null) return 0
            var n = 0
            for (line in text.split("\n")) {
                if (line.trim().isNotEmpty() && !line.trim().startsWith("#")) n++
            }
            return n
        }

        private fun countLines(text: String?): Int {
            if (text.isNullOrBlank()) return 0
            var n = 0
            for (line in text.split(Regex("[\\n,]+"))) {
                if (line.trim().isNotEmpty()) n++
            }
            return n
        }

        private fun parsePort(text: String?, fallback: Int): Int {
            return try {
                val parsed = text!!.trim().toInt()
                if (parsed in 1..65535) parsed else fallback
            } catch (e: Exception) {
                fallback
            }
        }

        private fun csvCell(value: String?): String {
            val s = value ?: ""
            if (s.contains(',') || s.contains('"') || s.contains('\n')) {
                return "\"" + s.replace("\"", "\"\"") + "\""
            }
            return s
        }

        private fun gravityCapProgress(cap: Int): Int {
            if (cap <= 0) return GRAVITY_CAP_NO_LIMIT
            val step = (cap - GRAVITY_CAP_MIN) / GRAVITY_CAP_STEP
            return maxOf(0, minOf(GRAVITY_CAP_STEPS, step))
        }

        private fun gravityCapFromProgress(progress: Int): Int {
            if (progress >= GRAVITY_CAP_NO_LIMIT) return -1
            return GRAVITY_CAP_MIN +
                maxOf(0, minOf(GRAVITY_CAP_STEPS, progress)) * GRAVITY_CAP_STEP
        }

        private fun gravityCapDetail(enabled: Boolean, cap: Int): String {
            return if (enabled) {
                "Cap the loaded index · ${gravityCapLabel(cap)} shared by the " +
                    "enabled categories, Ads first"
            } else {
                "Off · loads every domain"
            }
        }

        private fun gravityCapLabel(cap: Int): String {
            if (cap <= 0) return "No limit"
            if (cap >= 1000000) {
                return String.format(Locale.US, "%.2fM", cap / 1000000.0)
            }
            return "${cap / 1000}K"
        }
    }

    /** A built Settings or Gravity screen, reused until its inputs change. */
    private class CachedScreen(
        val key: Any?,
        val view: View,
        val listCount: TextView?,
        val listUpdated: TextView?,
        val initialFocus: View?,
    )

    private lateinit var prefs: Prefs
    private var isTv = false
    private var screen: Screen = Screen.HOME
    private val handler = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newFixedThreadPool(2)
    private var statsLoading = false
    private var rollingTotals: Stats.RollingTotals? = null
    private var serverTopDomains: List<Stats.Top>? = null
    private var serverTopClients: List<Stats.Top>? = null

    private var root: FrameLayout? = null
    private var scroll: ScrollView? = null
    private var page: LinearLayout? = null
    private var initialFocus: View? = null

    private var autoStarted = false
    private var vpnConsentNeeded = false

    // Home screen views, updated in place so focus is never lost.
    private var shield: ShieldView? = null
    private var chip: TextView? = null
    private var railChip: TextView? = null
    private var navItems: LinkedHashMap<Screen, LinearLayout>? = null
    private var phoneNavItems: LinkedHashMap<Screen, TextView>? = null
    private var phoneNav: LinearLayout? = null
    private var heroTitle: TextView? = null
    private var heroStatus: TextView? = null
    private var heroSub: TextView? = null
    private var updateSub: TextView? = null
    private var updateCheck: TextView? = null
    private var updateNotes: TextView? = null
    private var updateMessage: TextView? = null
    private var updateExtra: LinearLayout? = null
    private var updateCard: LinearLayout? = null
    private var updateBar: LinearLayout? = null
    private var updateFill: View? = null
    private var updateRest: View? = null
    private var updateSpinner: Ui.SpinnerDrawable? = null
    private var primaryLabel: TextView? = null
    private var statQueries: TextView? = null
    private var statBlocked: TextView? = null
    private var statRate: TextView? = null
    private var netTitle: TextView? = null
    private var netDetail: TextView? = null
    private var netHint: TextView? = null
    private var recentBox: LinearLayout? = null
    private var recentSignature = ""

    // Server screen views.
    private var serverTitle: TextView? = null
    private var serverSub: TextView? = null
    private var serverQ: TextView? = null
    private var serverB: TextView? = null
    private var serverPct: TextView? = null
    private var serverGravity: TextView? = null
    private var serverError: TextView? = null
    private var serverInfo: TextView? = null
    private var serverTopBox: LinearLayout? = null
    private var serverClientBox: LinearLayout? = null
    private var serverTopSignature = ""
    private var serverClientSignature = ""

    // Blocklist screen views.
    private var listCount: TextView? = null
    private var listUpdated: TextView? = null

    private var logPage = LOG_PAGE
    private var logClearing = false

    private val screenCache: MutableMap<Screen, CachedScreen> = HashMap()

    private val tick: Runnable = object : Runnable {
        override fun run() {
            updateLive()
            handler.postDelayed(this, 1000L)
        }
    }

    private val stateReceiver: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            prefs = Prefs.load(context!!)
            vpnConsentNeeded = VpnService.prepare(context) != null
            if (screen == Screen.SETTINGS) {
                show(Screen.SETTINGS)
            } else {
                updateLive()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UpdateEngine.setListener(this::onUpdateStateChanged)
        isTv = isTelevision(this)
        Ui.setCompact(!isTv)
        requestedOrientation = if (isTv) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        prefs = Prefs.load(this)
        Ui.init(prefs.darkTheme(this), prefs.accent)
        window.setBackgroundDrawable(ColorDrawable(Ui.BG))
        vpnConsentNeeded = VpnService.prepare(this) != null
        if (!DnsVpnService.running && !DnsVpnService.starting) {
            Stats.load(this)
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        if (isTv) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        immersive()
        setContentView(createShell())
        val start = screenFromIntent(intent)
        show(start)
        val createdIntent = intent
        if (createdIntent != null &&
            createdIntent.getBooleanExtra("start_protection", false) &&
            !DnsVpnService.running
        ) {
            createdIntent.removeExtra("start_protection")
            handler.postDelayed(this::toggleProtection, 300L)
        }
        if (start == Screen.HOME && !prefs.onboardingDone) showOnboarding()
        requestNotificationPermission()
        if (!DnsVpnService.running && !DnsVpnService.starting) {
            loadGravityAsync()
        }
    }

    private fun screenFromIntent(intent: Intent?): Screen {
        if (intent == null) return Screen.HOME
        val action = intent.action
        if ("com.dino.holeshield.QUERYLOG" == action) return Screen.LOG
        if ("server" == intent.getStringExtra("screen")) return Screen.SERVER
        if (DnsVpnService.ACTION_PAUSE_30 == action) {
            pauseFor30()
            return Screen.HOME
        }
        return Screen.HOME
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent == null) return
        if (intent.getBooleanExtra("start_protection", false)) {
            if (DnsVpnService.running) show(Screen.HOME) else toggleProtection()
            return
        }
        val next = screenFromIntent(intent)
        show(next)
        intent.removeExtra("screen")
    }

    private fun pauseFor30() {
        prefs = Prefs.load(this)
        prefs.pauseBlocking(1800)
        prefs.save(this)
        Blocklist.applyPrefs(prefs)
        if (DnsVpnService.running) {
            val i = Intent(this, DnsVpnService::class.java)
            i.setAction(DnsVpnService.ACTION_RELOAD)
            startService(i)
        }
        updateLive()
    }

    private fun loadGravityAsync() {
        Blocklist.loadAsync(this) {
            if (isFinishing || isDestroyed) return@loadAsync
            if (screen == Screen.LISTS) show(Screen.LISTS) else updateLive()
        }
    }

    /**
     * First-run setup. Dashboard and LAN DNS are off by default; this screen is
     * the only place a new install can opt in before the settings screen.
     */
    private fun showOnboarding() {
        if (isFinishing || isDestroyed) return
        val box = Ui.column(this)
        val pad = Ui.dp(this, 22f)
        box.setPadding(pad, Ui.dp(this, 4f), pad, 0)

        val intro = Ui.text(
            this,
            "Hole Shield filters DNS on this device through Android's VPN " +
                "service. No traffic leaves the device except DNS lookups. " +
                "A local query log stays on this device and is never uploaded.",
            13f, Ui.DIM, false,
        )
        intro.setLineSpacing(Ui.dp(this, 3f).toFloat(), 1f)
        box.addView(intro)

        val sharing = Ui.caption(this, "OPTIONAL LAN SHARING")
        sharing.setPadding(0, Ui.dp(this, 16f), 0, Ui.dp(this, 6f))
        box.addView(sharing)

        val web = CheckBox(this)
        web.text = "Web dashboard and API on this network"
        web.textSize = 14f
        web.isChecked = false
        box.addView(web)

        val lan = CheckBox(this)
        lan.text = "LAN DNS server for other devices (port 5354)"
        lan.textSize = 14f
        lan.isChecked = false
        box.addView(lan)

        val note = Ui.text(
            this,
            "Both options are off by default. When enabled, any device on " +
                "your network can reach the dashboard or use this device " +
                "as a DNS server. Set a web password before exposing the " +
                "dashboard. You can change this later in Settings.",
            11.5f, Ui.FAINT, false,
        )
        note.setLineSpacing(Ui.dp(this, 2f).toFloat(), 1f)
        note.setPadding(0, Ui.dp(this, 10f), 0, 0)
        box.addView(note)

        Ui.builder(this)
            .setTitle("Welcome to Hole Shield")
            .setView(box)
            .setPositiveButton("Continue") { _, _ ->
                prefs = Prefs.load(this)
                prefs.onboardingDone = true
                prefs.webEnabled = web.isChecked
                prefs.lanDns = lan.isChecked
                prefs.save(this)
                if (DnsVpnService.running) restartIfRunning()
                updateLive()
            }
            .setNegativeButton("Keep everything local") { _, _ ->
                prefs = Prefs.load(this)
                prefs.onboardingDone = true
                prefs.webEnabled = false
                prefs.lanDns = false
                prefs.save(this)
                updateLive()
            }
            .show()
    }

    private fun confirmExposure(title: String, message: String, action: Runnable) {
        Ui.builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Enable") { _, _ -> action.run() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun immersive() {
        if (isTv) {
            window.decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE,
            )
            return
        }
        window.setStatusBarColor(Color.TRANSPARENT)
        window.setNavigationBarColor(Ui.BG)
        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (!Ui.dark) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.setSystemUiVisibility(flags)
    }

    private fun isTelevision(c: Context?): Boolean = Device.isTv(c)

    private fun createShell(): View {
        val rootView = FrameLayout(this)
        root = rootView
        rootView.setBackgroundColor(Ui.BG)
        rootView.addView(
            Backdrop(this),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val tvSafeOn = isTv && prefs.tvSafeArea > 0
        val useEdgeFade = !isTv || tvSafeOn
        val scrollView = ScrollView(this)
        scroll = scrollView
        scrollView.isFillViewport = true
        scrollView.clipToPadding = false
        scrollView.isVerticalScrollBarEnabled = false
        scrollView.overScrollMode = View.OVER_SCROLL_NEVER
        scrollView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        scrollView.isVerticalFadingEdgeEnabled = useEdgeFade
        scrollView.setFadingEdgeLength(Ui.dp(this, 48f))
        val pageView = Ui.column(this)
        page = pageView
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val safe = if (isTv) maxOf(0, minOf(18, prefs.tvSafeArea)) else 0
        val h: Int
        val v: Int
        val bottom: Int
        if (isTv && safe <= 0) {
            h = Ui.dp(this, 44f)
            v = Ui.dp(this, 34f)
            bottom = v
        } else if (isTv) {
            h = maxOf(Ui.dp(this, 48f), Math.round(screenW * safe / 100f))
            v = maxOf(
                Ui.dp(this, 30f),
                Math.round(screenH * (safe * 0.6f) / 100f),
            )
            bottom = v + Ui.dp(this, 46f)
        } else {
            h = Ui.dp(this, 20f)
            v = Ui.dp(this, 20f)
            bottom = v + Ui.dp(this, 28f)
        }
        pageView.setPadding(h, v, h, bottom)
        scrollView.addView(
            pageView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        val content = FrameLayout(this)
        content.addView(
            scrollView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        if (useEdgeFade) {
            val bottomFade = View(this)
            bottomFade.background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Ui.BG, Ui.withAlpha(Ui.BG, 0)),
            )
            bottomFade.isClickable = false
            bottomFade.isFocusable = false
            bottomFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            val fadeLp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, if (isTv) 72f else 40f),
            )
            fadeLp.gravity = Gravity.BOTTOM
            content.addView(bottomFade, fadeLp)
        }
        if (isTv) {
            val shell = Ui.row(this)
            shell.setBackgroundColor(Ui.BG)
            shell.addView(
                navRail(),
                LinearLayout.LayoutParams(
                    Ui.dp(this, 250f), ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            shell.addView(
                content,
                LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f,
                ),
            )
            rootView.addView(
                shell,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        } else {
            navItems = null
            val shell = Ui.column(this)
            shell.addView(
                content,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
                ),
            )
            shell.addView(
                phoneNav(),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            rootView.addView(
                shell,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        if (!isTv && Build.VERSION.SDK_INT >= 35) {
            rootView.setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.ime(),
                )
                scrollView.setPadding(0, bars.top, 0, 0)
                phoneNav?.setPadding(0, Ui.dp(this, 4f), 0, bars.bottom)
                insets
            }
        }
        return rootView
    }

    /** Persistent TV navigation rail. */
    private fun navRail(): View {
        val rail = Ui.column(this)
        rail.background = Ui.rounded(this, Ui.SURFACE_CONTAINER_LOW, 0f, 1, Ui.STROKE)
        rail.setPadding(
            Ui.dp(this, 16f), Ui.dp(this, 22f),
            Ui.dp(this, 16f), Ui.dp(this, 18f),
        )

        val brand = Ui.row(this)
        val logo = ShieldView(this)
        logo.setOn(true)
        logo.contentDescription = "Hole Shield"
        logo.layoutParams = Ui.lp(Ui.dp(this, 38f), Ui.dp(this, 38f))
        brand.addView(logo)
        val brandText = Ui.column(this)
        val name = Ui.text(this, "HOLE SHIELD TV", 15f, Ui.TEXT, true)
        name.letterSpacing = 0.08f
        brandText.addView(name)
        brandText.addView(Ui.caption(this, "SYSTEM DNS FILTER"))
        brand.addView(
            brandText,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, 10f), 0, 0, 0,
            ),
        )
        rail.addView(brand)

        val railChipView = Ui.chip(this)
        railChip = railChipView
        rail.addView(
            railChipView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16f), 0, 0,
            ),
        )

        rail.addView(section("NAVIGATION"))
        val itemsMap = LinkedHashMap<Screen, LinearLayout>()
        navItems = itemsMap
        itemsMap[Screen.HOME] = navItem("Home", Screen.HOME)
        itemsMap[Screen.SERVER] = navItem("Server", Screen.SERVER)
        itemsMap[Screen.LISTS] = navItem("Gravity & rules", Screen.LISTS)
        itemsMap[Screen.LOG] = navItem("Query log", Screen.LOG)
        itemsMap[Screen.SETTINGS] = navItem("Settings", Screen.SETTINGS)
        itemsMap[Screen.ABOUT] = navItem("About", Screen.ABOUT)
        val items = ArrayList(itemsMap.values)
        val ids = IntArray(items.size)
        for (i in items.indices) ids[i] = View.generateViewId()
        for (i in items.indices) {
            val item = items[i]
            item.id = ids[i]
            item.nextFocusDownId = ids[if (i < ids.size - 1) i + 1 else i]
            item.nextFocusUpId = ids[if (i > 0) i - 1 else i]
            rail.addView(
                item,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, if (i == 0) 0 else Ui.dp(this, 4f), 0, 0,
                ),
            )
        }
        rail.addView(View(this), Ui.lp(0, 1, 1f))
        rail.addView(Ui.text(this, "v" + Device.versionName(this), 10f, Ui.FAINT, false))
        return rail
    }

    private fun navItem(label: String, target: Screen): LinearLayout {
        val item = Ui.focusableCard(this, 16f)
        item.tag = "nav:" + target.name
        item.orientation = LinearLayout.HORIZONTAL
        val text = Ui.text(this, label, 15f, Ui.DIM, true)
        text.setTextColor(navColors())
        item.addView(text)
        item.background = navBg()
        item.setOnClickListener { show(target) }
        return item
    }

    private fun navColors(): ColorStateList {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_selected),
            intArrayOf(),
        )
        val colors = intArrayOf(Ui.PRIMARY, Ui.ON_PRIMARY_CONTAINER, Ui.DIM)
        return ColorStateList(states, colors)
    }

    private fun navBg(): StateListDrawable {
        val s = StateListDrawable()
        s.addState(
            intArrayOf(android.R.attr.state_focused),
            Ui.rounded(this, Ui.SURFACE_CONTAINER_HIGH, 16f, 2, Ui.withAlpha(Ui.PRIMARY, 0xCC)),
        )
        s.addState(
            intArrayOf(android.R.attr.state_selected),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 16f, 1, Ui.withAlpha(Ui.PRIMARY, 0x66)),
        )
        s.addState(intArrayOf(), Ui.rounded(this, Color.TRANSPARENT, 16f, 0, 0))
        return s
    }

    private fun updateNav() {
        val selected = screen
        navItems?.let { items ->
            for ((key, value) in items) {
                value.isSelected = key == selected
            }
        }
        phoneNavItems?.let { items ->
            for ((key, item) in items) {
                val on = key == selected
                val color = if (on) Ui.ON_PRIMARY_CONTAINER else Ui.DIM
                item.setTextColor(color)
                item.compoundDrawableTintList = ColorStateList.valueOf(color)
                item.background = if (on) Ui.rounded(this, Ui.PRIMARY_CONTAINER, 14f) else null
            }
        }
    }

    /** Compact bottom navigation for phones. */
    private fun phoneNav(): LinearLayout {
        val bar = Ui.column(this)
        bar.setBackgroundColor(Ui.SURFACE_CONTAINER_LOW)
        val line = View(this)
        line.setBackgroundColor(Ui.withAlpha(Ui.OUTLINE_VARIANT, 0x99))
        bar.addView(line, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1f)))
        val row = Ui.row(this)
        row.setPadding(Ui.dp(this, 4f), Ui.dp(this, 5f), Ui.dp(this, 4f), Ui.dp(this, 5f))
        val items = LinkedHashMap<Screen, TextView>()
        phoneNavItems = items
        items[Screen.HOME] = phoneNavItem("Home", R.drawable.ic_nav_home, Screen.HOME)
        items[Screen.SERVER] = phoneNavItem("Server", R.drawable.ic_nav_server, Screen.SERVER)
        items[Screen.LISTS] = phoneNavItem("Gravity", R.drawable.ic_nav_gravity, Screen.LISTS)
        items[Screen.LOG] = phoneNavItem("Log", R.drawable.ic_nav_log, Screen.LOG)
        items[Screen.SETTINGS] = phoneNavItem("Settings", R.drawable.ic_nav_settings, Screen.SETTINGS)
        items[Screen.ABOUT] = phoneNavItem("About", R.drawable.ic_nav_about, Screen.ABOUT)
        for (item in items.values) {
            row.addView(
                item,
                Ui.margins(
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 2f), 0, Ui.dp(this, 2f), 0,
                ),
            )
        }
        bar.addView(row)
        phoneNav = bar
        return bar
    }

    private fun phoneNavItem(label: String, icon: Int, target: Screen): TextView {
        val item = Ui.text(this, label, 10.5f, Ui.DIM, true)
        item.gravity = Gravity.CENTER
        item.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0)
        item.compoundDrawablePadding = Ui.dp(this, 4f)
        item.compoundDrawableTintList = ColorStateList.valueOf(Ui.DIM)
        item.setPadding(
            Ui.dp(this, 2f), Ui.dp(this, 6f),
            Ui.dp(this, 2f), Ui.dp(this, 6f),
        )
        item.isClickable = true
        item.isFocusable = true
        item.setOnClickListener { show(target) }
        return item
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onResume() {
        super.onResume()
        isTv = isTelevision(this)
        Ui.setCompact(!isTv)
        prefs = Prefs.load(this)
        if (Ui.init(prefs.darkTheme(this), prefs.accent) && root != null) {
            setContentView(createShell())
            show(screen)
        }
        vpnConsentNeeded = VpnService.prepare(this) != null
        if (UpdateEngine.phase() == UpdateEngine.Phase.NEEDS_PERMISSION &&
            UpdateEngine.permissionGranted(this)
        ) {
            UpdateEngine.install(this)
        }
        if (!autoStarted && prefs.protectionWanted && !DnsVpnService.running &&
            !vpnConsentNeeded
        ) {
            autoStarted = true
            startProtection(false)
        }
        updateLive()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(DnsVpnService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stateReceiver, filter)
        }
    }

    override fun onStop() {
        try {
            unregisterReceiver(stateReceiver)
        } catch (ignored: Exception) {
        }
        super.onStop()
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        isTv = isTelevision(this)
        Ui.setCompact(!isTv)
        requestedOrientation = if (isTv) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        prefs = Prefs.load(this)
        Ui.init(prefs.darkTheme(this), prefs.accent)
        if (root != null) {
            setContentView(createShell())
            show(screen)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        // Every setting is saved where it changes. Saving this snapshot here
        // can overwrite lastUpdate written by a background gravity update.
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) UpdateEngine.setListener(null)
        handler.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (screen != Screen.HOME) {
            show(Screen.HOME)
        } else {
            super.onBackPressed()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            show(Screen.SETTINGS)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            vpnConsentNeeded = VpnService.prepare(this) != null
            if (resultCode == RESULT_OK) {
                prefs.protectionWanted = true
                prefs.save(this)
                startProtection(false)
            } else {
                prefs.protectionWanted = false
                prefs.save(this)
                Ui.toast(this, "Protection needs VPN permission")
            }
            show(Screen.HOME)
            return
        }
        if (requestCode == REQ_BACKUP_SAVE && resultCode == RESULT_OK && data != null) {
            writeBackup(data.data)
            return
        }
        if (requestCode == REQ_BACKUP_OPEN && resultCode == RESULT_OK && data != null) {
            readBackup(data.data)
        }
    }

    // ------------------------------------------------------------------ screens

    private fun show(next: Screen) {
        val sameScreen = screen == next
        val scrollView = scroll
        val keepScroll = scrollView?.scrollY ?: 0
        val keepFocus = if (sameScreen) focusTag(currentFocus) else null
        screen = next
        if (next != Screen.LOG) logPage = LOG_PAGE
        initialFocus = null
        clearRefs()
        val pageView = page ?: return
        pageView.removeAllViews()
        val content: View
        val key = screenKey()
        val hit = if (sameScreen) null else screenCache[next]
        if (hit != null && hit.key == key) {
            content = hit.view
            listCount = hit.listCount
            listUpdated = hit.listUpdated
            initialFocus = hit.initialFocus
        } else {
            content = when (next) {
                Screen.SETTINGS -> settingsScreen()
                Screen.LISTS -> listsScreen()
                Screen.SERVER -> serverScreen()
                Screen.LOG -> logScreen()
                Screen.NETWORK -> networkScreen()
                Screen.ABOUT -> aboutScreen()
                else -> homeScreen()
            }
            if (next == Screen.SETTINGS || next == Screen.LISTS) {
                screenCache[next] = CachedScreen(key, content, listCount, listUpdated, initialFocus)
            }
        }
        pageView.addView(
            content,
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        if (!sameScreen) Ui.animateIn(content)
        if (sameScreen) {
            // Rebuilding the same screen (a setting toggle, for example) must
            // not jump back to the top. Re-focus the row the user was on, or
            // restore the scroll offset when focus was elsewhere.
            val target = if (keepFocus == null) null else pageView.findViewWithTag<View>(keepFocus)
            if (target != null) {
                val focus = target
                focus.postDelayed({ focus.requestFocus() }, 80L)
            } else {
                scrollView?.post { scrollView.scrollTo(0, keepScroll) }
            }
        } else {
            scrollView?.scrollTo(0, 0)
            initialFocus?.let { focus ->
                focus.postDelayed({ focus.requestFocus() }, 80L)
            }
        }
        updateLive()
        updateNav()
    }

    private fun clearRefs() {
        shield = null
        chip = if (isTv) railChip else null
        heroTitle = null
        heroStatus = null
        heroSub = null
        updateSub = null
        updateCheck = null
        updateNotes = null
        updateMessage = null
        updateExtra = null
        updateCard = null
        updateBar = null
        updateFill = null
        updateRest = null
        updateSpinner?.stop()
        updateSpinner = null
        primaryLabel = null
        statQueries = null
        statBlocked = null
        statRate = null
        netTitle = null
        netDetail = null
        netHint = null
        recentBox = null
        recentSignature = ""
        serverTitle = null
        serverSub = null
        serverQ = null
        serverB = null
        serverPct = null
        serverGravity = null
        serverError = null
        listCount = null
        listUpdated = null
    }

    private fun homeScreen(): LinearLayout {
        val col = Ui.column(this)

        if (!isTv) {
            val logo = ShieldView(this)
            logo.setOn(true)
            logo.contentDescription = "Hole Shield logo"
            logo.layoutParams = Ui.lp(Ui.dp(this, 36f), Ui.dp(this, 36f))
            val brand = Ui.column(this)
            val name = Ui.text(this, "HOLE SHIELD", 17f, Ui.TEXT, true)
            name.letterSpacing = 0.10f
            brand.addView(name)
            val tag = Ui.caption(this, "SYSTEM-WIDE DNS FILTER")
            tag.textSize = 9.5f
            brand.addView(tag)

            val chipView = Ui.chip(this)
            chip = chipView

            val top = Ui.row(this)
            top.addView(logo)
            top.addView(
                brand,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            top.addView(View(this), Ui.lp(0, 1, 1f))
            top.addView(chipView)
            add(col, top, 0)
        }

        // Hero
        val hero = if (isTv) Ui.row(this) else Ui.column(this)
        if (!isTv) hero.gravity = Gravity.CENTER_HORIZONTAL
        val heroBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Ui.mix(Ui.BG, Ui.PRIMARY_CONTAINER, 0.55f),
                Ui.mix(Ui.SURFACE_CONTAINER, Ui.BG, 0.35f),
                Ui.mix(Ui.BG, Ui.TERTIARY_CONTAINER, 0.30f),
            ),
        )
        heroBg.cornerRadius = Ui.dp(this, if (isTv) 32f else 24f).toFloat()
        heroBg.setStroke(Ui.dp(this, 1f), Ui.withAlpha(Ui.PRIMARY, 0x55))
        hero.background = heroBg
        val heroPad = if (isTv) 34 else 20
        hero.setPadding(
            Ui.dp(this, heroPad.toFloat()), Ui.dp(this, if (isTv) 28f else 18f),
            Ui.dp(this, heroPad.toFloat()), Ui.dp(this, if (isTv) 28f else 18f),
        )

        val shieldView = ShieldView(this)
        shield = shieldView
        shieldView.contentDescription = "Protection status"
        val shieldSize = if (isTv) 176 else 88
        shieldView.layoutParams = Ui.lp(Ui.dp(this, shieldSize.toFloat()), Ui.dp(this, shieldSize.toFloat()))
        hero.addView(shieldView)

        val heroText = Ui.column(this)
        val heroStatusView = Ui.text(this, "", if (isTv) 14f else 12.5f, Ui.DIM, true)
        heroStatus = heroStatusView
        heroStatusView.letterSpacing = 0.12f
        heroText.addView(heroStatusView)
        val heroTitleView = Ui.text(this, "", if (isTv) 40f else 28f, Ui.TEXT, true)
        heroTitle = heroTitleView
        heroTitleView.letterSpacing = -0.01f
        heroText.addView(
            heroTitleView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 6f), 0, 0,
            ),
        )
        val heroSubView = Ui.text(this, "", if (isTv) 14f else 13f, Ui.DIM, false)
        heroSub = heroSubView
        heroSubView.setLineSpacing(Ui.dp(this, if (isTv) 4f else 3f).toFloat(), 1f)
        if (isTv) heroSubView.maxWidth = Ui.dp(this, 760f)
        heroText.addView(
            heroSubView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 8f), 0, 0,
            ),
        )

        val heroButtons = if (isTv) Ui.row(this) else Ui.column(this)
        val primary = Ui.button(this, "", true)
        primaryLabel = primary
        primary.setOnClickListener { toggleProtection() }
        val setup = Ui.button(this, "Open server", false)
        setup.setOnClickListener { show(Screen.SERVER) }
        if (isTv) {
            heroButtons.addView(primary)
            heroButtons.addView(
                setup,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 12f), 0, 0, 0,
                ),
            )
        } else {
            heroButtons.addView(
                primary,
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            heroButtons.addView(
                setup,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 10f), 0, 0,
                ),
            )
        }
        heroText.addView(
            heroButtons,
            Ui.margins(
                Ui.lp(
                    if (isTv) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
                0, Ui.dp(this, if (isTv) 18f else 14f), 0, 0,
            ),
        )
        if (isTv) {
            hero.addView(
                heroText,
                Ui.margins(
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 28f), 0, 0, 0,
                ),
            )
        } else {
            hero.addView(
                heroText,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 14f), 0, 0,
                ),
            )
        }
        add(col, hero, if (isTv) 22 else 16)
        initialFocus = primary

        addPrivateDnsWarning(col)

        // Stats row
        val stats = Ui.row(this)
        statQueries = statCard(stats, if (isTv) "DNS QUERIES" else "QUERIES", "last 30 days", Ui.GREEN)
        statBlocked = statCard(stats, "BLOCKED", "gravity & rules", Ui.RED)
        statRate = statCard(stats, "BLOCK RATE", "of all lookups", Ui.BLUE)
        trimLastMargin(stats)
        add(col, stats, if (isTv) 18 else 14)

        // Server card
        val net = card(22)
        val netHead = Ui.row(this)
        netHead.addView(Ui.caption(this, "BUILT-IN FILTER"))
        netHead.addView(View(this), Ui.lp(0, 1, 1f))
        val open = Ui.button(this, "Open", false)
        open.minimumWidth = Ui.dp(this, 96f)
        open.setOnClickListener { show(Screen.SERVER) }
        netHead.addView(open)
        net.addView(netHead)
        val netTitleView = Ui.text(this, "", if (isTv) 22f else 20f, Ui.TEXT, true)
        netTitle = netTitleView
        net.addView(
            netTitleView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 10f), 0, 0,
            ),
        )
        val netDetailView = Ui.text(this, "", if (isTv) 14f else 13f, Ui.DIM, false)
        netDetail = netDetailView
        net.addView(
            netDetailView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 5f), 0, 0,
            ),
        )
        val netHintView = Ui.text(this, "", if (isTv) 12f else 11f, Ui.FAINT, false)
        netHint = netHintView
        net.addView(
            netHintView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 4f), 0, 0,
            ),
        )
        add(col, net, if (isTv) 18 else 14)

        // Recently blocked
        val recent = card(22)
        val recentHead = Ui.row(this)
        recentHead.addView(Ui.caption(this, "RECENTLY BLOCKED"))
        recentHead.addView(View(this), Ui.lp(0, 1, 1f))
        val all = Ui.button(this, "All", false)
        all.minimumWidth = Ui.dp(this, 78f)
        all.setOnClickListener { show(Screen.LOG) }
        recentHead.addView(all)
        recent.addView(recentHead)
        val recentBoxView = Ui.column(this)
        recentBox = recentBoxView
        recent.addView(
            recentBoxView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 8f), 0, 0,
            ),
        )
        add(col, recent, if (isTv) 18 else 14)

        val footer = Ui.text(
            this,
            if (isTv) {
                "OK select   ·   ← → move   ·   BACK return   ·   MENU settings"
            } else {
                "Tap a row to change it   ·   BACK returns"
            },
            11f, Ui.FAINT, false,
        )
        footer.gravity = Gravity.CENTER
        add(col, footer, if (isTv) 22 else 18)

        updateHomeLive()
        return col
    }

    private fun addPrivateDnsWarning(col: LinearLayout) {
        var mode: String? = null
        var host: String? = null
        try {
            mode = Settings.Global.getString(contentResolver, "private_dns_mode")
            host = Settings.Global.getString(contentResolver, "private_dns_specifier")
        } catch (ignored: Exception) {
        }
        if (mode != "hostname") return

        val warn = Ui.row(this)
        warn.background = Ui.rounded(
            this, Ui.TERTIARY_CONTAINER, 24f, 1,
            Ui.withAlpha(Ui.TERTIARY, 0x66),
        )
        val warnPad = if (isTv) 24 else 16
        warn.setPadding(
            Ui.dp(this, warnPad.toFloat()), Ui.dp(this, if (isTv) 18f else 14f),
            Ui.dp(this, warnPad.toFloat()), Ui.dp(this, if (isTv) 18f else 14f),
        )

        val text = Ui.column(this)
        val title = Ui.caption(this, "PRIVATE DNS IS ON")
        title.setTextColor(Ui.ON_TERTIARY_CONTAINER)
        text.addView(title)
        val name = if (host.isNullOrBlank()) "a private DNS hostname" else host.trim()
        val body = Ui.text(
            this,
            "This device is set to $name. Turn Private DNS off in the device's " +
                "network settings; otherwise DNS filtering may stop working.",
            13f, Ui.TEXT, false,
        )
        body.setLineSpacing(Ui.dp(this, 3f).toFloat(), 1f)
        if (isTv) body.maxWidth = Ui.dp(this, 1050f)
        text.addView(
            body,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 6f), 0, 0,
            ),
        )
        warn.addView(text)

        add(col, warn, 14)
    }

    private fun statCard(parent: LinearLayout, label: String, sub: String): TextView =
        statCard(parent, label, sub, Ui.TEXT)

    private fun statCard(parent: LinearLayout, label: String, sub: String, accent: Int): TextView {
        val c = Ui.column(this)
        c.background = Ui.rounded(
            this, Ui.mix(Ui.CARD, accent, 0.07f),
            if (isTv) 24f else 20f, 1, Ui.STROKE,
        )
        c.setPadding(
            Ui.dp(this, if (isTv) 20f else 16f), Ui.dp(this, if (isTv) 20f else 14f),
            Ui.dp(this, if (isTv) 20f else 16f), Ui.dp(this, if (isTv) 18f else 12f),
        )

        val cap = Ui.text(this, label, if (isTv) 15f else 11f, Ui.DIM, true)
        cap.letterSpacing = 0.12f
        c.addView(cap)
        val value = Ui.text(this, "—", if (isTv) 30f else 26f, accent, true)
        value.isSingleLine = true
        c.addView(
            value,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, if (isTv) 10f else 7f), 0, 0,
            ),
        )
        c.addView(Ui.text(this, sub, if (isTv) 12f else 11f, Ui.FAINT, false))

        val lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.rightMargin = Ui.dp(this, if (isTv) 14f else 8f)
        parent.addView(c, lp)
        return value
    }

    private fun card(padding: Int): LinearLayout {
        val l = Ui.column(this)
        val p = if (isTv) padding else minOf(18, padding)
        l.background = Ui.rounded(this, Ui.CARD, if (isTv) 28f else 22f, 1, Ui.STROKE)
        l.setPadding(
            Ui.dp(this, p.toFloat()), Ui.dp(this, if (isTv) 22f else 16f),
            Ui.dp(this, p.toFloat()), Ui.dp(this, if (isTv) 22f else 16f),
        )
        return l
    }

    // ------------------------------------------------------------ live updating

    private fun updateLive() {
        updateStatusChip()
        if (screen == Screen.HOME || screen == Screen.SERVER) refreshLiveStats()
        if (screen == Screen.HOME) updateHomeLive()
        if (screen == Screen.SERVER) updateServerLive()
        if (screen == Screen.LISTS) updateListsLive()
    }

    private fun refreshLiveStats() {
        if (statsLoading || io.isShutdown) return
        statsLoading = true
        val includeRankings = screen == Screen.SERVER
        io.execute {
            val totals = Stats.rollingTotals()
            val domains = if (includeRankings) Stats.topDomains(true, 8) else null
            val clients = if (includeRankings) Stats.topClients(8) else null
            handler.post {
                statsLoading = false
                if (isDestroyed || isFinishing) return@post
                rollingTotals = totals
                if (includeRankings) {
                    serverTopDomains = domains
                    serverTopClients = clients
                }
                if (screen == Screen.HOME) updateHomeLive()
                if (screen == Screen.SERVER) updateServerLive()
            }
        }
    }

    private fun showRollingTotals(queries: TextView?, blocked: TextView?, rate: TextView?) {
        val totals = rollingTotals ?: return
        queries?.text = Ui.count(totals.queries)
        blocked?.text = Ui.count(totals.blocked)
        rate?.text = Ui.percent(totals.rate())
    }

    private fun pausedChip(label: String) {
        Ui.setChip(
            chip ?: return, label, Ui.ON_TERTIARY_CONTAINER,
            Ui.TERTIARY_CONTAINER, Ui.withAlpha(Ui.TERTIARY, 0x66),
        )
    }

    private fun updateStatusChip() {
        val chipView = chip ?: return
        val running = DnsVpnService.running
        if (running && !prefs.blockingActive()) {
            pausedChip(
                if (prefs.scheduleEnabled && !prefs.scheduleActiveNow()) {
                    "OUTSIDE HOURS"
                } else {
                    "PAUSED"
                },
            )
        } else if (running) {
            Ui.setChip(
                chipView, "PROTECTED", Ui.ON_PRIMARY_CONTAINER,
                Ui.PRIMARY_CONTAINER, Ui.withAlpha(Ui.PRIMARY, 0x66),
            )
        } else if (DnsVpnService.starting) {
            pausedChip("STARTING")
        } else if (!prefs.protectionWanted) {
            Ui.setChip(
                chipView, "OFF", Ui.DIM, Ui.SURFACE_CONTAINER_HIGH,
                Ui.OUTLINE_VARIANT,
            )
        } else if (vpnConsentNeeded) {
            pausedChip("SETUP NEEDED")
        } else {
            pausedChip(if (DnsVpnService.lastError.isEmpty()) "STARTING" else "SETUP NEEDED")
        }
    }

    private fun updateHomeLive() {
        val running = DnsVpnService.running
        shield?.setOn(running)

        primaryLabel?.text = if (DnsVpnService.starting) {
            "Starting…"
        } else if (running) {
            "Turn off protection"
        } else {
            "Turn on protection"
        }

        updateStatusChip()

        val statusView = heroStatus
        if (statusView != null) {
            val color: Int
            val label: String
            if (running && prefs.blockingActive()) {
                color = Ui.GREEN
                val totals = rollingTotals
                label = if (totals == null) {
                    "● ACTIVE"
                } else {
                    "● ACTIVE · ${Ui.count(totals.blocked)} blocked · 30 days"
                }
            } else if (running) {
                color = Ui.AMBER
                label = "● PAUSED"
            } else if (!prefs.protectionWanted) {
                color = Ui.DIM
                label = "○ OFF"
            } else if (DnsVpnService.lastError.isNotEmpty() || vpnConsentNeeded) {
                color = Ui.AMBER
                label = "● NEEDS ATTENTION"
            } else {
                color = Ui.DIM
                label = "● STARTING"
            }
            statusView.setTextColor(color)
            statusView.text = label
        }

        heroTitle?.text = when {
            running && !prefs.blockingActive() ->
                if (prefs.scheduleEnabled && !prefs.scheduleActiveNow()) {
                    "Outside blocking hours"
                } else {
                    "Blocking is paused"
                }
            running -> "Hole Shield is filtering this device"
            !prefs.protectionWanted -> "Protection is off"
            vpnConsentNeeded -> "One tap to turn it on"
            DnsVpnService.lastError.isNotEmpty() -> "Protection needs attention"
            else -> "Starting protection…"
        }

        heroSub?.text = when {
            running && !prefs.blockingActive() ->
                if (prefs.scheduleEnabled && !prefs.scheduleActiveNow()) {
                    "Blocking is scheduled for ${Prefs.timeLabel(prefs.scheduleStart)}–" +
                        "${Prefs.timeLabel(prefs.scheduleEnd)}. DNS still resolves; " +
                        "gravity resumes automatically."
                } else {
                    "DNS still resolves through the embedded upstream, but gravity " +
                        "and custom block rules are off until you resume."
                }
            running ->
                "Every app on this device uses the built-in filter. Gravity, " +
                    "allow/deny rules and the query log run on the device itself."
            !prefs.protectionWanted ->
                "One switch stops ad and tracker DNS lookups for every app, " +
                    "including the home screen. No root needed."
            vpnConsentNeeded ->
                "Android asks for VPN permission once. It is only used to filter " +
                    "DNS on this device; no traffic is forwarded anywhere else."
            DnsVpnService.lastError.isNotEmpty() -> DnsVpnService.lastError
            else -> "Waiting for Android to bring the VPN up…"
        }

        showRollingTotals(statQueries, statBlocked, statRate)

        val titleView = netTitle
        if (titleView != null) {
            if (!running) {
                titleView.text = "Built-in filter is off"
                titleView.setTextColor(Ui.DIM)
            } else if (!prefs.blockingActive()) {
                titleView.text = "Blocking is paused"
                titleView.setTextColor(Ui.AMBER)
            } else {
                titleView.text = "Hole Shield is running on this device"
                titleView.setTextColor(Ui.GREEN)
            }
        }

        val detailView = netDetail
        if (detailView != null) {
            if (!running) {
                detailView.text = "Turn on protection to run the embedded DNS filter, " +
                    "dashboard and query log."
            } else {
                val url = NetInfo.dashboardUrl(this, prefs)
                detailView.text = if (url.isEmpty()) "Web dashboard is off" else "Dashboard: $url"
            }
        }

        val hintView = netHint
        if (hintView != null) {
            if (!running) {
                hintView.text = Ui.count(Blocklist.activeGravityDomains().toLong()) + " domains on gravity"
            } else {
                val dns = NetInfo.lanDnsUrl(this, prefs)
                var hint = (if (dns.isEmpty()) "LAN DNS off" else "LAN DNS $dns") +
                    " · " + Ui.count(Blocklist.activeGravityDomains().toLong()) + " domains"
                if (DnsVpnService.webError.isNotEmpty()) hint += " · web: ${DnsVpnService.webError}"
                if (DnsVpnService.lanDnsError.isNotEmpty()) {
                    hint += " · dns: ${DnsVpnService.lanDnsError}"
                }
                hintView.text = hint
            }
        }

        updateRecent()
    }

    private fun updateRecent() {
        val box = recentBox ?: return
        val recent = Stats.recent()
        val signature = recent.size.toString() + "|" +
            (if (recent.isEmpty()) "" else recent[0].name + recent[0].at)
        if (signature == recentSignature) return
        recentSignature = signature
        box.removeAllViews()
        if (recent.isEmpty()) {
            val empty = Ui.text(
                this,
                "Nothing blocked yet. That is either very good or protection is off.",
                14f, Ui.FAINT, false,
            )
            box.addView(empty)
            return
        }
        val shown = minOf(6, recent.size)
        val fmt = SimpleDateFormat("HH:mm", Locale.US)
        for (i in 0 until shown) {
            val b = recent[i]
            val row = Ui.row(this)
            row.addView(Ui.text(this, "●", 8f, Ui.GREEN, false))
            val name = Ui.text(this, b.name, 14f, Ui.TEXT, false)
            name.isSingleLine = true
            row.addView(
                name,
                Ui.margins(
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            row.addView(Ui.text(this, fmt.format(Date(b.at)), 11f, Ui.FAINT, false))
            box.addView(
                row,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, if (i == 0) 0 else Ui.dp(this, 8f), 0, 0,
                ),
            )
        }
    }

    // -------------------------------------------------------------- Server screen

    private fun serverScreen(): LinearLayout {
        val col = Ui.column(this)
        add(col, subHeader("Server", "Embedded DNS filter · dashboard · query log"), 0)

        val status = card(26)
        val titleView = Ui.text(
            this, "Filter is starting…", if (isTv) 27f else 24f, Ui.TEXT, true,
        )
        serverTitle = titleView
        status.addView(titleView)
        val subView = Ui.text(this, "", if (isTv) 13f else 12f, Ui.DIM, false)
        serverSub = subView
        status.addView(
            subView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 5f), 0, 0,
            ),
        )
        val errorView = Ui.text(this, "", if (isTv) 12f else 11.5f, Ui.AMBER, false)
        serverError = errorView
        errorView.setLineSpacing(Ui.dp(this, 3f).toFloat(), 1f)
        status.addView(
            errorView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 8f), 0, 0,
            ),
        )
        val infoView = Ui.text(this, "", if (isTv) 13f else 12f, Ui.DIM, false)
        serverInfo = infoView
        infoView.setLineSpacing(Ui.dp(this, 4f).toFloat(), 1f)
        status.addView(
            infoView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 10f), 0, 0,
            ),
        )
        add(col, status, if (isTv) 20 else 14)

        if (isTv) {
            val stats = Ui.row(this)
            serverQ = statCard(stats, "QUERIES", "last 30 days", Ui.GREEN)
            serverB = statCard(stats, "BLOCKED", "gravity & rules", Ui.RED)
            serverPct = statCard(stats, "PERCENT", "of all queries", Ui.AMBER)
            serverGravity = statCard(stats, "ON LISTS", "domains", Ui.BLUE)
            trimLastMargin(stats)
            add(col, stats, 18)
        } else {
            val stats1 = Ui.row(this)
            serverQ = statCard(stats1, "QUERIES", "last 30 days", Ui.GREEN)
            serverB = statCard(stats1, "BLOCKED", "gravity & rules", Ui.RED)
            trimLastMargin(stats1)
            add(col, stats1, 14)
            val stats2 = Ui.row(this)
            serverPct = statCard(stats2, "PERCENT", "of all queries", Ui.AMBER)
            serverGravity = statCard(stats2, "ON LISTS", "domains", Ui.BLUE)
            trimLastMargin(stats2)
            add(col, stats2, 8)
        }

        val pause5 = Ui.button(this, "Pause 5 min", false)
        pause5.setOnClickListener { setServerBlocking(false, 300) }
        val pause30 = Ui.button(this, "Pause 30 min", false)
        pause30.setOnClickListener { setServerBlocking(false, 1800) }
        val pause = Ui.button(this, "Pause", false)
        pause.setOnClickListener { setServerBlocking(false, 0) }
        val resume = Ui.button(this, "Resume", true)
        resume.setOnClickListener { setServerBlocking(true, 0) }
        val update = Ui.button(this, "Update gravity", false)
        update.setOnClickListener { updateBlocklist() }
        if (isTv) {
            val actions = Ui.row(this)
            actions.addView(pause5)
            actions.addView(
                pause30,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            actions.addView(
                pause,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            actions.addView(
                resume,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            actions.addView(
                update,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            add(col, actions, 18)
        } else {
            val actions = Ui.column(this)
            val first = Ui.row(this)
            first.addView(pause5)
            first.addView(
                pause30,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 8f), 0, 0, 0,
                ),
            )
            actions.addView(first)
            val second = Ui.row(this)
            second.addView(pause)
            second.addView(
                resume,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 8f), 0, 0, 0,
                ),
            )
            actions.addView(
                second,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 8f), 0, 0,
                ),
            )
            actions.addView(update)
            add(col, actions, 14)
        }
        initialFocus = pause5

        val top = card(22)
        top.addView(Ui.caption(this, "TOP BLOCKED DOMAINS"))
        val topBox = Ui.column(this)
        serverTopBox = topBox
        top.addView(
            topBox,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 8f), 0, 0,
            ),
        )
        add(col, top, if (isTv) 18 else 14)

        val clients = card(22)
        clients.addView(Ui.caption(this, "TOP CLIENTS"))
        val clientBox = Ui.column(this)
        serverClientBox = clientBox
        clients.addView(
            clientBox,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 8f), 0, 0,
            ),
        )
        add(col, clients, if (isTv) 18 else 14)

        val help = card(22)
        help.addView(Ui.caption(this, "EMBEDDED SERVER"))
        val body = Ui.text(
            this,
            "This device filters its own DNS through the VPN on port 53. " +
                "The dashboard and API listen on the web port, and other devices can use " +
                "the LAN DNS port. Android does not allow an unrooted app to bind port 53, " +
                "so LAN clients must use the high port shown above. Allow rules always win " +
                "over block rules. Pausing stops gravity and custom blocks for every client " +
                "but keeps DNS resolving.",
            13f, Ui.DIM, false,
        )
        body.setLineSpacing(Ui.dp(this, if (isTv) 4f else 3f).toFloat(), 1f)
        help.addView(
            body,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 10f), 0, 0,
            ),
        )
        val buttons = if (isTv) Ui.row(this) else Ui.column(this)
        val rules = Ui.button(this, "Add a rule", false)
        rules.setOnClickListener { show(Screen.LISTS) }
        val log = Ui.button(this, "Query log", false)
        log.setOnClickListener { show(Screen.LOG) }
        val edit = Ui.button(this, "Settings", false)
        edit.setOnClickListener { show(Screen.SETTINGS) }
        if (isTv) {
            buttons.addView(rules)
            buttons.addView(
                log,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            buttons.addView(
                edit,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
        } else {
            buttons.addView(
                rules,
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            buttons.addView(
                log,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 8f), 0, 0,
                ),
            )
            buttons.addView(
                edit,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 8f), 0, 0,
                ),
            )
        }
        help.addView(
            buttons,
            Ui.margins(
                Ui.lp(
                    if (isTv) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
                0, Ui.dp(this, 16f), 0, 0,
            ),
        )
        add(col, help, if (isTv) 18 else 14)

        updateServerLive()
        return col
    }

    private fun updateServerLive() {
        val titleView = serverTitle ?: return
        val subView = serverSub ?: return
        val errorView = serverError ?: return
        val running = DnsVpnService.running
        val paused = running && !prefs.blockingActive()
        if (!running) {
            titleView.text = "Filter is off"
            titleView.setTextColor(Ui.DIM)
        } else if (paused) {
            titleView.text = if (prefs.scheduleEnabled && !prefs.scheduleActiveNow()) {
                "Outside blocking hours"
            } else {
                "Blocking is paused"
            }
            titleView.setTextColor(Ui.AMBER)
        } else {
            titleView.text = "Hole Shield is blocking"
            titleView.setTextColor(Ui.GREEN)
        }

        val url = NetInfo.dashboardUrl(this, prefs)
        val dns = NetInfo.lanDnsUrl(this, prefs)
        val sub: String
        if (!running) {
            sub = "Turn on protection from the home screen to start the server."
        } else {
            sub = (if (url.isEmpty()) "Web dashboard off" else url) +
                (if (dns.isEmpty()) " · LAN DNS off" else " · LAN DNS $dns")
        }
        subView.text = sub

        val err = StringBuilder()
        if (!running && DnsVpnService.lastError.isNotEmpty()) {
            err.append(DnsVpnService.lastError)
        }
        if (running && paused) {
            val left = prefs.blockingRemainingSeconds()
            err.append("Blocking is off for every client.")
            if (left > 0) err.append(" Resumes in ").append(left).append("s.")
        }
        if (running && DnsVpnService.webError.isNotEmpty()) {
            if (err.isNotEmpty()) err.append("\n")
            err.append("Dashboard: ").append(DnsVpnService.webError)
        }
        if (running && DnsVpnService.lanDnsError.isNotEmpty()) {
            if (err.isNotEmpty()) err.append("\n")
            err.append("LAN DNS: ").append(DnsVpnService.lanDnsError)
        }
        errorView.text = err.toString()

        serverInfo?.let { infoView ->
            val login = if (!prefs.hasWebPassword()) {
                "not set"
            } else if (prefs.webUsername.isEmpty()) {
                "password only"
            } else {
                "user + password"
            }
            infoView.text = "Web login: $login" +
                "\nWeb server: " + (if (DnsVpnService.webRunning) "listening" else "off") +
                "   ·   LAN DNS: " + (if (DnsVpnService.lanDnsRunning) "listening" else "off") +
                "\nPort 53 on the LAN needs root; use ${prefs.lanDnsPort} instead."
        }

        showRollingTotals(serverQ, serverB, serverPct)
        serverGravity?.text = Ui.compactCount(Blocklist.activeGravityDomains().toLong())

        val topBox = serverTopBox
        val tops = serverTopDomains
        if (topBox != null && tops != null) {
            val sig = StringBuilder()
            for (t in tops) sig.append(t.key).append(t.count).append('|')
            if (sig.toString() != serverTopSignature || topBox.childCount == 0) {
                serverTopSignature = sig.toString()
                topBox.removeAllViews()
                if (tops.isEmpty()) {
                    topBox.addView(Ui.text(this, "No blocked queries yet.", 13f, Ui.FAINT, false))
                } else {
                    for (i in tops.indices) {
                        val t = tops[i]
                        val row = Ui.row(this)
                        row.addView(Ui.text(this, (i + 1).toString(), 11f, Ui.FAINT, false))
                        val name = Ui.text(this, t.key, 14f, Ui.TEXT, false)
                        name.isSingleLine = true
                        row.addView(
                            name,
                            Ui.margins(
                                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                                Ui.dp(this, 12f), 0, 0, 0,
                            ),
                        )
                        row.addView(Ui.text(this, Ui.count(t.count.toLong()), 12f, Ui.FAINT, false))
                        topBox.addView(
                            row,
                            Ui.margins(
                                Ui.lp(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                ),
                                0, if (i == 0) 0 else Ui.dp(this, 7f), 0, 0,
                            ),
                        )
                    }
                }
            }
        }

        val clientBox = serverClientBox
        val clientTops = serverTopClients
        if (clientBox != null && clientTops != null) {
            val sig = StringBuilder()
            for (t in clientTops) sig.append(t.key).append(t.count).append('|')
            if (sig.toString() != serverClientSignature || clientBox.childCount == 0) {
                serverClientSignature = sig.toString()
                clientBox.removeAllViews()
                if (clientTops.isEmpty()) {
                    clientBox.addView(Ui.text(this, "No queries yet.", 13f, Ui.FAINT, false))
                } else {
                    for (t in clientTops) {
                        val row = Ui.row(this)
                        var clientName = DnsEngine.clientName(t.key)
                        if (clientName != t.key) clientName += "  ·  ${t.key}"
                        val name = Ui.text(this, clientName, 13f, Ui.TEXT, false)
                        name.isSingleLine = true
                        row.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        row.addView(Ui.text(this, Ui.count(t.count.toLong()), 12f, Ui.FAINT, false))
                        clientBox.addView(
                            row,
                            Ui.margins(
                                Ui.lp(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                ),
                                0, Ui.dp(this, 7f), 0, 0,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun setServerBlocking(on: Boolean, seconds: Int) {
        prefs = Prefs.load(this)
        if (on) prefs.resumeBlocking() else prefs.pauseBlocking(seconds)
        prefs.save(this)
        reloadService()
        Ui.toast(
            this,
            when {
                on -> "Blocking resumed"
                seconds > 0 -> "Blocking paused for ${seconds / 60} min"
                else -> "Blocking paused until you resume"
            },
        )
        updateServerLive()
    }

    // --------------------------------------------------------- blocklist screen

    private fun listsScreen(): LinearLayout {
        val col = Ui.column(this)
        add(col, subHeader("Gravity & rules", "Blocklist sources, allow/deny and regex"), 0)

        val summary = card(26)
        val top = Ui.row(this)
        val left = Ui.column(this)
        left.addView(Ui.caption(this, "GRAVITY"))
        val listCountView = Ui.text(
            this, Ui.count(Blocklist.activeGravityDomains().toLong()) + " domains",
            if (isTv) 30f else 26f, Ui.TEXT, true,
        )
        listCount = listCountView
        left.addView(
            listCountView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 6f), 0, 0,
            ),
        )
        val listUpdatedView = Ui.text(
            this, "updated " + Ui.ago(prefs.lastUpdate),
            if (isTv) 12f else 11.5f, Ui.FAINT, false,
        )
        listUpdated = listUpdatedView
        left.addView(listUpdatedView)
        top.addView(left, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val update = Ui.button(this, "Update now", true)
        update.setOnClickListener { updateBlocklist() }
        top.addView(update)
        summary.addView(top)
        add(col, summary, if (isTv) 20 else 14)
        initialFocus = update

        val rows = Ui.column(this)
        rows.addView(
            settingRowToggle(
                "Gravity blocking",
                "Apply downloaded lists and custom rules on this device",
                prefs.localBlocking,
            ) {
                prefs.localBlocking = !prefs.localBlocking
                prefs.save(this)
                reloadService()
                show(Screen.LISTS)
            },
            rowLp(0),
        )

        rows.addView(
            settingRowToggle(
                "Block subdomains of list entries",
                "Match ads.example.com when example.com is on a list",
                prefs.blockSubdomains,
            ) {
                prefs.blockSubdomains = !prefs.blockSubdomains
                prefs.save(this)
                Blocklist.setBlockSubdomains(prefs.blockSubdomains)
                show(Screen.LISTS)
            },
            rowLp(1),
        )

        val customBlocked = countLines(prefs.customBlocked)
        val customAllowed = countLines(prefs.customAllowed)
        rows.addView(
            settingRow(
                "Add a custom rule", "Exact, wildcard or regex; allow or deny",
                "${customBlocked + customAllowed} custom",
            ) { addCustomRule() },
            rowLp(2),
        )
        rows.addView(
            settingRowToggle(
                "Block CNAME targets",
                "Also inspect CNAMEs in upstream answers",
                prefs.blockCname,
            ) {
                prefs.blockCname = !prefs.blockCname
                prefs.save(this)
                show(Screen.LISTS)
            },
            rowLp(3),
        )
        rows.addView(
            settingRow("Clear custom rules", "Remove every custom allow/deny entry", "") {
                clearCustom()
            },
            rowLp(4),
        )
        rows.addView(
            settingRow(
                "Blocklist sources",
                "One URL per line; hosts or adblock format",
                "${listUrlCount(prefs.blocklistUrls)} lists",
            ) { editListUrls() },
            rowLp(5),
        )
        rows.addView(
            settingRow(
                "Add maximum blocklists",
                "Append the ads, trackers, malware and TV-telemetry preset",
                if (maximumConfigured()) "Active" else "Add all",
            ) { addMaximumLists() },
            rowLp(6),
        )
        rows.addView(
            settingRow(
                "Per-client rules",
                "One per line: 192.168.1.50 ads.example.com  or  !example.com to allow",
                "${countLines(prefs.clientRules)} rules",
            ) { editClientRules() },
            rowLp(7),
        )
        add(col, rows, 0)

        col.addView(section("CATEGORIES"))
        val cats = Ui.column(this)
        cats.addView(
            categoryControlRow("Ads", "ads", "Ad, popup and CNAME ad lists"),
            rowLp(0),
        )
        cats.addView(
            categoryControlRow(
                "Trackers", "trackers",
                "CNAME trackers and smart-TV telemetry",
            ),
            rowLp(1),
        )
        cats.addView(
            categoryControlRow(
                "Malware", "malware",
                "URLhaus, phishing and malicious downloads",
            ),
            rowLp(2),
        )
        cats.addView(
            categoryControlRow("Adult", "adult", "Adult sites, plus SafeSearch"),
            rowLp(3),
        )
        cats.addView(
            categoryControlRow(
                "Piracy", "piracy",
                "Illegal distribution and piracy sites",
            ),
            rowLp(4),
        )
        cats.addView(
            categoryControlRow("Gambling", "gambling", "Betting and casino sites"),
            rowLp(5),
        )
        cats.addView(
            categoryControlRow("Dating", "dating", "Dating sites and apps"),
            rowLp(6),
        )
        cats.addView(
            categoryControlRow(
                "Social media", "social",
                "Classic social networks; messaging apps stay available",
            ),
            rowLp(7),
        )
        add(col, cats, 8)

        addHealthPanel(col)

        val note = card(22)
        note.addView(Ui.caption(this, "WHAT DNS CAN AND CANNOT DO"))
        val body = Ui.text(
            this,
            "The maximum preset is aggressive; if a service breaks, add an exact " +
                "allow rule. Tracker and malware/phishing lists add security coverage " +
                "on top of the ad lists. DNS filtering removes most banner, pre-roll " +
                "and tracker requests. It cannot remove ads served from the same " +
                "domain as the video, such as YouTube in-stream ads. It also cannot " +
                "hide the holes left by a blocked request. The downloaded list is " +
                "stored on the device; nothing is uploaded.",
            13f, Ui.DIM, false,
        )
        body.setLineSpacing(Ui.dp(this, 4f).toFloat(), 1f)
        note.addView(
            body,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 10f), 0, 0,
            ),
        )
        add(col, note, 18)

        updateListsLive()
        return col
    }

    private fun categoryControlRow(title: String, key: String, subtitle: String): LinearLayout {
        val r = Ui.row(this)
        r.background = Ui.focusableBg(this, if (isTv) 20f else 18f)
        val h = Ui.dp(this, if (isTv) 22f else 16f)
        val v = Ui.dp(this, if (isTv) 16f else 13f)
        r.setPadding(h, v, h, v)

        val text = Ui.column(this)
        text.addView(Ui.text(this, title, if (isTv) 16f else 15f, Ui.TEXT, true))
        var detail = levelLabel(prefs.categoryLevel(key))
        if (subtitle.isNotEmpty()) {
            detail = "$subtitle · $detail"
        }
        text.addView(
            Ui.text(this, detail, if (isTv) 11.5f else 11f, Ui.FAINT, false),
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 3f), 0, 0,
            ),
        )
        r.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val chevron = Ui.text(this, "›", if (isTv) 26f else 23f, Ui.DIM, false)
        chevron.gravity = Gravity.CENTER
        chevron.isFocusable = true
        chevron.isClickable = true
        val chevronBg = StateListDrawable()
        chevronBg.addState(
            intArrayOf(android.R.attr.state_focused),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        chevronBg.addState(
            intArrayOf(android.R.attr.state_pressed),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        chevronBg.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        chevron.background = chevronBg
        val chevronPadH = Ui.dp(this, if (isTv) 12f else 10f)
        chevron.setPadding(
            chevronPadH, Ui.dp(this, if (isTv) 6f else 4f),
            chevronPadH, Ui.dp(this, if (isTv) 6f else 4f),
        )
        chevron.setOnClickListener { chooseLevel(key, title) }
        r.addView(
            chevron,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, if (isTv) 12f else 8f), 0, 0, 0,
            ),
        )

        val divider = View(this)
        divider.setBackgroundColor(Ui.STROKE)
        val dividerLp = LinearLayout.LayoutParams(
            Ui.dp(this, 1f), Ui.dp(this, if (isTv) 32f else 28f),
        )
        dividerLp.setMargins(Ui.dp(this, if (isTv) 10f else 8f), 0, Ui.dp(this, if (isTv) 10f else 8f), 0)
        r.addView(divider, dividerLp)

        val toggleWrap = Ui.row(this)
        toggleWrap.isFocusable = true
        toggleWrap.isClickable = true
        val toggleBg = StateListDrawable()
        toggleBg.addState(
            intArrayOf(android.R.attr.state_focused),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        toggleBg.addState(
            intArrayOf(android.R.attr.state_pressed),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        toggleBg.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        toggleWrap.background = toggleBg
        val padH = Ui.dp(this, if (isTv) 10f else 8f)
        val padV = Ui.dp(this, if (isTv) 4f else 3f)
        toggleWrap.setPadding(padH, padV, padH, padV)
        val toggle = SwitchView(this)
        toggle.setCheckedImmediate(prefs.categoryEnabled(key))
        toggleWrap.addView(toggle)
        toggleWrap.setOnClickListener { toggleRuntimeCategory(key) }
        r.addView(
            toggleWrap,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, if (isTv) 10f else 6f), 0, 0, 0,
            ),
        )

        return r
    }

    private fun chooseLevel(key: String, title: String) {
        val levels = arrayOf("lite", "medium", "max")
        var selected = 2
        val current = prefs.categoryLevel(key)
        if (current == "lite") selected = 0
        else if (current == "medium") selected = 1
        chooseOption(
            title, "Choose how much of this category to block",
            arrayOf("Lite", "Medium", "Maximum"), selected,
        ) { index ->
            val level = levels[maxOf(0, minOf(2, index))]
            prefs.setCategoryLevel(key, level)
            enableCategory(key)
            prefs.blocklistUrls = Blocklists.applyLevel(prefs.blocklistUrls, key, level)
            prefs.save(this)
            Blocklist.setCategoryMask(prefs.categoryMask())
            show(Screen.LISTS)
            updateBlocklist()
        }
    }

    private fun enableCategory(key: String?) {
        when (key) {
            "ads" -> prefs.categoryAds = true
            "trackers" -> prefs.categoryTrackers = true
            "malware" -> prefs.categoryMalware = true
            "adult" -> prefs.categoryAdult = true
            "piracy" -> prefs.categoryPiracy = true
            "gambling" -> prefs.categoryGambling = true
            "dating" -> prefs.categoryDating = true
            "social" -> prefs.categorySocial = true
        }
    }

    private fun toggleRuntimeCategory(key: String) {
        var on = when (key) {
            "ads" -> !prefs.categoryAds
            "trackers" -> !prefs.categoryTrackers
            "malware" -> !prefs.categoryMalware
            "adult" -> !prefs.categoryAdult
            "piracy" -> !prefs.categoryPiracy
            "gambling" -> !prefs.categoryGambling
            "dating" -> !prefs.categoryDating
            else -> !prefs.categorySocial
        }
        when (key) {
            "ads" -> prefs.categoryAds = on
            "trackers" -> prefs.categoryTrackers = on
            "malware" -> prefs.categoryMalware = on
            "adult" -> {
                prefs.categoryAdult = on
                prefs.safeSearch = on
            }
            "piracy" -> prefs.categoryPiracy = on
            "gambling" -> prefs.categoryGambling = on
            "dating" -> prefs.categoryDating = on
            else -> prefs.categorySocial = on
        }
        // Switching a category off also drops its preset sources so the next
        // update deletes the file and stops downloading it. Switching it back
        // on re-adds its tier and fetches the list again.
        val next = Blocklists.applyLevel(
            prefs.blocklistUrls, key,
            if (on) prefs.categoryLevel(key) else "off",
        )
        val changed = next != prefs.blocklistUrls
        prefs.blocklistUrls = next
        val needUpdate = on && (changed || Blocklist.categoryFileMissing(this, key))
        prefs.save(this)
        Blocklist.setCategoryMask(prefs.categoryMask())
        Blocklist.bumpRevision()
        show(Screen.LISTS)
        if (needUpdate) updateBlocklist() else Ui.toast(this, if (on) "Category enabled" else "Category disabled")
        on = on
    }

    private fun gravityCapRow(): LinearLayout {
        val cardView = Ui.column(this)
        cardView.background = Ui.focusableBg(this, if (isTv) 20f else 18f)
        val h = Ui.dp(this, if (isTv) 22f else 16f)
        val v = Ui.dp(this, if (isTv) 16f else 13f)
        cardView.setPadding(h, v, h, v)

        val header = Ui.row(this)
        val text = Ui.column(this)
        text.addView(Ui.text(this, "Limit gravity size", if (isTv) 16f else 15f, Ui.TEXT, true))
        val detail = Ui.text(
            this, gravityCapDetail(prefs.gravityCapEnabled, prefs.gravityCap),
            if (isTv) 11.5f else 11f, Ui.FAINT, false,
        )
        detail.isSingleLine = true
        text.addView(
            detail,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 3f), 0, 0,
            ),
        )
        header.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val toggleWrap = Ui.row(this)
        toggleWrap.tag = "Limit gravity size"
        toggleWrap.isFocusable = true
        toggleWrap.isClickable = true
        val toggleBg = StateListDrawable()
        toggleBg.addState(
            intArrayOf(android.R.attr.state_focused),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        toggleBg.addState(
            intArrayOf(android.R.attr.state_pressed),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        toggleBg.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        toggleWrap.background = toggleBg
        val padH = Ui.dp(this, if (isTv) 10f else 8f)
        val padV = Ui.dp(this, if (isTv) 4f else 3f)
        toggleWrap.setPadding(padH, padV, padH, padV)
        val toggle = SwitchView(this)
        toggle.setCheckedImmediate(prefs.gravityCapEnabled)
        toggleWrap.addView(toggle)
        toggleWrap.setOnClickListener {
            prefs.gravityCapEnabled = !prefs.gravityCapEnabled
            if (prefs.gravityCapEnabled && prefs.gravityCap <= 0) {
                prefs.gravityCap = Prefs.DEFAULT_GRAVITY_CAP
            }
            prefs.save(this@MainActivity)
            show(Screen.SETTINGS)
            Ui.toast(
                this@MainActivity,
                if (prefs.gravityCapEnabled) {
                    "Gravity limit enabled; run Update gravity now to apply"
                } else {
                    "Gravity limit off; run Update gravity now to load every domain"
                },
            )
        }
        header.addView(
            toggleWrap,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, if (isTv) 10f else 6f), 0, 0, 0,
            ),
        )
        cardView.addView(header)

        if (!prefs.gravityCapEnabled) return cardView

        val slider = SeekBar(this)
        slider.max = GRAVITY_CAP_NO_LIMIT
        slider.progress = gravityCapProgress(prefs.gravityCap)
        slider.setKeyProgressIncrement(1)
        slider.isFocusable = false
        slider.setOnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                view.parent?.requestDisallowInterceptTouchEvent(true)
            } else if (event.action == MotionEvent.ACTION_UP ||
                event.action == MotionEvent.ACTION_CANCEL
            ) {
                view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        slider.progressTintList = ColorStateList.valueOf(Ui.PRIMARY)
        slider.thumbTintList = ColorStateList.valueOf(Ui.PRIMARY)
        slider.progressBackgroundTintList = ColorStateList.valueOf(Ui.OUTLINE_VARIANT)
        slider.setPadding(
            Ui.dp(this, 4f), Ui.dp(this, 6f),
            Ui.dp(this, 4f), Ui.dp(this, 4f),
        )
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val cap = gravityCapFromProgress(progress)
                prefs.gravityCap = cap
                if (!fromUser) prefs.save(this@MainActivity)
                detail.text = gravityCapDetail(true, cap)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                prefs.save(this@MainActivity)
                Ui.toast(this@MainActivity, "Run Update gravity now to apply the new limit")
            }
        })

        val sliderWrap = Ui.row(this)
        sliderWrap.tag = "Gravity limit"
        sliderWrap.isFocusable = true
        sliderWrap.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val sliderBg = StateListDrawable()
        sliderBg.addState(
            intArrayOf(android.R.attr.state_focused),
            Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999f),
        )
        sliderBg.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        sliderWrap.background = sliderBg
        sliderWrap.setPadding(
            Ui.dp(this, 6f), Ui.dp(this, 4f),
            Ui.dp(this, 6f), Ui.dp(this, 4f),
        )
        sliderWrap.addView(slider, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sliderWrap.setOnKeyListener { _, keyCode, event ->
            if (event != null && event.action == KeyEvent.ACTION_DOWN &&
                (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                    keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
            ) {
                val delta = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                slider.progress = maxOf(
                    0,
                    minOf(GRAVITY_CAP_NO_LIMIT, slider.progress + delta),
                )
                true
            } else {
                false
            }
        }
        cardView.addView(
            sliderWrap,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 8f), 0, 0,
            ),
        )
        return cardView
    }

    private fun addHealthPanel(col: LinearLayout) {
        val health = card(22)
        val lists = Blocklist.parseHealth(prefs.listHealth)
        var failures = 0
        for (h in lists) if (!h.ok) failures++

        val head = Ui.row(this)
        head.addView(Ui.caption(this, "BLOCKLIST HEALTH"))
        head.addView(View(this), Ui.lp(0, 1, 1f))
        val retry = Ui.button(
            this, if (failures > 0) "Retry failed" else "Update lists",
            failures > 0,
        )
        retry.setOnClickListener { updateBlocklist() }
        head.addView(retry)
        health.addView(head)

        if (lists.isEmpty()) {
            health.addView(
                Ui.text(
                    this,
                    "No download results yet. Update gravity to check every list.",
                    12.5f, Ui.FAINT, false,
                ),
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 8f), 0, 0,
                ),
            )
        } else {
            val ok = lists.size - failures
            health.addView(
                Ui.text(
                    this,
                    ok.toString() + " of " + lists.size +
                        (if (failures == 0) " lists healthy" else " lists healthy · $failures failed"),
                    11.5f, if (failures == 0) Ui.FAINT else Ui.RED, false,
                ),
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 8f), 0, 0,
                ),
            )
            for (i in lists.indices) {
                val h = lists[i]
                val row = Ui.row(this)
                row.addView(
                    Ui.text(
                        this, if (h.ok) "●" else "×", 10f,
                        if (h.ok) Ui.GREEN else Ui.RED, false,
                    ),
                )
                val url = Ui.text(this, healthLabel(h.url), 12.5f, Ui.TEXT, false)
                url.isSingleLine = true
                row.addView(
                    url,
                    Ui.margins(
                        Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                        Ui.dp(this, 8f), 0, 0, 0,
                    ),
                )
                val detail = if (h.ok) Ui.count(h.count.toLong()) + " domains" else
                    if (h.error.isEmpty()) "failed" else h.error
                row.addView(
                    Ui.text(
                        this, detail, 10.5f,
                        if (h.ok) Ui.FAINT else Ui.RED, false,
                    ),
                )
                health.addView(
                    row,
                    Ui.margins(
                        Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        0, if (i == 0) Ui.dp(this, 7f) else Ui.dp(this, 6f), 0, 0,
                    ),
                )
            }
        }
        add(col, health, if (isTv) 18 else 14)
    }

    private fun editClientRules() {
        editMultiline("Per-client rules", prefs.clientRules) { value ->
            prefs.clientRules = value
            prefs.save(this)
            Blocklist.applyPrefs(prefs)
            show(Screen.LISTS)
            Ui.toast(this, "Per-client rules saved")
        }
    }

    private fun updateListsLive() {
        listCount?.text = Ui.count(Blocklist.activeGravityDomains().toLong()) + " domains"
        listUpdated?.text = if (Blocklist.isUpdating()) {
            "updating…"
        } else {
            "updated " + Ui.ago(prefs.lastUpdate)
        }
    }

    private fun updateBlocklist() {
        if (Blocklist.isUpdating()) {
            Ui.toast(this, "An update is already running")
            return
        }
        Ui.toast(this, "Downloading blocklist…")
        updateListsLive()
        Blocklist.updateAsync(this) { _, message ->
            prefs = Prefs.load(this)
            Ui.toast(this, message)
            if (screen == Screen.LISTS) show(Screen.LISTS)
        }
    }

    private fun maximumConfigured(): Boolean {
        return Blocklists.hasAll(prefs.blocklistUrls) &&
            prefs.categoryLevel("ads") == "max" &&
            prefs.categoryLevel("trackers") == "max" &&
            prefs.categoryLevel("malware") == "max"
    }

    private fun addMaximumLists() {
        if (maximumConfigured()) {
            Ui.toast(this, "Maximum blocklists are already configured")
            return
        }
        Ui.builder(this)
            .setTitle("Add maximum blocklists?")
            .setMessage(
                "Adds ${Blocklists.count()} curated ad, tracker, malware " +
                    "and TV-telemetry lists. Existing custom sources and rules are " +
                    "kept. Downloading the full set can take a few minutes.",
            )
            .setPositiveButton("Add and update") { _, _ ->
                prefs.categoryAds = true
                prefs.categoryTrackers = true
                prefs.categoryMalware = true
                prefs.setCategoryLevel("ads", "max")
                prefs.setCategoryLevel("trackers", "max")
                prefs.setCategoryLevel("malware", "max")
                prefs.blocklistUrls = Blocklists.mergeMissing(prefs.blocklistUrls)
                prefs.lastUpdate = 0L
                prefs.save(this)
                show(Screen.LISTS)
                updateBlocklist()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addCustomRule() {
        val items = arrayOf(
            "Block exact domain",
            "Block wildcard (*.example.com)",
            "Block regex (/pattern/)",
            "Allow exact domain",
            "Allow wildcard (*.example.com)",
            "Allow regex (/pattern/)",
        )
        Ui.builder(this)
            .setTitle("Add a custom rule")
            .setItems(items) { _, which ->
                val allow = which >= 3
                val kind = when (which % 3) {
                    1 -> Blocklist.WILDCARD
                    2 -> Blocklist.REGEX
                    else -> Blocklist.EXACT
                }
                promptRule(allow, kind)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptRule(allow: Boolean, kind: Int) {
        val title = (if (allow) "Allow " else "Block ") +
            (when (kind) {
                Blocklist.WILDCARD -> "wildcard"
                Blocklist.REGEX -> "regex"
                else -> "domain"
            })
        edit(title, "", false) { value ->
            if (Blocklist.addRule(this, allow, kind, value)) {
                prefs = Prefs.load(this)
                Ui.toast(this, if (allow) "Allowed" else "Blocked")
                show(Screen.LISTS)
            } else {
                Ui.toast(
                    this,
                    if (kind == Blocklist.REGEX) {
                        "That regex is not valid"
                    } else {
                        "Use a domain like ads.example.com"
                    },
                )
            }
        }
    }

    private fun editListUrls() {
        editMultiline("Blocklist sources", prefs.blocklistUrls) { value ->
            val clean = StringBuilder()
            for (line in value.split("\n")) {
                val url = line.trim()
                if (url.isEmpty() || url.startsWith("#")) continue
                if (!validUrl(url, true)) {
                    Ui.toast(this, "Not an http(s) URL: $url")
                    return@editMultiline
                }
                if (clean.isNotEmpty()) clean.append('\n')
                clean.append(url)
            }
            prefs.blocklistUrls = clean.toString()
            prefs.save(this)
            show(Screen.LISTS)
        }
    }

    private fun clearCustom() {
        Ui.builder(this)
            .setTitle("Clear custom rules?")
            .setMessage(
                "Your added block and allow entries will be removed. " +
                    "The downloaded list stays.",
            )
            .setPositiveButton("Clear") { _, _ ->
                prefs.customBlocked = ""
                prefs.customAllowed = ""
                prefs.save(this)
                Blocklist.clearCustomInMemory()
                show(Screen.LISTS)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- log screen

    private fun logScreen(): LinearLayout {
        val col = Ui.column(this)
        add(col, subHeader("Query log", "Newest first · 30 days of history stay on the device"), 0)

        val actions = Ui.row(this)
        val actionWidth = if (isTv) ViewGroup.LayoutParams.WRAP_CONTENT else 0
        val actionWeight = if (isTv) 0f else 1f
        val actionGap = Ui.dp(this, 8f)
        val export = Ui.button(this, "Export CSV", false)
        export.setOnClickListener { shareLog() }
        actions.addView(export, Ui.lp(actionWidth, ViewGroup.LayoutParams.WRAP_CONTENT, actionWeight))
        val refresh = Ui.button(this, "Refresh", false)
        refresh.setOnClickListener { show(Screen.LOG) }
        actions.addView(
            refresh,
            Ui.margins(
                Ui.lp(actionWidth, ViewGroup.LayoutParams.WRAP_CONTENT, actionWeight),
                actionGap, 0, 0, 0,
            ),
        )
        val clear = Ui.button(this, "Clear log", false)
        clear.isEnabled = !logClearing
        clear.setOnClickListener { confirmClearLog(clear) }
        actions.addView(
            clear,
            Ui.margins(
                Ui.lp(actionWidth, ViewGroup.LayoutParams.WRAP_CONTENT, actionWeight),
                actionGap, 0, 0, 0,
            ),
        )
        add(col, actions, if (isTv) 8 else 6)
        initialFocus = refresh

        val results = Ui.column(this)
        val loading = Ui.text(this, "Loading queries…", 14f, Ui.DIM, false)
        results.addView(loading)
        add(col, results, if (isTv) 20 else 14)
        io.execute {
            val entries = Stats.log(LOG_MAX)
            handler.post {
                if (!isDestroyed && screen == Screen.LOG && results.isAttachedToWindow) {
                    populateLog(results, entries)
                }
            }
        }
        return col
    }

    private fun populateLog(results: LinearLayout, entries: List<Stats.Entry>) {
        results.removeAllViews()
        val shown = minOf(logPage, entries.size)
        val list = card(22)
        if (entries.isEmpty()) {
            val empty = Ui.text(
                this,
                "No queries in the retained history. Turn on protection and open " +
                    "an app to generate DNS traffic.",
                14f, Ui.DIM, false,
            )
            empty.setLineSpacing(Ui.dp(this, 4f).toFloat(), 1f)
            list.addView(empty)
        } else {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            for (i in 0 until shown) {
                val e = entries[i]
                val color = when {
                    e.blocked -> Ui.RED
                    e.status == "CACHED" -> Ui.BLUE
                    e.status == "ERROR" -> Ui.AMBER
                    else -> Ui.GREEN
                }
                if (isTv) {
                    val row = Ui.row(this)
                    row.addView(Ui.text(this, fmt.format(Date(e.at)), 11f, Ui.FAINT, false))
                    val status = Ui.text(this, e.status, 10f, color, true)
                    status.minimumWidth = Ui.dp(this, 86f)
                    row.addView(
                        status,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            Ui.dp(this, 10f), 0, 0, 0,
                        ),
                    )
                    val name = Ui.text(this, e.domain, 14f, Ui.TEXT, false)
                    name.isSingleLine = true
                    name.ellipsize = android.text.TextUtils.TruncateAt.END
                    row.addView(
                        name,
                        Ui.margins(
                            Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                            Ui.dp(this, 10f), 0, 0, 0,
                        ),
                    )
                    row.addView(Ui.text(this, e.typeName(), 10f, Ui.FAINT, false))
                    val category = Ui.text(
                        this,
                        if (e.category.isEmpty()) "—" else e.category, 9.5f, Ui.FAINT, false,
                    )
                    category.isSingleLine = true
                    category.minimumWidth = Ui.dp(this, 72f)
                    category.gravity = Gravity.END
                    row.addView(
                        category,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            Ui.dp(this, 10f), 0, 0, 0,
                        ),
                    )
                    val client = Ui.text(this, DnsEngine.clientName(e.client), 10f, Ui.FAINT, false)
                    client.minimumWidth = Ui.dp(this, 90f)
                    client.gravity = Gravity.END
                    row.addView(
                        client,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            Ui.dp(this, 12f), 0, 0, 0,
                        ),
                    )
                    makeLogRowFocusable(row)
                    row.setOnClickListener { showQueryActions(e) }
                    list.addView(
                        row,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            0, if (i == 0) 0 else Ui.dp(this, 8f), 0, 0,
                        ),
                    )
                } else {
                    val entry = Ui.column(this)
                    val meta = Ui.row(this)
                    meta.addView(Ui.text(this, fmt.format(Date(e.at)), 10.5f, Ui.FAINT, false))
                    val status = Ui.text(this, e.status, 9.5f, color, true)
                    meta.addView(
                        status,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            Ui.dp(this, 8f), 0, 0, 0,
                        ),
                    )
                    meta.addView(
                        Ui.text(this, e.typeName(), 9.5f, Ui.FAINT, false),
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            Ui.dp(this, 8f), 0, 0, 0,
                        ),
                    )
                    meta.addView(
                        Ui.text(
                            this,
                            if (e.category.isEmpty()) "—" else e.category, 9.5f, Ui.FAINT, false,
                        ),
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            Ui.dp(this, 8f), 0, 0, 0,
                        ),
                    )
                    meta.addView(View(this), Ui.lp(0, 1, 1f))
                    val client = Ui.text(this, DnsEngine.clientName(e.client), 9.5f, Ui.FAINT, false)
                    client.isSingleLine = true
                    client.maxWidth = Ui.dp(this, 120f)
                    client.gravity = Gravity.END
                    meta.addView(client)
                    entry.addView(meta)
                    val name = Ui.text(this, e.domain, 14f, Ui.TEXT, false)
                    name.isSingleLine = true
                    name.ellipsize = android.text.TextUtils.TruncateAt.END
                    entry.addView(
                        name,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            0, Ui.dp(this, 4f), 0, 0,
                        ),
                    )
                    makeLogRowFocusable(entry)
                    entry.setOnClickListener { showQueryActions(e) }
                    list.addView(
                        entry,
                        Ui.margins(
                            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            0, if (i == 0) 0 else Ui.dp(this, 10f), 0, 0,
                        ),
                    )
                }
            }
        }
        add(results, list, 0)

        if (entries.size > shown) {
            val more = Ui.button(
                this,
                "Show ${minOf(LOG_PAGE, entries.size - shown)} more",
                false,
            )
            more.setOnClickListener {
                logPage += LOG_PAGE
                val previousScroll = scroll?.scrollY ?: 0
                populateLog(results, entries)
                if (isTv) {
                    val expanded = results.getChildAt(0) as? LinearLayout
                    val firstNewRow = expanded?.getChildAt(shown)
                    firstNewRow?.post { firstNewRow.requestFocus() }
                } else {
                    scroll?.post { scroll?.scrollTo(0, previousScroll) }
                }
            }
            add(results, more, if (isTv) 16 else 12)
        }

        val note = Ui.text(
            this,
            "This screen shows recent queries. Browse older entries in the web dashboard’s Query log.",
            if (isTv) 12f else 11.5f, Ui.FAINT, false,
        )
        add(results, note, if (isTv) 16 else 12)
    }

    private fun confirmClearLog(button: TextView) {
        if (logClearing) return
        Ui.builder(this).setTitle("Clear query log?")
            .setMessage("This removes the retained queries and their counters from this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear log") { _, _ ->
                logClearing = true
                button.isEnabled = false
                io.execute {
                    Stats.clearLog(applicationContext)
                    handler.post {
                        logClearing = false
                        if (!isDestroyed && screen == Screen.LOG) show(Screen.LOG)
                    }
                }
            }.show()
    }

    private fun makeLogRowFocusable(row: View) {
        row.isFocusable = true
        row.isClickable = true
        if (isTv) {
            row.background = Ui.focusableBg(this, 12f)
            row.setPadding(
                Ui.dp(this, 10f), Ui.dp(this, 6f),
                Ui.dp(this, 10f), Ui.dp(this, 6f),
            )
        }
    }

    private fun showQueryActions(e: Stats.Entry?) {
        if (e == null || e.domain.isEmpty()) return
        val items = arrayOf(
            "Allow this domain",
            "Block this domain",
            "Allow subdomains",
            "Block subdomains",
            "Copy domain",
        )
        val content = Ui.column(this)
        content.setPadding(Ui.dp(this, 24f), 0, Ui.dp(this, 24f), Ui.dp(this, 8f))
        var details = e.status + " · " + e.typeName() + " · " + DnsEngine.clientName(e.client)
        if (e.category.isNotEmpty()) details += " · ${e.category}"
        add(content, Ui.text(this, details, 13f, Ui.DIM, false), 0)
        val dialog = Ui.builder(this).setTitle(e.domain)
            .setView(content).setNegativeButton("Cancel", null).create()
        for (i in items.indices) {
            val action = i
            val button = Ui.button(this, items[i], false)
            button.setOnClickListener {
                dialog.dismiss()
                if (action == 4) {
                    copyText("Domain", e.domain)
                    return@setOnClickListener
                }
                val allow = action % 2 == 0
                Blocklist.addRule(
                    this, allow,
                    if (action < 2) Blocklist.EXACT else Blocklist.WILDCARD,
                    e.domain,
                )
                prefs = Prefs.load(this)
                Ui.toast(this, if (allow) "Allowed" else "Blocked")
                show(Screen.LOG)
            }
            add(content, button, 8)
        }
        dialog.show()
        if (isTv) content.getChildAt(items.size)?.requestFocus()
    }

    private fun shareLog() {
        io.execute {
            val csv = logCsv()
            handler.post {
                if (!isDestroyed && !isFinishing && screen == Screen.LOG) sendLogCsv(csv)
            }
        }
    }

    private fun logCsv(): String {
        val entries = Stats.log(2000)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val csv = StringBuilder()
        csv.append("time,client,domain,type,status,upstream,rcode,ms,rule,category\n")
        for (e in entries) {
            csv.append(csvCell(fmt.format(Date(e.at)))).append(',')
                .append(csvCell(e.client)).append(',')
                .append(csvCell(e.domain)).append(',')
                .append(csvCell(e.typeName())).append(',')
                .append(csvCell(e.status)).append(',')
                .append(csvCell(e.upstream)).append(',')
                .append(csvCell(DnsPacket.rcodeName(e.rcode))).append(',')
                .append(e.ms).append(',')
                .append(csvCell(e.rule)).append(',')
                .append(csvCell(e.category)).append('\n')
        }
        return csv.toString()
    }

    private fun sendLogCsv(csv: String) {
        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/csv"
        send.putExtra(Intent.EXTRA_SUBJECT, "Hole Shield query log")
        send.putExtra(Intent.EXTRA_TEXT, csv)
        try {
            startActivity(Intent.createChooser(send, "Export query log"))
        } catch (e: Exception) {
            Ui.toast(this, "No app can receive the export on this device")
        }
    }

    private fun copyText(label: String, value: String) {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager?
            cm?.setPrimaryClip(ClipData.newPlainText(label, value))
            Ui.toast(this, "$label copied")
        } catch (e: Exception) {
            Ui.toast(this, "Could not copy")
        }
    }

    private fun settingsScreen(): LinearLayout {
        val col = Ui.column(this)
        add(
            col,
            subHeader(
                "Settings",
                if (isTv) "D-pad: up/down moves, OK changes" else "Tap a row to change it",
            ),
            0,
        )

        col.addView(section("PROTECTION"))
        val p = Ui.column(this)
        p.addView(
            settingRowToggle(
                "Protection", "DNS filtering for every app on this device",
                DnsVpnService.running,
            ) {
                toggleProtection()
                show(Screen.SETTINGS)
            },
            rowLp(0),
        )
        p.addView(
            settingRowToggle(
                "Start at boot", "Resume after the device restarts",
                prefs.startOnBoot,
            ) {
                prefs.startOnBoot = !prefs.startOnBoot
                prefs.save(this)
                show(Screen.SETTINGS)
            },
            rowLp(1),
        )
        p.addView(
            settingRowToggle(
                "Gravity blocking",
                "Apply downloaded lists and custom rules on this device",
                prefs.localBlocking,
            ) {
                prefs.localBlocking = !prefs.localBlocking
                prefs.save(this)
                reloadService()
                show(Screen.SETTINGS)
            },
            rowLp(2),
        )
        p.addView(
            settingRowToggle(
                "Force all DNS through the filter",
                "Capture hard-coded public resolvers (recommended)",
                prefs.forceDns,
            ) {
                prefs.forceDns = !prefs.forceDns
                prefs.save(this)
                restartIfRunning()
                show(Screen.SETTINGS)
            },
            rowLp(3),
        )
        add(col, p, 8)

        col.addView(section("BLOCKING HOURS"))
        val hours = Ui.column(this)
        hours.addView(
            settingRowToggle(
                "Scheduled blocking", "Only block inside the window below",
                prefs.scheduleEnabled,
            ) {
                prefs.scheduleEnabled = !prefs.scheduleEnabled
                prefs.save(this)
                reloadService()
                show(Screen.SETTINGS)
            },
            rowLp(0),
        )
        hours.addView(
            settingRow("Blocking starts", "24-hour time, for example 20:00", Prefs.timeLabel(prefs.scheduleStart)) {
                edit("Blocking starts", Prefs.timeLabel(prefs.scheduleStart), false, "HH:MM") { value ->
                    val minute = Prefs.parseTime(value)
                    if (minute >= 0) {
                        prefs.scheduleStart = minute
                        prefs.save(this)
                        reloadService()
                        show(Screen.SETTINGS)
                    } else {
                        Ui.toast(this, "Use HH:MM, for example 20:00")
                    }
                }
            },
            rowLp(1),
        )
        hours.addView(
            settingRow("Blocking ends", "Overnight windows are supported", Prefs.timeLabel(prefs.scheduleEnd)) {
                edit("Blocking ends", Prefs.timeLabel(prefs.scheduleEnd), false, "HH:MM") { value ->
                    val minute = Prefs.parseTime(value)
                    if (minute >= 0) {
                        prefs.scheduleEnd = minute
                        prefs.save(this)
                        reloadService()
                        show(Screen.SETTINGS)
                    } else {
                        Ui.toast(this, "Use HH:MM, for example 07:00")
                    }
                }
            },
            rowLp(2),
        )
        add(col, hours, 8)

        col.addView(section("BUILT-IN FILTER"))
        val ph = Ui.column(this)
        ph.addView(
            settingRowToggle(
                "Web dashboard", "Serve the dashboard and API on the LAN",
                prefs.webEnabled,
            ) {
                if (prefs.webEnabled) {
                    prefs.webEnabled = false
                    prefs.save(this)
                    restartIfRunning()
                    show(Screen.SETTINGS)
                } else {
                    confirmExposure(
                        "Expose the dashboard?",
                        "Any device on your network will be able to open the " +
                            "dashboard and API. Set a web password first if you do not want that.",
                    ) {
                        prefs.webEnabled = true
                        prefs.save(this)
                        restartIfRunning()
                        show(Screen.SETTINGS)
                    }
                }
            },
            rowLp(0),
        )
        ph.addView(
            settingRow("Network & sharing", "Copy the dashboard and DNS addresses", "Details") {
                show(Screen.NETWORK)
            },
            rowLp(1),
        )
        ph.addView(
            settingRow(
                "Web dashboard port", "Default 8080; port 80 is privileged",
                prefs.webPort.toString(),
            ) {
                edit("Web dashboard port", prefs.webPort.toString(), false) { value ->
                    val parsedPort = parsePort(value, -1)
                    if (parsedPort >= 0) {
                        prefs.webPort = parsedPort
                        prefs.save(this)
                        restartIfRunning()
                        show(Screen.SETTINGS)
                    } else {
                        Ui.toast(this, "Port must be 1–65535")
                    }
                }
            },
            rowLp(2),
        )
        ph.addView(
            settingRow(
                "Web username", "Optional; requires a web password",
                if (prefs.webUsername.isEmpty()) "not set" else prefs.webUsername,
            ) {
                edit(
                    "Web username", prefs.webUsername, false,
                    "Leave empty for password-only login",
                ) { value ->
                    val user = value.trim()
                    if (user.length > 64 || user.contains(':') ||
                        user.contains(' ') || user.contains('\t')
                    ) {
                        Ui.toast(this, "Use up to 64 characters; no spaces or ':'")
                    } else {
                        prefs.webUsername = user
                        prefs.save(this)
                        Ui.toast(
                            this,
                            if (user.isEmpty()) "Web username cleared" else "Web username saved",
                        )
                        show(Screen.SETTINGS)
                    }
                }
            },
            rowLp(3),
        )
        ph.addView(
            settingRow(
                "Web password", "PBKDF2 hash; username + password when set",
                if (prefs.hasWebPassword()) "set" else "not set",
            ) {
                edit("Web password", "", true, "Leave empty to clear the web login") { value ->
                    prefs.setWebPassword(value)
                    prefs.save(this)
                    Ui.toast(
                        this,
                        if (value.isEmpty()) "Web login cleared" else "Web password saved",
                    )
                    show(Screen.SETTINGS)
                }
            },
            rowLp(4),
        )
        ph.addView(
            settingRow("Log out all web sessions", "Invalidate every browser session", "") {
                prefs.logoutAllWebSessions()
                prefs.save(this)
                Ui.toast(this, "All web sessions will be signed out")
                show(Screen.SETTINGS)
            },
            rowLp(5),
        )
        ph.addView(
            settingRowToggle(
                "LAN DNS server", "UDP and TCP listener for other devices",
                prefs.lanDns,
            ) {
                if (prefs.lanDns) {
                    prefs.lanDns = false
                    prefs.save(this)
                    restartIfRunning()
                    show(Screen.SETTINGS)
                } else {
                    confirmExposure(
                        "Expose LAN DNS?",
                        "Other devices on your network will be able to use this " +
                            "device as a DNS server on the high port. Android " +
                            "does not allow port 53 without root.",
                    ) {
                        prefs.lanDns = true
                        prefs.save(this)
                        restartIfRunning()
                        show(Screen.SETTINGS)
                    }
                }
            },
            rowLp(6),
        )
        ph.addView(
            settingRow(
                "LAN DNS port", "5354 by default; port 53 needs root",
                prefs.lanDnsPort.toString(),
            ) {
                edit("LAN DNS port", prefs.lanDnsPort.toString(), false) { value ->
                    val parsedPort = parsePort(value, -1)
                    if (parsedPort >= 0) {
                        prefs.lanDnsPort = parsedPort
                        prefs.save(this)
                        restartIfRunning()
                        show(Screen.SETTINGS)
                    } else {
                        Ui.toast(this, "Port must be 1–65535")
                    }
                }
            },
            rowLp(7),
        )
        ph.addView(
            settingRow(
                "Blocking", "Open the server screen to pause or resume",
                if (prefs.blockingActive()) "On" else "Paused",
            ) { show(Screen.SERVER) },
            rowLp(8),
        )
        add(col, ph, 8)

        col.addView(section("UPSTREAM"))
        val up = Ui.column(this)
        up.addView(
            settingRow("Fallback DNS", "Used for allowed and cache-miss lookups", fallbackLabel()) {
                chooseOption(
                    "Fallback DNS",
                    "Used for allowed and cache-miss lookups",
                    arrayOf("Encrypted (DoH)", "DNS-over-TLS (DoT)", "Plain DNS", "Off"),
                    fallbackIndex(),
                    this::setFallback,
                )
            },
            rowLp(0),
        )
        up.addView(
            settingRow("Encrypted DNS server", "DoH endpoint for the fallback", Prefs.hostOf(prefs.dohUrl)) {
                chooseDoh()
            },
            rowLp(1),
        )
        up.addView(
            settingRow("DNS-over-TLS server", "Hostname used when DoT is selected", prefs.dotHost) {
                chooseDot()
            },
            rowLp(2),
        )
        up.addView(
            settingRow("Blocked response", "What clients receive for a blocked name", blockedResponseLabel()) {
                chooseOption(
                    "Blocked response",
                    "What clients receive for a blocked name",
                    arrayOf("0.0.0.0", "NXDOMAIN", "NODATA"),
                    blockedResponseIndex(),
                    this::setBlockedResponse,
                )
            },
            rowLp(3),
        )
        add(col, up, 8)

        col.addView(section("GRAVITY"))
        val bl = Ui.column(this)
        bl.addView(
            settingRow(
                "Update gravity now", "Download every enabled list and reload",
                if (Blocklist.isUpdating()) "working" else Ui.ago(prefs.lastUpdate),
            ) { updateBlocklist() },
            rowLp(0),
        )
        bl.addView(
            settingRow(
                "Blocklist sources", "One hosts/adblock URL per line",
                "${listUrlCount(prefs.blocklistUrls)} lists",
            ) { editListUrls() },
            rowLp(1),
        )
        bl.addView(gravityCapRow(), rowLp(2))
        bl.addView(
            settingRow("Test protection", "Resolve a known ad domain through the VPN", "Run") {
                testProtection()
            },
            rowLp(3),
        )
        add(col, bl, 8)

        col.addView(section("APPEARANCE"))
        val appearance = Ui.column(this)
        appearance.addView(
            settingRow("Theme", "Follow the device, or force dark or light", themeLabel()) {
                chooseOption(
                    "Theme",
                    "Choose the app appearance",
                    arrayOf("System", "Dark", "Light"),
                    themeIndex(),
                    this::setThemeMode,
                )
            },
            rowLp(0),
        )
        appearance.addView(
            settingRow(
                "Accent color", "Buttons, charts and selected controls",
                if (AccentPalette.fromId(prefs.accent) === AccentPalette.DEFAULT) {
                    "Default"
                } else {
                    prefs.accent
                },
            ) { chooseAccent() },
            rowLp(1),
        )
        add(col, appearance, 8)

        col.addView(section("SYSTEM"))
        val sys = Ui.column(this)
        sys.addView(
            settingRow("Restart protection", "Apply network changes", "Restart") {
                restartIfRunning()
                Ui.toast(this, if (DnsVpnService.running) "Restarting…" else "Protection is off")
            },
            rowLp(0),
        )
        var sysRow = 1
        if (isTv) {
            sys.addView(
                settingRow(
                    "TV safe area",
                    "Increase this if your TV crops the outer edges",
                    if (prefs.tvSafeArea <= 0) "Off" else "${prefs.tvSafeArea}%",
                ) {
                    chooseOption(
                        "TV safe area",
                        "Inset content if your TV crops the edges",
                        arrayOf("Off", "5%", "10%", "12%", "15%"),
                        safeAreaIndex(),
                        this::setSafeArea,
                    )
                },
                rowLp(sysRow++),
            )
        }
        sys.addView(
            settingRow(
                "Back up settings",
                "Settings, rules, lists and query log as JSON",
                "Export",
            ) { startBackup() },
            rowLp(sysRow++),
        )
        sys.addView(
            settingRow(
                "Restore settings",
                "Replace settings and merge query history from a backup",
                "Import",
            ) { startRestore() },
            rowLp(sysRow),
        )
        add(col, sys, 8)

        val foot = Ui.text(
            this,
            "Changing the web/LAN ports, upstream or capture settings restarts " +
                "the VPN automatically. Port 53 on the LAN needs root; the LAN DNS " +
                "listener uses the high port shown on the server screen.",
            12f, Ui.FAINT, false,
        )
        add(col, foot, 18)

        // Keep the last focused card clear of the screen edge on TVs.
        col.addView(Ui.spacer(this, if (isTv) 20 else 14))

        initialFocus = p.getChildAt(0)
        return col
    }

    private fun chooseOption(
        title: String,
        subtitle: String?,
        labels: Array<String>,
        selected: Int,
        done: Consumer<Int>,
    ) {
        val box = Ui.column(this)
        val pad = Ui.dp(this, if (isTv) 34f else 26f)
        box.setPadding(pad, Ui.dp(this, if (isTv) 24f else 20f), pad, Ui.dp(this, if (isTv) 22f else 16f))
        box.minimumWidth = Ui.dp(this, if (isTv) 540f else 340f)

        val dialog = Ui.builder(this).setView(box).create()

        val header = Ui.row(this)
        val icon = ShieldView(this)
        icon.setOn(true)
        icon.layoutParams = Ui.lp(Ui.dp(this, 32f), Ui.dp(this, 32f))
        header.addView(icon)
        val titles = Ui.column(this)
        titles.addView(Ui.text(this, title, if (isTv) 20f else 18f, Ui.TEXT, true))
        if (!subtitle.isNullOrEmpty()) {
            val sub = Ui.text(this, subtitle, if (isTv) 12f else 11.5f, Ui.DIM, false)
            sub.setLineSpacing(Ui.dp(this, 2f).toFloat(), 1f)
            titles.addView(
                sub,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 3f), 0, 0,
                ),
            )
        }
        header.addView(
            titles,
            Ui.margins(
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                Ui.dp(this, 12f), 0, 0, 0,
            ),
        )
        val close = Ui.text(this, "×", if (isTv) 22f else 20f, Ui.DIM, false)
        close.gravity = Gravity.CENTER
        close.isFocusable = true
        close.isClickable = true
        close.setPadding(
            Ui.dp(this, 10f), Ui.dp(this, 2f),
            Ui.dp(this, 4f), Ui.dp(this, 4f),
        )
        close.setOnClickListener { dialog.dismiss() }
        header.addView(close)
        box.addView(header)

        val divider = View(this)
        divider.setBackgroundColor(Ui.withAlpha(Ui.OUTLINE_VARIANT, 0x99))
        box.addView(
            divider,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1f)),
                0, Ui.dp(this, 14f), 0, Ui.dp(this, 8f),
            ),
        )

        var first: LinearLayout? = null
        for (i in labels.indices) {
            val which = i
            val isSelected = i == selected
            val row = Ui.focusableCard(this, 14f)
            row.orientation = LinearLayout.HORIZONTAL
            row.isSelected = isSelected
            row.background = optionBg(isSelected)
            val mark = Ui.text(
                this, if (isSelected) "●" else "○",
                if (isTv) 16f else 15f,
                if (isSelected) Ui.ON_PRIMARY_CONTAINER else Ui.DIM, false,
            )
            row.addView(mark)
            val label = Ui.text(
                this, labels[i], if (isTv) 15f else 14f,
                if (isSelected) Ui.ON_PRIMARY_CONTAINER else Ui.TEXT, false,
            )
            row.addView(
                label,
                Ui.margins(
                    Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
            row.contentDescription = labels[i] + (if (isSelected) " selected" else "")
            row.setOnClickListener {
                dialog.dismiss()
                done.accept(which)
            }
            box.addView(
                row,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, if (i == 0) 0 else Ui.dp(this, 5f), 0, 0,
                ),
            )
            if (i == 0) first = row
        }

        val actions = Ui.row(this)
        actions.gravity = Gravity.END
        val cancel = Ui.button(this, "Cancel", false)
        cancel.setOnClickListener { dialog.dismiss() }
        actions.addView(cancel)
        box.addView(
            actions,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 14f), 0, 0,
            ),
        )

        val focusFirst = first
        dialog.setOnShowListener { focusFirst?.requestFocus() }
        dialog.show()
        Ui.tintDialog(dialog)
    }

    private fun optionBg(selected: Boolean): StateListDrawable {
        val s = StateListDrawable()
        s.addState(
            intArrayOf(android.R.attr.state_focused),
            Ui.rounded(this, Ui.SURFACE_CONTAINER_HIGH, 14f, 2, Ui.withAlpha(Ui.PRIMARY, 0xCC)),
        )
        if (selected) {
            s.addState(
                intArrayOf(android.R.attr.state_selected),
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 14f, 1, Ui.withAlpha(Ui.PRIMARY, 0x66)),
            )
        }
        s.addState(
            intArrayOf(),
            Ui.rounded(this, Ui.SURFACE_CONTAINER, 14f, 1, Ui.STROKE),
        )
        return s
    }

    private fun fallbackIndex(): Int = when (prefs.fallback) {
        "doh" -> 0
        "dot" -> 1
        "plain" -> 2
        else -> 3
    }

    private fun setFallback(which: Int) {
        prefs.fallback = when (which) {
            0 -> "doh"
            1 -> "dot"
            2 -> "plain"
            else -> "none"
        }
        prefs.save(this)
        restartIfRunning()
        show(Screen.SETTINGS)
    }

    private fun blockedResponseIndex(): Int = when (prefs.blockedResponse) {
        "nxdomain" -> 1
        "nodata" -> 2
        else -> 0
    }

    private fun setBlockedResponse(which: Int) {
        prefs.blockedResponse = when (which) {
            1 -> "nxdomain"
            2 -> "nodata"
            else -> "zero"
        }
        prefs.save(this)
        reloadService()
        show(Screen.SETTINGS)
    }

    private fun safeAreaIndex(): Int {
        for (i in TV_SAFE_VALUES.indices) {
            if (TV_SAFE_VALUES[i] == prefs.tvSafeArea) return i
        }
        return 0
    }

    private fun setSafeArea(which: Int) {
        val value = TV_SAFE_VALUES[maxOf(0, minOf(TV_SAFE_VALUES.size - 1, which))]
        prefs.tvSafeArea = value
        prefs.save(this)
        setContentView(createShell())
        show(Screen.SETTINGS)
        Ui.toast(this, if (value <= 0) "TV safe area off" else "TV safe area $value%")
    }

    private fun updateChannelLabel(): String = when (prefs.updateChannel) {
        "beta" -> "Beta"
        "off" -> "Off"
        else -> "Stable"
    }

    private fun updateChannelIndex(): Int = when (prefs.updateChannel) {
        "beta" -> 1
        "off" -> 2
        else -> 0
    }

    private fun setUpdateChannel(which: Int) {
        prefs.updateChannel = when (which) {
            1 -> "beta"
            2 -> "off"
            else -> "stable"
        }
        prefs.save(this)
        show(Screen.ABOUT)
    }

    private fun lastUpdateCheckLabel(): String {
        return if (prefs.lastUpdateCheck > 0) {
            "checked " + Ui.ago(prefs.lastUpdateCheck)
        } else {
            "Check now"
        }
    }

    private fun onUpdateStateChanged() {
        if (screen != Screen.ABOUT) return
        if (UpdateEngine.phase() == UpdateEngine.Phase.DOWNLOADING) {
            updateUpdateLive()
        } else {
            show(Screen.ABOUT)
        }
    }

    private fun aboutScreen(): LinearLayout {
        val col = Ui.column(this)

        // A centered hero, then the update controls, matching the desktop pane.
        val hero = Ui.column(this)
        hero.gravity = Gravity.CENTER_HORIZONTAL
        hero.background = Ui.rounded(this, Ui.CARD, if (isTv) 28f else 22f, 1, Ui.STROKE)
        val heroPad = Ui.dp(this, if (isTv) 30f else 22f)
        hero.setPadding(
            heroPad, Ui.dp(this, if (isTv) 26f else 22f),
            heroPad, Ui.dp(this, if (isTv) 24f else 20f),
        )
        val appIcon = ImageView(this)
        appIcon.setImageResource(R.drawable.ic_launcher)
        val iconSize = Ui.dp(this, if (isTv) 84f else 68f)
        hero.addView(appIcon, LinearLayout.LayoutParams(iconSize, iconSize))
        val appName = Ui.text(
            this, if (isTv) "Hole Shield TV" else "Hole Shield",
            if (isTv) 24f else 20f, Ui.TEXT, true,
        )
        hero.addView(
            appName,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 14f), 0, 0,
            ),
        )
        hero.addView(
            Ui.text(this, "Version " + Device.versionName(this), if (isTv) 13f else 12f, Ui.FAINT, false),
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 3f), 0, 0,
            ),
        )
        val blurb = Ui.text(
            this,
            "Local DNS filtering that blocks ads, trackers and malware for every " +
                "device on your network.",
            if (isTv) 13f else 12f, Ui.DIM, false,
        )
        blurb.gravity = Gravity.CENTER
        blurb.maxWidth = Ui.dp(this, if (isTv) 620f else 420f)
        blurb.setLineSpacing(Ui.dp(this, 2f).toFloat(), 1f)
        hero.addView(
            blurb,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 12f), 0, 0,
            ),
        )

        val links = Ui.row(this)
        links.gravity = Gravity.CENTER
        val releaseNotes = Ui.button(this, "Release notes", false)
        releaseNotes.setOnClickListener { openSite("https://dinosnore1.github.io/holeshield/") }
        links.addView(releaseNotes)
        val privacy = Ui.button(this, "Privacy", false)
        privacy.setOnClickListener { openSite("https://dinosnore1.github.io/holeshield/privacy.html") }
        links.addView(
            privacy,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, 8f), 0, 0, 0,
            ),
        )
        hero.addView(
            links,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16f), 0, 0,
            ),
        )

        hero.addView(
            Ui.text(
                this, "© 2026 Dino · Free and open source",
                if (isTv) 11.5f else 11f, Ui.FAINT, false,
            ),
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16f), 0, 0,
            ),
        )
        add(col, hero, 0)

        add(col, updatesCard(), if (isTv) 18 else 14)

        // Kept separate so the Updates card stays about state and actions.
        val channel = card(if (isTv) 24 else 18)
        channel.addView(
            settingRow("Update channel", "Stable, beta or off", updateChannelLabel()) {
                chooseOption(
                    "Update channel",
                    "Choose which releases to check",
                    arrayOf("Stable", "Beta", "Off"),
                    updateChannelIndex(),
                    this::setUpdateChannel,
                )
            },
        )
        add(col, channel, if (isTv) 16 else 12)

        add(
            col,
            Ui.text(
                this,
                "Downloads come from the Hole Shield release manifest. Each file is " +
                    "checked against its published SHA-256 before Android asks you " +
                    "to confirm the install. Protection restarts after an update.",
                if (isTv) 13f else 11.5f, Ui.FAINT, false,
            ),
            14,
        )

        col.addView(Ui.spacer(this, if (isTv) 20 else 14))
        initialFocus = updateCheck
        updateUpdateLive()
        return col
    }

    private fun updatesCard(): LinearLayout {
        val cardView = card(if (isTv) 28 else 20)
        updateCard = cardView

        val heading = Ui.row(this)
        heading.addView(
            Ui.text(this, "Updates", if (isTv) 20f else 17f, Ui.TEXT, true),
            Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val updateCheckView = Ui.button(this, "Check now", false)
        updateCheck = updateCheckView
        updateCheckView.tag = "update-check"
        updateCheckView.minimumWidth = 0
        updateCheckView.isSingleLine = true
        updateCheckView.compoundDrawablePadding = Ui.dp(this, 8f)
        updateCheckView.setOnClickListener { updatePrimaryAction() }
        val spinner = Ui.SpinnerDrawable(this, Ui.PRIMARY)
        updateSpinner = spinner
        heading.addView(updateCheckView)
        cardView.addView(heading)

        val updateSubView = Ui.text(this, "", if (isTv) 12.5f else 11.5f, Ui.FAINT, false)
        updateSub = updateSubView
        updateSubView.setLineSpacing(Ui.dp(this, 2f).toFloat(), 1f)
        cardView.addView(
            updateSubView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 6f), 0, 0,
            ),
        )

        // Only shows the download bar, release notes or an explanation.
        val extra = Ui.column(this)
        updateExtra = extra
        extra.visibility = View.GONE
        val bar = progressTrack()
        updateBar = bar
        extra.addView(
            bar,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 8f)),
                0, Ui.dp(this, 14f), 0, 0,
            ),
        )
        val notesView = Ui.text(this, "", if (isTv) 13f else 12f, Ui.DIM, false)
        updateNotes = notesView
        notesView.setLineSpacing(Ui.dp(this, 3f).toFloat(), 1f)
        extra.addView(
            notesView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 12f), 0, 0,
            ),
        )
        val messageView = Ui.text(this, "", if (isTv) 13f else 12f, Ui.DIM, false)
        updateMessage = messageView
        messageView.setLineSpacing(Ui.dp(this, 3f).toFloat(), 1f)
        extra.addView(
            messageView,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 10f), 0, 0,
            ),
        )
        cardView.addView(extra)
        return cardView
    }

    private fun progressTrack(): LinearLayout {
        val track = Ui.row(this)
        track.background = Ui.rounded(this, Ui.SURFACE_CONTAINER_HIGHEST, 99f)
        val fill = View(this)
        updateFill = fill
        fill.background = Ui.rounded(this, Ui.GREEN, 99f)
        track.addView(fill, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f))
        val rest = View(this)
        updateRest = rest
        track.addView(rest, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        return track
    }

    private fun updateBusy(): Boolean = when (UpdateEngine.phase()) {
        UpdateEngine.Phase.CHECKING,
        UpdateEngine.Phase.DOWNLOADING,
        UpdateEngine.Phase.VERIFYING,
        UpdateEngine.Phase.READY,
        UpdateEngine.Phase.INSTALLING,
        -> true
        else -> false
    }

    private fun updateUpdateLive() {
        val checkView = updateCheck ?: return
        val phase = UpdateEngine.phase()
        val release = UpdateEngine.release()
        val newer = release != null &&
            UpdateChecker.isNewer(release, Device.versionCode(this))
        val busy = updateBusy()

        var label = "Check now"
        var icon = R.drawable.ic_refresh
        var iconColor = Ui.PRIMARY
        var spinning = false
        when (phase) {
            UpdateEngine.Phase.CHECKING -> {
                label = "Checking…"
                spinning = true
            }
            UpdateEngine.Phase.CURRENT -> {
                label = "Up to date"
                icon = R.drawable.ic_check
                iconColor = Ui.GREEN
            }
            UpdateEngine.Phase.AVAILABLE -> {
                label = "Download and install"
                icon = R.drawable.ic_download
            }
            UpdateEngine.Phase.DOWNLOADING -> {
                label = "Downloading…"
                spinning = true
            }
            UpdateEngine.Phase.VERIFYING -> {
                label = "Verifying…"
                spinning = true
            }
            UpdateEngine.Phase.READY, UpdateEngine.Phase.INSTALLING -> {
                label = "Installing…"
                spinning = true
            }
            UpdateEngine.Phase.NEEDS_PERMISSION -> {
                label = "Allow installs"
                icon = R.drawable.ic_alert
                iconColor = Ui.AMBER
            }
            UpdateEngine.Phase.INSTALLED -> {
                label = "Up to date"
                icon = R.drawable.ic_check
                iconColor = Ui.GREEN
            }
            UpdateEngine.Phase.OFF -> {
                label = "Updates are off"
                icon = R.drawable.ic_info
                iconColor = Ui.DIM
            }
            UpdateEngine.Phase.FAILED -> {
                label = if (newer) "Try again" else "Retry check"
                icon = R.drawable.ic_alert
                iconColor = Ui.RED
            }
            else -> {}
        }
        checkView.text = label
        val spinner = updateSpinner
        if (spinning && spinner != null) {
            checkView.setCompoundDrawablesWithIntrinsicBounds(spinner, null, null, null)
            spinner.start()
        } else {
            spinner?.stop()
            checkView.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
            checkView.compoundDrawableTintList = ColorStateList.valueOf(iconColor)
        }
        // Keep the button focusable on TV while work is in flight; only the
        // action is paused, otherwise the remote focus would fall back to nav.
        checkView.isClickable = !busy
        checkView.alpha = if (busy) 0.72f else 1f
        checkView.contentDescription = label +
            (if (UpdateEngine.message().isEmpty()) "" else ". " + UpdateEngine.message())

        val checkedAt = Prefs.load(this).lastUpdateCheck
        updateSub?.text = "Downloads are verified against the published SHA-256" +
            (if (checkedAt > 0) " · Last checked " + Ui.ago(checkedAt) else "")

        val downloading = phase == UpdateEngine.Phase.DOWNLOADING
        val barView = updateBar ?: return
        barView.visibility = if (downloading) View.VISIBLE else View.GONE
        if (downloading) {
            val total = UpdateEngine.total()
            val fraction = if (total > 0) {
                minOf(1f, UpdateEngine.done().toFloat() / total.toFloat())
            } else {
                0f
            }
            val fillView = updateFill
            val restView = updateRest
            if (fillView != null && restView != null) {
                val fillLp = fillView.layoutParams as? LinearLayout.LayoutParams
                val restLp = restView.layoutParams as? LinearLayout.LayoutParams
                if (fillLp != null && restLp != null) {
                    fillLp.weight = fraction
                    restLp.weight = 1f - fraction
                    fillView.layoutParams = fillLp
                    restView.layoutParams = restLp
                }
            }
        }

        val notesVisible = release != null && release.notes.isNotEmpty() &&
            (phase == UpdateEngine.Phase.AVAILABLE ||
                phase == UpdateEngine.Phase.DOWNLOADING ||
                phase == UpdateEngine.Phase.VERIFYING ||
                phase == UpdateEngine.Phase.READY ||
                phase == UpdateEngine.Phase.NEEDS_PERMISSION ||
                phase == UpdateEngine.Phase.INSTALLING)
        updateNotes?.visibility = if (notesVisible) View.VISIBLE else View.GONE
        if (notesVisible) {
            updateNotes?.text = "What's new\n${release!!.notes}"
        }

        val messageVisible = phase == UpdateEngine.Phase.FAILED ||
            phase == UpdateEngine.Phase.OFF ||
            phase == UpdateEngine.Phase.NEEDS_PERMISSION ||
            phase == UpdateEngine.Phase.INSTALLED
        updateMessage?.visibility = if (messageVisible) View.VISIBLE else View.GONE
        if (messageVisible) {
            updateMessage?.text = UpdateEngine.message()
        }
        updateExtra?.visibility = if (downloading || notesVisible || messageVisible) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun updatePrimaryAction() {
        val phase = UpdateEngine.phase()
        if (phase == UpdateEngine.Phase.NEEDS_PERMISSION) {
            try {
                startActivity(UpdateEngine.permissionIntent(this))
            } catch (e: Exception) {
                Ui.toast(this, "Open Settings and allow installs for Hole Shield")
            }
            return
        }
        if (updateBusy()) return
        val release = UpdateEngine.release()
        val newer = release != null && UpdateChecker.isNewer(release, Device.versionCode(this))
        if (phase == UpdateEngine.Phase.AVAILABLE ||
            (phase == UpdateEngine.Phase.FAILED && newer)
        ) {
            UpdateEngine.install(this)
        } else {
            UpdateEngine.check(this)
        }
    }

    private fun themeLabel(): String = when (prefs.theme) {
        "dark" -> "Dark"
        "light" -> "Light"
        else -> "System"
    }

    private fun themeIndex(): Int = when (prefs.theme) {
        "dark" -> 1
        "light" -> 2
        else -> 0
    }

    private fun setThemeMode(which: Int) {
        prefs.theme = when (which) {
            1 -> "dark"
            2 -> "light"
            else -> "system"
        }
        applyAppearance()
    }

    private fun chooseAccent() {
        AccentPicker.show(this, AccentPalette.fromId(prefs.accent)) { id ->
            prefs.accent = id
            applyAppearance()
        }
    }

    private fun applyAppearance() {
        prefs.save(this)
        Ui.init(prefs.darkTheme(this), prefs.accent)
        window.setBackgroundDrawable(ColorDrawable(Ui.BG))
        setContentView(createShell())
        show(Screen.SETTINGS)
        immersive()
    }

    private fun chooseDoh() {
        val labels = arrayOf("Cloudflare", "Google", "Quad9", "Custom…")
        val urls = arrayOf(
            "https://cloudflare-dns.com/dns-query",
            "https://dns.google/dns-query",
            "https://dns.quad9.net/dns-query",
        )
        var selected = 3
        for (i in urls.indices) {
            if (urls[i] == prefs.dohUrl) selected = i
        }
        chooseOption(
            "Encrypted DNS server", "DoH endpoint used by the fallback",
            labels, selected,
        ) { which ->
            if (which == 3) {
                edit("Encrypted DNS URL", prefs.dohUrl, false, this::applyDoh)
            } else {
                applyDoh(urls[which])
            }
        }
    }

    private fun applyDoh(value: String) {
        if (!validUrl(value, false)) {
            Ui.toast(this, "Use an https:// DoH URL")
            return
        }
        prefs.dohUrl = value
        prefs.save(this)
        restartIfRunning()
        show(Screen.SETTINGS)
    }

    private fun chooseDot() {
        val labels = arrayOf("Cloudflare", "Google", "Quad9", "Custom…")
        val hosts = arrayOf("one.one.one.one", "dns.google", "dns.quad9.net")
        var selected = 3
        for (i in hosts.indices) {
            if (hosts[i] == prefs.dotHost) selected = i
        }
        chooseOption(
            "DNS-over-TLS server", "Hostname used when DoT is selected",
            labels, selected,
        ) { which ->
            if (which == 3) {
                edit("DNS-over-TLS host", prefs.dotHost, false, "one.one.one.one", this::applyDot)
            } else {
                applyDot(hosts[which])
            }
        }
    }

    private fun applyDot(value: String) {
        if (value.isEmpty() || value.contains(' ') || value.contains('/')) {
            Ui.toast(this, "Use a DNS hostname such as one.one.one.one")
            return
        }
        prefs.dotHost = value
        prefs.save(this)
        restartIfRunning()
        show(Screen.SETTINGS)
    }

    private fun section(title: String): LinearLayout {
        val row = Ui.row(this)
        row.setPadding(0, Ui.dp(this, if (isTv) 20f else 14f), 0, Ui.dp(this, if (isTv) 8f else 6f))
        val bar = View(this)
        bar.background = Ui.rounded(this, Ui.PRIMARY, 99f)
        bar.layoutParams = Ui.lp(Ui.dp(this, 3f), Ui.dp(this, 12f))
        row.addView(bar)
        val t = Ui.caption(this, title)
        t.textSize = 11f
        row.addView(
            t,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, 8f), 0, 0, 0,
            ),
        )
        return row
    }

    private fun settingRow(
        title: String,
        subtitle: String?,
        value: String?,
        action: Runnable,
    ): LinearLayout {
        val r = Ui.focusableCard(this, if (isTv) 20f else 18f)
        r.tag = title
        r.orientation = LinearLayout.HORIZONTAL
        val text = Ui.column(this)
        text.addView(Ui.text(this, title, if (isTv) 16f else 15f, Ui.TEXT, true))
        if (!subtitle.isNullOrEmpty()) {
            val s = Ui.text(this, subtitle, if (isTv) 11.5f else 11f, Ui.FAINT, false)
            text.addView(
                s,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 3f), 0, 0,
                ),
            )
        }
        r.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!value.isNullOrEmpty()) {
            val valueView = Ui.text(
                this, value, if (isTv) 13f else 12.5f, Ui.GREEN, true,
            )
            valueView.isSingleLine = true
            valueView.maxWidth = Ui.dp(this, if (isTv) 360f else 200f)
            r.addView(
                valueView,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, if (isTv) 16f else 10f), 0, 0, 0,
                ),
            )
        }
        val arrow = Ui.text(this, "›", if (isTv) 22f else 20f, Ui.FAINT, false)
        r.addView(
            arrow,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, if (isTv) 10f else 6f), 0, 0, 0,
            ),
        )
        r.setOnClickListener { action.run() }
        return r
    }

    private fun settingRowToggle(
        title: String,
        subtitle: String?,
        checked: Boolean,
        action: Runnable,
    ): LinearLayout {
        val r = Ui.focusableCard(this, if (isTv) 20f else 18f)
        r.tag = title
        r.orientation = LinearLayout.HORIZONTAL
        val text = Ui.column(this)
        text.addView(Ui.text(this, title, if (isTv) 16f else 15f, Ui.TEXT, true))
        if (!subtitle.isNullOrEmpty()) {
            val s = Ui.text(this, subtitle, if (isTv) 11.5f else 11f, Ui.FAINT, false)
            text.addView(
                s,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 3f), 0, 0,
                ),
            )
        }
        r.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = SwitchView(this)
        toggle.setCheckedImmediate(checked)
        r.addView(
            toggle,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                Ui.dp(this, if (isTv) 16f else 10f), 0, 0, 0,
            ),
        )
        r.setOnClickListener { action.run() }
        return r
    }

    private fun rowLp(index: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        lp.topMargin = Ui.dp(this, if (index == 0) 0f else if (isTv) 4f else 3f)
        return lp
    }

    private fun subHeader(title: String, subtitle: String): LinearLayout {
        val head = Ui.row(this)
        val text = Ui.column(this)
        text.addView(Ui.text(this, title, if (isTv) 28f else 24f, Ui.TEXT, true))
        text.addView(Ui.text(this, subtitle, if (isTv) 12f else 11.5f, Ui.FAINT, false))
        head.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return head
    }

    // ------------------------------------------------------------------ actions

    private fun toggleProtection() {
        prefs = Prefs.load(this)
        if (DnsVpnService.starting) {
            Ui.toast(this, "The VPN is already starting")
            return
        }
        if (DnsVpnService.running) {
            prefs.protectionWanted = false
            prefs.save(this)
            // stopService() cannot stop a VpnService while the system holds
            // its BIND_VPN_SERVICE binding, so ask the service to close the
            // tunnel itself.
            val stop = Intent(this, DnsVpnService::class.java)
            stop.setAction(DnsVpnService.ACTION_STOP)
            startService(stop)
            handler.postDelayed(this::updateLive, 400L)
        } else {
            // Show the disclosure before every system VPN consent request,
            // even if the user accepted it in an earlier session but later
            // revoked Android's VPN permission.
            if (!prefs.vpnDisclosureAccepted || VpnService.prepare(this) != null) {
                showVpnDisclosure()
                return
            }
            prefs.protectionWanted = true
            prefs.save(this)
            startProtection(true)
            handler.postDelayed(this::updateLive, 600L)
        }
    }

    private fun showVpnDisclosure() {
        Ui.builder(this)
            .setTitle("VPN disclosure")
            .setMessage(
                "Hole Shield uses Android's VpnService to run a local, DNS-only " +
                    "VPN on this device. It does not connect to a remote server and " +
                    "does not route your browsing, video or app traffic." +
                    "\n\nDNS queries are checked on this device against downloaded " +
                    "blocklists. A local query log (domain, time and client) is kept " +
                    "on this device for the dashboard and statistics and is never " +
                    "uploaded. If you enable LAN DNS or the web dashboard, other " +
                    "devices on your network can query this device." +
                    "\n\nYou can turn protection off at any time. Tap Agree to " +
                    "continue to Android's VPN permission prompt.",
            )
            .setPositiveButton("Agree and continue") { _, _ ->
                prefs = Prefs.load(this)
                prefs.vpnDisclosureAccepted = true
                prefs.protectionWanted = true
                prefs.save(this)
                startProtection(true)
            }
            .setNegativeButton("Cancel") { _, _ ->
                prefs = Prefs.load(this)
                prefs.protectionWanted = false
                prefs.save(this)
            }
            .show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
        }
    }

    private fun startProtection(ask: Boolean) {
        val prepare = VpnService.prepare(this)
        vpnConsentNeeded = prepare != null
        if (prepare != null) {
            if (ask) {
                startActivityForResult(prepare, REQ_VPN)
            } else {
                Ui.toast(this, "VPN permission is needed")
            }
            return
        }
        startForegroundService(Intent(this, DnsVpnService::class.java))
    }

    private fun reloadService() {
        if (!DnsVpnService.running) return
        val i = Intent(this, DnsVpnService::class.java)
        i.setAction(DnsVpnService.ACTION_RELOAD)
        startService(i)
    }

    private fun restartIfRunning() {
        if (!DnsVpnService.running) return
        prefs.protectionWanted = true
        prefs.save(this)
        val i = Intent(this, DnsVpnService::class.java)
        i.setAction(DnsVpnService.ACTION_RESTART)
        startService(i)
    }

    private fun fallbackLabel(): String = when (prefs.fallback) {
        "doh" -> "Encrypted (DoH)"
        "dot" -> "DNS-over-TLS (DoT)"
        "plain" -> "Plain DNS"
        else -> "Off"
    }

    private fun blockedResponseLabel(): String = when (prefs.blockedResponse) {
        "nxdomain" -> "NXDOMAIN"
        "nodata" -> "NODATA"
        else -> "0.0.0.0"
    }

    // -------------------------------------------------------------- backup

    private fun startBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "application/json"
        intent.putExtra(Intent.EXTRA_TITLE, "holeshield-backup.json")
        startActivityForResult(intent, REQ_BACKUP_SAVE)
    }

    private fun startRestore() {
        Ui.builder(this)
            .setTitle("Restore settings?")
            .setMessage(
                "This replaces settings, custom rules, blocklist sources with " +
                    "the selected backup and merge its query history.",
            )
            .setPositiveButton("Choose file") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                intent.addCategory(Intent.CATEGORY_OPENABLE)
                intent.type = "application/json"
                startActivityForResult(intent, REQ_BACKUP_OPEN)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun writeBackup(uri: Uri?) {
        if (uri == null) return
        io.execute {
            var message = ""
            var ok = false
            try {
                val out = contentResolver.openOutputStream(uri)
                    ?: throw Exception("Could not open the file")
                out.use {
                    val json = Backup.export(this, Prefs.load(this))
                    it.write(json.toString(2).toByteArray(StandardCharsets.UTF_8))
                }
                message = "Backup saved"
                ok = true
            } catch (e: Exception) {
                message = e.message ?: "Backup failed"
            }
            val done = ok
            val result = message
            handler.post {
                if (!isFinishing && !isDestroyed) {
                    Ui.toast(this, result)
                    if (done) show(Screen.SETTINGS)
                }
            }
        }
    }

    private fun readBackup(uri: Uri?) {
        if (uri == null) return
        io.execute {
            var message = ""
            var ok = false
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw Exception("Could not open the file")
                input.use { stream ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var n = stream.read(chunk)
                    while (n > 0) {
                        buffer.write(chunk, 0, n)
                        n = stream.read(chunk)
                    }
                    val json = JSONObject(
                        String(buffer.toByteArray(), StandardCharsets.UTF_8),
                    )
                    val restored = Backup.restore(this, json)
                    message = "Restored settings and $restored log entries"
                    ok = true
                }
            } catch (e: Exception) {
                message = e.message ?: "Restore failed"
            }
            val done = ok
            val result = message
            handler.post {
                if (!isFinishing && !isDestroyed) {
                    prefs = Prefs.load(this)
                    Blocklist.applyPrefs(prefs)
                    Ui.toast(this, result)
                    if (done) {
                        if (DnsVpnService.running) restartIfRunning()
                        show(Screen.HOME)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ network screen

    private fun networkScreen(): LinearLayout {
        val col = Ui.column(this)
        add(
            col,
            subHeader(
                "Network & sharing",
                "Addresses for this device on the local network",
            ),
            0,
        )

        val web = NetInfo.dashboardUrl(this, prefs)
        val dns = NetInfo.lanDnsUrl(this, prefs)
        val cardView = card(24)
        cardView.addView(
            addressRow(
                "Web dashboard", if (web.isEmpty()) "Off" else web,
                "Open the dashboard in a browser", true,
            ),
        )
        cardView.addView(
            addressRow(
                "LAN DNS (UDP/TCP)", if (dns.isEmpty()) "Off" else dns,
                "Use this address on other devices; port 53 needs root", true,
            ),
        )
        cardView.addView(
            addressRow(
                "Web login",
                if (prefs.hasWebPassword()) {
                    if (prefs.webUsername.isEmpty()) "Password only" else "User + password"
                } else {
                    "Not set"
                },
                if (prefs.hasWebPassword()) "Login required" else "Dashboard is open on the LAN",
                false,
            ),
        )
        cardView.addView(
            addressRow(
                "Upstream", prefs.upstreamLabel(),
                "Used for allowed and cache-miss lookups", false,
            ),
        )
        add(col, cardView, if (isTv) 18 else 14)

        val tips = card(22)
        tips.addView(Ui.caption(this, "SHARING TIPS"))
        val body = Ui.text(
            this,
            "Both listeners are off by default. Set a web password before " +
                "enabling the dashboard. The LAN DNS port is high because " +
                "Android does not allow unrooted apps to bind port 53; " +
                "point other devices at the address above. Per-client rules " +
                "can allow or block domains for one LAN client.",
            13f, Ui.DIM, false,
        )
        body.setLineSpacing(Ui.dp(this, 3f).toFloat(), 1f)
        tips.addView(
            body,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 10f), 0, 0,
            ),
        )
        add(col, tips, if (isTv) 18 else 14)

        val actions = if (isTv) Ui.row(this) else Ui.column(this)
        val settings = Ui.button(this, "Sharing settings", false)
        settings.setOnClickListener { show(Screen.SETTINGS) }
        val rules = Ui.button(this, "Per-client rules", false)
        rules.setOnClickListener { show(Screen.LISTS) }
        if (isTv) {
            actions.addView(settings)
            actions.addView(
                rules,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    Ui.dp(this, 10f), 0, 0, 0,
                ),
            )
        } else {
            actions.addView(
                settings,
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            actions.addView(
                rules,
                Ui.margins(
                    Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    0, Ui.dp(this, 8f), 0, 0,
                ),
            )
        }
        add(col, actions, if (isTv) 16 else 12)
        initialFocus = null
        return col
    }

    private fun addressRow(
        label: String,
        value: String,
        note: String,
        copyable: Boolean,
    ): LinearLayout {
        val row = Ui.row(this)
        row.setPadding(0, Ui.dp(this, 9f), 0, Ui.dp(this, 9f))
        val text = Ui.column(this)
        text.addView(Ui.caption(this, label))
        val address = Ui.text(this, value, if (isTv) 16f else 14.5f, Ui.TEXT, true)
        address.isSingleLine = false
        text.addView(
            address,
            Ui.margins(
                Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 4f), 0, 0,
            ),
        )
        text.addView(Ui.text(this, note, 11f, Ui.FAINT, false))
        row.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (copyable) {
            val copy = Ui.button(this, "Copy", false)
            copy.setOnClickListener { copyText(label, value) }
            row.addView(copy)
        }
        return row
    }

    private fun validUrl(value: String, allowHttp: Boolean): Boolean {
        return try {
            val u = URL(value.trim())
            if (allowHttp) {
                u.protocol == "http" || u.protocol == "https"
            } else {
                u.protocol == "https" && u.host.contains(".")
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun edit(title: String, current: String?, secret: Boolean, done: Consumer<String>) {
        edit(title, current, secret, null, done)
    }

    private fun edit(
        title: String,
        current: String?,
        secret: Boolean,
        hint: String?,
        done: Consumer<String>,
    ) {
        val box = Ui.column(this)
        val pad = Ui.dp(this, 22f)
        box.setPadding(pad, Ui.dp(this, 8f), pad, 0)

        val input = EditText(this)
        input.isSingleLine = true
        input.setText(if (secret) "" else (current ?: ""))
        input.setSelection(input.text.length)
        input.textSize = 16f
        input.inputType = if (secret) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT
        }
        input.hint = hint ?: if (secret) {
            "Leave empty to keep the saved password"
        } else {
            current
        }
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        Ui.styleInput(input)
        box.addView(
            input,
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val dialog = Ui.builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                done.accept(input.text.toString().trim())
            }
            .setNegativeButton("Cancel", null)
            .create()
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                done.accept(input.text.toString().trim())
                dialog.dismiss()
                true
            } else {
                false
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        Ui.tintDialog(dialog)
        input.requestFocus()
    }

    private fun editMultiline(title: String, current: String?, done: Consumer<String>) {
        val box = Ui.column(this)
        val pad = Ui.dp(this, 22f)
        box.setPadding(pad, Ui.dp(this, 8f), pad, 0)

        val input = EditText(this)
        input.isSingleLine = false
        input.minLines = 5
        input.gravity = Gravity.TOP or Gravity.START
        input.setText(current ?: "")
        input.textSize = 14f
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.hint = "https://example.com/hosts"
        Ui.styleInput(input)
        box.addView(
            input,
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 170f)),
        )

        Ui.builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                done.accept(input.text.toString())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun testProtection() {
        Ui.toast(this, "Testing…")
        io.execute {
            val local = Blocklist.isBlocked("doubleclick.net")
            var adResult: String
            try {
                val addresses = InetAddress.getAllByName("doubleclick.net")
                var sink = false
                val seen = StringBuilder()
                for (a in addresses) {
                    if (seen.isNotEmpty()) seen.append(", ")
                    seen.append(a.hostAddress)
                    if (a.isAnyLocalAddress || a.hostAddress == "0.0.0.0" ||
                        a.hostAddress == "::"
                    ) {
                        sink = true
                    }
                }
                adResult = if (sink) "blocked → $seen" else "resolved to $seen (not blocked)"
            } catch (e: Exception) {
                adResult = "could not resolve (${e.message})"
            }

            var normal: String
            try {
                val a = InetAddress.getByName("example.com")
                normal = "resolves to ${a.hostAddress}"
            } catch (e: Exception) {
                normal = "failed (${e.message})"
            }

            val message = "doubleclick.net: $adResult" +
                "\n\nLocal list: " + (if (local) "contains it" else "does not contain it") +
                "\nProtection: " + (if (DnsVpnService.running) "running" else "off") +
                "\nexample.com: $normal" +
                "\n\nIf protection is on and the ad domain still resolves, the upstream " +
                "may be allowing it, or an app is using DNS-over-TLS."
            handler.post {
                if (!isFinishing && !isDestroyed) {
                    Ui.builder(this)
                        .setTitle("Protection test")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun openSite(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Ui.toast(this, "No browser available")
        }
    }

    private fun add(parent: LinearLayout, child: View, topMarginDp: Int) {
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        lp.topMargin = Ui.dp(this, topMarginDp.toFloat())
        parent.addView(child, lp)
    }
}
