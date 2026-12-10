package com.dino.holeshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Answers DNS queries from the tun: local cache, then an encrypted (DoH or
 * DoT) or plain fallback. All sockets are protected so the VPN cannot capture
 * its own upstream traffic.
 *
 * Host names are re-resolved in the background. That matters most when the
 * service starts at boot: Wi-Fi is often not ready yet, so the first lookup
 * fails and the resolver has to try again later instead of staying broken
 * until the user restarts protection.
 */
class DnsUpstream(
    private val context: Context,
    private val protector: Protector?,
    p: Prefs,
) {
    interface Protector {
        fun protect(socket: DatagramSocket): Boolean
        fun protect(socket: Socket): Boolean
    }

    class Result(
        packet: ByteArray?,
        cached: Boolean,
        upstream: String?,
        rcode: Int,
    ) {
        @JvmField val packet: ByteArray? = packet
        @JvmField val cached: Boolean = cached
        @JvmField val upstream: String = upstream ?: ""
        @JvmField val rcode: Int = rcode
    }

    private class Cache(
        val packet: ByteArray,
        val expires: Long,
    )

    companion object {
        private const val TAG = "HoleShield"
        private const val DNS_PORT = 53
        private const val CACHE_MAX = 1024
        private const val RESOLVE_RETRY_MS = 30000L
        private const val RESOLVE_OK_MS = 10 * 60 * 1000L
        private const val DOH_SKIP_MS = 30000L

        private fun isBlank(s: String?): Boolean = s.isNullOrBlank()

        private fun ip(s: String): InetAddress? {
            return try {
                InetAddress.getByName(s)
            } catch (e: Exception) {
                null
            }
        }

        private fun addIp(out: MutableList<InetAddress>, text: String) {
            val a = ip(text)
            if (a != null) out.add(a)
        }

        @Throws(Exception::class)
        private fun lookup(host: String): List<InetAddress> {
            val all = InetAddress.getAllByName(host)
            val list = ArrayList<InetAddress>()
            for (a in all) {
                if (a != null) list.add(a)
            }
            return usable(list)
        }

        /**
         * Addresses we can actually connect to. A blocked upstream hostname is
         * answered with 0.0.0.0, and accepting that would break encrypted DNS
         * until the next restart, so unusable answers are dropped.
         */
        private fun usable(addresses: List<InetAddress?>?): List<InetAddress> {
            val out = ArrayList<InetAddress>()
            if (addresses != null) {
                for (a in addresses) {
                    if (a == null || a.isAnyLocalAddress || a.isLoopbackAddress ||
                        a.isLinkLocalAddress || a.isMulticastAddress
                    ) {
                        continue
                    }
                    if (!out.contains(a)) out.add(a)
                }
            }
            return if (out.isEmpty()) Collections.emptyList() else Collections.unmodifiableList(out)
        }

        private fun addServer(out: MutableSet<InetAddress>, address: InetAddress?) {
            if (address == null || address.isAnyLocalAddress || address.isLoopbackAddress ||
                address.isLinkLocalAddress || address.isMulticastAddress
            ) {
                return
            }
            out.add(address)
        }

        private fun validResponse(packet: ByteArray, len: Int, id: Int): Boolean {
            if (len < 12) return false
            if (DnsPacket.u16(packet, 0) != id) return false
            return (DnsPacket.u16(packet, 2) and 0x8000) != 0
        }

        private fun isIpLiteral(host: String?): Boolean {
            if (host.isNullOrEmpty()) return false
            if (host.indexOf(':') >= 0) return true
            var dot = false
            for (i in host.indices) {
                val c = host[i]
                if (c == '.') {
                    dot = true
                    continue
                }
                if (c < '0' || c > '9') return false
            }
            return dot
        }

        private fun parseHttpBody(response: ByteArray, id: Int): ByteArray? {
            var headEnd = -1
            for (i in 0 until response.size - 3) {
                if (response[i] == '\r'.code.toByte() && response[i + 1] == '\n'.code.toByte() &&
                    response[i + 2] == '\r'.code.toByte() && response[i + 3] == '\n'.code.toByte()
                ) {
                    headEnd = i
                    break
                }
            }
            if (headEnd < 0) return null
            val headText = String(response, 0, headEnd, StandardCharsets.ISO_8859_1)
            val lines = headText.split("\r\n")
            if (lines.isEmpty() || !lines[0].contains(" 200")) return null

            var chunked = false
            var contentLength = -1
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon < 0) continue
                val name = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                if (name == "content-length") {
                    try {
                        contentLength = value.toInt()
                    } catch (ignored: Exception) {
                    }
                } else if (name == "transfer-encoding" &&
                    value.lowercase(Locale.US).contains("chunked")
                ) {
                    chunked = true
                }
            }

            val bodyOff = headEnd + 4
            val body: ByteArray
            if (chunked) {
                body = dechunk(response, bodyOff) ?: return null
            } else if (contentLength >= 0 && bodyOff + contentLength <= response.size) {
                body = ByteArray(contentLength)
                System.arraycopy(response, bodyOff, body, 0, contentLength)
            } else {
                body = ByteArray(response.size - bodyOff)
                System.arraycopy(response, bodyOff, body, 0, body.size)
            }
            if (!validResponse(body, body.size, id)) return null
            return body
        }

        private fun dechunk(data: ByteArray, off: Int): ByteArray? {
            val out = ByteArrayOutputStream(1024)
            var p = off
            while (p < data.size) {
                var lineEnd = -1
                for (i in p until data.size - 1) {
                    if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte()) {
                        lineEnd = i
                        break
                    }
                }
                if (lineEnd < 0) return null
                var sizeText = String(data, p, lineEnd - p, StandardCharsets.US_ASCII).trim()
                val semi = sizeText.indexOf(';')
                if (semi >= 0) sizeText = sizeText.substring(0, semi)
                val size: Int
                try {
                    size = sizeText.toInt(16)
                } catch (e: Exception) {
                    return null
                }
                p = lineEnd + 2
                if (size == 0) break
                if (p + size > data.size) return null
                out.write(data, p, size)
                p += size + 2
            }
            return out.toByteArray()
        }
    }

    private val useDoh: Boolean
    private val useDot: Boolean
    private val dohHost: String
    private val dohPath: String
    private val dohPort: Int

    @Volatile
    private var dohIps: List<InetAddress> = Collections.emptyList()

    private val dotHost: String
    private val dotPort: Int

    @Volatile
    private var dotIps: List<InetAddress> = Collections.emptyList()

    private val plainIps: Array<InetAddress?>

    private val resolveLock = java.lang.Object()
    private var resolvingDoh = false
    private var resolvingDot = false

    @Volatile
    private var dohResolveAt: Long = 0

    @Volatile
    private var dotResolveAt: Long = 0

    private val cache: MutableMap<String, Cache> =
        object : LinkedHashMap<String, Cache>(256, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Cache>?,
            ): Boolean = size > CACHE_MAX
        }

    private var dohFailures = 0

    @Volatile
    private var dohSkipUntil: Long = 0

    private var dotFailures = 0

    @Volatile
    private var dotSkipUntil: Long = 0

    @Volatile
    private var lastError = ""

    init {
        val url = p.dohUrl.trim()
        useDoh = p.fallback == "doh"
        var host = ""
        var path = "/dns-query"
        var port = 443
        if (useDoh) {
            try {
                val u = URL(url)
                host = u.host ?: ""
                val file = u.file
                if (!file.isNullOrEmpty()) path = file
                if (u.port > 0) port = u.port
            } catch (e: Exception) {
                lastError = "Cannot resolve $url"
            }
        }
        dohHost = host
        dohPath = path
        dohPort = port
        if (useDoh && host.isNotEmpty()) {
            // Avoid a blocking DNS round-trip during startup for the built-in
            // endpoints; their anycast addresses are stable. Custom DoH hosts
            // are resolved synchronously here because the system resolver is
            // still usable while the service is being constructed.
            seedDohIps(host)
            if (dohIps.isEmpty()) resolveDoh(false)
            else dohResolveAt = System.currentTimeMillis() + RESOLVE_OK_MS
        }

        val dotName = p.dotHost.trim()
        useDot = p.fallback == "dot"
        dotHost = dotName
        dotPort = if (p.dotPort in 1..65535) p.dotPort else 853
        if (useDot && dotName.isNotEmpty()) {
            seedDotIps(dotName)
            if (dotIps.isEmpty()) resolveDot(false)
            else dotResolveAt = System.currentTimeMillis() + RESOLVE_OK_MS
        }

        plainIps = if (p.fallback == "plain" || p.fallback == "doh" ||
            p.fallback == "dot"
        ) {
            arrayOf(ip("1.1.1.1"), ip("8.8.8.8"), ip("9.9.9.9"))
        } else {
            emptyArray()
        }
    }

    /**
     * The engine is created after the tun is established, so the system
     * resolver would ask this VPN before its reader is running. Seed the
     * well-known DoH endpoints with their anycast addresses to break that
     * circular dependency.
     */
    private fun seedDohIps(host: String) {
        if (dohIps.isNotEmpty()) return
        val ips = ArrayList<InetAddress>()
        if (host.equals("cloudflare-dns.com", ignoreCase = true)) {
            addIp(ips, "1.1.1.1")
            addIp(ips, "1.0.0.1")
        } else if (host.equals("dns.google", ignoreCase = true)) {
            addIp(ips, "8.8.8.8")
            addIp(ips, "8.8.4.4")
        } else if (host.equals("dns.quad9.net", ignoreCase = true)) {
            addIp(ips, "9.9.9.9")
            addIp(ips, "149.112.112.112")
        }
        if (ips.isNotEmpty()) dohIps = Collections.unmodifiableList(ips)
    }

    private fun seedDotIps(host: String) {
        if (dotIps.isNotEmpty()) return
        val ips = ArrayList<InetAddress>()
        if (host.equals("one.one.one.one", ignoreCase = true) ||
            host.equals("cloudflare-dns.com", ignoreCase = true)
        ) {
            addIp(ips, "1.1.1.1")
            addIp(ips, "1.0.0.1")
        } else if (host.equals("dns.google", ignoreCase = true)) {
            addIp(ips, "8.8.8.8")
            addIp(ips, "8.8.4.4")
        } else if (host.equals("dns.quad9.net", ignoreCase = true)) {
            addIp(ips, "9.9.9.9")
            addIp(ips, "149.112.112.112")
        }
        if (ips.isNotEmpty()) dotIps = Collections.unmodifiableList(ips)
    }

    fun statusLine(): String {
        if (useDoh && dohIps.isNotEmpty()) return "Encrypted fallback"
        if (useDot && dotIps.isNotEmpty()) return "DNS-over-TLS fallback"
        if (lastError.isNotEmpty()) return lastError
        if (plainIps.isNotEmpty()) return "Plain fallback"
        return "No upstream"
    }

    fun resolve(query: ByteArray, q: DnsPacket.Query): ByteArray? =
        resolveResult(query, q).packet

    fun resolveResult(query: ByteArray, q: DnsPacket.Query): Result {
        var key: String? = null
        if (q.name.isNotEmpty()) {
            key = q.name + "|" + q.type
            synchronized(cache) {
                val c = cache[key]
                if (c != null) {
                    if (c.expires > System.currentTimeMillis()) {
                        val copy = c.packet.clone()
                        DnsPacket.setTransactionId(copy, q.id)
                        val rcode = if (copy.size >= 4) {
                            DnsPacket.u16(copy, 2) and 0x0F
                        } else {
                            0
                        }
                        return Result(copy, true, "cache", rcode)
                    }
                    cache.remove(key)
                }
            }
        }

        maybeResolveDoh()
        maybeResolveDot()

        var answer: ByteArray? = null
        var via = "none"
        if (answer == null && useDoh && System.currentTimeMillis() >= dohSkipUntil) {
            answer = dohQuery(query, q.id)
            if (answer != null) {
                via = "doh"
                dohFailures = 0
            } else if (++dohFailures >= 2) {
                dohSkipUntil = System.currentTimeMillis() + DOH_SKIP_MS
                dohResolveAt = 0L
                maybeResolveDoh()
            }
        }
        if (answer == null && useDot && System.currentTimeMillis() >= dotSkipUntil) {
            answer = dotQuery(query, q.id)
            if (answer != null) {
                via = "dot"
                dotFailures = 0
            } else if (++dotFailures >= 2) {
                dotSkipUntil = System.currentTimeMillis() + DOH_SKIP_MS
                dotResolveAt = 0L
                maybeResolveDot()
            }
        }
        if (answer == null && plainIps.isNotEmpty()) {
            answer = plainQuery(query, q.id)
            if (answer != null) via = "plain"
        }
        if (answer == null) return Result(null, false, "none", 2)

        val rcode = if (answer.size >= 4) DnsPacket.u16(answer, 2) and 0x0F else 0
        if (key != null && rcode != 2) { // never cache SERVFAIL
            val ttl = DnsPacket.minTtl(answer, answer.size)
            val c = Cache(answer.clone(), System.currentTimeMillis() + ttl * 1000L)
            synchronized(cache) {
                cache.put(key, c)
            }
        }
        return Result(answer, false, via, rcode)
    }

    fun flushCache() {
        synchronized(cache) {
            cache.clear()
        }
    }

    // ---------------------------------------------------------- host resolution

    private fun maybeResolveDoh() {
        if (!useDoh || isBlank(dohHost)) return
        if (System.currentTimeMillis() < dohResolveAt) return
        resolveDoh(true)
    }

    private fun maybeResolveDot() {
        if (!useDot || isBlank(dotHost)) return
        if (System.currentTimeMillis() < dotResolveAt) return
        resolveDot(true)
    }

    private fun resolveDoh(async: Boolean) {
        synchronized(resolveLock) {
            if (resolvingDoh) return
            resolvingDoh = true
        }
        val work = Runnable {
            try {
                val found = usable(
                    if (async) retryLookup(dohHost) else lookup(dohHost),
                )
                if (found.isNotEmpty()) {
                    dohIps = found
                    dohResolveAt = System.currentTimeMillis() + RESOLVE_OK_MS
                } else {
                    // Keep using the known addresses (seeded anycast or the last
                    // good answer); retrying every 30s only adds load and log
                    // noise.
                    dohResolveAt = System.currentTimeMillis() +
                        if (dohIps.isEmpty()) RESOLVE_RETRY_MS else RESOLVE_OK_MS
                }
            } catch (e: Exception) {
                lastError = "Cannot resolve $dohHost"
                dohResolveAt = System.currentTimeMillis() + RESOLVE_RETRY_MS
            } finally {
                synchronized(resolveLock) { resolvingDoh = false }
            }
        }
        if (async) {
            val t = Thread(work, "doh-resolve")
            t.isDaemon = true
            t.start()
        } else {
            work.run()
        }
    }

    private fun resolveDot(async: Boolean) {
        synchronized(resolveLock) {
            if (resolvingDot) return
            resolvingDot = true
        }
        val work = Runnable {
            try {
                val found = usable(
                    if (async) retryLookup(dotHost) else lookup(dotHost),
                )
                if (found.isNotEmpty()) {
                    dotIps = found
                    dotResolveAt = System.currentTimeMillis() + RESOLVE_OK_MS
                } else {
                    dotResolveAt = System.currentTimeMillis() +
                        if (dotIps.isEmpty()) RESOLVE_RETRY_MS else RESOLVE_OK_MS
                }
            } catch (e: Exception) {
                lastError = "Cannot resolve $dotHost"
                dotResolveAt = System.currentTimeMillis() + RESOLVE_RETRY_MS
            } finally {
                synchronized(resolveLock) { resolvingDot = false }
            }
        }
        if (async) {
            val t = Thread(work, "dot-resolve")
            t.isDaemon = true
            t.start()
        } else {
            work.run()
        }
    }

    /**
     * A retry runs while the VPN is up, so the system resolver would ask this
     * very service. Ask the LAN DNS servers directly through protected sockets
     * first, then fall back.
     */
    private fun retryLookup(host: String): List<InetAddress> {
        val direct = directLookup(host)
        if (direct.isNotEmpty()) return direct
        return try {
            lookup(host)
        } catch (e: Exception) {
            Collections.emptyList()
        }
    }

    private fun directLookup(host: String): List<InetAddress> {
        if (isIpLiteral(host)) {
            return try {
                lookup(host)
            } catch (e: Exception) {
                Collections.emptyList()
            }
        }
        val servers = LinkedHashSet<InetAddress>()
        try {
            val cm =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager?
            if (cm != null) {
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps == null ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    ) {
                        continue
                    }
                    val lp = cm.getLinkProperties(network) ?: continue
                    for (dns in lp.dnsServers) addServer(servers, dns)
                    for (route in lp.routes) {
                        if (route.isDefaultRoute) addServer(servers, route.gateway)
                    }
                }
            }
        } catch (ignored: Exception) {
        }

        for (server in servers) {
            val found = queryServer(server, host)
            if (found.isNotEmpty()) return found
        }
        return Collections.emptyList()
    }

    private fun queryServer(server: InetAddress, host: String): List<InetAddress> {
        val found = ArrayList<InetAddress>()
        for (type in intArrayOf(DnsPacket.TYPE_A, DnsPacket.TYPE_AAAA)) {
            val id = (System.nanoTime() and 0xFFFF).toInt()
            val query = DnsPacket.buildQuery(id, host, type) ?: continue
            val answer = udpQuery(server, query, id, 1200) ?: continue
            for (address in DnsPacket.addresses(answer, answer.size)) {
                if (!address.isAnyLocalAddress) found.add(address)
            }
            if (found.isNotEmpty()) break
        }
        return found
    }

    // ------------------------------------------------------------------ queries

    private fun udpQuery(address: InetAddress, query: ByteArray, id: Int, timeoutMs: Int): ByteArray? {
        var socket: DatagramSocket? = null
        try {
            val opened = DatagramSocket()
            socket = opened
            if (protector != null && !protector!!.protect(opened)) return null
            opened.soTimeout = timeoutMs
            opened.send(DatagramPacket(query, query.size, address, DNS_PORT))
            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs + 300L
            while (System.currentTimeMillis() < deadline) {
                val input = DatagramPacket(buf, buf.size)
                opened.receive(input)
                if (input.length >= 12 && input.port == DNS_PORT &&
                    address == input.address &&
                    validResponse(buf, input.length, id)
                ) {
                    val out = ByteArray(input.length)
                    System.arraycopy(buf, 0, out, 0, input.length)
                    return out
                }
            }
            return null
        } catch (e: Exception) {
            return null
        } finally {
            try {
                socket?.close()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun plainQuery(query: ByteArray, id: Int): ByteArray? {
        for (ip in plainIps) {
            if (ip == null) continue
            val answer = udpQuery(ip, query, id, 2000)
            if (answer != null) return answer
        }
        return null
    }

    private fun dotQuery(query: ByteArray, id: Int): ByteArray? {
        val ips = dotIps
        if (!useDot || ips.isEmpty() || dotHost.isEmpty()) return null
        for (ip in ips) {
            val answer = dotOnce(ip, query, id)
            if (answer != null) return answer
        }
        return null
    }

    /** DNS-over-TLS: 2-byte length prefix, then the DNS message, inside TLS. */
    private fun dotOnce(ip: InetAddress, query: ByteArray, id: Int): ByteArray? {
        val raw = Socket()
        var ssl: SSLSocket? = null
        try {
            raw.bind(InetSocketAddress(0))
            if (protector != null && !protector!!.protect(raw)) return null
            raw.connect(InetSocketAddress(ip, dotPort), 3500)
            raw.soTimeout = 5000
            ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(raw, dotHost, dotPort, true) as SSLSocket
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            try {
                params.setServerNames(Collections.singletonList(SNIHostName(dotHost)) as MutableList<javax.net.ssl.SNIServerName>)
            } catch (ignored: Exception) {
            }
            ssl.sslParameters = params
            ssl.soTimeout = 5000
            ssl.startHandshake()

            val out = ssl.outputStream
            out.write((query.size shr 8) and 0xFF)
            out.write(query.size and 0xFF)
            out.write(query)
            out.flush()

            val input = ssl.inputStream
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) return null
            val length = (hi shl 8) or lo
            if (length < 12 || length > 65535) return null
            val answer = ByteArray(length)
            var off = 0
            while (off < length) {
                val n = input.read(answer, off, length - off)
                if (n < 0) return null
                off += n
            }
            if (!validResponse(answer, answer.size, id)) return null
            return answer
        } catch (e: Exception) {
            Log.w(TAG, "DoT $ip failed: ${e.javaClass.simpleName}")
            return null
        } finally {
            try {
                ssl?.close()
            } catch (ignored: Exception) {
            }
            try {
                raw.close()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun dohQuery(query: ByteArray, id: Int): ByteArray? {
        val ips = dohIps
        if (!useDoh || ips.isEmpty() || dohHost.isEmpty()) return null
        for (ip in ips) {
            val answer = dohOnce(ip, query, id)
            if (answer != null) return answer
        }
        return null
    }

    private fun dohOnce(ip: InetAddress, query: ByteArray, id: Int): ByteArray? {
        val raw = Socket()
        var ssl: SSLSocket? = null
        try {
            // A fresh TCP Socket has no file descriptor until it is bound or
            // connected, and VpnService.protect(Socket) needs that descriptor.
            // Bind an ephemeral local port first so the socket can be protected
            // before its first packet is routed into our own tun.
            raw.bind(InetSocketAddress(0))
            if (protector != null && !protector!!.protect(raw)) {
                Log.w(TAG, "DoH $ip could not protect the socket")
                return null
            }
            raw.connect(InetSocketAddress(ip, dohPort), 3500)
            raw.soTimeout = 5000
            ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(raw, dohHost, dohPort, true) as SSLSocket
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            try {
                params.setServerNames(Collections.singletonList(SNIHostName(dohHost)) as MutableList<javax.net.ssl.SNIServerName>)
            } catch (ignored: Exception) {
            }
            ssl.sslParameters = params
            ssl.soTimeout = 5000
            ssl.startHandshake()

            val head = StringBuilder()
            head.append("POST ").append(dohPath).append(" HTTP/1.1\r\n")
            head.append("Host: ").append(dohHost)
            if (dohPort != 443) head.append(':').append(dohPort)
            head.append("\r\n")
            head.append("Accept: application/dns-message\r\n")
            head.append("Content-Type: application/dns-message\r\n")
            head.append("Content-Length: ").append(query.size).append("\r\n")
            head.append("User-Agent: Hole-Shield/2.3.2\r\n")
            head.append("Connection: close\r\n\r\n")
            val out = ssl.outputStream
            out.write(head.toString().toByteArray(StandardCharsets.US_ASCII))
            out.write(query)
            out.flush()

            val all = ByteArrayOutputStream(1024)
            val input = ssl.inputStream
            val buf = ByteArray(2048)
            var n = input.read(buf)
            while (n > 0) {
                all.write(buf, 0, n)
                if (all.size() > 131072) break
                n = input.read(buf)
            }
            val answer = parseHttpBody(all.toByteArray(), id)
            if (answer == null) {
                Log.w(
                    TAG,
                    "DoH $ip returned an unusable response (${all.size()} bytes)",
                )
            }
            return answer
        } catch (e: Exception) {
            Log.w(
                TAG,
                "DoH $ip failed: ${e.javaClass.simpleName}" +
                    (e.message?.let { " $it" } ?: ""),
            )
            return null
        } finally {
            try {
                ssl?.close()
            } catch (ignored: Exception) {
            }
            try {
                raw.close()
            } catch (ignored: Exception) {
            }
        }
    }
}
