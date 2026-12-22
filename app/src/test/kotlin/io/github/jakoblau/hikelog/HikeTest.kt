package io.github.jakoblau.hikelog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class HikeTest {
    private val day = LocalDate.of(2025, 7, 18)
    private fun point(time: String?, text: String, date: LocalDate = day) = Waypoint(date, time?.let(LocalTime::parse), text)
    private fun hike(vararg points: Waypoint) = points.fold(Hike(started = day)) { hike, point -> hike.with(point) }
    private fun Hike.texts() = points.map { it.text }

    @Test
    fun `a point added later is sorted by time`() {
        assertEquals(listOf("a", "remark", "b", "c"), hike(point("07:15", "a"), point(null, "remark"), point("10:00", "c"), point("09:00", "b")).texts())
    }

    @Test
    fun `changing the time moves a point, changing the text does not`() {
        val a = point("08:00", "a")
        val hike = hike(a, point("09:00", "b"))
        assertEquals(listOf("b", "a"), hike.replacing(a.copy(time = LocalTime.of(9, 30))).texts())
        assertEquals(listOf("new", "b"), hike.replacing(a.copy(text = "new")).texts())
    }

    @Test
    fun `walking time ignores the drive and is rounded to quarters`() {
        val timed = hike(point("04:35", "Abfahrt"), point("07:15", "los 1106 m"), point("13:40", "Gipfel an")).points
        assertEquals(1, Rules.suggestedStart(timed))
        assertEquals(6.5, Rules.hoursBetween(timed[1], timed[2])!!, 0.0)
        assertNull(Rules.hoursBetween(timed[2], timed[1]))
    }

    @Test
    fun `numbers accept comma and dot`() {
        assertEquals(12.5, Rules.parseNumber("12,5")!!, 0.0)
        assertEquals(12.5, Rules.parseNumber("12.5")!!, 0.0)
        assertNull(Rules.parseNumber("abc"))
        assertEquals("900", Rules.formatNumber(900.0))
    }

    @Test
    fun `stored hikes are read back unchanged`() {
        val hike = hike(point("07:15", "los"), point(null, "\"ß\" & more"))
            .copy(mountain = "Säuling", distanceKm = 9.55, status = Status.FAILED, message = "m")
        assertEquals(hike, HikeJson.read(JSONObject(HikeJson.write(hike).toString())))
    }

    @Test
    fun `upload groups points by day`() {
        val request = HikeJson.uploadRequest(hike(point("07:15", "a"), point("06:00", "b", day.plusDays(1))), "key")
        val days = request.getJSONObject("hike").getJSONArray("days")
        assertEquals(2, days.length())
        assertEquals("07:15", days.getJSONObject(0).getJSONArray("points").getJSONObject(0).getString("time"))
    }

    @Test
    fun `only deployed web app urls are accepted`() {
        assertTrue(Rules.isWebAppUrl("https://script.google.com/macros/s/AKfy_c-b/exec"))
        assertFalse(Rules.isWebAppUrl("https://script.google.com/macros/s/AKfy/dev"))
        assertFalse(Rules.isWebAppUrl("https://example.com/macros/s/AKfy/exec"))
    }
}
