package io.github.jakoblau.hikelog

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** Hands a hike to other apps as a GPX file. */
object Gpx {
    class Point(val name: String, val position: GeoPoint, val time: ZonedDateTime?)

    private const val BERGFEX = "com.bergfex.tour"
    private const val TYPE = "application/gpx+xml"

    /** Contains the waypoints with their names, and a track that connects them. */
    fun write(title: String, points: List<Point>): String {
        fun time(point: Point) = point.time?.let { "<time>${it.toInstant().truncatedTo(ChronoUnit.SECONDS)}</time>" } ?: ""
        fun at(point: Point) = "lat=\"${point.position.latitude}\" lon=\"${point.position.longitude}\""
        // A track with times for only some of its points confuses other apps.
        val timed = points.all { it.time != null }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"Hike Log\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            points.forEach { append("<wpt ${at(it)}>${time(it)}<name>${escaped(it.name)}</name></wpt>\n") }
            append("<trk><name>${escaped(title)}</name><trkseg>\n")
            points.forEach { append("<trkpt ${at(it)}>${if (timed) time(it) else ""}</trkpt>\n") }
            append("</trkseg></trk>\n</gpx>\n")
        }
    }

    /** Opens the file in Bergfex. Returns false if Bergfex is missing or does not take the file. */
    fun openInBergfex(context: Context, file: File): Boolean {
        val uri = uri(context, file)
        val intents = listOf(TYPE, "application/octet-stream", "text/xml").flatMap { type ->
            listOf(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type), send(context, file).setType(type))
        }
        val intent = intents.map { it.setPackage(BERGFEX).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            .firstOrNull { it.resolveActivity(context.packageManager) != null } ?: return false
        context.startActivity(intent)
        return true
    }

    fun share(context: Context, file: File) = context.startActivity(Intent.createChooser(send(context, file), null))

    /** Only the last file is kept. */
    fun save(context: Context, title: String, points: List<Point>): File {
        val directory = File(context.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
        val name = title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().take(80).ifEmpty { "hike" }
        return File(directory, "$name.gpx").apply { writeText(write(title, points)) }
    }

    private fun send(context: Context, file: File): Intent = uri(context, file).let { uri ->
        Intent(Intent.ACTION_SEND).setType(TYPE).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // Without this, the receiving app may not read the file.
            .apply { clipData = ClipData.newRawUri(file.name, uri) }
    }

    private fun uri(context: Context, file: File) = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    private fun escaped(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace(Regex("[\\p{Cntrl}&&[^\n\t]]"), "")
}
