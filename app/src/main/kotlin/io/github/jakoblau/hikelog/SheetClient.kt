package io.github.jakoblau.hikelog

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed class Result {
    data class Success(val answer: JSONObject) : Result()

    /** Worth another automatic attempt later. */
    data class Retry(val reason: String) : Result()

    /** Another attempt only helps once the user has changed something. */
    data class Rejected(val reason: String) : Result()
}

object SheetClient {
    fun send(url: String, request: JSONObject): Result = try {
        val (code, body) = post(url, request.toString())
        interpret(code, body)
    } catch (e: IOException) {
        Result.Retry("No connection, or Google can't be reached.")
    }

    fun interpret(code: Int, body: String): Result {
        val json = try {
            JSONObject(body)
        } catch (e: JSONException) {
            return when (code) {
                401, 403 -> Result.Rejected("Access was denied. The web app must be deployed with access for anyone.")
                404 -> Result.Rejected("The web app URL was not found.")
                else -> Result.Retry("Unexpected answer from Google (code $code).")
            }
        }
        val message = json.optString("message", "Unknown error")
        return when {
            json.optBoolean("ok") -> Result.Success(json)
            json.optBoolean("retry") -> Result.Retry(message)
            else -> Result.Rejected(message)
        }
    }

    /** Apps Script answers a POST with a redirect whose target has to be fetched with GET. */
    private fun post(url: String, body: String): Pair<Int, String> {
        var connection = open(URL(url))
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.outputStream.use { it.write(body.toByteArray()) }
        var redirects = 0
        while (connection.responseCode in REDIRECTS && redirects++ < 5) {
            val target = URL(connection.url, connection.getHeaderField("Location") ?: throw IOException("Redirect without a target"))
            connection.disconnect()
            // Google sends callers to the sign-in page when the web app isn't open to anyone.
            if (target.host == "accounts.google.com") return HttpURLConnection.HTTP_FORBIDDEN to ""
            connection = open(target)
        }
        val code = connection.responseCode
        val stream = if (code < 400) connection.inputStream else connection.errorStream
        val answer = stream?.use { it.readBytes().decodeToString() } ?: ""
        connection.disconnect()
        return code to answer
    }

    private fun open(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 20_000
        // Creating a sheet and running an update script can take a while.
        readTimeout = 90_000
    }

    private val REDIRECTS = setOf(301, 302, 303, 307)
}
