package com.dino.holeshield.prototype

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DashboardTransportTest {
    @Test fun readsAnAuthenticatedPageFromADashboard() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/auth") { exchange ->
            if (exchange.requestMethod == "GET") {
                exchange.reply(401, """{"session":{"valid":false}}""")
            } else {
                val body = exchange.requestBody.bufferedReader().use { it.readText() }
                if (body.contains("\"password\":\"sample\"")) {
                    exchange.reply(200, """{"session":{"valid":true,"sid":"session"}}""")
                } else exchange.reply(401, """{"session":{"valid":false,"message":"Wrong password"}}""")
            }
        }
        server.createContext("/api/queries") { exchange ->
            if (exchange.requestHeaders.getFirst("X-FTL-SID") != "session") {
                exchange.reply(401, """{"session":{"valid":false}}""")
            } else if (exchange.requestURI.rawQuery != "length=150&start=150&blocked=true&search=ad%20server") {
                exchange.reply(400, "{}")
            } else exchange.reply(200, """{"queries":[{"domain":"ad.example","blocked":true}]}""")
        }
        server.start()
        try {
            val source = connectDashboard("http://127.0.0.1:${server.address.port}/admin/", "demo", "sample")
            assertEquals("ad.example", source.page(150, "ad server", QueryFilter.Blocked).single().domain)
        } finally {
            server.stop(0)
        }
    }

    @Test fun refusesRedirectsDuringSignIn() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val redirected = AtomicInteger()
        server.createContext("/api/auth") { exchange ->
            if (exchange.requestMethod == "GET") {
                exchange.reply(401, """{"session":{"valid":false}}""")
            } else {
                exchange.requestBody.use { it.readBytes() }
                exchange.responseHeaders.set("Location", "/other")
                exchange.reply(307, "{}")
            }
        }
        server.createContext("/other") { exchange ->
            redirected.incrementAndGet()
            exchange.reply(200, """{"session":{"valid":true}}""")
        }
        server.start()
        try {
            assertFailsWith<IllegalStateException> {
                connectDashboard("127.0.0.1:${server.address.port}", "demo", "sample")
            }
            assertEquals(0, redirected.get())
        } finally {
            server.stop(0)
        }
    }

    private fun HttpExchange.reply(status: Int, json: String) {
        val bytes = json.encodeToByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
