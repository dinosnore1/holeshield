package com.dino.holeshield

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Headless checks for the desktop core. Run with tools/test.sh. */
class DesktopTest {

    companion object {
        private var checks = 0
        private lateinit var dir: File

        private val HTTP: HttpClient = HttpClient.newHttpClient()

        @JvmStatic
        @Throws(Exception::class)
        fun main(args: Array<String>) {
            dir = Files.createTempDirectory("holeshield-desktop-test").toFile()
            try {
                packets()
                parsers()
                gravity()
                filter()
                updates()
                updater()
                stats()
                motion()
                dns()
                upstream()
                web()
                companion()
                persistence()
                println("OK — $checks desktop checks passed")
            } catch (e: Throwable) {
                e.printStackTrace()
                delete(dir)
                System.exit(1)
            }
            delete(dir)
            System.exit(0)
        }

        private fun check(condition: Boolean, name: String) {
            checks++
            if (!condition) throw AssertionError("FAILED: $name")
        }

        private fun eq(expected: Any?, actual: Any?, name: String) {
            checks++
            if (expected != actual) {
                throw AssertionError(
                    "FAILED: $name expected=$expected actual=$actual",
                )
            }
        }

        // ------------------------------------------------------------------ packets

        private fun packets() {
            val query = DnsPacket.buildQuery(0x1234, "Example.COM", DnsPacket.TYPE_A)
            check(query != null, "build query")
            val queryBytes = query!!
            val parsed = DnsPacket.parseQuery(queryBytes, queryBytes.size)
            check(parsed != null, "parse query")
            val parsedQuery = parsed!!
            eq("example.com", parsedQuery.name, "query name lowercased")
            eq(0x1234, parsedQuery.id, "query id")
            eq(DnsPacket.TYPE_A, parsedQuery.type, "query type")
            check(parsedQuery.recursionDesired, "recursion desired")

            val response = queryBytes.clone()
            response[2] = (response[2].toInt() or 0x80).toByte()
            check(
                DnsPacket.parseQuery(response, response.size) == null,
                "responses are not queries",
            )

            val blockedReply = DnsPacket.blockedReply(parsedQuery, 0)
            eq(0, DnsPacket.rcode(blockedReply, blockedReply.size), "sinkhole rcode")
            val addresses = DnsPacket.addresses(blockedReply, blockedReply.size)
            eq(1, addresses.size, "sinkhole answer")
            eq("0.0.0.0", addresses[0].hostAddress, "sinkhole address")

            val nx = DnsPacket.blockedReply(parsedQuery, 1)
            eq(3, DnsPacket.rcode(nx, nx.size), "NXDOMAIN mode")
            val nodata = DnsPacket.blockedReply(parsedQuery, 2)
            eq(0, DnsPacket.rcode(nodata, nodata.size), "NODATA mode")
            eq(0, DnsPacket.addresses(nodata, nodata.size).size, "NODATA answer")

            val aaaa = DnsPacket.buildQuery(1, "example.com", DnsPacket.TYPE_AAAA)!!
            val aaaaQuery = DnsPacket.parseQuery(aaaa, aaaa.size)!!
            val aaaaReply = DnsPacket.blockedReply(aaaaQuery, 0)
            eq(
                0, DnsPacket.addresses(aaaaReply, aaaaReply.size).size,
                "AAAA sinkhole is NODATA",
            )
            eq("A", DnsPacket.typeName(1), "type A name")
            eq("HTTPS", DnsPacket.typeName(65), "type HTTPS name")
        }

        private fun parsers() {
            eq(
                "ads.example.com",
                HostsParser.parseLine("0.0.0.0 ads.example.com"),
                "hosts line",
            )
            eq(
                "tracker.example.com",
                HostsParser.parseLine("||tracker.example.com^${'$'}third-party"),
                "adblock line",
            )
            eq(
                "wild.example.com",
                HostsParser.parseLine("*.wild.example.com"),
                "wildcard line",
            )
            eq("", HostsParser.parseLine("# comment"), "comment")
            eq("", HostsParser.parseLine("127.0.0.1"), "ip only")
            eq("", HostsParser.parseLine("not a domain"), "space")
            eq(
                "sub.example.com",
                HostsParser.normalizeDomain(" Sub.Example.COM. "),
                "normalize",
            )
            check(HostsParser.isIpLiteral("1.2.3.4"), "ipv4 literal")
            check(HostsParser.isIpLiteral("fe80::1"), "ipv6 literal")
            check(!HostsParser.isIpLiteral("example.com"), "domain is not ip")
        }

        private fun gravity() {
            eq(
                Gravity.hash("Example.com"), Gravity.hash("example.com"),
                "hash is case insensitive",
            )
            val values = longArrayOf(5, 3, 3, 9, 1)
            val clean = Gravity.clean(values)
            eq(4, clean.size, "clean deduplicates")
            eq(1L, clean[0], "clean sorts")
            val g = Gravity.build(
                arrayOf<LongArray?>(longArrayOf(1, 3, 5), longArrayOf(3, 7)),
                intArrayOf(Gravity.ADS, Gravity.TRACKERS), 100,
            )
            eq(4, g.size(), "gravity merges")
            eq(4, g.activeSize(Gravity.ALL), "all categories count")
            eq(3, g.activeSize(Gravity.ADS), "ads-only count")
            eq(2, g.activeSize(Gravity.TRACKERS), "trackers-only count")
            eq(
                4, g.activeSize(Gravity.ADS or Gravity.TRACKERS),
                "shared domain counts once",
            )
            eq(0, g.activeSize(Gravity.PIRACY), "disabled categories count nothing")
            val primary = g.primaryCounts(
                intArrayOf(Gravity.MALWARE, Gravity.TRACKERS, Gravity.ADS),
                Gravity.ALL,
            )
            eq(0, primary[0], "no malware domains")
            eq(
                2, primary[1],
                "shared domains count under the higher category",
            )
            eq(2, primary[2], "ads-only domains count for ads")
            eq(Gravity.ADS, g.flagsOf(1) and Gravity.ADS, "ads flag")
            eq(
                Gravity.ADS or Gravity.TRACKERS, g.flagsOf(3),
                "overlapping category flags",
            )
            val restored = Gravity.fromHashes(
                longArrayOf(1, 3),
                intArrayOf(Gravity.ADS, Gravity.MALWARE),
            )
            eq(Gravity.MALWARE, restored.flagsOf(3), "fromHashes keeps flags")
            val multi = Gravity.build(
                arrayOf<LongArray?>(longArrayOf(1), longArrayOf(1)),
                intArrayOf(Gravity.PIRACY, Gravity.SOCIAL), 100,
            )
            eq(
                Gravity.PIRACY or Gravity.SOCIAL, multi.flagsOf(1),
                "new categories merge",
            )
            check(Blocklists.byKey("adult").isNotEmpty(), "adult list preset")
            check(Blocklists.byKey("piracy").isNotEmpty(), "piracy list preset")
            check(Blocklists.byKey("gambling").isNotEmpty(), "gambling list preset")
            check(Blocklists.byKey("dating").isNotEmpty(), "dating list preset")
            check(Blocklists.byKey("social").isNotEmpty(), "social list preset")
            for (key in Blocklists.CATEGORY_KEYS) {
                check(Blocklists.urlsFor(key, "lite").isNotEmpty(), "$key lite tier")
                check(
                    Blocklists.urlsFor(key, "medium").size >=
                        Blocklists.urlsFor(key, "lite").size,
                    "$key medium tier covers lite",
                )
                check(
                    Blocklists.urlsFor(key, "max").size >=
                        Blocklists.urlsFor(key, "medium").size,
                    "$key maximum tier covers medium",
                )
                check(
                    Blocklists.allUrls(key).size >=
                        Blocklists.urlsFor(key, "max").size,
                    "$key URL set covers maximum",
                )
            }
            val lite = Blocklists.applyLevel(Blocklists.presetText(), "trackers", "lite")
            check(
                Blocklists.detectLevel(lite, "trackers") == "lite",
                "tracker lite level round-trips",
            )
            val maxApplied = Blocklists.applyLevel(lite, "trackers", "max")
            check(
                Blocklists.detectLevel(maxApplied, "trackers") == "max",
                "tracker maximum level round-trips",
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
        }

        private fun filter() {
            val home = File(dir, "filter")
            home.mkdirs()
            val prefs = DesktopPrefs(home)
            prefs.load()
            check(prefs.getBool("gravityCapEnabled", true), "gravity cap enabled by default")
            eq(1510000, prefs.getInt("gravityCap", 1510000), "gravity cap default")
            val filter = FilterEngine(prefs, home)
            filter.load()
            check(filter.gravityCount() > 100, "seed gravity loaded")
            check(filter.check("doubleclick.net").blocked, "seed domain blocked")
            eq(
                "Ads", filter.check("doubleclick.net").category,
                "seed domain keeps the ads category flag",
            )
            check(
                filter.check("bifrost-api.hotstar.com").allowed,
                "Hotstar tracking endpoint is allowed",
            )
            check(filter.check("ads.doubleclick.net").blocked, "seed subdomain blocked")
            check(!filter.check("example.com").blocked, "unlisted domain allowed")
            check(!filter.check("localhost").blocked, "single label ignored")
            check(filter.check("swscan.apple.com").allowed, "system update host allowed")
            check(
                filter.check("x.windowsupdate.com").allowed,
                "Windows update family allowed",
            )
            check(
                !filter.check("fakewindowsupdate.com").allowed,
                "update family boundary",
            )
            check(
                filter.addRule(false, FilterEngine.EXACT, "swscan.apple.com"),
                "explicit update host block added",
            )
            check(
                filter.check("swscan.apple.com").blocked,
                "explicit block overrides protection",
            )
            check(
                filter.removeRule(false, FilterEngine.EXACT, "swscan.apple.com"),
                "explicit update host block removed",
            )

            check(
                filter.addRule(true, FilterEngine.EXACT, "doubleclick.net"),
                "add allow rule",
            )
            check(filter.check("doubleclick.net").allowed, "allow rule wins")
            check(
                filter.removeRule(true, FilterEngine.EXACT, "doubleclick.net"),
                "remove allow rule",
            )
            check(filter.check("doubleclick.net").blocked, "blocking returns")

            check(
                filter.addRule(false, FilterEngine.WILDCARD, "*.ads.example"),
                "add wildcard rule",
            )
            check(filter.check("x.ads.example").blocked, "wildcard matches")
            check(
                !filter.check("ads.example").blocked,
                "wildcard does not match parent",
            )
            check(
                filter.removeRule(false, FilterEngine.WILDCARD, "*.ads.example"),
                "remove wildcard",
            )

            check(
                filter.addRule(false, FilterEngine.REGEX, "tracker[0-9]+\\.example"),
                "add regex rule",
            )
            check(filter.check("tracker42.example").blocked, "regex matches")
            check(
                filter.removeRule(false, FilterEngine.REGEX, "tracker[0-9]+\\.example"),
                "remove regex",
            )

            prefs.setBool("categoryAds", false)
            filter.reloadRules()
            check(
                !filter.check("doubleclick.net").blocked,
                "category switch disables ads",
            )
            prefs.setBool("categoryAds", true)
            filter.reloadRules()
            check(filter.check("doubleclick.net").blocked, "category switch restores")
        }

        @Throws(Exception::class
        )
        private fun updater() {
            eq("macos-pkg", Updater.assetKey("Mac OS X", false, false), "macOS installer key")
            eq("windows-msi", Updater.assetKey("Windows 11", false, false), "Windows installer key")
            eq("linux-deb", Updater.assetKey("Linux", true, false), "Debian installer key")
            eq("linux-rpm", Updater.assetKey("Linux", false, true), "RPM installer key")
            eq("", Updater.assetKey("Linux", false, false), "no supported package manager")
            eq("", Updater.assetKey("FreeBSD", true, true), "unknown system has no installer")

            check(Updater.compareVersions("2.3.5", "2.3.6") < 0, "patch release is newer")
            check(Updater.compareVersions("2.10.0", "2.9.9") > 0, "numeric version order")
            check(Updater.compareVersions("2.3.5", "2.3.5") == 0, "same version")

            val manifest = "{\"desktop\":{\"version\":\"2.3.6\",\"notes\":\"Fixes\"," +
                "\"assets\":{\"linux-deb\":{\"name\":\"hs.deb\",\"url\":\"https://x/hs.deb\"," +
                "\"sha256\":\"abc\",\"size\":12}}}}"
            val release = Updater.parse(manifest, "linux-deb")
            eq("2.3.6", release.version, "manifest version")
            eq("Fixes", release.notes, "manifest notes")
            eq("hs.deb", release.name, "manifest asset name")
            eq("https://x/hs.deb", release.url, "manifest asset url")
            eq(12L, release.size, "manifest asset size")
            val missing = Updater.parse(manifest, "windows-msi")
            eq("", missing.url, "missing platform asset is empty")
            var rejected = false
            try {
                Updater.parse("{\"stable\":{}}", "linux-deb")
            } catch (expected: IllegalStateException) {
                rejected = true
            }
            check(rejected, "manifest without a desktop release is rejected")

            eq(
                "Hole-Shield-2.3.6.pkg",
                Updater.safeName("Hole-Shield-2.3.6.pkg"),
                "plain installer name kept",
            )
            eq("hs.deb", Updater.safeName("../../etc/hs.deb"), "path separators stripped")
            eq(
                "hs-rm--rf.deb", Updater.safeName("hs;rm -rf.deb"),
                "shell metacharacters replaced",
            )
            eq("", Updater.safeName(".."), "parent directory name refused")
            eq("", Updater.safeName(null), "missing name is empty")

            val file = File(dir, "hash-check.txt")
            Files.write(file.toPath(), "hole shield".toByteArray(StandardCharsets.UTF_8))
            val hash = Updater.sha256Hex(file)
            eq(
                "a62812623d66c8db3996ad2f355fe00f04e938f6f7804ee1a2b00a0a16846d8e",
                hash, "sha256 digest",
            )
            check(Updater.matches(hash, hash.uppercase()), "checksum compare ignores case")
            check(!Updater.matches("", hash), "empty checksum never matches")
            check(!Updater.matches(hash, hash.substring(1) + "0"), "wrong checksum rejected")

            val macPkg = File(dir, "it's here/Hole Shield.pkg")
            val mac = Updater.macScript(
                42, macPkg,
                "/Applications/Hole Shield.app", File(dir, "log.txt"),
            )
            val quotedPkg = macPkg.absolutePath.replace("'", "'\\''")
            check(mac.contains("PKG='$quotedPkg'"), "macOS script quotes apostrophes")
            check(mac.contains("while kill -0 42"), "macOS script waits for this process")
            check(
                mac.contains("/usr/sbin/installer -pkg '\$PKG' -target /"),
                "macOS script runs the installer",
            )
            check(mac.contains("/usr/bin/open \"\$APP\""), "macOS script reopens the app")

            val windows = Updater.windowsScript(
                42, File("C:\\it's\\Hole.msi"),
                "C:\\Program Files\\Hole Shield\\Hole Shield.exe", File("C:\\log.txt"),
            )
            check(windows.contains("it''s\\Hole.msi'"), "Windows script doubles apostrophes")
            check(windows.contains("msiexec.exe"), "Windows script uses msiexec")
            check(windows.contains("-Id \$appPid"), "Windows script waits for this process")
            check(windows.contains("Start-Process -FilePath \$exe"), "Windows script reopens the app")

            val linux = Updater.linuxScript(
                42, File("/tmp/hs.deb"), "deb",
                "\"/opt/Hole Shield/bin/holeshield\"", File("/tmp/log"),
            )
            check(
                linux.contains("pkexec apt-get install -y \"\$PKG\""),
                "Debian script uses apt",
            )
            check(linux.contains("kill -0 42"), "Linux script waits for this process")
            check(
                linux.contains("nohup \"/opt/Hole Shield/bin/holeshield\""),
                "Linux script reopens the app",
            )
            val rpm = Updater.linuxScript(
                7, File("/tmp/hs.rpm"), "rpm", "app", File("/tmp/log"),
            )
            check(rpm.contains("pkexec rpm -U --replacepkgs"), "RPM script uses rpm")
        }

        @Throws(Exception::class
        )
        private fun updates() {
            val home = File(dir, "updates")
            home.mkdirs()
            val prefs = DesktopPrefs(home)
            prefs.load()
            val filter = FilterEngine(prefs, home)
            filter.load()

            val server = com.sun.net.httpserver.HttpServer
                .create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
            val fetching = CountDownLatch(1)
            val respond = CountDownLatch(1)
            server.createContext("/list.txt") { exchange ->
                fetching.countDown()
                try {
                    respond.await(5, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                val body = ("# local test list\n0.0.0.0 local-block.example\n" +
                    "0.0.0.0 sub.local-block.example\n")
                    .toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { out ->
                    out.write(body)
                }
            }
            server.start()
            val port = server.address.port
            val listUrl = "http://127.0.0.1:$port/list.txt"
            prefs.set("blocklistUrls", listUrl)
            filter.updateBlocklists(null, null)
            try {
                check(
                    fetching.await(5, TimeUnit.SECONDS),
                    "list server received request",
                )
                eq(
                    ListFetchProgress.State.FETCHING,
                    filter.fetchProgress()[listUrl],
                    "only the active list is fetching",
                )
            } finally {
                respond.countDown()
            }
            var spins = 0
            while (spins < 100 && filter.isUpdating()) {
                Thread.sleep(50)
                spins++
            }
            check(!filter.isUpdating(), "list update finished")
            check(filter.fetchProgress().isEmpty(), "transient list progress cleared")
            check(
                filter.lastError().isEmpty(),
                "list update succeeded: ${filter.lastError()}",
            )
            check(filter.check("local-block.example").blocked, "downloaded domain blocked")
            check(
                filter.check("x.local-block.example").blocked,
                "downloaded subdomain blocked",
            )
            eq(1, filter.health().size, "list health recorded")
            check(filter.health()[0].ok, "list health ok")
            check(File(home, "gravity.bin").isFile, "gravity database saved")
            server.stop(0)

            val reloaded = FilterEngine(prefs, home)
            reloaded.load()
            check(
                reloaded.check("local-block.example").blocked,
                "gravity database reloaded",
            )
        }

        // ------------------------------------------------------------------- motion

        private fun motion() {
            eq(0.0, Motion.EASE_OUT.apply(0.0), "ease out starts at zero")
            eq(1.0, Motion.EASE_OUT.apply(1.0), "ease out ends at one")
            check(Motion.EASE_OUT.apply(0.5) > 0.5, "ease out leads early")
            eq(0.0, Motion.EASE_IN_OUT.apply(0.0), "ease in-out starts at zero")
            eq(1.0, Motion.EASE_IN_OUT.apply(1.0), "ease in-out ends at one")
            val value = doubleArrayOf(-1.0)
            val tween = Motion.tween(3.0, 9.0, 0, Motion.EASE_OUT) { v -> value[0] = v }
            eq(9.0, value[0], "zero duration tween applies target")
            tween.stop()
            Motion.tween(2.0, 2.0, 200, Motion.EASE_OUT) { v -> value[0] = v }
            eq(2.0, value[0], "tween without distance applies target")
        }

        @Throws(Exception::class
        )
        private fun stats() {
            val home = File(dir, "stats")
            val store = StatsStore(home)
            store.load()
            val now = System.currentTimeMillis()
            store.record(
                StatsStore.Entry(
                    now, "192.168.2.10", "ads.example.com",
                    DnsPacket.TYPE_A, "BLOCKED", "gravity", 0, 2, "ads.example.com",
                    "Ads", true, false,
                ),
            )
            store.record(
                StatsStore.Entry(
                    now, "192.168.2.10", "example.com",
                    DnsPacket.TYPE_A, "FORWARDED", "DoH", 0, 12, "", "", false, false,
                ),
            )
            store.record(
                StatsStore.Entry(
                    now, "192.168.2.11", "ads.example.com",
                    DnsPacket.TYPE_AAAA, "CACHED", "cache", 0, 0, "", "", false, true,
                ),
            )
            eq(3L, store.queries(), "total queries")
            eq(1L, store.blocked(), "blocked queries")
            eq(1L, store.cached(), "cached queries")
            eq(1L, store.forwarded(), "forwarded queries")
            eq(2L, store.allowed(), "forwarded and cached outcomes count as allowed")
            eq(2, store.clientCount(), "client count")
            eq(2, store.uniqueDomains(), "unique domains")
            eq("ads.example.com", store.topDomains(true, 1)[0].key, "top blocked domain")
            eq("Ads", store.categoryCounts()[0].key, "category count")
            eq(24, store.chart("24h").size, "24h chart")
            eq(30, store.chart("live").size, "live chart")
            eq(7, store.chart("week").size, "week chart")
            eq(30, store.chart("month").size, "month chart")
            check(store.exportCsv(false, false, "").contains("ads.example.com"), "CSV export")
            check(
                store.exportJson(false, false, "").toString().contains("\"blocked\":true"),
                "JSON export",
            )
            store.save()
            val loaded = StatsStore(home)
            loaded.load()
            eq(3L, loaded.queries(), "persisted queries")
            eq(1L, loaded.blocked(), "persisted blocked")
            eq(2L, loaded.allowed(), "persisted allowed")
            eq(2, loaded.uniqueDomains(), "persisted domains")
            eq(2, loaded.clientCount(), "persisted clients")
            eq(3L, loaded.todayQueries(), "today queries")
            eq(3, loaded.log(10).size, "query log tail reloaded")
            eq("ads.example.com", loaded.log(1)[0].domain, "newest query is first")

            val windowDir = File(dir, "stats-window")
            val window = StatsStore(windowDir)
            window.load()
            val day = 24L * 60L * 60L * 1000L
            window.record(
                StatsStore.Entry(
                    now - 29L * day, "192.168.2.10",
                    "old.example.com", DnsPacket.TYPE_A, "BLOCKED", "gravity", 0, 1,
                    "", "Ads", true, false,
                ),
            )
            window.record(
                StatsStore.Entry(
                    now - 31L * day, "192.168.2.10",
                    "expired.example.com", DnsPacket.TYPE_A, "BLOCKED", "gravity", 0, 1,
                    "", "Ads", true, false,
                ),
            )
            window.save()
            val windowLoaded = StatsStore(windowDir)
            windowLoaded.load()
            eq(1L, windowLoaded.queries(), "31-day-old query expires")
            eq(1L, windowLoaded.blocked(), "31-day-old block expires")
            eq(0L, windowLoaded.todayQueries(), "expired entry is not today")
            val boundaryDir = File(dir, "stats-rolling-boundary")
            val boundary = StatsStore(boundaryDir)
            boundary.load()
            boundary.record(
                StatsStore.Entry(
                    now - 30L * day + 60000L,
                    "192.168.2.10", "boundary.example.com", DnsPacket.TYPE_A,
                    "BLOCKED", "gravity", 0, 1, "", "Ads", true, false,
                ),
            )
            boundary.record(
                StatsStore.Entry(
                    now - 30L * day - 60000L,
                    "192.168.2.10", "expired-boundary.example.com", DnsPacket.TYPE_A,
                    "BLOCKED", "gravity", 0, 1, "", "Ads", true, false,
                ),
            )
            boundary.record(
                StatsStore.Entry(
                    now - 30L * day + 60000L,
                    "client", "allowed-boundary.example.com", 1,
                    "ALLOWED", "DoH", 3, 1, "", "", false, false,
                ),
            )
            boundary.record(
                StatsStore.Entry(
                    now - 30L * day + 60000L,
                    "client", "failure-boundary.example.com", 1,
                    "FORWARDED", "DoH", 2, 1, "", "", false, false,
                ),
            )
            boundary.record(
                StatsStore.Entry(
                    now - 30L * day + 60000L,
                    "client", "error-boundary.example.com", 1,
                    "ERROR", "DoH", 2, 1, "", "", false, false,
                ),
            )
            boundary.save()
            val boundaryLog = File(boundaryDir, "querylog")
            val cutoffDay = Retention.dayKey(now - 30L * day)
            // Inject a row that was once retained but has since aged out.
            var expiredAt = now - 30L * day - 1000
            if (Retention.dayKey(expiredAt) != cutoffDay) expiredAt = now - 31L * day
            val oldPartition = File(boundaryLog, Retention.dayKey(expiredAt) + ".tsv")
            Files.writeString(
                oldPartition.toPath(),
                "$expiredAt\tclient\tstartup-expired.example.com\t1\tBLOCKED\tgravity\t0\t1\t\tAds\t1\t0\n",
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND,
            )
            val boundaryLoaded = StatsStore(boundaryDir)
            boundaryLoaded.load()
            eq(
                4L, boundaryLoaded.queries(),
                "rolling boundary retains only unexpired queries after restart",
            )
            eq(
                1L, boundaryLoaded.allowed(),
                "allowed includes NXDOMAIN but excludes failures and blocks",
            )
            check(
                !oldPartition.exists() ||
                    !Files.readString(oldPartition.toPath())
                        .contains("startup-expired.example.com"),
                "startup physically removes expired rows, including partial days",
            )
            val expiredKey = SimpleDateFormat(
                "yyyy-MM-dd",
                Locale.US,
            ).format(Date(now - 31L * day))
            check(
                !File(File(windowDir, "querylog"), "$expiredKey.tsv").exists(),
                "expired query log day deleted",
            )
            eq(1, windowLoaded.log(10).size, "expired query log entry gone")

            val pagedDir = File(dir, "stats-paged")
            val paged = StatsStore(pagedDir)
            paged.load()
            for (i in 0 until 21500) {
                paged.record(
                    StatsStore.Entry(
                        now + i, "192.168.2.10",
                        "q$i.example.com", DnsPacket.TYPE_A, "FORWARDED",
                        "DoH", 0, 1, "", "", false, false,
                    ),
                )
            }
            paged.save()
            val pagedLoaded = StatsStore(pagedDir)
            pagedLoaded.load()
            eq(21500L, pagedLoaded.queries(), "all burst rows count after restart")
            val olderPage = pagedLoaded.log(2500)
            eq(2500, olderPage.size, "paged log reaches older days")
            eq("q21499.example.com", olderPage[0].domain, "paged log starts with newest")
            eq("q19000.example.com", olderPage[2499].domain, "paged log ends with oldest")
            eq(
                StatsStore.EXPORT_MAX, pagedLoaded.log(100000).size,
                "export snapshot stays bounded",
            )
            eq(
                "q0.example.com",
                pagedLoaded.logPage(21499, 1) { true }[0].domain,
                "paging reaches past the export cap",
            )
            eq(
                "q1.example.com",
                pagedLoaded.logPage(1, 2) { entry ->
                    entry.domain == "q1.example.com" ||
                        entry.domain == "q2.example.com"
                }[0].domain,
                "paging applies filters before offset",
            )
            val restoredDir = File(dir, "stats-restored")
            val restoredLog = File(restoredDir, "querylog")
            check(restoredLog.mkdirs(), "create desktop backup restore directory")
            val partitions = File(pagedDir, "querylog").listFiles()!!
            for (partition in partitions) {
                Files.copy(
                    partition.toPath(),
                    File(restoredLog, partition.name).toPath(),
                )
            }
            val restored = StatsStore(restoredDir)
            restored.load()
            eq(
                21500L, restored.queries(),
                "desktop partition backup restores without summary file",
            )
            eq(
                "q0.example.com",
                restored.logPage(21499, 1) { true }[0].domain,
                "desktop partition backup preserves older history",
            )

            val derivedDir = File(dir, "stats-derived")
            derivedDir.mkdirs()
            val derivedToday = SimpleDateFormat(
                "yyyy-MM-dd",
                Locale.US,
            ).format(Date(now))
            val derivedLog = File(derivedDir, "querylog")
            derivedLog.mkdirs()
            Files.write(
                File(derivedDir, "stats.txt").toPath(),
                "V 2\nD $derivedToday 999,999,999,999,999\n"
                    .toByteArray(StandardCharsets.UTF_8),
            )
            Files.write(
                File(derivedLog, "$derivedToday.tsv").toPath(),
                ("$now\t192.168.2.10\ta.example.com\t1\tBLOCKED\tgravity\t0\t1\t\tAds\t1\t0\n" +
                    "${now + 1}\t192.168.2.10\tb.example.com\t1\tFORWARDED\tDoH\t0\t2\t\t\t0\t0\n")
                    .toByteArray(StandardCharsets.UTF_8),
            )
            val derived = StatsStore(derivedDir)
            derived.load()
            eq(2L, derived.queries(), "counters rebuild from retained records")
            eq(1L, derived.blocked(), "blocked count rebuilds from records")
            eq(1L, derived.forwarded(), "forwarded count rebuilds from records")

            val legacyDir = File(dir, "stats-legacy")
            legacyDir.mkdirs()
            val yesterday = SimpleDateFormat(
                "yyyy-MM-dd",
                Locale.US,
            ).format(Date(now - day))
            Files.write(
                File(legacyDir, "stats.txt").toPath(),
                "V 1\nC 100,10,5,80,1\nD $yesterday 10,3\n"
                    .toByteArray(StandardCharsets.UTF_8),
            )
            val legacy = StatsStore(legacyDir)
            legacy.load()
            eq(0L, legacy.queries(), "legacy queries without retained rows are excluded")
            eq(0L, legacy.blocked(), "legacy blocks without retained rows are excluded")
            eq(
                0L, legacy.todayQueries(),
                "undated lifetime queries are not attributed to today",
            )
            legacy.save()
            check(
                Files.readString(File(legacyDir, "stats.txt").toPath())
                    .contains("L 100,10,5,80,1"),
                "undated legacy totals preserved separately",
            )
            val legacyAgain = StatsStore(legacyDir)
            legacyAgain.load()
            eq(0L, legacyAgain.queries(), "legacy totals stay excluded after restart")
            eq(0L, legacyAgain.blocked(), "legacy blocks stay excluded after restart")

            val migrateDir = File(dir, "stats-log-migrate")
            migrateDir.mkdirs()
            val todayKey = SimpleDateFormat(
                "yyyy-MM-dd",
                Locale.US,
            ).format(Date(now))
            val yesterdayKey = SimpleDateFormat(
                "yyyy-MM-dd",
                Locale.US,
            ).format(Date(now - day))
            Files.write(
                File(migrateDir, "query_log.tsv").toPath(),
                ("$now\t192.168.2.10\ttoday.example.com\t1\tBLOCKED\tgravity\t0\t1\t\tAds\t1\t0\n" +
                    "${now - day}\t192.168.2.10\tyesterday.example.com\t1\tFORWARDED\tDoH\t0\t9\t\t\t0\t0\n")
                    .toByteArray(StandardCharsets.UTF_8),
            )
            val migrated = StatsStore(migrateDir)
            migrated.load()
            check(
                !File(migrateDir, "query_log.tsv").exists(),
                "legacy log file removed after migration",
            )
            check(
                File(File(migrateDir, "querylog"), "$todayKey.tsv").isFile,
                "legacy log split into today",
            )
            check(
                File(File(migrateDir, "querylog"), "$yesterdayKey.tsv").isFile,
                "legacy log split into yesterday",
            )
            eq(2, migrated.log(10).size, "legacy log entries reloaded")
            eq("today.example.com", migrated.log(1)[0].domain, "legacy log keeps newest first")
            migrated.clear()
            val left = File(migrateDir, "querylog").listFiles()
            check(left != null && left.isEmpty(), "clear removes query log days")
        }

        @Throws(Exception::class
        )
        private fun dns() {
            val home = File(dir, "dns")
            home.mkdirs()
            val prefs = DesktopPrefs(home)
            prefs.load()
            prefs.setInt("dnsPort", 0)
            prefs.set("bindAddress", "127.0.0.1")
            prefs.set("upstreamMode", "plain")
            val filter = FilterEngine(prefs, home)
            filter.load()
            val store = StatsStore(File(home, "stats"))
            store.load()

            val stub = object : Resolver {
                override fun resolve(
                    payload: ByteArray,
                    query: DnsPacket.Query,
                ): Upstream.Result? {
                    val response = payload.clone()
                    response[2] = (response[2].toInt() or 0x80).toByte()
                    response[3] = (response[3].toInt() and 0x0F).toByte()
                    DnsPacket.put16(response, 6, 0)
                    DnsPacket.put16(response, 8, 0)
                    DnsPacket.put16(response, 10, 0)
                    return Upstream.Result(response, 0, false, "stub")
                }
            }
            val service = DnsService(prefs, filter, store, stub)
            check(service.start(), "dns service starts")
            check(service.actualPort() > 0, "dns binds a port")

            val query = DnsPacket.buildQuery(0x4242, "doubleclick.net", DnsPacket.TYPE_A)!!
            val blocked = udp(service.actualPort(), query)
            check(blocked != null, "udp blocked reply")
            val blockedPacket = blocked!!
            eq(0x4242, DnsPacket.u16(blockedPacket, 0), "udp transaction id")
            eq(
                1, DnsPacket.addresses(blockedPacket, blockedPacket.size).size,
                "udp blocked answer",
            )
            eq(1L, store.blocked(), "blocked query logged")

            val allowed = udp(
                service.actualPort(),
                DnsPacket.buildQuery(0x4343, "example.com", DnsPacket.TYPE_A)!!,
            )
            check(allowed != null, "udp forwarded reply")
            val allowedPacket = allowed!!
            eq(0x4343, DnsPacket.u16(allowedPacket, 0), "forwarded transaction id")
            eq(2L, store.queries(), "forwarded query logged")

            val tcpReply = tcp(
                service.actualPort(),
                DnsPacket.buildQuery(0x4444, "doubleclick.net", DnsPacket.TYPE_A)!!,
            )
            check(tcpReply != null, "tcp reply")
            val tcpPacket = tcpReply!!
            eq(0x4444, DnsPacket.u16(tcpPacket, 0), "tcp transaction id")
            eq(3L, store.queries(), "tcp query logged")
            service.stop()
        }

        @Throws(Exception::class
        )
        private fun upstream() {
            val home = File(dir, "upstream")
            home.mkdirs()
            val encrypted = DesktopPrefs(home)
            encrypted.load()
            encrypted.set("upstreamMode", "doh")
            encrypted.set("dohUrl", "http://127.0.0.1:1/dns-query")
            encrypted.set("plainUpstream", "127.0.0.1:1")
            val fallback = Upstream(encrypted, DnsCache(32))
            val probe = DnsPacket.buildQuery(0x5151, "example.com", DnsPacket.TYPE_A)!!
            fallback.resolve(probe, DnsPacket.parseQuery(probe, probe.size)!!)
            check(
                fallback.warning().contains("plain DNS"),
                "DoH downgrade is reported: ${fallback.warning()}",
            )
            fallback.reset()
            check(fallback.warning().isEmpty(), "DoH downgrade resets")

            encrypted.set("upstreamMode", "plain")
            check(fallback.warning().isEmpty(), "explicit plain DNS has no warning")
        }

        @Throws(Exception::class
        )
        private fun web() {
            val home = File(dir, "web")
            home.mkdirs()
            val prefs = DesktopPrefs(home)
            prefs.load()
            prefs.setInt("webPort", 0)
            prefs.set("webBind", "127.0.0.1")
            prefs.setInt("dnsPort", 0)
            prefs.set("bindAddress", "127.0.0.1")
            val filter = FilterEngine(prefs, home)
            filter.load()
            val store = StatsStore(File(home, "stats"))
            store.load()
            val stub = object : Resolver {
                override fun resolve(
                    payload: ByteArray,
                    query: DnsPacket.Query,
                ): Upstream.Result? = null
            }
            val dns = DnsService(prefs, filter, store, stub)
            dns.start()
            val web = WebDashboard(prefs, filter, store, dns, DesktopApp.VERSION)
            check(web.start(), "web starts")
            val base = "http://127.0.0.1:${web.actualPort()}"

            val page = get("$base/admin/", null)
            eq(200, page.statusCode(), "dashboard status")
            check(page.body().contains("Hole Shield"), "dashboard body")
            check(get("$base/api/health", null).body().contains("ok"), "health")

            val summary = get("$base/api/stats/summary", null)
            eq(200, summary.statusCode(), "summary status")
            check(summary.body().contains("\"percent_blocked\""), "summary shape")
            check(
                get("$base/api/info/host", null).body().contains("\"web_port\""),
                "info host",
            )

            val created = request(
                "POST",
                "$base/api/domains/deny/exact", null,
                "{\"domain\":\"blocked.example\"}",
            )
            eq(201, created.statusCode(), "create rule")
            check(
                get("$base/api/domains/deny/exact", null).body()
                    .contains("blocked.example"),
                "list rules",
            )
            eq(
                200,
                request(
                    "DELETE",
                    "$base/api/domains/deny/exact?domain=blocked.example", null, "",
                ).statusCode(),
                "delete rule",
            )

            eq(
                200,
                request(
                    "POST", "$base/api/dns/blocking", null,
                    "{\"blocking\":false,\"timer\":0}",
                ).statusCode(),
                "pause api",
            )
            check(!prefs.blockingActive(), "pause state")
            request("POST", "$base/api/dns/blocking", null, "{\"blocking\":true}")
            check(prefs.blockingActive(), "resume state")

            eq(
                201,
                request(
                    "POST", "$base/api/lists", null,
                    "{\"address\":\"https://example.com/hosts.txt\"}",
                ).statusCode(),
                "add list",
            )
            check(
                get("$base/api/lists", null).body().contains("example.com/hosts.txt"),
                "list sources",
            )
            eq(
                200,
                request("DELETE", "$base/api/lists/0", null, "").statusCode(),
                "delete list",
            )

            prefs.setWebPassword("secret")
            prefs.set("webUsername", "admin")
            eq(
                401, get("$base/api/stats/summary", null).statusCode(),
                "auth required",
            )
            eq(
                401,
                request(
                    "POST", "$base/api/auth", null,
                    "{\"username\":\"admin\",\"password\":\"wrong\"}",
                ).statusCode(),
                "wrong password",
            )
            val login = request(
                "POST", "$base/api/auth", null,
                "{\"username\":\"admin\",\"password\":\"secret\"}",
            )
            eq(200, login.statusCode(), "login")
            val body = Json.parseObject(login.body())
            val session = body["session"] as Map<*, *>
            val sid = session["sid"].toString()
            check(sid.isNotEmpty() && sid != "null", "session id")
            eq(
                200, get("$base/api/stats/summary", sid).statusCode(),
                "authorized summary",
            )
            eq(
                200,
                request("POST", "$base/api/auth/logout", sid, "").statusCode(),
                "logout",
            )
            eq(
                401, get("$base/api/stats/summary", sid).statusCode(),
                "session revoked",
            )

            web.stop()
            dns.stop()
        }

        @Throws(Exception::class
        )
        private fun companion() {
            val home = File(dir, "companion")
            home.mkdirs()
            val prefs = DesktopPrefs(home)
            prefs.load()
            prefs.setInt("webPort", 0)
            prefs.set("webBind", "127.0.0.1")
            prefs.setInt("dnsPort", 0)
            prefs.set("bindAddress", "127.0.0.1")
            prefs.set("webUsername", "admin")
            prefs.setWebPassword("companion-secret")
            val filter = FilterEngine(prefs, home)
            filter.load()
            val store = StatsStore(File(home, "stats"))
            store.load()
            val stub = object : Resolver {
                override fun resolve(
                    payload: ByteArray,
                    query: DnsPacket.Query,
                ): Upstream.Result? = null
            }
            val dns = DnsService(prefs, filter, store, stub)
            dns.start()
            val web = WebDashboard(
                prefs, filter, store, dns,
                DesktopApp.VERSION,
            )
            check(web.start(), "companion web starts")
            try {
                val port = web.actualPort()
                val address = "127.0.0.1:$port"
                eq(
                    "http://127.0.0.1:$port",
                    CompanionClient.base(address, 8080),
                    "companion base adds scheme",
                )
                eq(
                    "http://127.0.0.1:$port",
                    CompanionClient.base("http://127.0.0.1:$port", 9),
                    "companion base keeps explicit port",
                )
                check(
                    CompanionClient.base("https://example.test", 8443) ==
                        "https://example.test:8443",
                    "companion base adds port",
                )

                val client = CompanionClient(address, 8080, "admin", "companion-secret")
                client.connect()
                check(client.connected(), "companion connects")
                eq(DesktopApp.VERSION, client.version(), "companion version")
                check(
                    client.dashboardUrl().endsWith(":$port/admin/"),
                    "companion dashboard url",
                )
                val snapshot = client.snapshot()
                check(snapshot.gravityDomains >= 0, "companion summary gravity")
                check(snapshot.blocking, "companion starts blocking")

                check(!client.setBlocking(false, 0), "companion pause accepted")
                val paused = client.snapshot()
                check(!paused.blocking, "companion pause visible")
                check(client.setBlocking(true, 0), "companion resume accepted")
                check(client.snapshot().blocking, "companion resume visible")
                client.flushCache()

                store.record(
                    StatsStore.Entry(
                        System.currentTimeMillis(),
                        "192.168.2.9", "ads.example.com", DnsPacket.TYPE_A, "BLOCKED",
                        "gravity", 0, 2, "", "Ads", true, false,
                    ),
                )
                val dash = client.dashboard()
                eq(24, dash.history.size, "companion history buckets")
                eq(30, client.dashboard("month").history.size, "companion month chart")
                eq(7, client.dashboard("week").history.size, "companion week chart")
                eq(30, client.dashboard("live").history.size, "companion live chart")
                check(
                    dash.blockedCategories.any { it.key == "Ads" && it.count > 0 },
                    "companion blocked categories are query counts",
                )
                check(client.snapshot().allowed != null, "companion reads allowed total")
                val filtered = client.queries(0, 20, 1, "ADS.EXAMPLE")
                check(filtered.isNotEmpty(), "companion server-side query search")
                check(filtered[0].blocked, "companion query status")
                check(
                    client.queries(0, 20, 2, "ads.example").isEmpty(),
                    "companion blocked filter",
                )
                check(
                    client.queries(filtered.size, 20, 1, "ads.example").isEmpty(),
                    "companion query offset after search",
                )
                check(
                    client.exportQueries(true, 1, "ads.example")
                        .contains("ads.example.com"),
                    "companion JSON export",
                )
                check(
                    client.exportQueries(false, 1, "ads.example")
                        .contains("ads.example.com"),
                    "companion CSV export",
                )
                check(dash.categories.containsKey("ads"), "companion categories")
                check(dash.levels.containsKey("ads"), "companion category levels")
                check(dash.sources.isNotEmpty(), "companion list sources")
                check(dash.host.hostname.isNotEmpty(), "companion host info")
                eq("User + password", dash.host.login, "companion remote login mode")
                check(dash.host.upstream.isNotEmpty(), "companion upstream details")

                client.addRule(true, "exact", "allowed.example")
                client.addRule(false, "wildcard", "*.ads.example")
                val ruled = client.dashboard()
                check(
                    ruled.allowed.any { it.domain == "allowed.example" },
                    "companion adds allow rule",
                )
                check(
                    ruled.blocked.any { it.domain == "ads.example" && it.kind == "wildcard" },
                    "companion adds block rule",
                )
                client.removeRule(true, "exact", "allowed.example")
                check(
                    client.dashboard().allowed.none { it.domain == "allowed.example" },
                    "companion removes rule",
                )

                client.addList("https://example.test/hosts.txt")
                val added = client.dashboard().sources.firstOrNull {
                    it.address == "https://example.test/hosts.txt"
                }
                check(added != null, "companion adds list")
                check(!added!!.checked, "new companion source has no fabricated success")
                client.removeList(added.id)
                check(
                    client.dashboard().sources.none {
                        it.address == "https://example.test/hosts.txt"
                    },
                    "companion removes list",
                )

                client.setCategory("ads", false)
                eq(
                    java.lang.Boolean.FALSE,
                    client.dashboard().categories["ads"],
                    "companion disables category",
                )

                val wrong = CompanionClient(address, 8080, "admin", "not-the-password")
                var rejected = false
                try {
                    wrong.connect()
                } catch (e: CompanionClient.AuthException) {
                    rejected = true
                }
                check(rejected, "companion rejects a bad password")
                check(!wrong.connected(), "companion stays offline after a bad login")

                // The Android server answers /api/auth with 401 when a password
                // is required; the client must still read the body and log in.
                val android = com.sun.net.httpserver.HttpServer.create(
                    java.net.InetSocketAddress("127.0.0.1", 0), 0,
                )
                android.createContext("/api/auth") { exchange ->
                    val probe = exchange.requestMethod == "GET"
                    val reply = (if (probe) {
                        "{\"session\":{\"valid\":false,\"password_required\":true}}"
                    } else {
                        "{\"session\":{\"valid\":true,\"sid\":\"android-session\"}}"
                    }).toByteArray(StandardCharsets.UTF_8)
                    exchange.responseHeaders.add(
                        "Content-Type", "application/json",
                    )
                    exchange.sendResponseHeaders(
                        if (probe) 401 else 200, reply.size.toLong(),
                    )
                    exchange.responseBody.use { out ->
                        out.write(reply)
                    }
                }
                android.createContext("/api/stats/summary") { exchange ->
                    val allowed = exchange.requestHeaders.getFirst("X-FTL-SID") ==
                        "android-session"
                    val reply = (if (allowed) {
                        "{\"queries\":{\"total\":7,\"blocked\":3," +
                            "\"percent_blocked\":42.9}," +
                            "\"gravity\":{\"domains_being_blocked\":11}," +
                            "\"categories\":{\"ads\":4},\"blocking\":true}"
                    } else {
                        "{\"session\":{\"valid\":false}}"
                    }).toByteArray(StandardCharsets.UTF_8)
                    exchange.responseHeaders.add(
                        "Content-Type", "application/json",
                    )
                    exchange.sendResponseHeaders(
                        if (allowed) 200 else 401, reply.size.toLong(),
                    )
                    exchange.responseBody.use { out ->
                        out.write(reply)
                    }
                }
                android.createContext("/api/lists") { exchange ->
                    val body = if (exchange.requestURI.path.endsWith("/health")) {
                        "{\"updating\":true,\"progress\":{\"https://example.test/list\":\"FETCHING\"},\"lists\":[]}"
                    } else {
                        "{\"lists\":[{\"id\":1,\"address\":\"https://example.test/list\"}]}"
                    }
                    val reply = body.toByteArray(StandardCharsets.UTF_8)
                    exchange.sendResponseHeaders(200, reply.size.toLong())
                    exchange.responseBody.use { out ->
                        out.write(reply)
                    }
                }
                android.start()
                try {
                    val androidClient = CompanionClient(
                        "127.0.0.1:${android.address.port}", 8080,
                        "admin", "pw",
                    )
                    androidClient.connect()
                    check(androidClient.connected(), "companion logs in after 401 probe")
                    val androidSnapshot = androidClient.snapshot()
                    eq(7L, androidSnapshot.queries, "companion android summary")
                    eq(3L, androidSnapshot.blocked, "companion android blocked")
                    eq(
                        null, androidSnapshot.allowed,
                        "older servers do not fabricate allowed totals",
                    )
                    val updating = androidClient.dashboard()
                    check(updating.listsUpdating, "companion reports remote gravity running")
                    eq(
                        "FETCHING", updating.sources[0].progress,
                        "companion reads per-source fetching",
                    )
                    eq(
                        11L, androidSnapshot.gravityDomains,
                        "companion android gravity",
                    )
                    eq(42.9, androidSnapshot.rate, "companion android rate")
                } finally {
                    android.stop(0)
                }
            } finally {
                web.stop()
                dns.stop()
                store.save()
            }
        }

        private fun persistence() {
            val home = File(dir, "persist")
            home.mkdirs()
            val prefs = DesktopPrefs(home)
            prefs.load()
            prefs.set("dnsPort", "5353")
            prefs.set("accent", "#FFB3DA")
            prefs.setBool("categoryTrackers", false)
            prefs.setWebPassword("secret")
            prefs.save()
            val loaded = DesktopPrefs(home)
            loaded.load()
            eq(5353, loaded.getInt("dnsPort", 53), "persisted port")
            eq("#FFB3DA", loaded.get("accent", "default"), "persisted accent")
            Theme.setMode(Theme.MODE_DARK, loaded.get("accent", "default"))
            eq(
                java.awt.Color(0xFFB3DA), Theme.get().accent,
                "custom dark accent applied",
            )
            eq(
                java.awt.Color(0x171717), Theme.get().surface,
                "accent leaves charcoal surface unchanged",
            )
            Theme.setMode(Theme.MODE_LIGHT, "#FFFFFF")
            check(
                !java.awt.Color.WHITE.equals(Theme.get().accent),
                "light accent adjusted for contrast",
            )
            eq("#99CAFF", AccentPalette.fromId("blue").id, "legacy preset migrates to hex")
            eq(
                "#2880DD", AccentPalette.fromId("2880dd").id,
                "normalize hex without hash",
            )
            check(
                AccentPalette.fromId("#000000").primary(true) != 0,
                "dark accent adjusted for contrast",
            )
            Theme.setMode(Theme.MODE_DARK, "unknown")
            eq(
                java.awt.Color(AccentPalette.DEFAULT.primary(true)),
                Theme.get().accent,
                "unknown accent falls back to default",
            )
            check(!loaded.getBool("categoryTrackers", true), "persisted toggle")
            check(loaded.hasWebPassword(), "persisted password")
            check(WebAuth.verify(loaded.webPassword(), "secret"), "password verifies")
            check(!WebAuth.verify(loaded.webPassword(), "wrong"), "wrong password fails")
            check(loaded.getBool("autoUpdateCheck", false), "update check defaults on")
            check(loaded.getBool("showUpdateNotes", false), "update notes default on")
            loaded.set("lastUpdateCheck", "1700000000000")
            loaded.save()
            val reread = DesktopPrefs(home)
            reread.load()
            eq(
                1700000000000L, reread.getLong("lastUpdateCheck", 0L),
                "last update check persists",
            )
        }

        // ------------------------------------------------------------------- helpers

        @Throws(Exception::class
        )
        private fun udp(port: Int, query: ByteArray): ByteArray? {
            DatagramSocket().use { socket ->
                socket.soTimeout = 3000
                socket.send(
                    DatagramPacket(
                        query, query.size,
                        InetAddress.getLoopbackAddress(), port,
                    ),
                )
                val buffer = ByteArray(4096)
                val response = DatagramPacket(buffer, buffer.size)
                socket.receive(response)
                val packet = ByteArray(response.length)
                System.arraycopy(response.data, 0, packet, 0, packet.size)
                return packet
            }
        }

        @Throws(Exception::class
        )
        private fun tcp(port: Int, query: ByteArray): ByteArray? {
            Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                socket.soTimeout = 3000
                val out = DataOutputStream(socket.outputStream)
                val input = DataInputStream(socket.inputStream)
                out.writeShort(query.size)
                out.write(query)
                out.flush()
                val length = input.readUnsignedShort()
                val packet = ByteArray(length)
                input.readFully(packet)
                return packet
            }
        }

        @Throws(Exception::class
        )
        private fun get(url: String, sid: String?): HttpResponse<String> =
            request("GET", url, sid, null)

        @Throws(Exception::class
        )
        private fun request(
            method: String,
            url: String,
            sid: String?,
            body: String?,
        ): HttpResponse<String> {
            val builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(java.time.Duration.ofSeconds(5))
                .header("Accept", "application/json")
            if (sid != null) builder.header("X-FTL-SID", sid)
            if (body != null) {
                builder.header("Content-Type", "application/json")
                builder.method(method, HttpRequest.BodyPublishers.ofString(body))
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody())
            }
            return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        }

        private fun delete(file: File?) {
            if (file == null || !file.exists()) return
            val children = file.listFiles()
            if (children != null) for (child in children) delete(child)
            file.delete()
        }
    }
}
