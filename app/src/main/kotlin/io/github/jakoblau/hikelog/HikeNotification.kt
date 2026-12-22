package io.github.jakoblau.hikelog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import java.time.ZoneId

/** Shows the running hike on the lock screen. A tap sets a waypoint and asks for its title, the button sets one without. */
object HikeNotification {
    const val ID = 1
    private const val CHANNEL = "hike"

    /** Asks Android 16 and later to show the notification as a live update. Older versions ignore it. */
    private const val REQUEST_LIVE_UPDATE = "android.requestPromotedOngoing"

    fun isAllowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Shows the running hike as it is now, or removes the notification if there is none. */
    fun update(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val hike = HikeStore.get(context).running()
        if (hike == null) manager.cancel(ID) else manager.notify(ID, build(context, hike))
    }

    /** Without a [hike] it is only visible for the moment until the service has ended. */
    fun build(context: Context, hike: Hike?): Notification {
        createChannel(context)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.accent))
            .setContentTitle(hike?.mountain?.ifBlank { null } ?: "Hike in progress")
            .setContentText(hike?.let(::text) ?: "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            // The lock screen shows it in full, otherwise the button would be missing there.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addExtras(Bundle().apply { putBoolean(REQUEST_LIVE_UPDATE, true) })
        if (hike != null) {
            // Android opens this above the lock screen. For a button that opens a screen, it would ask to unlock the phone.
            val addWithTitle = Intent(context, TitleActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            builder.setContentIntent(PendingIntent.getActivity(context, 0, addWithTitle, PendingIntent.FLAG_IMMUTABLE))
                .setStyle(Notification.BigTextStyle().bigText("${text(hike)}\nTap here for a waypoint with a title"))
            // The button works without unlocking the phone, because it starts a service and does not open the app.
            val add = PendingIntent.getForegroundService(
                context, 0, Intent(context, WaypointService::class.java).setAction(WaypointService.ADD), PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_notification), "Waypoint now", add).build())
        }
        val start = hike?.points?.firstOrNull { it.time != null }
        if (start != null) {
            builder.setWhen(start.date.atTime(start.time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
                .setShowWhen(true).setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
        }
        return builder.build()
    }

    private fun text(hike: Hike): String {
        val timed = hike.points.filter { it.time != null }
        val last = timed.lastOrNull() ?: return "No waypoints yet"
        val position = when {
            last.position != null -> "position saved"
            WaypointService.isLocating(last.id) -> "getting the position …"
            else -> "no position"
        }
        return "${timed.size}. ${last.timeText()} ${last.text}".trim() + " · $position"
    }

    private fun createChannel(context: Context) {
        // Default importance keeps it on the lock screen. It stays silent all the same.
        val channel = NotificationChannel(CHANNEL, "Hike in progress", NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        channel.enableVibration(false)
        channel.setShowBadge(false)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
