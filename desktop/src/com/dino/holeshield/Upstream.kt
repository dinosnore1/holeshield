package com.dino.holeshield

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale

/** DoH and plain-UDP upstream resolution with a small TTL cache. */
internal interface Resolver {
    fun resolve(payload: ByteArray, query: DnsPacket.Query): Upstream.Result?
}

internal class Upstream(
    private val prefs: DesktopPrefs,
    private val dnsCache: DnsCache,
) : Resolver {

    class Result(
        packet: ByteArray?,
        rcode: Int,
        cached: Boolean,
        upstream: String?,
    ) {
        @JvmField val packet: ByteArray? = packet
        @JvmField val rcode: Int = rcode
        @JvmField val cached: Boolean = cached
        @JvmField val upstream: String = upstream ?: ""
    }

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    @Volatile
    private var lastError = ""

    @Volatile
    private var dohDown = false

    fun cache(): DnsCache = dnsCache

    fun flush() {
        dnsCache.clear()
    }

    /**
     * Explains a DoH downgrade, or returns an empty string when lookups use
     * the configured upstream. Plain DNS is only reported when the user did
     * not choose it, so an explicit plain setup stays silent.
     */
    fun warning(): String {
        if (prefs.get("upstreamMode", "doh") == "plain" || !dohDown) return ""
        return "DoH is unavailable; queries use plain DNS " +
            prefs.get("plainUpstream", DesktopPrefs.DEFAULT_PLAIN) + "."
    }

    /** Clears the downgrade flag, for example after new settings are applied. */
    fun reset() {
        dohDown = false
        lastError = ""
    }

    override fun resolve(payload: ByteArray, query: DnsPacket.Query): Result {
        val key = DnsCache.key(query.name, query.type, query.qclass)
        val hit = dnsCache.get(key)
        if (hit != null) {
            return Result(
                hit.clone(), DnsPacket.rcode(hit, hit.size),
                true, "cache",
            )
        }

        val encrypted = prefs.get("upstreamMode", "doh") != "plain"
        var result: Result?
        if (encrypted) {
            result = resolveDoh(payload, query)
            if (result == null) {
                dohDown = true
                result = resolvePlain(payload, query)
            } else {
                dohDown = false
            }
        } else {
            result = resolvePlain(payload, query)
        }

        if (result == null) {
            return Result(null, 2, false, if (encrypted) "DoH" else "plain")
        }

        val packet = result.packet
        if (packet != null) {
            val rcode = DnsPacket.rcode(packet, packet.size)
            if (rcode == 0 || rcode == 3) {
                dnsCache.put(
                    key, packet.clone(),
                    DnsPacket.minTtl(packet, packet.size),
                )
            }
        }
        return result
    }

    private fun resolveDoh(payload: ByteArray, query: DnsPacket.Query): Result? {
        val url = prefs.get("dohUrl", DesktopPrefs.DEFAULT_DOH)
        return try {
            val request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/dns-message")
                .header("Accept", "application/dns-message")
                .header("User-Agent", "Hole-Shield-Desktop/" + DesktopApp.VERSION)
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofByteArray())
            if (response.statusCode() != 200) {
                lastError = "DoH HTTP ${response.statusCode()}"
                return null
            }
            val body = response.body()
            if (body == null || body.size < 12 || (body[2].toInt() and 0x80) == 0) {
                lastError = "DoH returned an invalid packet"
                return null
            }
            lastError = ""
            Result(body, DnsPacket.rcode(body, body.size), false, "DoH")
        } catch (e: Exception) {
            lastError = "DoH unavailable"
            null
        }
    }

    private fun resolvePlain(payload: ByteArray, query: DnsPacket.Query): Result? {
        val target = prefs.get("plainUpstream", DesktopPrefs.DEFAULT_PLAIN).trim()
        var host = target
        var port = 53
        val colon = target.lastIndexOf(':')
        if (colon > 0 && target.indexOf(':') == colon) {
            host = target.substring(0, colon)
            port = try {
                target.substring(colon + 1).toInt()
            } catch (e: Exception) {
                53
            }
        }
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 4000
                val address = InetAddress.getByName(host)
                socket.send(DatagramPacket(payload, payload.size, address, port))
                val buffer = ByteArray(8192)
                val response = DatagramPacket(buffer, buffer.size)
                socket.receive(response)
                val packet = ByteArray(response.length)
                System.arraycopy(
                    response.data, response.offset, packet, 0,
                    response.length,
                )
                if (packet.size < 12 || (packet[2].toInt() and 0x80) == 0) {
                    lastError = "Plain DNS returned an invalid packet"
                    return@use null
                }
                lastError = ""
                Result(
                    packet, DnsPacket.rcode(packet, packet.size),
                    false, "plain $host",
                )
            }
        } catch (e: Exception) {
            lastError = "Plain DNS unavailable"
            null
        }
    }

    companion object {
        @JvmStatic
        fun describe(prefs: DesktopPrefs): String {
            if (prefs.get("upstreamMode", "doh") == "plain") {
                return "Plain DNS · " + prefs.get("plainUpstream", DesktopPrefs.DEFAULT_PLAIN)
            }
            val url = prefs.get("dohUrl", DesktopPrefs.DEFAULT_DOH)
            var host = url.replaceFirst(Regex("^https?://"), "")
            val slash = host.indexOf('/')
            if (slash >= 0) host = host.substring(0, slash)
            return "Encrypted DoH · " + host.lowercase(Locale.US)
        }
    }
}
