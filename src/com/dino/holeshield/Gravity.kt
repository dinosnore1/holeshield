package com.dino.holeshield

import java.util.Arrays

/**
 * Compact, read-only gravity index.
 *
 * Domains are reduced to 64-bit FNV-1a hashes and kept in a sorted array with
 * one category bitmask per entry. A 1.51M-domain list costs about 18 MB
 * instead of the tens of megabytes a HashSet of strings needs. Lookups are a
 * binary search, and the category mask lets the resolver switch categories off
 * at runtime without rebuilding the list.
 *
 * Free of Android imports so the desktop checks can exercise it.
 */
class Gravity private constructor(
    private val hashData: LongArray,
    private val flagData: IntArray,
) {
    companion object {
        @JvmField val ADS = 1
        @JvmField val TRACKERS = 2
        @JvmField val MALWARE = 4
        @JvmField val ADULT = 8
        @JvmField val PIRACY = 16
        @JvmField val GAMBLING = 32
        @JvmField val DATING = 64
        @JvmField val SOCIAL = 128
        @JvmField val OTHER = 256

        @JvmField
        val ALL: Int = ADS or TRACKERS or MALWARE or ADULT or PIRACY or
            GAMBLING or DATING or SOCIAL or OTHER

        private val EMPTY: Gravity = Gravity(LongArray(0), IntArray(0))

        @JvmStatic
        fun empty(): Gravity = EMPTY

        /**
         * Rehydrates a persisted index. The caller must provide sorted, unique
         * hashes and one category mask per entry.
         */
        @JvmStatic
        fun fromHashes(hashes: LongArray?, flags: IntArray?): Gravity {
            if (hashes == null || flags == null || hashes.size != flags.size ||
                hashes.isEmpty()
            ) {
                return EMPTY
            }
            return Gravity(hashes, flags)
        }

        /** FNV-1a over the lowercased domain bytes. */
        @JvmStatic
        fun hash(domain: String?): Long {
            if (domain.isNullOrEmpty()) return 0L
            var h = 0xcbf29ce484222325uL.toLong()
            for (i in domain.indices) {
                var c = domain[i]
                if (c in 'A'..'Z') c += 32
                h = h xor (c.code.toLong() and 0xFF)
                h *= 0x100000001b3L
                if (c.code > 0xFF) {
                    // Non-ASCII input is not a valid DNS hostname, but keep the
                    // upper bits meaningful instead of silently dropping them.
                    h = h xor (c.code shr 8).toLong()
                    h *= 0x100000001b3L
                }
            }
            return h
        }

        /**
         * Merges sorted, deduplicated category arrays. When a hash appears in more
         * than one category the flags are OR-ed. The result is capped at
         * [max] domains.
         */
        @JvmStatic
        fun build(sources: Array<LongArray?>?, bits: IntArray?, max: Int): Gravity {
            if (sources == null || sources.isEmpty() || max <= 0) return EMPTY
            var total = 0
            for (source in sources) {
                if (source != null) total += source.size
            }
            if (total == 0) return EMPTY
            if (total > max) total = max

            val outHashes = LongArray(total)
            val outFlags = IntArray(total)
            val at = IntArray(sources.size)
            var written = 0

            while (written < total) {
                var smallest = 0L
                var found = false
                for (i in sources.indices) {
                    val source = sources[i] ?: continue
                    if (at[i] >= source.size) continue
                    val value = source[at[i]]
                    if (!found || value < smallest) {
                        smallest = value
                        found = true
                    }
                }
                if (!found) break
                var merged = 0
                for (i in sources.indices) {
                    val source = sources[i] ?: continue
                    if (at[i] >= source.size) continue
                    if (source[at[i]] != smallest) continue
                    merged = merged or (if (bits == null || i >= bits.size) ALL else bits[i])
                    at[i]++
                    while (at[i] < source.size && source[at[i]] == smallest) at[i]++
                }
                outHashes[written] = smallest
                outFlags[written] = merged
                written++
            }

            if (written == 0) return EMPTY
            if (written < outHashes.size) {
                return Gravity(
                    outHashes.copyOf(written),
                    outFlags.copyOf(written),
                )
            }
            return Gravity(outHashes, outFlags)
        }

        /**
         * Merges the category arrays first and only then applies the memory guard,
         * so a domain that appears in several lists is charged once instead of
         * once per list. Each unique domain is charged to the first matching bit
         * in [priority]; the kept entry keeps every category bit it was listed
         * under.
         *
         * The guard is divided between the enabled categories only, so a
         * switched-off category gives its share to the ones that are still on.
         * Space that a smaller list cannot fill likewise flows to the categories
         * first in [priority], which lets the caller favour Ads without letting
         * a large list take the whole guard.
         *
         * [sources] must be sorted and free of duplicates, as returned by
         * [clean].
         */
        @JvmStatic
        fun buildFair(
            sources: Array<LongArray?>?,
            bits: IntArray?,
            max: Int,
            priority: IntArray?,
        ): Gravity {
            if (sources == null || sources.isEmpty() || max <= 0) return EMPTY
            if (priority == null || priority.isEmpty()) {
                return build(sources, bits, max)
            }
            var total = 0
            for (source in sources) {
                if (source != null) total += source.size
            }
            if (total == 0) return EMPTY

            val at = IntArray(sources.size)
            val demand = IntArray(priority.size)
            var unique = 0
            while (true) {
                var smallest = 0L
                var found = false
                for (i in sources.indices) {
                    val source = sources[i] ?: continue
                    if (at[i] >= source.size) continue
                    val value = source[at[i]]
                    if (!found || value < smallest) {
                        smallest = value
                        found = true
                    }
                }
                if (!found) break
                var merged = 0
                for (i in sources.indices) {
                    val source = sources[i] ?: continue
                    if (at[i] >= source.size) continue
                    if (source[at[i]] != smallest) continue
                    merged = merged or (if (bits == null || i >= bits.size) ALL else bits[i])
                    at[i]++
                }
                unique++
                val primary = primaryIndex(merged, priority)
                if (primary >= 0) demand[primary]++
            }
            if (unique == 0) return EMPTY
            // Nothing to trim: every unique domain fits, so the guard costs nothing.
            if (unique <= max) return build(sources, bits, unique)

            val share = budgetShares(demand, max)
            var keep = 0
            for (value in share) keep += value

            val outHashes = LongArray(keep)
            val outFlags = IntArray(keep)
            at.fill(0)
            var written = 0
            while (written < keep) {
                var smallest = 0L
                var found = false
                for (i in sources.indices) {
                    val source = sources[i] ?: continue
                    if (at[i] >= source.size) continue
                    val value = source[at[i]]
                    if (!found || value < smallest) {
                        smallest = value
                        found = true
                    }
                }
                if (!found) break
                var merged = 0
                for (i in sources.indices) {
                    val source = sources[i] ?: continue
                    if (at[i] >= source.size) continue
                    if (source[at[i]] != smallest) continue
                    merged = merged or (if (bits == null || i >= bits.size) ALL else bits[i])
                    at[i]++
                }
                val primary = primaryIndex(merged, priority)
                if (primary < 0 || share[primary] <= 0) continue
                share[primary]--
                outHashes[written] = smallest
                outFlags[written] = merged
                written++
            }
            if (written == 0) return EMPTY
            if (written < outHashes.size) {
                return Gravity(
                    outHashes.copyOf(written),
                    outFlags.copyOf(written),
                )
            }
            return Gravity(outHashes, outFlags)
        }

        /** Index of the highest-priority bit set in [flags], or -1. */
        private fun primaryIndex(flags: Int, priority: IntArray): Int {
            for (i in priority.indices) {
                if ((flags and priority[i]) != 0) return i
            }
            return -1
        }

        /**
         * Splits [max] equally between the categories that have domains, so a
         * category that is switched off (and therefore empty) hands its share
         * to the others. Space that a small category cannot fill is passed on
         * in priority order, so Ads — the first entry in the caller's priority
         * list — takes the unused capacity before the others.
         */
        private fun budgetShares(demand: IntArray, max: Int): IntArray {
            val share = IntArray(demand.size)
            var unique = 0
            var groups = 0
            for (value in demand) {
                unique += value
                if (value > 0) groups++
            }
            if (groups == 0) return share
            var budget = minOf(max, unique)
            if (budget < groups) budget = groups
            var quota = budget / groups
            var remainder = budget % groups
            var left = budget
            for (i in demand.indices) {
                if (demand[i] == 0) continue
                share[i] = minOf(demand[i], quota + if (remainder > 0) 1 else 0)
                if (remainder > 0) remainder--
                left -= share[i]
            }
            while (left > 0) {
                var progress = false
                for (i in demand.indices) {
                    if (left <= 0) break
                    if (share[i] < demand[i]) {
                        val add = minOf(left, demand[i] - share[i])
                        share[i] += add
                        left -= add
                        progress = true
                    }
                }
                if (!progress) break
            }
            return share
        }

        /** Sorts and deduplicates one category array before merging. */
        @JvmStatic
        fun clean(values: LongArray?): LongArray {
            if (values == null || values.isEmpty()) return LongArray(0)
            values.sort()
            var unique = 0
            for (i in values.indices) {
                if (i == 0 || values[i] != values[i - 1]) {
                    values[unique++] = values[i]
                }
            }
            return if (unique == values.size) values else values.copyOf(unique)
        }
    }

    fun size(): Int = hashData.size

    /** Hashes of the merged index, ascending. Treat as read-only. */
    fun hashes(): LongArray = hashData

    /** Category bits matching [hashes]. Treat as read-only. */
    fun flags(): IntArray = flagData

    /**
     * Number of entries that can actually block under [mask]. A domain listed
     * in several categories still counts once while any of its categories is
     * enabled.
     */
    fun activeSize(mask: Int): Int {
        var n = 0
        for (flag in flagData) {
            if ((flag and mask) != 0) n++
        }
        return n
    }

    /**
     * Counts active entries once each under the first matching bit in
     * [priority]. The result follows [priority] order and its entries add up
     * to [activeSize] for the same mask, so the per-category numbers on the
     * dashboard match the gravity total.
     */
    fun primaryCounts(priority: IntArray, mask: Int): IntArray {
        val out = IntArray(priority.size)
        for (flag in flagData) {
            val active = flag and mask
            if (active == 0) continue
            for (i in priority.indices) {
                if ((active and priority[i]) != 0) {
                    out[i]++
                    break
                }
            }
        }
        return out
    }

    /** Category flags for one hash, or 0 when it is absent. */
    fun flagsOf(hash: Long): Int {
        val at = Arrays.binarySearch(hashData, hash)
        return if (at < 0) 0 else flagData[at]
    }

    fun contains(hash: Long): Boolean = Arrays.binarySearch(hashData, hash) >= 0
}
