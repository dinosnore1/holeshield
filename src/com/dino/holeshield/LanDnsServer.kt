package com.dino.holeshield

import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A small DNS listener for other devices on the LAN. Android cannot bind port
 * 53 without root, so this uses a high port (5354 by default) over UDP and TCP.
 */
internal class LanDnsServer(
    private val serverPort: Int,
    private val handler: Handler,
) {
    fun interface Handler {
        fun resolve(query: ByteArray, client: String?): ByteArray?
    }

    companion object {
        private const val TAG = "HoleShield"

        private fun message(e: Exception): String =
            e.message ?: e.javaClass.simpleName
    }

    @Volatile
    private var isRunning = false

    @Volatile
    private var lastErrorText = ""

    private var udp: DatagramSocket? = null
    private var tcp: ServerSocket? = null
    private var udpThread: Thread? = null
    private var tcpThread: Thread? = null
    private var pool: ThreadPoolExecutor? = null

    fun start(): Boolean {
        if (isRunning) return true
        if (serverPort < 1 || serverPort > 65535) {
            lastErrorText = "Invalid LAN DNS port"
            return false
        }
        try {
            val socket = DatagramSocket(null)
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", serverPort))
            socket.soTimeout = 1000
            udp = socket
        } catch (e: Exception) {
            lastErrorText = "UDP $serverPort: ${message(e)}"
            closeQuietly()
            return false
        }
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress("0.0.0.0", serverPort))
            server.soTimeout = 1000
            tcp = server
        } catch (e: Exception) {
            // UDP is still useful; keep serving it.
            tcp = null
            lastErrorText = "UDP only; TCP $serverPort is unavailable"
        }

        pool = ThreadPoolExecutor(
            4, 8, 30L, TimeUnit.SECONDS,
            ArrayBlockingQueue(128),
            ThreadPoolExecutor.DiscardPolicy(),
        )
        isRunning = true

        udpThread = Thread({ udpLoop() }, "lan-dns-udp")
        udpThread?.isDaemon = true
        udpThread?.start()

        if (tcp != null) {
            tcpThread = Thread({ tcpLoop() }, "lan-dns-tcp")
            tcpThread?.isDaemon = true
            tcpThread?.start()
        }
        Log.i(TAG, "LAN DNS listening on 0.0.0.0:$serverPort")
        return true
    }

    private fun udpLoop() {
        val buf = ByteArray(4096)
        while (isRunning) {
            try {
                val socket = udp ?: continue
                val input = DatagramPacket(buf, buf.size)
                socket.receive(input)
                if (input.length < 12) continue
                val query = ByteArray(input.length)
                System.arraycopy(buf, 0, query, 0, input.length)
                val from = InetSocketAddress(input.address, input.port)
                pool?.execute {
                    val reply = handler.resolve(query, from.address.hostAddress)
                        ?: return@execute
                    try {
                        socket.send(DatagramPacket(reply, reply.size, from))
                    } catch (ignored: Exception) {
                    }
                }
            } catch (e: Exception) {
                if (!isRunning) return
                // A receive timeout is normal and just lets us check isRunning.
            }
        }
    }

    private fun tcpLoop() {
        while (isRunning) {
            try {
                val server = tcp ?: return
                val socket = server.accept()
                pool?.execute { serveTcp(socket) }
            } catch (e: Exception) {
                if (!isRunning) return
            }
        }
    }

    private fun serveTcp(socket: Socket) {
        try {
            socket.soTimeout = 15000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            val client = socket.inetAddress.hostAddress
            for (i in 0 until 16) {
                if (!isRunning) break
                val len: Int
                try {
                    len = input.readUnsignedShort()
                } catch (eof: Exception) {
                    break
                }
                if (len < 12 || len > 8192) break
                val query = ByteArray(len)
                input.readFully(query)
                val reply = handler.resolve(query, client) ?: break
                output.writeShort(reply.size)
                output.write(reply)
                output.flush()
            }
        } catch (ignored: Exception) {
        } finally {
            try {
                socket.close()
            } catch (ignored: Exception) {
            }
        }
    }

    fun stop() {
        isRunning = false
        pool?.let { executor ->
            try {
                executor.shutdownNow()
            } catch (ignored: Exception) {
            }
            pool = null
        }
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
        udpThread = null
        tcpThread = null
    }

    private fun closeQuietly() {
        try {
            udp?.close()
        } catch (ignored: Exception) {
        }
        udp = null
        isRunning = false
    }

    fun lastError(): String = lastErrorText

    fun port(): Int = serverPort

    fun running(): Boolean = isRunning
}
