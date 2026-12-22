package io.github.jakoblau.hikelog

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

/** One line of a hike in the spreadsheet: a time, a text or both. */
data class SheetEntry(val time: String, val text: String)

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

class Cell(val text: String, val number: Double? = null)

class Sheet(
    val id: Int,
    val title: String,
    val rowCount: Int,
    val columnCount: Int,
    private val cells: List<List<Cell>>,
    /** IDs of the hikes that this app saved, by column. */
    val hikeIds: Map<Int, String>,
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
                    hikeIds = data?.optJSONArray("columnMetadata").objects().mapIndexedNotNull { index, column ->
                        column.optJSONArray("developerMetadata").objects()
                            .find { it.optString("metadataKey") == Layout.METADATA_KEY }
                            ?.let { index + 1 to it.getString("metadataValue") }
                    }.toMap(),
                )
            },
        )

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).map { optJSONObject(it) ?: JSONObject() }
    }
}

/**
 * Knows how hikes are arranged in the spreadsheet.
 *
 * Every mountain has its own sheet. The first hike uses column B, with the times in column A. Further hikes on
 * the same mountain use one column each, with time and text in one cell. The overview is left alone, because the
 * spreadsheet has its own script that fills it.
 */
object Layout {
    const val TEMPLATE = "Template"
    const val OVERVIEW = "Übersicht"
    const val METADATA_KEY = "hike-log-id"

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

    private val EPOCH: LocalDate = LocalDate.of(1899, 12, 30)
    private const val TIME = """\d{1,2}:\d{2}(?:\s*Uhr)?|\d{1,2}[.:]\d{2}\s*Uhr"""
    private val TIME_ONLY = Regex("(?:$TIME)", RegexOption.IGNORE_CASE)
    private val TIME_AND_TEXT = Regex("($TIME)\\s+(.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val DATE_IN_TEXT = Regex("""(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4}|\d{2})\b""")

    // ---------- Reading ----------

    fun hikes(spreadsheet: Spreadsheet): List<SheetHike> = spreadsheet.hikeSheets.flatMap { sheet ->
        (2..sheet.lastColumn).filter { column -> hasHike(sheet, column) }.map { column -> hike(sheet, column) }
    }.sortedByDescending { it.sortDate }

    private fun hasHike(sheet: Sheet, column: Int): Boolean =
        (DISTANCE..maxOf(sheet.lastRow, PARTICIPANTS)).any { sheet.text(it, column).isNotEmpty() }

    private fun hike(sheet: Sheet, column: Int): SheetHike {
        val date = sheet.cell(DATE, column)
        val day = date.number?.let { EPOCH.plusDays(it.toLong()) } ?: dayIn(date.text)
        val entries = (FIRST_ENTRY..sheet.lastRow).mapNotNull { row ->
            if (column == 2) entry(sheet.text(row, 1), sheet.text(row, 2)) else entry("", sheet.text(row, column))
        }
        return SheetHike(
            mountain = sheet.text(MOUNTAIN, 2).ifEmpty { sheet.title },
            area = sheet.text(AREA, 2),
            participants = sheet.text(PARTICIPANTS, column),
            date = date.text.trim(),
            sortDate = day?.toString() ?: "",
            distance = sheet.text(DISTANCE, column),
            ascent = sheet.text(ASCENT, column),
            duration = sheet.text(DURATION, column),
            entries = listOfNotNull(entry("", sheet.text(VARIANT, column))) + entries,
            hikeId = sheet.hikeIds[column],
            position = "${sheet.id}:$column",
        )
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
    private fun plainTime(text: String): String =
        if (TIME_ONLY.matches(text)) text.replace(Regex("[^0-9.:]"), "").replace('.', ':').padStart(5, '0') else text

    private fun dayIn(text: String): LocalDate? = DATE_IN_TEXT.findAll(text).lastOrNull()?.destructured?.let { (day, month, year) ->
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
        val entries = entries(hike, twoColumns = column == 2)
        if (column > sheet.columnCount) requests += append(sheetId, "COLUMNS", column - sheet.columnCount)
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
        requests += request("createDeveloperMetadata", "developerMetadata" to json(
            "metadataKey" to METADATA_KEY, "metadataValue" to hike.id, "visibility" to "DOCUMENT",
            "location" to json("dimensionRange" to json(
                "sheetId" to sheetId, "dimension" to "COLUMNS", "startIndex" to column - 1, "endIndex" to column,
            )),
        ))
        return json("requests" to JSONArray(requests))
    }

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
        val last = (2..sheet.lastColumn).lastOrNull { column -> (VARIANT..sheet.lastRow).any { sheet.text(it, column).isNotEmpty() } } ?: 1
        // Text in column A next to an empty column B would be overwritten.
        return if (last == 1 && sheet.lastRow >= POINTS) 3 else last + 1
    }

    private fun entries(hike: Hike, twoColumns: Boolean): List<List<JSONObject>> {
        fun row(first: String, second: String) =
            if (twoColumns) listOf(text(first), text(second)) else listOf(text("$first $second".trim()))
        val days = hike.points.groupBy { it.date }.toSortedMap().values.map { points ->
            points.map { p -> row(p.time?.let { "${it.hour}:${it.minute.toString().padStart(2, '0')} Uhr" } ?: "", p.text) }
        }
        val notes = hike.notes.lines().map(String::trim).filter(String::isNotEmpty).map { row(it, "") }
        // A blank row separates the days and the notes.
        return (days + listOf(notes)).filter { it.isNotEmpty() }.reduceOrNull { all, next -> all + listOf(row("", "")) + next } ?: emptyList()
    }

    private fun duration(hike: Hike): JSONObject = if (hike.days().size > 1) text("${hike.days().size} d") else number(hike.hours)

    /** One day: a real date. Several days: text such as "14. - 16.09.2023". */
    private fun date(hike: Hike): JSONObject {
        val from = hike.days().first()
        val to = hike.days().last()
        if (from == to) {
            return json(
                "userEnteredValue" to json("numberValue" to from.toEpochDay() - EPOCH.toEpochDay()),
                "userEnteredFormat" to json("numberFormat" to json("type" to "DATE", "pattern" to "dd.mm.yyyy")),
            )
        }
        val start = when {
            from.year != to.year -> String.format(Locale.ROOT, "%02d.%02d.%d", from.dayOfMonth, from.monthValue, from.year)
            from.month != to.month -> String.format(Locale.ROOT, "%02d.%02d.", from.dayOfMonth, from.monthValue)
            else -> String.format(Locale.ROOT, "%02d.", from.dayOfMonth)
        }
        return text(start + String.format(Locale.ROOT, " - %02d.%02d.%d", to.dayOfMonth, to.monthValue, to.year))
    }

    /** Written as a plain string, so that input such as "=..." never becomes a formula. */
    private fun text(value: String): JSONObject =
        if (value.isBlank()) JSONObject() else json("userEnteredValue" to json("stringValue" to value.trim()))

    private fun number(value: Double?): JSONObject =
        if (value == null) JSONObject() else json("userEnteredValue" to json("numberValue" to value))

    private fun write(sheetId: Int, row: Int, column: Int, rows: List<List<JSONObject>>): JSONObject = request(
        "updateCells",
        "start" to json("sheetId" to sheetId, "rowIndex" to row - 1, "columnIndex" to column - 1),
        "rows" to JSONArray(rows.map { json("values" to JSONArray(it)) }),
        // Only dates bring a format. Other cells keep the one from the template.
        "fields" to if (rows.flatten().any { it.has("userEnteredFormat") }) "userEnteredValue,userEnteredFormat.numberFormat" else "userEnteredValue",
    )

    private fun append(sheetId: Int, dimension: String, count: Int): JSONObject =
        request("appendDimension", "sheetId" to sheetId, "dimension" to dimension, "length" to count)

    private fun request(name: String, vararg values: Pair<String, Any>): JSONObject = json(name to json(*values))

    private fun json(vararg values: Pair<String, Any>): JSONObject =
        JSONObject().apply { values.forEach { (name, value) -> put(name, value) } }

    private fun normalized(text: String): String = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
}
