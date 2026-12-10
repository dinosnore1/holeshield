package com.dino.holeshield

import android.content.Context

/**
 * The embedded resolver: gravity/allow rules, pause state, CNAME inspection,
 * query logging and the DoH/plain upstream.
 */
internal class DnsEngine(
    contextIn: Context,
    protector: DnsUpstream.Protector,
    prefsIn: Prefs,
) {
    companion object {
        @JvmField val VPN_CLIENT = "10.111.221.2"
        @JvmField val VPN_CLIENT6 = "fd00:111:221::2"

        // InetAddress.getHostAddress() does not always compress zero groups.
        @JvmField val VPN_CLIENT6_FULL = "fd00:111:221:0:0:0:0:2"

        @JvmField
        val DEVICE_CLIENTS: Array<String> = arrayOf(
            VPN_CLIENT, "10.111.221.1",
            VPN_CLIENT6, VPN_CLIENT6_FULL, "fd00:111:221::1", "fd00:111:221:0:0:0:0:1",
        )

        @JvmField
        val LOOPBACK_CLIENTS: Array<String> = arrayOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1")

        @JvmStatic
        fun clientName(ip: String?): String {
            if (ip.isNullOrEmpty()) return "unknown"
            for (client in DEVICE_CLIENTS) if (client == ip) return "this device"
            for (client in LOOPBACK_CLIENTS) if (client == ip) return "localhost"
            return ip
        }

        private fun elapsed(startNanos: Long): Long {
            val ns = System.nanoTime() - startNanos
            val ms = ns / 1_000_000L
            return if (ms < 0) 0 else ms
        }
    }

    private val context: Context = contextIn.applicationContext
    private val upstream: DnsUpstream = DnsUpstream(this.context, protector, prefsIn)

    @Volatile
    private var currentPrefs: Prefs = prefsIn

    @Volatile
    private var prefsAt: Long = System.currentTimeMillis()

    private fun prefs(): Prefs {
        val now = System.currentTimeMillis()
        if (now - prefsAt > 2000L) {
            currentPrefs = Prefs.load(context)
            prefsAt = now
        }
        return currentPrefs
    }

    /** @return a DNS response, or null when the packet is not a query. */
    fun resolve(payload: ByteArray, clientIp: String?): ByteArray? {
        val p = prefs()
        val q: DnsPacket.Query
        try {
            q = DnsPacket.parseQuery(payload, payload.size) ?: return null
        } catch (e: Exception) {
            return null
        }
        if (q.name.isEmpty()) return null

        val client = clientName(clientIp)
        val start = System.nanoTime()
        val canBlock = p.localBlocking && p.blockingActive() &&
            q.qclass == 1 && DnsPacket.isBlockableType(q.type)

        val decision = if (canBlock) {
            Blocklist.check(q.name, clientIp)
        } else {
            Blocklist.Decision.NONE
        }

        if (decision.blocked) {
            val reply = DnsPacket.blockedReply(q, p.blockedResponseMode())
            val ms = elapsed(start)
            Stats.onQuery(
                Stats.Entry(
                    System.currentTimeMillis(), client, q.name,
                    q.type, "BLOCKED", decision.source, 0, ms, decision.rule,
                    decision.category, true, false,
                ),
            )
            return reply
        }

        val result = upstream.resolveResult(payload, q)
        if (result == null || result.packet == null) {
            val reply = DnsPacket.errorReply(q, 2)
            Stats.onQuery(
                Stats.Entry(
                    System.currentTimeMillis(), client, q.name,
                    q.type, "ERROR", if (result == null) "none" else result.upstream,
                    2, elapsed(start), if (decision.allowed) decision.rule else "",
                    decision.category, false, false,
                ),
            )
            return reply
        }

        if (canBlock && p.blockCname && !decision.allowed) {
            val targets = DnsPacket.cnameTargets(result.packet, result.packet.size)
            for (target in targets) {
                val cname = Blocklist.check(target, clientIp)
                if (cname.blocked) {
                    val reply = DnsPacket.blockedReply(q, p.blockedResponseMode())
                    Stats.onQuery(
                        Stats.Entry(
                            System.currentTimeMillis(), client,
                            q.name, q.type, "BLOCKED", cname.source,
                            DnsPacket.rcode(result.packet, result.packet.size),
                            elapsed(start), "CNAME $target", cname.category,
                            true, false,
                        ),
                    )
                    return reply
                }
            }
        }

        val status = when {
            decision.allowed -> "ALLOWED"
            result.cached -> "CACHED"
            else -> "FORWARDED"
        }
        Stats.onQuery(
            Stats.Entry(
                System.currentTimeMillis(), client, q.name,
                q.type, status, result.upstream, result.rcode, elapsed(start),
                if (decision.allowed) decision.rule else "", decision.category,
                false, result.cached,
            ),
        )
        return result.packet
    }

    fun flushCache() {
        upstream.flushCache()
    }

    fun upstreamStatus(): String = upstream.statusLine()
}
