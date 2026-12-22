package io.github.jakoblau.hikelog

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class SheetClientTest {
    @Test
    fun `answers are interpreted`() {
        assertTrue(SheetClient.interpret(200, """{"ok":true}""") is Result.Success)
        assertTrue(SheetClient.interpret(200, """{"ok":false,"retry":true}""") is Result.Retry)
        assertEquals(Result.Rejected("x"), SheetClient.interpret(200, """{"ok":false,"message":"x"}"""))
        assertTrue(SheetClient.interpret(500, "<html>") is Result.Retry)
        assertTrue(SheetClient.interpret(403, "<html>") is Result.Rejected)
    }

    @Test
    fun `follows the redirect of Apps Script with GET`() {
        var received = ""
        var method = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/exec") { exchange ->
            received = exchange.requestBody.readBytes().decodeToString()
            exchange.responseHeaders.add("Location", "/echo")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/echo") { exchange ->
            method = exchange.requestMethod
            val body = """{"ok":true,"sheet":"Säuling"}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val result = SheetClient.send("http://127.0.0.1:${server.address.port}/exec", JSONObject().put("name", "Grünten"))
            assertEquals("Säuling", (result as Result.Success).answer.getString("sheet"))
            assertEquals("Grünten", JSONObject(received).getString("name"))
            assertEquals("GET", method)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `no connection means retry`() {
        assertTrue(SheetClient.send("http://127.0.0.1:1/exec", JSONObject()) is Result.Retry)
    }
}
