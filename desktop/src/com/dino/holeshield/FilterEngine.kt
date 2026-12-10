package com.dino.holeshield

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream

/**
 * Desktop gravity engine: compact hashed lists, custom allow/deny rules and
 * asynchronous blocklist downloads. The matching rules mirror the Android app.
 */
internal class FilterEngine(
    private val prefs: DesktopPrefs,
    private val dir: File,
) {

    fun interface Progress {
        fun progress(message: String, done: Int, total: Int)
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

        fun toArray(): LongArray = data.copyOf(size)
    }

    private class SourceResult(
        val url: String,
        val ok: Boolean,
        val hashes: LongArray,
        val health: Health,
    )

    @Volatile
    private var gravityValue: Gravity = Gravity.empty()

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
    private var clientRulesValue: Map<String, ClientRules> = Collections.emptyMap()

    @Volatile
    private var blockSubdomains = true

    @Volatile
    private var categoryMaskValue: Int = Gravity.ALL

    @Volatile
    private var updatingValue = false

    private val fetchProgressState = ListFetchProgress()

    @Volatile
    private var lastErrorText = ""

    @Volatile
    private var lastUpdateValue: Long = 0

    @Volatile
    private var gravityCountValue = 0

    @Volatile
    private var activeGravityCount = 0

    @Volatile
    private var adsCountValue = 0

    @Volatile
    private var trackerCountValue = 0

    @Volatile
    private var malwareCountValue = 0

    @Volatile
    private var adultCountValue = 0

    @Volatile
    private var piracyCountValue = 0

    @Volatile
    private var gamblingCountValue = 0

    @Volatile
    private var datingCountValue = 0

    @Volatile
    private var socialCountValue = 0

    @Volatile
    private var otherCountValue = 0

    @Volatile
    private var healthValue: List<Health> = Collections.emptyList()

    @Synchronized
    fun load() {
        blockSubdomains = prefs.getBool("blockSubdomains", true)
        categoryMaskValue = prefs.categoryMask()
        readRules()
        readGravity()
        readMeta()
        refreshCounts()
    }

    @Synchronized
    fun reloadRules() {
        blockSubdomains = prefs.getBool("blockSubdomains", true)
        categoryMaskValue = prefs.categoryMask()
        readRules()
        refreshCounts()
    }

    fun reload() {
        load()
    }

    private fun readRules() {
        val eb = HashSet<String>(128)
        val ea = HashSet<String>(64)
        val wb = HashSet<String>(128)
        val wa = HashSet<String>(64)
        val rb = ArrayList<Compiled>()
        val ra = ArrayList<Compiled>()
        readCustom(prefs.customBlocked(), false, eb, wb, rb)
        readCustom(prefs.customAllowed(), true, ea, wa, ra)
        for (domain in Blocklists.SERVICE_ALLOW) ea.add(domain)
        clientRulesValue = parseClientRules(prefs.clientRules())
        exactBlocked = eb
        exactAllowed = ea
        wildcardBlocked = wb
        wildcardAllowed = wa
        regexBlocked = rb
        regexAllowed = ra
    }

    private fun readGravity() {
        val file = File(dir, GRAVITY_FILE)
        if (!file.isFile) {
            gravityValue = seedGravity()
            gravityCountValue = gravityValue.size()
            adsCountValue = gravityValue.size()
            return
        }
        try {
            DataInputStream(
                BufferedInputStream(FileInputStream(file)),
            ).use { input ->
                val magic = ByteArray(7)
                input.readFully(magic)
                val tag = String(magic, StandardCharsets.US_ASCII)
                if (tag != "HSGRAV1" && tag != "HSGRAV2") {
                    gravityValue = seedGravity()
                    gravityCountValue = gravityValue.size()
                    return
                }
                val count = input.readInt()
                if (count < 0 || count > 2_000_000) {
                    throw IllegalArgumentException("count")
                }
                val hashes = LongArray(count)
                for (i in 0 until count) hashes[i] = input.readLong()
                val flags = IntArray(count)
                if (tag == "HSGRAV1") {
                    val old = ByteArray(count)
                    input.readFully(old)
                    for (i in 0 until count) flags[i] = old[i].toInt() and 0xFF
                } else {
                    for (i in 0 until count) flags[i] = input.readInt()
                }
                gravityValue = Gravity.fromHashes(hashes, flags)
                gravityCountValue = gravityValue.size()
            }
        } catch (e: Exception) {
            gravityValue = seedGravity()
            gravityCountValue = gravityValue.size()
            lastErrorText = "Could not read the gravity database: ${e.message}"
        }
    }

    private fun seedGravity(): Gravity {
        val seed = LongBuffer(512)
        try {
            val input = FilterEngine::class.java.getResourceAsStream("/seed-blocklist.txt")
                ?: return Gravity.empty()
            input.use { stream ->
                BufferedReader(
                    InputStreamReader(stream, StandardCharsets.UTF_8),
                ).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val domain = HostsParser.parseLine(line)
                        if (domain.isNotEmpty()) seed.add(Gravity.hash(domain))
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        val values = Gravity.clean(seed.toArray())
        if (values.isEmpty()) return Gravity.empty()
        return Gravity.build(arrayOf(values), intArrayOf(Gravity.ADS), MAX_DOMAINS)
    }

    private fun readMeta() {
        val file = File(dir, META_FILE)
        if (!file.isFile) {
            if (gravityCountValue == 0) gravityCountValue = gravityValue.size()
            if (adsCountValue == 0) adsCountValue = gravityValue.size()
            return
        }
        val meta = java.util.Properties()
        try {
            FileInputStream(file).use { input ->
                meta.load(input)
            }
            lastUpdateValue = parseLong(meta.getProperty("updated", "0"))
            gravityCountValue = parseLong(
                meta.getProperty("total", gravityValue.size().toString()),
            ).toInt()
            adsCountValue = parseLong(meta.getProperty("ads", "0")).toInt()
            trackerCountValue = parseLong(meta.getProperty("trackers", "0")).toInt()
            malwareCountValue = parseLong(meta.getProperty("malware", "0")).toInt()
            adultCountValue = parseLong(meta.getProperty("adult", "0")).toInt()
            piracyCountValue = parseLong(meta.getProperty("piracy", "0")).toInt()
            gamblingCountValue = parseLong(meta.getProperty("gambling", "0")).toInt()
            datingCountValue = parseLong(meta.getProperty("dating", "0")).toInt()
            socialCountValue = parseLong(meta.getProperty("social", "0")).toInt()
            otherCountValue = parseLong(meta.getProperty("other", "0")).toInt()
            val list = ArrayList<Health>()
            for (key in meta.stringPropertyNames()) {
                if (!key.startsWith("health.")) continue
                val parsed = parseHealthLine(meta.getProperty(key))
                if (parsed != null) list.add(parsed)
            }
            list.sortWith(compareByDescending<Health> { it.at })
            healthValue = list
        } catch (ignored: Exception) {
        }
    }

    private fun categoryCounts(): IntArray = intArrayOf(
        adsCountValue, trackerCountValue, malwareCountValue, adultCountValue,
        piracyCountValue, gamblingCountValue, datingCountValue, socialCountValue,
        otherCountValue,
    )

    private fun saveMeta(total: Int, counts: IntArray, updated: Long, results: List<Health>) {
        val meta = java.util.Properties()
        meta.setProperty("updated", updated.toString())
        meta.setProperty("total", total.toString())
        for (i in META_KEYS.indices) {
            meta.setProperty(META_KEYS[i], counts[i].toString())
        }
        var i = 0
        for (h in results) {
            meta.setProperty(
                "health.${i++}",
                h.url + "|" + (if (h.ok) "1" else "0") + "|" +
                    h.count + "|" + h.error.replace("|", "/") + "|" + h.at,
            )
        }
        val file = File(dir, META_FILE)
        val temp = File(dir, "$META_FILE.tmp")
        try {
            BufferedOutputStream(FileOutputStream(temp)).use { out ->
                meta.store(out, "Hole Shield desktop gravity metadata")
            }
        } catch (ignored: Exception) {
            return
        }
        try {
            Files.move(
                temp.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (ignored: Exception) {
        }
    }

    private fun saveGravity(hashes: LongArray, flags: IntArray) {
        val file = File(dir, GRAVITY_FILE)
        val temp = File(dir, "$GRAVITY_FILE.tmp")
        try {
            DataOutputStream(
                BufferedOutputStream(FileOutputStream(temp)),
            ).use { out ->
                out.write("HSGRAV2".toByteArray(StandardCharsets.US_ASCII))
                out.writeInt(hashes.size)
                for (hash in hashes) out.writeLong(hash)
                for (flag in flags) out.writeInt(flag)
            }
        } catch (e: Exception) {
            lastErrorText = "Could not save gravity: ${e.message}"
            return
        }
        try {
            Files.move(
                temp.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (ignored: Exception) {
        }
    }

    fun check(host: String?): Decision = check(host, null)

    /** Full decision for one lookup. Allow rules win over block rules. */
    fun check(host: String?, client: String?): Decision {
        val h = normalize(host)
        if (h.isEmpty() || !h.contains(".")) return Decision.NONE

        val clientDecision = checkClient(client, h)
        if (clientDecision !== Decision.NONE) return clientDecision

        val exactAllow = if (exactAllowed.contains(h)) h else null
        if (exactAllow != null) return Decision.allow(exactAllow)
        val wildAllow = findSubdomain(wildcardAllowed, h)
        if (wildAllow != null) return Decision.allow("*.$wildAllow")
        val reAllow = findRegex(regexAllowed, h)
        if (reAllow != null) return Decision.allow("/$reAllow/")

        if (SystemUpdateDomains.contains(h)) {
            if (exactBlocked.contains(h)) return Decision.block(h, "custom", "Custom")
            val wildBlock = findSubdomain(wildcardBlocked, h)
            if (wildBlock != null) {
                return Decision.block("*.$wildBlock", "wildcard", "Custom")
            }
            val reBlock = findRegex(regexBlocked, h)
            if (reBlock != null) return Decision.block("/$reBlock/", "regex", "Custom")
            return Decision.allow("system update")
        }

        val g = gravityValue
        val mask = categoryMaskValue
        val flags = g.flagsOf(Gravity.hash(h))
        if ((flags and mask) != 0) {
            return Decision.block(h, "gravity", categoryName(flags))
        }
        if (blockSubdomains) {
            val parent = findGravitySuffix(g, mask, h)
            if (parent != null) {
                val parentFlags = g.flagsOf(Gravity.hash(parent))
                if ((parentFlags and mask) != 0) {
                    return Decision.block(
                        "*.$parent", "gravity (subdomain)",
                        categoryName(parentFlags),
                    )
                }
            }
        }
        val exactBlock = if (exactBlocked.contains(h)) h else null
        if (exactBlock != null) return Decision.block(exactBlock, "custom", "Custom")
        val wildBlock = findSubdomain(wildcardBlocked, h)
        if (wildBlock != null) return Decision.block("*.$wildBlock", "wildcard", "Custom")
        val reBlock = findRegex(regexBlocked, h)
        if (reBlock != null) return Decision.block("/$reBlock/", "regex", "Custom")
        return Decision.NONE
    }

    private fun checkClient(client: String?, host: String): Decision {
        if (client.isNullOrEmpty()) return Decision.NONE
        val all = clientRulesValue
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

    // ------------------------------------------------------------- custom rules

    fun addRule(allow: Boolean, kind: Int, value: String?): Boolean {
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
        val current = if (allow) prefs.customAllowed() else prefs.customBlocked()
        if (containsRule(current, entry)) return true
        prefs.set(if (allow) "customAllowed" else "customBlocked", append(current, entry))
        prefs.save()
        reloadRules()
        return true
    }

    fun removeRule(allow: Boolean, kind: Int, value: String?): Boolean {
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
        val current = if (allow) prefs.customAllowed() else prefs.customBlocked()
        val updated = removeLine(current, entry)
        if (updated == current) return false
        prefs.set(if (allow) "customAllowed" else "customBlocked", updated)
        prefs.save()
        reloadRules()
        return true
    }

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

    fun blockedCount(): Int =
        activeGravityCount + exactBlocked.size + wildcardBlocked.size +
            regexBlocked.size

    /** Active gravity index size; custom rules are counted separately. */
    fun gravityActiveCount(): Int = activeGravityCount

    private fun refreshCounts() {
        val g = gravityValue
        val mask = categoryMaskValue
        activeGravityCount = g.activeSize(mask)
        val c = g.primaryCounts(CATEGORY_PRIORITY, mask)
        adsCountValue = c[0]
        malwareCountValue = c[1]
        trackerCountValue = c[2]
        adultCountValue = c[3]
        piracyCountValue = c[4]
        gamblingCountValue = c[5]
        datingCountValue = c[6]
        socialCountValue = c[7]
        otherCountValue = c[8]
    }

    /** False when a configured source belongs to a category switched off. */
    private fun sourceEnabled(url: String): Boolean =
        when (Blocklists.categoryOf(url)) {
            Blocklists.CATEGORY_ADS -> prefs.categoryEnabled("ads")
            Blocklists.CATEGORY_TRACKERS -> prefs.categoryEnabled("trackers")
            Blocklists.CATEGORY_MALWARE -> prefs.categoryEnabled("malware")
            Blocklists.CATEGORY_ADULT -> prefs.categoryEnabled("adult")
            Blocklists.CATEGORY_PIRACY -> prefs.categoryEnabled("piracy")
            Blocklists.CATEGORY_GAMBLING -> prefs.categoryEnabled("gambling")
            Blocklists.CATEGORY_DATING -> prefs.categoryEnabled("dating")
            Blocklists.CATEGORY_SOCIAL -> prefs.categoryEnabled("social")
            else -> true
        }

    fun gravityCount(): Int = maxOf(gravityCountValue, gravityValue.size())

    fun allowedCount(): Int =
        exactAllowed.size + wildcardAllowed.size + regexAllowed.size

    fun adsCount(): Int = adsCountValue

    fun trackerCount(): Int = trackerCountValue

    fun malwareCount(): Int = malwareCountValue

    fun adultCount(): Int = adultCountValue

    fun piracyCount(): Int = piracyCountValue

    fun gamblingCount(): Int = gamblingCountValue

    fun datingCount(): Int = datingCountValue

    fun socialCount(): Int = socialCountValue

    fun otherCount(): Int = otherCountValue

    fun lastUpdate(): Long = lastUpdateValue

    fun isUpdating(): Boolean = updatingValue

    fun fetchProgress(): MutableMap<String, ListFetchProgress.State> =
        fetchProgressState.snapshot()

    fun lastError(): String = lastErrorText

    fun health(): List<Health> = healthValue

    fun listUrls(): MutableList<String> = parseUrls(prefs.blocklistUrls())

    fun addListUrl(url: String?) {
        val value = (url ?: "").trim()
        if (!value.startsWith("http://") && !value.startsWith("https://")) return
        val urls = listUrls()
        if (urls.contains(value)) return
        urls.add(value)
        prefs.set("blocklistUrls", urls.joinToString("\n"))
        prefs.save()
    }

    fun removeListUrl(index: Int) {
        val urls = listUrls()
        if (index < 0 || index >= urls.size) return
        urls.removeAt(index)
        prefs.set("blocklistUrls", urls.joinToString("\n"))
        prefs.save()
    }

    // --------------------------------------------------------------- updates

    @Synchronized
    fun updateBlocklists(progress: Progress?, done: Runnable?) {
        if (updatingValue) return
        updatingValue = true
        val worker = Thread({
            try {
                runUpdate(progress)
            } catch (e: Throwable) {
                lastErrorText = e.message ?: e.toString()
            } finally {
                fetchProgressState.clear()
                updatingValue = false
                done?.run()
            }
        }, "gravity-update")
        worker.isDaemon = true
        worker.start()
    }

    private fun runUpdate(progress: Progress?) {
        lastErrorText = ""
        // Keep the configured tier authoritative so preset updates and new
        // list sources are picked up by the next gravity refresh.
        for (key in Blocklists.CATEGORY_KEYS) {
            if (prefs.categoryEnabled(key) &&
                Blocklists.hasAny(prefs.blocklistUrls(), Blocklists.allUrls(key))
            ) {
                prefs.set(
                    "blocklistUrls",
                    Blocklists.applyLevel(
                        prefs.blocklistUrls(), key, prefs.categoryLevel(key),
                    ),
                )
            }
        }
        prefs.save()
        val urls = ArrayList<String>()
        for (url in listUrls()) {
            val enabled = sourceEnabled(url)
            fetchProgressState.set(
                url,
                if (enabled) ListFetchProgress.State.QUEUED else ListFetchProgress.State.SKIPPED,
            )
            if (enabled) urls.add(url)
        }
        if (urls.isEmpty()) {
            lastErrorText = "Add at least one blocklist source first."
            return
        }
        val total = urls.size
        val pool = Executors.newFixedThreadPool(minOf(4, total))
        val completed = AtomicInteger()
        val futures = ArrayList<java.util.concurrent.Future<SourceResult>>()
        for (url in urls) {
            futures.add(
                pool.submit(Callable<SourceResult> {
                    fetchProgressState.set(url, ListFetchProgress.State.FETCHING)
                    val result = downloadSource(url)
                    fetchProgressState.set(
                        url,
                        if (result.ok) {
                            ListFetchProgress.State.DOWNLOADED
                        } else {
                            ListFetchProgress.State.FAILED
                        },
                    )
                    result
                }),
            )
        }
        val buffers = Array(CATEGORY_BITS.size) { LongBuffer(4096) }
        val results = ArrayList<Health>()
        var succeeded = 0
        try {
            for (i in futures.indices) {
                val result = futures[i].get()
                completed.incrementAndGet()
                results.add(result.health)
                if (result.ok && result.hashes.isNotEmpty()) {
                    succeeded++
                    val category = categoryIndex(Blocklists.categoryOf(result.url))
                    for (hash in result.hashes) buffers[category].add(hash)
                }
                progress?.progress(
                    "Downloaded ${completed.get()} of $total",
                    completed.get(), total,
                )
            }
        } catch (e: Exception) {
            lastErrorText = "List download failed: ${e.message}"
        } finally {
            pool.shutdownNow()
        }

        if (succeeded == 0) {
            if (lastErrorText.isEmpty()) {
                lastErrorText = "No blocklist source could be downloaded."
            }
            saveMeta(gravityCountValue, categoryCounts(), lastUpdateValue, results)
            healthValue = results
            return
        }

        // Merge the small bundled seed into the ads category. Keep it ahead of
        // the downloaded ad lists so the fair cap never truncates it.
        var seedHashes = LongArray(0)
        try {
            val input = FilterEngine::class.java.getResourceAsStream("/seed-blocklist.txt")
            if (input != null) {
                input.use { stream ->
                    val seed = LongBuffer(4096)
                    BufferedReader(
                        InputStreamReader(stream, StandardCharsets.UTF_8),
                    ).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            val domain = HostsParser.parseLine(line)
                            if (domain.isNotEmpty()) seed.add(Gravity.hash(domain))
                        }
                    }
                    seedHashes = seed.toArray()
                }
            }
        } catch (ignored: Exception) {
        }
        val downloadedAds = buffers[0].toArray()
        val adsWithSeed = LongArray(seedHashes.size + downloadedAds.size)
        System.arraycopy(seedHashes, 0, adsWithSeed, 0, seedHashes.size)
        System.arraycopy(
            downloadedAds, 0, adsWithSeed, seedHashes.size,
            downloadedAds.size,
        )

        val raw: Array<LongArray?> = arrayOf(
            adsWithSeed, buffers[1].toArray(), buffers[2].toArray(),
            buffers[3].toArray(), buffers[4].toArray(), buffers[5].toArray(),
            buffers[6].toArray(), buffers[7].toArray(), buffers[8].toArray(),
        )
        val capEnabled = prefs.getBool("gravityCapEnabled", true)
        val cap = prefs.getInt("gravityCap", 1510000)
        val limit = if (capEnabled && cap > 0) cap else heapSafeLimit()
        // Deduplicate each list before the guard is applied, then let the merge
        // charge a domain that appears in several categories only once.
        for (i in raw.indices) {
            raw[i] = Gravity.clean(raw[i])
        }
        val fresh = Gravity.buildFair(raw, CATEGORY_BITS, limit, CATEGORY_PRIORITY)
        saveGravity(fresh.hashes(), fresh.flags())

        gravityValue = fresh
        gravityCountValue = fresh.size()
        refreshCounts()
        lastUpdateValue = System.currentTimeMillis()
        lastErrorText = ""
        healthValue = results
        saveMeta(gravityCountValue, categoryCounts(), lastUpdateValue, results)
    }

    private fun downloadSource(url: String): SourceResult {
        val at = System.currentTimeMillis()
        val buffer = LongBuffer(4096)
        var connection: HttpURLConnection? = null
        try {
            val opened = URL(url).openConnection() as HttpURLConnection
            connection = opened
            opened.connectTimeout = 15000
            opened.readTimeout = 30000
            opened.instanceFollowRedirects = true
            opened.setRequestProperty(
                "User-Agent", "Hole-Shield-Desktop/" + DesktopApp.VERSION,
            )
            opened.setRequestProperty("Accept", "text/plain,*/*")
            val code = opened.responseCode
            if (code < 200 || code >= 300) {
                return SourceResult(
                    url, false, LongArray(0),
                    Health(url, false, 0, "HTTP $code", at),
                )
            }
            val raw: InputStream = opened.inputStream.let { stream ->
                val encoding = opened.contentEncoding
                if (encoding != null &&
                    encoding.lowercase(Locale.US).contains("gzip")
                ) {
                    GZIPInputStream(stream)
                } else {
                    stream
                }
            }
            BufferedReader(
                InputStreamReader(raw, StandardCharsets.UTF_8),
            ).use { reader ->
                var bytes = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    bytes += line.length + 1
                    if (bytes > MAX_DOWNLOAD_BYTES) {
                        return SourceResult(
                            url, false, LongArray(0),
                            Health(url, false, 0, "list too large", at),
                        )
                    }
                    val domain = HostsParser.parseLine(line)
                    if (domain.isNotEmpty()) buffer.add(Gravity.hash(domain))
                }
            }
            val hashes = Gravity.clean(buffer.toArray())
            return SourceResult(
                url, true, hashes,
                Health(url, true, hashes.size, "", at),
            )
        } catch (e: Exception) {
            return SourceResult(
                url, false, LongArray(0),
                Health(
                    url, false, 0,
                    e.message ?: e.toString(), at,
                ),
            )
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val EXACT = 0
        const val WILDCARD = 1
        const val REGEX = 2

        private const val MAX_DOMAINS = 1510000
        private const val MAX_DOWNLOAD_BYTES = 128 * 1024 * 1024
        private const val MAX_REGEX = 500
        private const val GRAVITY_FILE = "gravity.bin"
        private const val META_FILE = "gravity.properties"

        private val META_KEYS = arrayOf(
            "ads", "trackers", "malware", "adult", "piracy",
            "gambling", "dating", "social", "other",
        )
        private val CATEGORY_BITS = intArrayOf(
            Gravity.ADS, Gravity.TRACKERS, Gravity.MALWARE, Gravity.ADULT,
            Gravity.PIRACY, Gravity.GAMBLING, Gravity.DATING, Gravity.SOCIAL,
            Gravity.OTHER,
        )

        /** Counting order, matching the labels returned by [categoryName]. */
        private val CATEGORY_PRIORITY = intArrayOf(
            Gravity.ADS, Gravity.MALWARE, Gravity.TRACKERS, Gravity.ADULT,
            Gravity.PIRACY, Gravity.GAMBLING, Gravity.DATING, Gravity.SOCIAL,
            Gravity.OTHER,
        )

        @JvmStatic
        fun parseUrls(text: String?): MutableList<String> {
            val out = LinkedHashSet<String>()
            if (text != null) {
                for (raw in text.split("\n")) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    if (line.startsWith("http://") || line.startsWith("https://")) {
                        out.add(line)
                    }
                }
            }
            return ArrayList(out)
        }

        @JvmStatic
        fun normalize(host: String?): String {
            if (host == null) return ""
            var h = host.trim().lowercase(Locale.US)
            if (h.endsWith(".")) h = h.substring(0, h.length - 1)
            return h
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

        private fun readCustom(
            text: String?,
            allow: Boolean,
            exact: MutableSet<String>,
            wildcard: MutableSet<String>,
            regex: MutableList<Compiled>,
        ) {
            if (text == null) return
            for (raw in text.split("\n")) {
                var line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (line.startsWith("/") && line.endsWith("/") && line.length > 1) {
                    if (regex.size >= MAX_REGEX) continue
                    val source = line.substring(1, line.length - 1)
                    try {
                        regex.add(Compiled(Pattern.compile(source), source))
                    } catch (ignored: Exception) {
                    }
                    continue
                }
                val wild = line.startsWith("*.")
                if (wild) line = line.substring(2)
                val domain = HostsParser.normalizeDomain(line)
                if (domain.isEmpty()) continue
                if (wild) wildcard.add(domain) else exact.add(domain)
            }
        }

        private fun parseClientRules(text: String?): Map<String, ClientRules> {
            if (text.isNullOrBlank()) return Collections.emptyMap()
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
                val rules = out.getOrPut(ip) { ClientRules() }
                if (allow) {
                    (if (wildcard) rules.wildcardAllowed else rules.allowed).add(domain)
                } else {
                    (if (wildcard) rules.wildcardBlocked else rules.blocked).add(domain)
                }
            }
            return out
        }

        private fun findGravitySuffix(g: Gravity, mask: Int, host: String): String? {
            if (g.size() == 0) return null
            var cur = host
            while (cur.contains(".")) {
                val dot = cur.indexOf('.')
                if (dot < 0) break
                cur = cur.substring(dot + 1)
                if (!cur.contains(".")) break
                if ((g.flagsOf(Gravity.hash(cur)) and mask) != 0) return cur
            }
            return null
        }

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

        /** Ceiling for the merged index when the user disables the size limit. */
        private fun heapSafeLimit(): Int {
            val heap = Runtime.getRuntime().maxMemory()
            val reserve = 256L * 1024 * 1024
            val budget = maxOf(heap - reserve, 256L * 1024 * 1024)
            val limit = budget / 48
            if (limit > Int.MAX_VALUE) return Int.MAX_VALUE
            return maxOf(1_000_000L, limit).toInt()
        }

        private fun categoryIndex(category: Int): Int = when (category) {
            Blocklists.CATEGORY_TRACKERS -> 1
            Blocklists.CATEGORY_MALWARE -> 2
            Blocklists.CATEGORY_ADULT -> 3
            Blocklists.CATEGORY_PIRACY -> 4
            Blocklists.CATEGORY_GAMBLING -> 5
            Blocklists.CATEGORY_DATING -> 6
            Blocklists.CATEGORY_SOCIAL -> 7
            Blocklists.CATEGORY_OTHER -> 8
            else -> 0
        }

        private fun parseHealthLine(line: String?): Health? {
            if (line == null) return null
            val f = line.split('|')
            if (f.size < 5) return null
            return try {
                Health(f[0], f[1] == "1", f[2].toInt(), f[3], f[4].toLong())
            } catch (e: Exception) {
                null
            }
        }

        private fun parseLong(value: String?): Long {
            return try {
                (value ?: "").trim().toLong()
            } catch (e: Exception) {
                0L
            }
        }
    }
}
