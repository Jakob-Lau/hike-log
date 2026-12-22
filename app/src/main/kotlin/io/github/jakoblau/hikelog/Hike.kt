package io.github.jakoblau.hikelog

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToInt

private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** An entry made on the way. Without a [time] it is a plain remark. */
data class Waypoint(
    val date: LocalDate,
    val time: LocalTime?,
    val text: String,
    val id: String = UUID.randomUUID().toString(),
) {
    fun timeText(): String = time?.format(TIME) ?: ""
}

enum class Status { RUNNING, PENDING, FAILED, UPLOADED }

data class Hike(
    val id: String = UUID.randomUUID().toString(),
    val started: LocalDate,
    val mountain: String = "",
    val area: String = "",
    val participants: String = "",
    val distanceKm: Double? = null,
    val ascentM: Double? = null,
    val hours: Double? = null,
    val notes: String = "",
    val points: List<Waypoint> = emptyList(),
    val status: Status = Status.RUNNING,
    val message: String = "",
) {
    /** Inserts a point in chronological order. A remark goes to the end of its day. */
    fun with(point: Waypoint): Hike {
        val index = if (point.time == null) {
            points.indexOfLast { it.date <= point.date } + 1
        } else {
            val at = point.date.atTime(point.time)
            points.indexOfFirst { it.time != null && it.date.atTime(it.time) > at }.let { if (it < 0) points.size else it }
        }
        return copy(points = points.toMutableList().apply { add(index, point) })
    }

    fun without(pointId: String): Hike = copy(points = points.filter { it.id != pointId })

    fun replacing(point: Waypoint): Hike {
        val old = points.first { it.id == point.id }
        return if (old.time == point.time && old.date == point.date) {
            copy(points = points.map { if (it.id == point.id) point else it })
        } else {
            without(point.id).with(point)
        }
    }

    fun days(): List<LocalDate> = points.map { it.date }.distinct().sorted().ifEmpty { listOf(started) }

    fun title(): String = mountain.ifBlank { "Unnamed hike" }
}

object Rules {
    // Waypoints are often written in German, so both languages count.
    private val START = Regex("""\b(los|abmarsch|start|started)\b""", RegexOption.IGNORE_CASE)

    /** The drive there does not count, so walking starts at the first "los" or "start". */
    fun suggestedStart(timed: List<Waypoint>): Int =
        timed.indexOfFirst { START.containsMatchIn(it.text) }.coerceAtLeast(0)

    /** Hours between two points, rounded to a quarter of an hour. */
    fun hoursBetween(from: Waypoint, to: Waypoint): Double? {
        val a = LocalDateTime.of(from.date, from.time ?: return null)
        val b = LocalDateTime.of(to.date, to.time ?: return null)
        val minutes = ChronoUnit.MINUTES.between(a, b)
        return if (minutes <= 0) null else (minutes / 15.0).roundToInt() / 4.0
    }

    /** Accepts both decimal separators. */
    fun parseNumber(input: String): Double? =
        input.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

    fun formatNumber(value: Double?): String = when {
        value == null -> ""
        value == floor(value) && value < 1e9 -> value.toLong().toString()
        else -> value.toString()
    }

    fun isWebAppUrl(url: String): Boolean =
        Regex("""https://script\.google\.com/(a/[^/]+/)?macros/s/[\w-]+/exec""").matches(url.trim()) ||
            Regex("""https://script\.google\.com/a/macros/[^/]+/s/[\w-]+/exec""").matches(url.trim())
}

object HikeJson {
    fun write(hike: Hike): JSONObject = JSONObject()
        .put("id", hike.id).put("started", hike.started.toString())
        .put("mountain", hike.mountain).put("area", hike.area).put("participants", hike.participants)
        .put("distanceKm", hike.distanceKm ?: JSONObject.NULL)
        .put("ascentM", hike.ascentM ?: JSONObject.NULL)
        .put("hours", hike.hours ?: JSONObject.NULL)
        .put("notes", hike.notes).put("status", hike.status.name).put("message", hike.message)
        .put("points", JSONArray(hike.points.map {
            JSONObject().put("id", it.id).put("date", it.date.toString())
                .put("time", it.time?.format(TIME) ?: JSONObject.NULL).put("text", it.text)
        }))

    fun read(json: JSONObject): Hike = Hike(
        id = json.getString("id"),
        started = LocalDate.parse(json.getString("started")),
        mountain = json.optString("mountain"),
        area = json.optString("area"),
        participants = json.optString("participants"),
        distanceKm = json.number("distanceKm"),
        ascentM = json.number("ascentM"),
        hours = json.number("hours"),
        notes = json.optString("notes"),
        status = Status.valueOf(json.getString("status")),
        message = json.optString("message"),
        points = json.getJSONArray("points").let { points ->
            (0 until points.length()).map { i ->
                val p = points.getJSONObject(i)
                Waypoint(
                    date = LocalDate.parse(p.getString("date")),
                    time = if (p.isNull("time")) null else LocalTime.parse(p.getString("time"), TIME),
                    text = p.getString("text"),
                    id = p.getString("id"),
                )
            }
        },
    )

    /** The request that HikeLog.gs expects, with the waypoints grouped by day. */
    fun uploadRequest(hike: Hike, key: String): JSONObject = JSONObject()
        .put("action", "hike").put("key", key)
        .put("hike", JSONObject()
            .put("id", hike.id).put("mountain", hike.mountain).put("area", hike.area).put("participants", hike.participants)
            .put("distanceKm", hike.distanceKm ?: JSONObject.NULL)
            .put("ascentM", hike.ascentM ?: JSONObject.NULL)
            .put("hours", hike.hours ?: JSONObject.NULL)
            .put("notes", hike.notes)
            .put("days", JSONArray(hike.days().map { day ->
                JSONObject().put("date", day.toString())
                    .put("points", JSONArray(hike.points.filter { it.date == day }.map {
                        JSONObject().put("time", it.time?.format(TIME) ?: JSONObject.NULL).put("text", it.text)
                    }))
            })))

    private fun JSONObject.number(name: String): Double? = if (isNull(name)) null else getDouble(name)
}
