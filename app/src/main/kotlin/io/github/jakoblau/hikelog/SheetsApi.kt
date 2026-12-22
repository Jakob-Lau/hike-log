package io.github.jakoblau.hikelog

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.random.Random

/** @property retry whether another attempt can help without the user changing anything */
class SheetsException(message: String, val retry: Boolean) : Exception(message)

/** Reads and writes one spreadsheet through the Google Sheets API. */
class SheetsApi(
    private val spreadsheetId: String,
    private val accessToken: () -> String,
    private val onTokenRejected: (String) -> Unit = {},
    private val baseUrl: String = "https://sheets.googleapis.com/v4/spreadsheets",
) {
    fun read(): Spreadsheet = Spreadsheet.parse(call("GET", "?fields=" + URLEncoder.encode(Spreadsheet.FIELDS, "UTF-8"), null))

    /** Saves a hike once, even if it is called again after a lost answer. */
    fun save(hike: Hike) {
        val spreadsheet = read()
        if (spreadsheet.contains(hike.id)) return
        val usedIds = spreadsheet.sheets.map { it.id }.toSet()
        val newSheetId = generateSequence { Random.nextInt(1, Int.MAX_VALUE) }.first { it !in usedIds }
        call("POST", ":batchUpdate", Layout.changes(spreadsheet, hike, newSheetId))
    }

    /** Carries out a change once, even if it is called again after a lost answer. */
    fun save(edit: SheetEdit) {
        Layout.changes(read(), edit)?.let { call("POST", ":batchUpdate", it) }
    }

    private fun call(method: String, path: String, body: JSONObject?): JSONObject {
        val token = accessToken()
        try {
            val connection = URL("$baseUrl/$spreadsheetId$path").openConnection() as HttpURLConnection
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = connection.responseCode
            val answer = (if (code < 400) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().decodeToString() } ?: ""
            connection.disconnect()
            if (code == HttpURLConnection.HTTP_OK) return JSONObject(answer)
            if (code == HttpURLConnection.HTTP_UNAUTHORIZED) onTokenRejected(token)
            throw failure(code, answer)
        } catch (e: IOException) {
            throw SheetsException("No connection, or Google can't be reached.", retry = true)
        } catch (e: JSONException) {
            throw SheetsException("Google sent an unexpected answer.", retry = true)
        }
    }

    private fun failure(code: Int, answer: String): SheetsException {
        val detail = runCatching { JSONObject(answer).getJSONObject("error").getString("message") }.getOrDefault("code $code")
        return when (code) {
            401 -> SheetsException("The Google sign-in has expired.", retry = true)
            404 -> SheetsException("The spreadsheet was not found. Choose it again in the settings.", retry = false)
            429 -> SheetsException("Google is receiving too many requests.", retry = true)
            in 500..599 -> SheetsException("Google Sheets is not available at the moment.", retry = true)
            else -> SheetsException("Google Sheets refused the request: $detail", retry = false)
        }
    }
}
