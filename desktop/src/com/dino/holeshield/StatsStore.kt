package com.dino.holeshield

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Calendar
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.ToLongFunction
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Thread-safe query log, counters and chart history for the desktop app. */
internal class StatsStore(private val dir: File) {

    companion object {
        /** Entries kept in memory for the live chart and the recent list. */
        const val LOG_MAX = 2000

        /** Upper bound for exports and web paging through the on-disk history. */
        const val EXPORT_MAX = 20000

        private const val COUNTER_COUNT = 6

        /** Rolling window for the counters and charts. */
        private const val HISTORY_MAX = 30 * 24
        private const val DAILY_MAX = 30
        private val WRITE_LOCK = java.lang.Object()
        private const val SAVE_DELAY_MS = 5000L

        private fun scan(file: File, cutoff: Long, sink: Consumer<Entry>) {
            try {
                val rawInput: java.io.InputStream = if (file.name.endsWith(".gz")) {
                    GZIPInputStream(FileInputStream(file))
                } else {
                    FileInputStream(file)
                }
                rawInput.use { stream ->
                    BufferedReader(
                        InputStreamReader(stream, StandardCharsets.UTF_8),
                    ).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            val entry = parseLogLine(line)
                            if (entry != null && entry.at >= cutoff) sink.accept(entry)
                        }
                    }
                }
            } catch (ignored: Exception) {
            }
        }

        private fun count(bucket: LongArray, e: Entry) {
            bucket[0]++
            if (e.blocked) bucket[1]++
            if (e.cached) bucket[2]++
            if (!e.blocked && !e.cached && e.status != "ERROR") bucket[3]++
            if (e.status == "ERROR") bucket[4]++
            if (!e.blocked && (e.rcode == 0 || e.rcode == 3) &&
                (e.status == "ALLOWED" || e.status == "CACHED" || e.status == "FORWARDED")
            ) {
                bucket[5]++
            }
        }

        private fun sort(map: Map<String, Int>, count: Int): MutableList<Top> {
            val entries = ArrayList(map.entries)
            entries.sortWith(compareByDescending<Map.Entry<String, Int>> { it.value })
            val out = ArrayList<Top>()
            for (entry in entries) {
                if (out.size >= maxOf(1, count)) break
                out.add(Top(entry.key, entry.value))
            }
            return out
        }

        @Throws(Exception::class)
        private fun writeLogEntry(writer: BufferedWriter, e: Entry) {
            writer.write(e.at.toString())
            writer.write("\t")
            writer.write(escape(e.client))
            writer.write("\t")
            writer.write(escape(e.domain))
            writer.write("\t")
            writer.write(e.type.toString())
            writer.write("\t")
            writer.write(escape(e.status))
            writer.write("\t")
            writer.write(escape(e.upstream))
            writer.write("\t")
            writer.write(e.rcode.toString())
            writer.write("\t")
            writer.write(e.ms.toString())
            writer.write("\t")
            writer.write(escape(e.rule))
            writer.write("\t")
            writer.write(escape(e.category))
            writer.write("\t")
            writer.write(if (e.blocked) "1" else "0")
            writer.write("\t")
            writer.write(if (e.cached) "1" else "0")
            writer.write("\n")
        }

        private fun parseLogLine(line: String?): Entry? {
            if (line == null) return null
            val f = line.split('\t')
            if (f.size < 12) return null
            return try {
                Entry(
                    parseLong(f[0]), unescape(f[1]), unescape(f[2]),
                    parseLong(f[3]).toInt(), unescape(f[4]), unescape(f[5]),
                    parseLong(f[6]).toInt(), parseLong(f[7]), unescape(f[8]),
                    unescape(f[9]), f[10] == "1", f[11] == "1",
                )
            } catch (ignored: Exception) {
                null
            }
        }

        private fun readNewest(file: File, limit: Int): ArrayDeque<Entry> {
            val page = ReverseLogReader.page<Entry?>(
                listOf(file),
                0, limit,
                System.currentTimeMillis() - ReverseLogReader.RETENTION_MS,
                Function { line -> parseLogLine(line) },
                ToLongFunction { it!!.at },
                Predicate { true },
            )
            val deque = ArrayDeque<Entry>()
            for (entry in page) {
                if (entry != null) deque.addLast(entry)
            }
            return deque
        }

        private fun dayFromFile(name: String): String? {
            if (name.length < 14) return null
            if (!name.endsWith(".tsv") && !name.endsWith(".tsv.gz")) return null
            return name.substring(0, 10)
        }

        @Throws(IOException::class)
        private fun replaceFile(source: Path, target: File) {
            var last: IOException? = null
            var attempt = 0
            while (attempt < 3) {
                try {
                    try {
                        Files.move(
                            source, target.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    } catch (e: AtomicMoveNotSupportedException) {
                        Files.move(
                            source, target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    } catch (e: FileAlreadyExistsException) {
                        Files.move(
                            source, target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                    return
                } catch (e: IOException) {
                    last = e
                }
                try {
                    Thread.sleep(50L)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                attempt++
            }
            // Rewrite in place; the rename may be blocked while the file itself is writable.
            try {
                Files.newInputStream(source).use { input ->
                    FileOutputStream(target, false).use { out ->
                        input.transferTo(out)
                    }
                }
            } catch (e: IOException) {
                if (last != null) e.addSuppressed(last)
                throw e
            }
        }

        private fun writeFile(file: File, text: String) {
            val temp = File(file.parentFile, file.name + ".tmp")
            try {
                BufferedWriter(
                    OutputStreamWriter(FileOutputStream(temp), StandardCharsets.UTF_8),
                ).use { writer ->
                    writer.write(text)
                }
            } catch (ignored: Exception) {
                return
            }
            try {
                Files.move(
                    temp.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: Exception) {
                try {
                    Files.move(
                        temp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (ignored: Exception) {
                }
            }
        }

        private fun csv(value: String?): String {
            val s = value ?: ""
            if (s.contains(',') || s.contains('"') || s.contains('\n')) {
                return "\"" + s.replace("\"", "\"\"") + "\""
            }
            return s
        }

        private fun escape(value: String?): String {
            if (value == null) return ""
            return value.replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r")
        }

        private fun unescape(value: String?): String {
            if (value == null) return ""
            val out = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c != '\\' || i + 1 >= value.length) {
                    out.append(c)
                    i++
                    continue
                }
                val next = value[++i]
                when (next) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    else -> out.append(next)
                }
                i++
            }
            return out.toString()
        }

        private fun parseLong(value: String?): Long {
            return try {
                (value ?: "").trim().toLong()
            } catch (e: Exception) {
                0L
            }
        }
    }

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

    private val hourFormat = SimpleDateFormat("yyyy-MM-dd-HH", Locale.US)
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val logDeque: ArrayDeque<Entry> = ArrayDeque()
    private val hourly: LinkedHashMap<String, LongArray> = LinkedHashMap()
    private val daily: LinkedHashMap<String, LongArray> = LinkedHashMap()
    private val domainCounts: HashMap<String, Int> = HashMap()
    private val clientCounts: HashMap<String, Int> = HashMap()
    private val typeCounts: HashMap<String, Int> = HashMap()
    private val upstreamCounts: HashMap<String, Int> = HashMap()
    private val categoryCounts: HashMap<String, Int> = HashMap()

    private var legacyTotal: Long = 0
    private var legacyBlocked: Long = 0
    private var legacyCached: Long = 0
    private var legacyForwarded: Long = 0
    private var legacyErrors: Long = 0
    private var legacySeen = false
    private var logDir: File? = null
    private var logWriter: BufferedWriter? = null
    private var logWriterDay = ""
    private var logDirty = false
    private val boundary = ReverseLogReader.BoundaryCache()
    private var saveQueued = false
    private var saver: ScheduledExecutorService? = null

    @Synchronized
    fun load() {
        AppDirs.ensureDir(dir)
        val stats = File(dir, "stats.txt")
        var version = 1
        if (stats.isFile) {
            try {
                BufferedReader(
                    InputStreamReader(FileInputStream(stats), StandardCharsets.UTF_8),
                ).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val f = line.split(" ", limit = 4)
                        if (f.size < 2) continue
                        if (f[0] == "V" && f.size >= 2) {
                            version = parseLong(f[1]).toInt()
                        } else if ((f[0] == "C" && version < 2) || f[0] == "L") {
                            val n = f[1].split(",")
                            if (n.size >= 5) {
                                legacyTotal = parseLong(n[0])
                                legacyBlocked = parseLong(n[1])
                                legacyCached = parseLong(n[2])
                                legacyForwarded = parseLong(n[3])
                                legacyErrors = parseLong(n[4])
                                legacySeen = true
                            }
                        }
                    }
                }
            } catch (ignored: Exception) {
            }
        }

        openLog()
        loadLogTail()
        rebuildFromRecords()
        trimHistory()
        if (saver == null) {
            startSaver()
            saver?.scheduleWithFixedDelay(
                { pruneLogFiles() }, 15, 15, TimeUnit.MINUTES,
            )
        }
    }

    /**
     * Rebuilds the daily and hourly counters and the top lists from the
     * retained rows. Legacy aggregates without matching history must not enter
     * the rolling totals.
     */
    private fun rebuildFromRecords() {
        val dayCounts = HashMap<String, LongArray>()
        val hourCounts = HashMap<String, LongArray>()
        daily.clear()
        hourly.clear()
        domainCounts.clear()
        clientCounts.clear()
        typeCounts.clear()
        upstreamCounts.clear()
        categoryCounts.clear()
        val cutoff = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS
        if (logDir != null) {
            for (file in logFilesNewestFirst()) {
                scan(file, cutoff) { e ->
                    val dayKey = dayFormat.format(Date(e.at))
                    val d = dayCounts.getOrPut(dayKey) { LongArray(COUNTER_COUNT) }
                    count(d, e)
                    val hourKey = hourFormat.format(Date(e.at))
                    val h = hourCounts.getOrPut(hourKey) { LongArray(2) }
                    h[0]++
                    if (e.blocked) h[1]++
                    index(e)
                }
            }
        }
        daily.putAll(dayCounts)
        hourly.putAll(hourCounts)
    }

    @Synchronized
    fun record(entry: Entry) {
        if (Retention.expired(entry.at, System.currentTimeMillis())) return
        logDeque.addFirst(entry)
        while (logDeque.size > LOG_MAX) logDeque.removeLast()
        index(entry)
        appendLog(entry)

        val now = entry.at
        val hourKey = hourFormat.format(Date(now))
        val hour = hourly.getOrPut(hourKey) { LongArray(2) }
        hour[0]++
        if (entry.blocked) hour[1]++

        count(bucketForDay(dayFormat.format(Date(now))), entry)

        queueSave()
    }

    private fun bucketForDay(key: String): LongArray =
        daily.getOrPut(key) { LongArray(COUNTER_COUNT) }

    /**
     * Writes soon on a background thread. Lookups call this for every query,
     * so it must never wait for the disk; bursts collapse into one write.
     */
    private fun queueSave() {
        if (saveQueued) return
        saveQueued = true
        if (saver == null) startSaver()
        saver?.schedule({ save() }, SAVE_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun startSaver() {
        saver = Executors.newSingleThreadScheduledExecutor { runnable ->
            val thread = Thread(runnable, "stats-save")
            thread.isDaemon = true
            thread
        }
    }

    private fun index(e: Entry) {
        if (e.domain.isNotEmpty()) {
            if (domainCounts.size < 40000) {
                domainCounts[e.domain] = (domainCounts[e.domain] ?: 0) + 1
            }
        }
        if (e.client.isNotEmpty() &&
            (clientCounts.size < 5000 || clientCounts.containsKey(e.client))
        ) {
            clientCounts[e.client] = (clientCounts[e.client] ?: 0) + 1
        }
        val typeName = e.typeName()
        typeCounts[typeName] = (typeCounts[typeName] ?: 0) + 1
        if (e.upstream.isNotEmpty()) {
            upstreamCounts[e.upstream] = (upstreamCounts[e.upstream] ?: 0) + 1
        }
        if (e.blocked) {
            val key = if (e.category.isEmpty()) "Gravity" else e.category
            categoryCounts[key] = (categoryCounts[key] ?: 0) + 1
        }
    }

    private fun trimHistory() {
        val dayCutoff = dayFormat.format(
            Date(System.currentTimeMillis() - ReverseLogReader.RETENTION_MS),
        )
        val days = daily.keys.iterator()
        while (days.hasNext()) {
            if (days.next() >= dayCutoff) continue
            days.remove()
        }

        val hourCal = Calendar.getInstance()
        hourCal.add(Calendar.HOUR_OF_DAY, -(HISTORY_MAX - 1))
        val hourCutoff = hourFormat.format(hourCal.time)
        val hours = hourly.keys.iterator()
        while (hours.hasNext()) {
            if (hours.next() >= hourCutoff) continue
            hours.remove()
        }
        while (hourly.size > HISTORY_MAX) {
            val first = hourly.keys.iterator().next()
            hourly.remove(first)
        }
    }

    private fun windowSum(index: Int): Long {
        val cutoff = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS
        var sum = 0L
        val firstDay: String
        val files: List<File>
        synchronized(this) {
            firstDay = dayFormat.format(Date(cutoff))
            for ((key, value) in daily) {
                if (key > firstDay) sum += value[index]
            }
            if (!daily.containsKey(firstDay)) return sum
            files = logFilesNewestFirst()
        }
        return sum + boundary.get<Entry?>(
            files, firstDay, cutoff, index, COUNTER_COUNT,
            Function { line -> parseLogLine(line) },
            ToLongFunction { it!!.at },
            java.util.function.BiConsumer { totals, entry -> count(totals, entry!!) },
        )
    }

    fun queries(): Long = windowSum(0)

    fun blocked(): Long = windowSum(1)

    fun cached(): Long = windowSum(2)

    fun forwarded(): Long = windowSum(3)

    fun errors(): Long = windowSum(4)

    fun allowed(): Long = windowSum(5)

    @Synchronized
    fun todayQueries(): Long {
        val value = daily[dayFormat.format(Date())]
        return value?.get(0) ?: 0L
    }

    @Synchronized
    fun todayBlocked(): Long {
        val value = daily[dayFormat.format(Date())]
        return value?.get(1) ?: 0L
    }

    @Synchronized
    fun uniqueDomains(): Int = domainCounts.size

    @Synchronized
    fun clientCount(): Int = clientCounts.size

    fun rate(): Double {
        val total = queries()
        return if (total == 0L) 0.0 else blocked() * 100.0 / total
    }

    @Synchronized
    fun log(limit: Int): MutableList<Entry> {
        val max = maxOf(0, minOf(EXPORT_MAX, limit))
        val cutoff = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS
        if (max <= logDeque.size || logDir == null) {
            val out = ArrayList<Entry>(minOf(max, logDeque.size))
            for (e in logDeque) {
                if (out.size >= max) break
                if (e.at < cutoff) continue
                out.add(e)
            }
            return out
        }
        flushLog()
        val out = ArrayList<Entry>(minOf(max, 4096))
        for (file in logFilesNewestFirst()) {
            val part = readNewest(file, max - out.size)
            out.addAll(part)
            if (out.size >= max) break
        }
        return out
    }

    fun logPage(start: Int, length: Int, filter: Predicate<Entry>): MutableList<Entry> {
        val files: List<File>
        val cutoff = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS
        synchronized(this) {
            flushLog()
            files = logFilesNewestFirst()
        }
        val page = ReverseLogReader.page<Entry?>(
            files, start, length, cutoff,
            Function { line -> parseLogLine(line) },
            ToLongFunction { it!!.at },
            Predicate { entry ->
                entry != null && filter.test(entry)
            },
        )
        val out = ArrayList<Entry>()
        for (entry in page) {
            if (entry != null) out.add(entry)
        }
        return out
    }

    @Synchronized
    fun topDomains(blockedOnly: Boolean, count: Int): MutableList<Top> {
        val map = HashMap<String, Int>()
        for (e in logDeque) {
            if (e.blocked != blockedOnly) continue
            map[e.domain] = (map[e.domain] ?: 0) + 1
        }
        return sort(map, count)
    }

    @Synchronized
    fun topClients(count: Int): MutableList<Top> = sort(clientCounts, count)

    @Synchronized
    fun queryTypes(): MutableList<Top> = sort(typeCounts, 16)

    @Synchronized
    fun topUpstreams(count: Int): MutableList<Top> = sort(upstreamCounts, count)

    @Synchronized
    fun categoryCounts(): MutableList<Top> = sort(categoryCounts, 16)

    @Synchronized
    fun chart(range: String?): MutableList<Bucket> {
        val value = (range ?: "24h").lowercase(Locale.US)
        if (value == "live") return live(30)
        if (value == "week") return dailyBuckets(7)
        if (value == "month") return dailyBuckets(30)
        return hourlyBuckets(24)
    }

    private fun live(minutes: Int): MutableList<Bucket> {
        val count = maxOf(1, minOf(120, minutes))
        val cal = Calendar.getInstance()
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val current = cal.timeInMillis
        val minuteMs = 60000L
        val start = current - (count - 1) * minuteMs
        val q = LongArray(count)
        val b = LongArray(count)
        for (e in logDeque) {
            if (e.at < start || e.at > current + minuteMs) continue
            val index = ((e.at - start) / minuteMs).toInt()
            if (index < 0 || index >= count) continue
            q[index]++
            if (e.blocked) b[index]++
        }
        val out = ArrayList<Bucket>(count)
        for (i in 0 until count) {
            out.add(Bucket(start + i * minuteMs, q[i], b[i]))
        }
        return out
    }

    private fun hourlyBuckets(hours: Int): MutableList<Bucket> {
        val count = maxOf(1, minOf(HISTORY_MAX, hours))
        val cal = Calendar.getInstance()
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.HOUR_OF_DAY, -(count - 1))
        val out = ArrayList<Bucket>(count)
        for (i in 0 until count) {
            val key = hourFormat.format(cal.time)
            val value = hourly[key]
            out.add(
                Bucket(
                    cal.timeInMillis,
                    value?.get(0) ?: 0L, value?.get(1) ?: 0L,
                ),
            )
            cal.add(Calendar.HOUR_OF_DAY, 1)
        }
        return out
    }

    private fun dailyBuckets(days: Int): MutableList<Bucket> {
        val count = maxOf(1, minOf(DAILY_MAX, days))
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.DAY_OF_YEAR, -(count - 1))
        val out = ArrayList<Bucket>(count)
        for (i in 0 until count) {
            val key = dayFormat.format(cal.time)
            val value = daily[key]
            out.add(
                Bucket(
                    cal.timeInMillis,
                    value?.get(0) ?: 0L, value?.get(1) ?: 0L,
                ),
            )
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }

    @Synchronized
    fun exportCsv(blockedFilter: Boolean, filterBlocked: Boolean, search: String?): String {
        val mode = if (filterBlocked) {
            if (blockedFilter) 1 else 2
        } else {
            0
        }
        return exportCsv(mode, search)
    }

    /** mode: 0 all, 1 blocked only, 2 allowed only. */
    @Synchronized
    fun exportCsv(mode: Int, search: String?): String {
        val out = StringBuilder()
        out.append("time,client,domain,type,status,upstream,rcode,ms,rule,category\n")
        val needle = (search ?: "").lowercase(Locale.US)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        for (e in log(EXPORT_MAX)) {
            if (mode == 1 && !e.blocked) continue
            if (mode == 2 && e.blocked) continue
            if (needle.isNotEmpty() &&
                !e.domain.lowercase(Locale.US).contains(needle) &&
                !e.client.lowercase(Locale.US).contains(needle)
            ) {
                continue
            }
            out.append(csv(fmt.format(Date(e.at)))).append(',')
                .append(csv(e.client)).append(',')
                .append(csv(e.domain)).append(',')
                .append(csv(e.typeName())).append(',')
                .append(csv(e.status)).append(',')
                .append(csv(e.upstream)).append(',')
                .append(csv(DnsPacket.rcodeName(e.rcode))).append(',')
                .append(e.ms).append(',')
                .append(csv(e.rule)).append(',')
                .append(csv(e.category)).append('\n')
        }
        return out.toString()
    }

    @Synchronized
    fun exportJson(blockedFilter: Boolean, filterBlocked: Boolean, search: String?): Json.Arr {
        val arr = Json.Arr()
        val needle = (search ?: "").lowercase(Locale.US)
        for (e in log(EXPORT_MAX)) {
            if (filterBlocked && e.blocked != blockedFilter) continue
            if (needle.isNotEmpty() &&
                !e.domain.lowercase(Locale.US).contains(needle) &&
                !e.client.lowercase(Locale.US).contains(needle)
            ) {
                continue
            }
            val o = Json.Obj()
                .put("time", e.at / 1000.0)
                .put("client", e.client)
                .put("domain", e.domain)
                .put("type", e.typeName())
                .put("status", e.status)
                .put("upstream", e.upstream)
                .put("rcode", DnsPacket.rcodeName(e.rcode))
                .put("ms", e.ms)
                .put("rule", e.rule)
                .put("category", e.category)
                .put("blocked", e.blocked)
            arr.add(o)
        }
        return arr
    }

    fun save() {
        val summary: String
        synchronized(this) {
            saveQueued = false
            trimHistory()
            flushLog()
            summary = summaryText()
        }
        synchronized(WRITE_LOCK) {
            AppDirs.ensureDir(dir)
            writeFile(File(dir, "stats.txt"), summary)
        }
    }

    private fun summaryText(): String {
        val out = StringBuilder()
        out.append("V 2\n")
        // Keep undated legacy totals for reference without attributing them to today.
        if (legacySeen) {
            out.append("L $legacyTotal,$legacyBlocked,$legacyCached,$legacyForwarded,$legacyErrors\n")
        }
        for ((key, value) in hourly) {
            out.append("H $key ${value[0]},${value[1]}\n")
        }
        for ((key, value) in daily) {
            out.append("D $key ${value[0]},${value[1]},${value[2]},${value[3]},${value[4]}\n")
        }
        return out.toString()
    }

    /** Opens (and if needed migrates) the date-partitioned query log. */
    private fun openLog() {
        closeLogWriter()
        val directory = File(dir, "querylog")
        logDir = directory
        val legacy = File(dir, "query_log.tsv")
        val initialized = ReverseLogReader.initialize<Entry?>(
            directory, legacy,
            System.currentTimeMillis() - ReverseLogReader.RETENTION_MS,
            Function { line -> parseLogLine(line) },
            ToLongFunction { it!!.at },
            Function { entry -> dayFormat.format(Date(entry!!.at)) },
            ReverseLogReader.RowWriter { writer, entry ->
                writeLogEntry(writer, entry!!)
            },
        )
        if (!initialized) {
            System.err.println("Hole Shield: could not initialize query history")
            logDir = null
            return
        }
        pruneLogFiles()
    }

    /** Fills the in-memory ring from the newest entries on disk. */
    private fun loadLogTail() {
        logDeque.clear()
        if (logDir == null) return
        for (file in logFilesNewestFirst()) {
            val part = readNewest(file, LOG_MAX - logDeque.size)
            if (part.isEmpty()) continue
            for (e in part) {
                logDeque.addLast(e)
                index(e)
            }
            if (logDeque.size >= LOG_MAX) break
        }
    }

    private fun appendLog(e: Entry) {
        if (logDir == null) return
        val key = dayFormat.format(Date(e.at))
        try {
            if (logWriter == null || key != logWriterDay) {
                closeLogWriter()
                logWriter = BufferedWriter(
                    OutputStreamWriter(
                        FileOutputStream(File(logDir, "$key.tsv"), true),
                        StandardCharsets.UTF_8,
                    ),
                )
                logWriterDay = key
            }
            writeLogEntry(logWriter!!, e)
            logDirty = true
        } catch (ex: Exception) {
            closeLogWriter()
        }
    }

    private fun flushLog() {
        val writer = logWriter ?: return
        if (!logDirty) return
        try {
            writer.flush()
            logDirty = false
        } catch (ignored: Exception) {
        }
    }

    private fun closeLogWriter() {
        logWriter?.let { writer ->
            try {
                writer.close()
            } catch (ignored: Exception) {
            }
            logWriter = null
        }
        logWriterDay = ""
        logDirty = false
    }

    /** Newest day first. */
    private fun logFilesNewestFirst(): MutableList<File> {
        val files = ArrayList<File>()
        val directory = logDir ?: return files
        val all = directory.listFiles() ?: return files
        val byDay = java.util.TreeMap<String, File>(Collections.reverseOrder())
        for (f in all) {
            val name = f.name
            val key = dayFromFile(name) ?: continue
            byDay[key + (if (name.endsWith(".gz")) "a" else "b")] = f
        }
        files.addAll(byDay.values)
        return files
    }

    /** Deletes expired days and trims the one partition spanning the cutoff. */
    private fun pruneLogFiles() {
        val files: List<File>
        synchronized(this) {
            trimHistory()
            files = logFilesNewestFirst()
        }
        val cutoff = Retention.cutoff(System.currentTimeMillis())
        val firstDay = Retention.dayKey(cutoff)
        for (file in files) {
            val key = dayFromFile(file.name) ?: continue
            if (key < firstDay) {
                synchronized(this) {
                    if (key != logWriterDay) file.delete()
                }
            } else if (key == firstDay) {
                trimBoundaryFile(file, key, cutoff)
            }
        }
    }

    private fun trimBoundaryFile(file: File, key: String, cutoff: Long) {
        var tmp: Path? = null
        try {
            val length = file.length()
            val gzip = file.name.endsWith(".gz")
            tmp = Files.createTempFile(file.parentFile.toPath(), "query-trim-", ".tmp")
            var expired = false
            val rawInput: java.io.InputStream = FileInputStream(file)
            rawInput.use { fileInput ->
                val readerInput: java.io.InputStream =
                    if (gzip) GZIPInputStream(fileInput) else fileInput
                BufferedReader(
                    InputStreamReader(readerInput, StandardCharsets.UTF_8),
                ).use { reader ->
                    val rawOut: java.io.OutputStream = Files.newOutputStream(tmp)
                    rawOut.use { fileOutput ->
                        val writerOutput: java.io.OutputStream =
                            if (gzip) GZIPOutputStream(fileOutput) else fileOutput
                        BufferedWriter(
                            OutputStreamWriter(writerOutput, StandardCharsets.UTF_8),
                        ).use { writer ->
                            while (true) {
                                val line = reader.readLine() ?: break
                                val entry = parseLogLine(line)
                                if (entry != null && entry.at < cutoff) {
                                    expired = true
                                } else {
                                    writer.write(line)
                                    writer.newLine()
                                }
                            }
                        }
                    }
                }
            }
            synchronized(this) {
                if (expired && key != logWriterDay && file.length() == length) {
                    replaceFile(tmp, file)
                }
            }
        } catch (e: IOException) {
            System.err.println(
                "Hole Shield: could not trim query partition ${file.name}: " +
                    e.javaClass.simpleName + (e.message?.let { " $it" } ?: ""),
            )
        } finally {
            tmp?.toFile()?.delete()
        }
    }

    private fun deleteLogFiles() {
        val directory = logDir ?: return
        val all = directory.listFiles() ?: return
        for (f in all) f.delete()
    }

    @Synchronized
    fun clear() {
        closeLogWriter()
        deleteLogFiles()
        logDeque.clear()
        hourly.clear()
        daily.clear()
        domainCounts.clear()
        clientCounts.clear()
        typeCounts.clear()
        upstreamCounts.clear()
        categoryCounts.clear()
        legacyTotal = 0
        legacyBlocked = 0
        legacyCached = 0
        legacyForwarded = 0
        legacyErrors = 0
        legacySeen = false
        save()
    }
}
