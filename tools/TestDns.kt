package com.dino.holeshield

import java.net.InetAddress

/**
 * Desktop checks for the pure-Kotlin DNS and packet code.
 * Build/run with tools/test.sh — no Android device needed.
 */
class TestDns {

    companion object {
        private var passed = 0

        @JvmStatic
        @Throws(Exception::class)
        fun main(args: Array<String>) {
            queryParsing()
            blockedAnswers()
            ttl()
            answerAddresses()
            cnameParsing()
            metadata()
            ipv4Reply()
            ipv6Reply()
            sourceAddresses()
            hostsParsing()
            blocklistPreset()
            webAuth()
            gravityIndex()
            blockedModes()
            println("OK — $passed checks passed")
        }

        private fun check(condition: Boolean, what: String) {
            if (!condition) throw AssertionError("FAILED: $what")
            passed++
        }

        private fun kept(source: LongArray, g: Gravity): Int {
            var n = 0
            for (hash in source) if (g.contains(hash)) n++
            return n
        }

        private fun queryParsing() {
            val q = DnsPacket.buildQuery(0x1234, "Ads.DoubleClick.NET", DnsPacket.TYPE_A)!!
            val parsed = DnsPacket.parseQuery(q, q.size)
            check(parsed != null, "query parses")
            val parsedQuery = parsed!!
            check(parsedQuery.id == 0x1234, "id")
            check(parsedQuery.name == "ads.doubleclick.net", "name lowercased: ${parsedQuery.name}")
            check(parsedQuery.type == DnsPacket.TYPE_A, "type")
            check(parsedQuery.questionEnd == q.size, "question end")

            // A response must not be mistaken for a query.
            val reply = DnsPacket.blockedReply(parsedQuery)
            check(DnsPacket.parseQuery(reply, reply.size) == null, "response rejected as query")

            // Only standard queries (opcode 0) are handled.
            val update = q.clone()
            update[2] = 0x28 // opcode 5, QR still 0
            check(
                DnsPacket.parseQuery(update, update.size) == null,
                "non-standard opcode rejected",
            )
        }

        private fun blockedAnswers() {
            val a = parse("doubleclick.net", DnsPacket.TYPE_A)
            val answer = DnsPacket.blockedReply(a)
            check((DnsPacket.u16(answer, 2) and 0x8000) != 0, "QR set")
            check(DnsPacket.u16(answer, 6) == 1, "one A answer")
            check(DnsPacket.u16(answer, answer.size - 6) == 4, "A rdata is 4 bytes")
            check(
                answer[answer.size - 4].toInt() == 0 && answer[answer.size - 3].toInt() == 0 &&
                    answer[answer.size - 2].toInt() == 0 && answer[answer.size - 1].toInt() == 0,
                "0.0.0.0",
            )

            val aaaa = parse("doubleclick.net", DnsPacket.TYPE_AAAA)
            val noData = DnsPacket.blockedReply(aaaa)
            check(DnsPacket.u16(noData, 6) == 0, "AAAA gets NODATA")
            check((DnsPacket.u16(noData, 2) and 0x0F) == 0, "AAAA rcode 0")

            val https = parse("doubleclick.net", DnsPacket.TYPE_HTTPS)
            val nx = DnsPacket.blockedReply(https)
            check((DnsPacket.u16(nx, 2) and 0x0F) == 3, "HTTPS gets NXDOMAIN")
        }

        private fun ttl() {
            val q = parse("example.com", DnsPacket.TYPE_A)
            val answer = DnsPacket.blockedReply(q)
            check(DnsPacket.minTtl(answer, answer.size) == 60, "blocked TTL 60")

            // Two answers, TTLs 300 and 45.
            val two = answer.copyOf(answer.size + 16)
            DnsPacket.put16(two, 6, 2)
            DnsPacket.put32(two, answer.size - 10, 300)
            val o = answer.size
            two[o] = 0xC0.toByte()
            two[o + 1] = 0x0C
            DnsPacket.put16(two, o + 2, 1)
            DnsPacket.put16(two, o + 4, 1)
            DnsPacket.put32(two, o + 6, 45)
            DnsPacket.put16(two, o + 10, 4)
            two[o + 12] = 93
            two[o + 13] = 184.toByte()
            two[o + 14] = 216.toByte()
            two[o + 15] = 34
            check(DnsPacket.minTtl(two, two.size) == 45, "minimum TTL")
        }

        private fun answerAddresses() {
            val a = parse("example.com", DnsPacket.TYPE_A)
            val answer = DnsPacket.blockedReply(a)
            val v4 = DnsPacket.addresses(answer, answer.size)
            check(v4.size == 1 && v4[0].hostAddress == "0.0.0.0", "A answer parsed")

            val q6 = parse("example.com", DnsPacket.TYPE_AAAA)
            val base = DnsPacket.blockedReply(q6) // NODATA: no answers
            val with6 = base.copyOf(base.size + 28)
            DnsPacket.put16(with6, 6, 1)
            val o = base.size
            with6[o] = 0xC0.toByte()
            with6[o + 1] = 0x0C
            DnsPacket.put16(with6, o + 2, DnsPacket.TYPE_AAAA)
            DnsPacket.put16(with6, o + 4, 1)
            DnsPacket.put32(with6, o + 6, 60)
            DnsPacket.put16(with6, o + 10, 16)
            with6[o + 12] = 0x20
            with6[o + 13] = 0x01
            with6[o + 14] = 0x0d
            with6[o + 15] = 0xb8.toByte()
            with6[o + 27] = 1 // 2001:db8::1
            val v6 = DnsPacket.addresses(with6, with6.size)
            check(
                v6.size == 1 && v6[0].hostAddress == "2001:db8:0:0:0:0:0:1",
                "AAAA answer parsed",
            )
        }

        private fun ipv4Reply() {
            val query = DnsPacket.buildQuery(7, "doubleclick.net", DnsPacket.TYPE_A)!!
            val q = DnsPacket.parseQuery(query, query.size)!!
            val dns = DnsPacket.blockedReply(q)

            val total = 20 + 8 + query.size
            val request = ByteArray(total)
            request[0] = 0x45
            DnsPacket.put16(request, 2, total)
            request[8] = 64
            request[9] = 17
            // src 192.168.1.10, dst 10.111.221.1
            request[12] = 192.toByte()
            request[13] = 1
            request[14] = 1
            request[15] = 10
            request[16] = 10
            request[17] = 111
            request[18] = 221.toByte()
            request[19] = 1
            DnsPacket.put16(request, 20, 45678)
            DnsPacket.put16(request, 22, 53)
            DnsPacket.put16(request, 24, 8 + query.size)
            System.arraycopy(query, 0, request, 28, query.size)

            val payload = IpPacket.udpPayload(request, request.size)
            check(payload != null, "ipv4 payload found")
            val payloadBytes = payload!!
            check(payloadBytes.contentEquals(query), "ipv4 payload intact")
            val parsed = DnsPacket.parseQuery(payloadBytes, payloadBytes.size)
            check(
                parsed != null && parsed.name == "doubleclick.net",
                "ipv4 payload parses as DNS",
            )

            val reply = IpPacket.udpReply(request, request.size, dns)
            check(reply != null, "ipv4 reply built")
            val replyBytes = reply!!
            check(
                (replyBytes[0].toInt() and 0xFF) == 0x45 &&
                    (replyBytes[9].toInt() and 0xFF) == 17,
                "ipv4 header",
            )
            check(u32(replyBytes, 12) == u32(request, 16), "src swapped")
            check(u32(replyBytes, 16) == u32(request, 12), "dst swapped")
            check(DnsPacket.u16(replyBytes, 20) == 53, "source port 53")
            check(DnsPacket.u16(replyBytes, 22) == 45678, "dest port")
            check(DnsPacket.u16(replyBytes, 24) == 8 + dns.size, "udp length")
            check(
                replyBytes.copyOfRange(28, replyBytes.size).contentEquals(dns),
                "payload intact",
            )
            check(headerChecksum(replyBytes) == 0xFFFF, "ipv4 checksum")
        }

        private fun ipv6Reply() {
            val query = DnsPacket.buildQuery(9, "ads.example.com", DnsPacket.TYPE_AAAA)!!
            val q = DnsPacket.parseQuery(query, query.size)!!
            val dns = DnsPacket.blockedReply(q)

            val total = 40 + 8 + query.size
            val request = ByteArray(total)
            request[0] = 0x60
            DnsPacket.put16(request, 4, 8 + query.size)
            request[6] = 17
            request[7] = 64
            val src = ipv6("fd00::10")
            val dst = ipv6("fd00::1")
            System.arraycopy(src, 0, request, 8, 16)
            System.arraycopy(dst, 0, request, 24, 16)
            DnsPacket.put16(request, 40, 5555)
            DnsPacket.put16(request, 42, 53)
            DnsPacket.put16(request, 44, 8 + query.size)
            System.arraycopy(query, 0, request, 48, query.size)

            val payload = IpPacket.udpPayload(request, request.size)
            check(payload != null, "ipv6 payload found")
            val payloadBytes = payload!!
            check(payloadBytes.contentEquals(query), "ipv6 payload intact")
            check(
                DnsPacket.parseQuery(payloadBytes, payloadBytes.size) != null,
                "ipv6 payload parses as DNS",
            )

            val reply = IpPacket.udpReply(request, request.size, dns)
            check(reply != null, "ipv6 reply built")
            val replyBytes = reply!!
            check(
                (replyBytes[0].toInt() and 0xF0) == 0x60 &&
                    (replyBytes[6].toInt() and 0xFF) == 17,
                "ipv6 header",
            )
            check(replyBytes.copyOfRange(8, 24).contentEquals(dst), "v6 src swapped")
            check(replyBytes.copyOfRange(24, 40).contentEquals(src), "v6 dst swapped")
            check(DnsPacket.u16(replyBytes, 40) == 53, "v6 source port")
            check(DnsPacket.u16(replyBytes, 42) == 5555, "v6 dest port")
            check(udp6Checksum(replyBytes) == 0, "ipv6 udp checksum")
        }

        private fun cnameParsing() {
            val query = DnsPacket.buildQuery(3, "www.example.com", DnsPacket.TYPE_A)!!
            val q = DnsPacket.parseQuery(query, query.size)!!
            val target = wireName("tracker.example.net")
            val answerLen = 12 + target.size
            val response = query.copyOf(query.size + answerLen)
            response[2] = 0x81.toByte() // response, recursion available
            response[3] = 0x80.toByte()
            DnsPacket.put16(response, 6, 1) // one answer
            val o = query.size
            response[o] = 0xC0.toByte() // owner = question name
            response[o + 1] = 0x0C
            DnsPacket.put16(response, o + 2, 5) // CNAME
            DnsPacket.put16(response, o + 4, 1)
            DnsPacket.put32(response, o + 6, 60)
            DnsPacket.put16(response, o + 10, target.size)
            System.arraycopy(target, 0, response, o + 12, target.size)

            val names = DnsPacket.cnameTargets(response, response.size)
            check(names.size == 1 && names[0] == "tracker.example.net", "CNAME target parsed")
            check(
                DnsPacket.cnameTargets(query, query.size).isEmpty(),
                "queries have no CNAME targets",
            )

            val qt = DnsPacket.parseQuery(
                DnsPacket.buildQuery(4, "example.com", DnsPacket.TYPE_A), 0,
            )
            check(qt == null, "zero length query rejected")
            check(q.name == "www.example.com", "CNAME question intact")
        }

        private fun metadata() {
            check(DnsPacket.typeName(1) == "A", "type A")
            check(DnsPacket.typeName(28) == "AAAA", "type AAAA")
            check(DnsPacket.typeName(65) == "HTTPS", "type HTTPS")
            check(DnsPacket.typeName(99) == "TYPE99", "unknown type")
            check(DnsPacket.rcodeName(0) == "NOERROR", "rcode NOERROR")
            check(DnsPacket.rcodeName(3) == "NXDOMAIN", "rcode NXDOMAIN")

            val q = DnsPacket.buildQuery(5, "example.com", DnsPacket.TYPE_A)!!
            val parsed = DnsPacket.parseQuery(q, q.size)!!
            val nx = DnsPacket.errorReply(parsed, 3)
            check(DnsPacket.rcode(nx, nx.size) == 3, "rcode parsed")
        }

        private fun wireName(name: String): ByteArray {
            val labels = name.split(".")
            var len = 1
            for (label in labels) len += 1 + label.length
            val out = ByteArray(len)
            var o = 0
            for (label in labels) {
                out[o++] = label.length.toByte()
                for (i in label.indices) out[o++] = label[i].code.toByte()
            }
            out[o] = 0
            return out
        }

        private fun sourceAddresses() {
            val v4 = ByteArray(28)
            v4[0] = 0x45
            v4[9] = 17
            v4[12] = 192.toByte()
            v4[13] = 168.toByte()
            v4[14] = 1
            v4[15] = 10
            check(IpPacket.sourceAddress(v4, v4.size) == "192.168.1.10", "ipv4 source address")

            val v6 = ByteArray(48)
            v6[0] = 0x60
            System.arraycopy(ipv6("fd00::10"), 0, v6, 8, 16)
            check(IpPacket.sourceAddress(v6, v6.size).startsWith("fd00"), "ipv6 source address")
        }

        private fun hostsParsing() {
            check(HostsParser.parseLine("0.0.0.0 ads.example.com") == "ads.example.com", "hosts line")
            check(HostsParser.parseLine("127.0.0.1 localhost").isEmpty(), "localhost ignored")
            check(
                HostsParser.parseLine("255.255.255.255 broadcasthost").isEmpty(),
                "broadcast IP ignored",
            )
            check(HostsParser.parseLine("0.0.0.0 1.2.3.4").isEmpty(), "IP target ignored")
            check(
                HostsParser.parseLine("127.0.0.1 localhost.localdomain").isEmpty(),
                "localdomain ignored",
            )
            check(
                HostsParser.parseLine("||ads.example.com^\$third-party") == "ads.example.com",
                "adblock domain rule",
            )
            check(
                HostsParser.parseLine("*.tracker.example.com") == "tracker.example.com",
                "wildcard line",
            )
            check(
                HostsParser.normalizeDomain("Example.COM.") == "example.com",
                "domain normalization",
            )
        }

        private fun webAuth() {
            check(WebAuth.valid("", "", "", ""), "open dashboard without credentials")
            check(WebAuth.valid("", "secret", "", "secret"), "password-only login")
            check(!WebAuth.valid("", "secret", "", "wrong"), "wrong password rejected")
            check(!WebAuth.valid("", "secret", "", ""), "empty password rejected")

            check(WebAuth.valid("admin", "secret", "admin", "secret"), "username and password login")
            check(!WebAuth.valid("admin", "secret", "other", "secret"), "wrong username rejected")
            check(
                !WebAuth.valid("admin", "secret", "admin", "wrong"),
                "wrong password with username rejected",
            )
            check(!WebAuth.valid("admin", "secret", "", "secret"), "missing username rejected")
            check(
                WebAuth.valid("admin", "", "", ""),
                "username without password leaves dashboard open",
            )

            check(WebAuth.validAuthParam("", "secret", "secret"), "v5 password auth")
            check(!WebAuth.validAuthParam("", "secret", "wrong"), "v5 wrong password rejected")
            check(
                WebAuth.validAuthParam("admin", "secret", "admin:secret"),
                "v5 username:password auth",
            )
            check(
                !WebAuth.validAuthParam("admin", "secret", "admin"),
                "v5 missing password separator rejected",
            )
            check(!WebAuth.validAuthParam("admin", "secret", "other:secret"), "v5 wrong username rejected")
            check(
                WebAuth.validAuthParam("admin", "p:a", "admin:p:a"),
                "v5 password containing colon",
            )
            check(WebAuth.validAuthParam("", "p:a", "p:a"), "v5 password-only with colon")
            check(!WebAuth.validAuthParam("admin", "secret", ""), "v5 empty auth rejected")

            val hashed = WebAuth.hash("secret")
            check(hashed.startsWith("pbkdf2$"), "password is stored as PBKDF2")
            check(WebAuth.isHashed(hashed), "hash record detected")
            check(WebAuth.verify(hashed, "secret"), "hashed password verifies")
            check(!WebAuth.verify(hashed, "wrong"), "wrong hashed password rejected")
            check(WebAuth.valid("", hashed, "", "secret"), "hashed login accepted")
            check(!WebAuth.valid("", hashed, "", "wrong"), "hashed login rejected")
            check(WebAuth.validAuthParam("", hashed, "secret"), "hashed v5 auth")
            check(!WebAuth.verify(WebAuth.hash("a"), "b"), "different hash rejected")
        }

        private fun gravityIndex() {
            val ads = Gravity.clean(
                longArrayOf(
                    Gravity.hash("ads.example.com"),
                    Gravity.hash("shared.example.com"),
                    Gravity.hash("ads.example.com"),
                ),
            )
            val malware = Gravity.clean(
                longArrayOf(
                    Gravity.hash("bad.example.com"),
                    Gravity.hash("shared.example.com"),
                ),
            )
            val g = Gravity.build(
                arrayOf<LongArray?>(ads, malware),
                intArrayOf(Gravity.ADS, Gravity.MALWARE), 100,
            )
            check(g.size() == 3, "gravity merges duplicate domains")
            val shared = Gravity.hash("shared.example.com")
            check((g.flagsOf(shared) and Gravity.ADS) != 0, "shared domain keeps ads flag")
            check((g.flagsOf(shared) and Gravity.MALWARE) != 0, "shared domain keeps malware flag")
            check(g.contains(Gravity.hash("ads.example.com")), "gravity lookup finds a domain")
            check(!g.contains(Gravity.hash("missing.example.com")), "gravity lookup misses")
            val primary = g.primaryCounts(intArrayOf(Gravity.MALWARE, Gravity.ADS), Gravity.ALL)
            check(primary[0] == 2 && primary[1] == 1, "primary category counts reconcile with the total")
            val capped = Gravity.build(
                arrayOf<LongArray?>(ads, malware),
                intArrayOf(Gravity.ADS, Gravity.MALWARE), 2,
            )
            check(capped.size() == 2, "gravity respects the domain cap")
            val adsOnly = longArrayOf(1, 2, 3, 4)
            val trackersOnly = longArrayOf(3, 4, 5, 6)
            val twoBits = intArrayOf(Gravity.ADS, Gravity.TRACKERS)
            val twoPriority = intArrayOf(Gravity.TRACKERS, Gravity.ADS)
            val merged = Gravity.buildFair(
                arrayOf<LongArray?>(adsOnly.clone(), trackersOnly.clone()),
                twoBits, 6, twoPriority,
            )
            check(merged.size() == 6, "duplicates do not use the guard twice")
            check(
                (merged.flagsOf(3) and Gravity.ADS) != 0 &&
                    (merged.flagsOf(3) and Gravity.TRACKERS) != 0,
                "merged domain keeps every category",
            )
            val sharedCap = Gravity.buildFair(
                arrayOf<LongArray?>(adsOnly.clone(), trackersOnly.clone()),
                twoBits, 4, twoPriority,
            )
            check(sharedCap.size() == 4, "fair merge caps the merged index")
            check(sharedCap.contains(1) && sharedCap.contains(2), "ads keeps its own share")
            check(!sharedCap.contains(5), "trackers share is spent on its own log")
            val partial = Gravity.buildFair(
                arrayOf<LongArray?>(
                    longArrayOf(1, 2, 3, 4, 5, 6), longArrayOf(7, 8, 9, 10),
                    longArrayOf(11, 12), longArrayOf(),
                ),
                intArrayOf(
                    Gravity.ADS, Gravity.TRACKERS, Gravity.MALWARE,
                    Gravity.ADULT,
                ),
                6,
                intArrayOf(
                    Gravity.MALWARE, Gravity.TRACKERS, Gravity.ADS,
                    Gravity.ADULT,
                ),
            )
            check(
                partial.size() == 6,
                "disabled category gives its guard share to the enabled ones",
            )

            val six = Array<LongArray?>(9) { null }
            for (i in 0 until 6) {
                six[i] = LongArray(400) { j -> (i + 1) * 1_000_000L + j }
            }
            val eightSlot = Gravity.buildFair(
                six,
                intArrayOf(
                    Gravity.ADS, Gravity.TRACKERS, Gravity.MALWARE,
                    Gravity.ADULT, Gravity.PIRACY, Gravity.GAMBLING,
                    Gravity.DATING, Gravity.SOCIAL, Gravity.OTHER,
                ),
                1500,
                intArrayOf(
                    Gravity.ADS, Gravity.MALWARE,
                    Gravity.TRACKERS, Gravity.ADULT, Gravity.PIRACY,
                    Gravity.GAMBLING, Gravity.DATING, Gravity.SOCIAL,
                    Gravity.OTHER,
                ),
            )
            check(eightSlot.size() == 1500, "six enabled categories split the guard")

            val smallA = longArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
            val smallB = longArrayOf(11, 12, 13, 14, 15, 16, 17, 18, 19, 20)
            val adsMany = LongArray(500) { i -> 1000L + i * 2 }
            val trackerMany = LongArray(500) { i -> 1001L + i * 2 }
            val adFirst = Gravity.buildFair(
                arrayOf<LongArray?>(adsMany, trackerMany, smallA, smallB),
                intArrayOf(
                    Gravity.ADS, Gravity.TRACKERS, Gravity.ADULT,
                    Gravity.GAMBLING,
                ),
                300,
                intArrayOf(
                    Gravity.ADS, Gravity.TRACKERS, Gravity.ADULT,
                    Gravity.GAMBLING,
                ),
            )
            check(
                kept(adsMany, adFirst) == 205 && kept(trackerMany, adFirst) == 75,
                "ads takes the unused share before the other categories",
            )
            check(
                Gravity.hash("Example.COM") == Gravity.hash("example.com"),
                "gravity hash is case-insensitive",
            )
        }

        private fun blockedModes() {
            val q = parse("ads.example.com", DnsPacket.TYPE_A)
            val zero = DnsPacket.blockedReply(q, 0)
            check(DnsPacket.u16(zero, 6) == 1, "zero mode answers A")
            val nx = DnsPacket.blockedReply(q, 1)
            check(DnsPacket.rcode(nx, nx.size) == 3, "nxdomain blocked response")
            check(DnsPacket.u16(nx, 6) == 0, "nxdomain has no answer")
            val nodata = DnsPacket.blockedReply(q, 2)
            check(DnsPacket.rcode(nodata, nodata.size) == 0, "nodata rcode")
            check(DnsPacket.u16(nodata, 6) == 0, "nodata has no answer")
        }

        private fun blocklistPreset() {
            check(Blocklists.MAXIMUM.size >= 23, "maximum preset has a broad list set")
            check(Blocklists.byKey("adult").isNotEmpty(), "adult category list exists")
            check(Blocklists.byKey("piracy").isNotEmpty(), "piracy category list exists")
            check(Blocklists.byKey("gambling").isNotEmpty(), "gambling category list exists")
            check(Blocklists.byKey("dating").isNotEmpty(), "dating category list exists")
            check(Blocklists.byKey("social").isNotEmpty(), "social category list exists")
            check(Blocklists.TRACKERS.size >= 10, "tracker preset has telemetry lists")
            check(Blocklists.MALWARE.size >= 2, "malware preset has security lists")
            check(Blocklists.hasAll(Blocklists.presetText()), "preset text contains every list")
            check(
                Blocklists.hasAll(Blocklists.presetText(), Blocklists.TRACKERS),
                "preset text contains tracker lists",
            )
            check(
                Blocklists.hasAll(Blocklists.presetText(), Blocklists.MALWARE),
                "preset text contains malware lists",
            )
            check(
                !Blocklists.isLegacyDefault(Blocklists.presetText()),
                "maximum preset is not the legacy default",
            )
            check(Blocklists.isLegacyDefault(Blocklists.LEGACY_DEFAULT), "legacy default recognized")
            check(
                !Blocklists.isLegacyDefault(""),
                "an intentionally empty source list is preserved",
            )

            for (url in Blocklists.TRACKERS) {
                check(
                    Blocklists.MAXIMUM.contains(url),
                    "maximum includes tracker URL: $url",
                )
            }
            for (url in Blocklists.MALWARE) {
                check(
                    Blocklists.MAXIMUM.contains(url),
                    "maximum includes malware URL: $url",
                )
            }

            val mergedText = Blocklists.mergeMissing(
                "https://example.com/custom.txt\n" + Blocklists.MAXIMUM[0],
            )
            check(
                mergedText.contains("https://example.com/custom.txt"),
                "custom source preserved",
            )
            check(Blocklists.hasAll(mergedText), "merge adds missing preset lists")
            check(
                mergedText.indexOf(Blocklists.MAXIMUM[0]) ==
                    mergedText.lastIndexOf(Blocklists.MAXIMUM[0]),
                "merge does not duplicate an existing preset URL",
            )
            check(
                Blocklists.mergeMissing(Blocklists.presetText()) == Blocklists.presetText(),
                "merge is idempotent",
            )

            val custom = "https://example.com/custom.txt"
            val withMalware = Blocklists.mergeMissing(custom, Blocklists.MALWARE)
            check(Blocklists.hasAll(withMalware, Blocklists.MALWARE), "malware category merge")
            check(withMalware.contains(custom), "category merge preserves custom source")
            val withoutMalware = Blocklists.removeAll(withMalware, Blocklists.MALWARE)
            check(
                !Blocklists.hasAll(withoutMalware, Blocklists.MALWARE),
                "malware category removal",
            )
            check(withoutMalware.contains(custom), "category removal preserves custom source")
            val withTrackers = Blocklists.mergeMissing(custom, Blocklists.TRACKERS)
            check(
                Blocklists.hasAll(withTrackers, Blocklists.TRACKERS),
                "tracker category merge",
            )
            check(
                !Blocklists.hasAll(withTrackers, Blocklists.MALWARE),
                "tracker merge does not add malware",
            )

            for (key in Blocklists.CATEGORY_KEYS) {
                val lite = Blocklists.urlsFor(key, "lite")
                val medium = Blocklists.urlsFor(key, "medium")
                val max = Blocklists.urlsFor(key, "max")
                check(
                    lite.isNotEmpty() && medium.isNotEmpty() && max.isNotEmpty(),
                    "$key has lite, medium and maximum tiers",
                )
                check(
                    lite.size <= medium.size && medium.size <= max.size,
                    "$key tiers grow from lite to maximum",
                )
                for (url in max) {
                    check(
                        Blocklists.allUrls(key).contains(url),
                        "$key maximum URL is in the category URL set",
                    )
                }
            }
            check(
                Blocklists.ADS_MAX.toList().containsAll(Blocklists.byKey("ads").toList()),
                "ads maximum tier includes the core ad lists",
            )
            val adsLite = Blocklists.applyLevel(Blocklists.presetText(), "ads", "lite")
            check(Blocklists.detectLevel(adsLite, "ads") == "lite", "ads lite level round-trips")
            check(!Blocklists.hasAll(adsLite, Blocklists.ADS_MAX), "ads lite level removes maximum URLs")
            val adsMedium = Blocklists.applyLevel(Blocklists.presetText(), "ads", "medium")
            check(
                Blocklists.detectLevel(adsMedium, "ads") == "medium",
                "ads medium level round-trips",
            )
            val adsMax = Blocklists.applyLevel(adsLite, "ads", "max")
            check(
                Blocklists.detectLevel(adsMax, "ads") == "max",
                "ads maximum level round-trips",
            )
            val gamblingLite = Blocklists.applyLevel("", "gambling", "lite")
            check(
                Blocklists.detectLevel(gamblingLite, "gambling") == "lite",
                "gambling lite uses the mini list",
            )
            check(
                Blocklists.categoryOf(Blocklists.GAMBLING_LITE_TIER[0]) ==
                    Blocklists.CATEGORY_GAMBLING,
                "gambling mini list maps to the gambling category",
            )
            check(Blocklists.byKey("ads").size >= 13, "ads preset expanded")
            check(Blocklists.TRACKERS.size >= 21, "tracker preset expanded")
            check(Blocklists.MALWARE.size >= 18, "malware preset expanded")
            check(Blocklists.ADULT.size >= 5, "adult preset expanded")
            check(Blocklists.PIRACY.size >= 5, "piracy preset expanded")
            check(Blocklists.GAMBLING.size >= 5, "gambling preset expanded")
            check(Blocklists.DATING.size >= 3, "dating preset expanded")
            check(Blocklists.SOCIAL.size >= 7, "social preset expanded")
            val gamblingMedium = Blocklists.applyLevel("", "gambling", "medium")
            check(
                Blocklists.detectLevel(gamblingMedium, "gambling") == "medium",
                "gambling medium level round-trips",
            )
            check(
                Blocklists.categoryOf(Blocklists.GAMBLING_MEDIUM_TIER[0]) ==
                    Blocklists.CATEGORY_GAMBLING,
                "gambling medium list maps to the gambling category",
            )
            check(
                Blocklists.hasAny(Blocklists.presetText(), Blocklists.byKey("ads")),
                "preset contains ads sources",
            )
            check(
                !Blocklists.hasAny(
                    "https://example.com/custom.txt",
                    Blocklists.byKey("ads"),
                ),
                "custom-only list has no preset sources",
            )
        }

        private fun parse(name: String, type: Int): DnsPacket.Query {
            val q = DnsPacket.buildQuery(1, name, type)!!
            return DnsPacket.parseQuery(q, q.size)!!
        }

        private fun u32(d: ByteArray, off: Int): Int =
            ((d[off].toInt() and 0xFF) shl 24) or ((d[off + 1].toInt() and 0xFF) shl 16) or
                ((d[off + 2].toInt() and 0xFF) shl 8) or (d[off + 3].toInt() and 0xFF)

        private fun headerChecksum(d: ByteArray): Int {
            var sum = 0
            for (i in 0 until 20 step 2) {
                sum += ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)
            }
            while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
            return sum
        }

        private fun ipv6(text: String): ByteArray {
            try {
                return InetAddress.getByName(text).address
            } catch (e: Exception) {
                throw AssertionError(e)
            }
        }

        private fun udp6Checksum(reply: ByteArray): Int {
            val ulen = DnsPacket.u16(reply, 44)
            var sum = 0
            for (i in 8 until 40 step 2) {
                sum += ((reply[i].toInt() and 0xFF) shl 8) or (reply[i + 1].toInt() and 0xFF)
            }
            sum += (ulen shr 16) and 0xFFFF
            sum += ulen and 0xFFFF
            sum += 17
            var i = 40
            val end = 40 + ulen
            while (i + 1 < end) {
                sum += ((reply[i].toInt() and 0xFF) shl 8) or (reply[i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < end) sum += (reply[i].toInt() and 0xFF) shl 8
            while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
            return sum.inv() and 0xFFFF
        }
    }
}
