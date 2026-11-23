package com.dino.holeshield.prototype

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class QuerySourceTest {
    @Test fun queryParametersAreEncoded() {
        assertEquals("/api/queries?length=150&start=150&blocked=false&search=this%20device%20%26%20%2B",
            queryPath(150, " this device & + ", QueryFilter.NonBlocked))
        assertEquals("/api/queries?length=150&start=0", queryPath(-1, "", QueryFilter.All))
        assertTrue(queryPath(0, "café", QueryFilter.Blocked).endsWith("blocked=true&search=caf%C3%A9"))
    }

    @Test fun parsesDashboardRows() {
        val row = parseQueries("""{"queries":[{"domain":"ads.example","time":123.456,"blocked":true,"status":"BLOCKED","client":{"ip":"192.0.2.4"},"reply":{"time":0.007},"rcode":"NOERROR","rule":"ads.example"}]}""").single()
        assertEquals(123456L, row.epochMillis)
        assertEquals("192.0.2.4", row.client)
        assertEquals(7.0, row.latencyMs)
        assertEquals("ads.example", row.rule)
        assertTrue(row.blocked)
    }

    @Test fun samplesFindOldRowsAndFilterBeforePaging() = runTest {
        val source = SampleSource(200_000_000)
        assertEquals("older-record.example", source.page(0, "older-record", QueryFilter.All).single().domain)
        val first = source.page(0, "", QueryFilter.Blocked)
        val next = source.page(PAGE_SIZE, "", QueryFilter.Blocked)
        assertEquals(PAGE_SIZE, first.size)
        assertTrue(first.all { it.blocked })
        assertTrue(next.first().epochMillis < first.last().epochMillis)
    }

    @Test fun negotiatesAuthAndReportsExpiredSession() = runTest {
        val responses = ArrayDeque(listOf(
            Reply(401, """{"session":{"valid":false}}"""),
            Reply(200, """{"session":{"valid":true,"sid":"test-sid"}}"""),
            Reply(200, """{"queries":[]}"""),
            Reply(401, """{"session":{"valid":false}}"""),
        ))
        val requests = mutableListOf<Triple<String, String, String?>>()
        val source = DashboardSource(object : Transport {
            override suspend fun request(path: String, sid: String, body: String?): Reply {
                requests += Triple(path, sid, body)
                return responses.removeFirst()
            }
        })
        source.connect("user", "secret")
        assertTrue(requests[1].third!!.contains("\"username\":\"user\""))
        assertTrue(source.page(0, "", QueryFilter.All).isEmpty())
        assertEquals("test-sid", requests[2].second)
        assertFailsWith<IllegalStateException> { source.page(0, "", QueryFilter.All) }
        Unit
    }
}
