package com.dino.holeshield.prototype

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal const val PAGE_SIZE = 150

internal enum class QueryFilter(val label: String, val blocked: Boolean?) {
    All("All", null), Blocked("Blocked", true), NonBlocked("Not blocked", false)
}

internal data class QueryRow(
    val domain: String,
    val epochMillis: Long,
    val client: String,
    val address: String,
    val type: String,
    val status: String,
    val blocked: Boolean,
    val upstream: String,
    val category: String,
    val latencyMs: Double?,
    val rule: String,
    val response: String,
)

internal interface QuerySource {
    suspend fun page(offset: Int, search: String, filter: QueryFilter): List<QueryRow>
}

internal data class Reply(val status: Int, val body: String)

internal interface Transport {
    suspend fun request(path: String, sid: String = "", body: String? = null): Reply
}

internal class DashboardSource(private val transport: Transport) : QuerySource {
    private var sid = ""

    suspend fun connect(username: String, password: String) {
        val auth = transport.request("/api/auth")
        check(auth.status == 401 || auth.status in 200..299) { "Connection failed (HTTP ${auth.status})." }
        val session = Json.parseToJsonElement(auth.body).jsonObject.obj("session")
        if (auth.status in 200..299 && session.flag("valid")) {
            sid = session.text("sid")
            return
        }
        check(username.isNotBlank() || password.isNotEmpty()) { "Enter the dashboard credentials." }
        val credentials = buildJsonObject {
            put("username", username)
            put("password", password)
        }
        val response = transport.request("/api/auth", body = credentials.toString())
        val login = Json.parseToJsonElement(response.body).jsonObject.obj("session")
        check(response.status in 200..299 && login.flag("valid")) {
            login.text("message").ifBlank { "Dashboard sign-in failed." }
        }
        sid = login.text("sid")
    }

    override suspend fun page(offset: Int, search: String, filter: QueryFilter): List<QueryRow> {
        val response = transport.request(queryPath(offset, search, filter), sid)
        check(response.status != 401) { "Session expired. Reconnect from the server panel." }
        check(response.status in 200..299) { "Query request failed (HTTP ${response.status})." }
        return parseQueries(response.body)
    }
}

internal fun queryPath(offset: Int, search: String, filter: QueryFilter) = buildString {
    append("/api/queries?length=").append(PAGE_SIZE).append("&start=").append(offset.coerceAtLeast(0))
    filter.blocked?.let { append("&blocked=").append(it) }
    if (search.isNotBlank()) append("&search=").append(encodeQuery(search.trim()))
}

private fun encodeQuery(value: String) = buildString {
    val hex = "0123456789ABCDEF"
    for (byte in value.encodeToByteArray()) {
        val n = byte.toInt() and 255
        val c = n.toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c)
        else append('%').append(hex[n shr 4]).append(hex[n and 15])
    }
}

internal fun parseQueries(body: String): List<QueryRow> =
    Json.parseToJsonElement(body).jsonObject.getValue("queries").jsonArray.map { element ->
        val q = element.jsonObject
        val client = q.obj("client")
        QueryRow(
            domain = q.text("domain"),
            epochMillis = ((q.primitive("time")?.doubleOrNull ?: 0.0) * 1000).toLong(),
            client = client.text("name").ifBlank { client.text("ip") },
            address = client.text("ip"),
            type = q.text("type"),
            status = q.text("status"),
            blocked = q.flag("blocked"),
            upstream = q.text("upstream"),
            category = q.text("category"),
            latencyMs = q.obj("reply").primitive("time")?.doubleOrNull?.times(1000),
            rule = q.text("rule"),
            response = q.text("rcode"),
        )
    }

private fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: JsonObject(emptyMap())
private fun JsonObject.primitive(key: String) = this[key] as? JsonPrimitive
private fun JsonObject.text(key: String) = primitive(key)?.content?.takeUnless { it == "null" }.orEmpty()
private fun JsonObject.flag(key: String) = primitive(key)?.booleanOrNull ?: false

internal class SampleSource(now: Long, private val size: Int = 50_000) : QuerySource {
    private val timestamp = now
    private val domains = listOf("news.example", "metrics.news.example", "images.example",
        "sync.example", "adserver.example", "video.example", "updates.example")

    override suspend fun page(offset: Int, search: String, filter: QueryFilter): List<QueryRow> {
        val results = ArrayList<QueryRow>(PAGE_SIZE)
        var matched = 0
        for (i in 0 until size) {
            val blocked = i % 7 == 1 || i % 7 == 4
            if (filter.blocked != null && filter.blocked != blocked) continue
            val domain = if (i == size - 1) "older-record.example" else domains[i % domains.size]
            val client = if (i % 2 == 0) "Living room" else "Laptop"
            val address = if (i % 2 == 0) "192.0.2.30" else "192.0.2.21"
            if (search.isNotBlank() && listOf(domain, client, address).none { it.contains(search, true) }) continue
            if (matched++ < offset) continue
            results += QueryRow(domain, timestamp - i * 593L, client, address,
                if (i % 3 == 0) "AAAA" else "A", if (blocked) "BLOCKED" else if (i % 5 == 0) "CACHED" else "FORWARDED",
                blocked, if (blocked) "gravity" else "DoH", if (blocked) "Ads" else "",
                if (blocked) 0.0 else 2.0 + i % 13, if (blocked) domain else "", "NOERROR")
            if (results.size == PAGE_SIZE) break
        }
        return results
    }
}
