package com.dino.holeshield

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern

/**
 * Gravity engine with compact hashed lists.
 *
 * Gravity lists are kept as compact 64-bit hashes with a category bitmask, so
 * a 1.51M-domain list uses about 18 MB and categories can be switched at
 * runtime without rebuilding anything. Subdomains are matched too when the
 * "block subdomains" setting is on. Custom rules can be exact, wildcard
 * ("*.example.com") or regular expressions. Allow rules are checked before
 * block rules, and per-client rules are checked before global ones.
 */
object Blocklist {

    const val EXACT = 0
    const val WILDCARD = 1
    const val REGEX = 2

    private const val LEGACY_FILE = "blocklist_downloaded.txt"
    private const val ADS_FILE = "blocklist_ads.txt"
    private const val TRACKER_FILE = "blocklist_trackers.txt"
    private const val MALWARE_FILE = "blocklist_malware.txt"
    private const val ADULT_FILE = "blocklist_adult.txt"
    private const val PIRACY_FILE = "blocklist_piracy.txt"
    private const val GAMBLING_FILE = "blocklist_gambling.txt"
    private const val DATING_FILE = "blocklist_dating.txt"
    private const val SOCIAL_FILE = "blocklist_social.txt"
    private const val OTHER_FILE = "blocklist_other.txt"
    private const val MAX_DOWNLOAD_BYTES = 128 * 1024 * 1024
    private const val MAX_REGEX = 500

    fun interface Done {
        fun run(ok: Boolean, message: String)
    }

    class Rule(
        @JvmField val allow: Boolean,
        @JvmField val kind: Int,
        @JvmField val value: String,
    ) {
        fun kindName(): String = when (kind) {
            WILDCARD -> "wildcard"
            REGEX -> "regex"
            else -> "exact"
        }
    }

    class Decision(
        @JvmField val blocked: Boolean,
        @JvmField val allowed: Boolean,
        @JvmField val rule: String,
        @JvmField val source: String,
        category: String?,
    ) {
        @JvmField val category: String = category ?: ""

        companion object {
            @JvmField
            val NONE: Decision = Decision(false, false, "", "", "")

            @JvmStatic
            fun block(rule: String, source: String, category: String?): Decision =
                Decision(true, false, rule, source, category)

            @JvmStatic
            fun allow(rule: String): Decision =
                Decision(false, true, rule, "allowlist", "Allow")
        }
    }

    class Health(
        url: String,
        ok: Boolean,
        count: Int,
        error: String?,
        at: Long,
    ) {
        @JvmField val url: String = url
        @JvmField val ok: Boolean = ok
        @JvmField val count: Int = count
        @JvmField val error: String = error ?: ""
        @JvmField val at: Long = at
    }

    private class Compiled(
        val pattern: Pattern,
        val source: String,
    )

    private class ClientRules {
        val blocked: MutableSet<String> = HashSet()
        val allowed: MutableSet<String> = HashSet()
        val wildcardBlocked: MutableSet<String> = HashSet()
        val wildcardAllowed: MutableSet<String> = HashSet()
    }

    private class LongBuffer(capacity: Int) {
        private var data = LongArray(maxOf(16, capacity))
        private var size = 0

        fun add(value: Long) {
            if (size == data.size) {
                val bigger = LongArray(data.size + (data.size shr 1) + 16)
                System.arraycopy(data, 0, bigger, 0, size)
                data = bigger
            }
            data[size++] = value
        }

        fun toArray(): LongArray {
            val out = LongArray(size)
            System.arraycopy(data, 0, out, 0, size)
            return out
        }
    }

    /** Open-addressing set of 64-bit hashes; far smaller than a HashSet of strings. */
    private class LongSet(expected: Int) {
        private var keys: LongArray
        private var size = 0
        private var mask: Int

        init {
            var cap = 8
            while (cap < expected * 2) cap = cap shl 1
            keys = LongArray(cap)
            mask = cap - 1
        }

        /** @return true if value was newly added, false if already present. */
        fun add(valueIn: Long): Boolean {
            var value = valueIn
            if (value == EMPTY) value = 0x9e3779b97f4a7c15uL.toLong()
            if (size * 2 >= keys.size) grow()
            var i = (mix(value) and mask.toLong()).toInt()
            while (true) {
                val k = keys[i]
                if (k == EMPTY) {
                    keys[i] = value
                    size++
                    return true
                }
                if (k == value) return false
                i = (i + 1) and mask
            }
        }

        fun size(): Int = size

        private fun grow() {
            val old = keys
            keys = LongArray(old.size shl 1)
            mask = keys.size - 1
            size = 0
            for (v in old) {
                if (v != EMPTY) insert(v)
            }
        }

        private fun insert(value: Long) {
            var i = (mix(value) and mask.toLong()).toInt()
            while (keys[i] != EMPTY) i = (i + 1) and mask
            keys[i] = value
            size++
        }

        companion object {
            private const val EMPTY = 0L

            private fun mix(hIn: Long): Long {
                var h = hIn
                h = h xor (h ushr 33)
                h *= 0xff51afd7ed558ccduL.toLong()
                h = h xor (h ushr 33)
                h *= 0xc4ceb9fe1a85ec53uL.toLong()
                h = h xor (h ushr 33)
                return h
            }
        }
    }

    @Volatile
    private var gravity: Gravity = Gravity.empty()

    @Volatile
    private var exactBlocked: Set<String> = Collections.emptySet()

    @Volatile
    private var exactAllowed: Set<String> = Collections.emptySet()

    @Volatile
    private var wildcardBlocked: Set<String> = Collections.emptySet()

    @Volatile
    private var wildcardAllowed: Set<String> = Collections.emptySet()

    @Volatile
    private var regexBlocked: List<Compiled> = Collections.emptyList()

    @Volatile
    private var regexAllowed: List<Compiled> = Collections.emptyList()

    @Volatile
    private var clientRules: Map<String, ClientRules> = Collections.emptyMap()

    @Volatile
    private var blockSubdomains = true

    @Volatile
    private var categoryMask: Int = Gravity.ALL

    /** Entries in [gravity] that pass [categoryMask]. */
    @Volatile
    private var activeGravityCount = 0

    /**
     * Active entries counted once each under their primary category. Ads comes
     * first so a domain that appears on an ad list is credited to Ads even when
     * a tracker list also carries it; malware-only domains still count under
     * Malware. The order matches [categoryName] so a domain is counted under
     * the same category the query log shows.
     */
    private val CATEGORY_PRIORITY = intArrayOf(
        Gravity.ADS, Gravity.MALWARE, Gravity.TRACKERS, Gravity.ADULT,
        Gravity.PIRACY, Gravity.GAMBLING, Gravity.DATING, Gravity.SOCIAL,
        Gravity.OTHER,
    )
    private val CATEGORY_PRIORITY_KEYS = arrayOf(
        "ads", "malware", "trackers", "adult",
        "piracy", "gambling", "dating", "social", "other",
    )

    @Volatile
    private var categoryCounts: IntArray = IntArray(CATEGORY_PRIORITY.size)

    @Volatile
    private var updating = false

    private val fetchProgress = ListFetchProgress()
    private val RELOAD_LOCK = java.lang.Object()

    @Volatile
    private var revision = 0

    /**
     * Effective index size. The user can disable the cap ("No limit"), but the
     * merged index must still fit in the process heap: when the cap is off we
     * fall back to a ceiling derived from [Runtime.maxMemory] so a huge list
     * set cannot crash the app with an OutOfMemoryError.
     */
    private fun gravityLimit(p: Prefs): Int {
        if (p.gravityCapEnabled && p.gravityCap > 0) return p.gravityCap
        val heap = Runtime.getRuntime().maxMemory()
        // Reserve room for the app, VPN buffers, UI and the previous index.
        val reserve = 96L * 1024 * 1024
        val budget = maxOf(heap - reserve, 128L * 1024 * 1024)
        // Peak cost is about 48 bytes per domain across the source arrays and
        // the final index, so leave comfortable headroom.
        val limit = budget / 48
        if (limit > Int.MAX_VALUE) return Int.MAX_VALUE
        return maxOf(1_000_000L, limit).toInt()
    }

    @JvmStatic
    fun load(c: Context?) {
        reload(c)
    }

    /** Loads gravity in the background so a large list never blocks the UI. */
    @JvmStatic
    fun loadAsync(c: Context?, done: Runnable?) {
        if (c == null) return
        val app = c.applicationContext
        val t = Thread({
            try {
                reload(app)
            } catch (ignored: Throwable) {
                // The caller can still show the previous in-memory set.
            }
            if (done != null) Handler(Looper.getMainLooper()).post(done)
        }, "gravity-load")
        t.isDaemon = true
        t.start()
    }

    @JvmStatic
    fun reload(c: Context?) {
        synchronized(RELOAD_LOCK) {
            reloadLocked(c)
            bumpRevision()
        }
    }

    /** Changes whenever lists, rules or settings change; screens cache against it. */
    @JvmStatic
    fun revision(): Int = revision

    @JvmStatic
    @Synchronized
    fun bumpRevision() {
        revision++
    }

    private fun reloadLocked(c: Context?) {
        val eb = HashSet<String>(128)
        val ea = HashSet<String>(64)
        val wb = HashSet<String>(128)
        val wa = HashSet<String>(64)
        val rb = ArrayList<Compiled>()
        val ra = ArrayList<Compiled>()

        val p = Prefs.load(c!!)
        blockSubdomains = p.blockSubdomains
        categoryMask = p.categoryMask()
        readCustom(p.customBlocked, false, eb, wb, rb)
        readCustom(p.customAllowed, true, ea, wa, ra)
        for (domain in Blocklists.SERVICE_ALLOW) ea.add(domain)
        val clients = parseClientRules(p.clientRules)

        val fresh = loadGravity(c, p)
        gravity = fresh
        refreshCounts()
        exactBlocked = eb
        exactAllowed = ea
        wildcardBlocked = wb
        wildcardAllowed = wa
        regexBlocked = rb
        regexAllowed = ra
        clientRules = clients
    }

    private fun loadGravity(c: Context, p: Prefs): Gravity {
        val limit = gravityLimit(p)
        var malware = readCategory(c, MALWARE_FILE, limit)
        var trackers = readCategory(c, TRACKER_FILE, limit)
        var ads = readCategory(c, ADS_FILE, limit)
        val adult = readCategory(c, ADULT_FILE, limit)
        val piracy = readCategory(c, PIRACY_FILE, limit)
        val gambling = readCategory(c, GAMBLING_FILE, limit)
        val dating = readCategory(c, DATING_FILE, limit)
        val social = readCategory(c, SOCIAL_FILE, limit)
        var other = readCategory(c, OTHER_FILE, limit)

        // Seed list shipped in the APK. It is ads-oriented.
        val seed = LongBuffer(131072)
        try {
            c.assets.open("blocklist.txt").use { input ->
                BufferedReader(
                    InputStreamReader(input, StandardCharsets.UTF_8),
                ).use { reader ->
                    readHostsHashed(reader, seed, Int.MAX_VALUE)
                }
            }
        } catch (ignored: Exception) {
            // A missing seed list is not fatal.
        }

        val anyCategoryFile = malware.isNotEmpty() || trackers.isNotEmpty() ||
            ads.isNotEmpty() || adult.isNotEmpty() || other.isNotEmpty()
        if (!anyCategoryFile) {
            // Upgrade path: the old build kept one merged file. Treat it as
            // "other" so it keeps blocking, but category switches cannot
            // separate it until the next gravity update rewrites the files.
            val legacy = readCategory(c, LEGACY_FILE, limit)
            if (legacy.isNotEmpty()) other = legacy
        }

        val seedHashes = seed.toArray()
        val adsWithSeed = LongArray(ads.size + seedHashes.size)
        // Keep the bundled fallback domains ahead of the downloaded ad lists
        // so the fair cap never truncates them.
        System.arraycopy(seedHashes, 0, adsWithSeed, 0, seedHashes.size)
        System.arraycopy(ads, 0, adsWithSeed, seedHashes.size, ads.size)

        val sources: Array<LongArray?> = arrayOf(
            adsWithSeed, trackers, malware, adult, piracy,
            gambling, dating, social, other,
        )
        // Deduplicate each list before the guard is applied, then let the merge
        // charge a domain that appears in several categories only once.
        for (i in sources.indices) {
            sources[i] = Gravity.clean(sources[i])
        }
        val bits = intArrayOf(
            Gravity.ADS, Gravity.TRACKERS, Gravity.MALWARE, Gravity.ADULT,
            Gravity.PIRACY, Gravity.GAMBLING, Gravity.DATING, Gravity.SOCIAL,
            Gravity.OTHER,
        )
        return Gravity.buildFair(sources, bits, limit, CATEGORY_PRIORITY)
    }

    private fun readCategory(c: Context, name: String, limit: Int): LongArray {
        val out = LongBuffer(131072)
        val file = File(c.filesDir, name)
        if (!file.exists()) return out.toArray()
        try {
            BufferedReader(
                InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8),
            ).use { reader ->
                readHostsHashed(reader, out, limit)
            }
        } catch (ignored: Exception) {
        }
        return out.toArray()
    }

    /**
     * True when a list for this category has not been stored yet. Used when a
     * category is switched back on and its sources are already configured, so
     * the download starts instead of waiting for the next manual update.
     */
    @JvmStatic
    fun categoryFileMissing(c: Context, key: String?): Boolean {
        val file = categoryFile(key) ?: return false
        val f = File(c.filesDir, file)
        return !f.exists() || f.length() == 0L
    }

    private fun categoryFile(key: String?): String? = when (key) {
        "ads" -> ADS_FILE
        "trackers" -> TRACKER_FILE
        "malware" -> MALWARE_FILE
        "adult" -> ADULT_FILE
        "piracy" -> PIRACY_FILE
        "gambling" -> GAMBLING_FILE
        "dating" -> DATING_FILE
        "social" -> SOCIAL_FILE
        else -> null
    }

    private fun readHostsHashed(r: BufferedReader, into: LongBuffer, limit: Int) {
        try {
            var n = 0
            while (true) {
                val line = r.readLine() ?: break
                if (n >= limit) break
                val d = HostsParser.parseLine(line)
                if (d.isNotEmpty()) {
                    into.add(Gravity.hash(d))
                    n++
                }
            }
        } catch (ignored: Exception) {
        }
    }

    /** Updates only the cheap custom-rule sets, leaving gravity untouched. */
    @JvmStatic
    fun setBlockSubdomains(on: Boolean) {
        blockSubdomains = on
    }

    @JvmStatic
    fun setCategoryMask(mask: Int) {
        categoryMask = mask
        refreshCounts()
    }

    @JvmStatic
    fun applyPrefs(p: Prefs?) {
        if (p == null) return
        blockSubdomains = p.blockSubdomains
        categoryMask = p.categoryMask()
        refreshCounts()
        clientRules = parseClientRules(p.clientRules)
    }

    private fun refreshCounts() {
        val g = gravity
        val mask = categoryMask
        activeGravityCount = g.activeSize(mask)
        val counts = g.primaryCounts(CATEGORY_PRIORITY, mask)
        categoryCounts = counts
        val log = StringBuilder("gravity loaded total=$activeGravityCount")
        for (i in CATEGORY_PRIORITY_KEYS.indices) {
            if (i >= counts.size) break
            log.append(' ').append(CATEGORY_PRIORITY_KEYS[i]).append('=')
                .append(counts[i])
        }
        Log.i("HoleShield", log.toString())
    }

    @JvmStatic
    fun clearCustomInMemory() {
        bumpRevision()
        exactBlocked = Collections.emptySet()
        exactAllowed = Collections.emptySet()
        wildcardBlocked = Collections.emptySet()
        wildcardAllowed = Collections.emptySet()
        regexBlocked = Collections.emptyList()
        regexAllowed = Collections.emptyList()
    }

    /** Applies a just-saved custom rule without rereading the 500k gravity file. */
    @JvmStatic
    fun applyRuleInMemory(allow: Boolean, kind: Int, value: String?, add: Boolean) {
        bumpRevision()
        if (value.isNullOrEmpty()) return
        if (kind == REGEX) {
            val copy = ArrayList(if (allow) regexAllowed else regexBlocked)
            var found = false
            for (i in copy.size - 1 downTo 0) {
                if (value == copy[i].source) {
                    found = true
                    if (!add) copy.removeAt(i)
                }
            }
            if (add && !found) {
                try {
                    copy.add(Compiled(Pattern.compile(value), value))
                } catch (ignored: Exception) {
                    return
                }
            }
            if (allow) regexAllowed = copy else regexBlocked = copy
            return
        }
        val current = if (allow) {
            if (kind == WILDCARD) wildcardAllowed else exactAllowed
        } else {
            if (kind == WILDCARD) wildcardBlocked else exactBlocked
        }
        val copy = HashSet(current)
        if (add) copy.add(value) else copy.remove(value)
        if (allow) {
            if (kind == WILDCARD) wildcardAllowed = copy else exactAllowed = copy
        } else {
            if (kind == WILDCARD) wildcardBlocked = copy else exactBlocked = copy
        }
    }

    private fun readCustom(
        text: String?,
        allow: Boolean,
        exact: MutableSet<String>,
        wildcard: MutableSet<String>,
        regex: MutableList<Compiled>,
    ) {
        if (text == null) return
        for (raw in text.split(Regex("[\\n,]+"))) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            if (line.length >= 2 && line.startsWith("/") && line.endsWith("/")) {
                addRegex(line.substring(1, line.length - 1), regex)
            } else if (line.startsWith("*.")) {
                val d = HostsParser.normalizeDomain(line.substring(2))
                if (d.isNotEmpty()) wildcard.add(d)
            } else {
                val d = HostsParser.parseLine(line)
                if (d.isNotEmpty()) exact.add(d)
            }
        }
    }

    private fun addRegex(source: String?, into: MutableList<Compiled>) {
        if (into.size >= MAX_REGEX) return
        val s = (source ?: "").trim()
        if (s.isEmpty() || s.length > 512) return
        try {
            into.add(Compiled(Pattern.compile(s, Pattern.CASE_INSENSITIVE), s))
        } catch (ignored: Exception) {
        }
    }

    @JvmStatic
    fun normalize(host: String?): String {
        if (host == null) return ""
        var h = host.trim().lowercase(Locale.US)
        if (h.endsWith(".")) h = h.substring(0, h.length - 1)
        return h
    }

    /** Full decision for one lookup. Allow rules win over block rules. */
    @JvmStatic
    fun check(host: String?): Decision = check(host, null)

    @JvmStatic
    fun check(host: String?, client: String?): Decision {
        val h = normalize(host)
        if (h.isEmpty() || !h.contains(".")) return Decision.NONE

        val clientDecision = checkClient(client, h)
        if (clientDecision !== Decision.NONE) return clientDecision

        val exactAllow = findExact(exactAllowed, h)
        if (exactAllow != null) return Decision.allow(exactAllow)
        val wildAllow = findSubdomain(wildcardAllowed, h)
        if (wildAllow != null) return Decision.allow("*.$wildAllow")
        val reAllow = findRegex(regexAllowed, h)
        if (reAllow != null) return Decision.allow("/$reAllow/")

        if (SystemUpdateDomains.contains(h)) {
            val exactBlock = findExact(exactBlocked, h)
            if (exactBlock != null) return Decision.block(exactBlock, "custom", "Custom")
            val wildBlock = findSubdomain(wildcardBlocked, h)
            if (wildBlock != null) return Decision.block("*.$wildBlock", "wildcard", "Custom")
            val reBlock = findRegex(regexBlocked, h)
            if (reBlock != null) return Decision.block("/$reBlock/", "regex", "Custom")
            return Decision.allow("system update")
        }

        val flags = gravity.flagsOf(Gravity.hash(h))
        if ((flags and categoryMask) != 0) {
            return Decision.block(h, "gravity", categoryName(flags))
        }
        if (blockSubdomains) {
            val parent = findGravitySuffix(h)
            if (parent != null) {
                val parentFlags = gravity.flagsOf(Gravity.hash(parent))
                if ((parentFlags and categoryMask) != 0) {
                    return Decision.block(
                        "*.$parent", "gravity (subdomain)",
                        categoryName(parentFlags),
                    )
                }
            }
        }
        val exactBlock = findExact(exactBlocked, h)
        if (exactBlock != null) return Decision.block(exactBlock, "custom", "Custom")
        val wildBlock = findSubdomain(wildcardBlocked, h)
        if (wildBlock != null) return Decision.block("*.$wildBlock", "wildcard", "Custom")
        val reBlock = findRegex(regexBlocked, h)
        if (reBlock != null) return Decision.block("/$reBlock/", "regex", "Custom")
        return Decision.NONE
    }

    private fun checkClient(client: String?, host: String): Decision {
        if (client.isNullOrEmpty()) return Decision.NONE
        val all = clientRules
        if (all.isEmpty()) return Decision.NONE
        val rules = all[client] ?: return Decision.NONE
        if (rules.allowed.contains(host)) {
            return Decision.allow("client $client $host")
        }
        val wildAllow = findSubdomain(rules.wildcardAllowed, host)
        if (wildAllow != null) return Decision.allow("client $client *.$wildAllow")
        if (rules.blocked.contains(host)) {
            return Decision.block(host, "client $client", "Client")
        }
        val wildBlock = findSubdomain(rules.wildcardBlocked, host)
        if (wildBlock != null) {
            return Decision.block("*.$wildBlock", "client $client", "Client")
        }
        return Decision.NONE
    }

    private fun parseClientRules(text: String?): Map<String, ClientRules> {
        if (text == null || text.trim().isEmpty()) return Collections.emptyMap()
        val out = HashMap<String, ClientRules>()
        for (raw in text.split("\n")) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 2) continue
            val ip = parts[0].trim()
            if (ip.isEmpty()) continue
            var value = parts[1].trim()
            val allow = value.startsWith("!")
            if (allow) value = value.substring(1)
            val wildcard = value.startsWith("*.")
            if (wildcard) value = value.substring(2)
            val domain = HostsParser.normalizeDomain(value)
            if (domain.isEmpty()) continue
            var rules = out[ip]
            if (rules == null) {
                rules = ClientRules()
                out[ip] = rules
            }
            if (allow) {
                (if (wildcard) rules.wildcardAllowed else rules.allowed).add(domain)
            } else {
                (if (wildcard) rules.wildcardBlocked else rules.blocked).add(domain)
            }
        }
        return out
    }

    @JvmStatic
    fun isBlocked(host: String?): Boolean = check(host).blocked

    @JvmStatic
    fun isAllowed(host: String?): Boolean = check(host).allowed

    private fun findExact(set: Set<String>, host: String): String? =
        if (set.contains(host)) host else null

    /** Gravity parent lookup: returns the matched parent, never a bare TLD. */
    private fun findGravitySuffix(host: String): String? {
        if (gravity.size() == 0) return null
        val mask = categoryMask
        var cur = host
        while (cur.contains(".")) {
            val dot = cur.indexOf('.')
            if (dot < 0) break
            cur = cur.substring(dot + 1)
            if (!cur.contains(".")) break
            if ((gravity.flagsOf(Gravity.hash(cur)) and mask) != 0) return cur
        }
        return null
    }

    /** Strictly below the host: *.example.com does not match example.com. */
    private fun findSubdomain(set: Set<String>, host: String): String? {
        if (set.isEmpty()) return null
        var cur = host
        while (cur.contains(".")) {
            val dot = cur.indexOf('.')
            if (dot < 0) break
            cur = cur.substring(dot + 1)
            if (!cur.contains(".")) break
            if (set.contains(cur)) return cur
        }
        return null
    }

    private fun findRegex(list: List<Compiled>, host: String): String? {
        for (c in list) {
            try {
                if (c.pattern.matcher(host).find()) return c.source
            } catch (ignored: Exception) {
            }
        }
        return null
    }

    @JvmStatic
    fun categoryName(flags: Int): String = when {
        (flags and Gravity.ADS) != 0 -> "Ads"
        (flags and Gravity.MALWARE) != 0 -> "Malware"
        (flags and Gravity.TRACKERS) != 0 -> "Trackers"
        (flags and Gravity.ADULT) != 0 -> "Adult"
        (flags and Gravity.PIRACY) != 0 -> "Piracy"
        (flags and Gravity.GAMBLING) != 0 -> "Gambling"
        (flags and Gravity.DATING) != 0 -> "Dating"
        (flags and Gravity.SOCIAL) != 0 -> "Social"
        (flags and Gravity.OTHER) != 0 -> "Other"
        else -> "Gravity"
    }

    // ------------------------------------------------------------- custom rules

    /** Adds a custom rule, saves it and reloads the in-memory sets. */
    @JvmStatic
    fun addRule(c: Context?, allow: Boolean, kind: Int, value: String?): Boolean {
        if (c == null) return false
        val entry: String
        if (kind == REGEX) {
            var s = (value ?: "").trim()
            if (s.startsWith("/") && s.endsWith("/") && s.length > 1) {
                s = s.substring(1, s.length - 1)
            }
            if (s.isEmpty() || s.length > 512) return false
            try {
                Pattern.compile(s)
            } catch (e: Exception) {
                return false
            }
            entry = "/$s/"
        } else {
            val d = HostsParser.normalizeDomain(value)
            if (d.isEmpty()) return false
            entry = if (kind == WILDCARD) "*.$d" else d
        }
        val p = Prefs.load(c)
        val current = if (allow) p.customAllowed else p.customBlocked
        if (containsRule(current, entry)) return true
        val merged = append(current, entry)
        if (allow) p.customAllowed = merged else p.customBlocked = merged
        p.save(c)
        if (kind == REGEX) {
            val source = if (entry.length >= 2) entry.substring(1, entry.length - 1) else entry
            applyRuleInMemory(allow, kind, source, true)
        } else {
            applyRuleInMemory(
                allow, kind,
                if (entry.startsWith("*.")) entry.substring(2) else entry,
                true,
            )
        }
        return true
    }

    @JvmStatic
    fun removeRule(c: Context?, allow: Boolean, kind: Int, value: String?): Boolean {
        if (c == null) return false
        val entry: String
        if (kind == REGEX) {
            var s = (value ?: "").trim()
            if (s.startsWith("/") && s.endsWith("/") && s.length > 1) {
                s = s.substring(1, s.length - 1)
            }
            entry = "/$s/"
        } else {
            val d = HostsParser.normalizeDomain(value)
            if (d.isEmpty()) return false
            entry = if (kind == WILDCARD) "*.$d" else d
        }
        val p = Prefs.load(c)
        val current = if (allow) p.customAllowed else p.customBlocked
        val updated = removeLine(current, entry)
        if (updated == current) return false
        if (allow) p.customAllowed = updated else p.customBlocked = updated
        p.save(c)
        if (kind == REGEX) {
            val source = if (entry.length >= 2) entry.substring(1, entry.length - 1) else entry
            applyRuleInMemory(allow, kind, source, false)
        } else {
            applyRuleInMemory(
                allow, kind,
                if (entry.startsWith("*.")) entry.substring(2) else entry,
                false,
            )
        }
        return true
    }

    private fun containsRule(text: String?, entry: String): Boolean {
        if (text == null) return false
        for (line in text.split(Regex("[\\n,]+"))) {
            if (line.trim().equals(entry, ignoreCase = true)) return true
        }
        return false
    }

    private fun append(text: String?, entry: String): String {
        val s = (text ?: "").trim()
        if (s.isEmpty()) return entry
        return s + "\n" + entry
    }

    private fun removeLine(text: String?, entry: String): String {
        if (text == null) return ""
        val out = StringBuilder()
        for (line in text.split("\n")) {
            val s = line.trim()
            if (s.isEmpty() || s.equals(entry, ignoreCase = true)) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(s)
        }
        return out.toString()
    }

    /** Custom rules only; gravity is too large to enumerate in the API. */
    @JvmStatic
    fun rules(allow: Boolean): MutableList<Rule> {
        val out = ArrayList<Rule>()
        for (d in if (allow) exactAllowed else exactBlocked) {
            out.add(Rule(allow, EXACT, d))
        }
        for (d in if (allow) wildcardAllowed else wildcardBlocked) {
            out.add(Rule(allow, WILDCARD, d))
        }
        for (c in if (allow) regexAllowed else regexBlocked) {
            out.add(Rule(allow, REGEX, c.source))
        }
        return out
    }

    // ---------------------------------------------------------------- counts

    @JvmStatic
    fun blockedCount(): Int =
        activeGravityCount + exactBlocked.size + wildcardBlocked.size +
            regexBlocked.size

    /** Active gravity index size; custom rules are counted separately. */
    @JvmStatic
    fun activeGravityDomains(): Int = activeGravityCount

    /** Active gravity domains for one category key (ads, trackers, ...). */
    @JvmStatic
    fun categoryCount(key: String?): Int {
        val counts = categoryCounts
        for (i in CATEGORY_PRIORITY_KEYS.indices) {
            if (CATEGORY_PRIORITY_KEYS[i] == key) {
                return if (i < counts.size) counts[i] else 0
            }
        }
        return 0
    }

    @JvmStatic
    fun gravityCount(): Int = gravity.size()

    @JvmStatic
    fun allowedCount(): Int =
        exactAllowed.size + wildcardAllowed.size + regexAllowed.size

    @JvmStatic
    fun regexCount(): Int = regexBlocked.size + regexAllowed.size

    @JvmStatic
    fun isUpdating(): Boolean = updating

    @JvmStatic
    fun fetchProgress(): MutableMap<String, ListFetchProgress.State> =
        fetchProgress.snapshot()

    // -------------------------------------------------------------- health

    @JvmStatic
    fun parseHealth(text: String?): MutableList<Health> {
        val out = ArrayList<Health>()
        if (text == null) return out
        for (line in text.split("\n")) {
            val s = line.trim()
            if (s.isEmpty()) continue
            val f = s.split('|')
            if (f.size < 5) continue
            try {
                out.add(
                    Health(
                        f[0], f[1] == "1",
                        f[2].toInt(), f[3], f[4].toLong(),
                    ),
                )
            } catch (ignored: Exception) {
            }
        }
        return out
    }

    // -------------------------------------------------------------- downloading

    @JvmStatic
    @Synchronized
    fun updateAsync(context: Context, done: Done?) {
        if (updating) {
            post(done, false, "An update is already running")
            return
        }
        updating = true
        val app = context.applicationContext
        val t = Thread({
            var ok = false
            var message = ""
            try {
                var p = Prefs.load(app)
                val initialUrls = p.blocklistUrls
                // Keep the configured tier authoritative so preset updates and
                // new list sources are picked up by the next gravity refresh.
                for (key in Blocklists.CATEGORY_KEYS) {
                    if (p.categoryEnabled(key) &&
                        Blocklists.hasAny(p.blocklistUrls, Blocklists.allUrls(key))
                    ) {
                        p.blocklistUrls = Blocklists.applyLevel(
                            p.blocklistUrls, key, p.categoryLevel(key),
                        )
                    }
                }
                val urls = listUrls(p)
                if (urls.isEmpty()) throw Exception("No blocklist URL is set")
                val adsUrls = ArrayList<String>()
                val trackerUrls = ArrayList<String>()
                val malwareUrls = ArrayList<String>()
                val adultUrls = ArrayList<String>()
                val piracyUrls = ArrayList<String>()
                val gamblingUrls = ArrayList<String>()
                val datingUrls = ArrayList<String>()
                val socialUrls = ArrayList<String>()
                val otherUrls = ArrayList<String>()
                for (url in urls) {
                    // A category the user switched off keeps its sources in the
                    // settings, but its list is neither downloaded nor counted.
                    if (!categoryOn(p, url)) {
                        fetchProgress.set(url, ListFetchProgress.State.SKIPPED)
                        continue
                    }
                    fetchProgress.set(url, ListFetchProgress.State.QUEUED)
                    when (Blocklists.categoryOf(url)) {
                        Blocklists.CATEGORY_TRACKERS -> trackerUrls.add(url)
                        Blocklists.CATEGORY_MALWARE -> malwareUrls.add(url)
                        Blocklists.CATEGORY_ADULT -> adultUrls.add(url)
                        Blocklists.CATEGORY_PIRACY -> piracyUrls.add(url)
                        Blocklists.CATEGORY_GAMBLING -> gamblingUrls.add(url)
                        Blocklists.CATEGORY_DATING -> datingUrls.add(url)
                        Blocklists.CATEGORY_SOCIAL -> socialUrls.add(url)
                        Blocklists.CATEGORY_ADS -> adsUrls.add(url)
                        else -> otherUrls.add(url)
                    }
                }
                val health = ArrayList<Health>()
                val tally = intArrayOf(0, 0)
                val errors = StringBuilder()
                // Security lists first so they survive the memory guard.
                val limit = gravityLimit(p)
                val malwareCount = downloadCategory(
                    app, malwareUrls, MALWARE_FILE, health, tally, errors, limit,
                )
                val trackerCount = downloadCategory(
                    app, trackerUrls, TRACKER_FILE, health, tally, errors, limit,
                )
                val adsCount = downloadCategory(
                    app, adsUrls, ADS_FILE, health, tally, errors, limit,
                )
                val adultCount = downloadCategory(
                    app, adultUrls, ADULT_FILE, health, tally, errors, limit,
                )
                val piracyCount = downloadCategory(
                    app, piracyUrls, PIRACY_FILE, health, tally, errors, limit,
                )
                val gamblingCount = downloadCategory(
                    app, gamblingUrls, GAMBLING_FILE, health, tally, errors, limit,
                )
                val datingCount = downloadCategory(
                    app, datingUrls, DATING_FILE, health, tally, errors, limit,
                )
                val socialCount = downloadCategory(
                    app, socialUrls, SOCIAL_FILE, health, tally, errors, limit,
                )
                val otherCount = downloadCategory(
                    app, otherUrls, OTHER_FILE, health, tally, errors, limit,
                )
                val listsOk = tally[0]
                val listsFailed = tally[1]
                val domains = adsCount + trackerCount + malwareCount + adultCount +
                    piracyCount + gamblingCount + datingCount + socialCount +
                    otherCount
                if (listsOk == 0 || domains == 0) {
                    val latest = Prefs.load(app)
                    latest.listHealth = joinHealth(health)
                    latest.save(app)
                    throw Exception(
                        if (errors.isNotEmpty()) errors.toString() else "No domains found",
                    )
                }
                Log.i(
                    "HoleShield",
                    "gravity ads=$adsCount trackers=$trackerCount malware=$malwareCount " +
                        "adult=$adultCount piracy=$piracyCount gambling=$gamblingCount " +
                        "dating=$datingCount social=$socialCount",
                )
                val legacy = File(app.filesDir, LEGACY_FILE)
                if (legacy.exists()) legacy.delete()

                // A source can be added while downloads are in flight. Do not
                // overwrite the user's newer settings with the update snapshot.
                val latest = Prefs.load(app)
                if (latest.blocklistUrls == initialUrls) {
                    latest.blocklistUrls = p.blocklistUrls
                }
                p = latest
                p.lastUpdate = System.currentTimeMillis()
                p.adsDomains = adsCount
                p.trackerDomains = trackerCount
                p.malwareDomains = malwareCount
                p.adultDomains = adultCount
                p.piracyDomains = piracyCount
                p.gamblingDomains = gamblingCount
                p.datingDomains = datingCount
                p.socialDomains = socialCount
                p.listHealth = joinHealth(health)
                p.save(app)
                reload(app)
                ok = true
                message = "Blocking ${activeGravityDomains()} domains from $listsOk" +
                    (if (listsOk == 1) " list" else " lists") +
                    (if (listsFailed > 0) " ($listsFailed failed)" else "")
            } catch (e: Exception) {
                message = e.message ?: "Update failed"
            } finally {
                fetchProgress.clear()
                updating = false
            }
            post(done, ok, message)
        }, "gravity-update")
        t.isDaemon = true
        t.start()
    }

    private fun downloadCategory(
        app: Context,
        urls: List<String>,
        file: String,
        health: MutableList<Health>,
        tally: IntArray,
        errors: StringBuilder,
        limit: Int,
    ): Int {
        val dst = File(app.filesDir, file)
        if (urls.isEmpty()) return deleteCategory(app, file)
        val tmp = File(app.filesDir, "$file.tmp")
        val seen = LongSet(131072)
        val count = intArrayOf(0)
        try {
            BufferedWriter(
                OutputStreamWriter(FileOutputStream(tmp), StandardCharsets.UTF_8),
            ).use { w ->
                for (url in urls) {
                    if (count[0] >= limit) {
                        fetchProgress.set(url, ListFetchProgress.State.SKIPPED)
                        continue
                    }
                    val before = count[0]
                    fetchProgress.set(url, ListFetchProgress.State.FETCHING)
                    try {
                        downloadInto(url, w, seen, count, limit)
                        val added = count[0] - before
                        tally[0]++
                        health.add(
                            Health(
                                url, true, added, "",
                                System.currentTimeMillis(),
                            ),
                        )
                        fetchProgress.set(url, ListFetchProgress.State.DOWNLOADED)
                    } catch (e: Exception) {
                        tally[1]++
                        val error = e.message ?: "failed"
                        health.add(
                            Health(
                                url, false, 0, error,
                                System.currentTimeMillis(),
                            ),
                        )
                        fetchProgress.set(url, ListFetchProgress.State.FAILED)
                        if (errors.length < 180) {
                            if (errors.isNotEmpty()) errors.append("; ")
                            errors.append(Prefs.hostOf(url)).append(": ").append(error)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (errors.length < 180) {
                if (errors.isNotEmpty()) errors.append("; ")
                errors.append(file).append(": ").append(e.message)
            }
        }
        val c = count[0]
        if (c == 0) {
            tmp.delete()
            return deleteCategory(app, file)
        }
        if (!tmp.renameTo(dst)) {
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.delete()
                return deleteCategory(app, file)
            }
        }
        return c
    }

    private fun deleteCategory(app: Context, file: String): Int {
        val dst = File(app.filesDir, file)
        if (dst.exists()) dst.delete()
        return 0
    }

    private fun joinHealth(health: List<Health>): String {
        val out = StringBuilder()
        for (h in health) {
            if (out.isNotEmpty()) out.append('\n')
            out.append(h.url.replace('|', '/')).append('|')
                .append(if (h.ok) '1' else '0').append('|')
                .append(h.count).append('|')
                .append(h.error.replace('|', '/').replace('\n', ' ')).append('|')
                .append(h.at)
        }
        return out.toString()
    }

    @Throws(Exception::class)
    private fun downloadInto(
        url: String,
        w: BufferedWriter,
        seen: LongSet,
        count: IntArray,
        limit: Int,
    ) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 25000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Hole-Shield/2.3")
        val code = c.responseCode
        if (code != 200) throw Exception("HTTP $code")
        var read = 0
        BufferedReader(
            InputStreamReader(c.inputStream, StandardCharsets.UTF_8),
        ).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                read += line.length + 1
                if (read > MAX_DOWNLOAD_BYTES) throw Exception("List is too large")
                if (count[0] >= limit) break
                val d = HostsParser.parseLine(line)
                if (d.isNotEmpty() && seen.add(Gravity.hash(d))) {
                    w.write(d)
                    w.write("\n")
                    count[0]++
                }
            }
        }
    }

    private fun listUrls(p: Prefs): MutableList<String> = Blocklists.urls(p.blocklistUrls)

    /** False when a configured source belongs to a category switched off. */
    private fun categoryOn(p: Prefs, url: String): Boolean =
        when (Blocklists.categoryOf(url)) {
            Blocklists.CATEGORY_ADS -> p.categoryEnabled("ads")
            Blocklists.CATEGORY_TRACKERS -> p.categoryEnabled("trackers")
            Blocklists.CATEGORY_MALWARE -> p.categoryEnabled("malware")
            Blocklists.CATEGORY_ADULT -> p.categoryEnabled("adult")
            Blocklists.CATEGORY_PIRACY -> p.categoryEnabled("piracy")
            Blocklists.CATEGORY_GAMBLING -> p.categoryEnabled("gambling")
            Blocklists.CATEGORY_DATING -> p.categoryEnabled("dating")
            Blocklists.CATEGORY_SOCIAL -> p.categoryEnabled("social")
            else -> true
        }

    private fun post(done: Done?, ok: Boolean, message: String) {
        if (done == null) return
        Handler(Looper.getMainLooper()).post { done.run(ok, message) }
    }
}
