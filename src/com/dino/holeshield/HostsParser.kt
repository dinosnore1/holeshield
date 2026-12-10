package com.dino.holeshield

import java.util.Locale

/**
 * Parses the line formats used by hosts files and DNS blocklists.
 *
 * Supported inputs include plain domains, hosts entries such as
 * `0.0.0.0 ads.example.com`, adblock domain rules such as
 * `||ads.example.com^$third-party`, and wildcard entries such as
 * `*.tracker.example.com`. Comments and IP-only lines are ignored.
 *
 * This runs once per downloaded line, so it deliberately avoids regular
 * expressions and unnecessary string allocations.
 */
object HostsParser {

    /** Returns a normalized domain, or "" when the line is not usable. */
    @JvmStatic
    fun parseLine(raw: String?): String {
        if (raw == null) return ""
        var line = raw.trim()
        val len = line.length
        if (len == 0) return ""

        val first = line[0]
        if (first == '#' || first == '!' || first == '[') return ""
        if (len >= 2 && first == '/' && line[1] == '/') return ""

        if (len >= 2 && first == '|' && line[1] == '|') {
            line = line.substring(2)
            val cut = firstOf(line, '^', '/', '$')
            if (cut >= 0) line = line.substring(0, cut)
            return normalizeDomain(line)
        }

        var firstEnd = 0
        while (firstEnd < len && !isSpace(line[firstEnd])) firstEnd++
        if (firstEnd < len) {
            val token = line.substring(0, firstEnd)
            if (isIpLiteral(token)) {
                var start = firstEnd
                while (start < len && isSpace(line[start])) start++
                var end = start
                while (end < len && !isSpace(line[end])) end++
                line = if (start < end) line.substring(start, end) else ""
            } else {
                line = token
            }
        }
        return normalizeDomain(line)
    }

    /** Normalizes a domain and rejects comments, IPs and malformed names. */
    @JvmStatic
    fun normalizeDomain(raw: String?): String {
        if (raw == null) return ""
        val value = raw.trim()
        var start = 0
        var end = value.length
        if (end == 0) return ""

        if (end - start >= 2 && value[start] == '*' && value[start + 1] == '.') {
            start += 2
        }
        if (start < end && value[start] == '.') start++
        if (end > start && value[end - 1] == '.') end--
        if (end <= start) return ""

        var dot = false
        var upper = false
        var previousDot = false
        for (i in start until end) {
            val ch = value[i]
            if (ch == '.') {
                if (previousDot) return ""
                dot = true
                previousDot = true
                continue
            }
            previousDot = false
            if (ch in 'A'..'Z') {
                upper = true
                continue
            }
            val ok = ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_'
            if (!ok) return ""
        }
        if (!dot || end - start > 253 || isIpv4(value, start, end)) return ""

        var line = value.substring(start, end)
        if (upper) line = line.lowercase(Locale.US)
        if (line == "localhost" || line.startsWith("localhost.") ||
            line == "local" || line == "broadcasthost"
        ) {
            return ""
        }
        return line
    }

    /** True for IPv4 and IPv6 literals, including IPv6 zone/port suffixes. */
    @JvmStatic
    fun isIpLiteral(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false
        if (value.indexOf(':') >= 0) return true
        return isIpv4(value, 0, value.length)
    }

    private fun isIpv4(value: String, start: Int, end: Int): Boolean {
        var parts = 0
        var digits = 0
        var number = 0
        for (i in start until end) {
            val ch = value[i]
            if (ch == '.') {
                if (digits == 0 || parts >= 3) return false
                parts++
                digits = 0
                number = 0
                continue
            }
            if (ch < '0' || ch > '9') return false
            digits++
            if (digits > 3) return false
            number = number * 10 + (ch - '0')
            if (number > 255) return false
        }
        return parts == 3 && digits > 0
    }

    private fun isSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n'

    private fun firstOf(value: String, a: Char, b: Char, c: Char): Int {
        var first = value.indexOf(a)
        val second = value.indexOf(b)
        if (second >= 0 && (first < 0 || second < first)) first = second
        val third = value.indexOf(c)
        if (third >= 0 && (first < 0 || third < first)) first = third
        return first
    }
}
