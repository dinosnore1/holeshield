package com.dino.holeshield

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import org.json.JSONArray

/** Runs in an isolated test APK, never in the installed Hole Shield package. */
class TestQueryDb : Instrumentation() {
    private var phase: String? = null

    override fun onCreate(args: Bundle?) {
        phase = args?.getString("phase")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val context = targetContext
            if ("seed" == phase) {
                context.deleteDatabase("queries.db")
                QueryDb.open(context)
                QueryDb.insert(entry(System.currentTimeMillis(), "startup-probe"))
                QueryDb.flush()
                check(QueryDb.count() == 1L, "initial write")
                open(context).use { db ->
                    db.execSQL(
                        "UPDATE queries SET at=?",
                        arrayOf<Any?>(Retention.cutoff(System.currentTimeMillis()) - 60_000),
                    )
                }
                val now = System.currentTimeMillis()
                for (i in 0 until 5000) {
                    QueryDb.insert(entry(now, "burst-$i"))
                }
                QueryDb.flush()
                check(
                    QueryDb.totals(Retention.cutoff(now))[0] == 5000L,
                    "rolling totals exclude physically present expired rows",
                )
                check(
                    QueryDb.page(0, 10, true, "test-client", "", "burst-4999").size == 1,
                    "search combines client, domain text and blocked filters",
                )
                check(
                    QueryDb.page(1, 2, true, "", "", "burst-49")[0].domain == "burst-4998",
                    "filtered search applies offset after matching",
                )
                check(
                    QueryDb.page(0, 10, false, "", "", "burst-4999").isEmpty(),
                    "search respects non-blocked filter",
                )
                check(
                    QueryDb.page(0, 10, null, "", "", "startup-probe").isEmpty(),
                    "search excludes expired queries",
                )
                check(
                    QueryDb.page(0, 10, null, "", "", "%").isEmpty(),
                    "search treats wildcard characters literally",
                )
                val same = entry(now, "burst-0")
                val other = entry(now, "backup-only")
                val expired = entry(Retention.cutoff(now) - 1000, "old-backup")
                for (i in 0 until 2) {
                    QueryDb.restore(listOf(same, same, other, expired))
                    check(QueryDb.count() == 5003L, "repeat restore preserves multiplicity")
                }
                val snapshot = Stats.exportLog()
                check(snapshot.length() == 5002, "JSON backup excludes expired rows")
                QueryDb.deleteAll()
                QueryDb.insert(entry(now, "live-after-backup"))
                QueryDb.flush()
                Stats.importLog(context, snapshot)
                Stats.importLog(context, snapshot)
                check(QueryDb.count() == 5003L, "JSON restore round trip retains newer queries")
                open(context).use { db ->
                    db.execSQL(
                        "UPDATE queries SET at=? WHERE domain='live-after-backup'",
                        arrayOf<Any?>(Retention.cutoff(now) - 60_000),
                    )
                }
            } else if ("restart" == phase) {
                QueryDb.open(context)
                val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                while (QueryDb.count() != 5002L &&
                    android.os.SystemClock.elapsedRealtime() < deadline
                ) {
                    android.os.SystemClock.sleep(20)
                }
                check(QueryDb.count() == 5002L, "startup purge and restart persistence")
                open(context).use { db ->
                    check(
                        DatabaseUtils.longForQuery(
                            db,
                            "SELECT COUNT(*) FROM queries WHERE domain='burst-0'", null,
                        ) == 2L,
                        "same-millisecond rows survived restart",
                    )
                }
            } else if ("overload" == phase) {
                checkOverload(context)
            } else if ("overload-restart" == phase) {
                QueryDb.open(context)
                check(
                    QueryDb.count() ==
                        context.getSharedPreferences("test", 0).getLong("persisted", -1),
                    "overload rows survived restart",
                )
                check(
                    QueryDb.queueDrops() == 0L && QueryDb.writeFailures() == 0L,
                    "diagnostics reset on process restart",
                )
            } else {
                throw AssertionError("Unexpected phase: $phase")
            }
            result.putString("stream", "\nQueryDb $phase: PASS\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "\n" + android.util.Log.getStackTraceString(e))
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    companion object {
        private const val OVERLOAD_ROWS = 25000

        private fun checkOverload(context: Context) {
            QueryDb.open(context)
            val initial = QueryDb.count()
            val at = System.currentTimeMillis()
            QueryDb.insert(outcome(at, "FORWARDED", 0, false))
            QueryDb.insert(outcome(at, "ALLOWED", 3, false))
            QueryDb.insert(outcome(at, "CACHED", 0, true))
            QueryDb.insert(outcome(at, "FORWARDED", 2, false))
            QueryDb.insert(outcome(at, "ERROR", 2, false))
            QueryDb.insert(outcome(at, "BLOCKED", 0, false))
            val totals = QueryDb.totals(Retention.cutoff(at))
            check(
                totals[5] == 3L,
                "allowed excludes blocks and failures: ${totals.contentToString()}",
            )
            check(
                totals.contentEquals(QueryDb.rollingTotals(Retention.cutoff(at))),
                "optimized rolling totals match the indexed range",
            )
            open(context).use { db ->
                db.beginTransactionNonExclusive()
                try {
                    // Hold the SQLite writer lock while the DNS-side producer keeps enqueueing.
                    val query = entry(at, "overload")
                    for (i in 0 until OVERLOAD_ROWS) QueryDb.insert(query)
                    check(QueryDb.queueDrops() > 0, "slow storage fills the queue")
                } finally {
                    db.endTransaction()
                }
                val overloadDeadline = android.os.SystemClock.elapsedRealtime() + 15_000
                while (QueryDb.count() < initial + 6 + OVERLOAD_ROWS - QueryDb.queueDrops() &&
                    android.os.SystemClock.elapsedRealtime() < overloadDeadline
                ) {
                    // count waits briefly for pending writes
                }
                val persisted = QueryDb.count()
                check(QueryDb.writeFailures() == 0L, "no write errors after unlocking storage")
                check(
                    persisted + QueryDb.queueDrops() == initial + 6 + OVERLOAD_ROWS,
                    "every attempt was persisted or counted as dropped",
                )
                db.execSQL(
                    "CREATE TRIGGER test_write_failure BEFORE INSERT ON queries" +
                        " WHEN NEW.domain='fail' BEGIN SELECT RAISE(ABORT,'test'); END",
                )
                QueryDb.insert(entry(at, "fail"))
                check(
                    QueryDb.count() == persisted && QueryDb.writeFailures() == 1L,
                    "failed transactions are counted",
                )
                db.execSQL("DROP TRIGGER test_write_failure")
                QueryDb.insert(entry(at, "recover"))
                check(QueryDb.count() == persisted + 1, "writer continues after an error")
                check(
                    context.getSharedPreferences("test", 0).edit()
                        .putLong("persisted", persisted + 1).commit(),
                    "save restart expectation",
                )
            }
        }

        private fun outcome(at: Long, status: String, rcode: Int, cached: Boolean) =
            Stats.Entry(
                at, "test-client", "allowed-test", 1, status, "test",
                rcode, 0L, "", "", "BLOCKED" == status, cached,
            )

        private fun open(context: Context): SQLiteDatabase =
            SQLiteDatabase.openDatabase(
                context.getDatabasePath("queries.db").path,
                null, SQLiteDatabase.OPEN_READWRITE or
                    SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
            )

        private fun entry(at: Long, domain: String): Stats.Entry =
            Stats.Entry(
                at, "test-client", domain, 1, "BLOCKED", "gravity",
                0, 0L, "", "Ads", true, false,
            )

        private fun check(ok: Boolean, message: String) {
            if (!ok) throw AssertionError(message)
        }
    }
}
