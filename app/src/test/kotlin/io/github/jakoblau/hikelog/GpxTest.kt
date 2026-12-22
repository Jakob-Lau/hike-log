package io.github.jakoblau.hikelog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.xml.parsers.DocumentBuilderFactory

class GpxTest {
    private val start = GeoPoint(47.50123, 10.51234)
    private val morning = ZonedDateTime.of(2026, 7, 18, 7, 15, 0, 0, ZoneId.of("Europe/Berlin"))

    @Test
    fun `contains named waypoints and a track`() {
        val gpx = Gpx.write("Säuling & <Co>", listOf(Gpx.Point("07:15 los", start, morning), Gpx.Point("an", GeoPoint(47.6, 10.6), morning.plusHours(2))))
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.byteInputStream())
        assertEquals(2, document.getElementsByTagName("wpt").length)
        assertEquals(2, document.getElementsByTagName("trkpt").length)
        assertEquals("47.50123", document.getElementsByTagName("trkpt").item(0).attributes.getNamedItem("lat").nodeValue)
        assertEquals("Säuling & <Co>", document.getElementsByTagName("trk").item(0).firstChild.textContent)
        assertTrue(gpx.contains("<time>2026-07-18T05:15:00Z</time>"))
    }

    @Test
    fun `the track has times only if all points have one`() {
        val gpx = Gpx.write("x", listOf(Gpx.Point("a", start, morning), Gpx.Point("b", start, null)))
        assertFalse(gpx.substringAfter("<trk>").contains("<time>"))
    }

    @Test
    fun `positions are read as they are written`() {
        assertEquals(start, GeoPoint.parse(start.toString()))
        assertEquals(GeoPoint(-1.0, 10.0), GeoPoint.parse(" -1;10 "))
        listOf("", "GPS 18.07.2026", "95, 10", "47.5").forEach { assertNull(it, GeoPoint.parse(it)) }
    }

    @Test
    fun `map coordinates can be converted back`() {
        assertEquals(start, Mercator.point(Mercator.x(start), Mercator.y(start)))
        // Known tile of the centre of Berlin.
        val berlin = GeoPoint(52.52, 13.405)
        assertEquals(550 to 335, (Mercator.x(berlin) * 1024).toInt() to (Mercator.y(berlin) * 1024).toInt())
    }
}
