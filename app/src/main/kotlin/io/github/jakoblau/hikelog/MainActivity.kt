package io.github.jakoblau.hikelog

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Insets
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private sealed class Screen {
        object List : Screen()
        object Settings : Screen()
        data class Recording(val id: String) : Screen()
        data class Finishing(val id: String) : Screen()
        data class Details(val id: String) : Screen()
        data class SheetDetails(val position: String) : Screen()
        object SheetEditing : Screen()

        /** Shows a hike on this phone or one in the spreadsheet, and leads back to [from]. */
        data class Map(val hikeId: String?, val sheetPosition: String?, val from: Screen) : Screen()
    }

    private lateinit var ui: Ui
    private lateinit var store: HikeStore
    private lateinit var root: LinearLayout
    private var screen: Screen = Screen.List
    private var saveForm: (() -> Unit)? = null

    /** The hike on the editing screen, before it is saved. */
    private var draft: SheetHike? = null


    /** Set if the user tapped a card to allow something, as opposed to the start of a hike. */
    private var askedForAccess = false

    /** Refreshes the position in the open waypoint dialog. */
    private var showPosition: () -> Unit = {}

    /** What the settings say about the connection to the spreadsheet. */
    private var connectionMessage = ""
    private var connectionFailed = false
    private var update: AppUpdate.Release? = null
    private var updateMessage = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        store = HikeStore.get(this)
        root = ui.column()
        root.setBackgroundColor(getColor(R.color.background))
        root.setOnApplyWindowInsetsListener { v, i -> applyInsets(v, i) }
        setContentView(root)
        store.running()?.let { screen = Screen.Recording(it.id) }
        savedInstanceState?.getString(DRAFT)?.let {
            draft = HikeJson.readSheetHike(JSONObject(it))
            screen = Screen.SheetEditing
        }
        render()
        if (store.hasPending()) UploadJob.schedule(this)
        if (savedInstanceState == null) onInstallResult(intent)
        lookForUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        onInstallResult(intent)
    }

    override fun onStart() {
        super.onStart()
        if (screen is Screen.Recording) render()
        store.onChange = {
            runOnUiThread {
                // Waypoints can also come from the lock screen.
                if (showsStoredHikes() || screen is Screen.Recording) render()
                showPosition()
                HikeNotification.update(this)
            }
        }
        HikeNotification.update(this)
        if (showsStoredHikes()) render()
        if (store.isConnected) loadSheetHikes()
    }

    private fun showsStoredHikes() = screen !is Screen.Recording && screen !is Screen.Finishing && screen !is Screen.SheetEditing && screen !is Screen.Map

    override fun onStop() {
        store.onChange = null
        super.onStop()
    }

    override fun onPause() {
        saveForm?.invoke()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        saveForm?.invoke()
        if (screen is Screen.SheetEditing) draft?.let { outState.putString(DRAFT, HikeJson.write(it).toString()) }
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

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when (val s = screen) {
            is Screen.Finishing -> open(Screen.Recording(s.id))
            Screen.SheetEditing -> leaveSheetEditing()
            is Screen.Map -> open(s.from)
            is Screen.Details, is Screen.SheetDetails, Screen.Settings -> open(Screen.List)
            else -> super.onBackPressed()
        }
    }

    private fun open(target: Screen) {
        saveForm?.invoke()
        screen = target
        render()
    }

    private fun render() {
        saveForm = null
        root.removeAllViews()
        when (val s = screen) {
            Screen.List -> showList()
            Screen.Settings -> showSettings()
            is Screen.Recording -> store.find(s.id)?.let(::showRecording) ?: open(Screen.List)
            is Screen.Finishing -> store.find(s.id)?.let(::showFinishing) ?: open(Screen.List)
            is Screen.Details -> store.find(s.id)?.let(::showDetails) ?: open(Screen.List)
            is Screen.SheetDetails -> store.sheetHikes.find { it.position == s.position }?.let(::showSheetDetails) ?: open(Screen.List)
            is Screen.Map -> showMap(s)
            Screen.SheetEditing -> draft?.let(::showSheetEditing) ?: open(Screen.List)
        }
        root.requestApplyInsets()
    }

    // ---------- Hike list ----------

    private fun showList() = with(ui) {
        header("Hike Log", "Settings") { open(Screen.Settings) }
        val content = scrollArea()
        update?.let { release ->
            content.put(card { installUpdate(release) }, 4).apply {
                put(label("Version ${release.version} is available", bold = true))
                put(label(updateMessage.ifEmpty { "Tap to download and install it. Your hikes are kept." }, 14f, muted), 4)
            }
        }
        if (!store.isConnected) {
            content.put(card { open(Screen.Settings) }, if (update == null) 4 else 10).apply {
                put(label("Not connected to a spreadsheet yet", bold = true))
                put(label("Sign in with Google to see your existing hikes and save new ones. You can already record hikes without it. Tap to connect.", 14f, muted), 4)
            }
        }
        // Hikes that have arrived in the spreadsheet are shown from there.
        val inSheet = store.sheetHikes.mapNotNull { it.hikeId }.toSet()
        val local = store.all().filter { it.status != Status.UPLOADED || it.id !in inSheet }
        if (local.isEmpty() && store.sheetHikes.isEmpty()) {
            content.put(label("Your hikes appear here.", 16f, muted), 24)
        }
        local.forEach { hike ->
            content.put(card { open(if (hike.status == Status.RUNNING) Screen.Recording(hike.id) else Screen.Details(hike.id)) }, 10).apply {
                put(label(hike.title(), 18f, bold = true))
                put(label("${daysText(hike)} · ${countText(hike)}", 14f, muted), 2)
                put(label(statusText(hike), 14f, if (hike.status == Status.FAILED) warning else accent), 6)
            }
        }
        if (store.sheetHikes.isNotEmpty()) content.put(label("In the spreadsheet (${store.sheetHikes.size})", 14f, muted), 20)
        store.sheetHikes.forEach { hike ->
            content.put(card { open(Screen.SheetDetails(hike.position)) }, 10).apply {
                put(label(hike.mountain, 18f, bold = true))
                put(label(listOf(sheetDateText(hike), hike.area).filter { it.isNotEmpty() }.joinToString(" · "), 14f, muted), 2)
                store.editOf(hike)?.let { put(label(editText(it), 14f, if (it.failed) warning else accent), 6) }
            }
        }
        footer().put(button("Start a new hike", height = 60, size = 18f) { startHike() })
    }

    private fun startHike() {
        store.running()?.let { open(Screen.Recording(it.id)); return }
        val hike = Hike(started = LocalDate.now(), participants = store.participants)
        store.add(hike)
        open(Screen.Recording(hike.id))
        val missing = buildList {
            if (!Locator.isAllowed(this@MainActivity)) addAll(LOCATION_PERMISSIONS)
            if (Build.VERSION.SDK_INT >= 33 && !HikeNotification.isAllowed(this@MainActivity)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), ACCESS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != ACCESS) return
        // Android no longer asks after the second refusal, so only the settings are left.
        val refused = permissions.firstOrNull()?.takeIf { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (askedForAccess && refused != null && !shouldShowRequestPermissionRationale(refused)) {
            if (refused in LOCATION_PERMISSIONS) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            } else {
                openNotificationSettings()
            }
        }
        askedForAccess = false
        HikeNotification.update(this)
        if (screen is Screen.Recording) render()
    }

    private fun openNotificationSettings() =
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

    // ---------- On the way ----------

    private fun showRecording(hike: Hike): Unit = with(ui) {
        header(if (hike.mountain.isBlank()) "Hike in progress" else hike.mountain, "Finish") { open(Screen.Finishing(hike.id)) }
        val content = scrollArea()
        if (hike.points.isEmpty()) {
            content.put(label("Tap the large button when you set off or reach a point. The time is saved immediately, and you can add the name afterwards.", 16f, muted), 16)
        }
        if (!Locator.isAllowed(this@MainActivity)) {
            content.put(card { askedForAccess = true; requestPermissions(LOCATION_PERMISSIONS, ACCESS) }, 8).apply {
                put(label("Positions are not saved", bold = true))
                put(label("Tap to allow the precise location, so that waypoints appear on the map.", 14f, muted), 4)
            }
        } else if (!Locator.isSwitchedOn(this@MainActivity)) {
            content.put(card { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }, 8).apply {
                put(label("The location is switched off", bold = true))
                put(label("Tap to switch it on, so that waypoints appear on the map.", 14f, muted), 4)
            }
        }
        if (!HikeNotification.isAllowed(this@MainActivity)) {
            content.put(card {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    askedForAccess = true
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ACCESS)
                } else {
                    openNotificationSettings()
                }
            }, 8).apply {
                put(label("No waypoints from the lock screen", bold = true))
                put(label("Tap to allow notifications. The button for waypoints then appears on the lock screen.", 14f, muted), 4)
            }
        }
        showPoints(content, hike) { editPoint(hike.id, it) }
        val footer = footer()
        footer.put(button("Waypoint now", height = 88, size = 24f) {
            val p = Waypoint(LocalDate.now(), LocalTime.now().truncatedTo(ChronoUnit.MINUTES), "")
            store.update(hike.id) { it.with(p) }
            WaypointService.locate(this@MainActivity, hike.id, p.id)
            render()
            editPoint(hike.id, p, isNew = true)
        })
        val row = footer.put(row(), 8)
        row.put(button("Remark", filled = false) {
            editPoint(hike.id, Waypoint(hike.points.lastOrNull()?.date ?: LocalDate.now(), null, ""), isNew = true, unsaved = true)
        }, weight = 1f)
        row.put(button("Map", filled = false) { open(Screen.Map(hike.id, null, screen)) }, 8, 1f)
        row.put(button("Discard", filled = false) {
            confirm("Discard this hike?", "All its waypoints will be deleted.", "Discard") {
                store.delete(hike.id)
                open(Screen.List)
            }
        }, 8, 1f)
        // The latest entries are at the bottom, so jump there.
        (content.parent as ScrollView).let { s -> s.post { s.fullScroll(View.FOCUS_DOWN) } }
    }

    private fun showPoints(target: LinearLayout, hike: Hike, onClick: ((Waypoint) -> Unit)?) = with(ui) {
        val severalDays = hike.days().size > 1
        var day: LocalDate? = null
        hike.points.forEach { p ->
            if (severalDays && p.date != day) target.put(label(dateText(p.date), 14f, accent, bold = true), 14)
            day = p.date
            val row = showEntry(target, p.timeText(), p.text.ifBlank { "unnamed" }, named = p.text.isNotBlank(), located = p.position != null)
            if (onClick != null) row.setOnClickListener { onClick(p) }
        }
    }

    private fun showEntry(target: LinearLayout, time: String, content: String, named: Boolean = true, located: Boolean = false): LinearLayout = with(ui) {
        val row = target.put(row(), 6)
        row.background = card().background
        row.setPadding(dp(14), dp(12), dp(14), dp(12))
        row.minimumHeight = dp(52)
        if (time.isNotEmpty()) row.put(label(time, 16f, accent, bold = true)).minWidth = dp(64)
        row.put(label(content, 16f, if (named) text else muted), if (time.isEmpty()) 0 else 8, 1f)
        if (located) row.put(label("GPS", 12f, muted), 8).contentDescription = "has a position"
        row
    }

    private fun editPoint(id: String, initial: Waypoint, isNew: Boolean = false, unsaved: Boolean = false) = with(ui) {
        var point = initial
        val content = column(20)
        val name = field()
        name.setText(point.text)
        name.setSelection(name.text.length)
        name.hint = if (point.time == null) "e.g. steep and rocky" else "e.g. Gipfel an"
        name.imeOptions = EditorInfo.IME_ACTION_DONE
        if (point.time != null) {
            val at = content.put(row())
            lateinit var date: TextView
            lateinit var time: TextView
            time = at.put(button(point.timeText(), filled = false, size = 20f) {
                val old = point.time ?: return@button
                TimePickerDialog(this@MainActivity, { _, hour, minute ->
                    point = point.copy(time = LocalTime.of(hour, minute)); time.text = point.timeText()
                }, old.hour, old.minute, true).show()
            }, weight = 1f)
            date = at.put(button(dateText(point.date), filled = false) {
                DatePickerDialog(this@MainActivity, { _, year, month, dayOfMonth ->
                    point = point.copy(date = LocalDate.of(year, month + 1, dayOfMonth)); date.text = dateText(point.date)
                }, point.date.year, point.date.monthValue - 1, point.date.dayOfMonth).show()
            }, 8, 1f)
        }
        content.put(name, 12)
        fun stored() = store.find(id)?.points?.find { it.id == point.id } ?: point
        if (point.time != null) {
            val position = content.put(label("", 14f, muted), 8)
            showPosition = {
                position.text = stored().position?.let { "Position: $it" }
                    ?: if (WaypointService.isLocating(point.id)) "Getting the position …" else "No position. You can set it on the map."
            }
            showPosition()
        }
        if (point.time != null) {
            val words = row()
            QUICK_WORDS.forEachIndexed { i, word ->
                words.put(button(word, filled = false, height = 48, size = 15f) {
                    val current = name.text.toString().trim()
                    name.setText(if (current.isEmpty()) word else "$current $word")
                    name.dismissDropDown()
                    name.setSelection(name.text.length)
                }, if (i == 0) 0 else 6)
            }
            content.put(HorizontalScrollView(this@MainActivity).apply { isHorizontalScrollBarEnabled = false; addView(words) }, 10)
        }

        val dialog = AlertDialog.Builder(this@MainActivity)
            .setTitle(if (point.time == null) "Remark" else if (isNew) "Waypoint saved" else "Edit waypoint")
            .setView(ScrollView(this@MainActivity).apply { addView(content) })
            .setPositiveButton("Done") { _, _ ->
                // The position may have arrived while the dialog was open.
                val done = point.copy(text = name.text.toString().trim(), position = stored().position)
                if (unsaved) {
                    if (done.text.isNotEmpty()) store.update(id) { it.with(done) }
                } else {
                    store.update(id) { it.replacing(done) }
                }
                render()
            }
            .apply {
                if (unsaved) setNegativeButton("Cancel", null)
                else setNegativeButton("Delete") { _, _ -> WaypointService.forget(point.id); store.update(id) { it.without(point.id) }; render() }
            }
            .create()
        dialog.setOnDismissListener { showPosition = {} }
        name.setOnEditorActionListener { _, _, _ -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); true }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        dialog.colorButtons()
        name.requestFocus()
    }

    // ---------- Finishing ----------

    private fun showFinishing(hike: Hike): Unit = with(ui) {
        header("Finish hike", "Back") { open(Screen.Recording(hike.id)) }
        val content = scrollArea()
        val number = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        val names = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS

        val mountain = labelled(content, "Mountain", field(names, store.knownMountains), hike.mountain)
        val hint = content.put(label("", 13f, muted), 4)
        fun updateHint() {
            val name = mountain.text.toString().trim()
            hint.text = when {
                name.isEmpty() || store.knownMountains.isEmpty() -> ""
                store.knownMountains.any { it.equals(name, ignoreCase = true) } -> "Already in the spreadsheet. The hike is added as another column."
                else -> "New mountain. A new sheet is created."
            }
            hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE
            if (name.isNotEmpty()) mountain.error = null
        }
        mountain.onInput(::updateHint)
        updateHint()
        val area = labelled(content, "Area", field(names, store.knownAreas), hike.area)
        val participants = labelled(content, "Participants", field(names), hike.participants)
        val distance = labelled(content, "Distance in km", field(number), Rules.formatNumber(hike.distanceKm))
        val ascent = labelled(content, "Ascent in m", field(number), Rules.formatNumber(hike.ascentM))
        listOf(distance, ascent).forEach { it.keyListener = decimalKeys() }

        var durationField: AutoCompleteTextView? = null
        val timed = hike.points.filter { it.time != null }
        if (hike.days().size > 1) {
            content.put(label("Hike over several days: the duration is saved as “${hike.days().size} d”.", 14f, muted), 16)
        } else {
            val input = labelled(content, "Duration in hours", field(number), Rules.formatNumber(hike.hours))
            input.keyListener = decimalKeys()
            durationField = input
            if (timed.size >= 2) {
                val names = timed.map { "${it.timeText()} ${it.text}" }
                val from = dropdown(names, Rules.suggestedStart(timed))
                val to = dropdown(names, timed.lastIndex)
                content.put(label("Calculated from", 13f, muted), 6)
                content.put(from)
                content.put(label("to", 13f, muted))
                content.put(to)
                var last = from.selectedItemPosition to to.selectedItemPosition
                fun recalculate() {
                    input.setText(Rules.formatNumber(Rules.hoursBetween(timed[from.selectedItemPosition], timed[to.selectedItemPosition])))
                }
                if (hike.hours == null) recalculate()
                val onSelect = object : AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        val current = from.selectedItemPosition to to.selectedItemPosition
                        if (current != last) { last = current; recalculate() }
                    }
                }
                from.onItemSelectedListener = onSelect
                to.onItemSelectedListener = onSelect
            }
        }
        val notes = labelled(content, "Notes", field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES), hike.notes)
        notes.minLines = 3

        fun withInput(old: Hike) = old.copy(
            mountain = mountain.text.toString().trim(), area = area.text.toString().trim(), participants = participants.text.toString().trim(),
            distanceKm = Rules.parseNumber(distance.text.toString()), ascentM = Rules.parseNumber(ascent.text.toString()),
            hours = durationField?.let { Rules.parseNumber(it.text.toString()) }, notes = notes.text.toString().trim(),
        )
        saveForm = { store.update(hike.id, ::withInput) }

        footer().put(button("Finish and upload", height = 60, size = 18f) {
            if (mountain.text.isBlank()) {
                mountain.error = "Enter the mountain"
                mountain.requestFocus()
                return@button
            }
            store.participants = participants.text.toString()
            saveForm = null
            store.update(hike.id) { withInput(it).copy(status = Status.PENDING, message = "") }
            UploadJob.schedule(this@MainActivity)
            open(Screen.List)
        })
    }

    // ---------- Finished hike ----------

    private fun showDetails(hike: Hike): Unit = with(ui) {
        header(hike.title(), "Back") { open(Screen.List) }
        val content = scrollArea()
        content.put(label(statusText(hike), 15f, if (hike.status == Status.FAILED) warning else accent, bold = true), 4)
        val time = if (hike.days().size > 1) "${hike.days().size} d" else hike.hours?.let { "${Rules.formatNumber(it)} h" }
        listOf(
            daysText(hike), hike.area, hike.participants,
            listOfNotNull(hike.distanceKm?.let { "${Rules.formatNumber(it)} km" }, hike.ascentM?.let { "${Rules.formatNumber(it)} m ascent" }, time).joinToString(" · "),
        ).filter { it.isNotBlank() }.forEach { content.put(label(it, 16f), 4) }
        showPoints(content, hike, null)
        if (hike.notes.isNotBlank()) content.put(label(hike.notes, 16f), 14)

        val footer = footer()
        if (hike.status != Status.UPLOADED) {
            footer.put(button("Upload now") {
                if (!store.isConnected) { open(Screen.Settings); return@button }
                store.update(hike.id) { it.copy(status = Status.PENDING, message = "") }
                UploadJob.schedule(this@MainActivity)
            })
        }
        footer.put(button("Map", filled = false) { open(Screen.Map(hike.id, null, screen)) }, 8)
        val row = footer.put(row(), 8)
        if (hike.status != Status.UPLOADED && store.running() == null) {
            row.put(button("Edit", filled = false) {
                store.update(hike.id) { it.copy(status = Status.RUNNING, message = "") }
                open(Screen.Recording(hike.id))
            }, weight = 1f)
        }
        row.put(button("Delete from phone", filled = false) {
            val detail = if (hike.status == Status.UPLOADED) "It stays in the spreadsheet." else "It has not been uploaded to the spreadsheet yet."
            confirm("Delete this hike?", detail, "Delete") { store.delete(hike.id); open(Screen.List) }
        }, if (row.childCount > 0) 8 else 0, 1f)
    }

    private fun showSheetDetails(hike: SheetHike): Unit = with(ui) {
        header(hike.mountain, "Back") { open(Screen.List) }
        val content = scrollArea()
        val edit = store.editOf(hike)
        if (edit != null) content.put(label(editText(edit), 15f, if (edit.failed) warning else accent, bold = true), 4)
        fun unit(value: String, unit: String) = if (Rules.parseNumber(value) != null) "$value $unit" else value
        listOf(
            sheetDateText(hike), hike.area, hike.participants,
            listOf(unit(hike.distance, "km"), unit(hike.ascent, "m ascent"), unit(hike.duration, "h")).filter { it.isNotEmpty() }.joinToString(" · "),
        ).filter { it.isNotEmpty() }.forEach { content.put(label(it, 16f), 4) }
        hike.entries.forEach { showEntry(content, it.time, it.text, located = it.position != null) }

        val footer = footer()
        val actions = footer.put(row())
        actions.put(button("Map") { open(Screen.Map(null, hike.position, screen)) }, weight = 1f)
        actions.put(button("Edit") {
            draft = if (edit == null) hike.editable() else hike
            open(Screen.SheetEditing)
        }, 8, 1f)
        if (edit != null) {
            val row = footer.put(row(), 8)
            if (edit.failed) {
                row.put(button("Try again", filled = false) {
                    store.retryEdit(hike)
                    UploadJob.schedule(this@MainActivity)
                }, weight = 1f)
            }
            row.put(button("Discard changes", filled = false) {
                confirm("Discard your changes?", "The hike stays as it is in the spreadsheet.", "Discard") { store.discardEdit(hike) }
            }, if (edit.failed) 8 else 0, 1f)
        }
    }

    // ---------- Editing a hike from the spreadsheet ----------

    private fun showSheetEditing(hike: SheetHike): Unit = with(ui) {
        header(hike.mountain, "Cancel") { leaveSheetEditing() }
        val content = scrollArea()
        val names = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        val area = labelled(content, "Area, for all hikes on this mountain", field(names, store.knownAreas), hike.area)
        val participants = labelled(content, "Participants", field(names), hike.participants)
        val date = labelled(content, "Date", field(), hike.date)
        val distance = labelled(content, "Distance in km", field(), hike.distance)
        val ascent = labelled(content, "Ascent in m", field(), hike.ascent)
        val duration = labelled(content, "Duration in hours, or for example 3 d", field(), hike.duration)
        content.put(label("Waypoints and remarks", 14f, muted), 20)
        hike.entries.forEachIndexed { index, entry ->
            showEntry(content, entry.time, entry.text.ifEmpty { "unnamed" }, named = entry.text.isNotEmpty(), located = entry.position != null).setOnClickListener { editEntry(index, entry) }
        }
        content.put(button("Add waypoint or remark", filled = false) { editEntry(hike.entries.size, null) }, 10)

        saveForm = {
            draft = draft?.copy(
                area = area.text.toString().trim(), participants = participants.text.toString().trim(), date = date.text.toString().trim(),
                distance = distance.text.toString().trim(), ascent = ascent.text.toString().trim(), duration = duration.text.toString().trim(),
            )
        }
        footer().put(button("Save", height = 60, size = 18f) {
            if (date.text.isNotBlank() && date.text.toString().trim() != hike.date && Layout.dayIn(date.text.toString()) == null) {
                date.error = "Write it like 26.09.2021 or 14. - 16.09.2023"
                date.requestFocus()
                return@button
            }
            saveForm?.invoke()
            val changed = draft ?: return@button
            if (hasChanges(changed)) {
                store.edit(changed)
                UploadJob.schedule(this@MainActivity)
            }
            closeSheetEditing(changed)
        })
    }

    private fun hasChanges(hike: SheetHike): Boolean {
        val stored = store.sheetHikes.find { it.position == hike.position } ?: return true
        return hike != if (store.editOf(stored) == null) stored.editable() else stored
    }

    private fun leaveSheetEditing() {
        saveForm?.invoke()
        val hike = draft ?: return open(Screen.List)
        if (hasChanges(hike)) confirm("Discard your changes?", "They have not been saved.", "Discard") { closeSheetEditing(hike) } else closeSheetEditing(hike)
    }

    private fun closeSheetEditing(hike: SheetHike) {
        saveForm = null
        draft = null
        open(Screen.SheetDetails(hike.position))
    }

    private fun editEntry(index: Int, entry: SheetEntry?): Unit = with(ui) {
        val content = column(20)
        val time = labelled(content, "Time, empty for a remark", field(InputType.TYPE_CLASS_TEXT), entry?.time ?: "")
        time.hint = "e.g. 9:15"
        val text = labelled(content, "Text", field(), entry?.text ?: "")
        fun changeEntries(change: MutableList<SheetEntry>.() -> Unit) {
            saveForm?.invoke()
            draft = draft?.let { it.copy(entries = it.entries.toMutableList().apply(change)) }
            val scroll = (root.getChildAt(1) as ScrollView).scrollY
            render()
            (root.getChildAt(1) as ScrollView).let { it.post { it.scrollTo(0, scroll) } }
        }
        fun save() {
            val done = SheetEntry(Layout.plainTime(time.text.toString().trim()), text.text.toString().trim(), entry?.position, entry?.source)
            changeEntries {
                if (entry != null) removeAt(index)
                if (done.time.isNotEmpty() || done.text.isNotEmpty()) add(index, done)
            }
        }
        val dialog = AlertDialog.Builder(this@MainActivity)
            .setTitle(if (entry == null) "New waypoint or remark" else "Edit entry")
            .setView(ScrollView(this@MainActivity).apply { addView(content) })
            .setPositiveButton("Done") { _, _ -> save() }
            .apply {
                if (entry == null) {
                    setNegativeButton("Cancel", null)
                } else {
                    setNegativeButton("Delete") { _, _ -> changeEntries { removeAt(index) } }
                    setNeutralButton("Add below") { _, _ ->
                        save()
                        editEntry(minOf(index + 1, draft?.entries?.size ?: 0), null)
                    }
                }
            }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        dialog.colorButtons()
        (if (entry == null) time else text).requestFocus()
    }

    // ---------- Map ----------

    /** A waypoint on the map, or one that still needs a position. */
    private class Place(val number: Int, val time: String, val text: String, val position: GeoPoint?, val at: ZonedDateTime?) {
        val name = "$time $text".trim().ifEmpty { "unnamed" }
    }

    private fun showMap(target: Screen.Map): Unit = with(ui) {
        val hike = target.hikeId?.let(store::find)
        fun sheetHike() = store.sheetHikes.find { it.position == target.sheetPosition }
        val title = hike?.title() ?: sheetHike()?.mountain ?: return open(Screen.List)
        // A hike that has just been uploaded can be changed again as soon as it has been loaded from the spreadsheet.
        val canEdit = hike?.status != Status.UPLOADED

        fun places(): List<Place> = if (target.hikeId != null) {
            store.find(target.hikeId)?.points.orEmpty().filter { it.time != null }.mapIndexed { i, p ->
                Place(i + 1, p.timeText(), p.text, p.position, p.date.atTime(p.time).atZone(ZoneId.systemDefault()))
            }
        } else {
            val sheet = sheetHike()
            val day = sheet?.sortDate?.takeIf { it.isNotEmpty() && SINGLE_DAY.matches(sheet.date) }?.let(LocalDate::parse)
            sheet?.entries.orEmpty().mapIndexed { i, e ->
                val time = runCatching { LocalTime.parse(e.time) }.getOrNull()
                Place(i + 1, e.time, e.text, e.position, if (day != null && time != null) day.atTime(time).atZone(ZoneId.systemDefault()) else null)
            }
        }

        fun setPosition(number: Int, position: GeoPoint?) {
            if (target.hikeId != null) {
                val point = store.find(target.hikeId)?.points?.filter { it.time != null }?.getOrNull(number - 1) ?: return
                WaypointService.forget(point.id)
                store.update(target.hikeId) { old -> old.copy(points = old.points.map { if (it.id == point.id) it.copy(position = position) else it }) }
            } else {
                val old = sheetHike() ?: return
                val editable = if (store.editOf(old) == null) old.editable() else old
                store.edit(editable.copy(entries = editable.entries.mapIndexed { i, e -> if (i == number - 1) e.copy(position = position) else e }))
                UploadJob.schedule(this@MainActivity)
            }
        }

        header(title, "Back") { open(target.from) }
        val map = MapView(this@MainActivity)
        map.contentDescription = "Map"
        val frame = FrameLayout(this@MainActivity).apply { addView(map) }
        root.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        fun overlay(gravity: Int, content: LinearLayout) = frame.addView(content.apply { setPadding(dp(10), dp(10), dp(10), dp(10)) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, gravity))
        overlay(Gravity.TOP or Gravity.END, column().apply {
            put(button("+", filled = false, height = 48, size = 20f) { map.zoomBy(1.0) }).contentDescription = "Zoom in"
            put(button("−", filled = false, height = 48, size = 20f) { map.zoomBy(-1.0) }, 6).contentDescription = "Zoom out"
        })
        overlay(Gravity.TOP or Gravity.START, column().apply {
            lateinit var switch: TextView
            fun other() = MapStyle.entries.first { it != map.style }
            switch = put(button(other().title, filled = false, height = 48, size = 15f) { map.style = other(); switch.text = other().title })
        })

        val footer = footer()
        fun update() {
            val places = places()
            map.markers = places.mapNotNull { place -> place.position?.let { MapView.Marker(place.number, it) } }
            val selected = places.find { it.number == map.selected }
            footer.removeAllViews()
            if (places.isEmpty()) {
                footer.put(label("This hike has no waypoints yet.", 15f, muted))
                return
            }
            fun select(number: Int) {
                map.selected = number
                places().find { it.number == number }?.position?.let { map.moveTo(it) }
                update()
            }
            val choice = footer.put(row())
            choice.put(button("‹", filled = false, height = 48, size = 20f) { select(((map.selected ?: 1) - 2 + places.size) % places.size + 1) })
                .contentDescription = "Previous waypoint"
            choice.put(column(), 10, 1f).apply {
                put(label(selected?.let { "${it.number}. ${it.name}" } ?: "${map.markers.size} of ${places.size} entries have a position", 16f, bold = selected != null)).maxLines = 2
                if (selected != null) put(label(selected.position?.toString() ?: "No position", 13f, muted), 2)
            }
            choice.put(button("›", filled = false, height = 48, size = 20f) { select((map.selected ?: 0) % places.size + 1) }, 10)
                .contentDescription = "Next waypoint"
            val actions = footer.put(row(), 8)
            if (map.choosing && selected != null) {
                actions.put(button("Set to the cross") { setPosition(selected.number, map.center); update() }, weight = 1.6f)
                if (selected.position != null) actions.put(button("Remove", filled = false) { setPosition(selected.number, null); update() }, 8, 1f)
                actions.put(button("Done", filled = false) { map.choosing = false; update() }, 8, 1f)
            } else {
                actions.put(button("Open in Bergfex") { openInBergfex(title, places()) }, weight = 1.3f)
                if (canEdit) {
                    actions.put(button("Set positions", filled = false) {
                        map.choosing = true
                        select(map.selected ?: places().firstOrNull { it.position == null }?.number ?: 1)
                    }, 8, 1f)
                }
            }
        }
        map.onMarkerTap = { map.selected = it; if (map.choosing) places().find { p -> p.number == it }?.position?.let { p -> map.moveTo(p) }; update() }
        update()
        if (map.markers.isNotEmpty()) map.fit(map.markers.map { it.position }) else findMountain(title, map)
    }

    /** Starts the map near the mountain if no waypoint has a position yet. */
    @Suppress("DEPRECATION")
    private fun findMountain(name: String, map: MapView) {
        if (!Geocoder.isPresent()) return
        thread {
            val found = runCatching { Geocoder(this, Locale.GERMAN).getFromLocationName(name, 1)?.firstOrNull() }.getOrNull() ?: return@thread
            runOnUiThread { if (map.markers.isEmpty()) map.moveTo(GeoPoint(found.latitude, found.longitude), 13.0) }
        }
    }

    private fun openInBergfex(title: String, places: List<Place>) {
        val points = places.mapNotNull { place -> place.position?.let { Gpx.Point(place.name, it, place.at) } }
        if (points.size < 2) {
            AlertDialog.Builder(this).setTitle("Positions are missing").setMessage("At least two waypoints need a position.")
                .setPositiveButton("OK", null).show().colorButtons()
            return
        }
        val file = Gpx.save(this, title, points)
        if (Gpx.openInBergfex(this, file)) return
        AlertDialog.Builder(this).setTitle("Bergfex can't be opened directly")
            .setMessage("Save the GPX file on your phone. Then open the settings in Bergfex, tap “GPX importieren” and choose the file.")
            .setPositiveButton("Share file") { _, _ -> Gpx.share(this, file) }
            .setNegativeButton("Cancel", null).show().colorButtons()
    }

    // ---------- Settings ----------

    private fun showSettings(): Unit = with(ui) {
        header("Settings", "Back") { open(Screen.List) }
        val content = scrollArea()
        content.put(label("Spreadsheet", 14f, muted), 4)
        content.put(label(if (store.isConnected) store.spreadsheetName.ifEmpty { "Connected" } else "Not connected", 20f, bold = true), 2)
        content.put(label("Sign in with Google and choose the spreadsheet for your hikes. The app can only open the file that you choose.", 15f, muted), 8)
        if (connectionMessage.isNotEmpty()) {
            content.put(label(connectionMessage, 15f, if (connectionFailed) warning else accent), 16)
                .accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.put(label("Version ${AppUpdate.installedVersion(this@MainActivity)}", 14f, muted), 32)
        val footer = footer()
        footer.put(button(if (store.isConnected) "Choose another spreadsheet" else "Sign in and choose spreadsheet", height = 60) { chooseSpreadsheet() })
        if (store.isConnected) {
            val row = footer.put(row(), 8)
            row.put(button("Reload hikes", filled = false) { loadSheetHikes() }, weight = 1f)
            row.put(button("Disconnect", filled = false) {
                val unsaved = if (store.sheetHikes.any { store.editOf(it) != null }) " Changes that are not in the spreadsheet yet are lost." else ""
                confirm("Disconnect the spreadsheet?", "Your hikes stay in the spreadsheet. Hikes that are only on this phone stay here.$unsaved", "Disconnect") {
                    connectionMessage = ""
                    store.disconnect()
                    render()
                }
            }, 8, 1f)
        }
    }

    private fun chooseSpreadsheet() {
        showConnection("Opening Google …")
        Identity.getAuthorizationClient(this).authorize(GoogleAccess.pickerRequest())
            .addOnSuccessListener(this) { result ->
                val pendingIntent = result.pendingIntent
                if (pendingIntent == null) onSpreadsheetChosen(result)
                else startIntentSenderForResult(pendingIntent.intentSender, CHOOSE_SPREADSHEET, null, 0, 0, 0)
            }
            .addOnFailureListener(this) { showConnection(GoogleAccess.explain(it), failed = true) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CHOOSE_SPREADSHEET) return
        try {
            onSpreadsheetChosen(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data))
        } catch (e: ApiException) {
            showConnection(GoogleAccess.explain(e), failed = true)
        }
    }

    private fun onSpreadsheetChosen(result: AuthorizationResult) {
        val id = result.tokenResponseParams?.getString(GoogleAccess.PICKED_FILES)?.split(',')?.firstOrNull { it.isNotBlank() }
        if (id == null) {
            showConnection("No spreadsheet was chosen.", failed = true)
            return
        }
        if (id != store.spreadsheetId) store.disconnect()
        store.spreadsheetId = id
        loadSheetHikes()
        store.all().filter { it.status == Status.FAILED }.forEach { hike ->
            store.update(hike.id) { it.copy(status = Status.PENDING, message = "") }
        }
        if (store.hasPending()) UploadJob.schedule(this)
    }

    private fun loadSheetHikes() {
        val id = store.spreadsheetId
        val api = GoogleAccess.api(this, store)
        showConnection("Loading hikes …")
        thread {
            val (message, failed) = try {
                val spreadsheet = api.read()
                val hikes = Layout.hikes(spreadsheet)
                if (store.spreadsheetId == id) {
                    store.spreadsheetName = spreadsheet.title
                    store.replaceSheetHikes(hikes)
                }
                if (spreadsheet.template == null) "The sheet \"${Layout.TEMPLATE}\" is missing, so new mountains can't be saved." to true
                else "${hikes.size} hikes loaded." to false
            } catch (e: SheetsException) {
                (e.message ?: "") to true
            }
            runOnUiThread { showConnection(message, failed) }
        }
    }

    private fun showConnection(message: String, failed: Boolean = false) {
        connectionMessage = message
        connectionFailed = failed
        if (screen is Screen.Settings) render()
    }

    // ---------- Updates ----------

    private fun lookForUpdate() {
        thread {
            // Without a connection the next start tries again.
            val found = runCatching { AppUpdate.find(AppUpdate.installedVersion(this)) }.getOrNull() ?: return@thread
            runOnUiThread {
                update = found
                if (screen is Screen.List) render()
            }
        }
    }

    private fun installUpdate(release: AppUpdate.Release) {
        if (updateMessage == DOWNLOADING) return
        showUpdate(DOWNLOADING)
        thread {
            try {
                AppUpdate.install(this, release)
            } catch (e: IOException) {
                runOnUiThread { showUpdate("The download failed. Tap to try again.") }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun onInstallResult(intent: Intent) {
        if (intent.action != AppUpdate.INSTALL_RESULT) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                showUpdate("")
                intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let(::startActivity)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> showUpdate("The update was cancelled. Tap to try again.")
            else -> showUpdate("The update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }

    private fun showUpdate(message: String) {
        updateMessage = message
        if (screen is Screen.List) render()
    }

    // ---------- Shared parts ----------

    private fun header(title: String, action: String, onClick: () -> Unit) = with(ui) {
        val row = root.put(row())
        row.setPadding(dp(20), dp(12), dp(12), dp(8))
        row.put(label(title, 24f, bold = true), weight = 1f).apply {
            maxLines = 2
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        row.put(button(action, filled = false, height = 48, size = 15f, onClick = onClick), 8)
    }

    private fun scrollArea(): LinearLayout {
        val content = ui.column().apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(24)) }
        val s = ScrollView(this).apply { addView(content); isFillViewport = true }
        root.addView(s, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return content
    }

    private fun footer(): LinearLayout = with(ui) {
        root.put(column()).apply { setPadding(dp(16), dp(8), dp(16), dp(12)) }
    }

    private fun labelled(target: LinearLayout, name: String, field: AutoCompleteTextView, value: String): AutoCompleteTextView = with(ui) {
        val title = target.put(label(name, 14f, muted), 16)
        field.id = View.generateViewId()
        title.labelFor = field.id
        field.setText(value)
        field.dismissDropDown()
        target.put(field, 4)
    }

    private fun dropdown(values: List<String>, selected: Int) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, values).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        minimumHeight = ui.dp(48)
        setSelection(selected)
    }

    /** Android accepts only a dot by default, but German keyboards offer a comma. */
    private fun decimalKeys() = DigitsKeyListener.getInstance("0123456789,.")

    private fun AutoCompleteTextView.onInput(f: () -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) = Unit
        override fun afterTextChanged(s: Editable?) = f()
    })

    private fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("Cancel", null).show().colorButtons()
    }

    private fun AlertDialog.colorButtons() {
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { getButton(it).setTextColor(ui.accent) }
    }

    private fun statusText(hike: Hike): String = when (hike.status) {
        Status.RUNNING -> "In progress"
        Status.PENDING -> if (!store.isConnected) "Waiting for a connected spreadsheet" else "Uploads as soon as there is a connection"
        Status.FAILED -> "Not uploaded: ${hike.message}"
        Status.UPLOADED -> if (hike.message.isBlank()) "Saved in the spreadsheet" else hike.message
    }

    private fun editText(edit: SheetEdit): String =
        if (edit.failed) "Changes not saved: ${edit.message}" else "Changes are saved as soon as there is a connection"

    private fun countText(hike: Hike) = hike.points.count { it.time != null }.let { if (it == 1) "1 waypoint" else "$it waypoints" }
    private fun dateText(d: LocalDate): String = d.format(DATE)
    private fun sheetDateText(hike: SheetHike): String =
        if (SINGLE_DAY.matches(hike.date) && hike.sortDate.isNotEmpty()) dateText(LocalDate.parse(hike.sortDate)) else hike.date
    private fun daysText(hike: Hike): String = hike.days().let { t ->
        if (t.size == 1) dateText(t.first()) else "${dateText(t.first())} to ${dateText(t.last())}"
    }

    private companion object {
        const val CHOOSE_SPREADSHEET = 1
        const val ACCESS = 2
        val LOCATION_PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        const val DRAFT = "draft"
        const val DOWNLOADING = "Downloading …"
        val SINGLE_DAY = Regex("""\d{1,2}\.\d{1,2}\.\d{2,4}""")
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        // German, because these words end up in a German spreadsheet.
        val QUICK_WORDS = listOf("los", "an", "ab", "Abzweig", "Gipfel", "Hütte", "Pause", "Parkplatz", "Auto an")
    }
}
