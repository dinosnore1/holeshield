package com.dino.holeshield

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

/**
 * Indexed SQLite store for DNS query history. It is the source of truth for
 * the rolling counters, charts and paged history; nothing is kept in a
 * separate counter file that could drift from the records.
 */
object QueryDb {

    private const val NAME = "queries.db"
    private const val VERSION = 4
    private const val MIGRATION_BATCH = 500
    private val MAINTENANCE_MS = 15L * 60 * 1000

    private val COLUMNS = "at,client,domain,type,status,upstream," +
        "rcode,ms,rule,category,blocked,cached"
    private val INSERT = "INSERT INTO queries (" + COLUMNS +
        ",day,hour,origin) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"

    private var helper: Db? = null
    private var app: Context? = null
    private var started = false
    private val pending: java.util.ArrayDeque<Stats.Entry> = java.util.ArrayDeque()
    private var writing = false
    private val QUEUE = java.lang.Object()
    private val WRITE = java.lang.Object()
    private const val PENDING_MAX = 20000
    private val queueDropsCounter = AtomicLong()
    private val writeFailuresCounter = AtomicLong()

    private class Db(context: Context) : SQLiteOpenHelper(
        context.applicationContext, NAME, null, VERSION,
    ) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE queries (" +
                    "id INTEGER PRIMARY KEY," +
                    "at INTEGER NOT NULL," +
                    "day TEXT NOT NULL," +
                    "hour TEXT NOT NULL," +
                    "client TEXT NOT NULL," +
                    "domain TEXT NOT NULL," +
                    "type INTEGER NOT NULL," +
                    "status TEXT NOT NULL DEFAULT ''," +
                    "upstream TEXT NOT NULL DEFAULT ''," +
                    "rcode INTEGER NOT NULL DEFAULT 0," +
                    "ms INTEGER NOT NULL DEFAULT 0," +
                    "rule TEXT NOT NULL DEFAULT ''," +
                    "category TEXT NOT NULL DEFAULT ''," +
                    "blocked INTEGER NOT NULL DEFAULT 0," +
                    "cached INTEGER NOT NULL DEFAULT 0," +
                    "origin INTEGER NOT NULL DEFAULT 0)",
            )
            db.execSQL("CREATE INDEX queries_at ON queries(at)")
            db.execSQL("CREATE INDEX queries_day ON queries(day)")
            db.execSQL("CREATE INDEX queries_hour ON queries(hour)")
            db.execSQL("CREATE INDEX queries_domain ON queries(domain)")
            db.execSQL("CREATE INDEX queries_client ON queries(client)")
            db.execSQL("CREATE INDEX queries_blocked ON queries(blocked, at)")
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("INSERT INTO meta VALUES ('migrated','0')")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE queries ADD COLUMN origin INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 4) {
                // Row-level uniqueness is wrong here: bursts can record the
                // same domain, type and millisecond more than once. Drop the
                // index an unreleased build created.
                db.execSQL("DROP INDEX IF EXISTS queries_unique")
            }
        }
    }

    @JvmStatic
    @Synchronized
    fun open(context: Context?) {
        if (context == null) return
        app = context.applicationContext
        if (helper == null) helper = Db(app!!)
        helper!!.getWritableDatabase()
        if (!started) {
            started = true
            startWriter()
            startMaintenance()
            val migration = Thread({ migrateIfNeeded() }, "query-migrate")
            migration.isDaemon = true
            migration.start()
        }
    }

    /** Never blocks DNS: the record is queued for the writer thread. */
    @JvmStatic
    fun insert(e: Stats.Entry?) {
        if (e == null) return
        synchronized(QUEUE) {
            if (pending.size >= PENDING_MAX) {
                pending.removeFirst()
                queueDropsCounter.incrementAndGet()
            }
            pending.addLast(e)
            QUEUE.notifyAll()
        }
    }

    private fun startWriter() {
        val thread = Thread({
            loop@ while (true) {
                val batch = ArrayList<Stats.Entry>()
                synchronized(QUEUE) {
                    while (pending.isEmpty()) {
                        try {
                            QUEUE.wait()
                        } catch (e: InterruptedException) {
                            break@loop
                        }
                    }
                    while (!pending.isEmpty() && batch.size < 500) {
                        batch.add(pending.removeFirst())
                    }
                    writing = true
                }
                try {
                    synchronized(WRITE) {
                        write(batch)
                    }
                } catch (e: RuntimeException) {
                    if (writeFailuresCounter.getAndAdd(batch.size.toLong()) == 0L) {
                        android.util.Log.w(
                            "HoleShield", "Could not persist a batch of queries", e,
                        )
                    }
                } finally {
                    synchronized(QUEUE) {
                        writing = false
                        QUEUE.notifyAll()
                    }
                }
            }
        }, "query-writer")
        thread.isDaemon = true
        thread.start()
    }

    private fun write(batch: ArrayList<Stats.Entry>) {
        val db = helper!!.getWritableDatabase()
        db.beginTransaction()
        try {
            db.compileStatement(INSERT).use { statement ->
                for (e in batch) {
                    bind(statement, e, 0)
                    statement.executeInsert()
                }
                db.setTransactionSuccessful()
            }
        } finally {
            db.endTransaction()
        }
    }

    @JvmStatic
    fun queueDrops(): Long = queueDropsCounter.get()

    @JvmStatic
    fun writeFailures(): Long = writeFailuresCounter.get()

    /** Waits briefly for queued records so reads see the same data as writes. */
    @JvmStatic
    fun flush() {
        val deadline = System.currentTimeMillis() + 2000L
        synchronized(QUEUE) {
            while ((!pending.isEmpty() || writing) &&
                System.currentTimeMillis() < deadline
            ) {
                try {
                    QUEUE.wait(5L)
                } catch (e: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun bind(s: SQLiteStatement, e: Stats.Entry, origin: Int) {
        s.bindLong(1, e.at)
        s.bindString(2, e.client)
        s.bindString(3, e.domain)
        s.bindLong(4, e.type.toLong())
        s.bindString(5, e.status)
        s.bindString(6, e.upstream)
        s.bindLong(7, e.rcode.toLong())
        s.bindLong(8, e.ms)
        s.bindString(9, e.rule)
        s.bindString(10, e.category)
        s.bindLong(11, if (e.blocked) 1L else 0L)
        s.bindLong(12, if (e.cached) 1L else 0L)
        s.bindString(13, dayKey(e.at))
        s.bindString(14, hourKey(e.at))
        s.bindLong(15, origin.toLong())
    }

    @JvmStatic
    fun dayKey(at: Long): String = Retention.dayKey(at)

    @JvmStatic
    fun hourKey(at: Long): String = Retention.hourKey(at)

    /** Start of the local day that contains [at]. */
    @JvmStatic
    fun startOfDay(at: Long): Long = Retention.startOfDay(at)

    /** Totals for a time range, computed from the rows. */
    @JvmStatic
    fun totals(since: Long): LongArray = totals(since, Long.MAX_VALUE)

    @JvmStatic
    fun rollingTotals(since: Long): LongArray {
        // Retention keeps nearly the whole table in this window. A sequential
        // scan avoids a table lookup for every row visited through queries_at.
        return totals(since, Long.MAX_VALUE, "queries NOT INDEXED")
    }

    /** Totals between [from] and [to], computed from the rows. */
    @JvmStatic
    fun totals(from: Long, to: Long): LongArray = totals(from, to, "queries")

    @Synchronized
    private fun totals(from: Long, to: Long, table: String): LongArray {
        val out = LongArray(6)
        if (helper == null) return out
        flush()
        try {
            val db = helper!!.readableDatabase
            db.rawQuery(
                "SELECT COUNT(*)," +
                    "COALESCE(SUM(blocked),0)," +
                    "COALESCE(SUM(cached),0)," +
                    "COALESCE(SUM(CASE WHEN status='FORWARDED' OR status='ALLOWED'" +
                    " THEN 1 ELSE 0 END),0)," +
                    "COALESCE(SUM(CASE WHEN status='ERROR' THEN 1 ELSE 0 END),0)," +
                    "COALESCE(SUM(CASE WHEN blocked=0 AND status IN ('ALLOWED','CACHED','FORWARDED')" +
                    " AND rcode IN (0,3) THEN 1 ELSE 0 END),0)" +
                    " FROM $table WHERE at >= ? AND at < ?",
                arrayOf(from.toString(), to.toString()),
            ).use { c ->
                if (c.moveToFirst()) {
                    for (i in out.indices) out[i] = c.getLong(i)
                }
            }
        } catch (ignored: Exception) {
        }
        return out
    }

    @JvmStatic
    @Synchronized
    fun count(): Long {
        if (helper == null) return 0
        flush()
        return try {
            helper!!.readableDatabase
                .rawQuery("SELECT COUNT(*) FROM queries", null)
                .use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        } catch (e: Exception) {
            0
        }
    }

    /** Filter in SQLite, then return only the requested newest-first page. */
    @JvmStatic
    @Synchronized
    fun page(
        offset: Int,
        limit: Int,
        blocked: Boolean?,
        client: String?,
        domain: String?,
        search: String?,
    ): MutableList<Stats.Entry> {
        val out = ArrayList<Stats.Entry>()
        if (helper == null || limit <= 0) return out
        flush()
        val clientFilter = client ?: ""
        val domainFilter = domain ?: ""
        val searchFilter = search ?: ""
        val sql = StringBuilder("SELECT ").append(COLUMNS)
            .append(" FROM queries WHERE at >= ?")
        val args = ArrayList<String>()
        args.add(Retention.cutoff(System.currentTimeMillis()).toString())
        if (blocked != null) {
            sql.append(" AND blocked = ?")
            args.add(if (blocked) "1" else "0")
        }
        if (clientFilter.isNotEmpty()) {
            sql.append(" AND instr(lower(client), ?) > 0")
            args.add(clientFilter)
        }
        if (domainFilter.isNotEmpty()) {
            sql.append(" AND instr(lower(domain), ?) > 0")
            args.add(domainFilter)
        }
        if (searchFilter.isNotEmpty()) {
            sql.append(" AND (instr(lower(domain), ?) > 0 OR instr(lower(client), ?) > 0")
            args.add(searchFilter)
            args.add(searchFilter)
            if ("this device".contains(searchFilter)) {
                addClients(sql, args, DnsEngine.DEVICE_CLIENTS)
            }
            if ("localhost".contains(searchFilter)) {
                addClients(sql, args, DnsEngine.LOOPBACK_CLIENTS)
            }
            sql.append(")")
        }
        sql.append(" ORDER BY at DESC, id DESC LIMIT ? OFFSET ?")
        args.add(limit.toString())
        args.add(maxOf(0, offset).toString())
        helper!!.readableDatabase
            .rawQuery(sql.toString(), args.toTypedArray())
            .use { c ->
                while (c.moveToNext()) out.add(read(c))
            }
        return out
    }

    private fun addClients(sql: StringBuilder, args: MutableList<String>, clients: Array<String>) {
        sql.append(" OR client IN (")
        for (i in clients.indices) {
            if (i > 0) sql.append(',')
            sql.append('?')
            args.add(clients[i])
        }
        sql.append(')')
    }

    private fun read(c: android.database.Cursor): Stats.Entry {
        return Stats.Entry(
            c.getLong(0), c.getString(1), c.getString(2),
            c.getLong(3).toInt(), c.getString(4), c.getString(5), c.getLong(6).toInt(),
            c.getLong(7), c.getString(8), c.getString(9),
            c.getLong(10) != 0L, c.getLong(11) != 0L,
        )
    }

    /** One row per local day up to today, oldest first. */
    @JvmStatic
    @Synchronized
    fun daily(days: Int): MutableList<Stats.Bucket> {
        flush()
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.DAY_OF_YEAR, -(days - 1))
        val rows = group("day", cal.timeInMillis)
        val out = ArrayList<Stats.Bucket>(days)
        for (i in 0 until days) {
            val at = cal.timeInMillis
            out.add(bucket(rows, dayKey(at), at))
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }

    /** One row per local hour in the requested range, oldest first. */
    @JvmStatic
    @Synchronized
    fun hourly(hours: Int): MutableList<Stats.Bucket> {
        flush()
        val cal = Calendar.getInstance()
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.HOUR_OF_DAY, -(hours - 1))
        val rows = group("hour", cal.timeInMillis)
        val out = ArrayList<Stats.Bucket>(hours)
        for (i in 0 until hours) {
            val at = cal.timeInMillis
            out.add(bucket(rows, hourKey(at), at))
            cal.add(Calendar.HOUR_OF_DAY, 1)
        }
        return out
    }

    /** Per-minute buckets read from the rows, oldest first. */
    @JvmStatic
    @Synchronized
    fun live(start: Long, minutes: Int): MutableList<Stats.Bucket> {
        val q = LongArray(minutes)
        val b = LongArray(minutes)
        flush()
        if (helper != null) {
            try {
                helper!!.readableDatabase
                    .rawQuery(
                        "SELECT at, blocked FROM queries WHERE at >= ? ORDER BY at",
                        arrayOf(start.toString()),
                    )
                    .use { c ->
                        while (c.moveToNext()) {
                            val index = ((c.getLong(0) - start) / 60000L).toInt()
                            if (index < 0 || index >= minutes) continue
                            q[index]++
                            if (c.getLong(1) != 0L) b[index]++
                        }
                    }
            } catch (ignored: Exception) {
            }
        }
        val out = ArrayList<Stats.Bucket>(minutes)
        for (i in 0 until minutes) {
            out.add(Stats.Bucket(start + i * 60000L, q[i], b[i]))
        }
        return out
    }

    private fun group(column: String, since: Long): MutableMap<String, LongArray> {
        val rows = HashMap<String, LongArray>()
        if (helper == null) return rows
        try {
            helper!!.readableDatabase
                .rawQuery(
                    "SELECT $column, COUNT(*), COALESCE(SUM(blocked),0)" +
                        " FROM queries WHERE at >= ? GROUP BY $column",
                    arrayOf(since.toString()),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        rows[c.getString(0)] = longArrayOf(c.getLong(1), c.getLong(2))
                    }
                }
        } catch (ignored: Exception) {
        }
        return rows
    }

    private fun bucket(rows: Map<String, LongArray>, key: String, at: Long): Stats.Bucket {
        val value = rows[key]
        return Stats.Bucket(at, value?.get(0) ?: 0, value?.get(1) ?: 0)
    }

    @JvmStatic
    @Synchronized
    fun unique(column: String, since: Long): Int {
        if (helper == null) return 0
        flush()
        return try {
            helper!!.readableDatabase
                .rawQuery(
                    "SELECT COUNT(DISTINCT $column) FROM queries" +
                        " WHERE at >= ? AND $column <> ''",
                    arrayOf(since.toString()),
                )
                .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        } catch (e: Exception) {
            0
        }
    }

    /** Top values from the retained rows for one column. */
    @JvmStatic
    @Synchronized
    fun top(
        expression: String,
        where: String,
        since: Long,
        limit: Int,
    ): MutableList<Stats.Top> {
        val out = ArrayList<Stats.Top>()
        if (helper == null || limit <= 0) return out
        flush()
        try {
            helper!!.readableDatabase
                .rawQuery(
                    "SELECT $expression AS key, COUNT(*) AS c FROM queries" +
                        " WHERE at >= ? AND $where" +
                        " GROUP BY key ORDER BY c DESC, key ASC LIMIT ?",
                    arrayOf(since.toString(), limit.toString()),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        out.add(Stats.Top(c.getString(0), c.getInt(1)))
                    }
                }
        } catch (ignored: Exception) {
        }
        return out
    }

    @JvmStatic
    @Synchronized
    fun deleteAll() {
        if (helper == null) return
        synchronized(WRITE) {
            synchronized(QUEUE) {
                pending.clear()
            }
            try {
                helper!!.writableDatabase.delete("queries", null, null)
            } catch (ignored: Exception) {
            }
        }
    }

    /**
     * Merges a bounded backup without replacing live history. For each exact
     * row, preserve the larger of the backup and database occurrence counts.
     * Equal rows can represent separate queries, even at the same millisecond.
     */
    @JvmStatic
    @Synchronized
    fun restore(entries: List<Stats.Entry>) {
        if (helper == null || entries.isEmpty()) return
        synchronized(WRITE) {
            val db = helper!!.writableDatabase
            val cutoff = Retention.cutoff(System.currentTimeMillis())
            val remaining = HashMap<List<String>, Long>()
            db.beginTransactionNonExclusive()
            try {
                db.compileStatement(INSERT).use { statement ->
                    for (e in entries) {
                        if (e.at < cutoff) continue
                        val args = arrayOf(
                            e.at.toString(), e.client, e.domain,
                            e.type.toString(), e.status, e.upstream,
                            e.rcode.toString(), e.ms.toString(), e.rule,
                            e.category, if (e.blocked) "1" else "0",
                            if (e.cached) "1" else "0",
                        )
                        val key: List<String> = args.toList()
                        var count = remaining[key]
                        if (count == null) {
                            count = db.rawQuery(
                                "SELECT COUNT(*) FROM queries WHERE at=?" +
                                    " AND client=? AND domain=? AND type=? AND status=?" +
                                    " AND upstream=? AND rcode=? AND ms=? AND rule=?" +
                                    " AND category=? AND blocked=? AND cached=?",
                                args,
                            ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                        }
                        remaining[key] = maxOf(0L, count - 1)
                        if (count > 0) continue
                        bind(statement, e, 1)
                        statement.executeInsert()
                    }
                    db.setTransactionSuccessful()
                }
            } finally {
                db.endTransaction()
            }
        }
    }

    /** Deletes rows that fell out of the rolling window. */
    @JvmStatic
    @Synchronized
    fun purge(): Int {
        if (helper == null) return 0
        val cutoff = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS
        return try {
            val deleted = helper!!.writableDatabase.delete(
                "queries", "at < ?",
                arrayOf(cutoff.toString()),
            )
            if (deleted > 0) {
                android.util.Log.i("HoleShield", "expired $deleted query rows")
            }
            deleted
        } catch (e: Exception) {
            0
        }
    }

    private fun startMaintenance() {
        val thread = Thread({
            while (true) {
                try {
                    // Expire on launch, then keep the window trimmed in the
                    // background so a DNS lookup never waits for deletion.
                    purge()
                    Thread.sleep(MAINTENANCE_MS)
                } catch (e: InterruptedException) {
                    break
                } catch (ignored: Exception) {
                }
            }
        }, "query-maintenance")
        thread.isDaemon = true
        thread.start()
    }

    /**
     * Imports the day-partitioned files and the pre-2.3.6 single log once. Rows
     * go to a staging table so live DNS inserts are never dropped, and the
     * source files are removed only after the merge commits.
     */
    private fun migrateIfNeeded() {
        val files: File = synchronized(QueryDb) { app?.filesDir } ?: return
        try {
            if (isMigrated()) {
                deleteSources(files)
                android.util.Log.i("HoleShield", "query store ready: ${count()} rows")
                return
            }
            val legacy = File(files, Stats.LOG_LEGACY)
            val dir = File(files, Stats.LOG_DIR)
            val sources = ArrayList<File>()
            if (legacy.isFile) sources.add(legacy)
            val parts = dir.listFiles()
            if (parts != null) {
                for (part in parts) {
                    val name = part.name
                    if (name.endsWith(".tsv") || name.endsWith(".tsv.gz")) sources.add(part)
                }
            }
            sources.sort()
            if (sources.isEmpty()) {
                markMigrated()
                android.util.Log.i("HoleShield", "query store created: no history to import")
                return
            }
            android.util.Log.i(
                "HoleShield",
                "importing ${sources.size} query history files into SQLite",
            )

            val db = helper!!.writableDatabase
            db.execSQL("DROP TABLE IF EXISTS staging")
            db.execSQL(
                "CREATE TABLE staging (" +
                    "at INTEGER, day TEXT, hour TEXT, client TEXT, domain TEXT," +
                    " type INTEGER, status TEXT, upstream TEXT, rcode INTEGER," +
                    " ms INTEGER, rule TEXT, category TEXT, blocked INTEGER, cached INTEGER)",
            )
            val insert = db.compileStatement(
                "INSERT INTO staging VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            )
            val cutoff = System.currentTimeMillis() - ReverseLogReader.RETENTION_MS
            var pendingCount = 0
            var parsed = 0L
            db.beginTransaction()
            try {
                insert.use { statement ->
                    for (source in sources) {
                        try {
                            open(source).use { reader ->
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    val e = Stats.parseLogLine(line) ?: continue
                                    if (e.at < cutoff) continue
                                    parsed++
                                    statement.clearBindings()
                                    statement.bindLong(1, e.at)
                                    statement.bindString(2, dayKey(e.at))
                                    statement.bindString(3, hourKey(e.at))
                                    statement.bindString(4, e.client)
                                    statement.bindString(5, e.domain)
                                    statement.bindLong(6, e.type.toLong())
                                    statement.bindString(7, e.status)
                                    statement.bindString(8, e.upstream)
                                    statement.bindLong(9, e.rcode.toLong())
                                    statement.bindLong(10, e.ms)
                                    statement.bindString(11, e.rule)
                                    statement.bindString(12, e.category)
                                    statement.bindLong(13, if (e.blocked) 1L else 0L)
                                    statement.bindLong(14, if (e.cached) 1L else 0L)
                                    statement.executeInsert()
                                    pendingCount++
                                    if (pendingCount >= MIGRATION_BATCH) {
                                        db.setTransactionSuccessful()
                                        db.endTransaction()
                                        db.beginTransaction()
                                        pendingCount = 0
                                    }
                                }
                            }
                        } catch (ignored: Exception) {
                        }
                    }
                    db.setTransactionSuccessful()
                }
            } finally {
                db.endTransaction()
            }
            db.beginTransaction()
            try {
                db.execSQL(
                    "INSERT INTO queries ($COLUMNS,day,hour,origin)" +
                        " SELECT $COLUMNS,day,hour,0 FROM staging ORDER BY at",
                )
                db.execSQL("DROP TABLE staging")
                db.execSQL("UPDATE meta SET value='1' WHERE key='migrated'")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            val merged = count()
            android.util.Log.i(
                "HoleShield",
                "imported $parsed history rows; store has $merged",
            )
            if (parsed == 0L || merged >= parsed) deleteSources(files)
        } catch (e: Exception) {
            android.util.Log.w("HoleShield", "query history import failed", e)
        }
    }

    @Throws(Exception::class)
    private fun open(file: File): BufferedReader {
        if (file.name.endsWith(".gz")) {
            return BufferedReader(
                InputStreamReader(
                    GZIPInputStream(FileInputStream(file)), StandardCharsets.UTF_8,
                ),
            )
        }
        return BufferedReader(
            InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8),
        )
    }

    private fun isMigrated(): Boolean {
        return try {
            helper!!.readableDatabase
                .rawQuery("SELECT value FROM meta WHERE key='migrated'", null)
                .use { c -> c.moveToFirst() && c.getString(0) == "1" }
        } catch (e: Exception) {
            false
        }
    }

    private fun markMigrated() {
        try {
            helper!!.writableDatabase.execSQL(
                "UPDATE meta SET value='1' WHERE key='migrated'",
            )
        } catch (ignored: Exception) {
        }
    }

    private fun deleteSources(files: File) {
        val legacy = File(files, Stats.LOG_LEGACY)
        if (legacy.isFile) legacy.delete()
        val dir = File(files, Stats.LOG_DIR)
        val parts = dir.listFiles()
        if (parts != null) for (part in parts) part.delete()
        dir.delete()
    }
}
