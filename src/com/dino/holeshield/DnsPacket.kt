package com.dino.holeshield

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.Locale

/**
 * The small slice of DNS this app needs: parse a query, build a blocked
 * answer, and read the smallest TTL out of an upstream response.
 *
 * Deliberately free of Android imports so it can be unit-tested on a desktop
 * JVM (see tools/TestDns).
 */
object DnsPacket {

    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_SVCB = 64
    const val TYPE_HTTPS = 65

    class Query(
        @JvmField val raw: ByteArray,
        @JvmField val length: Int,
        @JvmField val id: Int,
        @JvmField val flags: Int,
        @JvmField val name: String,
        @JvmField val type: Int,
        @JvmField val qclass: Int,
        @JvmField val questionEnd: Int,
    ) {
        @JvmField
        val recursionDesired: Boolean = (flags and 0x0100) != 0
    }

    /** Returns null for anything that is not a well-formed, uncompressed query. */
    @JvmStatic
    fun parseQuery(data: ByteArray?, length: Int): Query? {
        if (data == null || length < 12) return null
        val flags = u16(data, 2)
        if ((flags and 0x8000) != 0) return null // a response, not a query
        if ((flags and 0x7800) != 0) return null // only standard queries
        if (u16(data, 4) < 1) return null // no question

        var off = 12
        val name = StringBuilder()
        var guard = 0
        while (off < length) {
            if (++guard > 128) return null
            val label = data[off].toInt() and 0xFF
            if (label == 0) {
                off++
                break
            }
            if ((label and 0xC0) != 0) return null // compression in a question
            if (label > 63 || off + 1 + label > length) return null
            if (name.length + label + 1 > 253) return null
            for (i in 0 until label) {
                var ch = data[off + 1 + i].toInt() and 0xFF
                if (ch in 65..90) ch += 32
                name.append(ch.toChar())
            }
            name.append('.')
            off += 1 + label
        }
        if (off + 4 > length) return null
        val type = u16(data, off)
        val qclass = u16(data, off + 2)
        off += 4
        val host = if (name.isEmpty()) "" else name.substring(0, name.length - 1)
        return Query(data, length, u16(data, 0), flags, host, type, qclass, off)
    }

    /** True for record types where a sinkhole answer makes sense. */
    @JvmStatic
    fun isBlockableType(type: Int): Boolean =
        type == TYPE_A || type == TYPE_AAAA || type == TYPE_HTTPS ||
            type == TYPE_SVCB || type == 255 // ANY

    @JvmStatic
    fun typeName(type: Int): String = when (type) {
        1 -> "A"
        2 -> "NS"
        5 -> "CNAME"
        6 -> "SOA"
        12 -> "PTR"
        15 -> "MX"
        16 -> "TXT"
        28 -> "AAAA"
        33 -> "SRV"
        35 -> "NAPTR"
        43 -> "DS"
        46 -> "RRSIG"
        47 -> "NSEC"
        48 -> "DNSKEY"
        52 -> "TLSA"
        64 -> "SVCB"
        65 -> "HTTPS"
        255 -> "ANY"
        else -> "TYPE$type"
    }

    @JvmStatic
    fun rcode(data: ByteArray?, length: Int): Int {
        if (data == null || length < 4) return 2
        return u16(data, 2) and 0x0F
    }

    @JvmStatic
    fun rcodeName(rcode: Int): String = when (rcode) {
        0 -> "NOERROR"
        1 -> "FORMERR"
        2 -> "SERVFAIL"
        3 -> "NXDOMAIN"
        4 -> "NOTIMP"
        5 -> "REFUSED"
        else -> "RCODE$rcode"
    }

    /** CNAME targets in the answer section, lowercased. */
    @JvmStatic
    fun cnameTargets(data: ByteArray?, length: Int): MutableList<String> {
        val out = ArrayList<String>()
        if (data == null || length < 12 || (u16(data, 2) and 0x8000) == 0) return out
        val qd = u16(data, 4)
        val an = u16(data, 6)
        var off = 12
        for (i in 0 until qd) {
            off = skipName(data, length, off)
            if (off < 0 || off + 4 > length) return out
            off += 4
        }
        for (i in 0 until an) {
            off = skipName(data, length, off)
            if (off < 0 || off + 10 > length) break
            val type = u16(data, off)
            val rdlen = u16(data, off + 8)
            val rdata = off + 10
            if (rdata + rdlen > length) break
            if (type == 5) {
                val target = readName(data, length, rdata)
                if (target.isNotEmpty()) out.add(target)
            }
            off = rdata + rdlen
        }
        return out
    }

    private fun readName(d: ByteArray, len: Int, off: Int): String {
        val sb = StringBuilder()
        var next = off
        var guard = 0
        while (next >= 0 && next < len) {
            if (++guard > 128) return ""
            val l = d[next].toInt() and 0xFF
            if (l == 0) break
            if ((l and 0xC0) == 0xC0) {
                if (next + 1 >= len) return ""
                next = ((l and 0x3F) shl 8) or (d[next + 1].toInt() and 0xFF)
                continue
            }
            if (l > 63 || next + 1 + l > len) return ""
            if (sb.length + l + 1 > 253) return ""
            for (i in 0 until l) {
                var ch = d[next + 1 + i].toInt() and 0xFF
                if (ch in 65..90) ch += 32
                sb.append(ch.toChar())
            }
            sb.append('.')
            next += 1 + l
        }
        if (sb.isEmpty()) return ""
        return sb.substring(0, sb.length - 1)
    }

    /**
     * A 0.0.0.0 A record, NODATA for AAAA (so clients fall back to the A
     * query) and NXDOMAIN for HTTPS/SVCB and anything else.
     */
    @JvmStatic
    fun blockedReply(q: Query): ByteArray = blockedReply(q, 0)

    /**
     * Blocked answer in the configured style:
     * 0 = sinkhole 0.0.0.0, 1 = NXDOMAIN, 2 = NODATA.
     */
    @JvmStatic
    fun blockedReply(q: Query, mode: Int): ByteArray {
        if (mode == 1) return errorReply(q, 3)
        if (mode == 2) return errorReply(q, 0)

        var rcode = 0
        var withAnswer = q.type == TYPE_A || q.type == 255
        if (q.type == TYPE_AAAA) {
            withAnswer = false
        } else if (!withAnswer) {
            rcode = 3
        }

        val extra = if (withAnswer) 16 else 0
        val out = ByteArray(q.questionEnd + extra)
        System.arraycopy(q.raw, 0, out, 0, q.questionEnd)

        var flags = 0x8000 or 0x0080 // response, recursion available
        if (q.recursionDesired) flags = flags or 0x0100
        flags = flags or rcode
        put16(out, 2, flags)
        put16(out, 4, 1) // QDCOUNT
        put16(out, 6, if (withAnswer) 1 else 0) // ANCOUNT
        put16(out, 8, 0)
        put16(out, 10, 0)

        if (withAnswer) {
            val o = q.questionEnd
            out[o] = 0xC0.toByte() // pointer to the question name
            out[o + 1] = 0x0C
            put16(out, o + 2, TYPE_A)
            put16(out, o + 4, 1) // IN
            put32(out, o + 6, 60) // TTL
            put16(out, o + 10, 4)
            // 0.0.0.0 already zeroed
        }
        return out
    }

    @JvmStatic
    fun errorReply(q: Query, rcode: Int): ByteArray {
        val out = ByteArray(q.questionEnd)
        System.arraycopy(q.raw, 0, out, 0, q.questionEnd)
        var flags = 0x8000 or 0x0080 or (if (q.recursionDesired) 0x0100 else 0)
        flags = flags or (rcode and 0x0F)
        put16(out, 2, flags)
        put16(out, 4, 1)
        put16(out, 6, 0)
        put16(out, 8, 0)
        put16(out, 10, 0)
        return out
    }

    /** Patch the transaction id of a cached/forwarded response. */
    @JvmStatic
    fun setTransactionId(packet: ByteArray?, id: Int) {
        if (packet == null || packet.size < 2) return
        packet[0] = ((id shr 8) and 0xFF).toByte()
        packet[1] = (id and 0xFF).toByte()
    }

    /**
     * Smallest answer TTL in a response, clamped to something sane. Used to
     * decide how long the local cache may keep it. Returns 60 when in doubt.
     */
    @JvmStatic
    fun minTtl(data: ByteArray?, length: Int): Int {
        if (data == null || length < 12) return 60
        val qd = u16(data, 4)
        val an = u16(data, 6)
        var off = 12
        for (i in 0 until qd) {
            off = skipName(data, length, off)
            if (off < 0 || off + 4 > length) return 60
            off += 4
        }
        var min = Int.MAX_VALUE
        for (i in 0 until an) {
            off = skipName(data, length, off)
            if (off < 0 || off + 10 > length) break
            val type = u16(data, off)
            val ttl = u32(data, off + 4)
            val rdlen = u16(data, off + 8)
            off += 10
            if (off + rdlen > length) break
            if (type != 41 && ttl < min) min = ttl.toInt()
            off += rdlen
        }
        if (min == Int.MAX_VALUE) return 60
        if (min < 10) min = 10
        if (min > 3600) min = 3600
        return min
    }

    @JvmStatic
    fun buildQuery(id: Int, name: String?, type: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        out.write((id shr 8) and 0xFF)
        out.write(id and 0xFF)
        out.write(0x01) // RD
        out.write(0x00)
        out.write(0); out.write(1) // QDCOUNT
        for (i in 0 until 6) out.write(0)
        var clean = name?.trim()?.lowercase(Locale.US) ?: ""
        if (clean.endsWith(".")) clean = clean.substring(0, clean.length - 1)
        if (clean.isNotEmpty()) {
            for (label in clean.split('.')) {
                val b = label.toByteArray(Charsets.US_ASCII)
                if (b.isEmpty() || b.size > 63) return null
                out.write(b.size)
                out.write(b, 0, b.size)
            }
        }
        out.write(0)
        out.write((type shr 8) and 0xFF)
        out.write(type and 0xFF)
        out.write(0); out.write(1) // IN
        return out.toByteArray()
    }

    /**
     * A/AAAA addresses in the answer section of a response. Used to resolve
     * the DoH host through the TV's own LAN DNS server rather than through
     * this VPN (which may be circular).
     */
    @JvmStatic
    fun addresses(data: ByteArray?, length: Int): MutableList<InetAddress> {
        val out = ArrayList<InetAddress>()
        if (data == null || length < 12 || (u16(data, 2) and 0x8000) == 0) return out
        val qd = u16(data, 4)
        val an = u16(data, 6)
        var off = 12
        for (i in 0 until qd) {
            off = skipName(data, length, off)
            if (off < 0 || off + 4 > length) return out
            off += 4
        }
        for (i in 0 until an) {
            off = skipName(data, length, off)
            if (off < 0 || off + 10 > length) break
            val type = u16(data, off)
            val rdlen = u16(data, off + 8)
            off += 10
            if (off + rdlen > length) break
            if ((type == TYPE_A && rdlen == 4) || (type == TYPE_AAAA && rdlen == 16)) {
                val raw = ByteArray(rdlen)
                System.arraycopy(data, off, raw, 0, rdlen)
                try {
                    out.add(InetAddress.getByAddress(raw))
                } catch (ignored: Exception) {
                }
            }
            off += rdlen
        }
        return out
    }

    private fun skipName(d: ByteArray, len: Int, off: Int): Int {
        var guard = 0
        var o = off
        while (o >= 0 && o < len) {
            if (++guard > 128) return -1
            val l = d[o].toInt() and 0xFF
            if (l == 0) return o + 1
            if ((l and 0xC0) == 0xC0) return if (o + 2 <= len) o + 2 else -1
            if (l > 63) return -1
            o += 1 + l
        }
        return -1
    }

    @JvmStatic
    fun u16(d: ByteArray, off: Int): Int =
        ((d[off].toInt() and 0xFF) shl 8) or (d[off + 1].toInt() and 0xFF)

    @JvmStatic
    fun u32(d: ByteArray, off: Int): Long =
        ((d[off].toInt() and 0xFF).toLong() shl 24) or
            ((d[off + 1].toInt() and 0xFF).toLong() shl 16) or
            ((d[off + 2].toInt() and 0xFF).toLong() shl 8) or
            (d[off + 3].toInt() and 0xFF).toLong()

    @JvmStatic
    fun put16(d: ByteArray, off: Int, v: Int) {
        d[off] = ((v shr 8) and 0xFF).toByte()
        d[off + 1] = (v and 0xFF).toByte()
    }

    @JvmStatic
    fun put32(d: ByteArray, off: Int, v: Long) {
        d[off] = ((v shr 24) and 0xFF).toByte()
        d[off + 1] = ((v shr 16) and 0xFF).toByte()
        d[off + 2] = ((v shr 8) and 0xFF).toByte()
        d[off + 3] = (v and 0xFF).toByte()
    }
}
