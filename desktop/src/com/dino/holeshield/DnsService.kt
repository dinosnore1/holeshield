package com.dino.holeshield

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Local DNS listener. UDP and TCP share the same port, exactly like a normal
 * resolver. The service keeps running when the dashboard or UI is closed.
 */
internal class DnsService(
    private val prefs: DesktopPrefs,
    private val filter: FilterEngine,
    private val stats: StatsStore,
    private val resolver: Resolver,
) {

    fun interface Listener {
        fun changed()
    }

    @Volatile
    private var isRunning = false

    @Volatile
    private var portValue = 0

    @Volatile
    private var bindErrorText = ""

    @Volatile
    private var tcpErrorText = ""

    private var udp: DatagramSocket? = null
    private var tcp: ServerSocket? = null
    private var udpThread: Thread? = null
    private var tcpThread: Thread? = null
    private var pool: ExecutorService? = null
    private var listener: Listener? = null

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    @Synchronized
    fun start(): Boolean {
        stop()
        val configured = prefs.getInt("dnsPort", 53)
        val bind = prefs.get("bindAddress", "0.0.0.0")
        bindErrorText = ""
        tcpErrorText = ""
        var bound = bind(configured, bind)
        if (!bound && configured == 53) {
            bound = bind(5354, bind)
            if (bound) {
                bindErrorText =
                    "Port 53 needs administrator rights; listening on 5354 instead."
            }
        }
        if (!bound) {
            if (bindErrorText.isEmpty()) {
                bindErrorText = "Could not bind DNS on port $configured. " +
                    "Another resolver may be using it."
            }
            isRunning = false
            return false
        }
        isRunning = true
        pool = Executors.newFixedThreadPool(6) { runnable ->
            val t = Thread(runnable, "dns-worker")
            t.isDaemon = true
            t
        }
        udpThread = Thread({ udpLoop() }, "dns-udp")
        udpThread?.isDaemon = true
        udpThread?.start()
        tcpThread = Thread({ tcpLoop() }, "dns-tcp")
        tcpThread?.isDaemon = true
        tcpThread?.start()
        listener?.changed()
        return true
    }

    private fun bind(wanted: Int, address: String): Boolean {
        // An ephemeral UDP port can collide with a TCP listener that Windows
        // already owns, so ask the system for another one before giving up.
        val attempts = if (wanted == 0) 5 else 1
        for (i in 0 until attempts) {
            if (bindOnce(wanted, address)) return true
        }
        return false
    }

    private fun bindOnce(wanted: Int, address: String): Boolean {
        try {
            val udpAddress: InetSocketAddress = if (address.isEmpty() ||
                address == "0.0.0.0" || address == "*"
            ) {
                InetSocketAddress(wanted)
            } else {
                InetSocketAddress(InetAddress.getByName(address), wanted)
            }
            val socket = DatagramSocket(null)
            socket.reuseAddress = true
            socket.bind(udpAddress)
            socket.receiveBufferSize = 256 * 1024
            udp = socket
            portValue = socket.localPort

            val server = ServerSocket()
            server.reuseAddress = true
            val boundAddress = udpAddress.address
            if (boundAddress == null) {
                server.bind(InetSocketAddress(portValue))
            } else {
                server.bind(InetSocketAddress(boundAddress, portValue))
            }
            tcp = server
            return true
        } catch (e: Exception) {
            bindErrorText = "Could not bind DNS: ${message(e)}"
            try {
                udp?.close()
            } catch (ignored: Exception) {
            }
            udp = null
            return false
        }
    }

    @Synchronized
    fun stop() {
        isRunning = false
        try {
            udp?.close()
        } catch (ignored: Exception) {
        }
        try {
            tcp?.close()
        } catch (ignored: Exception) {
        }
        udp = null
        tcp = null
        pool?.shutdownNow()
        pool = null
        listener?.changed()
    }

    private fun udpLoop() {
        val buffer = ByteArray(4096)
        while (isRunning) {
            val socket = udp ?: break
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val payload = packet.data.copyOf(packet.length)
                val address = packet.address
                val remotePort = packet.port
                val executor = pool ?: continue
                executor.submit {
                    try {
                        val reply = resolve(payload, address.hostAddress)
                        if (reply != null && udp != null) {
                            udp?.send(
                                DatagramPacket(reply, reply.size, address, remotePort),
                            )
                        }
                    } catch (ignored: Exception) {
                    }
                }
            } catch (e: Exception) {
                if (!isRunning) return
            }
        }
    }

    private fun tcpLoop() {
        while (isRunning) {
            val server = tcp ?: break
            try {
                val socket = server.accept()
                val executor = pool
                if (executor == null) {
                    socket.close()
                    continue
                }
                executor.submit { handleTcp(socket) }
            } catch (e: Exception) {
                if (!isRunning) return
            }
        }
    }

    private fun handleTcp(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 10000
                val input = DataInputStream(s.inputStream)
                val output = DataOutputStream(s.outputStream)
                val client = s.inetAddress.hostAddress
                while (isRunning) {
                    val length: Int
                    try {
                        length = input.readUnsignedShort()
                    } catch (e: EOFException) {
                        break
                    } catch (e: SocketTimeoutException) {
                        break
                    }
                    if (length < 12 || length > 65535) break
                    val payload = ByteArray(length)
                    input.readFully(payload)
                    val reply = resolve(payload, client) ?: break
                    output.writeShort(reply.size)
                    output.write(reply)
                    output.flush()
                }
            }
        } catch (ignored: Exception) {
            // A client closing early is normal.
        }
    }

    /** @return a DNS response, or null when the packet is not a query. */
    fun resolve(payload: ByteArray, clientIp: String?): ByteArray? {
        val q: DnsPacket.Query
        try {
            q = DnsPacket.parseQuery(payload, payload.size) ?: return null
        } catch (e: Exception) {
            return null
        }
        if (q.name.isEmpty()) return null

        val client = if (clientIp.isNullOrEmpty()) "unknown" else clientIp
        val start = System.nanoTime()
        val canBlock = prefs.blockingActive() &&
            q.qclass == 1 && DnsPacket.isBlockableType(q.type)

        val decision = if (canBlock) {
            filter.check(q.name, clientIp)
        } else {
            FilterEngine.Decision.NONE
        }

        if (decision.blocked) {
            val reply = DnsPacket.blockedReply(q, prefs.blockedResponseMode())
            stats.record(
                StatsStore.Entry(
                    System.currentTimeMillis(), client,
                    q.name, q.type, "BLOCKED", decision.source, 0, elapsed(start),
                    decision.rule, decision.category, true, false,
                ),
            )
            return reply
        }

        val result = resolver.resolve(payload, q)
        val resultPacket = result?.packet
        if (result == null || resultPacket == null) {
            val reply = DnsPacket.errorReply(q, 2)
            stats.record(
                StatsStore.Entry(
                    System.currentTimeMillis(), client,
                    q.name, q.type, "ERROR",
                    if (result == null) "none" else result.upstream,
                    2, elapsed(start), if (decision.allowed) decision.rule else "",
                    decision.category, false, false,
                ),
            )
            return reply
        }

        if (canBlock && prefs.getBool("blockCname", true) && !decision.allowed) {
            val targets = DnsPacket.cnameTargets(resultPacket, resultPacket.size)
            for (target in targets) {
                val cname = filter.check(target, clientIp)
                if (cname.blocked) {
                    val reply = DnsPacket.blockedReply(q, prefs.blockedResponseMode())
                    stats.record(
                        StatsStore.Entry(
                            System.currentTimeMillis(), client,
                            q.name, q.type, "BLOCKED", cname.source,
                            DnsPacket.rcode(resultPacket, resultPacket.size),
                            elapsed(start), "CNAME $target", cname.category,
                            true, false,
                        ),
                    )
                    return reply
                }
            }
        }

        val reply = resultPacket.clone()
        DnsPacket.setTransactionId(reply, q.id)
        val status = when {
            decision.allowed -> "ALLOWED"
            result.cached -> "CACHED"
            else -> "FORWARDED"
        }
        stats.record(
            StatsStore.Entry(
                System.currentTimeMillis(), client, q.name,
                q.type, status, result.upstream,
                DnsPacket.rcode(reply, reply.size),
                elapsed(start), if (decision.allowed) decision.rule else "",
                decision.category, false, result.cached,
            ),
        )
        return reply
    }

    fun flushCache() {
        (resolver as? Upstream)?.flush()
    }

    fun upstreamWarning(): String = (resolver as? Upstream)?.warning() ?: ""

    fun running(): Boolean = isRunning

    fun actualPort(): Int = portValue

    fun bindError(): String = bindErrorText

    fun tcpError(): String = tcpErrorText

    companion object {
        @JvmStatic
        fun clientName(ip: String?): String {
            if (ip.isNullOrEmpty()) return "unknown"
            if (ip == "127.0.0.1" || ip == "::1" ||
                ip == "0:0:0:0:0:0:0:1" || ip.startsWith("127.")
            ) {
                return "this computer"
            }
            return ip
        }

        private fun elapsed(startNanos: Long): Long {
            val ms = (System.nanoTime() - startNanos) / 1_000_000L
            return maxOf(0L, ms)
        }

        private fun message(e: Exception): String = e.message ?: e.toString()
    }
}
