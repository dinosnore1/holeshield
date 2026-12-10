package com.dino.holeshield

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Dashboard statistics. Query history lives in [QueryDb]; every counter, chart
 * and page is derived from those retained rows and covers the same rolling
 * 30-day window. Only the small "recently blocked" list is cached in memory,
 * because it feeds the home screen and notification.
 */
object Stats {

    private const val FILE = "holeshield_stats"
    private const val RECENT_KEY = "recent"
    private const val TOTALS_KEY = "window_totals"
    private const val UNIQUE_DOMAINS_KEY = "unique_domains"
    private const val UNIQUE_CLIENTS_KEY = "unique_clients"

    @JvmField
    val LOG_DIR = "querylog"

    @JvmField
    val LOG_LEGACY = "query_log.tsv"

    private const val RECENT_MAX = 40

    /** Upper bound for exports and web paging through the on-disk history. */
    @JvmField
    val EXPORT_MAX = 20000

    private const val HISTORY_MAX = 30
    private const val HOURLY_MAX = HISTORY_MAX * 24

    private const val TOTAL_TTL = 1000L

    /**
     * The rolling 30-day totals need a full table scan, which is slow on TV
     * hardware. Keep them for a poll interval instead of rescanning on every
     * dashboard request.
     */
    private const val WINDOW_TTL = 15000L
    private const val CHART_TTL = 15000L
    private const val TOP_TTL = 30000L

    private var windowTotals: LongArray? = null
    private var windowAt: Long = 0
    private var windowGen: Long = 0
    private var windowRefreshing = false
    private var warmContext: Context? = null
    private var lastTotalsWrite: Long = 0
    private var dayTotals: LongArray? = null
    private var dayAt: Long = 0
    private val cached: MutableMap<String, Any> = HashMap()
    private val cachedAt: MutableMap<String, Long> = HashMap()
    private val cacheRefreshing: MutableSet<String> = HashSet()
    private var cacheGen: Long = 0

    class Blocked(
        @JvmField val name: String,
        @JvmField var at: Long,
    )

    class Entry(
        at: Long,
        client: String?,
        domain: String?,
        type: Int,
        status: String?,
        upstream: String?,
        rcode: Int,
        ms: Long,
        rule: String?,
        category: String?,
        blocked: Boolean,
        cached: Boolean,
    ) {
        @JvmField val at: Long = at
        @JvmField val client: String = client ?: ""
        @JvmField val domain: String = domain ?: ""
        @JvmField val type: Int = type
        @JvmField val status: String = status ?: ""
        @JvmField val upstream: String = upstream ?: ""
        @JvmField val rcode: Int = rcode
        @JvmField val ms: Long = ms
        @JvmField val rule: String = rule ?: ""
        @JvmField val category: String = category ?: ""
        @JvmField val blocked: Boolean = blocked
        @JvmField val cached: Boolean = cached

        constructor(
            at: Long,
            client: String?,
            domain: String?,
            type: Int,
            status: String?,
            upstream: String?,
            rcode: Int,
            ms: Long,
            rule: String?,
            blocked: Boolean,
            cached: Boolean,
        ) : this(at, client, domain, type, status, upstream, rcode, ms, rule, "", blocked, cached)

        fun typeName(): String = DnsPacket.typeName(type)
    }

    class Bucket(
        @JvmField val start: Long,
        @JvmField val queries: Long,
        @JvmField val blocked: Long,
    )

    class Top(
        @JvmField val key: String,
        @JvmField val count: Int,
    )

    class RollingTotals(values: LongArray) {
        @JvmField val queries: Long = values[0]
        @JvmField val blocked: Long = values[1]
        @JvmField val cached: Long = values[2]
        @JvmField val forwarded: Long = values[3]
        @JvmField val errors: Long = values[4]
        @JvmField val allowed: Long = values[5]

        fun rate(): Double = if (queries == 0L) 0.0 else 100.0 * blocked / queries
    }

    private val recent: java.util.ArrayDeque<Blocked> = java.util.ArrayDeque()
    private var lastSave: Long = 0

    @JvmStatic
    @Synchronized
    fun load(c: Context) {
        val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val saved = p.getString(RECENT_KEY, "")
        synchronized(recent) {
            recent.clear()
            if (!saved.isNullOrEmpty()) {
                for (line in saved.split("\n")) {
                    val bar = line.indexOf('|')
                    if (bar <= 0 || bar + 1 >= line.length) continue
                    try {
                        val at = line.substring(0, bar).toLong()
                        recent.addLast(Blocked(line.substring(bar + 1), at))
                    } catch (ignored: NumberFormatException) {
                    }
                    if (recent.size >= RECENT_MAX) break
                }
            }
        }
        QueryDb.open(c)
        invalidate()
        warmContext = c.applicationContext ?: c
        restoreWindow(p)
        restoreCount(p, UNIQUE_DOMAINS_KEY, "unique:domain")
        restoreCount(p, UNIQUE_CLIENTS_KEY, "unique:client")
    }

    /**
     * The first dashboard load after a restart would otherwise wait for a full
     * scan. Start from the last known totals and let the background refresh
     * replace them.
     */
    private fun restoreWindow(p: SharedPreferences) {
        if (windowTotals != null) return
        val saved = p.getString(TOTALS_KEY, "")
        if (saved.isNullOrEmpty()) return
        val f = saved.split(",")
        if (f.size != 7) return
        try {
            val values = LongArray(6)
            for (i in values.indices) values[i] = f[i].toLong()
            val at = f[6].toLong()
            val now = System.currentTimeMillis()
            // Ignore old or clock-skewed snapshots; a future timestamp would
            // otherwise keep the window from ever refreshing.
            if (at <= 0 || at > now || now - at > 24L * 60L * 60L * 1000L) return
            windowTotals = values
            windowAt = at
        } catch (ignored: NumberFormatException) {
        }
    }

    private fun persistWindow() {
        val c = warmContext
        val t = windowTotals
        val now = System.currentTimeMillis()
        if (c == null || t == null || now - lastTotalsWrite < 300000L) return
        lastTotalsWrite = now
        try {
            c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putString(
                    TOTALS_KEY,
                    "${t[0]},${t[1]},${t[2]},${t[3]},${t[4]},${t[5]},$windowAt",
                )
                .apply()
        } catch (ignored: Exception) {
        }
    }

    /**
     * Unique domain and client counts are another slow scan on TV hardware.
     * Restore them alongside the totals so the first summary after a restart
     * can paint while the recount runs in the background.
     */
    private fun restoreCount(p: SharedPreferences, prefKey: String, cacheKey: String) {
        val saved = p.getString(prefKey, "")
        if (saved.isNullOrEmpty()) return
        val comma = saved.indexOf(',')
        if (comma <= 0) return
        try {
            val value = saved.substring(0, comma).toInt()
            val at = saved.substring(comma + 1).toLong()
            val now = System.currentTimeMillis()
            if (value < 0 || at <= 0 || at > now ||
                now - at > 24L * 60L * 60L * 1000L
            ) {
                return
            }
            cached[cacheKey] = listOf(Top("", value))
            cachedAt[cacheKey] = at
        } catch (ignored: NumberFormatException) {
        }
    }

    private fun persistCount(prefKey: String, value: Int, at: Long) {
        val c = warmContext ?: return
        try {
            c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putString(prefKey, "$value,$at").apply()
        } catch (ignored: Exception) {
        }
    }

    /** Parses one TSV row; also used when importing the older log files. */
    @JvmStatic
    fun parseLogLine(line: String): Entry? {
        val f = line.split('\t')
        if (f.size < 9) return null
        return try {
            Entry(
                f[0].toLong(), f[1], f[2],
                f[3].toInt(), f[4], f[5], f[6].toInt(),
                f[7].toLong(), f[8], if (f.size >= 10) f[9] else "",
                if (f.size >= 12) f[10] == "1" else f[4] == "BLOCKED",
                if (f.size >= 12) f[11] == "1" else f[4] == "CACHED",
            )
        } catch (ignored: Exception) {
            null
        }
    }

    private fun invalidate() {
        windowGen++
        windowRefreshing = false
        windowTotals = null
        dayTotals = null
        cached.clear()
        cachedAt.clear()
        cacheGen++
    }

    @JvmStatic
    @Synchronized
    fun save(c: Context?) {
        if (c == null) return
        val list = StringBuilder()
        synchronized(recent) {
            for (b in recent) {
                list.append(b.at).append('|').append(b.name).append('\n')
            }
        }
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(RECENT_KEY, list.toString())
            .apply()
        lastSave = System.currentTimeMillis()
    }

    @JvmStatic
    fun onQuery(e: Entry?) {
        if (e == null) return
        QueryDb.insert(e)
        if (e.blocked && e.domain.isNotEmpty()) {
            val nowMs = System.currentTimeMillis()
            synchronized(recent) {
                val it = recent.iterator()
                while (it.hasNext()) {
                    val old = it.next()
                    if (old.name == e.domain && nowMs - old.at < 60000L) {
                        it.remove()
                        break
                    }
                }
                recent.addFirst(Blocked(e.domain, nowMs))
                while (recent.size > RECENT_MAX) recent.removeLast()
            }
        }
    }

    /** Compatibility helper for callers that only know block/allow. */
    @JvmStatic
    fun onQuery(wasBlocked: Boolean, name: String?) {
        onQuery(
            Entry(
                System.currentTimeMillis(), "this device", name,
                DnsPacket.TYPE_A, if (wasBlocked) "BLOCKED" else "FORWARDED",
                "local", 0, 0L, "", wasBlocked, false,
            ),
        )
    }

    /**
     * Rolling totals are served from the last scan while a new one runs in the
     * background, so a dashboard refresh never waits on a full table scan.
     */
    @Synchronized
    private fun window(): LongArray {
        val now = System.currentTimeMillis()
        if (windowTotals == null) {
            windowTotals = QueryDb.rollingTotals(now - ReverseLogReader.RETENTION_MS)
            windowAt = System.currentTimeMillis()
            persistWindow()
            return windowTotals!!
        }
        if (now - windowAt > WINDOW_TTL && !windowRefreshing) {
            windowGen++
            refreshWindow(windowGen)
        }
        return windowTotals!!
    }

    private fun refreshWindow(gen: Long) {
        windowRefreshing = true
        val worker = Thread({
            var fresh: LongArray? = null
            try {
                fresh = QueryDb.rollingTotals(
                    System.currentTimeMillis() - ReverseLogReader.RETENTION_MS,
                )
            } catch (ignored: Exception) {
            }
            synchronized(Stats) {
                if (gen == windowGen) {
                    if (fresh != null) {
                        windowTotals = fresh
                        windowAt = System.currentTimeMillis()
                        persistWindow()
                    } else {
                        windowAt = System.currentTimeMillis()
                    }
                    windowRefreshing = false
                }
            }
        }, "stats-window")
        worker.isDaemon = true
        worker.start()
    }

    @Synchronized
    private fun todayTotals(): LongArray {
        val now = System.currentTimeMillis()
        if (dayTotals == null || now - dayAt > TOTAL_TTL) {
            dayTotals = QueryDb.totals(QueryDb.startOfDay(now))
            dayAt = System.currentTimeMillis()
        }
        return dayTotals!!
    }

    @JvmStatic
    fun queries(): Long = window()[0]

    @JvmStatic
    fun rollingTotals(): RollingTotals = RollingTotals(window())

    @JvmStatic
    fun blocked(): Long = window()[1]

    @JvmStatic
    fun cached(): Long = window()[2]

    @JvmStatic
    fun forwarded(): Long = window()[3]

    @JvmStatic
    @Synchronized
    fun todayQueries(): Long = todayTotals()[0]

    @JvmStatic
    @Synchronized
    fun todayBlocked(): Long = todayTotals()[1]

    @JvmStatic
    @Synchronized
    fun todayRate(): Double {
        val t = todayTotals()
        return if (t[0] == 0L) 0.0 else 100.0 * t[1] / t[0]
    }

    @JvmStatic
    @Synchronized
    fun uniqueDomains(): Int = uniqueCount("unique:domain", UNIQUE_DOMAINS_KEY, "domain")

    @JvmStatic
    @Synchronized
    fun clientCount(): Int = uniqueCount("unique:client", UNIQUE_CLIENTS_KEY, "client")

    /**
     * Serve the last count while a background recount runs. The scan takes
     * seconds on TV hardware, and blocking on it made every summary request
     * after the cache expired look hung.
     */
    @Suppress("UNCHECKED_CAST")
    private fun uniqueCount(cacheKey: String, prefKey: String, column: String): Int {
        val now = System.currentTimeMillis()
        val at = cachedAt[cacheKey]
        val saved = cached[cacheKey] as? List<Top>
        if (at != null && saved != null && saved.isNotEmpty()) {
            if (now - at > TOP_TTL) refreshCount(cacheKey, prefKey, column)
            return saved[0].count
        }
        val value = QueryDb.unique(column, now - ReverseLogReader.RETENTION_MS)
        val done = System.currentTimeMillis()
        cached[cacheKey] = listOf(Top("", value))
        cachedAt[cacheKey] = done
        persistCount(prefKey, value, done)
        return value
    }

    private fun refreshCount(cacheKey: String, prefKey: String, column: String) {
        if (!cacheRefreshing.add(cacheKey)) return
        val gen = cacheGen
        val worker = Thread({
            var value = -1
            try {
                value = QueryDb.unique(
                    column,
                    System.currentTimeMillis() - ReverseLogReader.RETENTION_MS,
                )
            } catch (ignored: Exception) {
            }
            synchronized(Stats) {
                cacheRefreshing.remove(cacheKey)
                if (gen == cacheGen && value >= 0) {
                    val at = System.currentTimeMillis()
                    cached[cacheKey] = listOf(Top("", value))
                    cachedAt[cacheKey] = at
                    persistCount(prefKey, value, at)
                }
            }
        }, "stats-count")
        worker.isDaemon = true
        worker.start()
    }

    @JvmStatic
    fun recent(): MutableList<Blocked> {
        return synchronized(recent) { ArrayList(recent) }
    }

    @JvmStatic
    @Synchronized
    fun log(limit: Int): MutableList<Entry> {
        val max = maxOf(0, minOf(EXPORT_MAX, limit))
        return QueryDb.page(0, max, null, "", "", "")
    }

    @JvmStatic
    fun logPage(
        start: Int,
        length: Int,
        blocked: Boolean?,
        client: String?,
        domain: String?,
        search: String?,
    ): MutableList<Entry> = QueryDb.page(start, length, blocked, client, domain, search)

    private fun topSince(): Long = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS

    @Suppress("UNCHECKED_CAST")
    private fun <T> cache(key: String, ttl: Long, load: () -> List<T>): List<T> {
        val now = System.currentTimeMillis()
        val at = cachedAt[key]
        if (at != null && now - at <= ttl && cached.containsKey(key)) {
            return cached[key] as List<T>
        }
        val value = load()
        cached[key] = value as Any
        cachedAt[key] = System.currentTimeMillis()
        return value
    }

    @JvmStatic
    @Synchronized
    fun topDomains(blockedOnly: Boolean, limit: Int): List<Top> {
        return cache("domains:$blockedOnly:$limit", TOP_TTL) {
            QueryDb.top(
                "domain", "domain <> '' AND blocked = " + if (blockedOnly) "1" else "0",
                topSince(), limit,
            )
        }
    }

    @JvmStatic
    @Synchronized
    fun topClients(limit: Int): List<Top> {
        return cache("clients:$limit", TOP_TTL) {
            QueryDb.top("client", "client <> ''", topSince(), limit)
        }
    }

    @JvmStatic
    @Synchronized
    fun queryTypes(): List<Top> {
        return cache("types", TOP_TTL) {
            val counts = HashMap<String, Int>()
            for (t in QueryDb.top("type", "1=1", topSince(), 64)) {
                try {
                    val name = DnsPacket.typeName(t.key.toInt())
                    counts[name] = (counts[name] ?: 0) + t.count
                } catch (ignored: NumberFormatException) {
                }
            }
            sort(counts, 16)
        }
    }

    @JvmStatic
    @Synchronized
    fun topUpstreams(limit: Int): List<Top> {
        return cache("upstreams:$limit", TOP_TTL) {
            QueryDb.top(
                "CASE WHEN upstream='' THEN 'none' ELSE upstream END", "1=1",
                topSince(), limit,
            )
        }
    }

    /** Queries and blocked counts per local hour, oldest first. */
    @JvmStatic
    @Synchronized
    fun hourly(hours: Int): List<Bucket> {
        val count = maxOf(1, minOf(HOURLY_MAX, hours))
        return cache("hourly:$count", CHART_TTL) { QueryDb.hourly(count) }
    }

    /** Live chart: per-minute buckets for the last [minutes] minutes. */
    @JvmStatic
    @Synchronized
    fun live(minutes: Int): List<Bucket> {
        val count = maxOf(1, minOf(120, minutes))
        val cal = Calendar.getInstance()
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val current = cal.timeInMillis
        val start = current - (count - 1) * 60000L
        return cache("live:$current", 500L) { QueryDb.live(start, count) }
    }

    /** Daily chart for the last [days] days, including today. */
    @JvmStatic
    @Synchronized
    fun daily(days: Int): List<Bucket> {
        val count = maxOf(1, minOf(HISTORY_MAX, days))
        return cache("daily:$count", CHART_TTL) { QueryDb.daily(count) }
    }

    /** Chart buckets for the dashboard range selector. */
    @JvmStatic
    @Synchronized
    fun chart(range: String?): List<Bucket> {
        val value = (range ?: "24h").lowercase(Locale.US)
        if (value == "live") return live(30)
        if (value == "week") return daily(7)
        if (value == "month") return daily(30)
        return hourly(24)
    }

    /** Blocked queries grouped by the category that matched. */
    @JvmStatic
    @Synchronized
    fun categoryCounts(): List<Top> {
        return cache("categories", TOP_TTL) {
            QueryDb.top(
                "CASE WHEN category='' THEN 'Gravity' ELSE category END",
                "blocked = 1", topSince(), 16,
            )
        }
    }

    /** Newest-first query log as JSON, for backup/export. */
    @JvmStatic
    @Synchronized
    @Throws(Exception::class)
    fun exportLog(): JSONArray {
        val arr = JSONArray()
        for (e in log(EXPORT_MAX)) {
            val o = JSONObject()
            o.put("at", e.at)
            o.put("client", e.client)
            o.put("domain", e.domain)
            o.put("type", e.type)
            o.put("status", e.status)
            o.put("upstream", e.upstream)
            o.put("rcode", e.rcode)
            o.put("ms", e.ms)
            o.put("rule", e.rule)
            o.put("category", e.category)
            o.put("blocked", e.blocked)
            o.put("cached", e.cached)
            arr.put(o)
        }
        return arr
    }

    /** Merges query history from a backup without replacing the live history. */
    @JvmStatic
    @Synchronized
    fun importLog(c: Context?, arr: JSONArray?) {
        if (c != null) QueryDb.open(c)
        val parsed = ArrayList<Entry>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                parsed.add(
                    Entry(
                        o.optLong("at", System.currentTimeMillis()),
                        o.optString("client", ""), o.optString("domain", ""),
                        o.optInt("type", DnsPacket.TYPE_A),
                        o.optString("status", "FORWARDED"),
                        o.optString("upstream", ""), o.optInt("rcode", 0),
                        o.optLong("ms", 0L), o.optString("rule", ""),
                        o.optString("category", ""),
                        o.optBoolean("blocked", false),
                        o.optBoolean("cached", false),
                    ),
                )
            }
        }
        QueryDb.restore(parsed)
        invalidate()
        save(c)
    }

    private fun sort(counts: Map<String, Int>, limit: Int): MutableList<Top> {
        val list = ArrayList<Top>()
        for ((key, value) in counts) {
            list.add(Top(key, value))
        }
        list.sortWith(compareByDescending<Top> { it.count }.thenBy { it.key })
        if (limit > 0 && list.size > limit) {
            return ArrayList(list.subList(0, limit))
        }
        return list
    }

    @JvmStatic
    @Synchronized
    fun clearLog(c: Context?) {
        if (c != null) QueryDb.open(c)
        QueryDb.deleteAll()
        synchronized(recent) {
            recent.clear()
        }
        invalidate()
        save(c)
    }

    @JvmStatic
    @Synchronized
    fun reset(c: Context?) {
        if (c != null) QueryDb.open(c)
        QueryDb.deleteAll()
        synchronized(recent) {
            recent.clear()
        }
        invalidate()
        save(c)
    }

    @JvmStatic
    @Synchronized
    fun maybeSave(c: Context?): Boolean {
        if (System.currentTimeMillis() - lastSave > 30000L) {
            save(c)
            return true
        }
        return false
    }
}
