package com.dino.holeshield

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Embedded HTTP server: serves the dashboard and a useful subset of the
 * v5/v6-compatible APIs. No third-party HTTP or JSON libraries are used beyond
 * Android's built-in org.json.
 */
class WebServer(contextIn: Context, private val serverPort: Int, private val host: Host?) {

    interface Host {
        fun flushCache()
        fun lanIp(): String
        fun lanRunning(): Boolean
        fun lanError(): String
        fun blockingChanged() {}
        fun settingsChanged() {}
    }

    private class Session(
        val until: Long,
        val credentials: String,
    )

    private class Request {
        var method = "GET"
        var path = "/"
        var query = ""
        var body = ""
        val headers: MutableMap<String, String> = HashMap()
        val params: MutableMap<String, String> = HashMap()

        fun header(name: String): String? = headers[name]
        fun param(name: String): String? = params[name]
        fun param(name: String, fallback: String): String = params[name] ?: fallback
        fun has(name: String): Boolean = params.containsKey(name)
    }

    companion object {
        private const val TAG = "HoleShield"
        private const val MAX_BODY = 1024 * 1024
        private const val SESSION_MS = 24 * 60 * 60 * 1000L

        /** Sessions are invalidated when the web login changes or on logout-all. */
        private fun credentialKey(p: Prefs): String =
            p.webUsername + "\n" + p.webPasswordHash + "\n" + p.webSessionEpoch

        private fun cookie(r: Request, name: String): String {
            val raw = r.header("cookie") ?: return ""
            for (part in raw.split(";")) {
                val s = part.trim()
                val eq = s.indexOf('=')
                if (eq > 0 && s.substring(0, eq) == name) {
                    return s.substring(eq + 1)
                }
            }
            return ""
        }

        @Throws(IOException::class)
        private fun readRequest(input: InputStream): Request? {
            val firstLine = readLine(input)
            if (firstLine.isNullOrEmpty()) return null
            val parts = firstLine.split(" ")
            if (parts.size < 2) return null
            val r = Request()
            r.method = parts[0].uppercase(Locale.US)
            val target = parts[1]
            val q = target.indexOf('?')
            if (q >= 0) {
                r.path = decode(target.substring(0, q), false)
                r.query = target.substring(q + 1)
            } else {
                r.path = decode(target, false)
            }
            parseParams(r.query, r.params)
            var header = readLine(input)
            var count = 0
            while (header != null && header.isNotEmpty()) {
                if (++count > 100) throw IOException("too many headers")
                val colon = header.indexOf(':')
                if (colon > 0) {
                    val key = header.substring(0, colon).trim().lowercase(Locale.US)
                    val value = header.substring(colon + 1).trim()
                    r.headers[key] = value
                }
                header = readLine(input)
            }
            var len = 0
            try {
                len = Integer.parseInt(r.header("content-length") ?: "0")
            } catch (ignored: Exception) {
            }
            if (len < 0 || len > MAX_BODY) throw IOException("body too large")
            if (len > 0) {
                val body = ByteArray(len)
                var off = 0
                while (off < len) {
                    val n = input.read(body, off, len - off)
                    if (n < 0) break
                    off += n
                }
                r.body = String(body, 0, off, StandardCharsets.UTF_8)
            }
            return r
        }

        @Throws(IOException::class)
        private fun readLine(input: InputStream): String? {
            val b = ByteArrayOutputStream()
            var any = false
            var c = input.read()
            while (c >= 0) {
                any = true
                if (c == '\n'.code) break
                if (c != '\r'.code) b.write(c)
                if (b.size() > 16384) throw IOException("line too long")
                c = input.read()
            }
            if (!any && b.size() == 0) return null
            return String(b.toByteArray(), StandardCharsets.ISO_8859_1)
        }

        private fun parseParams(query: String?, into: MutableMap<String, String>) {
            if (query.isNullOrEmpty()) return
            for (pair in query.split("&")) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val k = if (eq < 0) pair else pair.substring(0, eq)
                val v = if (eq < 0) "" else pair.substring(eq + 1)
                into[decode(k, true)] = decode(v, true)
            }
        }

        private fun decode(sender: String?, plusAsSpace: Boolean): String {
            if (sender == null) return ""
            if (!sender.contains('%') && (!plusAsSpace || !sender.contains('+'))) {
                return sender
            }
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < sender.length) {
                val c = sender[i]
                if (c == '%' && i + 2 < sender.length) {
                    val hi = Character.digit(sender[i + 1], 16)
                    val lo = Character.digit(sender[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi shl 4) or lo)
                        i += 2
                    } else {
                        writeUtf8(out, c, plusAsSpace)
                    }
                } else {
                    writeUtf8(out, c, plusAsSpace)
                }
                i++
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }

        private fun writeUtf8(out: ByteArrayOutputStream, c: Char, plusAsSpace: Boolean) {
            if (plusAsSpace && c == '+') {
                out.write(' '.code)
            } else {
                val bytes = c.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(bytes, 0, bytes.size)
            }
        }

        @Throws(IOException::class)
        private fun sendJson(out: OutputStream, code: Int, body: String) {
            send(
                out, code, "application/json; charset=utf-8",
                body.toByteArray(StandardCharsets.UTF_8),
            )
        }

        @Throws(IOException::class)
        private fun sendJsonWithCookie(
            out: OutputStream,
            code: Int,
            body: String,
            setCookie: String,
        ) {
            send(
                out, code, "application/json; charset=utf-8",
                body.toByteArray(StandardCharsets.UTF_8), setCookie, null,
            )
        }

        @Throws(IOException::class)
        private fun sendDownload(
            out: OutputStream,
            type: String,
            filename: String,
            body: ByteArray,
        ) {
            send(
                out, 200, type, body, null,
                "Content-Disposition: attachment; filename=\"$filename\"\r\n",
            )
        }

        @Throws(IOException::class)
        private fun sendHtml(out: OutputStream, code: Int, body: String) {
            send(
                out, code, "text/html; charset=utf-8",
                body.toByteArray(StandardCharsets.UTF_8),
            )
        }

        @Throws(IOException::class)
        private fun sendText(out: OutputStream, code: Int, body: String) {
            send(
                out, code, "text/plain; charset=utf-8",
                body.toByteArray(StandardCharsets.UTF_8),
            )
        }

        @Throws(IOException::class)
        private fun sendEmpty(out: OutputStream, code: Int) {
            send(out, code, "text/plain; charset=utf-8", ByteArray(0))
        }

        @Throws(IOException::class)
        private fun send(out: OutputStream, code: Int, type: String, body: ByteArray) {
            send(out, code, type, body, null, null)
        }

        @Throws(IOException::class)
        private fun send(
            out: OutputStream,
            code: Int,
            type: String,
            body: ByteArray,
            setCookie: String?,
            extraHeaders: String?,
        ) {
            val head = StringBuilder()
            head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
                .append("Content-Type: ").append(type).append("\r\n")
                .append("Content-Length: ").append(body.size).append("\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("Connection: close\r\n")
                .append("Access-Control-Allow-Origin: *\r\n")
                .append("Access-Control-Allow-Headers: Content-Type, X-FTL-SID\r\n")
                .append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n")
                .append("X-Content-Type-Options: nosniff\r\n")
            if (setCookie != null) head.append("Set-Cookie: ").append(setCookie).append("\r\n")
            if (extraHeaders != null) head.append(extraHeaders)
            head.append("\r\n")
            out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            out.write(body)
            out.flush()
        }

        @Throws(IOException::class)
        private fun redirect(out: OutputStream, to: String) {
            val head = "HTTP/1.1 302 Found\r\nLocation: $to\r\n" +
                "Content-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
            out.flush()
        }

        private fun reason(code: Int): String = when (code) {
            200 -> "OK"
            201 -> "Created"
            202 -> "Accepted"
            204 -> "No Content"
            302 -> "Found"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            409 -> "Conflict"
            500 -> "Internal Server Error"
            else -> "OK"
        }

        private fun listUrls(text: String?): MutableList<String> {
            val out = ArrayList<String>()
            if (text == null) return out
            for (line in text.split("\n")) {
                val s = line.trim()
                if (s.isNotEmpty() && !s.startsWith("#")) out.add(s)
            }
            return out
        }

        private fun joinLines(lines: List<String>): String {
            val b = StringBuilder()
            for (s in lines) {
                if (b.isNotEmpty()) b.append('\n')
                b.append(s)
            }
            return b.toString()
        }

        private fun parseInt(s: String?, fallback: Int): Int {
            return try {
                s!!.trim().toInt()
            } catch (e: Exception) {
                fallback
            }
        }

        private fun clamp(v: Int, lo: Int, hi: Int): Int = maxOf(lo, minOf(hi, v))

        private fun message(e: Exception): String =
            e.message ?: e.javaClass.simpleName

        private fun kindName(kind: Int): String = when (kind) {
            Blocklist.WILDCARD -> "wildcard"
            Blocklist.REGEX -> "regex"
            else -> "exact"
        }

        private fun csvCell(value: String?): String {
            val s = value ?: ""
            if (s.contains(',') || s.contains('"') || s.contains('\n')) {
                return "\"" + s.replace("\"", "\"\"") + "\""
            }
            return s
        }
    }

    private val context: Context = contextIn.applicationContext
    private val sessions = ConcurrentHashMap<String, Session>()

    @Volatile
    private var isRunning = false

    @Volatile
    private var lastErrorText = ""

    @Volatile
    private var dashboard: String? = null

    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ThreadPoolExecutor? = null

    private var loginFailures = 0

    @Volatile
    private var loginLockedUntil: Long = 0

    fun start(): Boolean {
        if (isRunning) return true
        val listenPort = serverPort
        if (listenPort < 1 || listenPort > 65535) {
            lastErrorText = "Invalid web port"
            return false
        }
        try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", listenPort))
            socket.soTimeout = 1000
            server = socket
        } catch (e: Exception) {
            lastErrorText = "Port $listenPort: ${message(e)}"
            closeQuietly()
            return false
        }
        pool = ThreadPoolExecutor(
            4, 8, 30L, TimeUnit.SECONDS,
            ArrayBlockingQueue(64),
            ThreadPoolExecutor.DiscardPolicy(),
        )
        isRunning = true
        acceptThread = Thread({ acceptLoop() }, "web-accept")
        acceptThread?.isDaemon = true
        acceptThread?.start()
        Log.i(TAG, "dashboard listening on 0.0.0.0:$listenPort")
        return true
    }

    private fun acceptLoop() {
        while (isRunning) {
            try {
                val listener = server ?: continue
                val socket = listener.accept()
                pool?.execute { serve(socket) }
            } catch (e: Exception) {
                if (!isRunning) return
            }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 15000
            val input = BufferedInputStream(socket.inputStream)
            val out = socket.outputStream
            val req = readRequest(input)
            if (req == null) {
                sendText(out, 400, "Bad request")
                return
            }
            route(req, out)
        } catch (e: Exception) {
            // Clients close connections all the time; only log real failures.
            if (isRunning) Log.d(TAG, "web request failed: ${message(e)}")
        } finally {
            try {
                socket.close()
            } catch (ignored: Exception) {
            }
        }
    }

    @Throws(Exception::class)
    private fun route(r: Request, out: OutputStream) {
        if (r.method == "OPTIONS") {
            sendEmpty(out, 204)
            return
        }
        val path = r.path
        if (path == "/") {
            redirect(out, "/admin/")
            return
        }
        if (path == "/admin") {
            redirect(out, "/admin/")
            return
        }
        if (path == "/admin/" || path == "/admin/index.html") {
            sendHtml(out, 200, dashboard())
            return
        }
        if (path == "/favicon.ico") {
            sendEmpty(out, 204)
            return
        }
        val p = Prefs.load(context)
        if (path == "/admin/api.php") {
            if (!v5Authorized(r, p)) {
                sendJson(out, 401, "{\"status\":\"unauthorized\"}")
                return
            }
            handleV5(r, out, p)
            return
        }
        if (path.startsWith("/api/")) {
            if (path != "/api/auth" && path != "/api/health" && !authorized(r, p)) {
                sendJson(
                    out, 401,
                    "{\"session\":{\"valid\":false,\"message\":\"authentication required\"}}",
                )
                return
            }
            handleApi(r, out, p)
            return
        }
        sendText(out, 404, "Not found")
    }

    // ------------------------------------------------------------------ API v6

    @Throws(Exception::class)
    private fun handleApi(r: Request, out: OutputStream, p: Prefs) {
        val rest = r.path.substring(5)
        val seg = rest.split("/")
        val get = r.method

        if (rest == "auth/logout") {
            if (r.method != "POST") {
                sendJson(out, 405, "{\"error\":\"POST required\"}")
                return
            }
            var sid = r.header("x-ftl-sid")
            if (sid.isNullOrEmpty()) sid = r.param("sid", "")
            if (sid.isNullOrEmpty()) sid = cookie(r, "sid")
            val all = r.param("all", "") == "1" ||
                r.param("all", "").equals("true", ignoreCase = true)
            if (all) {
                sessions.clear()
                p.logoutAllWebSessions()
                p.save(context)
            } else if (!sid.isNullOrEmpty()) {
                sessions.remove(sid)
            }
            sendJsonWithCookie(
                out, 200,
                "{\"loggedOut\":true,\"all\":$all}",
                "sid=; Max-Age=0; HttpOnly; SameSite=Strict; Path=/",
            )
            return
        }
        if (rest == "auth") {
            auth(r, out, p)
            return
        }
        if (rest == "health") {
            sendJson(out, 200, "{\"status\":\"ok\"}")
            return
        }
        if (rest == "stats/history") {
            sendJson(out, 200, history(r).toString())
            return
        }
        if (rest == "settings/categories") {
            categories(r, out, p)
            return
        }
        if (rest == "lists/health") {
            val arr = JSONArray()
            for (h in Blocklist.parseHealth(p.listHealth)) {
                val o = JSONObject()
                o.put("address", h.url)
                o.put("ok", h.ok)
                o.put("count", h.count)
                o.put("error", h.error)
                o.put("at", h.at)
                arr.put(o)
            }
            val root = JSONObject()
            root.put("lists", arr)
            root.put("updating", Blocklist.isUpdating())
            val progress = JSONObject()
            for ((key, value) in Blocklist.fetchProgress()) {
                progress.put(key, value.name)
            }
            root.put("progress", progress)
            sendJson(out, 200, root.toString())
            return
        }
        if (rest == "queries/export") {
            exportQueries(r, out)
            return
        }
        if (rest == "stats/summary") {
            sendJson(out, 200, summary(p).toString())
            return
        }
        if (rest == "stats/top_domains") {
            sendJson(out, 200, topDomains(r).toString())
            return
        }
        if (rest == "stats/top_clients") {
            sendJson(out, 200, topClients(r).toString())
            return
        }
        if (rest == "stats/query_types") {
            sendJson(out, 200, queryTypes().toString())
            return
        }
        if (rest == "stats/upstreams") {
            sendJson(out, 200, upstreams().toString())
            return
        }
        if (rest == "queries") {
            sendJson(out, 200, queries(r).toString())
            return
        }
        if (rest == "dns/blocking") {
            if (get == "POST") {
                sendJson(out, 200, setBlocking(r, out, p).toString())
            } else {
                val o = JSONObject()
                o.put("blocking", p.blockingActive())
                val left = p.blockingRemainingSeconds()
                o.put("timer", if (left < 0) JSONObject.NULL else left)
                o.put("took", 0.001)
                sendJson(out, 200, o.toString())
            }
            return
        }
        if (seg.isNotEmpty() && seg[0] == "domains") {
            domains(r, out, seg)
            return
        }
        if (seg.isNotEmpty() && seg[0] == "lists") {
            lists(r, out, seg, p)
            return
        }
        if (rest == "action/flush" || rest == "cache/flush") {
            host?.flushCache()
            sendJson(out, 200, "{\"flushed\":true,\"took\":0.001}")
            return
        }
        if (rest == "action/gravity") {
            if (Blocklist.isUpdating()) {
                sendJson(
                    out, 409,
                    "{\"started\":false,\"message\":\"An update is already running\"}",
                )
            } else {
                Blocklist.updateAsync(context, null)
                sendJson(out, 202, "{\"started\":true}")
            }
            return
        }
        if (rest == "info/host") {
            sendJson(out, 200, info(p).toString())
            return
        }
        if (rest == "info/version") {
            val o = JSONObject()
            o.put("version", Device.versionName(context))
            o.put("name", Device.appName(context))
            o.put("api", "v6-subset")
            sendJson(out, 200, o.toString())
            return
        }
        sendJson(out, 404, "{\"error\":\"unknown endpoint\"}")
    }

    @Throws(Exception::class)
    private fun summary(p: Prefs): JSONObject {
        val root = JSONObject()
        val q = JSONObject()
        val totals = Stats.rollingTotals()
        q.put("total", totals.queries)
        q.put("allowed", totals.allowed)
        q.put("blocked", totals.blocked)
        q.put("percent_blocked", totals.rate())
        q.put("unique_domains", Stats.uniqueDomains())
        q.put("forwarded", totals.forwarded)
        q.put("cached", totals.cached)
        q.put("errors", totals.errors)
        root.put(
            "query_history",
            JSONObject()
                .put("queue_dropped_since_start", QueryDb.queueDrops())
                .put("write_failed_since_start", QueryDb.writeFailures()),
        )

        val gravity = JSONObject()
        gravity.put("domains_being_blocked", Blocklist.activeGravityDomains())
        // The API uses Unix seconds. Keep a millisecond copy for our own
        // dashboard, which formats relative times.
        gravity.put(
            "last_update",
            if (p.lastUpdate > 0) p.lastUpdate / 1000L else JSONObject.NULL,
        )
        if (p.lastUpdate > 0) gravity.put("last_update_ms", p.lastUpdate)

        val clients = JSONObject()
        val clientCount = Stats.clientCount()
        clients.put("active", clientCount)
        clients.put("total", clientCount)

        val categories = JSONObject()
        categories.put("ads", Blocklist.categoryCount("ads"))
        categories.put("trackers", Blocklist.categoryCount("trackers"))
        categories.put("malware", Blocklist.categoryCount("malware"))
        categories.put("adult", Blocklist.categoryCount("adult"))
        categories.put("piracy", Blocklist.categoryCount("piracy"))
        categories.put("gambling", Blocklist.categoryCount("gambling"))
        categories.put("dating", Blocklist.categoryCount("dating"))
        categories.put("social", Blocklist.categoryCount("social"))

        root.put("queries", q)
        root.put("gravity", gravity)
        root.put("categories", categories)
        root.put("clients", clients)
        root.put("blocking", p.blockingActive())
        root.put("blocking_timer", p.blockingRemainingSeconds())
        root.put("schedule_enabled", p.scheduleEnabled)
        root.put("schedule_start", p.scheduleStart)
        root.put("schedule_end", p.scheduleEnd)
        root.put("schedule_active", p.scheduleActiveNow())
        root.put("schedule_label", p.scheduleLabel())
        root.put("safe_search", p.safeSearch)
        root.put("blocked_response", p.blockedResponse)
        val switches = JSONObject()
        switches.put("ads", p.categoryAds)
        switches.put("trackers", p.categoryTrackers)
        switches.put("malware", p.categoryMalware)
        switches.put("adult", p.categoryAdult || p.safeSearch)
        switches.put("piracy", p.categoryPiracy)
        switches.put("gambling", p.categoryGambling)
        switches.put("dating", p.categoryDating)
        switches.put("social", p.categorySocial)
        root.put("category_switches", switches)
        val levels = JSONObject()
        for (key in Blocklists.CATEGORY_KEYS) {
            levels.put(key, p.categoryLevel(key))
        }
        root.put("category_levels", levels)
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun history(r: Request): JSONObject {
        val range = r.param("range", "24h").lowercase(Locale.US)
        val points = JSONArray()
        for (b in Stats.chart(range)) {
            val o = JSONObject()
            o.put("time", b.start / 1000.0)
            o.put("queries", b.queries)
            o.put("blocked", b.blocked)
            points.put(o)
        }
        val categories = JSONArray()
        for (t in Stats.categoryCounts()) {
            val o = JSONObject()
            o.put("category", t.key)
            o.put("count", t.count)
            categories.put(o)
        }
        val root = JSONObject()
        root.put("range", range)
        root.put("points", points)
        root.put("hours", points)
        root.put("categories", categories)
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun categories(r: Request, out: OutputStream, p: Prefs) {
        if (r.method == "POST") {
            val body = bodyJson(r)
            var needUpdate = false
            val keys = arrayOf(
                "ads", "trackers", "malware", "adult",
                "piracy", "gambling", "dating", "social",
            )
            for (key in keys) {
                if (!body.has(key)) continue
                val value = body.opt(key)
                if (value is String) {
                    var level = value.lowercase(Locale.US)
                    if (level == "maximum") level = "max"
                    if (level != "lite" && level != "medium" && level != "max") continue
                    p.setCategoryLevel(key, level)
                    if (categoryOn(p, key)) {
                        p.blocklistUrls = Blocklists.applyLevel(p.blocklistUrls, key, level)
                        needUpdate = true
                    }
                    continue
                }
                val on = body.optBoolean(key, false)
                when (key) {
                    "ads" -> p.categoryAds = on
                    "trackers" -> p.categoryTrackers = on
                    "malware" -> p.categoryMalware = on
                    "adult" -> p.categoryAdult = on
                    "piracy" -> p.categoryPiracy = on
                    "gambling" -> p.categoryGambling = on
                    "dating" -> p.categoryDating = on
                    "social" -> p.categorySocial = on
                }
                if (on) {
                    val next = Blocklists.applyLevel(p.blocklistUrls, key, p.categoryLevel(key))
                    val changed = next != p.blocklistUrls
                    p.blocklistUrls = next
                    if (changed || Blocklist.categoryFileMissing(context, key)) {
                        needUpdate = true
                    }
                } else {
                    // Drop the preset sources too, so the next update removes
                    // the list and the domain count reflects the switch.
                    p.blocklistUrls = Blocklists.applyLevel(p.blocklistUrls, key, "off")
                }
            }
            p.save(context)
            Blocklist.setCategoryMask(p.categoryMask())
            Blocklist.bumpRevision()
            host?.settingsChanged()
            if (needUpdate && !Blocklist.isUpdating()) Blocklist.updateAsync(context, null)
        }
        val o = JSONObject()
        o.put("ads", p.categoryAds)
        o.put("trackers", p.categoryTrackers)
        o.put("malware", p.categoryMalware)
        o.put("adult", p.categoryAdult || p.safeSearch)
        o.put("piracy", p.categoryPiracy)
        o.put("gambling", p.categoryGambling)
        o.put("dating", p.categoryDating)
        o.put("social", p.categorySocial)
        val levels = JSONObject()
        for (key in Blocklists.CATEGORY_KEYS) {
            levels.put(key, p.categoryLevel(key))
        }
        o.put("category_levels", levels)
        o.put("safe_search", p.safeSearch)
        o.put("took", 0.001)
        sendJson(out, 200, o.toString())
    }

    private fun categoryOn(p: Prefs, key: String?): Boolean = p.categoryEnabled(key)

    @Throws(Exception::class)
    private fun exportQueries(r: Request, out: OutputStream) {
        val format = r.param("format", "csv").lowercase(Locale.US)
        val blocked = r.param("blocked", "")
        val search = r.param("search", "").lowercase(Locale.US)
        val all = Stats.log(Stats.EXPORT_MAX)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        if (format == "json") {
            val arr = JSONArray()
            for (e in all) {
                if (blocked.isNotEmpty()) {
                    val want = blocked.equals("true", ignoreCase = true) || blocked == "1"
                    if (want != e.blocked) continue
                }
                if (search.isNotEmpty() &&
                    !e.domain.lowercase(Locale.US).contains(search) &&
                    !e.client.lowercase(Locale.US).contains(search)
                ) {
                    continue
                }
                val o = JSONObject()
                o.put("time", e.at / 1000.0)
                o.put("client", e.client)
                o.put("domain", e.domain)
                o.put("type", e.typeName())
                o.put("status", e.status)
                o.put("upstream", e.upstream)
                o.put("rcode", DnsPacket.rcodeName(e.rcode))
                o.put("ms", e.ms)
                o.put("rule", e.rule)
                o.put("category", e.category)
                arr.put(o)
            }
            sendDownload(
                out, "application/json; charset=utf-8",
                "holeshield-queries.json",
                arr.toString().toByteArray(StandardCharsets.UTF_8),
            )
            return
        }
        val csv = StringBuilder()
        csv.append("time,client,domain,type,status,upstream,rcode,ms,rule,category\n")
        for (e in all) {
            if (blocked.isNotEmpty()) {
                val want = blocked.equals("true", ignoreCase = true) || blocked == "1"
                if (want != e.blocked) continue
            }
            if (search.isNotEmpty() &&
                !e.domain.lowercase(Locale.US).contains(search) &&
                !e.client.lowercase(Locale.US).contains(search)
            ) {
                continue
            }
            csv.append(csvCell(fmt.format(Date(e.at)))).append(',')
                .append(csvCell(e.client)).append(',')
                .append(csvCell(e.domain)).append(',')
                .append(csvCell(e.typeName())).append(',')
                .append(csvCell(e.status)).append(',')
                .append(csvCell(e.upstream)).append(',')
                .append(csvCell(DnsPacket.rcodeName(e.rcode))).append(',')
                .append(e.ms).append(',')
                .append(csvCell(e.rule)).append(',')
                .append(csvCell(e.category)).append('\n')
        }
        sendDownload(
            out, "text/csv; charset=utf-8", "holeshield-queries.csv",
            csv.toString().toByteArray(StandardCharsets.UTF_8),
        )
    }

    @Throws(Exception::class)
    private fun topDomains(r: Request): JSONObject {
        val blocked = !r.param("blocked", "true").equals("false", ignoreCase = true)
        val count = clamp(parseInt(r.param("count", "10"), 10), 1, 100)
        val arr = JSONArray()
        for (t in Stats.topDomains(blocked, count)) {
            val o = JSONObject()
            o.put("domain", t.key)
            o.put("count", t.count)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("domains", arr)
        root.put(
            "total_queries",
            if (blocked) Stats.blocked() else Stats.queries() - Stats.blocked(),
        )
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun topClients(r: Request): JSONObject {
        val count = clamp(parseInt(r.param("count", "10"), 10), 1, 100)
        val arr = JSONArray()
        for (t in Stats.topClients(count)) {
            val o = JSONObject()
            o.put("ip", t.key)
            o.put("name", DnsEngine.clientName(t.key))
            o.put("count", t.count)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("clients", arr)
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun queryTypes(): JSONObject {
        val arr = JSONArray()
        for (t in Stats.queryTypes()) {
            val o = JSONObject()
            o.put("type", t.key)
            o.put("count", t.count)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("types", arr)
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun upstreams(): JSONObject {
        val arr = JSONArray()
        for (t in Stats.topUpstreams(16)) {
            val o = JSONObject()
            o.put("upstream", t.key)
            o.put("count", t.count)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("upstreams", arr)
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun queries(r: Request): JSONObject {
        val start = clamp(parseInt(r.param("start", "0"), 0), 0, Int.MAX_VALUE - 500)
        val length = clamp(parseInt(r.param("length", "100"), 100), 1, 500)
        val blocked = r.param("blocked", "")
        val client = r.param("client", "").lowercase(Locale.US)
        val domain = r.param("domain", "").lowercase(Locale.US)
        val search = r.param("search", "").lowercase(Locale.US)
        val want = blocked.equals("true", ignoreCase = true) || blocked == "1"
        val all = Stats.logPage(
            start, length, if (blocked.isEmpty()) null else want,
            client, domain, search,
        )
        val arr = JSONArray()
        var id = start
        for (e in all) {
            val o = JSONObject()
            id++
            o.put("id", id)
            o.put("time", e.at / 1000.0)
            o.put("type", e.typeName())
            o.put("domain", e.domain)
            val c = JSONObject()
            c.put("ip", e.client)
            c.put("name", DnsEngine.clientName(e.client))
            o.put("client", c)
            o.put("status", e.status)
            o.put("blocked", e.blocked)
            val reply = JSONObject()
            reply.put("type", "IP")
            reply.put("time", e.ms / 1000.0)
            o.put("reply", reply)
            o.put("upstream", e.upstream)
            o.put("rcode", DnsPacket.rcodeName(e.rcode))
            o.put("rule", e.rule)
            o.put("category", e.category)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("queries", arr)
        root.put("cursor", start + arr.length())
        root.put("took", 0.001)
        return root
    }

    @Throws(Exception::class)
    private fun setBlocking(r: Request, out: OutputStream, p: Prefs): JSONObject {
        val body = bodyJson(r)
        val blocking = body.optBoolean("blocking", true)
        val timer = body.optInt("timer", 0)
        if (blocking) {
            p.resumeBlocking()
        } else {
            p.pauseBlocking(timer)
        }
        p.save(context)
        host?.blockingChanged()
        val o = JSONObject()
        o.put("blocking", p.blockingActive())
        o.put("timer", if (blocking || timer <= 0) JSONObject.NULL else timer)
        o.put("took", 0.001)
        return o
    }

    @Throws(Exception::class)
    private fun auth(r: Request, out: OutputStream, p: Prefs) {
        val password = p.webPasswordHash
        if (r.method == "GET") {
            val ok = !WebAuth.passwordRequired(password) || authorized(r, p)
            val s = JSONObject()
            s.put("valid", ok)
            s.put("username_required", WebAuth.usernameRequired(p.webUsername))
            s.put("password_required", WebAuth.passwordRequired(password))
            val root = JSONObject()
            root.put("session", s)
            sendJson(out, if (ok) 200 else 401, root.toString())
            return
        }
        val now = System.currentTimeMillis()
        if (now < loginLockedUntil) {
            val wait = maxOf(1L, (loginLockedUntil - now + 999L) / 1000L)
            sendJson(
                out, 429,
                "{\"session\":{\"valid\":false,\"message\":" +
                    JSONObject.quote("Too many attempts. Try again in ${wait}s.") + "}}",
            )
            return
        }
        var suppliedUser = ""
        var suppliedPassword = ""
        val body = bodyJson(r)
        if (body.has("username")) suppliedUser = body.optString("username", "")
        if (body.has("password")) suppliedPassword = body.optString("password", "")
        if (suppliedUser.isEmpty()) suppliedUser = r.param("username", "")
        if (suppliedPassword.isEmpty()) suppliedPassword = r.param("password", "")
        if (!WebAuth.valid(p.webUsername, password, suppliedUser, suppliedPassword)) {
            loginFailures++
            if (loginFailures >= 5) {
                val delay = 30000L * (1L shl minOf(5, loginFailures - 5))
                loginLockedUntil = now + minOf(delay, 15 * 60 * 1000L)
            }
            sendJson(
                out, 401,
                "{\"session\":{\"valid\":false,\"message\":\"username or password incorrect\"}}",
            )
            return
        }
        loginFailures = 0
        loginLockedUntil = 0L
        val nowMs = System.currentTimeMillis()
        sessions.entries.removeIf { it.value.until < nowMs }
        val sid = UUID.randomUUID().toString().replace("-", "")
        val csrf = UUID.randomUUID().toString().replace("-", "")
        sessions[sid] = Session(
            System.currentTimeMillis() + SESSION_MS,
            credentialKey(p),
        )
        val s = JSONObject()
        s.put("valid", true)
        s.put("sid", sid)
        s.put("csrf", csrf)
        s.put("validity", SESSION_MS / 1000)
        val root = JSONObject()
        root.put("session", s)
        root.put("took", 0.001)
        sendJsonWithCookie(
            out, 200, root.toString(),
            "sid=$sid; Max-Age=${SESSION_MS / 1000}; HttpOnly; SameSite=Strict; Path=/",
        )
    }

    // --------------------------------------------------------------- domains

    @Throws(Exception::class)
    private fun domains(r: Request, out: OutputStream, seg: List<String>) {
        if (seg.size < 2) {
            sendJson(out, 400, "{\"error\":\"type required (allow|deny)\"}")
            return
        }
        val allow: Boolean
        if (seg[1] == "allow") allow = true
        else if (seg[1] == "deny") allow = false
        else {
            sendJson(out, 400, "{\"error\":\"type must be allow or deny\"}")
            return
        }
        var kind = Blocklist.EXACT
        if (seg.size >= 3 && seg[2].isNotEmpty()) {
            if (seg[2] == "wildcard") kind = Blocklist.WILDCARD
            else if (seg[2] == "regex") kind = Blocklist.REGEX
            else if (seg[2] != "exact") {
                sendJson(out, 400, "{\"error\":\"kind must be exact, wildcard or regex\"}")
                return
            }
        }
        if (r.method == "GET") {
            val arr = JSONArray()
            for (rule in Blocklist.rules(allow)) {
                if (rule.kind != kind) continue
                val o = JSONObject()
                o.put("domain", rule.value)
                o.put("type", if (allow) "allow" else "deny")
                o.put("kind", rule.kindName())
                o.put("enabled", true)
                o.put("comment", "")
                arr.put(o)
            }
            val root = JSONObject()
            root.put("domains", arr)
            root.put("took", 0.001)
            sendJson(out, 200, root.toString())
            return
        }
        if (r.method == "POST") {
            val body = bodyJson(r)
            val domain = body.optString("domain", r.param("domain", ""))
            if (domain.isEmpty()) {
                sendJson(out, 400, "{\"error\":\"domain required\"}")
                return
            }
            val ok = Blocklist.addRule(context, allow, kind, domain)
            if (!ok) {
                sendJson(out, 400, "{\"error\":\"invalid domain or regex\"}")
                return
            }
            val o = JSONObject()
            o.put("domain", domain)
            o.put("type", if (allow) "allow" else "deny")
            o.put("kind", kindName(kind))
            o.put("enabled", true)
            sendJson(out, 201, o.toString())
            return
        }
        if (r.method == "DELETE") {
            var domain = r.param("domain", "")
            if (domain.isEmpty() && seg.size >= 4) domain = decode(seg[3], false)
            if (domain.isEmpty()) {
                sendJson(out, 400, "{\"error\":\"domain required\"}")
                return
            }
            val ok = Blocklist.removeRule(context, allow, kind, domain)
            if (!ok) {
                sendJson(out, 404, "{\"error\":\"rule not found\"}")
                return
            }
            sendJson(out, 200, "{\"removed\":true}")
            return
        }
        sendJson(out, 405, "{\"error\":\"method not allowed\"}")
    }

    // ------------------------------------------------------------------ lists

    @Throws(Exception::class)
    private fun lists(r: Request, out: OutputStream, seg: List<String>, p: Prefs) {
        if (r.method == "GET") {
            val arr = JSONArray()
            val urls = listUrls(p.blocklistUrls)
            for (i in urls.indices) {
                val o = JSONObject()
                o.put("id", i)
                o.put("address", urls[i])
                o.put("type", "block")
                o.put("enabled", true)
                o.put("comment", "")
                arr.put(o)
            }
            val root = JSONObject()
            root.put("lists", arr)
            root.put("took", 0.001)
            sendJson(out, 200, root.toString())
            return
        }
        if (r.method == "POST") {
            val body = bodyJson(r)
            val address = body.optString("address", r.param("address", "")).trim()
            if (!address.startsWith("http://") && !address.startsWith("https://")) {
                sendJson(out, 400, "{\"error\":\"http(s) URL required\"}")
                return
            }
            val current = p.blocklistUrls.trim()
            if (listUrls(current).contains(address)) {
                sendJson(out, 409, "{\"error\":\"list already exists\"}")
                return
            }
            p.blocklistUrls = if (current.isEmpty()) address else current + "\n" + address
            p.save(context)
            val o = JSONObject()
            o.put("address", address)
            o.put("type", "block")
            o.put("enabled", true)
            sendJson(out, 201, o.toString())
            return
        }
        if (r.method == "DELETE") {
            val urls = listUrls(p.blocklistUrls)
            val id = parseInt(r.param("id", if (seg.size >= 2) seg[1] else "-1"), -1)
            if (id < 0 || id >= urls.size) {
                sendJson(out, 404, "{\"error\":\"list not found\"}")
                return
            }
            urls.removeAt(id)
            p.blocklistUrls = joinLines(urls)
            p.save(context)
            sendJson(out, 200, "{\"removed\":true}")
            return
        }
        sendJson(out, 405, "{\"error\":\"method not allowed\"}")
    }

    @Throws(Exception::class)
    private fun info(p: Prefs): JSONObject {
        val root = JSONObject()
        val h = JSONObject()
        h.put("hostname", Device.appName(context))
        h.put("ip", host?.lanIp() ?: NetInfo.lanIpv4(context))
        h.put("web_port", p.webPort)
        h.put("lan_dns_port", p.lanDnsPort)
        h.put("lan_dns_running", host != null && host.lanRunning())
        h.put("lan_dns_error", host?.lanError() ?: "")
        h.put("lan_dns_note", "Port 53 needs root; use the high port on this device.")
        h.put("version", Device.versionName(context))
        h.put("blocking", p.blockingActive())
        h.put("web_password", p.hasWebPassword())
        h.put("web_username", WebAuth.usernameRequired(p.webUsername))
        h.put("blocked_response", p.blockedResponse)
        h.put("safe_search", p.safeSearch)
        h.put("schedule_enabled", p.scheduleEnabled)
        h.put("schedule_label", p.scheduleLabel())
        h.put("schedule_active", p.scheduleActiveNow())
        h.put("category_ads", p.categoryAds)
        h.put("category_trackers", p.categoryTrackers)
        h.put("category_malware", p.categoryMalware)
        h.put("category_adult", p.categoryAdult || p.safeSearch)
        h.put("category_piracy", p.categoryPiracy)
        h.put("category_gambling", p.categoryGambling)
        h.put("category_dating", p.categoryDating)
        h.put("category_social", p.categorySocial)
        h.put("upstream", p.upstreamLabel())
        root.put("host", h)
        root.put("took", 0.001)
        return root
    }

    // ------------------------------------------------------------------- v5 API

    @Throws(Exception::class)
    private fun handleV5(r: Request, out: OutputStream, p: Prefs) {
        if (r.has("enable")) {
            p.resumeBlocking()
            p.save(context)
            host?.blockingChanged()
            sendJson(out, 200, "{\"status\":\"enabled\"}")
            return
        }
        if (r.has("disable")) {
            val timer = parseInt(r.param("disable", "0"), 0)
            p.pauseBlocking(timer)
            p.save(context)
            host?.blockingChanged()
            sendJson(out, 200, "{\"status\":\"disabled\"}")
            return
        }
        if (r.has("status")) {
            sendJson(
                out, 200,
                "{\"status\":\"" + (if (p.blockingActive()) "enabled" else "disabled") +
                    "\"}",
            )
            return
        }
        if (r.has("versions")) {
            sendJson(
                out, 200,
                "{\"core\":{\"version\":\"v2.0\"}," +
                    "\"web\":{\"version\":\"v2.0\"},\"ftl\":{\"version\":\"embedded\"}}",
            )
            return
        }
        if (r.has("topItems")) {
            val n = clamp(parseInt(r.param("topItems", "10"), 10), 1, 100)
            val o = JSONObject()
            val topQueries = JSONObject()
            for (t in Stats.topDomains(false, n)) topQueries.put(t.key, t.count)
            val topAds = JSONObject()
            for (t in Stats.topDomains(true, n)) topAds.put(t.key, t.count)
            o.put("top_queries", topQueries)
            o.put("top_ads", topAds)
            sendJson(out, 200, o.toString())
            return
        }
        if (r.has("recentBlocked")) {
            val recent = Stats.recent()
            sendJson(out, 200, "\"" + (if (recent.isEmpty()) "" else recent[0].name) + "\"")
            return
        }
        val o = JSONObject()
        o.put("domains_being_blocked", Blocklist.activeGravityDomains())
        o.put("dns_queries_today", Stats.todayQueries())
        o.put("ads_blocked_today", Stats.todayBlocked())
        o.put("ads_percentage_today", Stats.todayRate())
        o.put("unique_domains", Stats.uniqueDomains())
        o.put("queries_forwarded", Stats.forwarded())
        o.put("queries_cached", Stats.cached())
        o.put("clients_ever_seen", Stats.clientCount())
        o.put("unique_clients", Stats.clientCount())
        o.put("status", if (p.blockingActive()) "enabled" else "disabled")
        o.put("gravity_last_updated", p.lastUpdate / 1000.0)
        sendJson(out, 200, o.toString())
    }

    // ------------------------------------------------------------------ auth

    private fun authorized(r: Request, p: Prefs): Boolean {
        val password = p.webPasswordHash
        if (!WebAuth.passwordRequired(password)) return true
        var sid = r.header("x-ftl-sid")
        if (sid.isNullOrEmpty()) sid = r.param("sid", "")
        if (sid.isNullOrEmpty()) sid = cookie(r, "sid")
        if (!sid.isNullOrEmpty()) {
            val session = sessions[sid]
            if (session != null && session.until > System.currentTimeMillis() &&
                session.credentials == credentialKey(p)
            ) {
                return true
            }
            if (session != null) sessions.remove(sid)
        }
        return WebAuth.validAuthParam(p.webUsername, password, r.param("auth", ""))
    }

    private fun v5Authorized(r: Request, p: Prefs): Boolean {
        val password = p.webPasswordHash
        if (!WebAuth.passwordRequired(password)) return true
        return WebAuth.validAuthParam(p.webUsername, password, r.param("auth", ""))
    }

    // ------------------------------------------------------------ HTTP plumbing

    private fun bodyJson(r: Request): JSONObject {
        if (r.body.trim().isEmpty()) return JSONObject()
        return try {
            JSONObject(r.body)
        } catch (e: Exception) {
            val o = JSONObject()
            try {
                for (pair in r.body.split("&")) {
                    val eq = pair.indexOf('=')
                    if (eq <= 0) continue
                    o.put(
                        decode(pair.substring(0, eq), true),
                        decode(pair.substring(eq + 1), true),
                    )
                }
            } catch (ignored: Exception) {
            }
            o
        }
    }

    @Throws(Exception::class)
    private fun dashboard(): String {
        val cached = dashboard
        if (cached != null) return cached
        val loaded: String = try {
            context.assets.open("dashboard.html").use { input ->
                val b = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var n = input.read(buf)
                while (n > 0) {
                    b.write(buf, 0, n)
                    n = input.read(buf)
                }
                String(b.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (e: Exception) {
            "<!doctype html><meta charset=\"utf-8\"><title>Hole Shield</title>" +
                "<body style=\"font-family:sans-serif;background:#111;color:#eee;" +
                "padding:40px\"><h1>Hole Shield</h1><p>The dashboard asset is missing.</p>" +
                "<p>API: <a style=\"color:#3c9\" href=\"/api/stats/summary\">" +
                "/api/stats/summary</a></p></body>"
        }
        dashboard = loaded
        return loaded
    }

    fun stop() {
        isRunning = false
        pool?.let {
            try {
                it.shutdownNow()
            } catch (ignored: Exception) {
            }
            pool = null
        }
        closeQuietly()
        acceptThread = null
    }

    private fun closeQuietly() {
        try {
            server?.close()
        } catch (ignored: Exception) {
        }
        server = null
        isRunning = false
    }

    fun lastError(): String = lastErrorText

    fun port(): Int = serverPort

    fun running(): Boolean = isRunning
}
