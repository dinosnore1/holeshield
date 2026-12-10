package com.dino.holeshield

/** Small LRU DNS response cache keyed by question name/type. */
class DnsCache(maxIn: Int) {

    private class Item(
        val packet: ByteArray,
        val expires: Long,
    )

    private val max: Int = maxOf(64, maxIn)
    private val entries: java.util.LinkedHashMap<String, Item> =
        object : java.util.LinkedHashMap<String, Item>(256, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Item>?,
            ): Boolean = size > this@DnsCache.max
        }

    @Synchronized
    fun get(key: String): ByteArray? {
        val item = entries[key] ?: return null
        if (item.expires < System.currentTimeMillis()) {
            entries.remove(key)
            return null
        }
        return item.packet
    }

    @Synchronized
    fun put(key: String, packet: ByteArray?, ttlSeconds: Int) {
        if (packet == null || ttlSeconds <= 0) return
        val ttl = maxOf(10, minOf(3600, ttlSeconds))
        entries[key] = Item(packet, System.currentTimeMillis() + ttl * 1000L)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        @JvmStatic
        fun key(name: String?, type: Int, qclass: Int): String = "$name|$type|$qclass"
    }
}
