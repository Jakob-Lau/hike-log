package io.github.jakoblau.hikelog

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

/** One line of a hike in the spreadsheet: a time, a text or both. */
data class SheetEntry(
    val time: String,
    val text: String,
    val position: GeoPoint? = null,
    /** While the hike is edited: the index of this entry before the edit. Null for new entries. */
    val source: Int? = null,
)

/** A hike as it stands in the spreadsheet. Values stay text, because older hikes were typed by hand. */
data class SheetHike(
    val mountain: String,
    val area: String,
    val participants: String,
    val date: String,
    /** The last day in ISO format, for sorting. Empty if the date can't be read. */
    val sortDate: String,
    val distance: String,
    val ascent: String,
    val duration: String,
    val entries: List<SheetEntry>,
    /** Set if this app saved the hike. */
    val hikeId: String?,
    /** Sheet and column, which together identify the hike. */
    val position: String,
)

/** A change to a hike in the spreadsheet that has not been saved there yet. */
data class SheetEdit(val original: SheetHike, val changed: SheetHike, val failed: Boolean = false, val message: String = "") {
    /** The same edit after [saved] has reached the spreadsheet while the user was already changing the hike again. */
    fun after(saved: SheetEdit): SheetEdit {
        val indices = saved.changed.entries.withIndex().filter { it.value.source != null }.associate { it.value.source to it.index }
        return SheetEdit(
            saved.changed.settled(),
            changed.copy(entries = changed.entries.map { entry -> entry.copy(source = entry.source?.let { indices[it] }) }),
        )
    }
}

fun SheetHike.settled(): SheetHike = copy(entries = entries.map { it.copy(source = null) })

fun SheetHike.editable(): SheetHike = copy(entries = entries.mapIndexed { index, entry -> entry.copy(source = index) })

class Cell(val text: String, val number: Double? = null)

class Sheet(
    val id: Int,
    val title: String,
    val rowCount: Int,
    val columnCount: Int,
    private val cells: List<List<Cell>>,
    /** IDs of the hikes that this app saved, by column. */
    val hikeIds: Map<Int, String>,
    /** IDs of the hikes that the columns with positions belong to, by column. */
    val positionIds: Map<Int, String>,
) {
    val lastRow: Int = cells.indexOfLast { row -> row.any { it.text.isNotBlank() } } + 1
    val lastColumn: Int = cells.maxOfOrNull { row -> row.indexOfLast { it.text.isNotBlank() } + 1 } ?: 0

    /** Rows and columns count from 1, as in the spreadsheet. */
    fun cell(row: Int, column: Int): Cell = cells.getOrNull(row - 1)?.getOrNull(column - 1) ?: EMPTY

    fun text(row: Int, column: Int): String = cell(row, column).text.trim()

    private companion object {
        val EMPTY = Cell("")
    }
}

class Spreadsheet(val title: String, val sheets: List<Sheet>) {
    val template: Sheet? get() = sheets.find { it.title == Layout.TEMPLATE }
    val hikeSheets: List<Sheet> get() = sheets.filter { it.title != Layout.TEMPLATE && it.title != Layout.OVERVIEW }

    fun contains(hikeId: String): Boolean = sheets.any { hikeId in it.hikeIds.values }

    companion object {
        /** The parts of the spreadsheet that [parse] needs. */
        const val FIELDS = "properties.title,sheets(properties(sheetId,title,gridProperties(rowCount,columnCount))," +
            "data(rowData(values(formattedValue,effectiveValue)),columnMetadata(developerMetadata(metadataKey,metadataValue))))"

        fun parse(json: JSONObject): Spreadsheet = Spreadsheet(
            json.getJSONObject("properties").getString("title"),
            json.getJSONArray("sheets").objects().map { sheet ->
                val properties = sheet.getJSONObject("properties")
                val grid = properties.optJSONObject("gridProperties")
                val data = sheet.optJSONArray("data")?.optJSONObject(0)
                Sheet(
                    id = properties.optInt("sheetId"),
                    title = properties.getString("title"),
                    rowCount = grid?.optInt("rowCount") ?: 0,
                    columnCount = grid?.optInt("columnCount") ?: 0,
                    cells = data?.optJSONArray("rowData").objects().map { row ->
                        row.optJSONArray("values").objects().map { cell ->
                            Cell(
                                cell.optString("formattedValue"),
                                cell.optJSONObject("effectiveValue")?.optDouble("numberValue")?.takeUnless(Double::isNaN),
                            )
                        }
                    },
                    hikeIds = markers(data, Layout.METADATA_KEY),
                    positionIds = markers(data, Layout.POSITIONS_KEY),
                )
            },
        )

        private fun markers(data: JSONObject?, key: String): Map<Int, String> =
            data?.optJSONArray("columnMetadata").objects().mapIndexedNotNull { index, column ->
                column.optJSONArray("developerMetadata").objects().find { it.optString("metadataKey") == key }
                    ?.let { index + 1 to it.getString("metadataValue") }
            }.toMap()

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).map { optJSONObject(it) ?: JSONObject() }
    }
}

/**
 * Knows how hikes are arranged in the spreadsheet.
 *
 * Every mountain has its own sheet. The first hike uses column B, with the times in column A. Further hikes on
 * the same mountain use one column each, with time and text in one cell. Positions stand in columns of their own to
 * the right of all hikes, in the same rows as the waypoints. The overview is left alone, because the
 * spreadsheet has its own script that fills it.
 */
object Layout {
    const val TEMPLATE = "Template"
    const val OVERVIEW = "Übersicht"
    const val METADATA_KEY = "hike-log-id"
    const val POSITIONS_KEY = "hike-log-positions-of"

    private const val MOUNTAIN = 1
    private const val AREA = 2
    private const val VARIANT = 4
    private const val DISTANCE = 5
    private const val ASCENT = 6
    private const val DURATION = 7
    private const val DATE = 8
    private const val PARTICIPANTS = 9
    private const val FIRST_ENTRY = 10
    private const val POINTS = 11
    private const val POSITIONS_TITLE = "GPS"

    private val EPOCH: LocalDate = LocalDate.of(1899, 12, 30)
    private const val TIME = """\d{1,2}:\d{2}(?:\s*Uhr)?|\d{1,2}[.:]\d{2}\s*Uhr"""
    private val TIME_ONLY = Regex("(?:$TIME)", RegexOption.IGNORE_CASE)
    private val SHORT_TIME = Regex("""\d{1,2}\.\d{2}""")
    private val PLAIN_TIME = Regex("""\d{2}:\d{2}""")
    private val SINGLE_DAY = Regex("""\d{1,2}\.\s*\d{1,2}\.\s*\d{2,4}""")
    private val TIME_AND_TEXT = Regex("($TIME)\\s+(.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val DATE_IN_TEXT = Regex("""(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4}|\d{2})\b""")

    // ---------- Reading ----------

    fun hikes(spreadsheet: Spreadsheet): List<SheetHike> = spreadsheet.hikeSheets.flatMap { sheet ->
        (2..sheet.lastColumn).filter { column -> hasHike(sheet, column) }.map { column -> hike(sheet, column) }
    }.sortedByDescending { it.sortDate }

    private fun hasHike(sheet: Sheet, column: Int): Boolean =
        !hasPositions(sheet, column) && (DISTANCE..maxOf(sheet.lastRow, PARTICIPANTS)).any { sheet.text(it, column).isNotEmpty() }

    private fun hasPositions(sheet: Sheet, column: Int): Boolean = column in sheet.positionIds ||
        (sheet.text(FIRST_ENTRY, column).startsWith(POSITIONS_TITLE) && (DISTANCE..PARTICIPANTS).all { sheet.text(it, column).isEmpty() })

    /** Finds the positions of a hike by the marker, or by the title if a copied file has lost its markers. */
    private fun positionsColumn(sheet: Sheet, column: Int): Int? {
        val id = sheet.hikeIds[column]
        return sheet.positionIds.entries.find { id != null && it.value == id }?.key
            ?: (3..sheet.lastColumn).find {
                it !in sheet.positionIds && hasPositions(sheet, it) && sheet.text(FIRST_ENTRY, it) == positionsTitle(sheet, column, sheet.text(DATE, column))
            }
    }

    /** Hikes on the same mountain with the same date, or without one, are numbered, so that each has its own title. */
    private fun positionsTitle(sheet: Sheet, column: Int, date: String): String {
        val number = (2 until column).count { hasHike(sheet, it) && sheet.text(DATE, it) == date } + 1
        return listOfNotNull(POSITIONS_TITLE, date.ifEmpty { null }, if (number > 1) "($number)" else null).joinToString(" ")
    }

    private fun hike(sheet: Sheet, column: Int): SheetHike {
        val date = sheet.cell(DATE, column)
        val day = date.number?.let { EPOCH.plusDays(it.toLong()) } ?: dayIn(date.text)
        return SheetHike(
            mountain = sheet.text(MOUNTAIN, 2).ifEmpty { sheet.title },
            area = sheet.text(AREA, 2),
            participants = sheet.text(PARTICIPANTS, column),
            date = date.text.trim(),
            sortDate = day?.toString() ?: "",
            distance = sheet.text(DISTANCE, column),
            ascent = sheet.text(ASCENT, column),
            duration = sheet.text(DURATION, column),
            entries = entries(sheet, column).map { it.second },
            hikeId = sheet.hikeIds[column],
            position = "${sheet.id}:$column",
        )
    }

    /** The entries of a hike with their rows. */
    private fun entries(sheet: Sheet, column: Int): List<Pair<Int, SheetEntry>> {
        val positions = positionsColumn(sheet, column)
        return (listOf(VARIANT) + (FIRST_ENTRY..sheet.lastRow)).mapNotNull { row ->
            val first = if (column == 2 && row != VARIANT) sheet.text(row, 1) else ""
            val position = positions?.let { GeoPoint.parse(sheet.text(row, it)) }
            entry(first, sheet.text(row, column))?.let { row to it.copy(position = position) }
        }
    }

    private fun entry(first: String, second: String): SheetEntry? = when {
        first.isEmpty() && second.isEmpty() -> null
        first.isEmpty() -> TIME_AND_TEXT.matchEntire(second)
            ?.let { SheetEntry(plainTime(it.groupValues[1]), it.groupValues[2].trim()) }
            ?: SheetEntry("", second)
        second.isEmpty() && !TIME_ONLY.matches(first) -> SheetEntry("", first)
        else -> SheetEntry(plainTime(first), second)
    }

    /** "9:15 Uhr" becomes "09:15". Anything else, such as "12:25 - 13:00 Uhr", keeps its wording. */
    fun plainTime(text: String): String =
        if (TIME_ONLY.matches(text) || SHORT_TIME.matches(text)) text.replace(Regex("[^0-9.:]"), "").replace('.', ':').padStart(5, '0') else text

    fun dayIn(text: String): LocalDate? = DATE_IN_TEXT.findAll(text).lastOrNull()?.destructured?.let { (day, month, year) ->
        runCatching { LocalDate.of(year.toInt().let { if (it < 100) 2000 + it else it }, month.toInt(), day.toInt()) }.getOrNull()
    }

    // ---------- Writing ----------

    /**
     * The changes that add [hike] to the spreadsheet. Google applies them all or not at all, and they include a hidden
     * marker with the ID of the hike, so a repeated upload can be recognised.
     */
    fun changes(spreadsheet: Spreadsheet, hike: Hike, newSheetId: Int): JSONObject {
        val existing = findSheet(spreadsheet, hike.mountain)
        val requests = mutableListOf<JSONObject>()
        val sheet = existing ?: (spreadsheet.template ?: throw SheetsException("The sheet \"$TEMPLATE\" is missing in the spreadsheet.", retry = false))
        val sheetId = existing?.id ?: newSheetId
        if (existing == null) {
            requests += request("duplicateSheet", "sourceSheetId" to sheet.id, "newSheetId" to newSheetId,
                "insertSheetIndex" to spreadsheet.sheets.size, "newSheetName" to newTitle(spreadsheet, hike.mountain))
            requests += request("updateSheetProperties", "properties" to json("sheetId" to newSheetId, "hidden" to false), "fields" to "hidden")
        }
        val column = if (existing == null) 2 else freeColumn(existing)
        val lines = lines(hike)
        val entries = lines.map { if (column == 2) listOf(text(timeText(it.time)), text(it.text)) else listOf(text(oneCell(it))) }
        // Hikes stay next to each other, so columns with positions move to the right.
        val moved = if (hasPositions(sheet, column)) 1 else 0
        if (moved > 0) requests += request("insertDimension", "inheritFromBefore" to true, "range" to columns(sheetId, column))
        val positions = if (lines.any { it.position != null }) maxOf(sheet.lastColumn + moved, column) + 1 else null
        val missingColumns = (positions ?: column) - sheet.columnCount - moved
        if (missingColumns > 0) requests += append(sheetId, "COLUMNS", missingColumns)
        val missingRows = POINTS - 1 + entries.size - sheet.rowCount
        if (missingRows > 0) requests += append(sheetId, "ROWS", missingRows)

        if (existing == null || sheet.text(MOUNTAIN, 2).isEmpty()) requests += write(sheetId, MOUNTAIN, 2, listOf(listOf(text(hike.mountain))))
        if (hike.area.isNotEmpty() && (existing == null || sheet.text(AREA, 2).isEmpty())) {
            requests += write(sheetId, AREA, 2, listOf(listOf(text(hike.area))))
        }
        requests += write(sheetId, DISTANCE, column, listOf(
            listOf(number(hike.distanceKm)), listOf(number(hike.ascentM)), listOf(duration(hike)), listOf(date(hike)), listOf(text(hike.participants)),
        ))
        if (entries.isNotEmpty()) requests += write(sheetId, POINTS, if (column == 2) 1 else column, entries)
        requests += marker(sheetId, column, METADATA_KEY, hike.id)
        if (positions != null) {
            requests += write(sheetId, FIRST_ENTRY, positions, listOf(listOf(text(positionsTitle(sheet, column, dateText(hike))))) + lines.map { listOf(position(it)) })
            requests += marker(sheetId, positions, POSITIONS_KEY, hike.id)
        }
        return json("requests" to JSONArray(requests))
    }

    // ---------- Editing ----------

    /**
     * The changes that carry out [edit], or null if the spreadsheet already has them. Only cells that differ are
     * written, so hand-typed values and formats of the others stay as they are.
     */
    fun changes(spreadsheet: Spreadsheet, edit: SheetEdit): JSONObject? {
        val (sheet, column) = locate(spreadsheet, edit)
        val old = edit.original
        val new = edit.changed
        val current = hike(sheet, column)
        val areaIsSaved = old.area == new.area || current.area == new.area
        if (sameColumn(current, new) && areaIsSaved && current.hikeId == new.hikeId) return null
        if (!sameColumn(current, old) || (!areaIsSaved && current.area != old.area)) {
            throw SheetsException("This hike has been changed in the spreadsheet in the meantime. Discard your changes here and edit it again.", retry = false)
        }
        val requests = mutableListOf<JSONObject>()
        fun put(row: Int, at: Int, cell: JSONObject) { requests += write(sheet.id, row, at, listOf(listOf(cell))) }
        fun numberOrText(value: String) = Rules.parseNumber(value)?.let(::number) ?: text(value)
        if (!areaIsSaved) put(AREA, 2, text(new.area))
        if (old.distance != new.distance) put(DISTANCE, column, numberOrText(new.distance))
        if (old.ascent != new.ascent) put(ASCENT, column, numberOrText(new.ascent))
        if (old.duration != new.duration) put(DURATION, column, numberOrText(new.duration))
        if (old.date != new.date) put(DATE, column, dayIn(new.date)?.takeIf { SINGLE_DAY.matches(new.date) }?.let(::day) ?: text(new.date))
        if (old.participants != new.participants) put(PARTICIPANTS, column, text(new.participants))
        requests += entryChanges(sheet, column, new)
        if (new.hikeId != null && current.hikeId == null) requests += marker(sheet.id, column, METADATA_KEY, new.hikeId)
        return json("requests" to JSONArray(requests))
    }

    private fun locate(spreadsheet: Spreadsheet, edit: SheetEdit): Pair<Sheet, Int> {
        val id = edit.changed.hikeId
        val all = spreadsheet.hikeSheets.flatMap { sheet -> (2..sheet.lastColumn).map { sheet to it } }
        return all.find { (sheet, column) -> id != null && sheet.hikeIds[column] == id }
            ?: all.find { (sheet, column) -> "${sheet.id}:$column" == edit.original.position }
            ?: throw SheetsException("This hike is no longer in the spreadsheet.", retry = false)
    }

    /** Compares what stands in the column of the hike, no matter how numbers and dates are written. */
    private fun sameColumn(a: SheetHike, b: SheetHike): Boolean {
        fun number(value: String) = Rules.parseNumber(value) ?: value.trim()
        fun content(hike: SheetHike) = listOf(
            number(hike.distance), number(hike.ascent), number(hike.duration), hike.participants.trim(),
            if (SINGLE_DAY.matches(hike.date)) dayIn(hike.date) else hike.date.trim(),
            hike.entries.map { Triple(plainTime(it.time), it.text.trim(), it.position) },
        )
        return content(a) == content(b)
    }

    /** Works from the bottom to the top, so that the rows above keep their numbers. */
    private fun entryChanges(sheet: Sheet, column: Int, hike: SheetHike): List<JSONObject> {
        val entries = hike.entries
        val old = entries(sheet, column)
        val oldPositions = positionsColumn(sheet, column)
        val firstColumn = if (column == 2) 1 else column
        val requests = mutableListOf<JSONObject>()
        fun put(row: Int, at: Int, value: String) { requests += write(sheet.id, row, at, listOf(listOf(text(value)))) }
        fun shift(name: String, row: Int, count: Int) {
            listOfNotNull(firstColumn..column, oldPositions?.let { it..it }).forEach { columns ->
                requests += request(name, "shiftDimension" to "ROWS", "range" to json(
                    "sheetId" to sheet.id, "startRowIndex" to row - 1, "endRowIndex" to row - 1 + count,
                    "startColumnIndex" to columns.first - 1, "endColumnIndex" to columns.last,
                ))
            }
        }

        entries.forEach { entry ->
            val (row, before) = old[entry.source ?: return@forEach]
            if (before.time == entry.time && before.text == entry.text) return@forEach
            when {
                column != 2 || row == VARIANT || (before.time.isNotEmpty() && sheet.text(row, 1).isEmpty()) -> put(row, column, oneCell(entry))
                // A remark in the first column stays there.
                before.time.isEmpty() && sheet.text(row, 1).isNotEmpty() && entry.time.isEmpty() -> put(row, 1, entry.text)
                else -> {
                    if (before.time != entry.time) put(row, 1, timeText(entry.time))
                    if (before.text != entry.text || sheet.text(row, 2) != entry.text) put(row, 2, entry.text)
                }
            }
        }

        val added = entries.count { it.source == null }
        val lastRow = maxOf(old.lastOrNull()?.first ?: 0, POINTS - 1)
        if (lastRow + added > sheet.rowCount) requests += append(sheet.id, "ROWS", lastRow + added - sheet.rowCount)

        // New entries follow the entry above them. Without one they go before the next entry.
        val insertions = mutableMapOf<Int, MutableList<SheetEntry>>()
        entries.forEachIndexed { index, entry ->
            if (entry.source != null) return@forEachIndexed
            val above = entries.take(index).lastOrNull { it.source != null }?.let { old[it.source!!].first }
            val below = entries.drop(index).firstOrNull { it.source != null }?.let { old[it.source!!].first }
            val row = if (above != null && above >= FIRST_ENTRY) above + 1 else below?.takeIf { it >= FIRST_ENTRY } ?: POINTS
            insertions.getOrPut(row) { mutableListOf() } += entry
        }
        val kept = entries.mapNotNull { it.source }.toSet()
        val removed = old.filterIndexed { index, _ -> index !in kept }.map { it.first }
        (insertions.keys + removed).sortedDescending().forEach { row ->
            if (row in removed) if (row == VARIANT) put(row, column, "") else shift("deleteRange", row, 1)
            insertions[row]?.let { new ->
                shift("insertRange", row, new.size)
                requests += write(sheet.id, row, firstColumn, new.map {
                    if (column == 2) listOf(text(timeText(it.time)), text(it.text)) else listOf(text(oneCell(it)))
                })
            }
        }

        // Positions come last, when every entry is in its new row.
        fun rowsBefore(row: Int) = insertions.filterKeys { it < row }.values.sumOf { it.size } - removed.count { it in FIRST_ENTRY until row }
        val positions = oldPositions ?: (sheet.lastColumn + 1).takeIf { entries.any { it.position != null } } ?: return requests
        if (oldPositions == null) {
            if (positions > sheet.columnCount) requests += append(sheet.id, "COLUMNS", positions - sheet.columnCount)
        }
        if (positions !in sheet.positionIds && hike.hikeId != null) requests += marker(sheet.id, positions, POSITIONS_KEY, hike.hikeId)
        if (oldPositions == null || hike.date != sheet.text(DATE, column)) put(FIRST_ENTRY, positions, positionsTitle(sheet, column, hike.date))
        entries.forEach { entry ->
            if (entry.source != null && old[entry.source].second.position == entry.position) return@forEach
            val row = if (entry.source != null) {
                val before = old[entry.source].first
                if (before == VARIANT) VARIANT else before + rowsBefore(before) + (insertions[before]?.size ?: 0)
            } else {
                val at = insertions.entries.first { (_, new) -> new.any { it === entry } }
                at.key + rowsBefore(at.key) + at.value.indexOfFirst { it === entry }
            }
            requests += write(sheet.id, row, positions, listOf(listOf(position(entry))))
        }
        return requests
    }

    private fun oneCell(entry: SheetEntry): String = "${timeText(entry.time)} ${entry.text}".trim()

    /** The opposite of [plainTime]. */
    private fun timeText(time: String): String = if (PLAIN_TIME.matches(time)) time.removePrefix("0") + " Uhr" else time

    fun findSheet(spreadsheet: Spreadsheet, mountain: String): Sheet? {
        val wanted = normalized(mountain)
        return spreadsheet.hikeSheets.find { normalized(it.title) == wanted }
            ?: spreadsheet.hikeSheets.find { normalized(it.text(MOUNTAIN, 2)) == wanted }
    }

    private fun newTitle(spreadsheet: Spreadsheet, mountain: String): String {
        val title = mountain.trim().take(90)
        return if (spreadsheet.sheets.any { normalized(it.title) == normalized(title) }) "$title (2)" else title
    }

    /** The column after the last one with content below the title, starting with column B. */
    private fun freeColumn(sheet: Sheet): Int {
        val last = (2..sheet.lastColumn).lastOrNull { column -> !hasPositions(sheet, column) && (VARIANT..sheet.lastRow).any { sheet.text(it, column).isNotEmpty() } } ?: 1
        // Text in column A next to an empty column B would be overwritten.
        return if (last == 1 && sheet.lastRow >= POINTS) 3 else last + 1
    }

    private fun lines(hike: Hike): List<SheetEntry> {
        val days = hike.points.groupBy { it.date }.toSortedMap().values.map { points -> points.map { SheetEntry(it.timeText(), it.text, it.position) } }
        // Notes start in the first column.
        val notes = hike.notes.lines().map(String::trim).filter(String::isNotEmpty).map { SheetEntry(it, "") }
        // A blank row separates the days and the notes.
        return (days + listOf(notes)).filter { it.isNotEmpty() }.reduceOrNull { all, next -> all + SheetEntry("", "") + next } ?: emptyList()
    }

    private fun duration(hike: Hike): JSONObject = if (hike.days().size > 1) text("${hike.days().size} d") else number(hike.hours)

    /** One day: a real date. Several days: text such as "14. - 16.09.2023". */
    private fun date(hike: Hike): JSONObject = hike.days().let { if (it.size == 1) day(it.first()) else text(dateText(hike)) }

    private fun dateText(hike: Hike): String {
        val from = hike.days().first()
        val to = hike.days().last()
        if (from == to) return String.format(Locale.ROOT, "%02d.%02d.%d", from.dayOfMonth, from.monthValue, from.year)
        val start = when {
            from.year != to.year -> String.format(Locale.ROOT, "%02d.%02d.%d", from.dayOfMonth, from.monthValue, from.year)
            from.month != to.month -> String.format(Locale.ROOT, "%02d.%02d.", from.dayOfMonth, from.monthValue)
            else -> String.format(Locale.ROOT, "%02d.", from.dayOfMonth)
        }
        return start + String.format(Locale.ROOT, " - %02d.%02d.%d", to.dayOfMonth, to.monthValue, to.year)
    }

    private fun day(date: LocalDate): JSONObject = json(
        "userEnteredValue" to json("numberValue" to date.toEpochDay() - EPOCH.toEpochDay()),
        "userEnteredFormat" to json("numberFormat" to json("type" to "DATE", "pattern" to "dd.mm.yyyy")),
    )

    /** Written as a plain string, so that input such as "=..." never becomes a formula. */
    private fun text(value: String): JSONObject =
        if (value.isBlank()) JSONObject() else json("userEnteredValue" to json("stringValue" to value.trim()))

    private fun position(entry: SheetEntry): JSONObject = text(entry.position?.toString() ?: "")

    private fun number(value: Double?): JSONObject =
        if (value == null) JSONObject() else json("userEnteredValue" to json("numberValue" to value))

    private fun write(sheetId: Int, row: Int, column: Int, rows: List<List<JSONObject>>): JSONObject = request(
        "updateCells",
        "start" to json("sheetId" to sheetId, "rowIndex" to row - 1, "columnIndex" to column - 1),
        "rows" to JSONArray(rows.map { json("values" to JSONArray(it)) }),
        // Only dates bring a format. Other cells keep the one from the template.
        "fields" to if (rows.flatten().any { it.has("userEnteredFormat") }) "userEnteredValue,userEnteredFormat.numberFormat" else "userEnteredValue",
    )

    private fun marker(sheetId: Int, column: Int, key: String, hikeId: String): JSONObject = request("createDeveloperMetadata", "developerMetadata" to json(
        "metadataKey" to key, "metadataValue" to hikeId, "visibility" to "DOCUMENT",
        "location" to json("dimensionRange" to columns(sheetId, column)),
    ))

    private fun columns(sheetId: Int, column: Int): JSONObject =
        json("sheetId" to sheetId, "dimension" to "COLUMNS", "startIndex" to column - 1, "endIndex" to column)

    private fun append(sheetId: Int, dimension: String, count: Int): JSONObject =
        request("appendDimension", "sheetId" to sheetId, "dimension" to dimension, "length" to count)

    private fun request(name: String, vararg values: Pair<String, Any>): JSONObject = json(name to json(*values))

    private fun json(vararg values: Pair<String, Any>): JSONObject =
        JSONObject().apply { values.forEach { (name, value) -> put(name, value) } }

    private fun normalized(text: String): String = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
}
