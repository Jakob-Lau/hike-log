package io.github.jakoblau.hikelog

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Insets
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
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
    }

    private lateinit var ui: Ui
    private lateinit var store: HikeStore
    private lateinit var root: LinearLayout
    private var screen: Screen = Screen.List
    private var saveForm: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        store = HikeStore.get(this)
        root = ui.column()
        root.setBackgroundColor(getColor(R.color.background))
        root.setOnApplyWindowInsetsListener { v, i -> applyInsets(v, i) }
        setContentView(root)
        store.running()?.let { screen = Screen.Recording(it.id) }
        render()
        if (store.hasPending()) UploadJob.schedule(this)
    }

    override fun onStart() {
        super.onStart()
        store.onChange = {
            runOnUiThread { if (screen is Screen.List || screen is Screen.Details) render() }
        }
        if (screen is Screen.List || screen is Screen.Details) render()
    }

    override fun onStop() {
        store.onChange = null
        super.onStop()
    }

    override fun onPause() {
        saveForm?.invoke()
        super.onPause()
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
            is Screen.Details, Screen.Settings -> open(Screen.List)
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
        }
        root.requestApplyInsets()
    }

    // ---------- Hike list ----------

    private fun showList() = with(ui) {
        header("Hike Log", "Settings") { open(Screen.Settings) }
        val content = scrollArea()
        if (!store.isConnected) {
            content.put(card { open(Screen.Settings) }, 4).apply {
                put(label("Not connected to a spreadsheet yet", bold = true))
                put(label("You can already record hikes. They are uploaded once the connection is set up. Tap to set it up.", 14f, muted), 4)
            }
        }
        val all = store.all()
        if (all.isEmpty()) {
            content.put(label("Your hikes appear here.", 16f, muted), 24)
        }
        all.forEach { hike ->
            content.put(card { open(if (hike.status == Status.RUNNING) Screen.Recording(hike.id) else Screen.Details(hike.id)) }, 10).apply {
                put(label(hike.title(), 18f, bold = true))
                put(label("${daysText(hike)} · ${countText(hike)}", 14f, muted), 2)
                put(label(statusText(hike), 14f, if (hike.status == Status.FAILED) warning else accent), 6)
            }
        }
        footer().put(button("Start a new hike", height = 60, size = 18f) { startHike() })
    }

    private fun startHike() {
        store.running()?.let { open(Screen.Recording(it.id)); return }
        val hike = Hike(started = LocalDate.now(), participants = store.participants)
        store.add(hike)
        open(Screen.Recording(hike.id))
    }

    // ---------- On the way ----------

    private fun showRecording(hike: Hike): Unit = with(ui) {
        header(if (hike.mountain.isBlank()) "Hike in progress" else hike.mountain, "Finish") { open(Screen.Finishing(hike.id)) }
        val content = scrollArea()
        if (hike.points.isEmpty()) {
            content.put(label("Tap the large button when you set off or reach a point. The time is saved immediately, and you can add the name afterwards.", 16f, muted), 16)
        }
        showPoints(content, hike) { editPoint(hike.id, it) }
        val footer = footer()
        footer.put(button("Waypoint now", height = 88, size = 24f) {
            val p = Waypoint(LocalDate.now(), LocalTime.now().truncatedTo(ChronoUnit.MINUTES), "")
            store.update(hike.id) { it.with(p) }
            render()
            editPoint(hike.id, p, isNew = true)
        })
        val row = footer.put(row(), 8)
        row.put(button("Remark", filled = false) {
            editPoint(hike.id, Waypoint(hike.points.lastOrNull()?.date ?: LocalDate.now(), null, ""), isNew = true, unsaved = true)
        }, weight = 1f)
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
            val row = target.put(row(), 6)
            row.background = card().background
            row.setPadding(dp(14), dp(12), dp(14), dp(12))
            row.minimumHeight = dp(52)
            row.put(label(p.timeText(), 16f, accent, bold = true)).minWidth = dp(88)
            row.put(label(p.text.ifBlank { "unnamed" }, 16f, if (p.text.isBlank()) muted else text), 8, 1f)
            if (onClick != null) row.setOnClickListener { onClick(p) }
        }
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
                val done = point.copy(text = name.text.toString().trim())
                if (unsaved) {
                    if (done.text.isNotEmpty()) store.update(id) { it.with(done) }
                } else {
                    store.update(id) { it.replacing(done) }
                }
                render()
            }
            .apply {
                if (unsaved) setNegativeButton("Cancel", null)
                else setNegativeButton("Delete") { _, _ -> store.update(id) { it.without(point.id) }; render() }
            }
            .create()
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

    // ---------- Settings ----------

    private fun showSettings(): Unit = with(ui) {
        header("Settings", "Back") { open(Screen.List) }
        val content = scrollArea()
        content.put(label("You get the URL and the key when you set up the script in your spreadsheet.", 15f, muted), 4)
        val type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val url = labelled(content, "Web app URL", field(type or InputType.TYPE_TEXT_VARIATION_URI), store.url)
        val key = labelled(content, "Key", field(type), store.key)
        val message = content.put(label("", 15f), 16)
        message.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        footer().put(button("Save and test connection", height = 60) {
            val newUrl = url.text.toString().trim()
            val newKey = key.text.toString().trim()
            if (!Rules.isWebAppUrl(newUrl)) {
                url.error = "The URL starts with https://script.google.com/macros/s/ and ends with /exec"
                url.requestFocus()
                return@button
            }
            if (newKey.isEmpty()) {
                key.error = "Enter the key"
                key.requestFocus()
                return@button
            }
            store.url = newUrl
            store.key = newKey
            message.setTextColor(muted)
            message.text = "Testing the connection …"
            thread {
                val result = SheetClient.send(newUrl, JSONObject().put("action", "info").put("key", newKey))
                if (result is Result.Success) {
                    fun names(k: String) = result.answer.optJSONArray(k)?.let { l -> (0 until l.length()).map(l::getString) } ?: emptyList()
                    store.knownMountains = names("mountains")
                    store.knownAreas = names("areas")
                }
                runOnUiThread {
                    when (result) {
                        is Result.Success -> {
                            message.setTextColor(accent)
                            message.text = "Connected to “${result.answer.optString("spreadsheet")}”."
                            store.all().filter { it.status == Status.FAILED }.forEach { hike ->
                                store.update(hike.id) { it.copy(status = Status.PENDING, message = "") }
                            }
                            if (store.hasPending()) UploadJob.schedule(this@MainActivity)
                        }
                        is Result.Retry -> { message.setTextColor(warning); message.text = result.reason }
                        is Result.Rejected -> { message.setTextColor(warning); message.text = result.reason }
                    }
                }
            }
        })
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
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE).forEach { getButton(it).setTextColor(ui.accent) }
    }

    private fun statusText(hike: Hike): String = when (hike.status) {
        Status.RUNNING -> "In progress"
        Status.PENDING -> if (!store.isConnected) "Waiting for a connected spreadsheet" else "Uploads as soon as there is a connection"
        Status.FAILED -> "Not uploaded: ${hike.message}"
        Status.UPLOADED -> if (hike.message.isBlank()) "Saved in the spreadsheet" else hike.message
    }

    private fun countText(hike: Hike) = hike.points.count { it.time != null }.let { if (it == 1) "1 waypoint" else "$it waypoints" }
    private fun dateText(d: LocalDate): String = d.format(DATE)
    private fun daysText(hike: Hike): String = hike.days().let { t ->
        if (t.size == 1) dateText(t.first()) else "${dateText(t.first())} to ${dateText(t.last())}"
    }

    private companion object {
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        // German, because these words end up in a German spreadsheet.
        val QUICK_WORDS = listOf("los", "an", "ab", "Abzweig", "Gipfel", "Hütte", "Pause", "Parkplatz", "Auto an")
    }
}
