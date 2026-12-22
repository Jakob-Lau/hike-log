package io.github.jakoblau.hikelog

import java.util.Locale
import kotlin.math.roundToLong

/** A position in degrees, rounded to about one metre so that it survives being written as text. */
class GeoPoint(latitude: Double, longitude: Double) {
    val latitude = rounded(latitude)
    val longitude = rounded(longitude)

    override fun equals(other: Any?) = other is GeoPoint && other.latitude == latitude && other.longitude == longitude
    override fun hashCode() = 31 * latitude.hashCode() + longitude.hashCode()

    /** The form in which positions stand in the spreadsheet, such as "47.50123, 10.51234". */
    override fun toString(): String = String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude)

    companion object {
        private val TEXT = Regex("""\s*(-?\d{1,2}(?:\.\d+)?)\s*[,; ]\s*(-?\d{1,3}(?:\.\d+)?)\s*""")

        fun parse(text: String): GeoPoint? = TEXT.matchEntire(text)?.destructured?.let { (latitude, longitude) ->
            GeoPoint(latitude.toDouble(), longitude.toDouble()).takeIf { it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
        }

        private fun rounded(degrees: Double) = (degrees * 100_000).roundToLong() / 100_000.0
    }
}
