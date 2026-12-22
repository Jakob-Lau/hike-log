package io.github.jakoblau.hikelog

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock

/**
 * Follows the position while a hike is on the screen, and adds it to waypoints. Often the first position only arrives
 * some seconds after the tap, so a new waypoint waits for it.
 */
class Locator(private val context: Context, private val onPosition: (hikeId: String, pointId: String, GeoPoint) -> Unit) : LocationListener {
    private class Waiting(val hikeId: String, val pointId: String, val since: Long, var accuracy: Float = MAX_ACCURACY_M)

    private val manager = context.getSystemService(LocationManager::class.java)
    private val waiting = mutableListOf<Waiting>()
    private var last: Location? = null
    private var running = false

    /** Called when a position arrives or [isWaitingFor] changes. */
    var onChange: () -> Unit = {}

    val isAllowed: Boolean get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val isSwitchedOn: Boolean get() = manager.isProviderEnabled(LocationManager.GPS_PROVIDER)

    @SuppressLint("MissingPermission")
    fun start() {
        if (running || !isAllowed) return
        running = true
        val providers = listOfNotNull(
            LocationManager.GPS_PROVIDER,
            if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null,
        )
        providers.filter { it in manager.allProviders }.forEach { manager.requestLocationUpdates(it, 1000, 0f, this, Looper.getMainLooper()) }
    }

    fun stop() {
        if (!running) return
        running = false
        manager.removeUpdates(this)
        waiting.clear()
    }

    /** Adds the position to a waypoint that was set just now. */
    fun locate(hikeId: String, pointId: String) {
        if (!running) return
        waiting += Waiting(hikeId, pointId, SystemClock.elapsedRealtime())
        last?.takeIf { age(it) <= RECENT_MS }?.let(::use)
    }

    fun isWaitingFor(pointId: String): Boolean = waiting.any { it.pointId == pointId && it.accuracy == MAX_ACCURACY_M && !isOver(it) }

    fun forget(pointId: String) {
        waiting.removeAll { it.pointId == pointId }
    }

    override fun onLocationChanged(location: Location) {
        last = location
        use(location)
    }

    private fun use(location: Location) {
        val accuracy = if (location.hasAccuracy()) location.accuracy else return
        waiting.removeAll(::isOver)
        waiting.toList().filter { accuracy < it.accuracy }.forEach {
            it.accuracy = accuracy
            onPosition(it.hikeId, it.pointId, GeoPoint(location.latitude, location.longitude))
        }
        waiting.removeAll { it.accuracy <= GOOD_ACCURACY_M }
        onChange()
    }

    /** A first position may take a while, but improving it only makes sense while the hiker is still close by. */
    private fun isOver(waypoint: Waiting): Boolean =
        SystemClock.elapsedRealtime() - waypoint.since > if (waypoint.accuracy == MAX_ACCURACY_M) FIRST_POSITION_MS else IMPROVE_MS

    private fun age(location: Location) = SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000

    override fun onProviderEnabled(provider: String) = onChange()
    override fun onProviderDisabled(provider: String) = onChange()

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    private companion object {
        const val MAX_ACCURACY_M = 100f
        const val GOOD_ACCURACY_M = 12f
        const val RECENT_MS = 10_000L
        const val IMPROVE_MS = 20_000L
        const val FIRST_POSITION_MS = 120_000L
    }
}
