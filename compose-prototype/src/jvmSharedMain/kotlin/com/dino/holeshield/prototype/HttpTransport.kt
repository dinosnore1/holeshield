package com.dino.holeshield.prototype

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal suspend fun connectDashboard(address: String, username: String, password: String): QuerySource {
    val uri = URI(if ("://" in address) address else "http://$address")
    require(uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null) {
        "Enter an HTTP or HTTPS dashboard address, such as http://192.0.2.10:8080."
    }
    val base = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString()
    return DashboardSource(HttpTransport(base)).also { it.connect(username, password) }
}

private class HttpTransport(private val base: String) : Transport {
    override suspend fun request(path: String, sid: String, body: String?): Reply = withContext(Dispatchers.IO) {
        val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
        try {
            // A redirect must never forward a dashboard password or session to a different host.
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4000
            connection.readTimeout = 8000
            connection.setRequestProperty("Accept", "application/json")
            if (sid.isNotEmpty()) connection.setRequestProperty("X-FTL-SID", sid)
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val bytes = body.encodeToByteArray()
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                // The prototype requests a page, not an export; reject unexpectedly large responses.
                val buffer = CharArray(4096)
                val result = StringBuilder()
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    check(result.length + n <= 2_000_000) { "Dashboard response is too large." }
                    result.append(buffer, 0, n)
                }
                result.toString()
            }.orEmpty()
            Reply(status, text)
        } finally {
            connection.disconnect()
        }
    }
}

private val shortTime = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
internal fun timeLabel(at: Long): String = shortTime.get()!!.format(Date(at))
