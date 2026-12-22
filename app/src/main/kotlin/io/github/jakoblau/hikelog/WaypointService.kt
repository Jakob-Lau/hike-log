package io.github.jakoblau.hikelog

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * Sets waypoints from the notification and finds their positions, also while the phone is locked. It only runs for the
 * few seconds that this takes.
 */
class WaypointService : Service() {
    private lateinit var store: HikeStore
    private lateinit var locator: Locator
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        store = HikeStore.get(this)
        locator = Locator(
            this,
            onPosition = { hikeId, pointId, position ->
                store.update(hikeId) { hike -> hike.copy(points = hike.points.map { if (it.id == pointId) it.copy(position = position) else it }) }
                HikeNotification.update(this)
            },
            onDone = ::finish,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        active = this
        // Android requires this first, whatever happens next.
        startInForeground()
        when (intent?.action) {
            ADD -> store.running()?.let { hike -> addWaypoint(this)?.let { locator.locate(hike.id, it.id) } }
            LOCATE -> locator.locate(intent.getStringExtra(HIKE_ID) ?: "", intent.getStringExtra(POINT_ID) ?: "")
        }
        if (locator.isIdle) finish() else refresh()
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val notification = HikeNotification.build(this, store.running())
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(HikeNotification.ID, notification)
            return
        }
        try {
            startForeground(HikeNotification.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT < 34) throw e
            // Android 14 and later refuse this type without access to the location.
            startForeground(HikeNotification.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        }
    }

    private fun finish() {
        stopForeground(if (store.running() == null) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        active = null
        // Keeps running if another waypoint has been set in this very moment.
        stopSelf(lastStartId)
        refresh()
    }

    private fun refresh() {
        HikeNotification.update(this)
        store.onChange?.invoke()
    }

    /** Only happens if Android wants the service to end early. */
    override fun onTimeout(startId: Int) {
        locator.stop()
        finish()
    }

    override fun onDestroy() {
        locator.stop()
        if (active === this) active = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ADD = "io.github.jakoblau.hikelog.ADD_WAYPOINT"
        private const val LOCATE = "io.github.jakoblau.hikelog.LOCATE_WAYPOINT"
        private const val HIKE_ID = "hikeId"
        private const val POINT_ID = "pointId"
        private const val PAUSE_MS = 3_000L

        private var active: WaypointService? = null
        private var lastAdded = -PAUSE_MS

        /** Adds a waypoint without a title to the running hike. Returns null if there is no hike, or right after the last one. */
        fun addWaypoint(context: Context): Waypoint? {
            val store = HikeStore.get(context)
            val hike = store.running() ?: return null
            // A second tap right after the first one is an accident.
            if (SystemClock.elapsedRealtime() - lastAdded < PAUSE_MS) return null
            lastAdded = SystemClock.elapsedRealtime()
            val point = Waypoint(LocalDate.now(), LocalTime.now().truncatedTo(ChronoUnit.MINUTES), "")
            store.update(hike.id) { it.with(point) }
            context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
            return point
        }

        /** Finds the position of a waypoint that was set in the app, even if the phone is locked right after. */
        fun locate(context: Context, hikeId: String, pointId: String) {
            if (!Locator.isAllowed(context) || !Locator.isSwitchedOn(context)) return
            context.startForegroundService(
                Intent(context, WaypointService::class.java).setAction(LOCATE).putExtra(HIKE_ID, hikeId).putExtra(POINT_ID, pointId),
            )
        }

        fun isLocating(pointId: String): Boolean = active?.locator?.isWaitingFor(pointId) == true

        fun forget(pointId: String) {
            active?.locator?.forget(pointId)
        }
    }
}
