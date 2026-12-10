package com.dino.holeshield

import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Embedded dashboard and compatible JSON API for the desktop app. */
internal class WebDashboard(
    private val prefs: DesktopPrefs,
    private val filter: FilterEngine,
    private val stats: StatsStore,
    private val dns: DnsService,
    private val version: String,
) {

    companion object {
        private const val SESSION_MS = 12L * 60L * 60L * 1000L

        private fun cookie(exchange: HttpExchange, name: String): String? {
            val headers = exchange.requestHeaders.get("Cookie") ?: return null
            for (header in headers) {
                for (part in header.split(";")) {
                    val value = part.trim()
                    val equals = value.indexOf('=')
                    if (equals > 0 && value.substring(0, equals) == name) {
                        return value.substring(equals + 1)
                    }
                }
            }
            return null
        }

        private fun kindName(kind: Int): String = when (kind) {
            FilterEngine.WILDCARD -> "wildcard"
            FilterEngine.REGEX -> "regex"
            else -> "exact"
        }

        private fun categoryPref(key: String): String =
            "category" + key[0].uppercaseChar() + key.substring(1)

        @Throws(IOException::class)
        private fun sendJson(exchange: HttpExchange, code: Int, value: Any?) {
            val body = value.toString().toByteArray(StandardCharsets.UTF_8)
            val headers = exchange.responseHeaders
            headers.set("Content-Type", "application/json; charset=utf-8")
            headers.set("Cache-Control", "no-store")
            headers.set("X-Content-Type-Options", "nosniff")
            headers.set("Access-Control-Allow-Origin", "*")
            exchange.sendResponseHeaders(code, body.size.toLong())
            exchange.responseBody.use { out ->
                out.write(body)
            }
        }

        @Throws(IOException::class)
        private fun sendHtml(exchange: HttpExchange, code: Int, html: String) {
            val body = html.toByteArray(StandardCharsets.UTF_8)
            val headers = exchange.responseHeaders
            headers.set("Content-Type", "text/html; charset=utf-8")
            headers.set("Cache-Control", "no-store")
            headers.set("X-Content-Type-Options", "nosniff")
            exchange.sendResponseHeaders(code, body.size.toLong())
            exchange.responseBody.use { out ->
                out.write(body)
            }
        }

        @Throws(IOException::class)
        private fun sendText(exchange: HttpExchange, code: Int, text: String) {
            val body = text.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
            exchange.sendResponseHeaders(code, body.size.toLong())
            exchange.responseBody.use { out ->
                out.write(body)
            }
        }

        @Throws(IOException::class)
        private fun sendEmpty(exchange: HttpExchange, code: Int) {
            exchange.sendResponseHeaders(code, -1)
        }

        @Throws(IOException::class)
        private fun redirect(exchange: HttpExchange, location: String) {
            exchange.responseHeaders.set("Location", location)
            exchange.sendResponseHeaders(302, -1)
        }

        @Throws(IOException::class
        )
        private fun sendDownload(
            exchange: HttpExchange,
            type: String,
            name: String,
            body: ByteArray,
        ) {
            val headers = exchange.responseHeaders
            headers.set("Content-Type", type)
            headers.set("Content-Disposition", "attachment; filename=\"$name\"")
            headers.set("Cache-Control", "no-store")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { out ->
                out.write(body)
            }
        }

        @Throws(IOException::class
        )
        private fun readBody(exchange: HttpExchange): String {
            exchange.requestBody.use { input ->
                return String(input.readAllBytes(), StandardCharsets.UTF_8)
            }
        }

        private fun param(exchange: HttpExchange, key: String): String {
            val query = exchange.requestURI.rawQuery
            if (query.isNullOrEmpty()) return ""
            for (pair in query.split("&")) {
                val equals = pair.indexOf('=')
                if (equals < 0) continue
                try {
                    if (URLDecoder.decode(
                            pair.substring(0, equals),
                            StandardCharsets.UTF_8,
                        ) == key
                    ) {
                        return URLDecoder.decode(
                            pair.substring(equals + 1),
                            StandardCharsets.UTF_8,
                        )
                    }
                } catch (ignored: Exception) {
                }
            }
            return ""
        }

        private fun decode(value: String): String {
            return try {
                URLDecoder.decode(value, StandardCharsets.UTF_8)
            } catch (e: Exception) {
                value
            }
        }

        private fun string(value: Any?): String = value?.toString() ?: ""

        private fun bool(value: Any?): Boolean {
            if (value == null) return false
            if (value is Boolean) return value
            val text = value.toString()
            return text.equals("true", ignoreCase = true) || text == "1"
        }

        private fun number(value: Any?, fallback: Long): Long {
            if (value is Number) return value.toLong()
            return try {
                (value?.toString() ?: "null").toLong()
            } catch (e: Exception) {
                fallback
            }
        }

        private fun parseInt(value: String?, fallback: Int): Int {
            return try {
                value!!.trim().toInt()
            } catch (e: Exception) {
                fallback
            }
        }

        private fun clamp(value: Int, min: Int, max: Int): Int =
            maxOf(min, minOf(max, value))
    }

    private var server: HttpServer? = null
    private var pool: ExecutorService? = null

    @Volatile
    private var portValue = 0

    @Volatile
    private var errorText = ""

    private val sessions = ConcurrentHashMap<String, Long>()

    @Volatile
    private var loginLockedUntil: Long = 0

    @Volatile
    private var loginFailures = 0

    private var dashboardText: String? = null

    @Synchronized
    fun start(): Boolean {
        stop()
        val wanted = prefs.getInt("webPort", 8080)
        val bind = prefs.get("webBind", "0.0.0.0")
        return try {
            val address: InetSocketAddress = if (bind.isEmpty() ||
                bind == "0.0.0.0" || bind == "*"
            ) {
                InetSocketAddress(wanted)
            } else {
                InetSocketAddress(InetAddress.getByName(bind), wanted)
            }
            val created = HttpServer.create(address, 0)
            server = created
            created.createContext("/", HttpHandler { exchange -> handle(exchange) })
            val executor = Executors.newFixedThreadPool(8) { runnable ->
                val t = Thread(runnable, "dashboard")
                t.isDaemon = true
                t
            }
            pool = executor
            created.executor = executor
            created.start()
            portValue = created.address.port
            errorText = ""
            true
        } catch (e: Exception) {
            errorText = "Could not start the dashboard on port $wanted: " +
                (e.message ?: e.toString())
            server = null
            false
        }
    }

    @Synchronized
    fun stop() {
        server?.let {
            it.stop(0)
            server = null
        }
        pool?.let {
            it.shutdownNow()
            pool = null
        }
    }

    fun running(): Boolean = server != null

    fun actualPort(): Int = portValue

    fun error(): String = errorText

    // ------------------------------------------------------------------ router

    @Throws(IOException::class
    )
    private fun handle(exchange: HttpExchange) {
        try {
            if (exchange.requestMethod == "OPTIONS") {
                sendEmpty(exchange, 204)
                return
            }
            val path = exchange.requestURI.path
            if (path == "/") {
                redirect(exchange, "/admin/")
                return
            }
            if (path == "/admin") {
                redirect(exchange, "/admin/")
                return
            }
            if (path == "/admin/" || path == "/admin/index.html") {
                sendHtml(exchange, 200, dashboard())
                return
            }
            if (path == "/favicon.ico") {
                sendEmpty(exchange, 204)
                return
            }
            if (path.startsWith("/api/")) {
                val rest = path.substring(5)
                if (rest != "auth" && rest != "health" && !authorized(exchange)) {
                    sendJson(
                        exchange, 401,
                        Json.Obj().put(
                            "session",
                            Json.Obj()
                                .put("valid", false)
                                .put("message", "authentication required"),
                        ),
                    )
                    return
                }
                routeApi(exchange, rest)
                return
            }
            sendText(exchange, 404, "Not found")
        } catch (e: Exception) {
            try {
                sendJson(
                    exchange, 500,
                    Json.Obj().put("error", e.message ?: "server error"),
                )
            } catch (ignored: Exception) {
            }
        } finally {
            exchange.close()
        }
    }

    @Throws(Exception::class
    )
    private fun routeApi(exchange: HttpExchange, rest: String) {
        val method = exchange.requestMethod
        if (rest == "auth/logout") {
            logout(exchange)
            return
        }
        if (rest == "auth") {
            auth(exchange)
            return
        }
        if (rest == "health") {
            sendJson(exchange, 200, Json.Obj().put("status", "ok"))
            return
        }
        if (rest == "stats/history") {
            sendJson(exchange, 200, history(exchange))
            return
        }
        if (rest == "settings/categories") {
            categories(exchange)
            return
        }
        if (rest == "lists/health") {
            val lists = Json.Arr()
            for (h in filter.health()) {
                lists.add(
                    Json.Obj()
                        .put("address", h.url)
                        .put("ok", h.ok)
                        .put("count", h.count)
                        .put("error", h.error)
                        .put("at", h.at),
                )
            }
            val progress = Json.Obj()
            filter.fetchProgress().forEach { (url, state) ->
                progress.put(url, state.name)
            }
            sendJson(
                exchange, 200,
                Json.Obj()
                    .put("lists", lists)
                    .put("progress", progress)
                    .put("updating", filter.isUpdating()),
            )
            return
        }
        if (rest == "queries/export") {
            exportQueries(exchange)
            return
        }
        if (rest == "stats/summary") {
            sendJson(exchange, 200, summary())
            return
        }
        if (rest == "stats/top_domains") {
            sendJson(exchange, 200, topDomains(exchange))
            return
        }
        if (rest == "stats/top_clients") {
            sendJson(exchange, 200, topClients(exchange))
            return
        }
        if (rest == "stats/query_types") {
            sendJson(exchange, 200, queryTypes())
            return
        }
        if (rest == "stats/upstreams") {
            sendJson(exchange, 200, upstreams())
            return
        }
        if (rest == "queries") {
            sendJson(exchange, 200, queries(exchange))
            return
        }
        if (rest == "dns/blocking") {
            sendJson(exchange, 200, blocking(exchange))
            return
        }
        if (rest.startsWith("domains/")) {
            domains(exchange, rest.split("/"))
            return
        }
        if (rest == "lists" || rest.startsWith("lists/")) {
            lists(exchange, rest.split("/"))
            return
        }
        if (rest == "action/flush" || rest == "cache/flush") {
            dns.flushCache()
            sendJson(
                exchange, 200,
                Json.Obj().put("flushed", true).put("took", 0.001),
            )
            return
        }
        if (rest == "action/gravity") {
            if (filter.isUpdating()) {
                sendJson(
                    exchange, 409,
                    Json.Obj().put("started", false)
                        .put("message", "An update is already running"),
                )
            } else {
                filter.updateBlocklists(null, null)
                sendJson(exchange, 202, Json.Obj().put("started", true))
            }
            return
        }
        if (rest == "info/host") {
            sendJson(exchange, 200, info())
            return
        }
        if (rest == "info/version") {
            sendJson(
                exchange, 200,
                Json.Obj()
                    .put("version", version)
                    .put("name", "Hole Shield Desktop")
                    .put("api", "v6-subset"),
            )
            return
        }
        sendJson(exchange, 404, Json.Obj().put("error", "unknown endpoint"))
    }

    // --------------------------------------------------------------------- auth

    @Throws(Exception::class
    )
    private fun auth(exchange: HttpExchange) {
        if (exchange.requestMethod == "GET") {
            val required = WebAuth.passwordRequired(prefs.webPassword())
            val valid = !required || authorized(exchange)
            sendJson(
                exchange, 200,
                Json.Obj().put(
                    "session",
                    Json.Obj()
                        .put("valid", valid)
                        .put("username_required", WebAuth.usernameRequired(prefs.webUsername()))
                        .put("password_required", required),
                ),
            )
            return
        }
        val now = System.currentTimeMillis()
        if (now < loginLockedUntil) {
            val wait = maxOf(1L, (loginLockedUntil - now + 999L) / 1000L)
            sendJson(
                exchange, 429,
                Json.Obj().put(
                    "session",
                    Json.Obj()
                        .put("valid", false)
                        .put("message", "Too many attempts. Try again in ${wait}s."),
                ),
            )
            return
        }
        val body = Json.parseObject(readBody(exchange))
        var suppliedUser = string(body["username"])
        var suppliedPassword = string(body["password"])
        if (suppliedUser.isEmpty()) suppliedUser = param(exchange, "username")
        if (suppliedPassword.isEmpty()) suppliedPassword = param(exchange, "password")
        if (!WebAuth.valid(
                prefs.webUsername(), prefs.webPassword(),
                suppliedUser, suppliedPassword,
            )
        ) {
            loginFailures++
            if (loginFailures >= 5) {
                val delay = 30000L * (1L shl minOf(5, loginFailures - 5))
                loginLockedUntil = now + minOf(delay, 15 * 60 * 1000L)
            }
            sendJson(
                exchange, 401,
                Json.Obj().put(
                    "session",
                    Json.Obj()
                        .put("valid", false)
                        .put("message", "username or password incorrect"),
                ),
            )
            return
        }
        loginFailures = 0
        loginLockedUntil = 0L
        val expires = now + SESSION_MS
        sessions.entries.removeIf { it.value < now }
        val sid = UUID.randomUUID().toString().replace("-", "")
        sessions[sid] = expires
        exchange.responseHeaders.add(
            "Set-Cookie",
            "sid=$sid; Max-Age=${SESSION_MS / 1000}; HttpOnly; SameSite=Strict; Path=/",
        )
        sendJson(
            exchange, 200,
            Json.Obj().put(
                "session",
                Json.Obj()
                    .put("valid", true)
                    .put("sid", sid)
                    .put("csrf", UUID.randomUUID().toString().replace("-", ""))
                    .put("validity", SESSION_MS / 1000),
            ).put("took", 0.001),
        )
    }

    @Throws(Exception::class
    )
    private fun logout(exchange: HttpExchange) {
        if (exchange.requestMethod != "POST") {
            sendJson(exchange, 405, Json.Obj().put("error", "POST required"))
            return
        }
        var sid = exchange.requestHeaders.getFirst("X-FTL-SID")
        if (sid.isNullOrEmpty()) sid = cookie(exchange, "sid")
        val all = param(exchange, "all") == "1" ||
            param(exchange, "all").equals("true", ignoreCase = true)
        if (all) {
            sessions.clear()
        } else if (sid != null) {
            sessions.remove(sid)
        }
        exchange.responseHeaders.add(
            "Set-Cookie",
            "sid=; Max-Age=0; HttpOnly; SameSite=Strict; Path=/",
        )
        sendJson(
            exchange, 200,
            Json.Obj().put("loggedOut", true).put("all", all),
        )
    }

    private fun authorized(exchange: HttpExchange): Boolean {
        if (!WebAuth.passwordRequired(prefs.webPassword())) return true
        var sid = exchange.requestHeaders.getFirst("X-FTL-SID")
        if (sid.isNullOrEmpty()) sid = cookie(exchange, "sid")
        if (sid.isNullOrEmpty()) return false
        val expires = sessions[sid] ?: return false
        if (expires < System.currentTimeMillis()) {
            sessions.remove(sid)
            return false
        }
        return true
    }

    // ------------------------------------------------------------------ summary

    private fun summary(): Json.Obj {
        val root = Json.Obj()
        root.put(
            "queries",
            Json.Obj()
                .put("total", stats.queries())
                .put("allowed", stats.allowed())
                .put("blocked", stats.blocked())
                .put("percent_blocked", stats.rate())
                .put("unique_domains", stats.uniqueDomains())
                .put("forwarded", stats.forwarded())
                .put("cached", stats.cached())
                .put("errors", stats.errors()),
        )
        val gravity = Json.Obj()
            .put("domains_being_blocked", filter.gravityActiveCount())
            .put(
                "last_update",
                if (filter.lastUpdate() > 0) filter.lastUpdate() / 1000L else null,
            )
        if (filter.lastUpdate() > 0) gravity.put("last_update_ms", filter.lastUpdate())
        root.put("gravity", gravity)
        root.put(
            "categories",
            Json.Obj()
                .put("ads", filter.adsCount())
                .put("trackers", filter.trackerCount())
                .put("malware", filter.malwareCount())
                .put("adult", filter.adultCount())
                .put("piracy", filter.piracyCount())
                .put("gambling", filter.gamblingCount())
                .put("dating", filter.datingCount())
                .put("social", filter.socialCount()),
        )
        root.put(
            "clients",
            Json.Obj()
                .put("active", stats.clientCount())
                .put("total", stats.clientCount()),
        )
        root.put("blocking", prefs.blockingActive())
        val left = prefs.pauseRemainingSeconds()
        root.put("blocking_timer", if (left == 0L) 0 else left)
        root.put("schedule_enabled", false)
        root.put("schedule_start", "")
        root.put("schedule_end", "")
        root.put("schedule_active", true)
        root.put("schedule_label", "")
        root.put("safe_search", false)
        root.put("blocked_response", prefs.blockedResponseLabel())
        root.put(
            "category_switches",
            Json.Obj()
                .put("ads", prefs.getBool("categoryAds", true))
                .put("trackers", prefs.getBool("categoryTrackers", true))
                .put("malware", prefs.getBool("categoryMalware", true))
                .put("adult", prefs.getBool("categoryAdult", false))
                .put("piracy", prefs.getBool("categoryPiracy", false))
                .put("gambling", prefs.getBool("categoryGambling", false))
                .put("dating", prefs.getBool("categoryDating", false))
                .put("social", prefs.getBool("categorySocial", false)),
        )
        root.put("took", 0.001)
        return root
    }

    private fun history(exchange: HttpExchange): Json.Obj {
        var range = param(exchange, "range").lowercase(Locale.US)
        if (range.isEmpty()) range = "24h"
        val points = Json.Arr()
        for (b in stats.chart(range)) {
            points.add(
                Json.Obj()
                    .put("time", b.start / 1000.0)
                    .put("queries", b.queries)
                    .put("blocked", b.blocked),
            )
        }
        val categories = Json.Arr()
        for (t in stats.categoryCounts()) {
            categories.add(Json.Obj().put("category", t.key).put("count", t.count))
        }
        return Json.Obj()
            .put("range", range)
            .put("points", points)
            .put("hours", points)
            .put("categories", categories)
            .put("took", 0.001)
    }

    private fun topDomains(exchange: HttpExchange): Json.Obj {
        val blocked = !param(exchange, "blocked").equals("false", ignoreCase = true)
        val count = clamp(parseInt(param(exchange, "count"), 10), 1, 100)
        val arr = Json.Arr()
        for (t in stats.topDomains(blocked, count)) {
            arr.add(Json.Obj().put("domain", t.key).put("count", t.count))
        }
        return Json.Obj()
            .put("domains", arr)
            .put(
                "total_queries",
                if (blocked) stats.blocked() else stats.queries() - stats.blocked(),
            )
            .put("took", 0.001)
    }

    private fun topClients(exchange: HttpExchange): Json.Obj {
        val count = clamp(parseInt(param(exchange, "count"), 10), 1, 100)
        val arr = Json.Arr()
        for (t in stats.topClients(count)) {
            arr.add(
                Json.Obj()
                    .put("ip", t.key)
                    .put("name", DnsService.clientName(t.key))
                    .put("count", t.count),
            )
        }
        return Json.Obj().put("clients", arr).put("took", 0.001)
    }

    private fun queryTypes(): Json.Obj {
        val arr = Json.Arr()
        for (t in stats.queryTypes()) {
            arr.add(Json.Obj().put("type", t.key).put("count", t.count))
        }
        return Json.Obj().put("types", arr).put("took", 0.001)
    }

    private fun upstreams(): Json.Obj {
        val arr = Json.Arr()
        for (t in stats.topUpstreams(16)) {
            arr.add(Json.Obj().put("upstream", t.key).put("count", t.count))
        }
        return Json.Obj().put("upstreams", arr).put("took", 0.001)
    }

    private fun queries(exchange: HttpExchange): Json.Obj {
        val start = clamp(parseInt(param(exchange, "start"), 0), 0, Int.MAX_VALUE - 500)
        val length = clamp(parseInt(param(exchange, "length"), 100), 1, 500)
        val blocked = param(exchange, "blocked")
        val client = param(exchange, "client").lowercase(Locale.US)
        val domain = param(exchange, "domain").lowercase(Locale.US)
        val search = param(exchange, "search").lowercase(Locale.US)
        val arr = Json.Arr()
        var id = start
        val want = blocked.equals("true", ignoreCase = true) || blocked == "1"
        val entries = stats.logPage(start, length) { entry ->
            (blocked.isEmpty() || want == entry.blocked) &&
                entry.client.lowercase(Locale.US).contains(client) &&
                entry.domain.lowercase(Locale.US).contains(domain) &&
                (search.isEmpty() ||
                    entry.domain.lowercase(Locale.US).contains(search) ||
                    entry.client.lowercase(Locale.US).contains(search) ||
                    DnsService.clientName(entry.client).lowercase(Locale.US).contains(search))
        }
        for (e in entries) {
            id++
            arr.add(
                Json.Obj()
                    .put("id", id)
                    .put("time", e.at / 1000.0)
                    .put("type", e.typeName())
                    .put("domain", e.domain)
                    .put(
                        "client",
                        Json.Obj()
                            .put("ip", e.client)
                            .put("name", DnsService.clientName(e.client)),
                    )
                    .put("status", e.status)
                    .put("blocked", e.blocked)
                    .put(
                        "reply",
                        Json.Obj()
                            .put("type", "IP")
                            .put("time", e.ms / 1000.0),
                    )
                    .put("upstream", e.upstream)
                    .put("rcode", DnsPacket.rcodeName(e.rcode))
                    .put("rule", e.rule)
                    .put("category", e.category),
            )
        }
        return Json.Obj()
            .put("queries", arr)
            .put("cursor", start + arr.size())
            .put("took", 0.001)
    }

    @Throws(Exception::class
    )
    private fun blocking(exchange: HttpExchange): Json.Obj {
        if (exchange.requestMethod == "POST") {
            val body = Json.parseObject(readBody(exchange))
            val blocking = !body.containsKey("blocking") || bool(body["blocking"])
            val timer = number(body["timer"], 0).toInt()
            if (blocking) {
                prefs.resume()
            } else {
                prefs.pause(timer.toLong())
            }
            return Json.Obj()
                .put("blocking", prefs.blockingActive())
                .put("timer", if (blocking || timer <= 0) null else timer)
                .put("took", 0.001)
        }
        val left = prefs.pauseRemainingSeconds()
        return Json.Obj()
            .put("blocking", prefs.blockingActive())
            .put("timer", if (left <= 0) null else left)
            .put("took", 0.001)
    }

    // ------------------------------------------------------------------ domains

    @Throws(Exception::class
    )
    private fun domains(exchange: HttpExchange, segments: List<String>) {
        if (segments.size < 3) {
            sendJson(
                exchange, 400,
                Json.Obj().put("error", "type required (allow|deny)"),
            )
            return
        }
        val allow: Boolean
        if (segments[1] == "allow") allow = true
        else if (segments[1] == "deny") allow = false
        else {
            sendJson(
                exchange, 400,
                Json.Obj().put("error", "type must be allow or deny"),
            )
            return
        }
        var kind = FilterEngine.EXACT
        if (segments[2].isNotEmpty()) {
            if (segments[2] == "wildcard") kind = FilterEngine.WILDCARD
            else if (segments[2] == "regex") kind = FilterEngine.REGEX
            else if (segments[2] != "exact") {
                sendJson(
                    exchange, 400,
                    Json.Obj().put("error", "kind must be exact, wildcard or regex"),
                )
                return
            }
        }
        val method = exchange.requestMethod
        if (method == "GET") {
            val arr = Json.Arr()
            for (rule in filter.rules(allow)) {
                if (rule.kind != kind) continue
                arr.add(
                    Json.Obj()
                        .put("domain", rule.value)
                        .put("type", if (allow) "allow" else "deny")
                        .put("kind", rule.kindName())
                        .put("enabled", true)
                        .put("comment", ""),
                )
            }
            sendJson(
                exchange, 200,
                Json.Obj().put("domains", arr).put("took", 0.001),
            )
            return
        }
        if (method == "POST") {
            val body = Json.parseObject(readBody(exchange))
            var domain = string(body["domain"])
            if (domain.isEmpty()) domain = param(exchange, "domain")
            if (domain.isEmpty()) {
                sendJson(exchange, 400, Json.Obj().put("error", "domain required"))
                return
            }
            if (!filter.addRule(allow, kind, domain)) {
                sendJson(
                    exchange, 400,
                    Json.Obj().put("error", "invalid domain or regex"),
                )
                return
            }
            sendJson(
                exchange, 201,
                Json.Obj()
                    .put("domain", domain)
                    .put("type", if (allow) "allow" else "deny")
                    .put("kind", kindName(kind))
                    .put("enabled", true),
            )
            return
        }
        if (method == "DELETE") {
            var domain = param(exchange, "domain")
            if (domain.isEmpty() && segments.size >= 4) {
                domain = decode(segments[3])
            }
            if (domain.isEmpty()) {
                sendJson(exchange, 400, Json.Obj().put("error", "domain required"))
                return
            }
            if (!filter.removeRule(allow, kind, domain)) {
                sendJson(exchange, 404, Json.Obj().put("error", "rule not found"))
                return
            }
            sendJson(exchange, 200, Json.Obj().put("removed", true))
            return
        }
        sendJson(exchange, 405, Json.Obj().put("error", "method not allowed"))
    }

    // -------------------------------------------------------------------- lists

    @Throws(Exception::class
    )
    private fun lists(exchange: HttpExchange, segments: List<String>) {
        val method = exchange.requestMethod
        if (method == "GET") {
            val arr = Json.Arr()
            val urls = filter.listUrls()
            for (i in urls.indices) {
                arr.add(
                    Json.Obj()
                        .put("id", i)
                        .put("address", urls[i])
                        .put("type", "block")
                        .put("enabled", true)
                        .put("comment", ""),
                )
            }
            sendJson(
                exchange, 200,
                Json.Obj().put("lists", arr).put("took", 0.001),
            )
            return
        }
        if (method == "POST") {
            val body = Json.parseObject(readBody(exchange))
            var address = string(body["address"])
            if (address.isEmpty()) address = param(exchange, "address")
            if (!address.startsWith("http://") && !address.startsWith("https://")) {
                sendJson(
                    exchange, 400,
                    Json.Obj().put("error", "http(s) URL required"),
                )
                return
            }
            if (filter.listUrls().contains(address)) {
                sendJson(
                    exchange, 409,
                    Json.Obj().put("error", "list already exists"),
                )
                return
            }
            filter.addListUrl(address)
            sendJson(
                exchange, 201,
                Json.Obj()
                    .put("address", address)
                    .put("type", "block")
                    .put("enabled", true),
            )
            return
        }
        if (method == "DELETE") {
            val urls = filter.listUrls()
            val id = parseInt(if (segments.size >= 2) segments[1] else param(exchange, "id"), -1)
            if (id < 0 || id >= urls.size) {
                sendJson(exchange, 404, Json.Obj().put("error", "list not found"))
                return
            }
            filter.removeListUrl(id)
            sendJson(exchange, 200, Json.Obj().put("removed", true))
            return
        }
        sendJson(exchange, 405, Json.Obj().put("error", "method not allowed"))
    }

    @Throws(Exception::class
    )
    private fun categories(exchange: HttpExchange) {
        if (exchange.requestMethod == "POST") {
            val body = Json.parseObject(readBody(exchange))
            var needUpdate = false
            for (key in Blocklists.CATEGORY_KEYS) {
                if (!body.containsKey(key)) continue
                val value = body[key]
                val pref = categoryPref(key)
                if (value is String) {
                    var level = value.lowercase(Locale.ROOT)
                    if (level == "maximum") level = "max"
                    if (level != "lite" && level != "medium" && level != "max") {
                        continue
                    }
                    prefs.setCategoryLevel(key, level)
                    if (prefs.getBool(pref, false)) {
                        prefs.set(
                            "blocklistUrls",
                            Blocklists.applyLevel(prefs.blocklistUrls(), key, level),
                        )
                        needUpdate = true
                    }
                } else {
                    val on = bool(value)
                    prefs.setBool(pref, on)
                    if (on) {
                        val next = Blocklists.applyLevel(
                            prefs.blocklistUrls(), key, prefs.categoryLevel(key),
                        )
                        if (next != prefs.blocklistUrls()) {
                            prefs.set("blocklistUrls", next)
                            needUpdate = true
                        }
                    }
                }
            }
            if (body.containsKey("other")) {
                prefs.setBool("categoryOther", bool(body["other"]))
            }
            prefs.save()
            filter.reloadRules()
            if (needUpdate && !filter.isUpdating()) {
                filter.updateBlocklists(null, null)
            }
        }
        val levels = Json.Obj()
        for (key in Blocklists.CATEGORY_KEYS) {
            levels.put(key, prefs.categoryLevel(key))
        }
        sendJson(
            exchange, 200,
            Json.Obj()
                .put("ads", prefs.getBool("categoryAds", true))
                .put("trackers", prefs.getBool("categoryTrackers", true))
                .put("malware", prefs.getBool("categoryMalware", true))
                .put("adult", prefs.getBool("categoryAdult", false))
                .put("piracy", prefs.getBool("categoryPiracy", false))
                .put("gambling", prefs.getBool("categoryGambling", false))
                .put("dating", prefs.getBool("categoryDating", false))
                .put("social", prefs.getBool("categorySocial", false))
                .put("other", prefs.getBool("categoryOther", true))
                .put("category_levels", levels)
                .put("safe_search", false)
                .put("took", 0.001),
        )
    }

    // --------------------------------------------------------------------- info

    private fun info(): Json.Obj {
        var dnsError = dns.bindError()
        if (dnsError.isEmpty()) dnsError = dns.tcpError()
        return Json.Obj().put(
            "host",
            Json.Obj()
                .put("hostname", AppDirs.hostName())
                .put("ip", AppDirs.lanAddress())
                .put("web_port", portValue)
                .put("lan_dns_port", dns.actualPort())
                .put("lan_dns_running", dns.running())
                .put("lan_dns_error", dnsError)
                .put(
                    "lan_dns_note",
                    "Bind port 53 with administrator rights to filter this computer.",
                )
                .put("version", version)
                .put("blocking", prefs.blockingActive())
                .put("web_password", prefs.hasWebPassword())
                .put("web_username", WebAuth.usernameRequired(prefs.webUsername()))
                .put("blocked_response", prefs.blockedResponseLabel())
                .put("upstream", prefs.upstreamLabel())
                .put("upstream_warning", dns.upstreamWarning())
                .put("safe_search", false)
                .put("schedule_enabled", false)
                .put("schedule_label", ""),
        ).put("took", 0.001)
    }

    // ------------------------------------------------------------------- export

    @Throws(Exception::class
    )
    private fun exportQueries(exchange: HttpExchange) {
        val format = param(exchange, "format").lowercase(Locale.US)
        val blocked = param(exchange, "blocked")
        val search = param(exchange, "search")
        val filterBlocked = blocked.isNotEmpty()
        val wantBlocked = blocked.equals("true", ignoreCase = true) || blocked == "1"
        if (format == "json") {
            val arr = stats.exportJson(wantBlocked, filterBlocked, search)
            sendDownload(
                exchange, "application/json; charset=utf-8",
                "holeshield-queries.json",
                arr.toString().toByteArray(StandardCharsets.UTF_8),
            )
            return
        }
        val csv = stats.exportCsv(wantBlocked, filterBlocked, search)
        sendDownload(
            exchange, "text/csv; charset=utf-8", "holeshield-queries.csv",
            csv.toByteArray(StandardCharsets.UTF_8),
        )
    }

    // ------------------------------------------------------------------- output

    private fun dashboard(): String {
        dashboardText?.let { return it }
        val loaded: String = try {
            val input = WebDashboard::class.java.getResourceAsStream("/dashboard.html")
            if (input != null) {
                input.use { stream ->
                    String(stream.readAllBytes(), StandardCharsets.UTF_8)
                }
            } else {
                throw IOException("missing dashboard resource")
            }
        } catch (ignored: Exception) {
            "<!doctype html><html><body><h1>Hole Shield</h1>" +
                "<p>Dashboard resource is missing from this build.</p></body></html>"
        }
        dashboardText = loaded
        return loaded
    }
}
