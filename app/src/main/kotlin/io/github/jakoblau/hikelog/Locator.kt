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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Finds the position of waypoints that were set just now. To save battery, it only uses GPS until a waypoint has a good
 * position.
 *
 * @param onDone called when no waypoint is waiting any more
 */
class Locator(
    private val context: Context,
    private val onPosition: (hikeId: String, pointId: String, GeoPoint) -> Unit,
    private val onDone: () -> Unit,
) : LocationListener {
    private class Waiting(val hikeId: String, val pointId: String, val since: Long, var accuracy: Float = MAX_ACCURACY_M)

    private val manager = context.getSystemService(LocationManager::class.java)
    private val clock = Handler(Looper.getMainLooper())
    private val waiting = mutableListOf<Waiting>()
    private var running = false

    val isIdle: Boolean get() = waiting.isEmpty()

    @SuppressLint("MissingPermission")
    fun locate(hikeId: String, pointId: String) {
        if (!isAllowed(context) || !isSwitchedOn(context)) return
        waiting += Waiting(hikeId, pointId, SystemClock.elapsedRealtime())
        if (running) return
        running = true
        val providers = listOfNotNull(
            LocationManager.GPS_PROVIDER,
            if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null,
        )
        providers.filter { it in manager.allProviders }.forEach { manager.requestLocationUpdates(it, 1000, 0f, this, Looper.getMainLooper()) }
        clock.postDelayed(::giveUpOldOnes, CHECK_MS)
    }

    /** True until the waypoint has its first position. */
    fun isWaitingFor(pointId: String): Boolean = waiting.any { it.pointId == pointId && it.accuracy == MAX_ACCURACY_M }

    fun forget(pointId: String) = remove { it.pointId == pointId }

    fun stop() {
        if (!running) return
        running = false
        clock.removeCallbacksAndMessages(null)
        manager.removeUpdates(this)
        waiting.clear()
    }

    override fun onLocationChanged(location: Location) {
        // The phone may first report where it was a while ago.
        val age = SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000
        if (!location.hasAccuracy() || age > RECENT_MS) return
        waiting.toList().filter { location.accuracy < it.accuracy }.forEach {
            it.accuracy = location.accuracy
            onPosition(it.hikeId, it.pointId, GeoPoint(location.latitude, location.longitude))
        }
        remove { it.accuracy <= GOOD_ACCURACY_M }
    }

    private fun giveUpOldOnes() {
        val now = SystemClock.elapsedRealtime()
        // A first position may take a while, but improving it only makes sense while the hiker is still close by.
        remove { now - it.since > if (it.accuracy == MAX_ACCURACY_M) FIRST_POSITION_MS else IMPROVE_MS }
        if (running) clock.postDelayed(::giveUpOldOnes, CHECK_MS)
    }

    private fun remove(condition: (Waiting) -> Boolean) {
        if (waiting.removeAll(condition) && waiting.isEmpty()) {
            stop()
            onDone()
        }
    }

    // Older Android versions require these.
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    companion object {
        private const val MAX_ACCURACY_M = 100f
        private const val GOOD_ACCURACY_M = 12f
        private const val RECENT_MS = 10_000L
        private const val IMPROVE_MS = 20_000L
        private const val FIRST_POSITION_MS = 120_000L
        private const val CHECK_MS = 1_000L

        fun isAllowed(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun isSwitchedOn(context: Context): Boolean =
            context.getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER)
    }
}
