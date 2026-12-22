package io.github.jakoblau.hikelog

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/** Web Mercator: the whole world as a square from 0 to 1. */
object Mercator {
    fun x(point: GeoPoint): Double = (point.longitude + 180) / 360
    fun y(point: GeoPoint): Double = (1 - asinh(tan(Math.toRadians(point.latitude))) / PI) / 2
    fun point(x: Double, y: Double) = GeoPoint(Math.toDegrees(atan(sinh(PI * (1 - 2 * y)))), x * 360 - 180)
}

/** A map with numbered waypoints and the line between them. */
class MapView(context: Context) : View(context) {
    /** @property number what the marker shows, the same as in the list of waypoints */
    data class Marker(val number: Int, val position: GeoPoint)

    var markers: List<Marker> = emptyList()
        set(value) { field = value; invalidate() }
    var selected: Int? = null
        set(value) { field = value; invalidate() }

    /** Shows a cross in the middle, for choosing a position. */
    var choosing = false
        set(value) { field = value; invalidate() }
    var style = MapStyle.HIKING
        set(value) { field = value; zoom = zoom.coerceAtMost(maxZoom()); invalidate() }
    var onMarkerTap: (Int) -> Unit = {}

    private val tiles = Tiles(context) { invalidate() }
    private val density = resources.displayMetrics.density
    private val tileSize = 256 * maxOf(1f, density / 1.5f)
    private var centerX = Mercator.x(DEFAULT_CENTER)
    private var centerY = Mercator.y(DEFAULT_CENTER)
    private var zoom = DEFAULT_ZOOM
    private var pointsToFit: List<GeoPoint> = emptyList()

    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val background = Paint().apply { color = 0xFFE8E8E0.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val source = Rect()
    private val target = RectF()

    val center: GeoPoint get() = Mercator.point(centerX, centerY)

    fun moveTo(point: GeoPoint, minZoom: Double = zoom) {
        pointsToFit = emptyList()
        centerX = Mercator.x(point)
        centerY = Mercator.y(point)
        zoom = maxOf(zoom, minZoom).coerceAtMost(maxZoom())
        invalidate()
    }

    /** Shows all [points], as soon as the size of the map is known. */
    fun fit(points: List<GeoPoint>) {
        pointsToFit = points
        if (width > 0) fitNow()
    }

    fun zoomBy(levels: Double) = zoomAt(width / 2f, height / 2f, levels)

    private fun fitNow() {
        val points = pointsToFit.ifEmpty { return }
        pointsToFit = emptyList()
        val xs = points.map(Mercator::x)
        val ys = points.map(Mercator::y)
        centerX = (xs.min() + xs.max()) / 2
        centerY = (ys.min() + ys.max()) / 2
        val margin = 48 * density
        val fitting = minOf(
            log2((width - 2 * margin).coerceAtLeast(1f) / (xs.max() - xs.min()).coerceAtLeast(1e-9) / tileSize),
            log2((height - 2 * margin).coerceAtLeast(1f) / (ys.max() - ys.min()).coerceAtLeast(1e-9) / tileSize),
        )
        zoom = fitting.coerceIn(MIN_ZOOM, 16.0)
        invalidate()
    }

    private fun maxZoom() = style.maxLevel + 1.0
    private fun worldSize() = tileSize * 2.0.pow(zoom)
    private fun screenX(x: Double) = ((x - centerX) * worldSize() + width / 2.0).toFloat()
    private fun screenY(y: Double) = ((y - centerY) * worldSize() + height / 2.0).toFloat()

    private fun moveBy(dx: Float, dy: Float) {
        centerX = (centerX + dx / worldSize()).coerceIn(0.0, 1.0)
        centerY = (centerY + dy / worldSize()).coerceIn(0.0, 1.0)
        invalidate()
    }

    /** Keeps the place under the finger where it is. */
    private fun zoomAt(x: Float, y: Float, levels: Double) {
        val before = worldSize()
        zoom = (zoom + levels).coerceIn(MIN_ZOOM, maxZoom())
        val change = 1 / before - 1 / worldSize()
        centerX = (centerX + (x - width / 2) * change).coerceIn(0.0, 1.0)
        centerY = (centerY + (y - height / 2) * change).coerceIn(0.0, 1.0)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = fitNow()

    override fun onDetachedFromWindow() {
        tiles.close()
        super.onDetachedFromWindow()
    }

    // ---------- Drawing ----------

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)
        drawTiles(canvas)
        drawRoute(canvas)
        if (choosing) drawCross(canvas)
        drawAttribution(canvas)
    }

    private fun drawTiles(canvas: Canvas) {
        val level = floor(zoom + 0.25).toInt().coerceIn(MIN_ZOOM.toInt(), style.maxLevel)
        val count = 1 shl level
        val size = worldSize() / count
        val left = centerX * count - width / 2.0 / size
        val top = centerY * count - height / 2.0 / size
        val columns = floor(left).toInt().coerceAtLeast(0)..floor(left + width / size).toInt().coerceAtMost(count - 1)
        val rows = floor(top).toInt().coerceAtLeast(0)..floor(top + height / size).toInt().coerceAtMost(count - 1)
        val visible = rows.flatMap { y -> columns.map { x -> Tile(style, level, x, y) } }
        visible.forEach { tile ->
            val x = ((tile.x - left) * size).toFloat()
            val y = ((tile.y - top) * size).toFloat()
            // Half a pixel more hides the gaps between the images.
            target.set(x, y, x + size.toFloat() + 0.5f, y + size.toFloat() + 0.5f)
            drawTile(canvas, tile)
        }
        tiles.show(visible.toSet())
    }

    /** Until an image has arrived, the matching part of a coarser one is enlarged. */
    private fun drawTile(canvas: Canvas, tile: Tile) {
        for (up in 0..minOf(5, tile.level)) {
            val bitmap = tiles.cached(Tile(tile.style, tile.level - up, tile.x shr up, tile.y shr up)) ?: continue
            val part = bitmap.width shr up
            val column = tile.x and ((1 shl up) - 1)
            val row = tile.y and ((1 shl up) - 1)
            source.set(column * part, row * part, (column + 1) * part, (row + 1) * part)
            canvas.drawBitmap(bitmap, source, target, image)
            return
        }
    }

    private fun drawRoute(canvas: Canvas) {
        val path = Path()
        markers.forEachIndexed { i, marker ->
            val x = screenX(Mercator.x(marker.position))
            val y = screenY(Mercator.y(marker.position))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        line.color = WHITE
        line.strokeWidth = 6 * density
        canvas.drawPath(path, line)
        line.color = ROUTE
        line.strokeWidth = 3 * density
        canvas.drawPath(path, line)
        // The selected marker is drawn last, so that no other one covers it.
        markers.sortedBy { it.number == selected }.forEach { marker ->
            val x = screenX(Mercator.x(marker.position))
            val y = screenY(Mercator.y(marker.position))
            val radius = (if (marker.number == selected) 16 else 12) * density
            fill.color = WHITE
            canvas.drawCircle(x, y, radius + 2 * density, fill)
            fill.color = if (marker.number == selected) SELECTED else ROUTE
            canvas.drawCircle(x, y, radius, fill)
            text.color = WHITE
            text.textSize = radius
            canvas.drawText(marker.number.toString(), x, y - (text.ascent() + text.descent()) / 2, text)
        }
    }

    private fun drawCross(canvas: Canvas) {
        val x = width / 2f
        val y = height / 2f
        // The number of a marker in the middle stays readable.
        val gap = 19 * density
        val length = 40 * density
        listOf(WHITE to 6f, CROSS to 3f).forEach { (color, thickness) ->
            line.color = color
            line.strokeWidth = thickness * density
            canvas.drawLine(x - length, y, x - gap, y, line)
            canvas.drawLine(x + gap, y, x + length, y, line)
            canvas.drawLine(x, y - length, x, y - gap, line)
            canvas.drawLine(x, y + gap, x, y + length, line)
        }
    }

    private fun drawAttribution(canvas: Canvas) {
        text.textSize = 10 * density
        val padding = 4 * density
        val textWidth = text.measureText(style.attribution)
        fill.color = 0xCCFFFFFF.toInt()
        canvas.drawRect(width - textWidth - 2 * padding, height - text.textSize - 2 * padding, width.toFloat(), height.toFloat(), fill)
        text.color = 0xFF333333.toInt()
        canvas.drawText(style.attribution, width - textWidth / 2 - padding, height - padding - text.descent() / 2, text)
    }

    // ---------- Touch ----------

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            moveBy(distanceX, distanceY)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomAt(e.x, e.y, 1.0)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            performClick()
            markers.map { it to hypot(screenX(Mercator.x(it.position)) - e.x, screenY(Mercator.y(it.position)) - e.y) }
                .filter { it.second < 28 * density }.minByOrNull { it.second }?.let { onMarkerTap(it.first.number) }
            return true
        }
    })

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAt(detector.focusX, detector.focusY, log2(detector.scaleFactor.toDouble()))
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    private companion object {
        const val MIN_ZOOM = 3.0
        const val DEFAULT_ZOOM = 9.0

        /** The Allgäu Alps, for hikes without any position. */
        val DEFAULT_CENTER = GeoPoint(47.45, 10.35)
        const val WHITE = 0xFFFFFFFF.toInt()
        const val ROUTE = 0xFF1F5F3F.toInt()
        const val CROSS = 0xFF202020.toInt()
        const val SELECTED = 0xFFC62828.toInt()
    }
}
