package io.github.jakoblau.hikelog

import android.Manifest
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/** Walks through a whole hike in the real interface and keeps a picture of every screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi")
class MainActivityTest {
    init {
        Tiles.isOnline = false
    }

    @Test
    fun `records, finishes and uploads a hike`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.window.decorView
        val store = HikeStore.get(activity)
        picture(root, "1-list")

        root.tap("Start a new hike")
        recordPoint(root, "Parkplatz", quickWord = "los")
        recordPoint(root, "Säuling", quickWord = "an")
        assertEquals(listOf("Parkplatz los", "Säuling an"), store.running()!!.points.map { it.text })
        root.tap("Remark")
        dialogView().descendants().filterIsInstance<EditText>().single().setText("steep and rocky")
        closeDialog()
        picture(root, "3-recording")

        root.tap("Finish")
        root.tap("Finish and upload")
        assertNotNull("a hike needs a mountain", store.running())
        root.field("Mountain").setText("Säuling")
        root.field("Distance in km").setText("12,5")
        picture(root, "4-finishing")
        root.tap("Back")
        root.tap("Finish")
        assertEquals("input survives going back", "Säuling", root.field("Mountain").text.toString())
        root.tap("Finish and upload")

        val hike = store.all().single()
        assertEquals(Status.PENDING, hike.status)
        assertEquals(12.5, hike.distanceKm!!, 0.0)
        assertEquals(1, activity.getSystemService(JobScheduler::class.java).allPendingJobs.size)

        store.spreadsheetId = "ID"
        assertTrue(UploadJob.uploadPending(store) { throw SheetsException("offline", retry = true) })
        assertEquals(Status.PENDING, store.all().single().status)
        assertFalse(UploadJob.uploadPending(store) { throw SheetsException("not found", retry = false) })
        assertEquals(Status.FAILED, store.all().single().status)
        root.tap("Säuling")
        picture(root, "5-details")
        listOf("Parkplatz los", "Säuling an", "steep and rocky").forEach { assertTrue("$it is visible", root.shows(it)) }
        root.tap("Upload now")
        UploadJob.uploadPending(store) {}
        ShadowLooper.idleMainLooper()
        assertTrue(root.texts().contains("Saved in the spreadsheet"))

        root.tap("Back")
        store.replaceSheetHikes(listOf(sheetHike("Säuling", hike.id), sheetHike("Iseler", null)))
        ShadowLooper.idleMainLooper()
        assertEquals("an uploaded hike is not listed twice", 1, root.texts().count { it == "Säuling" })
        root.tap("Iseler")
        listOf("26 Sep 2021", "10,33 km · 661 m ascent · 5 h", "Bahnfahrt").forEach { assertTrue("$it is visible", root.shows(it)) }
        picture(root, "7-spreadsheet-hike")
        root.tap("Edit")
        root.field("Participants").setText("Lisa")
        root.tap("Bahnfahrt")
        dialogView().descendants().filterIsInstance<EditText>().last().setText("Bergbahn")
        closeDialog()
        root.tap("Add waypoint or remark")
        dialogView().descendants().filterIsInstance<EditText>().forEachIndexed { i, field -> field.setText(listOf("9.45", "Einstieg")[i]) }
        picture(dialogView(), "10-entry")
        closeDialog()
        picture(root, "11-editing")
        root.tap("Save")
        val edit = store.pendingEdits().single()
        assertEquals("Lisa", edit.changed.participants)
        assertEquals(listOf(SheetEntry("09:00", "Bergbahn", source = 0), SheetEntry("", "nice weather", source = 1), SheetEntry("09:45", "Einstieg")), edit.changed.entries)
        assertTrue(root.shows("Bergbahn"))
        assertFalse(UploadJob.uploadEdits(store) { throw SheetsException("changed", retry = false) })
        ShadowLooper.idleMainLooper()
        picture(root, "12-edit-failed")
        root.tap("Try again")
        assertFalse(UploadJob.uploadEdits(store) {})
        ShadowLooper.idleMainLooper()
        assertFalse(root.texts().contains("Try again"))
        root.tap("Back")
        root.tap("Settings")
        picture(root, "6-settings")
        controller.pause().stop().destroy()
        store.delete(hike.id)
        store.disconnect()
    }

    @Test
    fun `saves positions and shows them on the map`() {
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val gps = shadowOf(application.getSystemService(LocationManager::class.java))
        gps.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val root = controller.get().window.decorView
        val store = HikeStore.get(controller.get())

        root.tap("Start a new hike")
        root.tap("Waypoint now")
        val locating = Robolectric.buildService(WaypointService::class.java, shadowOf(application).nextStartedService).create().startCommand(0, 1)
        ShadowLooper.idleMainLooper()
        assertTrue(dialogView().texts().any { it.startsWith("Getting the position") })
        gps.simulateLocation(location(47.5, 10.4, accuracy = 40f))
        // The app asks for at most one position per second.
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        gps.simulateLocation(location(47.50123, 10.41234, accuracy = 8f))
        ShadowLooper.idleMainLooper()
        assertTrue(dialogView().texts().contains("Position: 47.50123, 10.41234"))
        closeDialog()
        assertEquals(GeoPoint(47.50123, 10.41234), store.running()!!.points.single().position)
        assertTrue("GPS is off again", shadowOf(locating.get()).isStoppedBySelf)
        locating.destroy()

        root.tap("Waypoint now")
        closeDialog()
        root.tap("Map")
        // Starts with the first waypoint that has no position, which is the second one here.
        root.tap("Set positions")
        val map = root.descendants().filterIsInstance<MapView>().single()
        map.moveTo(GeoPoint(47.51, 10.43))
        root.tap("Set to the cross")
        assertEquals(GeoPoint(47.51, 10.43), store.running()!!.points.last().position)
        picture(root, "13-map-choosing")
        root.tap("Done")
        map.fit(map.markers.map { it.position })
        picture(root, "14-map")
        root.tap("Open in Bergfex")
        assertTrue(dialogView().texts().any { it.contains("GPX importieren") })
        ShadowDialog.getLatestDialog().dismiss()
        root.tap("Back")
        assertEquals(2, root.texts().count { it == "GPS" })
        store.delete(store.running()!!.id)

        // The position of an older hike becomes a change for the spreadsheet.
        store.spreadsheetId = "ID"
        store.replaceSheetHikes(listOf(sheetHike("Iseler", null)))
        controller.pause().stop().destroy()
        val second = Robolectric.buildActivity(MainActivity::class.java).setup()
        val list = second.get().window.decorView
        list.tap("Iseler")
        list.tap("Map")
        list.tap("Set positions")
        list.tap("Set to the cross")
        assertEquals(1, store.pendingEdits().single().changed.entries.count { it.position != null })
        second.pause().stop().destroy()
        store.disconnect()
    }

    @Test
    fun `sets a waypoint from the lock screen`() {
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS,
        )
        val gps = shadowOf(application.getSystemService(LocationManager::class.java))
        gps.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val notifications = shadowOf(application.getSystemService(NotificationManager::class.java))
        fun shown() = notifications.getNotification(HikeNotification.ID)
        fun text() = shown().extras.getCharSequence(Notification.EXTRA_TEXT).toString()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val store = HikeStore.get(controller.get())
        controller.get().window.decorView.tap("Start a new hike")
        assertEquals("No waypoints yet", text())
        // What Android documents for live updates. Its own check still follows older rules in the first version of SDK 36.
        val extras = shown().extras
        assertTrue(extras.getBoolean("android.requestPromotedOngoing"))
        assertTrue(shown().flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("Hike in progress", extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(Notification.BigTextStyle::class.java.name, extras.getString(Notification.EXTRA_TEMPLATE))
        assertFalse("live updates must not have their own color", extras.getBoolean(Notification.EXTRA_COLORIZED))
        controller.pause().stop()

        // The phone is locked now. The button starts the service.
        val button = shadowOf(shown().actions.single().actionIntent)
        assertTrue(button.isForegroundService)
        val service = Robolectric.buildService(WaypointService::class.java, button.savedIntent).create().startCommand(0, 1)
        assertTrue(text(), text().endsWith("getting the position …"))
        service.startCommand(0, 2)
        assertEquals("a double tap counts once", 1, store.running()!!.points.size)
        gps.simulateLocation(location(47.50123, 10.41234, accuracy = 8f))
        ShadowLooper.idleMainLooper()
        assertEquals(GeoPoint(47.50123, 10.41234), store.running()!!.points.single().position)
        assertTrue(text(), text().endsWith("position saved"))
        assertTrue(shadowOf(service.get()).isStoppedBySelf)

        // Without a signal, it gives up and leaves the waypoint without a position.
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        service.startCommand(0, 3)
        ShadowLooper.idleMainLooper(125, TimeUnit.SECONDS)
        assertEquals(listOf(true, false), store.running()!!.points.map { it.position != null })
        assertTrue(text(), text().endsWith("no position"))

        // A tap on the notification itself also asks for the title.
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        val tap = shadowOf(shown().contentIntent)
        assertTrue(tap.isActivity)
        assertEquals(TitleActivity::class.java.name, tap.savedIntent.component!!.className)
        val prompt = Robolectric.buildActivity(TitleActivity::class.java, tap.savedIntent).setup()
        val screen = prompt.get().window.decorView
        assertEquals("the waypoint is there before the title", 3, store.running()!!.points.size)
        screen.descendants().filterIsInstance<EditText>().single().setText("Gatterl")
        screen.tap("an")
        picture(screen, "15-title")
        service.startCommand(0, 4)
        assertEquals("the lock screen button right after it adds nothing", 3, store.running()!!.points.size)
        screen.tap("Done")
        assertTrue(prompt.get().isFinishing)
        prompt.pause().stop().destroy()
        assertEquals("Gatterl an", store.running()!!.points.last().text)
        assertTrue(text(), text().contains("Gatterl an"))

        // Without a title, the waypoint stays as well. Only Delete removes it.
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        Robolectric.buildActivity(TitleActivity::class.java, tap.savedIntent).setup().pause().stop().destroy()
        assertEquals(listOf("Gatterl an", ""), store.running()!!.points.takeLast(2).map { it.text })
        ShadowSystemClock.advanceBy(10, TimeUnit.SECONDS)
        val unwanted = Robolectric.buildActivity(TitleActivity::class.java, tap.savedIntent).setup()
        unwanted.get().window.decorView.tap("Delete")
        unwanted.pause().stop().destroy()
        assertEquals(4, store.running()!!.points.size)

        store.delete(store.running()!!.id)
        HikeNotification.update(application)
        assertNull(shown())
        service.destroy()
        controller.destroy()
    }

    private fun location(latitude: Double, longitude: Double, accuracy: Float) = Location(LocationManager.GPS_PROVIDER).also {
        it.latitude = latitude
        it.longitude = longitude
        it.accuracy = accuracy
        it.time = System.currentTimeMillis()
        it.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    @Test
    @Config(qualifiers = "+night")
    fun `shows hikes in the dark theme`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val root = controller.get().window.decorView
        val store = HikeStore.get(controller.get())
        store.replaceSheetHikes(listOf(sheetHike("Iseler", null), sheetHike("Säuling", null)))
        picture(root, "8-dark-list")
        root.tap("Iseler")
        picture(root, "9-dark-hike")
        controller.pause().stop().destroy()
        store.disconnect()
    }

    private fun sheetHike(mountain: String, hikeId: String?) = SheetHike(
        mountain, "Allgäu", "Lisa, Agnes", "26.09.2021", "2021-09-26", "10,33", "661", "5",
        listOf(SheetEntry("09:00", "Bahnfahrt"), SheetEntry("", "nice weather")), hikeId, "$mountain:2",
    )

    private fun recordPoint(root: View, name: String, quickWord: String) {
        root.tap("Waypoint now")
        dialogView().descendants().filterIsInstance<EditText>().single().setText(name)
        dialogView().tap(quickWord)
        picture(dialogView(), "2-dialog")
        closeDialog()
    }

    private fun dialogView() = ShadowDialog.getLatestDialog().window!!.decorView

    private fun closeDialog() {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun View.tap(text: String) {
        ShadowLooper.idleMainLooper()
        var view: View? = descendants().firstOrNull { it is TextView && it.text.toString() == text }
            ?: throw AssertionError("\"$text\" is not on the screen: ${texts()}")
        while (view != null && !view.hasOnClickListeners()) view = view.parent as? View
        view!!.performClick()
        ShadowLooper.idleMainLooper()
    }

    /** The input field that belongs to a caption. */
    private fun View.field(caption: String): EditText {
        val label = descendants().first { it is TextView && it.text.toString() == caption }
        return findViewById(label.labelFor)
    }

    private fun View.shows(text: String) =
        descendants().any { it is TextView && it.text.toString() == text && it.getGlobalVisibleRect(Rect()) }

    private fun View.texts() = descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
    }

    private fun picture(view: View, name: String) {
        ShadowLooper.idleMainLooper()
        assertTrue("$name has no size", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val file = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
