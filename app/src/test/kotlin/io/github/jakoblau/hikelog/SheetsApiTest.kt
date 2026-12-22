package io.github.jakoblau.hikelog

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.time.LocalDate

class SheetsApiTest {
    private val sheets = FakeSheets()
    private var failWith: Int? = null
    private var updates = 0
    private val rejectedTokens = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val code = failWith ?: if (exchange.requestHeaders.getFirst("Authorization") == "Bearer token") 200 else 401
            if (code == 200 && exchange.requestURI.path == "/ID:batchUpdate") {
                updates++
                sheets.apply(JSONObject(body))
            }
            val answer = (if (code == 200) sheets.json().toString() else """{"error":{"message":"details"}}""").toByteArray()
            exchange.sendResponseHeaders(code, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        start()
    }
    private val api = SheetsApi("ID", { "token" }, { rejectedTokens += it }, "http://127.0.0.1:${server.address.port}")
    private val hike = Hike(started = LocalDate.of(2026, 7, 18), mountain = "Säuling")

    @After
    fun stop() = server.stop(0)

    private fun failure(code: Int): SheetsException {
        failWith = code
        return runCatching { api.save(hike) }.exceptionOrNull() as SheetsException
    }

    @Test
    fun `a repeated upload changes nothing`() {
        api.save(hike)
        api.save(hike)
        assertEquals(1, updates)
        assertEquals(1, Layout.hikes(api.read()).count { it.hikeId == hike.id })
    }

    @Test
    fun `only temporary problems are retried`() {
        assertTrue(failure(503).retry)
        assertTrue(failure(429).retry)
        assertFalse(failure(404).retry)
        assertFalse(failure(403).retry)
        assertTrue(failure(403).message!!.contains("details"))
    }

    @Test
    fun `a rejected token is forgotten`() {
        assertTrue(failure(401).retry)
        assertEquals(listOf("token"), rejectedTokens)
    }

    @Test
    fun `no connection means retry`() {
        server.stop(0)
        assertTrue((runCatching { api.read() }.exceptionOrNull() as SheetsException).retry)
    }
}
