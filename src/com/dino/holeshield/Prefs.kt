package com.dino.holeshield

import android.content.Context
import android.content.res.Configuration
import java.util.Calendar
import java.util.Locale

/**
 * One small preferences file. The VPN service and the dashboard both read it
 * fresh, so there is never a stale in-memory copy to keep in sync.
 */
class Prefs {

    companion object {
        private const val FILE = "holeshield"

        /** Maximum merged gravity domains; -1 means no limit. */
        const val DEFAULT_GRAVITY_CAP = 1510000

        @JvmStatic
        fun load(c: Context): Prefs {
            val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            val s = Prefs()
            s.protectionWanted = p.getBoolean("protectionWanted", s.protectionWanted)
            s.vpnDisclosureAccepted = p.getBoolean(
                "vpnDisclosureAccepted",
                s.vpnDisclosureAccepted,
            )
            // Existing installs already went through the disclosure; do not show
            // the new setup screen again after an upgrade.
            s.onboardingDone = p.getBoolean(
                "onboardingDone",
                p.contains("protectionWanted") || p.contains("blocklistPresetVersion"),
            )
            s.startOnBoot = p.getBoolean("startOnBoot", s.startOnBoot)
            s.tvSafeArea = p.getInt("tvSafeArea2", s.tvSafeArea)
            s.theme = p.getString("theme", s.theme)!!
            s.accent = AccentPalette.fromId(p.getString("accent", s.accent)).id
            s.updateChannel = p.getString("updateChannel", s.updateChannel)!!
            s.lastUpdateCheck = p.getLong("lastUpdateCheck", s.lastUpdateCheck)
            s.fallback = p.getString("fallback", s.fallback)!!
            s.dohUrl = p.getString("dohUrl", s.dohUrl)!!
            s.dotHost = p.getString("dotHost", s.dotHost)!!
            s.dotPort = p.getInt("dotPort", s.dotPort)
            s.localBlocking = p.getBoolean("localBlocking", s.localBlocking)
            s.blockSubdomains = p.getBoolean("blockSubdomains", s.blockSubdomains)
            s.gravityCapEnabled = p.getBoolean(
                "gravityCapEnabled",
                p.getBoolean("capEnabled", true),
            )
            s.gravityCap = p.getInt(
                "gravityCap",
                if (s.gravityCapEnabled) DEFAULT_GRAVITY_CAP else -1,
            )
            s.blockCname = p.getBoolean("blockCname", s.blockCname)
            s.forceDns = p.getBoolean("forceDns", s.forceDns)
            s.blockedResponse = p.getString("blockedResponse", s.blockedResponse)!!
            val legacyUrl = p.getString("blocklistUrl", null)
            s.blocklistUrls = p.getString(
                "blocklistUrls",
                if (legacyUrl == null || legacyUrl.trim().isEmpty()) s.blocklistUrls else legacyUrl,
            )!!
            s.blocklistPresetVersion = p.getInt("blocklistPresetVersion", 0)
            s.lastUpdate = p.getLong("lastUpdate", s.lastUpdate)
            s.adsDomains = p.getInt("adsDomains", s.adsDomains)
            s.trackerDomains = p.getInt("trackerDomains", s.trackerDomains)
            s.malwareDomains = p.getInt("malwareDomains", s.malwareDomains)
            s.adultDomains = p.getInt("adultDomains", s.adultDomains)
            s.piracyDomains = p.getInt("piracyDomains", s.piracyDomains)
            s.gamblingDomains = p.getInt("gamblingDomains", s.gamblingDomains)
            s.datingDomains = p.getInt("datingDomains", s.datingDomains)
            s.socialDomains = p.getInt("socialDomains", s.socialDomains)
            s.listHealth = p.getString("listHealth", s.listHealth)!!
            s.customBlocked = p.getString("customBlocked", s.customBlocked)!!
            s.customAllowed = p.getString("customAllowed", s.customAllowed)!!
            s.clientRules = p.getString("clientRules", s.clientRules)!!
            s.blockingEnabled = p.getBoolean("blockingEnabled", s.blockingEnabled)
            s.blockingUntil = p.getLong("blockingUntil", s.blockingUntil)
            s.scheduleEnabled = p.getBoolean("scheduleEnabled", s.scheduleEnabled)
            s.scheduleStart = p.getInt("scheduleStart", s.scheduleStart)
            s.scheduleEnd = p.getInt("scheduleEnd", s.scheduleEnd)
            s.categoryAds = p.getBoolean("categoryAds", s.categoryAds)
            s.categoryTrackers = p.getBoolean("categoryTrackers", s.categoryTrackers)
            s.categoryMalware = p.getBoolean("categoryMalware", s.categoryMalware)
            s.categoryAdult = p.getBoolean("categoryAdult", s.safeSearch)
            s.categoryPiracy = p.getBoolean("categoryPiracy", s.categoryPiracy)
            s.categoryGambling = p.getBoolean("categoryGambling", s.categoryGambling)
            s.categoryDating = p.getBoolean("categoryDating", s.categoryDating)
            s.categorySocial = p.getBoolean("categorySocial", s.categorySocial)
            s.safeSearch = p.getBoolean("safeSearch", s.safeSearch)
            // SafeSearch used to be a separate switch. It is part of the Adult
            // category now, so the two flags can never disagree.
            s.categoryAdult = s.categoryAdult || s.safeSearch
            s.safeSearch = s.categoryAdult
            s.webEnabled = p.getBoolean("webEnabled", s.webEnabled)
            s.webPort = p.getInt("webPort", s.webPort)
            s.webUsername = p.getString("webUsername", s.webUsername)!!
            s.webPasswordHash = p.getString("webPasswordHash", s.webPasswordHash)!!
            s.webSessionEpoch = p.getInt("webSessionEpoch", s.webSessionEpoch)
            s.lanDns = p.getBoolean("lanDns", s.lanDns)
            s.lanDnsPort = p.getInt("lanDnsPort", s.lanDnsPort)

            // Migrate the old plaintext password to a PBKDF2 record. The plaintext
            // value is dropped from the file on the next save.
            val legacyPassword = p.getString("webPassword", "")
            if (s.webPasswordHash.isEmpty()) {
                if (!legacyPassword.isNullOrEmpty()) {
                    s.webPasswordHash = WebAuth.hash(legacyPassword)
                    s.save(c)
                }
            }
            s.webPassword = ""

            // Upgrade the old single-list default without touching custom sources.
            if (s.blocklistPresetVersion < Blocklists.PRESET_VERSION) {
                if (Blocklists.isLegacyDefault(s.blocklistUrls)) {
                    s.blocklistUrls = Blocklists.presetText()
                    s.lastUpdate = 0L
                }
                s.blocklistPresetVersion = Blocklists.PRESET_VERSION
                s.save(c)
            }
            s.levelAds = p.getString("levelAds", Blocklists.detectLevel(s.blocklistUrls, "ads"))!!
            s.levelTrackers = p.getString(
                "levelTrackers",
                Blocklists.detectLevel(s.blocklistUrls, "trackers"),
            )!!
            s.levelMalware = p.getString(
                "levelMalware",
                Blocklists.detectLevel(s.blocklistUrls, "malware"),
            )!!
            s.levelAdult = p.getString(
                "levelAdult",
                Blocklists.detectLevel(s.blocklistUrls, "adult"),
            )!!
            s.levelPiracy = p.getString(
                "levelPiracy",
                Blocklists.detectLevel(s.blocklistUrls, "piracy"),
            )!!
            s.levelGambling = p.getString(
                "levelGambling",
                Blocklists.detectLevel(s.blocklistUrls, "gambling"),
            )!!
            s.levelDating = p.getString(
                "levelDating",
                Blocklists.detectLevel(s.blocklistUrls, "dating"),
            )!!
            s.levelSocial = p.getString(
                "levelSocial",
                Blocklists.detectLevel(s.blocklistUrls, "social"),
            )!!
            return s
        }

        private fun minuteOfDay(millis: Long): Int {
            val c = Calendar.getInstance()
            c.timeInMillis = millis
            return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        }

        private fun clampMinute(value: Int): Int = maxOf(0, minOf(24 * 60 - 1, value))

        @JvmStatic
        fun timeLabel(minutes: Int): String {
            val value = clampMinute(minutes)
            return String.format(Locale.US, "%02d:%02d", value / 60, value % 60)
        }

        @JvmStatic
        fun parseTime(text: String?): Int {
            if (text == null) return -1
            val value = text.trim()
            val colon = value.indexOf(':')
            if (colon <= 0) return -1
            return try {
                val hour = value.substring(0, colon).trim().toInt()
                val minute = value.substring(colon + 1).trim().toInt()
                if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return -1
                hour * 60 + minute
            } catch (e: Exception) {
                return -1
            }
        }

        @JvmStatic
        fun hostOf(url: String?): String {
            if (url == null) return ""
            return try {
                java.net.URL(url).host ?: url
            } catch (e: Exception) {
                url
            }
        }
    }

    /** True once the user has asked for protection; drives auto-start. */
    @JvmField
    var protectionWanted = false

    /** True once the in-app VpnService disclosure has been accepted. */
    @JvmField
    var vpnDisclosureAccepted = false

    /** True after the first-run setup screen has been completed. */
    @JvmField
    var onboardingDone = false

    @JvmField
    var startOnBoot = true

    /** Extra TV-only inset for displays that crop the outer edges. */
    @JvmField
    var tvSafeArea = 0

    /** "system", "dark" or "light". */
    @JvmField
    var theme = "system"

    @JvmField
    var accent: String = AccentPalette.DEFAULT.id

    /** "stable", "beta" or "off". */
    @JvmField
    var updateChannel = "stable"

    @JvmField
    var lastUpdateCheck = 0L

    /** "doh", "dot", "plain" or "none" — upstream used for non-blocked lookups. */
    @JvmField
    var fallback = "doh"

    @JvmField
    var dohUrl = "https://cloudflare-dns.com/dns-query"

    @JvmField
    var dotHost = "one.one.one.one"

    @JvmField
    var dotPort = 853

    @JvmField
    var localBlocking = true

    /** Also match subdomains of domains in gravity-style lists. */
    @JvmField
    var blockSubdomains = true

    @JvmField
    var gravityCapEnabled = true

    /** Maximum merged gravity domains; -1 means no limit. */
    @JvmField
    var gravityCap = DEFAULT_GRAVITY_CAP

    /** Inspect CNAME targets in upstream answers as well as the question. */
    @JvmField
    var blockCname = true

    /** Route well-known public resolvers into the tunnel so hard-coded DNS
     *  (and DNS-over-TLS to those resolvers) cannot skip the filter. */
    @JvmField
    var forceDns = true

    /** zero | nxdomain | nodata — the answer sent for a blocked lookup. */
    @JvmField
    var blockedResponse = "zero"

    /** Newline-separated hosts/gravity list URLs. */
    @JvmField
    var blocklistUrls: String = Blocklists.presetText()

    @JvmField
    var blocklistPresetVersion = 0

    @JvmField
    var lastUpdate = 0L

    /** Unique domains counted per category during the last gravity update. */
    @JvmField var adsDomains = 0
    @JvmField var trackerDomains = 0
    @JvmField var malwareDomains = 0
    @JvmField var adultDomains = 0
    @JvmField var piracyDomains = 0
    @JvmField var gamblingDomains = 0
    @JvmField var datingDomains = 0
    @JvmField var socialDomains = 0

    /** Per-list download results, as "url|ok|count|error|at" lines. */
    @JvmField
    var listHealth = ""

    /** Newline separated custom entries.  "*." prefix = subdomains too;
     *  "/.../" = regular expression. */
    @JvmField
    var customBlocked = ""

    @JvmField
    var customAllowed = ""

    /** Per-client rules: "ip domain" blocks, "ip !domain" allows. */
    @JvmField
    var clientRules = ""

    /** Global blocking switch, with optional auto-resume. */
    @JvmField
    var blockingEnabled = true

    @JvmField
    var blockingUntil = 0L

    /** Blocking hours. Outside the window blocking is paused automatically. */
    @JvmField
    var scheduleEnabled = false

    @JvmField
    var scheduleStart = 20 * 60

    @JvmField
    var scheduleEnd = 7 * 60

    /** Runtime category switches. Other/custom lists follow Gravity blocking. */
    @JvmField var categoryAds = true
    @JvmField var categoryTrackers = true
    @JvmField var categoryMalware = true
    @JvmField var categoryAdult = false
    @JvmField var categoryPiracy = false
    @JvmField var categoryGambling = false
    @JvmField var categoryDating = false
    @JvmField var categorySocial = false

    @JvmField var levelAds = "max"
    @JvmField var levelTrackers = "max"
    @JvmField var levelMalware = "max"
    @JvmField var levelAdult = "max"
    @JvmField var levelPiracy = "max"
    @JvmField var levelGambling = "max"
    @JvmField var levelDating = "max"
    @JvmField var levelSocial = "max"

    /** Parental filter: adds the adult-content list to gravity. */
    @JvmField
    var safeSearch = false

    /** Built-in web dashboard. Off until the user opts in on first run. */
    @JvmField
    var webEnabled = false

    @JvmField
    var webPort = 8080

    /** Optional dashboard username; enforced only when a password is set. */
    @JvmField
    var webUsername = ""

    /** PBKDF2 record. Plaintext is migrated on load and never written back. */
    @JvmField
    var webPasswordHash = ""

    /** Legacy plaintext field, only read during migration. */
    @JvmField
    var webPassword = ""

    /** Bumped to invalidate every web session ("log out all"). */
    @JvmField
    var webSessionEpoch = 0

    /** LAN DNS listener. Android cannot bind port 53 without root. */
    @JvmField
    var lanDns = false

    @JvmField
    var lanDnsPort = 5354

    fun save(c: Context?) {
        Blocklist.bumpRevision()
        c!!.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("protectionWanted", protectionWanted)
            .putBoolean("vpnDisclosureAccepted", vpnDisclosureAccepted)
            .putBoolean("onboardingDone", onboardingDone)
            .putBoolean("startOnBoot", startOnBoot)
            .putInt("tvSafeArea2", tvSafeArea)
            .putString("theme", theme)
            .putString("accent", accent)
            .putString("updateChannel", updateChannel)
            .putLong("lastUpdateCheck", lastUpdateCheck)
            .putString("fallback", fallback)
            .putString("dohUrl", dohUrl)
            .putString("dotHost", dotHost)
            .putInt("dotPort", dotPort)
            .putBoolean("localBlocking", localBlocking)
            .putBoolean("blockSubdomains", blockSubdomains)
            .putBoolean("gravityCapEnabled", gravityCapEnabled)
            .putInt("gravityCap", gravityCap)
            .remove("capEnabled")
            .putBoolean("blockCname", blockCname)
            .putBoolean("forceDns", forceDns)
            .putString("blockedResponse", blockedResponse)
            .putString("blocklistUrls", blocklistUrls)
            .putInt("blocklistPresetVersion", blocklistPresetVersion)
            .putLong("lastUpdate", lastUpdate)
            .putInt("adsDomains", adsDomains)
            .putInt("trackerDomains", trackerDomains)
            .putInt("malwareDomains", malwareDomains)
            .putInt("adultDomains", adultDomains)
            .putInt("piracyDomains", piracyDomains)
            .putInt("gamblingDomains", gamblingDomains)
            .putInt("datingDomains", datingDomains)
            .putInt("socialDomains", socialDomains)
            .putString("listHealth", listHealth)
            .putString("customBlocked", customBlocked)
            .putString("customAllowed", customAllowed)
            .putString("clientRules", clientRules)
            .putBoolean("blockingEnabled", blockingEnabled)
            .putLong("blockingUntil", blockingUntil)
            .putBoolean("scheduleEnabled", scheduleEnabled)
            .putInt("scheduleStart", scheduleStart)
            .putInt("scheduleEnd", scheduleEnd)
            .putBoolean("categoryAds", categoryAds)
            .putBoolean("categoryTrackers", categoryTrackers)
            .putBoolean("categoryMalware", categoryMalware)
            .putBoolean("categoryAdult", categoryAdult)
            .putBoolean("categoryPiracy", categoryPiracy)
            .putBoolean("categoryGambling", categoryGambling)
            .putBoolean("categoryDating", categoryDating)
            .putBoolean("categorySocial", categorySocial)
            .putString("levelAds", levelAds)
            .putString("levelTrackers", levelTrackers)
            .putString("levelMalware", levelMalware)
            .putString("levelAdult", levelAdult)
            .putString("levelPiracy", levelPiracy)
            .putString("levelGambling", levelGambling)
            .putString("levelDating", levelDating)
            .putString("levelSocial", levelSocial)
            .putBoolean("safeSearch", safeSearch)
            .putBoolean("webEnabled", webEnabled)
            .putInt("webPort", webPort)
            .putString("webUsername", webUsername)
            .putString("webPasswordHash", webPasswordHash)
            .putInt("webSessionEpoch", webSessionEpoch)
            .putBoolean("lanDns", lanDns)
            .putInt("lanDnsPort", lanDnsPort)
            .remove("webPassword")
            .apply()
    }

    /** Resolves the appearance preference against the current system mode. */
    fun darkTheme(c: Context): Boolean {
        if (theme == "dark") return true
        if (theme == "light") return false
        val mode = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    // ------------------------------------------------------------------- login

    fun hasWebPassword(): Boolean = webPasswordHash.isNotEmpty()

    fun setWebPassword(password: String?) {
        webPasswordHash = WebAuth.hash(password)
        if (password.isNullOrEmpty()) webUsername = ""
        webSessionEpoch++
    }

    fun verifyWebPassword(supplied: String?): Boolean =
        WebAuth.verify(webPasswordHash, supplied)

    fun logoutAllWebSessions() {
        webSessionEpoch++
    }

    // --------------------------------------------------------------- filtering

    /** Category bits that are currently allowed to block. */
    fun categoryEnabled(key: String?): Boolean = when (key) {
        "ads" -> categoryAds
        "trackers" -> categoryTrackers
        "malware" -> categoryMalware
        "adult" -> categoryAdult || safeSearch
        "piracy" -> categoryPiracy
        "gambling" -> categoryGambling
        "dating" -> categoryDating
        "social" -> categorySocial
        else -> false
    }

    fun categoryLevel(key: String?): String = when (key) {
        "ads" -> levelAds
        "trackers" -> levelTrackers
        "malware" -> levelMalware
        "adult" -> levelAdult
        "piracy" -> levelPiracy
        "gambling" -> levelGambling
        "dating" -> levelDating
        "social" -> levelSocial
        else -> "max"
    }

    fun setCategoryLevel(key: String?, level: String?) {
        val value = level ?: "max"
        when (key) {
            "ads" -> levelAds = value
            "trackers" -> levelTrackers = value
            "malware" -> levelMalware = value
            "adult" -> levelAdult = value
            "piracy" -> levelPiracy = value
            "gambling" -> levelGambling = value
            "dating" -> levelDating = value
            "social" -> levelSocial = value
        }
    }

    fun categoryMask(): Int {
        var mask = Gravity.OTHER
        if (categoryAds) mask = mask or Gravity.ADS
        if (categoryTrackers) mask = mask or Gravity.TRACKERS
        if (categoryMalware) mask = mask or Gravity.MALWARE
        if (categoryAdult || safeSearch) mask = mask or Gravity.ADULT
        if (categoryPiracy) mask = mask or Gravity.PIRACY
        if (categoryGambling) mask = mask or Gravity.GAMBLING
        if (categoryDating) mask = mask or Gravity.DATING
        if (categorySocial) mask = mask or Gravity.SOCIAL
        return mask
    }

    /** 0 = 0.0.0.0, 1 = NXDOMAIN, 2 = NODATA. */
    fun blockedResponseMode(): Int = when (blockedResponse) {
        "nxdomain" -> 1
        "nodata" -> 2
        else -> 0
    }

    /**
     * True while gravity rules should be applied. A timed pause stores its end
     * in blockingUntil and automatically becomes active again when it passes;
     * an indefinite pause stores zero and stays off. Blocking hours pause
     * automatically outside the configured window.
     */
    fun blockingActive(): Boolean {
        if (!blockingEnabled) {
            if (blockingUntil > 0L) {
                if (System.currentTimeMillis() < blockingUntil) return false
            } else {
                return false
            }
        }
        if (scheduleEnabled && !scheduleActiveNow()) return false
        return true
    }

    fun blockingRemainingSeconds(): Long {
        if (!blockingEnabled) {
            if (blockingUntil <= 0L) return 0L
            val left = blockingUntil - System.currentTimeMillis()
            if (left > 0L) return (left + 999L) / 1000L
        }
        if (scheduleEnabled && !scheduleActiveNow()) {
            return scheduleNextChangeSeconds()
        }
        return -1L
    }

    fun pauseBlocking(seconds: Int) {
        blockingEnabled = false
        blockingUntil = if (seconds > 0) {
            System.currentTimeMillis() + seconds * 1000L
        } else {
            0L
        }
    }

    fun resumeBlocking() {
        blockingEnabled = true
        blockingUntil = 0L
    }

    /** True inside the configured blocking window. Handles overnight ranges. */
    fun scheduleActiveNow(): Boolean {
        if (!scheduleEnabled) return true
        val minute = minuteOfDay(System.currentTimeMillis())
        val start = clampMinute(scheduleStart)
        val end = clampMinute(scheduleEnd)
        if (start == end) return true
        if (start < end) return minute >= start && minute < end
        return minute >= start || minute < end
    }

    /** Seconds until the schedule next flips, or 0 when it is off. */
    fun scheduleNextChangeSeconds(): Long {
        if (!scheduleEnabled) return 0L
        val minute = minuteOfDay(System.currentTimeMillis())
        val start = clampMinute(scheduleStart)
        val end = clampMinute(scheduleEnd)
        if (start == end) return 0L
        val active = scheduleActiveNow()
        val target = if (active) end else start
        var diff = target - minute
        if (diff <= 0) diff += 24 * 60
        val now = System.currentTimeMillis()
        val seconds = diff * 60L
        // Account for the seconds already elapsed in this minute.
        val secondsIntoMinute = (now / 1000L) % 60L
        return maxOf(1L, seconds - secondsIntoMinute)
    }

    fun scheduleLabel(): String {
        if (!scheduleEnabled) return "Off"
        return timeLabel(scheduleStart) + "–" + timeLabel(scheduleEnd)
    }

    // -------------------------------------------------------------------- misc

    /** First configured list URL, for compact UI summaries. */
    fun primaryListUrl(): String {
        for (line in blocklistUrls.split("\n")) {
            val value = line.trim()
            if (value.isNotEmpty() && !value.startsWith("#")) return value
        }
        return ""
    }

    /** Human readable upstream, for the dashboard subtitle. */
    fun upstreamLabel(): String = when (fallback) {
        "doh" -> "encrypted DNS (${hostOf(dohUrl)})"
        "dot" -> "DNS-over-TLS ($dotHost)"
        "plain" -> "plain DNS"
        else -> "no upstream"
    }
}
