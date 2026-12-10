package com.dino.holeshield

import java.net.InetAddress

/**
 * Builds the IP/UDP packet that carries a DNS answer back into the tun device.
 * Pure Java so it can be verified off-device.
 */
object IpPacket {

    /** Source address of a tun packet, for the client list. */
    @JvmStatic
    fun sourceAddress(packet: ByteArray?, length: Int): String {
        if (packet == null || length < 1) return ""
        val version = (packet[0].toInt() shr 4) and 0x0F
        if (version == 4) {
            if (length < 20) return ""
            val ihl = (packet[0].toInt() and 0x0F) * 4
            if (ihl < 20 || length < ihl) return ""
            return "${packet[12].toInt() and 0xFF}.${packet[13].toInt() and 0xFF}." +
                "${packet[14].toInt() and 0xFF}.${packet[15].toInt() and 0xFF}"
        }
        if (version == 6) {
            if (length < 40) return ""
            val addr = ByteArray(16)
            System.arraycopy(packet, 8, addr, 0, 16)
            try {
                return InetAddress.getByAddress(addr).hostAddress ?: ""
            } catch (ignored: Exception) {
            }
        }
        return ""
    }

    /**
     * Returns the UDP payload of an IPv4 or IPv6 packet read from the tun. The
     * tun device hands us whole IP packets, but the DNS parser below expects
     * only the DNS message, so the IP and UDP headers are skipped.
     *
     * @return a fresh copy of the payload, or null when this is not a complete,
     *         unfragmented UDP packet
     */
    @JvmStatic
    fun udpPayload(request: ByteArray?, length: Int): ByteArray? {
        if (request == null || length < 1) return null
        var off: Int
        val version = (request[0].toInt() shr 4) and 0x0F
        if (version == 4) {
            if (length < 20) return null
            val ihl = (request[0].toInt() and 0x0F) * 4
            if (ihl < 20 || length < ihl + 8) return null
            if ((request[9].toInt() and 0xFF) != 17) return null
            if ((DnsPacket.u16(request, 6) and 0x1FFF) != 0) return null
            off = ihl + 8
        } else if (version == 6) {
            if (length < 48) return null
            var next = request[6].toInt() and 0xFF
            off = 40
            var guard = 0
            while (next != 17) {
                if (++guard > 8) return null
                if (next == 0 || next == 43 || next == 60) {
                    if (off + 2 > length) return null
                    val hlen = ((request[off + 1].toInt() and 0xFF) + 1) * 8
                    if (off + hlen > length) return null
                    next = request[off].toInt() and 0xFF
                    off += hlen
                } else if (next == 44) {
                    if (off + 8 > length) return null
                    next = request[off].toInt() and 0xFF
                    off += 8
                } else {
                    return null
                }
            }
            if (off + 8 > length) return null
            off += 8
        } else {
            return null
        }

        val udpLength = DnsPacket.u16(request, off - 4)
        if (udpLength < 8) return null
        val end = off - 8 + udpLength
        if (end > length) return null
        val payload = ByteArray(end - off)
        System.arraycopy(request, off, payload, 0, payload.size)
        return payload
    }

    /**
     * @param request an IPv4 or IPv6 UDP packet read from the tun
     * @param length how many bytes of `request` are valid
     * @param payload the DNS response
     * @return a reply packet with source/destination swapped, or null
     */
    @JvmStatic
    fun udpReply(request: ByteArray?, length: Int, payload: ByteArray?): ByteArray? {
        if (request == null || payload == null || length < 1) return null
        val version = (request[0].toInt() shr 4) and 0x0F
        if (version == 4) return ipv4Reply(request, length, payload)
        if (version == 6) return ipv6Reply(request, length, payload)
        return null
    }

    private fun ipv4Reply(req: ByteArray, len: Int, payload: ByteArray): ByteArray? {
        val ihl = (req[0].toInt() and 0x0F) * 4
        if (ihl < 20 || len < ihl + 8) return null
        if ((req[9].toInt() and 0xFF) != 17) return null // UDP
        val total = 20 + 8 + payload.size
        if (total > 65535) return null

        val out = ByteArray(total)
        out[0] = 0x45
        out[1] = 0
        put16(out, 2, total)
        put16(out, 4, 0)
        put16(out, 6, 0x4000) // don't fragment
        out[8] = 64 // TTL
        out[9] = 17
        // swap addresses
        System.arraycopy(req, 16, out, 12, 4)
        System.arraycopy(req, 12, out, 16, 4)
        put16(out, 10, checksum(out, 0, 20))

        val u = 20
        put16(out, u, DnsPacket.u16(req, ihl + 2)) // source port = request dest
        put16(out, u + 2, DnsPacket.u16(req, ihl)) // dest port = request source
        put16(out, u + 4, 8 + payload.size)
        put16(out, u + 6, 0) // checksum optional in IPv4
        System.arraycopy(payload, 0, out, u + 8, payload.size)
        return out
    }

    private fun ipv6Reply(req: ByteArray, len: Int, payload: ByteArray): ByteArray? {
        if (len < 48) return null
        var next = req[6].toInt() and 0xFF
        var off = 40
        var guard = 0
        while (next != 17) {
            if (++guard > 8) return null
            if (next == 0 || next == 43 || next == 60) { // hop-by-hop, routing, dest opts
                if (off + 2 > len) return null
                val hlen = ((req[off + 1].toInt() and 0xFF) + 1) * 8
                if (off + hlen > len) return null
                next = req[off].toInt() and 0xFF
                off += hlen
            } else if (next == 44) { // fragment header
                if (off + 8 > len) return null
                next = req[off].toInt() and 0xFF
                off += 8
            } else {
                return null // not plain UDP
            }
        }
        if (off + 8 > len) return null

        val total = 40 + 8 + payload.size
        val out = ByteArray(total)
        out[0] = 0x60
        put16(out, 4, 8 + payload.size)
        out[6] = 17
        out[7] = 64
        System.arraycopy(req, 24, out, 8, 16) // src = request dst
        System.arraycopy(req, 8, out, 24, 16) // dst = request src

        val u = 40
        put16(out, u, DnsPacket.u16(req, off + 2))
        put16(out, u + 2, DnsPacket.u16(req, off))
        put16(out, u + 4, 8 + payload.size)
        put16(out, u + 6, 0)
        System.arraycopy(payload, 0, out, u + 8, payload.size)

        var sum = 0
        val ulen = 8 + payload.size
        sum = add(sum, out, 8, 32) // pseudo-header addresses
        sum = add(sum, byteArrayOf(0, 0, (ulen shr 8).toByte(), ulen.toByte()), 0, 4)
        sum = add(sum, byteArrayOf(0, 0, 0, 17), 0, 4) // next header (3 zero bytes + 17)
        sum = add(sum, out, u, ulen)
        val ck = fold(sum)
        put16(out, u + 6, if (ck == 0) 0xFFFF else ck)
        return out
    }

    private fun checksum(d: ByteArray, off: Int, len: Int): Int =
        fold(add(0, d, off, len))

    /** Sum 16-bit big-endian words, padding an odd trailing byte. */
    private fun add(initial: Int, d: ByteArray, off: Int, len: Int): Int {
        var sum = initial
        val end = off + len
        var i = off
        while (i + 1 < end) {
            sum += ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) sum += (d[i].toInt() and 0xFF) shl 8
        return sum
    }

    private fun fold(sumIn: Int): Int {
        var sum = sumIn
        while ((sum shr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun put16(d: ByteArray, off: Int, v: Int) {
        d[off] = ((v shr 8) and 0xFF).toByte()
        d[off + 1] = (v and 0xFF).toByte()
    }
}
