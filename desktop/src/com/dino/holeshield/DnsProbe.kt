package com.dino.holeshield

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Tiny DNS client used by the VM smoke tests. */
class DnsProbe {
    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            if (args.size < 2) {
                System.err.println("usage: DnsProbe PORT NAME")
                System.exit(2)
            }
            val port: Int
            try {
                port = args[0].toInt()
            } catch (e: Exception) {
                System.err.println("invalid port")
                System.exit(2)
                return
            }
            val name = args[1]
            try {
                val query = DnsPacket.buildQuery(0x4d2, name, DnsPacket.TYPE_A)
                if (query == null) {
                    System.err.println("invalid name")
                    System.exit(2)
                    return
                }
                DatagramSocket().use { socket ->
                    socket.soTimeout = 5000
                    socket.send(
                        DatagramPacket(
                            query, query.size,
                            InetAddress.getLoopbackAddress(), port,
                        ),
                    )
                    val buffer = ByteArray(8192)
                    val response = DatagramPacket(buffer, buffer.size)
                    socket.receive(response)
                    val packet = ByteArray(response.length)
                    System.arraycopy(
                        response.data, response.offset, packet,
                        0, packet.size,
                    )
                    if (packet.size < 12) {
                        System.err.println("short response")
                        System.exit(3)
                        return@use
                    }
                    println(
                        "rcode=" + DnsPacket.rcodeName(
                            DnsPacket.rcode(packet, packet.size),
                        ),
                    )
                    var answers = 0
                    for (address in DnsPacket.addresses(packet, packet.size)) {
                        println(address.hostAddress)
                        answers++
                    }
                    if (answers == 0) {
                        System.err.println("no A/AAAA answers")
                        System.exit(3)
                    }
                }
            } catch (e: Exception) {
                System.err.println("dns probe failed: ${e.message}")
                System.exit(2)
            }
        }
    }
}
