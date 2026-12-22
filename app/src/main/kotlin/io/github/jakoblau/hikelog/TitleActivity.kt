package io.github.jakoblau.hikelog

import android.app.Activity
import android.content.Intent
import android.graphics.Insets
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AutoCompleteTextView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Opens with a tap on the notification, sets a waypoint and asks for its title. Android shows it above the lock screen,
 * so it only contains this one waypoint.
 */
class TitleActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var store: HikeStore
    private lateinit var root: LinearLayout
    private lateinit var name: AutoCompleteTextView
    private var hikeId = ""
    private var pointId = ""
    private var showPosition: () -> Unit = {}

    /** Set until the search for the position has started, which Android only allows once the screen is visible. */
    private var isNew = false

    private val onStoreChange: () -> Unit = {
        runOnUiThread {
            showPosition()
            HikeNotification.update(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        store = HikeStore.get(this)
        root = ui.column()
        root.setBackgroundColor(getColor(R.color.background))
        root.setOnApplyWindowInsetsListener { v, i -> applyInsets(v, i) }
        setContentView(root)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (savedInstanceState == null) {
            addWaypoint()
        } else {
            hikeId = savedInstanceState.getString(HIKE_ID) ?: ""
            pointId = savedInstanceState.getString(POINT_ID) ?: ""
            show()
        }
    }

    /** The notification was tapped again while this screen was still open in the background. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        saveTitle()
        addWaypoint()
    }

    private fun addWaypoint() {
        val hike = store.running()
        val added = WaypointService.addWaypoint(this)
        val point = added ?: hike?.points?.lastOrNull { it.time != null }
        isNew = added != null
        hikeId = hike?.id ?: ""
        pointId = point?.id ?: ""
        show()
    }

    private fun point(): Waypoint? = store.find(hikeId)?.points?.find { it.id == pointId }

    private fun show(): Unit = with(ui) {
        root.removeAllViews()
        val point = point() ?: return finish()
        val content = column(20)
        root.addView(ScrollView(this@TitleActivity).apply { addView(content) })
        content.put(label("Waypoint saved", 24f, bold = true)).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        content.put(label(point.timeText(), 40f, accent, bold = true), 4)
        val position: TextView = content.put(label("", 14f, muted), 2)
        showPosition = {
            position.text = when {
                point()?.position != null -> "Position saved"
                WaypointService.isLocating(pointId) -> "Getting the position …"
                else -> "No position"
            }
        }
        showPosition()
        name = content.put(field(), 16)
        name.setText(point.text)
        name.setSelection(name.text.length)
        name.hint = "Title, e.g. Gipfel an"
        name.imeOptions = EditorInfo.IME_ACTION_DONE
        name.setOnEditorActionListener { _, _, _ -> finish(); true }
        content.put(quickWords(name), 10)
        val buttons = content.put(row(), 16)
        buttons.put(button("Delete", filled = false) {
            WaypointService.forget(pointId)
            store.update(hikeId) { it.without(pointId) }
            finish()
        }, weight = 1f)
        buttons.put(button("Done") { finish() }, 8, 1f)
        name.requestFocus()
    }

    /** Changes nothing but the title, because the position may have arrived in the meantime. */
    private fun saveTitle() {
        val title = if (::name.isInitialized) name.text.toString().trim() else return
        if (point()?.let { it.text != title } != true) return
        store.update(hikeId) { hike -> hike.copy(points = hike.points.map { if (it.id == pointId) it.copy(text = title) else it }) }
    }

    override fun onStart() {
        super.onStart()
        store.onChange = onStoreChange
        showPosition()
    }

    override fun onResume() {
        super.onResume()
        if (isNew) WaypointService.locate(this, hikeId, pointId)
        isNew = false
    }

    override fun onPause() {
        saveTitle()
        super.onPause()
    }

    override fun onStop() {
        if (store.onChange === onStoreChange) store.onChange = null
        // Once the phone is put away, the lock screen has to be back the next time.
        if (!getSystemService(PowerManager::class.java).isInteractive) finish()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(HIKE_ID, hikeId)
        outState.putString(POINT_ID, pointId)
    }

    @Suppress("DEPRECATION")
    private fun applyInsets(view: View, insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars: Insets = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        } else {
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        return insets
    }

    private companion object {
        const val HIKE_ID = "hikeId"
        const val POINT_ID = "pointId"
    }
}
