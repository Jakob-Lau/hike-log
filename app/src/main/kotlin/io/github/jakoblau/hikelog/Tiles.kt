package io.github.jakoblau.hikelog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class MapStyle(val title: String, val url: String, val maxLevel: Int, val attribution: String) {
    HIKING(
        "Hiking map", "https://tile.opentopomap.org/%d/%d/%d.png", 17,
        "© OpenStreetMap contributors, SRTM · © OpenTopoMap (CC-BY-SA)",
    ),
    STREETS("Street map", "https://tile.openstreetmap.org/%d/%d/%d.png", 19, "© OpenStreetMap contributors"),
}

data class Tile(val style: MapStyle, val level: Int, val x: Int, val y: Int)

/** Loads the map images that are on the screen. Images stay on the phone for a while, as the map services ask for. */
class Tiles(context: Context, private val onLoaded: () -> Unit) {
    private val directory = File(context.cacheDir, "tiles")
    private val userAgent = "hike-log/${AppUpdate.installedVersion(context)} (+https://github.com/Jakob-Lau/hike-log)"
    private val memory = object : LruCache<Tile, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: Tile, value: Bitmap) = value.byteCount
    }
    private val loader = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** Only used on the main thread. */
    private val requested = mutableSetOf<Tile>()

    @Volatile
    private var visible: Set<Tile> = emptySet()

    init {
        loader.execute(::removeOldFiles)
    }

    fun cached(tile: Tile): Bitmap? = memory.get(tile)

    /** Loads the tiles that are missing. Those that have left the screen by the time it is their turn are skipped. */
    fun show(tiles: Set<Tile>) {
        visible = tiles
        tiles.filter { memory.get(it) == null && requested.add(it) }.forEach { tile ->
            loader.execute {
                val bitmap = if (tile in visible) load(tile) else null
                main.post {
                    if (bitmap != null) {
                        memory.put(tile, bitmap)
                        requested -= tile
                        onLoaded()
                    } else {
                        // Without a connection, wait before the next attempt.
                        main.postDelayed({ requested -= tile; onLoaded() }, if (tile in visible) RETRY_MS else 0)
                    }
                }
            }
        }
    }

    fun close() {
        loader.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    private fun load(tile: Tile): Bitmap? {
        val file = File(directory, "${tile.style}/${tile.level}/${tile.x}/${tile.y}.png")
        val age = System.currentTimeMillis() - file.lastModified()
        if (isOnline && (!file.exists() || age > FRESH_MS)) {
            try {
                download(tile, file)
            } catch (e: IOException) {
                // An old image is better than none.
            }
        }
        return if (file.exists()) BitmapFactory.decodeFile(file.path) else null
    }

    private fun download(tile: Tile, file: File) {
        val connection = URL(tile.style.url.format(tile.level, tile.x, tile.y)).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", userAgent)
        if (file.exists()) connection.ifModifiedSince = file.lastModified()
        try {
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK -> {
                    file.parentFile?.mkdirs()
                    val part = File.createTempFile("tile", null, file.parentFile)
                    try {
                        connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
                        part.renameTo(file)
                    } finally {
                        part.delete()
                    }
                }
                HttpURLConnection.HTTP_NOT_MODIFIED -> file.setLastModified(System.currentTimeMillis())
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun removeOldFiles() {
        val files = directory.walkBottomUp().filter { it.isFile }.sortedByDescending { it.lastModified() }.toList()
        var size = 0L
        files.forEach { file ->
            size += file.length()
            if (size > MAX_BYTES) file.delete()
        }
    }

    companion object {
        /** Switched off in tests, which must not load anything from the map services. */
        @Volatile
        var isOnline = true

        private val FRESH_MS = TimeUnit.DAYS.toMillis(14)
        private const val RETRY_MS = 15_000L
        private const val MAX_BYTES = 100L * 1024 * 1024
    }
}
