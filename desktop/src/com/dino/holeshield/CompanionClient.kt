package com.dino.holeshield

import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Locale

/**
 * Logs in to a Hole Shield dashboard that is already running on the network.
 *
 * Companion mode uses the same public API as the web dashboard: the client
 * authenticates against `/api/auth`, keeps the session id in the `X-FTL-SID`
 * header and reads the summary from `/api/stats/summary`. Only JDK classes are
 * used, and the account password never leaves this computer except for the
 * login request.
 */
internal class CompanionClient(
    serverIn: String?,
    private val port: Int,
    usernameIn: String?,
    passwordIn: String?,
) {

    /** Thrown when the remote host answered but rejected the credentials. */
    class AuthException(message: String?) : IOException(message)

    /** A point-in-time copy of /api/stats/summary. */
    class Snapshot {
        @JvmField var queries: Long = 0
        @JvmField var blocked: Long = 0
        @JvmField var allowed: Long? = null
        @JvmField var historyLoss: Long = 0
        @JvmField var uniqueDomains: Long = 0
        @JvmField var forwarded: Long = 0
        @JvmField var cached: Long = 0
        @JvmField var errors: Long = 0
        @JvmField var gravityDomains: Long = 0
        @JvmField var lastUpdate: Long = 0
        @JvmField var clients: Int = 0
        @JvmField var rate: Double = 0.0
        @JvmField var blocking: Boolean = true
        @JvmField var scheduleEnabled: Boolean = false
        @JvmField var scheduleActive: Boolean = true
        @JvmField var blockingTimer: Long = 0
        @JvmField var scheduleLabel: String = ""
        @JvmField var version: String = ""
        @JvmField var name: String = ""
        @JvmField val categories: MutableMap<String, Long> = LinkedHashMap()

        companion object {
            @JvmStatic
            fun from(root: Map<String, Any?>): Snapshot {
                val snap = Snapshot()
                val queries = mapOf(root["queries"])
                snap.queries = CompanionClient.number(queries["total"])
                snap.blocked = CompanionClient.number(queries["blocked"])
                if (queries.containsKey("allowed")) {
                    snap.allowed = CompanionClient.number(queries["allowed"])
                }
                val loss = mapOf(root["query_history"])
                snap.historyLoss = CompanionClient.number(loss["queue_dropped_since_start"]) +
                    CompanionClient.number(loss["write_failed_since_start"])
                snap.uniqueDomains = CompanionClient.number(queries["unique_domains"])
                snap.forwarded = CompanionClient.number(queries["forwarded"])
                snap.cached = CompanionClient.number(queries["cached"])
                snap.errors = CompanionClient.number(queries["errors"])
                snap.rate = CompanionClient.decimal(queries["percent_blocked"])

                val gravity = mapOf(root["gravity"])
                snap.gravityDomains = CompanionClient.number(gravity["domains_being_blocked"])
                snap.lastUpdate = CompanionClient.number(gravity["last_update_ms"])
                if (snap.lastUpdate <= 0) {
                    val seconds = CompanionClient.number(gravity["last_update"])
                    if (seconds > 0) snap.lastUpdate = seconds * 1000L
                }

                val clients = mapOf(root["clients"])
                snap.clients = minOf(
                    Int.MAX_VALUE.toLong(),
                    CompanionClient.number(clients["active"]),
                ).toInt()

                snap.blocking = CompanionClient.bool(root["blocking"], true)
                snap.scheduleEnabled = CompanionClient.bool(root["schedule_enabled"], false)
                snap.scheduleActive = CompanionClient.bool(root["schedule_active"], true)
                snap.blockingTimer = CompanionClient.number(root["blocking_timer"])
                snap.scheduleLabel = CompanionClient.text(root["schedule_label"])

                val categories = mapOf(root["categories"])
                for ((key, value) in categories) {
                    snap.categories[key] = CompanionClient.number(value)
                }
                return snap
            }
        }
    }

    /** One history bucket from /api/stats/history. */
    class Point(
        @JvmField val time: Long,
        @JvmField val queries: Long,
        @JvmField val blocked: Long,
    )

    /** One ranked row (top domain, client, type or upstream). */
    class Top(
        @JvmField val key: String,
        @JvmField val count: Long,
    )

    /** One row of the remote query log. */
    class Query {
        @JvmField var id: Long = 0
        @JvmField var at: Long = 0
        @JvmField var client: String = ""
        @JvmField var clientName: String = ""
        @JvmField var domain: String = ""
        @JvmField var type: String = ""
        @JvmField var status: String = ""
        @JvmField var upstream: String = ""
        @JvmField var rule: String = ""
        @JvmField var category: String = ""
        @JvmField var blocked: Boolean = false
        @JvmField var ms: Double = 0.0
    }

    /** One remote blocklist source with its health. */
    class Source {
        @JvmField var id: Int = 0
        @JvmField var address: String = ""
        @JvmField var enabled: Boolean = true
        @JvmField var count: Long = 0
        @JvmField var ok: Boolean = false
        @JvmField var checked: Boolean = false
        @JvmField var progress: String = ""
        @JvmField var error: String = ""
    }

    /** One allow or block rule on the remote system. */
    class Rule(
        @JvmField var domain: String,
        @JvmField var allow: Boolean,
        @JvmField var kind: String,
    )

    /** Host summary from /api/info/host. */
    class Host {
        @JvmField var hostname: String = ""
        @JvmField var ip: String = ""
        @JvmField var version: String = ""
        @JvmField var webPort: Int = 0
        @JvmField var dnsPort: Int = 0
        @JvmField var dnsRunning: Boolean = false
        @JvmField var dnsNote: String = ""
        @JvmField var upstream: String = ""
        @JvmField var upstreamWarning: String = ""
        @JvmField var blockedResponse: String = ""
        @JvmField var login: String = ""
        @JvmField var safeSearch: Boolean = false
    }

    /** Everything the remote web dashboard shows, in one snapshot. */
    class Dashboard {
        @JvmField val history: MutableList<Point> = ArrayList()
        @JvmField val topBlocked: MutableList<Top> = ArrayList()
        @JvmField val topAllowed: MutableList<Top> = ArrayList()
        @JvmField val blockedCategories: MutableList<Top> = ArrayList()
        @JvmField val topClients: MutableList<Top> = ArrayList()
        @JvmField val types: MutableList<Top> = ArrayList()
        @JvmField val upstreams: MutableList<Top> = ArrayList()
        @JvmField val sources: MutableList<Source> = ArrayList()
        @JvmField val allowed: MutableList<Rule> = ArrayList()
        @JvmField val blocked: MutableList<Rule> = ArrayList()
        @JvmField val categories: MutableMap<String, Boolean> = LinkedHashMap()
        @JvmField val levels: MutableMap<String, String> = LinkedHashMap()
        @JvmField var host: Host = Host()
        @JvmField var range: String = "24h"
        @JvmField var listsUpdating: Boolean = false

        fun isEmpty(): Boolean =
            history.isEmpty() && sources.isEmpty() &&
                categories.isEmpty() && host.hostname.isEmpty()
    }

    private val server: String = (serverIn ?: "").trim()
    private val username: String = usernameIn ?: ""
    private val password: String = passwordIn ?: ""
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    @Volatile
    private var baseValue = ""

    @Volatile
    private var sid = ""

    @Volatile
    private var connectedState = false

    @Volatile
    private var lastErrorText = ""

    @Volatile
    private var versionValue = ""

    @Volatile
    private var nameValue = ""

    fun display(): String {
        var value = baseValue
        if (value.isEmpty()) {
            value = try {
                base(server, port)
            } catch (e: Exception) {
                server
            }
        }
        return value.replaceFirst(Regex("^https?://"), "")
    }

    fun version(): String = versionValue

    fun name(): String = nameValue

    fun connected(): Boolean = connectedState

    fun lastError(): String = lastErrorText

    fun dashboardUrl(): String {
        return try {
            val root = if (baseValue.isEmpty()) base(server, port) else baseValue
            "$root/admin/"
        } catch (e: Exception) {
            ""
        }
    }

    /** Resolves the configured address and signs in when the server asks for it. */
    @Synchronized
    @Throws(IOException::class)
    fun connect() {
        val root = base(server, port)
        baseValue = root
        sid = ""
        connectedState = false
        lastErrorText = ""
        try {
            val probe = request("GET", "/api/auth", null)
            val auth = Json.parseObject(probe.body())
            val session = mapOf(auth["session"])
            val valid = bool(session["valid"], false)
            val passwordRequired = bool(session["password_required"], false)

            if (!valid && (passwordRequired || probe.statusCode() == 401)) {
                val body = Json.Obj()
                    .put("username", username)
                    .put("password", password)
                    .toString()
                val login = request("POST", "/api/auth", body)
                if (login.statusCode() == 429) {
                    throw AuthException(
                        message(
                            login.body(),
                            "Too many login attempts. Wait a minute and try again.",
                        ),
                    )
                }
                if (login.statusCode() != 200) {
                    throw AuthException(
                        message(login.body(), "Username or password incorrect."),
                    )
                }
                val loginRoot = Json.parseObject(login.body())
                val loginSession = mapOf(loginRoot["session"])
                val value = text(loginSession["sid"])
                if (value.isEmpty()) {
                    throw AuthException("The server did not return a session.")
                }
                sid = value
            } else if (!valid) {
                throw AuthException("The server requires a login.")
            }

            readVersion()
            connectedState = true
            lastErrorText = ""
        } catch (e: AuthException) {
            lastErrorText = e.message ?: ""
            throw e
        } catch (e: IOException) {
            lastErrorText = e.message ?: ""
            throw e
        }
    }

    /** Reads the summary and re-authenticates once if the session expired. */
    @Throws(IOException::class)
    fun snapshot(): Snapshot {
        val root = getObject("/api/stats/summary")
        val snap = Snapshot.from(root)
        snap.version = versionValue
        snap.name = nameValue
        return snap
    }

    @Throws(IOException::class)
    fun setBlocking(blocking: Boolean, timerSeconds: Int): Boolean {
        val body = Json.Obj()
            .put("blocking", blocking)
            .put("timer", maxOf(0, timerSeconds))
            .toString()
        val root = sendObject("POST", "/api/dns/blocking", body)
        return bool(root["blocking"], blocking)
    }

    @Throws(IOException::class)
    fun flushCache() {
        sendObject("POST", "/api/action/flush", "{}")
    }

    @Throws(IOException::class)
    fun updateGravity() {
        sendObject("POST", "/api/action/gravity", "{}")
    }

    // ------------------------------------------------------- dashboard mirror

    private fun interface Fetch<T> {
        @Throws(IOException::class)
        fun load(): T
    }

    /** Runs one dashboard section, keeping the rest alive if it fails. */
    @Throws(IOException::class)
    private fun <T> section(fetch: Fetch<T>, fallback: T, first: Array<IOException?>): T {
        return try {
            fetch.load()
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            if (first[0] == null) first[0] = e
            fallback
        }
    }

    /** Reads everything the remote web dashboard shows, section by section. */
    @Throws(IOException::class
    )
    fun dashboard(): Dashboard = dashboard("24h")

    @Throws(IOException::class)
    fun dashboard(range: String): Dashboard {
        val dash = Dashboard()
        dash.range = range
        val first = arrayOfNulls<IOException>(1)
        section(Fetch {
            readHistory(dash)
            true
        }, false, first)
        dash.topBlocked.addAll(
            section(Fetch { topDomains(true, 8) }, ArrayList<Top>(), first),
        )
        dash.topAllowed.addAll(
            section(Fetch { topDomains(false, 8) }, ArrayList<Top>(), first),
        )
        dash.topClients.addAll(
            section(Fetch { topClients(6) }, ArrayList<Top>(), first),
        )
        dash.types.addAll(section(Fetch { queryTypes() }, ArrayList<Top>(), first))
        dash.upstreams.addAll(section(Fetch { upstreams() }, ArrayList<Top>(), first))
        dash.sources.addAll(
            section(Fetch { sources(dash) }, ArrayList<Source>(), first),
        )
        dash.allowed.addAll(
            section(Fetch { rules(true) }, ArrayList<Rule>(), first),
        )
        dash.blocked.addAll(
            section(Fetch { rules(false) }, ArrayList<Rule>(), first),
        )
        try {
            readCategories(dash)
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            if (first[0] == null) first[0] = e
        }
        dash.host = section(Fetch { host() }, Host(), first)
        val error = first[0]
        if (error != null && dash.isEmpty()) throw error
        return dash
    }

    @Throws(IOException::class)
    fun history(): MutableList<Point> {
        val dash = Dashboard()
        readHistory(dash)
        return dash.history
    }

    @Throws(IOException::class)
    private fun readHistory(dash: Dashboard) {
        val root = getObject("/api/stats/history?from=-86400&range=${dash.range}")
        for (item in listValue(root["points"])) {
            val p = mapOf(item)
            dash.history.add(
                Point(
                    number(p["time"]) * 1000L,
                    number(p["queries"]), number(p["blocked"]),
                ),
            )
        }
        for (item in listValue(root["categories"])) {
            val row = mapOf(item)
            dash.blockedCategories.add(
                Top(text(row["category"]), number(row["count"])),
            )
        }
    }

    @Throws(IOException::class)
    fun topDomains(blockedOnly: Boolean, count: Int): MutableList<Top> {
        val root = getObject(
            "/api/stats/top_domains?blocked=$blockedOnly&count=${maxOf(1, count)}",
        )
        val out = ArrayList<Top>()
        for (item in listValue(root["domains"])) {
            val d = mapOf(item)
            out.add(Top(text(d["domain"]), number(d["count"])))
        }
        return out
    }

    @Throws(IOException::class)
    fun topClients(count: Int): MutableList<Top> {
        val root = getObject("/api/stats/top_clients?count=${maxOf(1, count)}")
        val out = ArrayList<Top>()
        for (item in listValue(root["clients"])) {
            val c = mapOf(item)
            val name = text(c["name"])
            val ip = text(c["ip"])
            out.add(
                Top(
                    if (name.isEmpty() || name == ip) ip else "$name · $ip",
                    number(c["count"]),
                ),
            )
        }
        return out
    }

    @Throws(IOException::class
    )
    fun queryTypes(): MutableList<Top> {
        val root = getObject("/api/stats/query_types")
        val out = ArrayList<Top>()
        for (item in listValue(root["types"])) {
            val t = mapOf(item)
            out.add(Top(text(t["type"]), number(t["count"])))
        }
        return out
    }

    @Throws(IOException::class
    )
    fun upstreams(): MutableList<Top> {
        val root = getObject("/api/stats/upstreams")
        val out = ArrayList<Top>()
        for (item in listValue(root["upstreams"])) {
            val u = mapOf(item)
            out.add(Top(text(u["upstream"]), number(u["count"])))
        }
        return out
    }

    @Throws(IOException::class
    )
    fun queries(limit: Int): MutableList<Query> = queries(0, limit, 0, "")

    @Throws(IOException::class)
    fun queries(start: Int, limit: Int, filter: Int, search: String?): MutableList<Query> {
        val root = getObject(
            "/api/queries?length=${maxOf(1, limit)}&start=${maxOf(0, start)}" +
                queryFilter(filter, search ?: ""),
        )
        val out = ArrayList<Query>()
        for (item in listValue(root["queries"])) {
            val q = mapOf(item)
            val row = Query()
            row.id = number(q["id"])
            row.at = Math.round(decimal(q["time"]) * 1000.0)
            row.domain = text(q["domain"])
            row.type = text(q["type"])
            row.status = text(q["status"])
            row.blocked = bool(q["blocked"], false)
            row.upstream = text(q["upstream"])
            row.rule = text(q["rule"])
            row.category = text(q["category"])
            val client = mapOf(q["client"])
            row.client = text(client["ip"])
            row.clientName = text(client["name"])
            val reply = mapOf(q["reply"])
            row.ms = decimal(reply["time"]) * 1000.0
            out.add(row)
        }
        return out
    }

    @Throws(IOException::class
    )
    fun exportQueries(json: Boolean, filter: Int, search: String?): String {
        val path = "/api/queries/export?format=" + (if (json) "json" else "csv") +
            queryFilter(filter, search ?: "")
        var response = request("GET", path, null)
        if (response.statusCode() == 401) {
            connect()
            response = request("GET", path, null)
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw IOException(
                "Query export failed (HTTP ${response.statusCode()}).",
            )
        }
        return response.body() ?: ""
    }

    @Throws(IOException::class
    )
    fun sources(): MutableList<Source> = sources(Dashboard())

    @Throws(IOException::class
    )
    private fun sources(dash: Dashboard): MutableList<Source> {
        val root = getObject("/api/lists")
        val out = ArrayList<Source>()
        for (item in listValue(root["lists"])) {
            val l = mapOf(item)
            val source = Source()
            source.id = number(l["id"]).toInt()
            source.address = text(l["address"])
            source.enabled = bool(l["enabled"], true)
            out.add(source)
        }
        val byAddress = HashMap<String, Source>()
        for (source in out) byAddress[source.address] = source
        try {
            val health = getObject("/api/lists/health")
            val progress = mapOf(health["progress"])
            dash.listsUpdating = bool(health["updating"], false)
            if (dash.listsUpdating) {
                for (source in out) source.progress = text(progress[source.address])
            }
            for (item in listValue(health["lists"])) {
                val h = mapOf(item)
                val source = byAddress[text(h["address"])] ?: continue
                source.checked = true
                source.count = number(h["count"])
                source.ok = bool(h["ok"], true)
                source.error = text(h["error"])
            }
        } catch (e: AuthException) {
            throw e
        } catch (ignored: IOException) {
            // Counts are a bonus; the list itself is still usable.
        }
        return out
    }

    @Throws(IOException::class
    )
    fun rules(allow: Boolean): MutableList<Rule> {
        val out = ArrayList<Rule>()
        for (kind in arrayOf("exact", "wildcard", "regex")) {
            val root = getObject(
                "/api/domains/" + (if (allow) "allow" else "deny") + "/" + kind,
            )
            for (item in listValue(root["domains"])) {
                val d = mapOf(item)
                val domain = text(d["domain"])
                if (domain.isNotEmpty()) out.add(Rule(domain, allow, kind))
            }
        }
        return out
    }

    @Throws(IOException::class
    )
    private fun readCategories(dash: Dashboard) {
        val root = getObject("/api/settings/categories")
        for ((key, value) in root) {
            if (value is Boolean) {
                dash.categories[key] = value
            }
        }
        for ((key, value) in mapOf(root["category_levels"])) {
            dash.levels[key] = text(value)
        }
    }

    @Throws(IOException::class
    )
    fun host(): Host {
        val h = mapOf(getObject("/api/info/host")["host"])
        val host = Host()
        host.hostname = text(h["hostname"])
        host.ip = text(h["ip"])
        host.version = text(h["version"])
        host.webPort = number(h["web_port"]).toInt()
        host.dnsPort = number(h["lan_dns_port"]).toInt()
        host.dnsRunning = bool(h["lan_dns_running"], false)
        host.dnsNote = text(h["lan_dns_error"])
        if (host.dnsNote.isEmpty()) host.dnsNote = text(h["lan_dns_note"])
        host.upstream = text(h["upstream"])
        host.upstreamWarning = text(h["upstream_warning"])
        host.blockedResponse = text(h["blocked_response"])
        host.login = when {
            bool(h["web_username"], false) -> "User + password"
            bool(h["web_password"], false) -> "Password only"
            else -> "Not set"
        }
        host.safeSearch = bool(h["safe_search"], false)
        return host
    }

    // ------------------------------------------------------ remote mutations

    @Throws(IOException::class
    )
    fun addRule(allow: Boolean, kind: String?, domain: String) {
        sendObject(
            "POST", domainPath(allow, kind),
            Json.Obj().put("domain", domain).toString(),
        )
    }

    @Throws(IOException::class
    )
    fun removeRule(allow: Boolean, kind: String?, domain: String) {
        sendObject(
            "DELETE",
            domainPath(allow, kind) + "?domain=" +
                java.net.URLEncoder.encode(domain, StandardCharsets.UTF_8),
            null,
        )
    }

    @Throws(IOException::class
    )
    fun addList(address: String) {
        sendObject(
            "POST", "/api/lists",
            Json.Obj().put("address", address).toString(),
        )
    }

    @Throws(IOException::class
    )
    fun removeList(id: Int) {
        sendObject("DELETE", "/api/lists/$id", null)
    }

    @Throws(IOException::class
    )
    fun setCategory(key: String, enabled: Boolean) {
        sendObject(
            "POST", "/api/settings/categories",
            Json.Obj().put(key, enabled).toString(),
        )
    }

    @Throws(IOException::class
    )
    fun setCategoryLevel(key: String, level: String?) {
        sendObject(
            "POST", "/api/settings/categories",
            Json.Obj().put(key, level).toString(),
        )
    }

    private fun readVersion() {
        try {
            val root = getObject("/api/info/version")
            versionValue = text(root["version"])
            nameValue = text(root["name"])
        } catch (ignored: Exception) {
            versionValue = ""
            nameValue = ""
        }
    }

    @Throws(IOException::class
    )
    private fun getObject(path: String): MutableMap<String, Any?> {
        var response = request("GET", path, null)
        if (response.statusCode() == 401) {
            connect()
            response = request("GET", path, null)
        }
        if (response.statusCode() != 200) {
            throw IOException(
                message(
                    response.body(),
                    "The dashboard returned HTTP ${response.statusCode()}.",
                ),
            )
        }
        return Json.parseObject(response.body())
    }

    @Throws(IOException::class
    )
    private fun sendObject(method: String, path: String, body: String?): MutableMap<String, Any?> {
        var response = request(method, path, body)
        if (response.statusCode() == 401) {
            connect()
            response = request(method, path, body)
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw IOException(
                message(
                    response.body(),
                    "The dashboard returned HTTP ${response.statusCode()}.",
                ),
            )
        }
        return Json.parseObject(response.body())
    }

    @Throws(IOException::class
    )
    private fun request(method: String, path: String, body: String?): HttpResponse<String> {
        var root = baseValue
        if (root.isEmpty()) root = base(server, port)
        try {
            val builder = HttpRequest.newBuilder()
                .uri(URI.create(root + path))
                .timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json")
            if (sid.isNotEmpty()) builder.header("X-FTL-SID", sid)
            if (body == null) {
                builder.method(method, HttpRequest.BodyPublishers.noBody())
            } else {
                builder.header("Content-Type", "application/json")
                    .method(
                        method,
                        HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8),
                    )
            }
            return http.send(
                builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
            )
        } catch (e: ConnectException) {
            throw IOException(
                "Cannot reach ${display()}. Is Hole Shield running on that address?", e,
            )
        } catch (e: java.net.http.HttpTimeoutException) {
            throw IOException("${display()} did not answer in time.", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("The connection was interrupted.", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("That server address is not valid.", e)
        }
    }

    companion object {
        /** Accepts host, host:port, or a full http(s) URL. */
        @JvmStatic
        @Throws(IOException::class)
        fun base(server: String?, port: Int): String {
            var text = (server ?: "").trim()
            if (text.isEmpty()) {
                throw IOException("Enter the address of the Hole Shield system.")
            }
            if (!text.matches(Regex("^[A-Za-z][A-Za-z0-9+.-]*://.*"))) {
                text = "http://$text"
            }
            val uri: URI = try {
                URI.create(text)
            } catch (e: Exception) {
                throw IOException("That server address is not valid.")
            }
            val scheme = uri.scheme
            var authority = uri.rawAuthority
            if (scheme == null || authority.isNullOrEmpty()) {
                throw IOException("That server address is not valid.")
            }
            if (uri.port < 0 && port > 0) {
                authority = "$authority:$port"
            }
            return scheme.lowercase(Locale.US) + "://" + authority
        }

        private fun queryFilter(filter: Int, search: String?): String {
            val blockedPart = when (filter) {
                1 -> "&blocked=true"
                2 -> "&blocked=false"
                else -> ""
            }
            val searchPart = if (search.isNullOrEmpty()) {
                ""
            } else {
                "&search=" + java.net.URLEncoder.encode(
                    search, StandardCharsets.UTF_8,
                )
            }
            return blockedPart + searchPart
        }

        private fun domainPath(allow: Boolean, kind: String?): String {
            var value = (kind ?: "exact").lowercase(Locale.US)
            if (value != "wildcard" && value != "regex") value = "exact"
            return "/api/domains/" + (if (allow) "allow" else "deny") + "/" + value
        }

        private fun message(body: String?, fallback: String): String {
            val root = Json.parseObject(body)
            val session = mapOf(root["session"])
            var message = text(session["message"])
            if (message.isEmpty()) message = text(root["message"])
            if (message.isEmpty()) message = text(root["error"])
            return if (message.isEmpty()) fallback else message
        }

        @Suppress("UNCHECKED_CAST")
        private fun mapOf(value: Any?): MutableMap<String, Any?> {
            return value as? MutableMap<String, Any?> ?: HashMap()
        }

        @Suppress("UNCHECKED_CAST")
        private fun listValue(value: Any?): MutableList<Any?> {
            return value as? MutableList<Any?> ?: ArrayList()
        }

        private fun text(value: Any?): String = value?.toString() ?: ""

        private fun number(value: Any?): Long {
            return when (value) {
                is Number -> value.toLong()
                is String -> try {
                    value.trim().toLong()
                } catch (ignored: Exception) {
                    0L
                }
                else -> 0L
            }
        }

        private fun decimal(value: Any?): Double {
            return when (value) {
                is Number -> value.toDouble()
                is String -> try {
                    value.trim().toDouble()
                } catch (ignored: Exception) {
                    0.0
                }
                else -> 0.0
            }
        }

        private fun bool(value: Any?, fallback: Boolean): Boolean {
            return when (value) {
                is Boolean -> value
                is String -> {
                    val text = value.trim()
                    when {
                        text.equals("true", ignoreCase = true) || text == "1" -> true
                        text.equals("false", ignoreCase = true) || text == "0" -> false
                        else -> fallback
                    }
                }
                is Number -> value.toLong() != 0L
                else -> fallback
            }
        }
    }
}
