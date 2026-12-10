package com.dino.holeshield

import java.time.ZoneId
import java.time.ZonedDateTime

/** JVM checks for the rolling window and local bucket keys. */
class TestRetention {

    companion object {
        private var checks = 0

        @JvmStatic
        fun main(args: Array<String>) {
            val now = 1_800_000_000_000L

            check(SystemUpdateDomains.contains("SWSCAN.APPLE.COM."), "Apple update hostname normalized")
            check(SystemUpdateDomains.contains("a.dl.delivery.mp.microsoft.com"), "Windows update family")
            check(SystemUpdateDomains.contains("security.ubuntu.com"), "Ubuntu security updates")
            check(!SystemUpdateDomains.contains("evilwindowsupdate.com"), "suffix boundary enforced")
            check(!SystemUpdateDomains.contains("swscan.apple.com.example.org"), "hostname suffix spoof refused")
            check(!SystemUpdateDomains.contains("metrics.apple.com"), "unrelated Apple host not allowed")

            check(
                !Retention.expired(Retention.cutoff(now), now),
                "a row exactly at the cutoff is still retained",
            )
            check(
                Retention.expired(Retention.cutoff(now) - 1, now),
                "a row one millisecond before the cutoff has expired",
            )
            check(
                Retention.WINDOW_MS == 30L * 24 * 60 * 60 * 1000,
                "the window is a rolling 30 days",
            )

            val zone = ZoneId.of("America/New_York")
            val spring = ZonedDateTime.of(2026, 3, 8, 12, 0, 0, 0, zone)
                .toInstant().toEpochMilli()
            val start = Retention.startOfDay(spring, zone)
            check(start <= spring, "start of day is not after the instant")
            check(
                spring - start < 24L * 60 * 60 * 1000,
                "start of day is within one calendar day",
            )
            val before = start - 1
            check(
                Retention.dayKey(before, zone) != Retention.dayKey(start, zone),
                "the day key changes at midnight",
            )
            check(
                Retention.dayKey(start, zone) == "2026-03-08",
                "the day key uses the local date",
            )

            val autumn = ZonedDateTime.of(2026, 11, 1, 12, 0, 0, 0, zone)
                .toInstant().toEpochMilli()
            check(
                Retention.startOfDay(autumn, zone) <= autumn,
                "start of day still works across a DST fallback",
            )
            check(
                Retention.hourKey(autumn, zone) == "2026-11-01-12",
                "the hour key uses the local hour",
            )

            println("OK — $checks retention checks passed")
        }

        private fun check(condition: Boolean, message: String) {
            checks++
            if (!condition) throw AssertionError(message)
        }
    }
}
