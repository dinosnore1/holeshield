package com.dino.holeshield

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The single definition of the rolling retention window and the local day and
 * hour keys used by the Android SQLite store and the desktop log files.
 * Keeping it free of Android and file APIs lets the expiry rules be tested on
 * the JVM.
 */
object Retention {

    /** Retained history, measured back from the current instant. */
    @JvmField
    val WINDOW_MS: Long = 30L * 24 * 60 * 60 * 1000

    private val DAY: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val HOUR: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd-HH", Locale.US)

    @JvmStatic
    fun cutoff(now: Long): Long = now - WINDOW_MS

    @JvmStatic
    fun expired(at: Long, now: Long): Boolean = at < cutoff(now)

    @JvmStatic
    fun dayKey(at: Long): String = dayKey(at, ZoneId.systemDefault())

    @JvmStatic
    fun dayKey(at: Long, zone: ZoneId): String =
        DAY.format(Instant.ofEpochMilli(at).atZone(zone))

    @JvmStatic
    fun hourKey(at: Long): String = hourKey(at, ZoneId.systemDefault())

    @JvmStatic
    fun hourKey(at: Long, zone: ZoneId): String =
        HOUR.format(Instant.ofEpochMilli(at).atZone(zone))

    /** First millisecond of the local day that contains [at]. */
    @JvmStatic
    fun startOfDay(at: Long): Long = startOfDay(at, ZoneId.systemDefault())

    @JvmStatic
    fun startOfDay(at: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(at).atZone(zone)
            .toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
}
