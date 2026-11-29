package com.dino.holeshield;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Network;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * One activity, a handful of screens, no fragments and no libraries. Every action is a
 * focusable row or button, so the same UI works with a TV remote, a D-pad and
 * touch. The layout compacts itself on phones and uses a fullscreen immersive
 * presentation only on television devices.
 */
public class MainActivity extends Activity {

    private enum Screen { HOME, SETTINGS, LISTS, SERVER, LOG, NETWORK, ABOUT }

    private static final int REQ_VPN = 41;
    private static final int REQ_NOTIFICATION = 42;
    private static final int REQ_BACKUP_SAVE = 43;
    private static final int REQ_BACKUP_OPEN = 44;
    private static final int[] TV_SAFE_VALUES = {0, 5, 10, 12, 15};

    private Prefs prefs;
    private boolean isTv;
    private Screen screen = Screen.HOME;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private boolean statsLoading;
    private Stats.RollingTotals rollingTotals;
    private List<Stats.Top> serverTopDomains;
    private List<Stats.Top> serverTopClients;

    private FrameLayout root;
    private ScrollView scroll;
    private LinearLayout page;
    private View initialFocus;

    private boolean autoStarted;
    private boolean vpnConsentNeeded;

    // Home screen views, updated in place so focus is never lost.
    private ShieldView shield;
    private TextView chip;
    private TextView railChip;
    private LinkedHashMap<Screen, LinearLayout> navItems;
    private LinkedHashMap<Screen, TextView> phoneNavItems;
    private LinearLayout phoneNav;
    private TextView heroTitle;
    private TextView heroStatus;
    private TextView heroSub;
    private TextView updateSub;
    private TextView updateCheck;
    private TextView updateNotes;
    private TextView updateMessage;
    private LinearLayout updateExtra;
    private LinearLayout updateCard;
    private LinearLayout updateBar;
    private View updateFill;
    private View updateRest;
    private Ui.SpinnerDrawable updateSpinner;
    private TextView primaryLabel;
    private TextView statQueries;
    private TextView statBlocked;
    private TextView statRate;
    private TextView netTitle;
    private TextView netDetail;
    private TextView netHint;
    private LinearLayout recentBox;
    private String recentSignature = "";

    // Server screen views.
    private TextView serverTitle;
    private TextView serverSub;
    private TextView serverQ;
    private TextView serverB;
    private TextView serverPct;
    private TextView serverGravity;
    private TextView serverError;
    private TextView serverInfo;
    private LinearLayout serverTopBox;
    private LinearLayout serverClientBox;
    private String serverTopSignature = "";
    private String serverClientSignature = "";

    // Blocklist screen views.
    private TextView listCount;
    private TextView listUpdated;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateLive();
            handler.postDelayed(this, 1000);
        }
    };

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            prefs = Prefs.load(context);
            vpnConsentNeeded = VpnService.prepare(context) != null;
            if (screen == Screen.SETTINGS) {
                show(Screen.SETTINGS);
            } else {
                updateLive();
            }
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        UpdateEngine.setListener(this::onUpdateStateChanged);
        isTv = isTelevision(this);
        Ui.setCompact(!isTv);
        setRequestedOrientation(isTv
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        prefs = Prefs.load(this);
        Ui.init(prefs.darkTheme(this), prefs.accent);
        getWindow().setBackgroundDrawable(new ColorDrawable(Ui.BG));
        vpnConsentNeeded = VpnService.prepare(this) != null;
        if (!DnsVpnService.running && !DnsVpnService.starting) {
            Stats.load(this);
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (isTv) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
        immersive();
        setContentView(createShell());
        Screen start = screenFromIntent(getIntent());
        show(start);
        if (getIntent() != null && getIntent().getBooleanExtra("start_protection", false)
                && !DnsVpnService.running) {
            getIntent().removeExtra("start_protection");
            handler.postDelayed(this::toggleProtection, 300);
        }
        if (start == Screen.HOME && !prefs.onboardingDone) showOnboarding();
        requestNotificationPermission();
        if (!DnsVpnService.running && !DnsVpnService.starting) {
            loadGravityAsync();
        }
    }

    private Screen screenFromIntent(Intent intent) {
        if (intent == null) return Screen.HOME;
        String action = intent.getAction();
        if ("com.dino.holeshield.QUERYLOG".equals(action)) return Screen.LOG;
        if ("server".equals(intent.getStringExtra("screen"))) return Screen.SERVER;
        if (DnsVpnService.ACTION_PAUSE_30.equals(action)) {
            pauseFor30();
            return Screen.HOME;
        }
        return Screen.HOME;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null) return;
        if (intent.getBooleanExtra("start_protection", false)) {
            if (DnsVpnService.running) show(Screen.HOME);
            else toggleProtection();
            return;
        }
        Screen next = screenFromIntent(intent);
        show(next);
        intent.removeExtra("screen");
    }

    private void pauseFor30() {
        prefs = Prefs.load(this);
        prefs.pauseBlocking(1800);
        prefs.save(this);
        Blocklist.applyPrefs(prefs);
        if (DnsVpnService.running) {
            Intent i = new Intent(this, DnsVpnService.class);
            i.setAction(DnsVpnService.ACTION_RELOAD);
            startService(i);
        }
        updateLive();
    }

    private void loadGravityAsync() {
        Blocklist.loadAsync(this, () -> {
            if (isFinishing() || isDestroyed()) return;
            if (screen == Screen.LISTS) show(Screen.LISTS);
            else updateLive();
        });
    }

    /**
     * First-run setup. Dashboard and LAN DNS are off by default; this screen
     * is the only place a new install can opt in before the settings screen.
     */
    private void showOnboarding() {
        if (isFinishing() || isDestroyed()) return;
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 22);
        box.setPadding(pad, Ui.dp(this, 4), pad, 0);

        TextView intro = Ui.text(this,
                "Hole Shield filters DNS on this device through Android's VPN "
                        + "service. No traffic leaves the device except DNS lookups. "
                        + "A local query log stays on this device and is never uploaded.",
                13, Ui.DIM, false);
        intro.setLineSpacing(Ui.dp(this, 3), 1f);
        box.addView(intro);

        TextView sharing = Ui.caption(this, "OPTIONAL LAN SHARING");
        sharing.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        box.addView(sharing);

        CheckBox web = new CheckBox(this);
        web.setText("Web dashboard and API on this network");
        web.setTextSize(14);
        web.setChecked(false);
        box.addView(web);

        CheckBox lan = new CheckBox(this);
        lan.setText("LAN DNS server for other devices (port 5354)");
        lan.setTextSize(14);
        lan.setChecked(false);
        box.addView(lan);

        TextView note = Ui.text(this,
                "Both options are off by default. When enabled, any device on "
                        + "your network can reach the dashboard or use this device "
                        + "as a DNS server. Set a web password before exposing the "
                        + "dashboard. You can change this later in Settings.",
                11.5f, Ui.FAINT, false);
        note.setLineSpacing(Ui.dp(this, 2), 1f);
        note.setPadding(0, Ui.dp(this, 10), 0, 0);
        box.addView(note);

        Ui.builder(this)
                .setTitle("Welcome to Hole Shield")
                .setView(box)
                .setPositiveButton("Continue", (d, w) -> {
                    prefs = Prefs.load(this);
                    prefs.onboardingDone = true;
                    prefs.webEnabled = web.isChecked();
                    prefs.lanDns = lan.isChecked();
                    prefs.save(this);
                    if (DnsVpnService.running) restartIfRunning();
                    updateLive();
                })
                .setNegativeButton("Keep everything local", (d, w) -> {
                    prefs = Prefs.load(this);
                    prefs.onboardingDone = true;
                    prefs.webEnabled = false;
                    prefs.lanDns = false;
                    prefs.save(this);
                    updateLive();
                })
                .show();
    }

    private void confirmExposure(String title, String message, Runnable action) {
        Ui.builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Enable", (d, w) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void immersive() {
        if (isTv) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            return;
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Ui.BG);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        if (!Ui.dark) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private static boolean isTelevision(Context c) {
        return Device.isTv(c);
    }

    private View createShell() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        root.addView(new Backdrop(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        boolean tvSafeOn = isTv && prefs.tvSafeArea > 0;
        boolean useEdgeFade = !isTv || tvSafeOn;
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroll.setVerticalFadingEdgeEnabled(useEdgeFade);
        scroll.setFadingEdgeLength(Ui.dp(this, 48));
        page = Ui.column(this);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int safe = isTv ? Math.max(0, Math.min(18, prefs.tvSafeArea)) : 0;
        int h;
        int v;
        int bottom;
        if (isTv && safe <= 0) {
            h = Ui.dp(this, 44);
            v = Ui.dp(this, 34);
            bottom = v;
        } else if (isTv) {
            h = Math.max(Ui.dp(this, 48), Math.round(screenW * safe / 100f));
            v = Math.max(Ui.dp(this, 30),
                    Math.round(screenH * (safe * 0.6f) / 100f));
            bottom = v + Ui.dp(this, 46);
        } else {
            h = Ui.dp(this, 20);
            v = Ui.dp(this, 20);
            bottom = v + Ui.dp(this, 28);
        }
        page.setPadding(h, v, h, bottom);
        scroll.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout content = new FrameLayout(this);
        content.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (useEdgeFade) {
            View bottomFade = new View(this);
            bottomFade.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{Ui.BG, Ui.withAlpha(Ui.BG, 0)}));
            bottomFade.setClickable(false);
            bottomFade.setFocusable(false);
            bottomFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams fadeLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, isTv ? 72 : 40));
            fadeLp.gravity = Gravity.BOTTOM;
            content.addView(bottomFade, fadeLp);
        }
        if (isTv) {
            LinearLayout shell = Ui.row(this);
            shell.setBackgroundColor(Ui.BG);
            shell.addView(navRail(), new LinearLayout.LayoutParams(
                    Ui.dp(this, 250), ViewGroup.LayoutParams.MATCH_PARENT));
            shell.addView(content, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            root.addView(shell, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            navItems = null;
            LinearLayout shell = Ui.column(this);
            shell.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            shell.addView(phoneNav(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(shell, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (!isTv && Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                scroll.setPadding(0, bars.top, 0, 0);
                if (phoneNav != null) {
                    phoneNav.setPadding(0, Ui.dp(this, 4), 0, bars.bottom);
                }
                return insets;
            });
        }
        return root;
    }

    /** Persistent TV navigation rail. */
    private View navRail() {
        LinearLayout rail = Ui.column(this);
        rail.setBackground(Ui.rounded(this, Ui.SURFACE_CONTAINER_LOW, 0, 1, Ui.STROKE));
        rail.setPadding(Ui.dp(this, 16), Ui.dp(this, 22),
                Ui.dp(this, 16), Ui.dp(this, 18));

        LinearLayout brand = Ui.row(this);
        ShieldView logo = new ShieldView(this);
        logo.setOn(true);
        logo.setContentDescription("Hole Shield");
        logo.setLayoutParams(Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));
        brand.addView(logo);
        LinearLayout brandText = Ui.column(this);
        TextView name = Ui.text(this, "HOLE SHIELD TV", 15, Ui.TEXT, true);
        name.setLetterSpacing(0.08f);
        brandText.addView(name);
        brandText.addView(Ui.caption(this, "SYSTEM DNS FILTER"));
        brand.addView(brandText, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
        rail.addView(brand);

        railChip = Ui.chip(this);
        rail.addView(railChip, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 16), 0, 0));

        rail.addView(section("NAVIGATION"));
        navItems = new LinkedHashMap<>();
        navItems.put(Screen.HOME, navItem("Home", Screen.HOME));
        navItems.put(Screen.SERVER, navItem("Server", Screen.SERVER));
        navItems.put(Screen.LISTS, navItem("Gravity & rules", Screen.LISTS));
        navItems.put(Screen.LOG, navItem("Query log", Screen.LOG));
        navItems.put(Screen.SETTINGS, navItem("Settings", Screen.SETTINGS));
        navItems.put(Screen.ABOUT, navItem("About", Screen.ABOUT));
        List<LinearLayout> items = new ArrayList<>(navItems.values());
        int[] ids = new int[items.size()];
        for (int i = 0; i < items.size(); i++) ids[i] = View.generateViewId();
        for (int i = 0; i < items.size(); i++) {
            LinearLayout item = items.get(i);
            item.setId(ids[i]);
            item.setNextFocusDownId(ids[i < ids.length - 1 ? i + 1 : i]);
            item.setNextFocusUpId(ids[i > 0 ? i - 1 : i]);
            rail.addView(item, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, i == 0 ? 0 : Ui.dp(this, 4), 0, 0));
        }
        rail.addView(new View(this), Ui.lp(0, 1, 1f));
        rail.addView(Ui.text(this, "v" + Device.versionName(this), 10, Ui.FAINT, false));
        return rail;
    }

    private LinearLayout navItem(String label, Screen target) {
        LinearLayout item = Ui.focusableCard(this, 16);
        item.setTag("nav:" + target.name());
        item.setOrientation(LinearLayout.HORIZONTAL);
        TextView text = Ui.text(this, label, 15, Ui.DIM, true);
        text.setTextColor(navColors());
        item.addView(text);
        item.setBackground(navBg());
        item.setOnClickListener(v -> show(target));
        return item;
    }

    private ColorStateList navColors() {
        int[][] states = {
                new int[]{android.R.attr.state_focused},
                new int[]{android.R.attr.state_selected},
                new int[]{}
        };
        int[] colors = {Ui.PRIMARY, Ui.ON_PRIMARY_CONTAINER, Ui.DIM};
        return new ColorStateList(states, colors);
    }

    private StateListDrawable navBg() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused},
                Ui.rounded(this, Ui.SURFACE_CONTAINER_HIGH, 16, 2,
                        Ui.withAlpha(Ui.PRIMARY, 0xCC)));
        s.addState(new int[]{android.R.attr.state_selected},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 16, 1,
                        Ui.withAlpha(Ui.PRIMARY, 0x66)));
        s.addState(new int[]{}, Ui.rounded(this, Color.TRANSPARENT, 16, 0, 0));
        return s;
    }

    private void updateNav() {
        Screen selected = screen;
        if (navItems != null) {
            for (Map.Entry<Screen, LinearLayout> entry : navItems.entrySet()) {
                entry.getValue().setSelected(entry.getKey() == selected);
            }
        }
        if (phoneNavItems != null) {
            for (Map.Entry<Screen, TextView> entry : phoneNavItems.entrySet()) {
                boolean on = entry.getKey() == selected;
                TextView item = entry.getValue();
                int color = on ? Ui.ON_PRIMARY_CONTAINER : Ui.DIM;
                item.setTextColor(color);
                item.setCompoundDrawableTintList(ColorStateList.valueOf(color));
                item.setBackground(on ? Ui.rounded(this, Ui.PRIMARY_CONTAINER, 14) : null);
            }
        }
    }

    /** Compact bottom navigation for phones. */
    private LinearLayout phoneNav() {
        LinearLayout bar = Ui.column(this);
        bar.setBackgroundColor(Ui.SURFACE_CONTAINER_LOW);
        View line = new View(this);
        line.setBackgroundColor(Ui.withAlpha(Ui.OUTLINE_VARIANT, 0x99));
        bar.addView(line, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 5),
                Ui.dp(this, 4), Ui.dp(this, 5));
        phoneNavItems = new LinkedHashMap<>();
        phoneNavItems.put(Screen.HOME,
                phoneNavItem("Home", R.drawable.ic_nav_home, Screen.HOME));
        phoneNavItems.put(Screen.SERVER,
                phoneNavItem("Server", R.drawable.ic_nav_server, Screen.SERVER));
        phoneNavItems.put(Screen.LISTS,
                phoneNavItem("Gravity", R.drawable.ic_nav_gravity, Screen.LISTS));
        phoneNavItems.put(Screen.LOG,
                phoneNavItem("Log", R.drawable.ic_nav_log, Screen.LOG));
        phoneNavItems.put(Screen.SETTINGS,
                phoneNavItem("Settings", R.drawable.ic_nav_settings, Screen.SETTINGS));
        phoneNavItems.put(Screen.ABOUT,
                phoneNavItem("About", R.drawable.ic_nav_about, Screen.ABOUT));
        for (TextView item : phoneNavItems.values()) {
            row.addView(item, Ui.margins(Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 2), 0, Ui.dp(this, 2), 0));
        }
        bar.addView(row);
        phoneNav = bar;
        return bar;
    }

    private TextView phoneNavItem(String label, int icon, Screen target) {
        TextView item = Ui.text(this, label, 10.5f, Ui.DIM, true);
        item.setGravity(Gravity.CENTER);
        item.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        item.setCompoundDrawablePadding(Ui.dp(this, 4));
        item.setCompoundDrawableTintList(ColorStateList.valueOf(Ui.DIM));
        item.setPadding(Ui.dp(this, 2), Ui.dp(this, 6),
                Ui.dp(this, 2), Ui.dp(this, 6));
        item.setClickable(true);
        item.setFocusable(true);
        item.setOnClickListener(v -> show(target));
        return item;
    }

    // ---------------------------------------------------------------- lifecycle

    @Override protected void onResume() {
        super.onResume();
        isTv = isTelevision(this);
        Ui.setCompact(!isTv);
        prefs = Prefs.load(this);
        if (Ui.init(prefs.darkTheme(this), prefs.accent) && root != null) {
            setContentView(createShell());
            show(screen);
        }
        vpnConsentNeeded = VpnService.prepare(this) != null;
        if (UpdateEngine.phase() == UpdateEngine.Phase.NEEDS_PERMISSION
                && UpdateEngine.permissionGranted(this)) {
            UpdateEngine.install(this);
        }
        if (!autoStarted && prefs.protectionWanted && !DnsVpnService.running
                && !vpnConsentNeeded) {
            autoStarted = true;
            startProtection(false);
        }
        updateLive();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(DnsVpnService.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, f);
        }
    }

    @Override protected void onStop() {
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) { }
        super.onStop();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        isTv = isTelevision(this);
        Ui.setCompact(!isTv);
        setRequestedOrientation(isTv
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        prefs = Prefs.load(this);
        Ui.init(prefs.darkTheme(this), prefs.accent);
        if (root != null) {
            setContentView(createShell());
            show(screen);
        }
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        // Every setting is saved where it changes. Saving this snapshot here
        // can overwrite lastUpdate written by a background gravity update.
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (isFinishing()) UpdateEngine.setListener(null);
        handler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (screen != Screen.HOME) {
            show(Screen.HOME);
        } else {
            super.onBackPressed();
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            show(Screen.SETTINGS);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            vpnConsentNeeded = VpnService.prepare(this) != null;
            if (resultCode == RESULT_OK) {
                prefs.protectionWanted = true;
                prefs.save(this);
                startProtection(false);
            } else {
                prefs.protectionWanted = false;
                prefs.save(this);
                Ui.toast(this, "Protection needs VPN permission");
            }
            show(Screen.HOME);
            return;
        }
        if (requestCode == REQ_BACKUP_SAVE && resultCode == RESULT_OK && data != null) {
            writeBackup(data.getData());
            return;
        }
        if (requestCode == REQ_BACKUP_OPEN && resultCode == RESULT_OK && data != null) {
            readBackup(data.getData());
        }
    }

    // ------------------------------------------------------------------ screens

    /** A built Settings or Gravity screen, reused until its inputs change. */
    private static final class CachedScreen {
        final Object key;
        final View view;
        final TextView listCount;
        final TextView listUpdated;
        final View initialFocus;

        CachedScreen(Object key, View view, TextView listCount, TextView listUpdated,
                View initialFocus) {
            this.key = key;
            this.view = view;
            this.listCount = listCount;
            this.listUpdated = listUpdated;
            this.initialFocus = initialFocus;
        }
    }

    private final Map<Screen, CachedScreen> screenCache = new HashMap<>();

    /** Inputs that change what the cached screens show. Prefs and rule edits bump the revision. */
    private static Object screenKey() {
        return Arrays.asList(Blocklist.revision(), DnsVpnService.running,
                DnsVpnService.starting, Blocklist.isUpdating(), Blocklist.blockedCount());
    }

    private void show(Screen next) {
        boolean sameScreen = screen == next;
        int keepScroll = scroll == null ? 0 : scroll.getScrollY();
        String keepFocus = sameScreen ? focusTag(getCurrentFocus()) : null;
        screen = next;
        if (next != Screen.LOG) logPage = LOG_PAGE;
        initialFocus = null;
        clearRefs();
        page.removeAllViews();
        View content;
        Object key = screenKey();
        CachedScreen hit = sameScreen ? null : screenCache.get(next);
        if (hit != null && hit.key.equals(key)) {
            content = hit.view;
            listCount = hit.listCount;
            listUpdated = hit.listUpdated;
            initialFocus = hit.initialFocus;
        } else {
            switch (next) {
                case SETTINGS: content = settingsScreen(); break;
                case LISTS: content = listsScreen(); break;
                case SERVER: content = serverScreen(); break;
                case LOG: content = logScreen(); break;
                case NETWORK: content = networkScreen(); break;
                case ABOUT: content = aboutScreen(); break;
                default: content = homeScreen(); break;
            }
            if (next == Screen.SETTINGS || next == Screen.LISTS) {
                screenCache.put(next, new CachedScreen(key, content, listCount,
                        listUpdated, initialFocus));
            }
        }
        page.addView(content, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!sameScreen) Ui.animateIn(content);
        if (sameScreen) {
            // Rebuilding the same screen (a setting toggle, for example) must
            // not jump back to the top. Re-focus the row the user was on, or
            // restore the scroll offset when focus was elsewhere.
            View target = keepFocus == null ? null : page.findViewWithTag(keepFocus);
            if (target != null) {
                final View focus = target;
                focus.postDelayed(() -> focus.requestFocus(), 80);
            } else {
                scroll.post(() -> scroll.scrollTo(0, keepScroll));
            }
        } else {
            scroll.scrollTo(0, 0);
            if (initialFocus != null) {
                final View focus = initialFocus;
                focus.postDelayed(() -> focus.requestFocus(), 80);
            }
        }
        updateLive();
        updateNav();
    }

    /** Finds the setting-row tag around the currently focused view. */
    private static String focusTag(View view) {
        View current = view;
        while (current != null) {
            Object tag = current.getTag();
            if (tag instanceof String) return (String) tag;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private void clearRefs() {
        shield = null;
        chip = isTv ? railChip : null;
        heroTitle = null;
        heroStatus = null;
        heroSub = null;
        updateSub = null;
        updateCheck = null;
        updateNotes = null;
        updateMessage = null;
        updateExtra = null;
        updateCard = null;
        updateBar = null;
        updateFill = null;
        updateRest = null;
        if (updateSpinner != null) updateSpinner.stop();
        updateSpinner = null;
        primaryLabel = null;
        statQueries = null;
        statBlocked = null;
        statRate = null;
        netTitle = null;
        netDetail = null;
        netHint = null;
        recentBox = null;
        recentSignature = "";
        serverTitle = null;
        serverSub = null;
        serverQ = null;
        serverB = null;
        serverPct = null;
        serverGravity = null;
        serverError = null;
        listCount = null;
        listUpdated = null;
    }

    private LinearLayout homeScreen() {
        LinearLayout col = Ui.column(this);

        if (!isTv) {
            ShieldView logo = new ShieldView(this);
            logo.setOn(true);
            logo.setContentDescription("Hole Shield logo");
            logo.setLayoutParams(Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
            LinearLayout brand = Ui.column(this);
            TextView name = Ui.text(this, "HOLE SHIELD", 17, Ui.TEXT, true);
            name.setLetterSpacing(0.10f);
            brand.addView(name);
            TextView tag = Ui.caption(this, "SYSTEM-WIDE DNS FILTER");
            tag.setTextSize(9.5f);
            brand.addView(tag);

            chip = Ui.chip(this);

            LinearLayout top = Ui.row(this);
            top.addView(logo);
            top.addView(brand, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
            top.addView(new View(this), Ui.lp(0, 1, 1f));
            top.addView(chip);
            add(col, top, 0);
        }

        // Hero
        LinearLayout hero = isTv ? Ui.row(this) : Ui.column(this);
        if (!isTv) hero.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{
                        Ui.mix(Ui.BG, Ui.PRIMARY_CONTAINER, 0.55f),
                        Ui.mix(Ui.SURFACE_CONTAINER, Ui.BG, 0.35f),
                        Ui.mix(Ui.BG, Ui.TERTIARY_CONTAINER, 0.30f)
                });
        heroBg.setCornerRadius(Ui.dp(this, isTv ? 32 : 24));
        heroBg.setStroke(Ui.dp(this, 1), Ui.withAlpha(Ui.PRIMARY, 0x55));
        hero.setBackground(heroBg);
        int heroPad = isTv ? 34 : 20;
        hero.setPadding(Ui.dp(this, heroPad), Ui.dp(this, isTv ? 28 : 18),
                Ui.dp(this, heroPad), Ui.dp(this, isTv ? 28 : 18));

        shield = new ShieldView(this);
        shield.setContentDescription("Protection status");
        int shieldSize = isTv ? 176 : 88;
        shield.setLayoutParams(Ui.lp(Ui.dp(this, shieldSize), Ui.dp(this, shieldSize)));
        hero.addView(shield);

        LinearLayout heroText = Ui.column(this);
        heroStatus = Ui.text(this, "", isTv ? 14 : 12.5f, Ui.DIM, true);
        heroStatus.setLetterSpacing(0.12f);
        heroText.addView(heroStatus);
        heroTitle = Ui.text(this, "", isTv ? 40 : 28, Ui.TEXT, true);
        heroTitle.setLetterSpacing(-0.01f);
        heroText.addView(heroTitle, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 6), 0, 0));
        heroSub = Ui.text(this, "", isTv ? 14 : 13, Ui.DIM, false);
        heroSub.setLineSpacing(Ui.dp(this, isTv ? 4 : 3), 1f);
        if (isTv) heroSub.setMaxWidth(Ui.dp(this, 760));
        heroText.addView(heroSub, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));

        LinearLayout heroButtons = isTv ? Ui.row(this) : Ui.column(this);
        TextView primary = Ui.button(this, "", true);
        primaryLabel = primary;
        primary.setOnClickListener(v -> toggleProtection());
        TextView setup = Ui.button(this, "Open server", false);
        setup.setOnClickListener(v -> show(Screen.SERVER));
        if (isTv) {
            heroButtons.addView(primary);
            heroButtons.addView(setup, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 12), 0, 0, 0));
        } else {
            heroButtons.addView(primary, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            heroButtons.addView(setup, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        }
        heroText.addView(heroButtons, Ui.margins(Ui.lp(isTv
                        ? ViewGroup.LayoutParams.WRAP_CONTENT
                        : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, isTv ? 18 : 14), 0, 0));
        if (isTv) {
            hero.addView(heroText, Ui.margins(Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 28), 0, 0, 0));
        } else {
            hero.addView(heroText, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 14), 0, 0));
        }
        add(col, hero, isTv ? 22 : 16);
        initialFocus = primary;

        addPrivateDnsWarning(col);

        // Stats row
        LinearLayout stats = Ui.row(this);
        statQueries = statCard(stats, isTv ? "DNS QUERIES" : "QUERIES",
                "last 30 days", Ui.GREEN);
        statBlocked = statCard(stats, "BLOCKED", "gravity & rules", Ui.RED);
        statRate = statCard(stats, "BLOCK RATE", "of all lookups", Ui.BLUE);
        trimLastMargin(stats);
        add(col, stats, isTv ? 18 : 14);

        // Server card
        LinearLayout net = card(22);
        LinearLayout netHead = Ui.row(this);
        netHead.addView(Ui.caption(this, "BUILT-IN FILTER"));
        netHead.addView(new View(this), Ui.lp(0, 1, 1f));
        TextView open = Ui.button(this, "Open", false);
        open.setMinWidth(Ui.dp(this, 96));
        open.setOnClickListener(v -> show(Screen.SERVER));
        netHead.addView(open);
        net.addView(netHead);
        netTitle = Ui.text(this, "", isTv ? 22 : 20, Ui.TEXT, true);
        net.addView(netTitle, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        netDetail = Ui.text(this, "", isTv ? 14 : 13, Ui.DIM, false);
        net.addView(netDetail, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 5), 0, 0));
        netHint = Ui.text(this, "", isTv ? 12 : 11, Ui.FAINT, false);
        net.addView(netHint, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 4), 0, 0));
        add(col, net, isTv ? 18 : 14);

        // Recently blocked
        LinearLayout recent = card(22);
        LinearLayout recentHead = Ui.row(this);
        recentHead.addView(Ui.caption(this, "RECENTLY BLOCKED"));
        recentHead.addView(new View(this), Ui.lp(0, 1, 1f));
        TextView all = Ui.button(this, "All", false);
        all.setMinWidth(Ui.dp(this, 78));
        all.setOnClickListener(v -> show(Screen.LOG));
        recentHead.addView(all);
        recent.addView(recentHead);
        recentBox = Ui.column(this);
        recent.addView(recentBox, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        add(col, recent, isTv ? 18 : 14);

        TextView footer = Ui.text(this, isTv
                        ? "OK select   ·   ← → move   ·   BACK return   ·   MENU settings"
                        : "Tap a row to change it   ·   BACK returns",
                11, Ui.FAINT, false);
        footer.setGravity(Gravity.CENTER);
        add(col, footer, isTv ? 22 : 18);

        updateHomeLive();
        return col;
    }

    private void addPrivateDnsWarning(LinearLayout col) {
        String mode = null;
        String host = null;
        try {
            mode = Settings.Global.getString(getContentResolver(), "private_dns_mode");
            host = Settings.Global.getString(getContentResolver(), "private_dns_specifier");
        } catch (Exception ignored) { }
        if (!"hostname".equals(mode)) return;

        LinearLayout warn = Ui.row(this);
        warn.setBackground(Ui.rounded(this, Ui.TERTIARY_CONTAINER, 24, 1,
                Ui.withAlpha(Ui.TERTIARY, 0x66)));
        int warnPad = isTv ? 24 : 16;
        warn.setPadding(Ui.dp(this, warnPad), Ui.dp(this, isTv ? 18 : 14),
                Ui.dp(this, warnPad), Ui.dp(this, isTv ? 18 : 14));

        LinearLayout text = Ui.column(this);
        TextView title = Ui.caption(this, "PRIVATE DNS IS ON");
        title.setTextColor(Ui.ON_TERTIARY_CONTAINER);
        text.addView(title);
        String name = host == null || host.trim().isEmpty()
                ? "a private DNS hostname" : host.trim();
        TextView body = Ui.text(this, "This device is set to " + name
                + ". Turn Private DNS off in the device's network settings; otherwise "
                + "DNS filtering may stop working.", 13, Ui.TEXT, false);
        body.setLineSpacing(Ui.dp(this, 3), 1f);
        if (isTv) body.setMaxWidth(Ui.dp(this, 1050));
        text.addView(body, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 6), 0, 0));
        warn.addView(text);

        add(col, warn, 14);
    }

    private TextView statCard(LinearLayout parent, String label, String sub) {
        return statCard(parent, label, sub, Ui.TEXT);
    }

    private TextView statCard(LinearLayout parent, String label, String sub, int accent) {
        LinearLayout c = Ui.column(this);
        c.setBackground(Ui.rounded(this, Ui.mix(Ui.CARD, accent, 0.07f),
                isTv ? 24 : 20, 1, Ui.STROKE));
        c.setPadding(Ui.dp(this, isTv ? 20 : 16), Ui.dp(this, isTv ? 20 : 14),
                Ui.dp(this, isTv ? 20 : 16), Ui.dp(this, isTv ? 18 : 12));

        TextView cap = Ui.text(this, label, isTv ? 15 : 11, Ui.DIM, true);
        cap.setLetterSpacing(0.12f);
        c.addView(cap);
        TextView value = Ui.text(this, "—", isTv ? 30 : 26, accent, true);
        value.setSingleLine(true);
        c.addView(value, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, isTv ? 10 : 7), 0, 0));
        c.addView(Ui.text(this, sub, isTv ? 12 : 11, Ui.FAINT, false));

        LinearLayout.LayoutParams lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = Ui.dp(this, isTv ? 14 : 8);
        parent.addView(c, lp);
        return value;
    }

    /** Removes the trailing gap so a stat row lines up with the card edge below it. */
    private static void trimLastMargin(LinearLayout row) {
        View last = row.getChildAt(row.getChildCount() - 1);
        if (last != null && last.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) last.getLayoutParams()).rightMargin = 0;
            last.setLayoutParams(last.getLayoutParams());
        }
    }

    private LinearLayout card(int padding) {
        LinearLayout l = Ui.column(this);
        int p = isTv ? padding : Math.min(18, padding);
        l.setBackground(Ui.rounded(this, Ui.CARD, isTv ? 28 : 22, 1, Ui.STROKE));
        l.setPadding(Ui.dp(this, p), Ui.dp(this, isTv ? 22 : 16),
                Ui.dp(this, p), Ui.dp(this, isTv ? 22 : 16));
        return l;
    }

    // ------------------------------------------------------------ live updating

    private void updateLive() {
        updateStatusChip();
        if (screen == Screen.HOME || screen == Screen.SERVER) refreshLiveStats();
        if (screen == Screen.HOME) updateHomeLive();
        if (screen == Screen.SERVER) updateServerLive();
        if (screen == Screen.LISTS) updateListsLive();
    }

    private void refreshLiveStats() {
        if (statsLoading || io.isShutdown()) return;
        statsLoading = true;
        boolean includeRankings = screen == Screen.SERVER;
        io.execute(() -> {
            Stats.RollingTotals totals = Stats.rollingTotals();
            List<Stats.Top> domains = includeRankings ? Stats.topDomains(true, 8) : null;
            List<Stats.Top> clients = includeRankings ? Stats.topClients(8) : null;
            handler.post(() -> {
                statsLoading = false;
                if (isDestroyed() || isFinishing()) return;
                rollingTotals = totals;
                if (includeRankings) {
                    serverTopDomains = domains;
                    serverTopClients = clients;
                }
                if (screen == Screen.HOME) updateHomeLive();
                if (screen == Screen.SERVER) updateServerLive();
            });
        });
    }

    private void showRollingTotals(TextView queries, TextView blocked, TextView rate) {
        if (rollingTotals == null) return;
        if (queries != null) queries.setText(Ui.count(rollingTotals.queries));
        if (blocked != null) blocked.setText(Ui.count(rollingTotals.blocked));
        if (rate != null) rate.setText(Ui.percent(rollingTotals.rate()));
    }

    private void pausedChip(String label) {
        Ui.setChip(chip, label, Ui.ON_TERTIARY_CONTAINER,
                Ui.TERTIARY_CONTAINER, Ui.withAlpha(Ui.TERTIARY, 0x66));
    }

    private void updateStatusChip() {
        if (chip == null) return;
        boolean running = DnsVpnService.running;
        if (running && !prefs.blockingActive()) {
            pausedChip(prefs.scheduleEnabled && !prefs.scheduleActiveNow()
                    ? "OUTSIDE HOURS" : "PAUSED");
        } else if (running) {
            Ui.setChip(chip, "PROTECTED", Ui.ON_PRIMARY_CONTAINER,
                    Ui.PRIMARY_CONTAINER, Ui.withAlpha(Ui.PRIMARY, 0x66));
        } else if (DnsVpnService.starting) {
            pausedChip("STARTING");
        } else if (!prefs.protectionWanted) {
            Ui.setChip(chip, "OFF", Ui.DIM, Ui.SURFACE_CONTAINER_HIGH,
                    Ui.OUTLINE_VARIANT);
        } else if (vpnConsentNeeded) {
            pausedChip("SETUP NEEDED");
        } else {
            pausedChip(DnsVpnService.lastError.isEmpty() ? "STARTING" : "SETUP NEEDED");
        }
    }

    private void updateHomeLive() {
        boolean running = DnsVpnService.running;
        if (shield != null) shield.setOn(running);

        if (primaryLabel != null) {
            primaryLabel.setText(DnsVpnService.starting ? "Starting…"
                    : running ? "Turn off protection" : "Turn on protection");
        }

        updateStatusChip();

        if (heroStatus != null) {
            int color;
            String label;
            if (running && prefs.blockingActive()) {
                color = Ui.GREEN;
                label = rollingTotals == null ? "● ACTIVE"
                        : "● ACTIVE · " + Ui.count(rollingTotals.blocked) + " blocked · 30 days";
            } else if (running) {
                color = Ui.AMBER;
                label = "● PAUSED";
            } else if (!prefs.protectionWanted) {
                color = Ui.DIM;
                label = "○ OFF";
            } else if (!DnsVpnService.lastError.isEmpty() || vpnConsentNeeded) {
                color = Ui.AMBER;
                label = "● NEEDS ATTENTION";
            } else {
                color = Ui.DIM;
                label = "● STARTING";
            }
            heroStatus.setTextColor(color);
            heroStatus.setText(label);
        }

        if (heroTitle != null) {
            if (running && !prefs.blockingActive()) {
                heroTitle.setText(prefs.scheduleEnabled && !prefs.scheduleActiveNow()
                        ? "Outside blocking hours" : "Blocking is paused");
            } else if (running) {
                heroTitle.setText("Hole Shield is filtering this device");
            } else if (!prefs.protectionWanted) {
                heroTitle.setText("Protection is off");
            } else if (vpnConsentNeeded) {
                heroTitle.setText("One tap to turn it on");
            } else if (!DnsVpnService.lastError.isEmpty()) {
                heroTitle.setText("Protection needs attention");
            } else {
                heroTitle.setText("Starting protection…");
            }
        }

        if (heroSub != null) {
            if (running && !prefs.blockingActive()) {
                if (prefs.scheduleEnabled && !prefs.scheduleActiveNow()) {
                    heroSub.setText("Blocking is scheduled for "
                            + Prefs.timeLabel(prefs.scheduleStart) + "–"
                            + Prefs.timeLabel(prefs.scheduleEnd)
                            + ". DNS still resolves; gravity resumes automatically.");
                } else {
                    heroSub.setText("DNS still resolves through the embedded upstream, but "
                            + "gravity and custom block rules are off until you resume.");
                }
            } else if (running) {
                heroSub.setText("Every app on this device uses the built-in filter. Gravity, "
                        + "allow/deny rules and the query log run on the device itself.");
            } else if (!prefs.protectionWanted) {
                heroSub.setText("One switch stops ad and tracker DNS lookups for every app, "
                        + "including the home screen. No root needed.");
            } else if (vpnConsentNeeded) {
                heroSub.setText("Android asks for VPN permission once. It is only used to "
                        + "filter DNS on this device; no traffic is forwarded anywhere else.");
            } else if (!DnsVpnService.lastError.isEmpty()) {
                heroSub.setText(DnsVpnService.lastError);
            } else {
                heroSub.setText("Waiting for Android to bring the VPN up…");
            }
        }

        showRollingTotals(statQueries, statBlocked, statRate);

        if (netTitle != null) {
            if (!running) {
                netTitle.setText("Built-in filter is off");
                netTitle.setTextColor(Ui.DIM);
            } else if (!prefs.blockingActive()) {
                netTitle.setText("Blocking is paused");
                netTitle.setTextColor(Ui.AMBER);
            } else {
                netTitle.setText("Hole Shield is running on this device");
                netTitle.setTextColor(Ui.GREEN);
            }
        }

        if (netDetail != null) {
            if (!running) {
                netDetail.setText("Turn on protection to run the embedded DNS filter, "
                        + "dashboard and query log.");
            } else {
                String url = NetInfo.dashboardUrl(this, prefs);
                netDetail.setText(url.isEmpty() ? "Web dashboard is off"
                        : "Dashboard: " + url);
            }
        }

        if (netHint != null) {
            if (!running) {
                netHint.setText(Ui.count(Blocklist.activeGravityDomains()) + " domains on gravity");
            } else {
                String dns = NetInfo.lanDnsUrl(this, prefs);
                String hint = (dns.isEmpty() ? "LAN DNS off" : "LAN DNS " + dns)
                        + " · " + Ui.count(Blocklist.activeGravityDomains()) + " domains";
                if (!DnsVpnService.webError.isEmpty()) hint += " · web: " + DnsVpnService.webError;
                if (!DnsVpnService.lanDnsError.isEmpty()) hint += " · dns: " + DnsVpnService.lanDnsError;
                netHint.setText(hint);
            }
        }

        updateRecent();
    }

    private void updateRecent() {
        if (recentBox == null) return;
        List<Stats.Blocked> recent = Stats.recent();
        String signature = recent.size() + "|" + (recent.isEmpty() ? "" : recent.get(0).name
                + recent.get(0).at);
        if (signature.equals(recentSignature)) return;
        recentSignature = signature;
        recentBox.removeAllViews();
        if (recent.isEmpty()) {
            TextView empty = Ui.text(this,
                    "Nothing blocked yet. That is either very good or protection is off.",
                    14, Ui.FAINT, false);
            recentBox.addView(empty);
            return;
        }
        int shown = Math.min(6, recent.size());
        for (int i = 0; i < shown; i++) {
            Stats.Blocked b = recent.get(i);
            LinearLayout row = Ui.row(this);
            TextView dot = Ui.text(this, "●", 8, Ui.GREEN, false);
            row.addView(dot);
            TextView name = Ui.text(this, b.name, 14, Ui.TEXT, false);
            name.setSingleLine(true);
            row.addView(name, Ui.margins(Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 10), 0, 0, 0));
            row.addView(Ui.text(this, new SimpleDateFormat("HH:mm", Locale.US)
                    .format(new Date(b.at)), 11, Ui.FAINT, false));
            recentBox.addView(row, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, i == 0 ? 0 : Ui.dp(this, 8), 0, 0));
        }
    }

    // -------------------------------------------------------------- Server screen

    private LinearLayout serverScreen() {
        LinearLayout col = Ui.column(this);
        add(col, subHeader("Server", "Embedded DNS filter · dashboard · query log"), 0);

        LinearLayout status = card(26);
        serverTitle = Ui.text(this, "Filter is starting…", isTv ? 27 : 24, Ui.TEXT, true);
        status.addView(serverTitle);
        serverSub = Ui.text(this, "", isTv ? 13 : 12, Ui.DIM, false);
        status.addView(serverSub, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 5), 0, 0));
        serverError = Ui.text(this, "", isTv ? 12 : 11.5f, Ui.AMBER, false);
        serverError.setLineSpacing(Ui.dp(this, 3), 1f);
        status.addView(serverError, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        serverInfo = Ui.text(this, "", isTv ? 13 : 12, Ui.DIM, false);
        serverInfo.setLineSpacing(Ui.dp(this, 4), 1f);
        status.addView(serverInfo, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        add(col, status, isTv ? 20 : 14);

        if (isTv) {
            LinearLayout stats = Ui.row(this);
            serverQ = statCard(stats, "QUERIES", "last 30 days", Ui.GREEN);
            serverB = statCard(stats, "BLOCKED", "gravity & rules", Ui.RED);
            serverPct = statCard(stats, "PERCENT", "of all queries", Ui.AMBER);
            serverGravity = statCard(stats, "ON LISTS", "domains", Ui.BLUE);
            trimLastMargin(stats);
            add(col, stats, 18);
        } else {
            LinearLayout stats1 = Ui.row(this);
            serverQ = statCard(stats1, "QUERIES", "last 30 days", Ui.GREEN);
            serverB = statCard(stats1, "BLOCKED", "gravity & rules", Ui.RED);
            trimLastMargin(stats1);
            add(col, stats1, 14);
            LinearLayout stats2 = Ui.row(this);
            serverPct = statCard(stats2, "PERCENT", "of all queries", Ui.AMBER);
            serverGravity = statCard(stats2, "ON LISTS", "domains", Ui.BLUE);
            trimLastMargin(stats2);
            add(col, stats2, 8);
        }

        TextView pause5 = Ui.button(this, "Pause 5 min", false);
        pause5.setOnClickListener(v -> setServerBlocking(false, 300));
        TextView pause30 = Ui.button(this, "Pause 30 min", false);
        pause30.setOnClickListener(v -> setServerBlocking(false, 1800));
        TextView pause = Ui.button(this, "Pause", false);
        pause.setOnClickListener(v -> setServerBlocking(false, 0));
        TextView resume = Ui.button(this, "Resume", true);
        resume.setOnClickListener(v -> setServerBlocking(true, 0));
        TextView update = Ui.button(this, "Update gravity", false);
        update.setOnClickListener(v -> updateBlocklist());
        if (isTv) {
            LinearLayout actions = Ui.row(this);
            actions.addView(pause5);
            actions.addView(pause30, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
            actions.addView(pause, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
            actions.addView(resume, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
            actions.addView(update, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
            add(col, actions, 18);
        } else {
            LinearLayout actions = Ui.column(this);
            LinearLayout first = Ui.row(this);
            first.addView(pause5);
            first.addView(pause30, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
            actions.addView(first);
            LinearLayout second = Ui.row(this);
            second.addView(pause);
            second.addView(resume, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
            actions.addView(second, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
            actions.addView(update, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
            add(col, actions, 14);
        }
        initialFocus = pause5;

        LinearLayout top = card(22);
        top.addView(Ui.caption(this, "TOP BLOCKED DOMAINS"));
        serverTopBox = Ui.column(this);
        top.addView(serverTopBox, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        add(col, top, isTv ? 18 : 14);

        LinearLayout clients = card(22);
        clients.addView(Ui.caption(this, "TOP CLIENTS"));
        serverClientBox = Ui.column(this);
        clients.addView(serverClientBox, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        add(col, clients, isTv ? 18 : 14);

        LinearLayout help = card(22);
        help.addView(Ui.caption(this, "EMBEDDED SERVER"));
        TextView body = Ui.text(this, "This device filters its own DNS through the VPN on port 53. "
                + "The dashboard and API listen on the web port, and other devices can use "
                + "the LAN DNS port. Android does not allow an unrooted app to bind port 53, "
                + "so LAN clients must use the high port shown above. Allow rules always win "
                + "over block rules. Pausing stops gravity and custom blocks for every client "
                + "but keeps DNS resolving.", 13, Ui.DIM, false);
        body.setLineSpacing(Ui.dp(this, isTv ? 4 : 3), 1f);
        help.addView(body, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        LinearLayout buttons = isTv ? Ui.row(this) : Ui.column(this);
        TextView rules = Ui.button(this, "Add a rule", false);
        rules.setOnClickListener(v -> show(Screen.LISTS));
        TextView log = Ui.button(this, "Query log", false);
        log.setOnClickListener(v -> show(Screen.LOG));
        TextView edit = Ui.button(this, "Settings", false);
        edit.setOnClickListener(v -> show(Screen.SETTINGS));
        if (isTv) {
            buttons.addView(rules);
            buttons.addView(log, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
            buttons.addView(edit, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
        } else {
            buttons.addView(rules, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            buttons.addView(log, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
            buttons.addView(edit, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        }
        help.addView(buttons, Ui.margins(Ui.lp(isTv
                        ? ViewGroup.LayoutParams.WRAP_CONTENT
                        : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 16), 0, 0));
        add(col, help, isTv ? 18 : 14);

        updateServerLive();
        return col;
    }

    private void updateServerLive() {
        if (serverTitle == null) return;
        boolean running = DnsVpnService.running;
        boolean paused = running && !prefs.blockingActive();
        if (!running) {
            serverTitle.setText("Filter is off");
            serverTitle.setTextColor(Ui.DIM);
        } else if (paused) {
            serverTitle.setText(prefs.scheduleEnabled && !prefs.scheduleActiveNow()
                    ? "Outside blocking hours" : "Blocking is paused");
            serverTitle.setTextColor(Ui.AMBER);
        } else {
            serverTitle.setText("Hole Shield is blocking");
            serverTitle.setTextColor(Ui.GREEN);
        }

        String url = NetInfo.dashboardUrl(this, prefs);
        String dns = NetInfo.lanDnsUrl(this, prefs);
        String sub;
        if (!running) {
            sub = "Turn on protection from the home screen to start the server.";
        } else {
            sub = (url.isEmpty() ? "Web dashboard off" : url)
                    + (dns.isEmpty() ? " · LAN DNS off" : " · LAN DNS " + dns);
        }
        serverSub.setText(sub);

        StringBuilder err = new StringBuilder();
        if (!running && !DnsVpnService.lastError.isEmpty()) err.append(DnsVpnService.lastError);
        if (running && paused) {
            long left = prefs.blockingRemainingSeconds();
            err.append("Blocking is off for every client.");
            if (left > 0) err.append(" Resumes in ").append(left).append("s.");
        }
        if (running && !DnsVpnService.webError.isEmpty()) {
            if (err.length() > 0) err.append("\n");
            err.append("Dashboard: ").append(DnsVpnService.webError);
        }
        if (running && !DnsVpnService.lanDnsError.isEmpty()) {
            if (err.length() > 0) err.append("\n");
            err.append("LAN DNS: ").append(DnsVpnService.lanDnsError);
        }
        serverError.setText(err.toString());

        if (serverInfo != null) {
            String login = !prefs.hasWebPassword()
                    ? "not set"
                    : (prefs.webUsername == null || prefs.webUsername.isEmpty()
                            ? "password only" : "user + password");
            serverInfo.setText("Web login: " + login
                    + "\nWeb server: " + (DnsVpnService.webRunning ? "listening" : "off")
                    + "   ·   LAN DNS: " + (DnsVpnService.lanDnsRunning ? "listening" : "off")
                    + "\nPort 53 on the LAN needs root; use " + prefs.lanDnsPort + " instead.");
        }

        showRollingTotals(serverQ, serverB, serverPct);
        if (serverGravity != null) serverGravity.setText(Ui.compactCount(Blocklist.activeGravityDomains()));

        if (serverTopBox != null && serverTopDomains != null) {
            List<Stats.Top> tops = serverTopDomains;
            StringBuilder sig = new StringBuilder();
            for (Stats.Top t : tops) sig.append(t.key).append(t.count).append('|');
            if (!sig.toString().equals(serverTopSignature)
                    || serverTopBox.getChildCount() == 0) {
                serverTopSignature = sig.toString();
                serverTopBox.removeAllViews();
                if (tops.isEmpty()) {
                    serverTopBox.addView(Ui.text(this, "No blocked queries yet.",
                            13, Ui.FAINT, false));
                } else {
                    for (int i = 0; i < tops.size(); i++) {
                        Stats.Top t = tops.get(i);
                        LinearLayout row = Ui.row(this);
                        row.addView(Ui.text(this, String.valueOf(i + 1), 11, Ui.FAINT, false));
                        TextView name = Ui.text(this, t.key, 14, Ui.TEXT, false);
                        name.setSingleLine(true);
                        row.addView(name, Ui.margins(Ui.lp(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                                Ui.dp(this, 12), 0, 0, 0));
                        row.addView(Ui.text(this, Ui.count(t.count), 12, Ui.FAINT, false));
                        serverTopBox.addView(row, Ui.margins(Ui.lp(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT),
                                0, i == 0 ? 0 : Ui.dp(this, 7), 0, 0));
                    }
                }
            }
        }

        if (serverClientBox != null && serverTopClients != null) {
            List<Stats.Top> tops = serverTopClients;
            StringBuilder sig = new StringBuilder();
            for (Stats.Top t : tops) sig.append(t.key).append(t.count).append('|');
            if (!sig.toString().equals(serverClientSignature)
                    || serverClientBox.getChildCount() == 0) {
                serverClientSignature = sig.toString();
                serverClientBox.removeAllViews();
                if (tops.isEmpty()) {
                    serverClientBox.addView(Ui.text(this, "No queries yet.",
                            13, Ui.FAINT, false));
                } else {
                    for (Stats.Top t : tops) {
                        LinearLayout row = Ui.row(this);
                        String clientName = DnsEngine.clientName(t.key);
                        if (!clientName.equals(t.key)) clientName += "  ·  " + t.key;
                        TextView name = Ui.text(this, clientName, 13, Ui.TEXT, false);
                        name.setSingleLine(true);
                        row.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        row.addView(Ui.text(this, Ui.count(t.count), 12, Ui.FAINT, false));
                        serverClientBox.addView(row, Ui.margins(Ui.lp(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT),
                                0, Ui.dp(this, 7), 0, 0));
                    }
                }
            }
        }
    }

    private void setServerBlocking(boolean on, int seconds) {
        prefs = Prefs.load(this);
        if (on) prefs.resumeBlocking();
        else prefs.pauseBlocking(seconds);
        prefs.save(this);
        reloadService();
        Ui.toast(this, on ? "Blocking resumed"
                : seconds > 0 ? "Blocking paused for " + (seconds / 60) + " min"
                : "Blocking paused until you resume");
        updateServerLive();
    }

    // --------------------------------------------------------- blocklist screen

    private LinearLayout listsScreen() {
        LinearLayout col = Ui.column(this);
        add(col, subHeader("Gravity & rules", "Blocklist sources, allow/deny and regex"), 0);

        LinearLayout summary = card(26);
        LinearLayout top = Ui.row(this);
        LinearLayout left = Ui.column(this);
        left.addView(Ui.caption(this, "GRAVITY"));
        listCount = Ui.text(this, Ui.count(Blocklist.activeGravityDomains()) + " domains",
                isTv ? 30 : 26, Ui.TEXT, true);
        left.addView(listCount, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 6), 0, 0));
        listUpdated = Ui.text(this, "updated " + Ui.ago(prefs.lastUpdate),
                isTv ? 12 : 11.5f, Ui.FAINT, false);
        left.addView(listUpdated);
        top.addView(left, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView update = Ui.button(this, "Update now", true);
        update.setOnClickListener(v -> updateBlocklist());
        top.addView(update);
        summary.addView(top);
        add(col, summary, isTv ? 20 : 14);
        initialFocus = update;

        LinearLayout rows = Ui.column(this);
        rows.addView(settingRowToggle("Gravity blocking",
                "Apply downloaded lists and custom rules on this device",
                prefs.localBlocking, () -> {
                    prefs.localBlocking = !prefs.localBlocking;
                    prefs.save(this);
                    reloadService();
                    show(Screen.LISTS);
                }), rowLp(0));

        rows.addView(settingRowToggle("Block subdomains of list entries",
                "Match ads.example.com when example.com is on a list",
                prefs.blockSubdomains, () -> {
                    prefs.blockSubdomains = !prefs.blockSubdomains;
                    prefs.save(this);
                    Blocklist.setBlockSubdomains(prefs.blockSubdomains);
                    show(Screen.LISTS);
                }), rowLp(1));

        int customBlocked = countLines(prefs.customBlocked);
        int customAllowed = countLines(prefs.customAllowed);
        rows.addView(settingRow("Add a custom rule", "Exact, wildcard or regex; allow or deny",
                (customBlocked + customAllowed) + " custom", this::addCustomRule), rowLp(2));
        rows.addView(settingRowToggle("Block CNAME targets",
                "Also inspect CNAMEs in upstream answers",
                prefs.blockCname, () -> {
                    prefs.blockCname = !prefs.blockCname;
                    prefs.save(this);
                    show(Screen.LISTS);
                }), rowLp(3));
        rows.addView(settingRow("Clear custom rules", "Remove every custom allow/deny entry",
                "", this::clearCustom), rowLp(4));
        rows.addView(settingRow("Blocklist sources",
                "One URL per line; hosts or adblock format",
                listUrlCount(prefs.blocklistUrls) + " lists",
                this::editListUrls), rowLp(5));
        rows.addView(settingRow("Add maximum blocklists",
                "Append the ads, trackers, malware and TV-telemetry preset",
                maximumConfigured() ? "Active" : "Add all",
                this::addMaximumLists), rowLp(6));
        rows.addView(settingRow("Per-client rules",
                "One per line: 192.168.1.50 ads.example.com  or  !example.com to allow",
                countLines(prefs.clientRules) + " rules", this::editClientRules), rowLp(7));
        add(col, rows, 0);

        col.addView(section("CATEGORIES"));
        LinearLayout cats = Ui.column(this);
        cats.addView(categoryControlRow("Ads", "ads",
                "Ad, popup and CNAME ad lists"), rowLp(0));
        cats.addView(categoryControlRow("Trackers", "trackers",
                "CNAME trackers and smart-TV telemetry"), rowLp(1));
        cats.addView(categoryControlRow("Malware", "malware",
                "URLhaus, phishing and malicious downloads"), rowLp(2));
        cats.addView(categoryControlRow("Adult", "adult",
                "Adult sites, plus SafeSearch"), rowLp(3));
        cats.addView(categoryControlRow("Piracy", "piracy",
                "Illegal distribution and piracy sites"), rowLp(4));
        cats.addView(categoryControlRow("Gambling", "gambling",
                "Betting and casino sites"), rowLp(5));
        cats.addView(categoryControlRow("Dating", "dating",
                "Dating sites and apps"), rowLp(6));
        cats.addView(categoryControlRow("Social media", "social",
                "Classic social networks; messaging apps stay available"), rowLp(7));
        add(col, cats, 8);

        addHealthPanel(col);

        LinearLayout note = card(22);
        note.addView(Ui.caption(this, "WHAT DNS CAN AND CANNOT DO"));
        TextView body = Ui.text(this, "The maximum preset is aggressive; if a service breaks, "
                + "add an exact allow rule. Tracker and malware/phishing lists add security "
                + "coverage on top of the ad lists. DNS filtering removes most banner, pre-roll "
                + "and tracker requests. It cannot remove ads served from the same domain as the "
                + "video, such as YouTube in-stream ads. It also cannot hide the holes left by "
                + "a blocked request. The downloaded list is stored on the device; nothing is "
                + "uploaded.", 13, Ui.DIM, false);
        body.setLineSpacing(Ui.dp(this, 4), 1f);
        note.addView(body, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        add(col, note, 18);

        updateListsLive();
        return col;
    }

    private LinearLayout categoryControlRow(String title, String key, String subtitle) {
        LinearLayout r = Ui.row(this);
        r.setBackground(Ui.focusableBg(this, isTv ? 20 : 18));
        int h = Ui.dp(this, isTv ? 22 : 16);
        int v = Ui.dp(this, isTv ? 16 : 13);
        r.setPadding(h, v, h, v);

        LinearLayout text = Ui.column(this);
        text.addView(Ui.text(this, title, isTv ? 16 : 15, Ui.TEXT, true));
        String detail = levelLabel(prefs.categoryLevel(key));
        if (subtitle != null && !subtitle.isEmpty()) {
            detail = subtitle + " · " + detail;
        }
        text.addView(Ui.text(this, detail, isTv ? 11.5f : 11, Ui.FAINT, false),
                Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 3), 0, 0));
        r.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chevron = Ui.text(this, "›", isTv ? 26 : 23, Ui.DIM, false);
        chevron.setGravity(Gravity.CENTER);
        chevron.setFocusable(true);
        chevron.setClickable(true);
        StateListDrawable chevronBg = new StateListDrawable();
        chevronBg.addState(new int[]{android.R.attr.state_focused},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        chevronBg.addState(new int[]{android.R.attr.state_pressed},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        chevronBg.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        chevron.setBackground(chevronBg);
        int chevronPadH = Ui.dp(this, isTv ? 12 : 10);
        chevron.setPadding(chevronPadH, Ui.dp(this, isTv ? 6 : 4),
                chevronPadH, Ui.dp(this, isTv ? 6 : 4));
        chevron.setOnClickListener(v2 -> chooseLevel(key, title));
        r.addView(chevron, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, isTv ? 12 : 8), 0, 0, 0));

        View divider = new View(this);
        divider.setBackgroundColor(Ui.STROKE);
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 1), Ui.dp(this, isTv ? 32 : 28));
        dividerLp.setMargins(Ui.dp(this, isTv ? 10 : 8), 0,
                Ui.dp(this, isTv ? 10 : 8), 0);
        r.addView(divider, dividerLp);

        LinearLayout toggleWrap = Ui.row(this);
        toggleWrap.setFocusable(true);
        toggleWrap.setClickable(true);
        StateListDrawable toggleBg = new StateListDrawable();
        toggleBg.addState(new int[]{android.R.attr.state_focused},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        toggleBg.addState(new int[]{android.R.attr.state_pressed},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        toggleBg.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        toggleWrap.setBackground(toggleBg);
        int padH = Ui.dp(this, isTv ? 10 : 8);
        int padV = Ui.dp(this, isTv ? 4 : 3);
        toggleWrap.setPadding(padH, padV, padH, padV);
        SwitchView toggle = new SwitchView(this);
        toggle.setCheckedImmediate(prefs.categoryEnabled(key));
        toggleWrap.addView(toggle);
        toggleWrap.setOnClickListener(v2 -> toggleRuntimeCategory(key));
        r.addView(toggleWrap, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, isTv ? 10 : 6), 0, 0, 0));

        return r;
    }

    private static String levelLabel(String level) {
        if ("lite".equals(level)) return "Lite";
        if ("medium".equals(level)) return "Medium";
        return "Maximum";
    }

    private void chooseLevel(String key, String title) {
        String[] levels = {"lite", "medium", "max"};
        int selected = 2;
        String current = prefs.categoryLevel(key);
        if ("lite".equals(current)) selected = 0;
        else if ("medium".equals(current)) selected = 1;
        chooseOption(title, "Choose how much of this category to block",
                new String[]{"Lite", "Medium", "Maximum"}, selected, index -> {
                    String level = levels[Math.max(0, Math.min(2, index))];
                    prefs.setCategoryLevel(key, level);
                    enableCategory(key);
                    prefs.blocklistUrls = Blocklists.applyLevel(
                            prefs.blocklistUrls, key, level);
                    prefs.save(this);
                    Blocklist.setCategoryMask(prefs.categoryMask());
                    show(Screen.LISTS);
                    updateBlocklist();
                });
    }

    private void enableCategory(String key) {
        if ("ads".equals(key)) prefs.categoryAds = true;
        else if ("trackers".equals(key)) prefs.categoryTrackers = true;
        else if ("malware".equals(key)) prefs.categoryMalware = true;
        else if ("adult".equals(key)) prefs.categoryAdult = true;
        else if ("piracy".equals(key)) prefs.categoryPiracy = true;
        else if ("gambling".equals(key)) prefs.categoryGambling = true;
        else if ("dating".equals(key)) prefs.categoryDating = true;
        else if ("social".equals(key)) prefs.categorySocial = true;
    }

    private void toggleRuntimeCategory(String key) {
        boolean on;
        if ("ads".equals(key)) on = !prefs.categoryAds;
        else if ("trackers".equals(key)) on = !prefs.categoryTrackers;
        else if ("malware".equals(key)) on = !prefs.categoryMalware;
        else if ("adult".equals(key)) on = !prefs.categoryAdult;
        else if ("piracy".equals(key)) on = !prefs.categoryPiracy;
        else if ("gambling".equals(key)) on = !prefs.categoryGambling;
        else if ("dating".equals(key)) on = !prefs.categoryDating;
        else on = !prefs.categorySocial;
        if ("ads".equals(key)) prefs.categoryAds = on;
        else if ("trackers".equals(key)) prefs.categoryTrackers = on;
        else if ("malware".equals(key)) prefs.categoryMalware = on;
        else if ("adult".equals(key)) {
            prefs.categoryAdult = on;
            prefs.safeSearch = on;
        }
        else if ("piracy".equals(key)) prefs.categoryPiracy = on;
        else if ("gambling".equals(key)) prefs.categoryGambling = on;
        else if ("dating".equals(key)) prefs.categoryDating = on;
        else prefs.categorySocial = on;
        // Switching a category off also drops its preset sources so the next
        // update deletes the file and stops downloading it. Switching it back
        // on re-adds its tier and fetches the list again.
        String next = Blocklists.applyLevel(prefs.blocklistUrls, key,
                on ? prefs.categoryLevel(key) : "off");
        boolean changed = !next.equals(prefs.blocklistUrls);
        prefs.blocklistUrls = next;
        boolean needUpdate = on && (changed || Blocklist.categoryFileMissing(this, key));
        prefs.save(this);
        Blocklist.setCategoryMask(prefs.categoryMask());
        Blocklist.bumpRevision();
        show(Screen.LISTS);
        if (needUpdate) updateBlocklist();
        else Ui.toast(this, on ? "Category enabled" : "Category disabled");
    }

    private static final int GRAVITY_CAP_MIN = 100000;
    private static final int GRAVITY_CAP_STEP = 10000;
    private static final int GRAVITY_CAP_MAX = 5000000;
    private static final int GRAVITY_CAP_STEPS =
            (GRAVITY_CAP_MAX - GRAVITY_CAP_MIN) / GRAVITY_CAP_STEP;
    private static final int GRAVITY_CAP_NO_LIMIT = GRAVITY_CAP_STEPS + 1;

    private LinearLayout gravityCapRow() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.focusableBg(this, isTv ? 20 : 18));
        int h = Ui.dp(this, isTv ? 22 : 16);
        int v = Ui.dp(this, isTv ? 16 : 13);
        card.setPadding(h, v, h, v);

        LinearLayout header = Ui.row(this);
        LinearLayout text = Ui.column(this);
        text.addView(Ui.text(this, "Limit gravity size", isTv ? 16 : 15, Ui.TEXT, true));
        TextView detail = Ui.text(this, gravityCapDetail(prefs.gravityCapEnabled, prefs.gravityCap),
                isTv ? 11.5f : 11, Ui.FAINT, false);
        detail.setSingleLine(true);
        text.addView(detail, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 3), 0, 0));
        header.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout toggleWrap = Ui.row(this);
        toggleWrap.setTag("Limit gravity size");
        toggleWrap.setFocusable(true);
        toggleWrap.setClickable(true);
        StateListDrawable toggleBg = new StateListDrawable();
        toggleBg.addState(new int[]{android.R.attr.state_focused},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        toggleBg.addState(new int[]{android.R.attr.state_pressed},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        toggleBg.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        toggleWrap.setBackground(toggleBg);
        int padH = Ui.dp(this, isTv ? 10 : 8);
        int padV = Ui.dp(this, isTv ? 4 : 3);
        toggleWrap.setPadding(padH, padV, padH, padV);
        SwitchView toggle = new SwitchView(this);
        toggle.setCheckedImmediate(prefs.gravityCapEnabled);
        toggleWrap.addView(toggle);
        toggleWrap.setOnClickListener(v2 -> {
            prefs.gravityCapEnabled = !prefs.gravityCapEnabled;
            if (prefs.gravityCapEnabled && prefs.gravityCap <= 0) {
                prefs.gravityCap = Prefs.DEFAULT_GRAVITY_CAP;
            }
            prefs.save(MainActivity.this);
            show(Screen.SETTINGS);
            Ui.toast(MainActivity.this, prefs.gravityCapEnabled
                    ? "Gravity limit enabled; run Update gravity now to apply"
                    : "Gravity limit off; run Update gravity now to load every domain");
        });
        header.addView(toggleWrap, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, isTv ? 10 : 6), 0, 0, 0));
        card.addView(header);

        if (!prefs.gravityCapEnabled) return card;

        SeekBar slider = new SeekBar(this);
        slider.setMax(GRAVITY_CAP_NO_LIMIT);
        slider.setProgress(gravityCapProgress(prefs.gravityCap));
        slider.setKeyProgressIncrement(1);
        slider.setFocusable(false);
        slider.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                view.getParent().requestDisallowInterceptTouchEvent(true);
            } else if (event.getAction() == MotionEvent.ACTION_UP
                    || event.getAction() == MotionEvent.ACTION_CANCEL) {
                view.getParent().requestDisallowInterceptTouchEvent(false);
            }
            return false;
        });
        slider.setProgressTintList(ColorStateList.valueOf(Ui.PRIMARY));
        slider.setThumbTintList(ColorStateList.valueOf(Ui.PRIMARY));
        slider.setProgressBackgroundTintList(
                ColorStateList.valueOf(Ui.OUTLINE_VARIANT));
        slider.setPadding(Ui.dp(this, 4), Ui.dp(this, 6),
                Ui.dp(this, 4), Ui.dp(this, 4));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int cap = gravityCapFromProgress(progress);
                prefs.gravityCap = cap;
                if (!fromUser) prefs.save(MainActivity.this);
                detail.setText(gravityCapDetail(true, cap));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) { }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                prefs.save(MainActivity.this);
                Ui.toast(MainActivity.this,
                        "Run Update gravity now to apply the new limit");
            }
        });

        LinearLayout sliderWrap = Ui.row(this);
        sliderWrap.setTag("Gravity limit");
        sliderWrap.setFocusable(true);
        sliderWrap.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        StateListDrawable sliderBg = new StateListDrawable();
        sliderBg.addState(new int[]{android.R.attr.state_focused},
                Ui.rounded(this, Ui.PRIMARY_CONTAINER, 999));
        sliderBg.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        sliderWrap.setBackground(sliderBg);
        sliderWrap.setPadding(Ui.dp(this, 6), Ui.dp(this, 4),
                Ui.dp(this, 6), Ui.dp(this, 4));
        sliderWrap.addView(slider, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sliderWrap.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                int delta = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                slider.setProgress(Math.max(0, Math.min(GRAVITY_CAP_NO_LIMIT,
                        slider.getProgress() + delta)));
                return true;
            }
            return false;
        });
        card.addView(sliderWrap, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        return card;
    }

    private static int gravityCapProgress(int cap) {
        if (cap <= 0) return GRAVITY_CAP_NO_LIMIT;
        int step = (cap - GRAVITY_CAP_MIN) / GRAVITY_CAP_STEP;
        return Math.max(0, Math.min(GRAVITY_CAP_STEPS, step));
    }

    private static int gravityCapFromProgress(int progress) {
        if (progress >= GRAVITY_CAP_NO_LIMIT) return -1;
        return GRAVITY_CAP_MIN
                + Math.max(0, Math.min(GRAVITY_CAP_STEPS, progress))
                * GRAVITY_CAP_STEP;
    }

    private static String gravityCapDetail(boolean enabled, int cap) {
        return enabled
                ? "Cap the loaded index · " + gravityCapLabel(cap)
                        + " shared by the enabled categories, Ads first"
                : "Off · loads every domain";
    }

    private static String gravityCapLabel(int cap) {
        if (cap <= 0) return "No limit";
        if (cap >= 1000000) {
            return String.format(Locale.US, "%.2fM", cap / 1000000.0);
        }
        return (cap / 1000) + "K";
    }

    private void addHealthPanel(LinearLayout col) {
        LinearLayout health = card(22);
        List<Blocklist.Health> lists = Blocklist.parseHealth(prefs.listHealth);
        int failures = 0;
        for (Blocklist.Health h : lists) if (!h.ok) failures++;

        LinearLayout head = Ui.row(this);
        head.addView(Ui.caption(this, "BLOCKLIST HEALTH"));
        head.addView(new View(this), Ui.lp(0, 1, 1f));
        TextView retry = Ui.button(this, failures > 0 ? "Retry failed" : "Update lists",
                failures > 0);
        retry.setOnClickListener(v -> updateBlocklist());
        head.addView(retry);
        health.addView(head);

        if (lists.isEmpty()) {
            health.addView(Ui.text(this, "No download results yet. Update gravity to "
                    + "check every list.", 12.5f, Ui.FAINT, false),
                    Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        } else {
            int ok = lists.size() - failures;
            health.addView(Ui.text(this, ok + " of " + lists.size()
                            + (failures == 0 ? " lists healthy" : " lists healthy · "
                                    + failures + " failed"),
                            11.5f, failures == 0 ? Ui.FAINT : Ui.RED, false),
                    Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
            for (int i = 0; i < lists.size(); i++) {
                Blocklist.Health h = lists.get(i);
                LinearLayout row = Ui.row(this);
                row.addView(Ui.text(this, h.ok ? "●" : "×", 10,
                        h.ok ? Ui.GREEN : Ui.RED, false));
                TextView url = Ui.text(this, healthLabel(h.url), 12.5f, Ui.TEXT, false);
                url.setSingleLine(true);
                row.addView(url, Ui.margins(Ui.lp(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                        Ui.dp(this, 8), 0, 0, 0));
                String detail = h.ok ? Ui.count(h.count) + " domains"
                        : (h.error.isEmpty() ? "failed" : h.error);
                row.addView(Ui.text(this, detail, 10.5f,
                        h.ok ? Ui.FAINT : Ui.RED, false));
                health.addView(row, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT), 0,
                        i == 0 ? Ui.dp(this, 7) : Ui.dp(this, 6), 0, 0));
            }
        }
        add(col, health, isTv ? 18 : 14);
    }

    /** A short, distinguishable label for a blocklist URL. */
    private static String healthLabel(String url) {
        try {
            URL parsed = new URL(url);
            String path = parsed.getPath();
            int slash = path == null ? -1 : path.lastIndexOf('/');
            String tail = slash >= 0 ? path.substring(slash + 1) : path;
            if (tail == null || tail.isEmpty()) return parsed.getHost();
            return tail;
        } catch (Exception e) {
            return Prefs.hostOf(url);
        }
    }

    private void editClientRules() {
        editMultiline("Per-client rules", prefs.clientRules, value -> {
            prefs.clientRules = value;
            prefs.save(this);
            Blocklist.applyPrefs(prefs);
            show(Screen.LISTS);
            Ui.toast(this, "Per-client rules saved");
        });
    }

    private void updateListsLive() {
        if (listCount != null) listCount.setText(Ui.count(Blocklist.activeGravityDomains()) + " domains");
        if (listUpdated != null) {
            listUpdated.setText(Blocklist.isUpdating() ? "updating…"
                    : "updated " + Ui.ago(prefs.lastUpdate));
        }
    }

    private void updateBlocklist() {
        if (Blocklist.isUpdating()) {
            Ui.toast(this, "An update is already running");
            return;
        }
        Ui.toast(this, "Downloading blocklist…");
        updateListsLive();
        Blocklist.updateAsync(this, (ok, message) -> {
            prefs = Prefs.load(this);
            Ui.toast(this, message);
            if (screen == Screen.LISTS) show(Screen.LISTS);
        });
    }

    private boolean maximumConfigured() {
        return Blocklists.hasAll(prefs.blocklistUrls)
                && "max".equals(prefs.categoryLevel("ads"))
                && "max".equals(prefs.categoryLevel("trackers"))
                && "max".equals(prefs.categoryLevel("malware"));
    }

    private void addMaximumLists() {
        if (maximumConfigured()) {
            Ui.toast(this, "Maximum blocklists are already configured");
            return;
        }
        Ui.builder(this)
                .setTitle("Add maximum blocklists?")
                .setMessage("Adds " + Blocklists.count() + " curated ad, tracker, malware "
                        + "and TV-telemetry lists. Existing custom sources and rules are "
                        + "kept. Downloading the full set can take a few minutes.")
                .setPositiveButton("Add and update", (d, w) -> {
                    prefs.categoryAds = true;
                    prefs.categoryTrackers = true;
                    prefs.categoryMalware = true;
                    prefs.setCategoryLevel("ads", "max");
                    prefs.setCategoryLevel("trackers", "max");
                    prefs.setCategoryLevel("malware", "max");
                    prefs.blocklistUrls = Blocklists.mergeMissing(prefs.blocklistUrls);
                    prefs.lastUpdate = 0L;
                    prefs.save(this);
                    show(Screen.LISTS);
                    updateBlocklist();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void addCustomRule() {
        String[] items = {
                "Block exact domain",
                "Block wildcard (*.example.com)",
                "Block regex (/pattern/)",
                "Allow exact domain",
                "Allow wildcard (*.example.com)",
                "Allow regex (/pattern/)"
        };
        Ui.builder(this)
                .setTitle("Add a custom rule")
                .setItems(items, (d, which) -> {
                    boolean allow = which >= 3;
                    int kind = which % 3 == 1 ? Blocklist.WILDCARD
                            : which % 3 == 2 ? Blocklist.REGEX : Blocklist.EXACT;
                    promptRule(allow, kind);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void promptRule(boolean allow, int kind) {
        String title = (allow ? "Allow " : "Block ")
                + (kind == Blocklist.WILDCARD ? "wildcard"
                : kind == Blocklist.REGEX ? "regex" : "domain");
        edit(title, "", false, value -> {
            if (Blocklist.addRule(this, allow, kind, value)) {
                prefs = Prefs.load(this);
                Ui.toast(this, allow ? "Allowed" : "Blocked");
                show(Screen.LISTS);
            } else {
                Ui.toast(this, kind == Blocklist.REGEX
                        ? "That regex is not valid"
                        : "Use a domain like ads.example.com");
            }
        });
    }

    private void editListUrls() {
        editMultiline("Blocklist sources", prefs.blocklistUrls, value -> {
            StringBuilder clean = new StringBuilder();
            for (String line : value.split("\\n")) {
                String url = line.trim();
                if (url.isEmpty() || url.startsWith("#")) continue;
                if (!validUrl(url, true)) {
                    Ui.toast(this, "Not an http(s) URL: " + url);
                    return;
                }
                if (clean.length() > 0) clean.append('\n');
                clean.append(url);
            }
            prefs.blocklistUrls = clean.toString();
            prefs.save(this);
            show(Screen.LISTS);
        });
    }

    private static int listUrlCount(String text) {
        if (text == null) return 0;
        int n = 0;
        for (String line : text.split("\\n")) {
            if (!line.trim().isEmpty() && !line.trim().startsWith("#")) n++;
        }
        return n;
    }

    private void clearCustom() {
        Ui.builder(this)
                .setTitle("Clear custom rules?")
                .setMessage("Your added block and allow entries will be removed. "
                        + "The downloaded list stays.")
                .setPositiveButton("Clear", (d, w) -> {
                    prefs.customBlocked = "";
                    prefs.customAllowed = "";
                    prefs.save(this);
                    Blocklist.clearCustomInMemory();
                    show(Screen.LISTS);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static int countLines(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        int n = 0;
        for (String line : text.split("[\\n,]+")) {
            if (!line.trim().isEmpty()) n++;
        }
        return n;
    }

    // ---------------------------------------------------------------- log screen

    /** Query-log rows are built per page: building all 200 at once stalled navigation. */
    private static final int LOG_PAGE = 25;
    private static final int LOG_MAX = 200;
    private int logPage = LOG_PAGE;
    private boolean logClearing;

    private LinearLayout logScreen() {
        LinearLayout col = Ui.column(this);
        add(col, subHeader("Query log", "Newest first · 30 days of history stay on the device"), 0);

        LinearLayout actions = Ui.row(this);
        int actionWidth = isTv ? ViewGroup.LayoutParams.WRAP_CONTENT : 0;
        float actionWeight = isTv ? 0 : 1;
        int actionGap = Ui.dp(this, 8);
        TextView export = Ui.button(this, "Export CSV", false);
        export.setOnClickListener(v -> shareLog());
        actions.addView(export, Ui.lp(actionWidth, ViewGroup.LayoutParams.WRAP_CONTENT, actionWeight));
        TextView refresh = Ui.button(this, "Refresh", false);
        refresh.setOnClickListener(v -> show(Screen.LOG));
        actions.addView(refresh, Ui.margins(Ui.lp(actionWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT, actionWeight), actionGap, 0, 0, 0));
        TextView clear = Ui.button(this, "Clear log", false);
        clear.setEnabled(!logClearing);
        clear.setOnClickListener(v -> confirmClearLog(clear));
        actions.addView(clear, Ui.margins(Ui.lp(actionWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT, actionWeight), actionGap, 0, 0, 0));
        add(col, actions, isTv ? 8 : 6);
        initialFocus = refresh;

        LinearLayout results = Ui.column(this);
        TextView loading = Ui.text(this, "Loading queries…", 14, Ui.DIM, false);
        results.addView(loading);
        add(col, results, isTv ? 20 : 14);
        io.execute(() -> {
            List<Stats.Entry> entries = Stats.log(LOG_MAX);
            handler.post(() -> {
                if (!isDestroyed() && screen == Screen.LOG && results.isAttachedToWindow()) {
                    populateLog(results, entries);
                }
            });
        });
        return col;
    }

    private void populateLog(LinearLayout results, List<Stats.Entry> entries) {
        results.removeAllViews();
        int shown = Math.min(logPage, entries.size());
        LinearLayout list = card(22);
        if (entries.isEmpty()) {
            TextView empty = Ui.text(this, "No queries in the retained history. "
                    + "Turn on protection and open an app to generate DNS traffic.",
                    14, Ui.DIM, false);
            empty.setLineSpacing(Ui.dp(this, 4), 1f);
            list.addView(empty);
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
            for (int i = 0; i < shown; i++) {
                Stats.Entry e = entries.get(i);
                int color = e.blocked ? Ui.RED : "CACHED".equals(e.status) ? Ui.BLUE
                        : "ERROR".equals(e.status) ? Ui.AMBER : Ui.GREEN;
                if (isTv) {
                    LinearLayout row = Ui.row(this);
                    row.addView(Ui.text(this, fmt.format(new Date(e.at)), 11, Ui.FAINT, false));
                    TextView status = Ui.text(this, e.status, 10, color, true);
                    status.setMinWidth(Ui.dp(this, 86));
                    row.addView(status, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
                    TextView name = Ui.text(this, e.domain, 14, Ui.TEXT, false);
                    name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.addView(name, Ui.margins(Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                            Ui.dp(this, 10), 0, 0, 0));
                    row.addView(Ui.text(this, e.typeName(), 10, Ui.FAINT, false));
                    TextView category = Ui.text(this,
                            e.category.isEmpty() ? "—" : e.category, 9.5f, Ui.FAINT, false);
                    category.setSingleLine(true);
                    category.setMinWidth(Ui.dp(this, 72));
                    category.setGravity(Gravity.END);
                    row.addView(category, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
                    TextView client = Ui.text(this, DnsEngine.clientName(e.client),
                            10, Ui.FAINT, false);
                    client.setMinWidth(Ui.dp(this, 90));
                    client.setGravity(Gravity.END);
                    row.addView(client, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 12), 0, 0, 0));
                    makeLogRowFocusable(row);
                    row.setOnClickListener(v -> showQueryActions(e));
                    list.addView(row, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), 0,
                            i == 0 ? 0 : Ui.dp(this, 8), 0, 0));
                } else {
                    LinearLayout entry = Ui.column(this);
                    LinearLayout meta = Ui.row(this);
                    meta.addView(Ui.text(this, fmt.format(new Date(e.at)),
                            10.5f, Ui.FAINT, false));
                    TextView status = Ui.text(this, e.status, 9.5f, color, true);
                    meta.addView(status, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
                    meta.addView(Ui.text(this, e.typeName(), 9.5f, Ui.FAINT, false),
                            Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
                    meta.addView(Ui.text(this,
                                    e.category.isEmpty() ? "—" : e.category, 9.5f, Ui.FAINT, false),
                            Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
                    meta.addView(new View(this), Ui.lp(0, 1, 1f));
                    TextView client = Ui.text(this, DnsEngine.clientName(e.client),
                            9.5f, Ui.FAINT, false);
                    client.setSingleLine(true);
                    client.setMaxWidth(Ui.dp(this, 120));
                    client.setGravity(Gravity.END);
                    meta.addView(client);
                    entry.addView(meta);
                    TextView name = Ui.text(this, e.domain, 14, Ui.TEXT, false);
                    name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    entry.addView(name, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 4), 0, 0));
                    makeLogRowFocusable(entry);
                    entry.setOnClickListener(v -> showQueryActions(e));
                    list.addView(entry, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT), 0,
                            i == 0 ? 0 : Ui.dp(this, 10), 0, 0));
                }
            }
        }
        add(results, list, 0);

        if (entries.size() > shown) {
            TextView more = Ui.button(this, "Show " + Math.min(LOG_PAGE, entries.size() - shown)
                    + " more", false);
            more.setOnClickListener(v -> {
                logPage += LOG_PAGE;
                int previousScroll = scroll.getScrollY();
                populateLog(results, entries);
                if (isTv) {
                    LinearLayout expanded = (LinearLayout) results.getChildAt(0);
                    View firstNewRow = expanded.getChildAt(shown);
                    if (firstNewRow != null) firstNewRow.post(firstNewRow::requestFocus);
                } else {
                    scroll.post(() -> scroll.scrollTo(0, previousScroll));
                }
            });
            add(results, more, isTv ? 16 : 12);
        }

        TextView note = Ui.text(this, "This screen shows recent queries. Browse older entries "
                + "in the web dashboard’s Query log.",
                isTv ? 12 : 11.5f, Ui.FAINT, false);
        add(results, note, isTv ? 16 : 12);
    }

    private void confirmClearLog(TextView button) {
        if (logClearing) return;
        Ui.builder(this).setTitle("Clear query log?")
                .setMessage("This removes the retained queries and their counters from this device.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear log", (dialog, which) -> {
                    logClearing = true;
                    button.setEnabled(false);
                    io.execute(() -> {
                        Stats.clearLog(getApplicationContext());
                        handler.post(() -> {
                            logClearing = false;
                            if (!isDestroyed() && screen == Screen.LOG) show(Screen.LOG);
                        });
                    });
                }).show();
    }

    private void makeLogRowFocusable(View row) {
        row.setFocusable(true);
        row.setClickable(true);
        if (isTv) {
            row.setBackground(Ui.focusableBg(this, 12));
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                    Ui.dp(this, 10), Ui.dp(this, 6));
        }
    }

    private void showQueryActions(Stats.Entry e) {
        if (e == null || e.domain.isEmpty()) return;
        String[] items = {
                "Allow this domain",
                "Block this domain",
                "Allow subdomains",
                "Block subdomains",
                "Copy domain"
        };
        LinearLayout content = Ui.column(this);
        content.setPadding(Ui.dp(this, 24), 0, Ui.dp(this, 24), Ui.dp(this, 8));
        String details = e.status + " · " + e.typeName() + " · " + DnsEngine.clientName(e.client);
        if (!e.category.isEmpty()) details += " · " + e.category;
        add(content, Ui.text(this, details, 13, Ui.DIM, false), 0);
        android.app.AlertDialog dialog = Ui.builder(this).setTitle(e.domain)
                .setView(content).setNegativeButton("Cancel", null).create();
        for (int i = 0; i < items.length; i++) {
            int action = i;
            TextView button = Ui.button(this, items[i], false);
            button.setOnClickListener(v -> {
                dialog.dismiss();
                if (action == 4) {
                    copyText("Domain", e.domain);
                    return;
                }
                boolean allow = action % 2 == 0;
                Blocklist.addRule(this, allow, action < 2 ? Blocklist.EXACT : Blocklist.WILDCARD, e.domain);
                prefs = Prefs.load(this);
                Ui.toast(this, allow ? "Allowed" : "Blocked");
                show(Screen.LOG);
            });
            add(content, button, 8);
        }
        dialog.show();
        if (isTv) content.getChildAt(items.length).requestFocus();
    }

    private void shareLog() {
        io.execute(() -> {
            String csv = logCsv();
            handler.post(() -> {
                if (!isDestroyed() && !isFinishing() && screen == Screen.LOG) sendLogCsv(csv);
            });
        });
    }

    private String logCsv() {
        List<Stats.Entry> entries = Stats.log(2000);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder csv = new StringBuilder();
        csv.append("time,client,domain,type,status,upstream,rcode,ms,rule,category\n");
        for (Stats.Entry e : entries) {
            csv.append(csvCell(fmt.format(new Date(e.at)))).append(',')
                    .append(csvCell(e.client)).append(',')
                    .append(csvCell(e.domain)).append(',')
                    .append(csvCell(e.typeName())).append(',')
                    .append(csvCell(e.status)).append(',')
                    .append(csvCell(e.upstream)).append(',')
                    .append(csvCell(DnsPacket.rcodeName(e.rcode))).append(',')
                    .append(e.ms).append(',')
                    .append(csvCell(e.rule)).append(',')
                    .append(csvCell(e.category)).append('\n');
        }
        return csv.toString();
    }

    private void sendLogCsv(String csv) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/csv");
        send.putExtra(Intent.EXTRA_SUBJECT, "Hole Shield query log");
        send.putExtra(Intent.EXTRA_TEXT, csv);
        try {
            startActivity(Intent.createChooser(send, "Export query log"));
        } catch (Exception e) {
            Ui.toast(this, "No app can receive the export on this device");
        }
    }

    private static String csvCell(String value) {
        String s = value == null ? "" : value;
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private void copyText(String label, String value) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, value));
            Ui.toast(this, label + " copied");
        } catch (Exception e) {
            Ui.toast(this, "Could not copy");
        }
    }

    private LinearLayout settingsScreen() {
        LinearLayout col = Ui.column(this);
        add(col, subHeader("Settings", isTv
                ? "D-pad: up/down moves, OK changes"
                : "Tap a row to change it"), 0);

        col.addView(section("PROTECTION"));
        LinearLayout p = Ui.column(this);
        p.addView(settingRowToggle("Protection", "DNS filtering for every app on this device",
                DnsVpnService.running, () -> {
                    toggleProtection();
                    show(Screen.SETTINGS);
                }), rowLp(0));
        p.addView(settingRowToggle("Start at boot", "Resume after the device restarts",
                prefs.startOnBoot, () -> {
                    prefs.startOnBoot = !prefs.startOnBoot;
                    prefs.save(this);
                    show(Screen.SETTINGS);
                }), rowLp(1));
        p.addView(settingRowToggle("Gravity blocking", "Apply downloaded lists and custom rules on this device",
                prefs.localBlocking, () -> {
                    prefs.localBlocking = !prefs.localBlocking;
                    prefs.save(this);
                    reloadService();
                    show(Screen.SETTINGS);
                }), rowLp(2));
        p.addView(settingRowToggle("Force all DNS through the filter",
                "Capture hard-coded public resolvers (recommended)",
                prefs.forceDns, () -> {
                    prefs.forceDns = !prefs.forceDns;
                    prefs.save(this);
                    restartIfRunning();
                    show(Screen.SETTINGS);
                }), rowLp(3));
        add(col, p, 8);

        col.addView(section("BLOCKING HOURS"));
        LinearLayout hours = Ui.column(this);
        hours.addView(settingRowToggle("Scheduled blocking", "Only block inside the window below",
                prefs.scheduleEnabled, () -> {
                    prefs.scheduleEnabled = !prefs.scheduleEnabled;
                    prefs.save(this);
                    reloadService();
                    show(Screen.SETTINGS);
                }), rowLp(0));
        hours.addView(settingRow("Blocking starts", "24-hour time, for example 20:00",
                Prefs.timeLabel(prefs.scheduleStart), () -> edit("Blocking starts",
                        Prefs.timeLabel(prefs.scheduleStart), false, "HH:MM", value -> {
                            int minute = Prefs.parseTime(value);
                            if (minute < 0) {
                                Ui.toast(this, "Use HH:MM, for example 20:00");
                                return;
                            }
                            prefs.scheduleStart = minute;
                            prefs.save(this);
                            reloadService();
                            show(Screen.SETTINGS);
                        })), rowLp(1));
        hours.addView(settingRow("Blocking ends", "Overnight windows are supported",
                Prefs.timeLabel(prefs.scheduleEnd), () -> edit("Blocking ends",
                        Prefs.timeLabel(prefs.scheduleEnd), false, "HH:MM", value -> {
                            int minute = Prefs.parseTime(value);
                            if (minute < 0) {
                                Ui.toast(this, "Use HH:MM, for example 07:00");
                                return;
                            }
                            prefs.scheduleEnd = minute;
                            prefs.save(this);
                            reloadService();
                            show(Screen.SETTINGS);
                        })), rowLp(2));
        add(col, hours, 8);

        col.addView(section("BUILT-IN FILTER"));
        LinearLayout ph = Ui.column(this);
        ph.addView(settingRowToggle("Web dashboard", "Serve the dashboard and API on the LAN",
                prefs.webEnabled, () -> {
                    if (prefs.webEnabled) {
                        prefs.webEnabled = false;
                        prefs.save(this);
                        restartIfRunning();
                        show(Screen.SETTINGS);
                    } else {
                        confirmExposure("Expose the dashboard?",
                                "Any device on your network will be able to open the "
                                        + "dashboard and API. Set a web password first if "
                                        + "you do not want that.", () -> {
                                            prefs.webEnabled = true;
                                            prefs.save(this);
                                            restartIfRunning();
                                            show(Screen.SETTINGS);
                                        });
                    }
                }), rowLp(0));
        ph.addView(settingRow("Network & sharing",
                "Copy the dashboard and DNS addresses",
                "Details", () -> show(Screen.NETWORK)), rowLp(1));
        ph.addView(settingRow("Web dashboard port", "Default 8080; port 80 is privileged",
                String.valueOf(prefs.webPort), () -> edit("Web dashboard port",
                        String.valueOf(prefs.webPort), false, value -> {
                            int port = parsePort(value, -1);
                            if (port < 0) {
                                Ui.toast(this, "Port must be 1–65535");
                                return;
                            }
                            prefs.webPort = port;
                            prefs.save(this);
                            restartIfRunning();
                            show(Screen.SETTINGS);
                        })), rowLp(2));
        ph.addView(settingRow("Web username", "Optional; requires a web password",
                prefs.webUsername == null || prefs.webUsername.isEmpty()
                        ? "not set" : prefs.webUsername,
                () -> edit("Web username",
                        prefs.webUsername == null ? "" : prefs.webUsername,
                        false, "Leave empty for password-only login", value -> {
                    String user = value.trim();
                    if (user.length() > 64 || user.indexOf(':') >= 0
                            || user.indexOf(' ') >= 0 || user.indexOf('\t') >= 0) {
                        Ui.toast(this, "Use up to 64 characters; no spaces or ':'");
                        return;
                    }
                    prefs.webUsername = user;
                    prefs.save(this);
                    Ui.toast(this, user.isEmpty() ? "Web username cleared"
                            : "Web username saved");
                    show(Screen.SETTINGS);
                })), rowLp(3));
        ph.addView(settingRow("Web password", "PBKDF2 hash; username + password when set",
                prefs.hasWebPassword() ? "set" : "not set",
                () -> edit("Web password", "", true,
                        "Leave empty to clear the web login", value -> {
                    prefs.setWebPassword(value);
                    prefs.save(this);
                    Ui.toast(this, value.isEmpty() ? "Web login cleared"
                            : "Web password saved");
                    show(Screen.SETTINGS);
                })), rowLp(4));
        ph.addView(settingRow("Log out all web sessions", "Invalidate every browser session",
                "", () -> {
                    prefs.logoutAllWebSessions();
                    prefs.save(this);
                    Ui.toast(this, "All web sessions will be signed out");
                    show(Screen.SETTINGS);
                }), rowLp(5));
        ph.addView(settingRowToggle("LAN DNS server", "UDP and TCP listener for other devices",
                prefs.lanDns, () -> {
                    if (prefs.lanDns) {
                        prefs.lanDns = false;
                        prefs.save(this);
                        restartIfRunning();
                        show(Screen.SETTINGS);
                    } else {
                        confirmExposure("Expose LAN DNS?",
                                "Other devices on your network will be able to use this "
                                        + "device as a DNS server on the high port. Android "
                                        + "does not allow port 53 without root.", () -> {
                                            prefs.lanDns = true;
                                            prefs.save(this);
                                            restartIfRunning();
                                            show(Screen.SETTINGS);
                                        });
                    }
                }), rowLp(6));
        ph.addView(settingRow("LAN DNS port", "5354 by default; port 53 needs root",
                String.valueOf(prefs.lanDnsPort), () -> edit("LAN DNS port",
                        String.valueOf(prefs.lanDnsPort), false, value -> {
                            int port = parsePort(value, -1);
                            if (port < 0) {
                                Ui.toast(this, "Port must be 1–65535");
                                return;
                            }
                            prefs.lanDnsPort = port;
                            prefs.save(this);
                            restartIfRunning();
                            show(Screen.SETTINGS);
                        })), rowLp(7));
        ph.addView(settingRow("Blocking", "Open the server screen to pause or resume",
                prefs.blockingActive() ? "On" : "Paused", () -> show(Screen.SERVER)),
                rowLp(8));
        add(col, ph, 8);

        col.addView(section("UPSTREAM"));
        LinearLayout up = Ui.column(this);
        up.addView(settingRow("Fallback DNS", "Used for allowed and cache-miss lookups",
                fallbackLabel(), () -> chooseOption("Fallback DNS",
                        "Used for allowed and cache-miss lookups",
                        new String[]{"Encrypted (DoH)", "DNS-over-TLS (DoT)",
                                "Plain DNS", "Off"},
                        fallbackIndex(), this::setFallback)), rowLp(0));
        up.addView(settingRow("Encrypted DNS server", "DoH endpoint for the fallback",
                Prefs.hostOf(prefs.dohUrl), this::chooseDoh), rowLp(1));
        up.addView(settingRow("DNS-over-TLS server", "Hostname used when DoT is selected",
                prefs.dotHost, this::chooseDot), rowLp(2));
        up.addView(settingRow("Blocked response", "What clients receive for a blocked name",
                blockedResponseLabel(), () -> chooseOption("Blocked response",
                        "What clients receive for a blocked name",
                        new String[]{"0.0.0.0", "NXDOMAIN", "NODATA"},
                        blockedResponseIndex(), this::setBlockedResponse)), rowLp(3));
        add(col, up, 8);

        col.addView(section("GRAVITY"));
        LinearLayout bl = Ui.column(this);
        bl.addView(settingRow("Update gravity now", "Download every enabled list and reload",
                Blocklist.isUpdating() ? "working" : Ui.ago(prefs.lastUpdate),
                this::updateBlocklist), rowLp(0));
        bl.addView(settingRow("Blocklist sources", "One hosts/adblock URL per line",
                listUrlCount(prefs.blocklistUrls) + " lists", this::editListUrls), rowLp(1));
        bl.addView(gravityCapRow(), rowLp(2));
        bl.addView(settingRow("Test protection", "Resolve a known ad domain through the VPN",
                "Run", this::testProtection), rowLp(3));
        add(col, bl, 8);

        col.addView(section("APPEARANCE"));
        LinearLayout appearance = Ui.column(this);
        appearance.addView(settingRow("Theme",
                "Follow the device, or force dark or light",
                themeLabel(), () -> chooseOption("Theme",
                        "Choose the app appearance",
                        new String[]{"System", "Dark", "Light"},
                        themeIndex(), this::setThemeMode)), rowLp(0));
        appearance.addView(settingRow("Accent color", "Buttons, charts and selected controls",
                AccentPalette.fromId(prefs.accent) == AccentPalette.DEFAULT ? "Default" : prefs.accent,
                this::chooseAccent), rowLp(1));
        add(col, appearance, 8);

        col.addView(section("SYSTEM"));
        LinearLayout sys = Ui.column(this);
        sys.addView(settingRow("Restart protection", "Apply network changes",
                "Restart", () -> {
                    restartIfRunning();
                    Ui.toast(this, DnsVpnService.running ? "Restarting…" : "Protection is off");
                }), rowLp(0));
        int sysRow = 1;
        if (isTv) {
            sys.addView(settingRow("TV safe area",
                    "Increase this if your TV crops the outer edges",
                    prefs.tvSafeArea <= 0 ? "Off" : prefs.tvSafeArea + "%",
                    () -> chooseOption("TV safe area",
                            "Inset content if your TV crops the edges",
                            new String[]{"Off", "5%", "10%", "12%", "15%"},
                            safeAreaIndex(), this::setSafeArea)), rowLp(sysRow++));
        }
        sys.addView(settingRow("Back up settings", "Settings, rules, lists and query log as JSON",
                "Export", this::startBackup), rowLp(sysRow++));
        sys.addView(settingRow("Restore settings", "Replace settings and merge query history from a backup",
                "Import", this::startRestore), rowLp(sysRow));
        add(col, sys, 8);

        TextView foot = Ui.text(this, "Changing the web/LAN ports, upstream or capture "
                + "settings restarts the VPN automatically. Port 53 on the LAN needs root; "
                + "the LAN DNS listener uses the high port shown on the server screen.",
                12, Ui.FAINT, false);
        add(col, foot, 18);

        // Keep the last focused card clear of the screen edge on TVs.
        col.addView(Ui.spacer(this, isTv ? 20 : 14));

        initialFocus = p.getChildAt(0);
        return col;
    }

    private void chooseOption(String title, String subtitle, String[] labels,
                              int selected, Consumer<Integer> done) {
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, isTv ? 34 : 26);
        box.setPadding(pad, Ui.dp(this, isTv ? 24 : 20),
                pad, Ui.dp(this, isTv ? 22 : 16));
        box.setMinimumWidth(Ui.dp(this, isTv ? 540 : 340));

        AlertDialog dialog = Ui.builder(this).setView(box).create();

        LinearLayout header = Ui.row(this);
        ShieldView icon = new ShieldView(this);
        icon.setOn(true);
        icon.setLayoutParams(Ui.lp(Ui.dp(this, 32), Ui.dp(this, 32)));
        header.addView(icon);
        LinearLayout titles = Ui.column(this);
        titles.addView(Ui.text(this, title, isTv ? 20 : 18, Ui.TEXT, true));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, isTv ? 12 : 11.5f, Ui.DIM, false);
            sub.setLineSpacing(Ui.dp(this, 2), 1f);
            titles.addView(sub, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 3), 0, 0));
        }
        header.addView(titles, Ui.margins(Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                Ui.dp(this, 12), 0, 0, 0));
        TextView close = Ui.text(this, "×", isTv ? 22 : 20, Ui.DIM, false);
        close.setGravity(Gravity.CENTER);
        close.setFocusable(true);
        close.setClickable(true);
        close.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 4), Ui.dp(this, 4));
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close);
        box.addView(header);

        View divider = new View(this);
        divider.setBackgroundColor(Ui.withAlpha(Ui.OUTLINE_VARIANT, 0x99));
        box.addView(divider, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 1)), 0, Ui.dp(this, 14), 0, Ui.dp(this, 8)));

        LinearLayout first = null;
        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            boolean isSelected = i == selected;
            LinearLayout row = Ui.focusableCard(this, 14);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setSelected(isSelected);
            row.setBackground(optionBg(isSelected));
            TextView mark = Ui.text(this, isSelected ? "●" : "○",
                    isTv ? 16 : 15, isSelected ? Ui.ON_PRIMARY_CONTAINER : Ui.DIM, false);
            row.addView(mark);
            TextView label = Ui.text(this, labels[i], isTv ? 15 : 14,
                    isSelected ? Ui.ON_PRIMARY_CONTAINER : Ui.TEXT, false);
            row.addView(label, Ui.margins(Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    Ui.dp(this, 10), 0, 0, 0));
            row.setContentDescription(labels[i] + (isSelected ? " selected" : ""));
            row.setOnClickListener(v -> {
                dialog.dismiss();
                done.accept(which);
            });
            box.addView(row, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0,
                    i == 0 ? 0 : Ui.dp(this, 5), 0, 0));
            if (i == 0) first = row;
        }

        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.END);
        TextView cancel = Ui.button(this, "Cancel", false);
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);
        box.addView(actions, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 14), 0, 0));

        final LinearLayout focusFirst = first;
        dialog.setOnShowListener(d -> {
            if (focusFirst != null) focusFirst.requestFocus();
        });
        dialog.show();
        Ui.tintDialog(dialog);
    }

    private StateListDrawable optionBg(boolean selected) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused},
                Ui.rounded(this, Ui.SURFACE_CONTAINER_HIGH, 14, 2,
                        Ui.withAlpha(Ui.PRIMARY, 0xCC)));
        if (selected) {
            s.addState(new int[]{android.R.attr.state_selected},
                    Ui.rounded(this, Ui.PRIMARY_CONTAINER, 14, 1,
                            Ui.withAlpha(Ui.PRIMARY, 0x66)));
        }
        s.addState(new int[]{}, Ui.rounded(this, Ui.SURFACE_CONTAINER, 14, 1, Ui.STROKE));
        return s;
    }

    private int fallbackIndex() {
        if ("doh".equals(prefs.fallback)) return 0;
        if ("dot".equals(prefs.fallback)) return 1;
        if ("plain".equals(prefs.fallback)) return 2;
        return 3;
    }

    private void setFallback(int which) {
        if (which == 0) prefs.fallback = "doh";
        else if (which == 1) prefs.fallback = "dot";
        else if (which == 2) prefs.fallback = "plain";
        else prefs.fallback = "none";
        prefs.save(this);
        restartIfRunning();
        show(Screen.SETTINGS);
    }

    private int blockedResponseIndex() {
        if ("nxdomain".equals(prefs.blockedResponse)) return 1;
        if ("nodata".equals(prefs.blockedResponse)) return 2;
        return 0;
    }

    private void setBlockedResponse(int which) {
        prefs.blockedResponse = which == 1 ? "nxdomain" : which == 2 ? "nodata" : "zero";
        prefs.save(this);
        reloadService();
        show(Screen.SETTINGS);
    }

    private int safeAreaIndex() {
        for (int i = 0; i < TV_SAFE_VALUES.length; i++) {
            if (TV_SAFE_VALUES[i] == prefs.tvSafeArea) return i;
        }
        return 0;
    }

    private void setSafeArea(int which) {
        int value = TV_SAFE_VALUES[Math.max(0, Math.min(TV_SAFE_VALUES.length - 1, which))];
        prefs.tvSafeArea = value;
        prefs.save(this);
        setContentView(createShell());
        show(Screen.SETTINGS);
        Ui.toast(this, value <= 0 ? "TV safe area off" : "TV safe area " + value + "%");
    }

    private String updateChannelLabel() {
        if ("beta".equals(prefs.updateChannel)) return "Beta";
        if ("off".equals(prefs.updateChannel)) return "Off";
        return "Stable";
    }

    private int updateChannelIndex() {
        if ("beta".equals(prefs.updateChannel)) return 1;
        if ("off".equals(prefs.updateChannel)) return 2;
        return 0;
    }

    private void setUpdateChannel(int which) {
        prefs.updateChannel = which == 1 ? "beta" : which == 2 ? "off" : "stable";
        prefs.save(this);
        show(Screen.ABOUT);
    }

    private String lastUpdateCheckLabel() {
        return prefs.lastUpdateCheck > 0
                ? "checked " + Ui.ago(prefs.lastUpdateCheck) : "Check now";
    }

    private void onUpdateStateChanged() {
        if (screen != Screen.ABOUT) return;
        if (UpdateEngine.phase() == UpdateEngine.Phase.DOWNLOADING) {
            updateUpdateLive();
        } else {
            show(Screen.ABOUT);
        }
    }

    private LinearLayout aboutScreen() {
        LinearLayout col = Ui.column(this);

        // A centered hero, then the update controls, matching the desktop pane.
        LinearLayout hero = Ui.column(this);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setBackground(Ui.rounded(this, Ui.CARD, isTv ? 28 : 22, 1, Ui.STROKE));
        int heroPad = Ui.dp(this, isTv ? 30 : 22);
        hero.setPadding(heroPad, Ui.dp(this, isTv ? 26 : 22),
                heroPad, Ui.dp(this, isTv ? 24 : 20));
        ImageView appIcon = new ImageView(this);
        appIcon.setImageResource(R.drawable.ic_launcher);
        int iconSize = Ui.dp(this, isTv ? 84 : 68);
        hero.addView(appIcon, new LinearLayout.LayoutParams(iconSize, iconSize));
        TextView appName = Ui.text(this, isTv ? "Hole Shield TV" : "Hole Shield",
                isTv ? 24 : 20, Ui.TEXT, true);
        hero.addView(appName, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 14), 0, 0));
        hero.addView(Ui.text(this, "Version " + Device.versionName(this),
                isTv ? 13 : 12, Ui.FAINT, false),
                Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 3), 0, 0));
        TextView blurb = Ui.text(this, "Local DNS filtering that blocks ads, trackers "
                + "and malware for every device on your network.",
                isTv ? 13 : 12, Ui.DIM, false);
        blurb.setGravity(Gravity.CENTER);
        blurb.setMaxWidth(Ui.dp(this, isTv ? 620 : 420));
        blurb.setLineSpacing(Ui.dp(this, 2), 1f);
        hero.addView(blurb, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 12), 0, 0));

        LinearLayout links = Ui.row(this);
        links.setGravity(Gravity.CENTER);
        TextView releaseNotes = Ui.button(this, "Release notes", false);
        releaseNotes.setOnClickListener(v -> openSite(
                "https://dinosnore1.github.io/holeshield/"));
        links.addView(releaseNotes);
        TextView privacy = Ui.button(this, "Privacy", false);
        privacy.setOnClickListener(v -> openSite(
                "https://dinosnore1.github.io/holeshield/privacy.html"));
        links.addView(privacy, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
        hero.addView(links, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 16), 0, 0));

        hero.addView(Ui.text(this, "© 2026 Dino · Free and open source",
                isTv ? 11.5f : 11, Ui.FAINT, false),
                Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 16), 0, 0));
        add(col, hero, 0);

        add(col, updatesCard(), isTv ? 18 : 14);

        // Kept separate so the Updates card stays about state and actions.
        LinearLayout channel = card(isTv ? 24 : 18);
        channel.addView(settingRow("Update channel", "Stable, beta or off",
                updateChannelLabel(), () -> chooseOption("Update channel",
                        "Choose which releases to check",
                        new String[]{"Stable", "Beta", "Off"},
                        updateChannelIndex(), this::setUpdateChannel)));
        add(col, channel, isTv ? 16 : 12);

        add(col, Ui.text(this, "Downloads come from the Hole Shield release manifest. "
                + "Each file is checked against its published SHA-256 before Android "
                + "asks you to confirm the install. Protection restarts after an update.",
                isTv ? 13 : 11.5f, Ui.FAINT, false), 14);

        col.addView(Ui.spacer(this, isTv ? 20 : 14));
        initialFocus = updateCheck;
        updateUpdateLive();
        return col;
    }

    private LinearLayout updatesCard() {
        LinearLayout card = card(isTv ? 28 : 20);
        updateCard = card;

        LinearLayout heading = Ui.row(this);
        heading.addView(Ui.text(this, "Updates", isTv ? 20 : 17, Ui.TEXT, true),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        updateCheck = Ui.button(this, "Check now", false);
        updateCheck.setTag("update-check");
        updateCheck.setMinWidth(0);
        updateCheck.setSingleLine(true);
        updateCheck.setCompoundDrawablePadding(Ui.dp(this, 8));
        updateCheck.setOnClickListener(v -> updatePrimaryAction());
        updateSpinner = new Ui.SpinnerDrawable(this, Ui.PRIMARY);
        heading.addView(updateCheck);
        card.addView(heading);

        updateSub = Ui.text(this, "", isTv ? 12.5f : 11.5f, Ui.FAINT, false);
        updateSub.setLineSpacing(Ui.dp(this, 2), 1f);
        card.addView(updateSub, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 6), 0, 0));

        // Only shows the download bar, release notes or an explanation.
        updateExtra = Ui.column(this);
        updateExtra.setVisibility(View.GONE);
        updateBar = progressTrack();
        updateExtra.addView(updateBar, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 8)), 0, Ui.dp(this, 14), 0, 0));
        updateNotes = Ui.text(this, "", isTv ? 13 : 12, Ui.DIM, false);
        updateNotes.setLineSpacing(Ui.dp(this, 3), 1f);
        updateExtra.addView(updateNotes, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 12), 0, 0));
        updateMessage = Ui.text(this, "", isTv ? 13 : 12, Ui.DIM, false);
        updateMessage.setLineSpacing(Ui.dp(this, 3), 1f);
        updateExtra.addView(updateMessage, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        card.addView(updateExtra);
        return card;
    }

    private LinearLayout progressTrack() {
        LinearLayout track = Ui.row(this);
        track.setBackground(Ui.rounded(this, Ui.SURFACE_CONTAINER_HIGHEST, 99));
        updateFill = new View(this);
        updateFill.setBackground(Ui.rounded(this, Ui.GREEN, 99));
        track.addView(updateFill, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        updateRest = new View(this);
        track.addView(updateRest, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return track;
    }

    private boolean updateBusy() {
        switch (UpdateEngine.phase()) {
            case CHECKING:
            case DOWNLOADING:
            case VERIFYING:
            case READY:
            case INSTALLING:
                return true;
            default:
                return false;
        }
    }

    private void updateUpdateLive() {
        if (updateCheck == null) return;
        UpdateEngine.Phase phase = UpdateEngine.phase();
        UpdateChecker.Release release = UpdateEngine.release();
        boolean newer = release != null
                && UpdateChecker.isNewer(release, Device.versionCode(this));
        boolean busy = updateBusy();

        String label;
        int icon = R.drawable.ic_refresh;
        int iconColor = Ui.PRIMARY;
        boolean spinning = false;
        switch (phase) {
            case CHECKING:
                label = "Checking…";
                spinning = true;
                break;
            case CURRENT:
                label = "Up to date";
                icon = R.drawable.ic_check;
                iconColor = Ui.GREEN;
                break;
            case AVAILABLE:
                label = "Download and install";
                icon = R.drawable.ic_download;
                break;
            case DOWNLOADING:
                label = "Downloading…";
                spinning = true;
                break;
            case VERIFYING:
                label = "Verifying…";
                spinning = true;
                break;
            case READY:
            case INSTALLING:
                label = "Installing…";
                spinning = true;
                break;
            case NEEDS_PERMISSION:
                label = "Allow installs";
                icon = R.drawable.ic_alert;
                iconColor = Ui.AMBER;
                break;
            case INSTALLED:
                label = "Up to date";
                icon = R.drawable.ic_check;
                iconColor = Ui.GREEN;
                break;
            case OFF:
                label = "Updates are off";
                icon = R.drawable.ic_info;
                iconColor = Ui.DIM;
                break;
            case FAILED:
                label = newer ? "Try again" : "Retry check";
                icon = R.drawable.ic_alert;
                iconColor = Ui.RED;
                break;
            default:
                label = "Check now";
                break;
        }
        updateCheck.setText(label);
        if (spinning) {
            updateCheck.setCompoundDrawablesWithIntrinsicBounds(updateSpinner,
                    null, null, null);
            updateSpinner.start();
        } else {
            updateSpinner.stop();
            updateCheck.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
            updateCheck.setCompoundDrawableTintList(ColorStateList.valueOf(iconColor));
        }
        // Keep the button focusable on TV while work is in flight; only the
        // action is paused, otherwise the remote focus would fall back to nav.
        updateCheck.setClickable(!busy);
        updateCheck.setAlpha(busy ? 0.72f : 1f);
        updateCheck.setContentDescription(label + (UpdateEngine.message().isEmpty()
                ? "" : ". " + UpdateEngine.message()));

        long checkedAt = Prefs.load(this).lastUpdateCheck;
        updateSub.setText("Downloads are verified against the published SHA-256"
                + (checkedAt > 0 ? " · Last checked " + Ui.ago(checkedAt) : ""));

        boolean downloading = phase == UpdateEngine.Phase.DOWNLOADING;
        updateBar.setVisibility(downloading ? View.VISIBLE : View.GONE);
        if (downloading) {
            float fraction = UpdateEngine.total() > 0
                    ? Math.min(1f, (float) UpdateEngine.done() / UpdateEngine.total()) : 0f;
            LinearLayout.LayoutParams fill =
                    (LinearLayout.LayoutParams) updateFill.getLayoutParams();
            LinearLayout.LayoutParams rest =
                    (LinearLayout.LayoutParams) updateRest.getLayoutParams();
            fill.weight = fraction;
            rest.weight = 1f - fraction;
            updateFill.setLayoutParams(fill);
            updateRest.setLayoutParams(rest);
        }

        boolean notesVisible = release != null && release.notes != null
                && !release.notes.isEmpty()
                && (phase == UpdateEngine.Phase.AVAILABLE
                        || phase == UpdateEngine.Phase.DOWNLOADING
                        || phase == UpdateEngine.Phase.VERIFYING
                        || phase == UpdateEngine.Phase.READY
                        || phase == UpdateEngine.Phase.NEEDS_PERMISSION
                        || phase == UpdateEngine.Phase.INSTALLING);
        updateNotes.setVisibility(notesVisible ? View.VISIBLE : View.GONE);
        if (notesVisible) {
            updateNotes.setText("What's new\n" + release.notes);
        }

        boolean messageVisible = phase == UpdateEngine.Phase.FAILED
                || phase == UpdateEngine.Phase.OFF
                || phase == UpdateEngine.Phase.NEEDS_PERMISSION
                || phase == UpdateEngine.Phase.INSTALLED;
        updateMessage.setVisibility(messageVisible ? View.VISIBLE : View.GONE);
        if (messageVisible) {
            updateMessage.setText(UpdateEngine.message());
        }
        updateExtra.setVisibility(downloading || notesVisible || messageVisible
                ? View.VISIBLE : View.GONE);
    }

    private void updatePrimaryAction() {
        UpdateEngine.Phase phase = UpdateEngine.phase();
        if (phase == UpdateEngine.Phase.NEEDS_PERMISSION) {
            try {
                startActivity(UpdateEngine.permissionIntent(this));
            } catch (Exception e) {
                Ui.toast(this, "Open Settings and allow installs for Hole Shield");
            }
            return;
        }
        if (updateBusy()) return;
        UpdateChecker.Release release = UpdateEngine.release();
        boolean newer = release != null && UpdateChecker.isNewer(release, Device.versionCode(this));
        if (phase == UpdateEngine.Phase.AVAILABLE || (phase == UpdateEngine.Phase.FAILED && newer)) {
            UpdateEngine.install(this);
        } else {
            UpdateEngine.check(this);
        }
    }

    private String themeLabel() {
        if ("dark".equals(prefs.theme)) return "Dark";
        if ("light".equals(prefs.theme)) return "Light";
        return "System";
    }

    private int themeIndex() {
        if ("dark".equals(prefs.theme)) return 1;
        if ("light".equals(prefs.theme)) return 2;
        return 0;
    }

    private void setThemeMode(int which) {
        prefs.theme = which == 1 ? "dark" : which == 2 ? "light" : "system";
        applyAppearance();
    }

    private void chooseAccent() {
        AccentPicker.show(this, AccentPalette.fromId(prefs.accent), id -> {
            prefs.accent = id;
            applyAppearance();
        });
    }

    private void applyAppearance() {
        prefs.save(this);
        Ui.init(prefs.darkTheme(this), prefs.accent);
        getWindow().setBackgroundDrawable(new ColorDrawable(Ui.BG));
        setContentView(createShell());
        show(Screen.SETTINGS);
        immersive();
    }

    private void chooseDoh() {
        String[] labels = {"Cloudflare", "Google", "Quad9", "Custom…"};
        String[] urls = {
                "https://cloudflare-dns.com/dns-query",
                "https://dns.google/dns-query",
                "https://dns.quad9.net/dns-query"
        };
        int selected = 3;
        for (int i = 0; i < urls.length; i++) {
            if (urls[i].equals(prefs.dohUrl)) selected = i;
        }
        chooseOption("Encrypted DNS server", "DoH endpoint used by the fallback",
                labels, selected, which -> {
            if (which == 3) edit("Encrypted DNS URL", prefs.dohUrl, false, this::applyDoh);
            else applyDoh(urls[which]);
        });
    }

    private void applyDoh(String value) {
        if (!validUrl(value, false)) {
            Ui.toast(this, "Use an https:// DoH URL");
            return;
        }
        prefs.dohUrl = value;
        prefs.save(this);
        restartIfRunning();
        show(Screen.SETTINGS);
    }

    private void chooseDot() {
        String[] labels = {"Cloudflare", "Google", "Quad9", "Custom…"};
        String[] hosts = {"one.one.one.one", "dns.google", "dns.quad9.net"};
        int selected = 3;
        for (int i = 0; i < hosts.length; i++) {
            if (hosts[i].equals(prefs.dotHost)) selected = i;
        }
        chooseOption("DNS-over-TLS server", "Hostname used when DoT is selected",
                labels, selected, which -> {
            if (which == 3) edit("DNS-over-TLS host", prefs.dotHost, false,
                    "one.one.one.one", this::applyDot);
            else applyDot(hosts[which]);
        });
    }

    private void applyDot(String value) {
        if (value.isEmpty() || value.contains(" ") || value.contains("/")) {
            Ui.toast(this, "Use a DNS hostname such as one.one.one.one");
            return;
        }
        prefs.dotHost = value;
        prefs.save(this);
        restartIfRunning();
        show(Screen.SETTINGS);
    }

    private LinearLayout section(String title) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, isTv ? 20 : 14), 0, Ui.dp(this, isTv ? 8 : 6));
        View bar = new View(this);
        bar.setBackground(Ui.rounded(this, Ui.PRIMARY, 99));
        bar.setLayoutParams(Ui.lp(Ui.dp(this, 3), Ui.dp(this, 12)));
        row.addView(bar);
        TextView t = Ui.caption(this, title);
        t.setTextSize(11);
        row.addView(t, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 8), 0, 0, 0));
        return row;
    }

    private LinearLayout settingRow(String title, String subtitle, String value, Runnable action) {
        LinearLayout r = Ui.focusableCard(this, isTv ? 20 : 18);
        r.setTag(title);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout text = Ui.column(this);
        TextView t = Ui.text(this, title, isTv ? 16 : 15, Ui.TEXT, true);
        text.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = Ui.text(this, subtitle, isTv ? 11.5f : 11, Ui.FAINT, false);
            text.addView(s, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 3), 0, 0));
        }
        r.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.text(this, value, isTv ? 13 : 12.5f, Ui.GREEN, true);
            v.setSingleLine(true);
            v.setMaxWidth(Ui.dp(this, isTv ? 360 : 200));
            r.addView(v, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, isTv ? 16 : 10), 0, 0, 0));
        }
        TextView arrow = Ui.text(this, "›", isTv ? 22 : 20, Ui.FAINT, false);
        r.addView(arrow, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, isTv ? 10 : 6), 0, 0, 0));
        r.setOnClickListener(v -> action.run());
        return r;
    }

    private LinearLayout settingRowToggle(String title, String subtitle,
                                           boolean checked, Runnable action) {
        LinearLayout r = Ui.focusableCard(this, isTv ? 20 : 18);
        r.setTag(title);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout text = Ui.column(this);
        TextView t = Ui.text(this, title, isTv ? 16 : 15, Ui.TEXT, true);
        text.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = Ui.text(this, subtitle, isTv ? 11.5f : 11, Ui.FAINT, false);
            text.addView(s, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 3), 0, 0));
        }
        r.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        SwitchView toggle = new SwitchView(this);
        toggle.setCheckedImmediate(checked);
        r.addView(toggle, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, isTv ? 16 : 10), 0, 0, 0));
        r.setOnClickListener(v -> action.run());
        return r;
    }

    private LinearLayout.LayoutParams rowLp(int index) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, index == 0 ? 0 : isTv ? 4 : 3);
        return lp;
    }

    private LinearLayout subHeader(String title, String subtitle) {
        LinearLayout head = Ui.row(this);
        LinearLayout text = Ui.column(this);
        TextView t = Ui.text(this, title, isTv ? 28 : 24, Ui.TEXT, true);
        text.addView(t);
        text.addView(Ui.text(this, subtitle, isTv ? 12 : 11.5f, Ui.FAINT, false));
        head.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return head;
    }

    // ------------------------------------------------------------------ actions

    private void toggleProtection() {
        prefs = Prefs.load(this);
        if (DnsVpnService.starting) {
            Ui.toast(this, "The VPN is already starting");
            return;
        }
        if (DnsVpnService.running) {
            prefs.protectionWanted = false;
            prefs.save(this);
            // stopService() cannot stop a VpnService while the system holds
            // its BIND_VPN_SERVICE binding, so ask the service to close the
            // tunnel itself.
            Intent stop = new Intent(this, DnsVpnService.class);
            stop.setAction(DnsVpnService.ACTION_STOP);
            startService(stop);
            handler.postDelayed(this::updateLive, 400);
        } else {
            // Show the disclosure before every system VPN consent request,
            // even if the user accepted it in an earlier session but later
            // revoked Android's VPN permission.
            if (!prefs.vpnDisclosureAccepted || VpnService.prepare(this) != null) {
                showVpnDisclosure();
                return;
            }
            prefs.protectionWanted = true;
            prefs.save(this);
            startProtection(true);
            handler.postDelayed(this::updateLive, 600);
        }
    }

    private void showVpnDisclosure() {
        Ui.builder(this)
                .setTitle("VPN disclosure")
                .setMessage("Hole Shield uses Android's VpnService to run a local, "
                        + "DNS-only VPN on this device. It does not connect to a remote "
                        + "server and does not route your browsing, video or app traffic."
                        + "\n\nDNS queries are checked on this device against downloaded "
                        + "blocklists. A local query log (domain, time and client) is kept "
                        + "on this device for the dashboard and statistics and is never "
                        + "uploaded. If you enable LAN DNS or the web dashboard, other "
                        + "devices on your network can query this device."
                        + "\n\nYou can turn protection off at any time. Tap Agree to "
                        + "continue to Android's VPN permission prompt.")
                .setPositiveButton("Agree and continue", (d, w) -> {
                    prefs = Prefs.load(this);
                    prefs.vpnDisclosureAccepted = true;
                    prefs.protectionWanted = true;
                    prefs.save(this);
                    startProtection(true);
                })
                .setNegativeButton("Cancel", (d, w) -> {
                    prefs = Prefs.load(this);
                    prefs.protectionWanted = false;
                    prefs.save(this);
                })
                .show();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIFICATION);
        }
    }

    private void startProtection(boolean ask) {
        Intent prepare = VpnService.prepare(this);
        vpnConsentNeeded = prepare != null;
        if (prepare != null) {
            if (ask) {
                startActivityForResult(prepare, REQ_VPN);
            } else {
                Ui.toast(this, "VPN permission is needed");
            }
            return;
        }
        startForegroundService(new Intent(this, DnsVpnService.class));
    }

    private void reloadService() {
        if (!DnsVpnService.running) return;
        Intent i = new Intent(this, DnsVpnService.class);
        i.setAction(DnsVpnService.ACTION_RELOAD);
        startService(i);
    }

    private void restartIfRunning() {
        if (!DnsVpnService.running) return;
        prefs.protectionWanted = true;
        prefs.save(this);
        Intent i = new Intent(this, DnsVpnService.class);
        i.setAction(DnsVpnService.ACTION_RESTART);
        startService(i);
    }

    private String fallbackLabel() {
        if ("doh".equals(prefs.fallback)) return "Encrypted (DoH)";
        if ("dot".equals(prefs.fallback)) return "DNS-over-TLS (DoT)";
        if ("plain".equals(prefs.fallback)) return "Plain DNS";
        return "Off";
    }

    private String blockedResponseLabel() {
        if ("nxdomain".equals(prefs.blockedResponse)) return "NXDOMAIN";
        if ("nodata".equals(prefs.blockedResponse)) return "NODATA";
        return "0.0.0.0";
    }

    // -------------------------------------------------------------- backup

    private void startBackup() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "holeshield-backup.json");
        startActivityForResult(intent, REQ_BACKUP_SAVE);
    }

    private void startRestore() {
        Ui.builder(this)
                .setTitle("Restore settings?")
                .setMessage("This replaces settings, custom rules, blocklist sources "
                         + "with the selected backup and merge its query history.")
                .setPositiveButton("Choose file", (d, w) -> {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/json");
                    startActivityForResult(intent, REQ_BACKUP_OPEN);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void writeBackup(Uri uri) {
        if (uri == null) return;
        io.execute(() -> {
            String message;
            boolean ok = false;
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new Exception("Could not open the file");
                JSONObject json = Backup.export(this, Prefs.load(this));
                out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
                message = "Backup saved";
                ok = true;
            } catch (Exception e) {
                message = e.getMessage() == null ? "Backup failed" : e.getMessage();
            }
            final boolean done = ok;
            final String result = message;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Ui.toast(this, result);
                if (done) show(Screen.SETTINGS);
            });
        });
    }

    private void readBackup(Uri uri) {
        if (uri == null) return;
        io.execute(() -> {
            String message;
            boolean ok = false;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new Exception("Could not open the file");
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) buffer.write(chunk, 0, n);
                JSONObject json = new JSONObject(
                        new String(buffer.toByteArray(), StandardCharsets.UTF_8));
                int restored = Backup.restore(this, json);
                message = "Restored settings and " + restored + " log entries";
                ok = true;
            } catch (Exception e) {
                message = e.getMessage() == null ? "Restore failed" : e.getMessage();
            }
            final boolean done = ok;
            final String result = message;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                prefs = Prefs.load(this);
                Blocklist.applyPrefs(prefs);
                Ui.toast(this, result);
                if (done) {
                    if (DnsVpnService.running) restartIfRunning();
                    show(Screen.HOME);
                }
            });
        });
    }

    // ------------------------------------------------------------ network screen

    private LinearLayout networkScreen() {
        LinearLayout col = Ui.column(this);
        add(col, subHeader("Network & sharing",
                "Addresses for this device on the local network"), 0);

        String web = NetInfo.dashboardUrl(this, prefs);
        String dns = NetInfo.lanDnsUrl(this, prefs);
        LinearLayout card = card(24);
        card.addView(addressRow("Web dashboard", web.isEmpty() ? "Off" : web,
                "Open the dashboard in a browser", true));
        card.addView(addressRow("LAN DNS (UDP/TCP)", dns.isEmpty() ? "Off" : dns,
                "Use this address on other devices; port 53 needs root", true));
        card.addView(addressRow("Web login", prefs.hasWebPassword()
                        ? (prefs.webUsername == null || prefs.webUsername.isEmpty()
                                ? "Password only" : "User + password")
                        : "Not set",
                prefs.hasWebPassword() ? "Login required" : "Dashboard is open on the LAN",
                false));
        card.addView(addressRow("Upstream", prefs.upstreamLabel(),
                "Used for allowed and cache-miss lookups", false));
        add(col, card, isTv ? 18 : 14);

        LinearLayout tips = card(22);
        tips.addView(Ui.caption(this, "SHARING TIPS"));
        TextView body = Ui.text(this,
                "Both listeners are off by default. Set a web password before "
                        + "enabling the dashboard. The LAN DNS port is high because "
                        + "Android does not allow unrooted apps to bind port 53; "
                        + "point other devices at the address above. Per-client rules "
                        + "can allow or block domains for one LAN client.",
                13, Ui.DIM, false);
        body.setLineSpacing(Ui.dp(this, 3), 1f);
        tips.addView(body, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 10), 0, 0));
        add(col, tips, isTv ? 18 : 14);

        LinearLayout actions = isTv ? Ui.row(this) : Ui.column(this);
        TextView settings = Ui.button(this, "Sharing settings", false);
        settings.setOnClickListener(v -> show(Screen.SETTINGS));
        TextView rules = Ui.button(this, "Per-client rules", false);
        rules.setOnClickListener(v -> show(Screen.LISTS));
        if (isTv) {
            actions.addView(settings);
            actions.addView(rules, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), Ui.dp(this, 10), 0, 0, 0));
        } else {
            actions.addView(settings, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            actions.addView(rules, Ui.margins(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 8), 0, 0));
        }
        add(col, actions, isTv ? 16 : 12);
        initialFocus = null;
        return col;
    }

    private LinearLayout addressRow(String label, String value, String note,
                                    boolean copyable) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
        LinearLayout text = Ui.column(this);
        text.addView(Ui.caption(this, label));
        TextView address = Ui.text(this, value, isTv ? 16 : 14.5f, Ui.TEXT, true);
        address.setSingleLine(false);
        text.addView(address, Ui.margins(Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 4), 0, 0));
        text.addView(Ui.text(this, note, 11, Ui.FAINT, false));
        row.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (copyable) {
            TextView copy = Ui.button(this, "Copy", false);
            copy.setOnClickListener(v -> copyText(label, value));
            row.addView(copy);
        }
        return row;
    }

    private static int parsePort(String text, int fallback) {
        try {
            int port = Integer.parseInt(text.trim());
            return port >= 1 && port <= 65535 ? port : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private boolean validUrl(String value, boolean allowHttp) {
        try {
            URL u = new URL(value.trim());
            if (allowHttp) {
                return u.getProtocol().equals("http") || u.getProtocol().equals("https");
            }
            return u.getProtocol().equals("https") && u.getHost().contains(".");
        } catch (Exception e) {
            return false;
        }
    }

    private void edit(String title, String current, boolean secret, Consumer<String> done) {
        edit(title, current, secret, null, done);
    }

    private void edit(String title, String current, boolean secret, String hint,
                      Consumer<String> done) {
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 22);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);

        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(secret ? "" : current);
        input.setSelection(input.getText().length());
        input.setTextSize(16);
        input.setInputType(secret
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT);
        input.setHint(hint != null ? hint
                : secret ? "Leave empty to keep the saved password" : current);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        Ui.styleInput(input);
        box.addView(input, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = Ui.builder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String value = input.getText().toString().trim();
                    done.accept(value);
                })
                .setNegativeButton("Cancel", null)
                .create();
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                done.accept(input.getText().toString().trim());
                dialog.dismiss();
                return true;
            }
            return false;
        });
        dialog.getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
        Ui.tintDialog(dialog);
        input.requestFocus();
    }

    private void editMultiline(String title, String current, Consumer<String> done) {
        LinearLayout box = Ui.column(this);
        int pad = Ui.dp(this, 22);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);

        EditText input = new EditText(this);
        input.setSingleLine(false);
        input.setMinLines(5);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setText(current == null ? "" : current);
        input.setTextSize(14);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHint("https://example.com/hosts");
        Ui.styleInput(input);
        box.addView(input, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 170)));

        Ui.builder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Save", (d, w) ->
                        done.accept(input.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void testProtection() {
        Ui.toast(this, "Testing…");
        io.execute(() -> {
            boolean local = Blocklist.isBlocked("doubleclick.net");
            String adResult;
            try {
                InetAddress[] addresses = InetAddress.getAllByName("doubleclick.net");
                boolean sink = false;
                StringBuilder seen = new StringBuilder();
                for (InetAddress a : addresses) {
                    if (seen.length() > 0) seen.append(", ");
                    seen.append(a.getHostAddress());
                    if (a.isAnyLocalAddress() || "0.0.0.0".equals(a.getHostAddress())
                            || "::".equals(a.getHostAddress())) {
                        sink = true;
                    }
                }
                adResult = sink ? "blocked → " + seen
                        : "resolved to " + seen + " (not blocked)";
            } catch (Exception e) {
                adResult = "could not resolve (" + e.getMessage() + ")";
            }

            String normal;
            try {
                InetAddress a = InetAddress.getByName("example.com");
                normal = "resolves to " + a.getHostAddress();
            } catch (Exception e) {
                normal = "failed (" + e.getMessage() + ")";
            }

            String message = "doubleclick.net: " + adResult
                    + "\n\nLocal list: " + (local ? "contains it" : "does not contain it")
                    + "\nProtection: " + (DnsVpnService.running ? "running" : "off")
                    + "\nexample.com: " + normal
                    + "\n\nIf protection is on and the ad domain still resolves, the upstream "
                    + "may be allowing it, or an app is using DNS-over-TLS.";
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Ui.builder(this)
                        .setTitle("Protection test")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show();
            });
        });
    }

    private void openSite(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Ui.toast(this, "No browser available");
        }
    }

    private void add(LinearLayout parent, View child, int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topMarginDp);
        parent.addView(child, lp);
    }
}
