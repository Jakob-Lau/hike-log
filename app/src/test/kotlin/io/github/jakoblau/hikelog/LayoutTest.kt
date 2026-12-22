package io.github.jakoblau.hikelog

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class LayoutTest {
    private val sheets = FakeSheets()
    private val day = LocalDate.of(2026, 7, 18)

    private fun hike(mountain: String, vararg points: Waypoint, notes: String = "") = Hike(
        started = day, mountain = mountain, area = "Allgäu", participants = "Me", distanceKm = 12.5, ascentM = 900.0, hours = 6.5,
        notes = notes, points = points.toList(),
    )

    private fun point(time: String?, text: String, date: LocalDate = day) = Waypoint(date, time?.let(LocalTime::parse), text)

    private fun save(hike: Hike): Spreadsheet {
        sheets.apply(Layout.changes(sheets.read(), hike, newSheetId = 99))
        return sheets.read()
    }

    private fun column(sheet: Sheet, column: Int, rows: IntRange) = rows.map { sheet.text(it, column) }

    @Test
    fun `reads every column as a hike, newest first`() {
        val hikes = Layout.hikes(sheets.read())
        assertEquals(listOf("2021-09-26", "2006-09-07", "2003-06-11"), hikes.map { it.sortDate })
        assertEquals(listOf("Iseler", "A longer name", "Iseler"), hikes.map { it.mountain })
        assertEquals("6.+7.09.2006", hikes[1].date)
    }

    @Test
    fun `reads times, remarks and notes in both notations`() {
        val (first, _, second) = Layout.hikes(sheets.read())
        assertEquals(
            listOf(
                SheetEntry("", "Klettersteig"), SheetEntry("09:00", "Bahnfahrt"), SheetEntry("", "voll"),
                SheetEntry("12:25 - 13:00 Uhr", "Pause"), SheetEntry("", "nice weather"),
            ),
            first.entries,
        )
        assertEquals(listOf(SheetEntry("10:10", "Bergstation an, 5€"), SheetEntry("", "20min Pause")), second.entries)
    }

    @Test
    fun `a new mountain gets a visible copy of the template`() {
        val saved = save(hike("Säuling", point("07:15", "los"), point(null, "steep"), point("13:45", "an"), notes = "nice\n=1+1"))
        val sheet = saved.sheets.last()
        assertEquals("Säuling", sheet.title)
        assertEquals(listOf("7:15 Uhr", "", "13:45 Uhr", "", "nice", "=1+1"), column(sheet, 1, 11..16))
        assertEquals(listOf("Säuling", "Allgäu", "", "", "12.5", "900.0", "6.5", "18.07.2026", "Me", "", "los", "steep", "an"), column(sheet, 2, 1..13))
        assertTrue(sheets.formulas.isEmpty())
        assertTrue(99 in sheets.visible)
    }

    @Test
    fun `a known mountain gets the next column and the others stay`() {
        val before = sheets.read().sheets.first { it.title == "Iseler" }
        val hike = hike(" iseler ", point("07:15", "los"), notes = "nice")
        val saved = save(hike)
        val after = saved.sheets.first { it.title == "Iseler" }
        assertEquals(4, saved.sheets.size)
        for (column in 1..3) assertEquals(column(before, column, 1..20), column(after, column, 1..20))
        assertEquals(listOf("12.5", "900.0", "6.5", "18.07.2026", "Me", "", "7:15 Uhr los", "", "nice"), column(after, 4, 5..13))
        assertTrue(saved.contains(hike.id))
    }

    @Test
    fun `finds the sheet by the full name in the first row`() {
        assertEquals("Short name", Layout.findSheet(sheets.read(), "a longer  name")?.title)
        assertNull(Layout.findSheet(sheets.read(), "Template"))
    }

    @Test
    fun `days are separated and the period is text`() {
        val sheet = save(hike("Tour", point("10:00", "a"), point("08:00", "b", day.plusDays(20)))).sheets.last()
        assertEquals(listOf("10:00 Uhr", "", "8:00 Uhr"), column(sheet, 1, 11..13))
        assertEquals(listOf("2 d", "18.07. - 07.08.2026"), column(sheet, 2, 7..8))
    }

    @Test
    fun `what the app saves is read back as the same hike`() {
        val hike = hike("Säuling", point("07:15", "los"), point(null, "steep"))
        val read = Layout.hikes(save(hike)).single { it.hikeId == hike.id }
        assertEquals(listOf(SheetEntry("07:15", "los"), SheetEntry("", "steep")), read.entries)
        assertEquals("2026-07-18", read.sortDate)
        assertEquals(read, HikeJson.readSheetHike(JSONObject(HikeJson.write(read).toString())))
    }

    @Test
    fun `the overview and the template are never changed`() {
        fun untouched() = sheets.read().let { s -> listOf("Übersicht", "Template").map { name -> s.sheets.first { it.title == name }.let { t -> (1..20).map { column(t, it, 1..20) } } } }
        val before = untouched()
        save(hike("Template", point("07:15", "los")))
        assertEquals(before, untouched())
    }

    @Test
    fun `a sheet that is too small grows`() {
        val many = (0 until 40).map { point("08:%02d".format(it), "p$it") }.toTypedArray()
        val sheet = save(hike("Iseler", *many)).sheets.first { it.title == "Iseler" }
        assertEquals("8:39 Uhr p39", sheet.text(50, 4))
        assertEquals(50, sheet.rowCount)
        assertEquals(4, sheet.columnCount)
    }

    @Test
    fun `a missing template is reported`() {
        val spreadsheet = Spreadsheet("x", emptyList())
        val error = runCatching { Layout.changes(spreadsheet, hike("New"), 1) }.exceptionOrNull() as SheetsException
        assertFalse(error.retry)
    }
}

/** Applies batch updates like Google Sheets, as far as the app uses them. */
class FakeSheets {
    private class Page(val id: Int, var title: String, var rows: Int, var columns: Int, val cells: MutableMap<Pair<Int, Int>, JSONObject>)

    private val pages = mutableListOf(
        page(1, "Übersicht", listOf("Übersicht"), emptyList(), listOf("Berg", "Gebiet")),
        page(2, "Template", *LABELS.map { listOf(it) }.toTypedArray()),
        page(3, "Short name", *head("A longer name", "Tirol", "6.+7.09.2006"), emptyList(), listOf("9:15 Uhr", "start")),
        page(
            4, "Iseler", *head("Iseler", "Allgäu", 44465, 37783).also { it[3] = listOf("", "Klettersteig") }, emptyList(),
            listOf("09:00", "Bahnfahrt", "10:10 Uhr Bergstation an, 5€"), listOf("", "voll", "20min Pause"),
            listOf("12:25 - 13:00 Uhr", "Pause"), emptyList(), listOf("nice weather"),
        ),
    )
    private val markers = mutableListOf<Triple<Int, Int, String>>()
    val formulas = mutableListOf<String>()
    val visible = mutableSetOf<Int>()

    fun read(): Spreadsheet = Spreadsheet.parse(json())

    fun json(): JSONObject = JSONObject().put("properties", JSONObject().put("title", "Hikes")).put("sheets", JSONArray(pages.map { page ->
        val height = page.cells.keys.maxOfOrNull { it.first + 1 } ?: 0
        val width = page.cells.keys.maxOfOrNull { it.second + 1 } ?: 0
        JSONObject()
            .put("properties", JSONObject().put("sheetId", page.id).put("title", page.title)
                .put("gridProperties", JSONObject().put("rowCount", page.rows).put("columnCount", page.columns)))
            .put("data", JSONArray().put(JSONObject()
                .put("rowData", JSONArray((0 until height).map { r ->
                    JSONObject().put("values", JSONArray((0 until width).map { c -> page.cells[r to c] ?: JSONObject() }))
                }))
                .put("columnMetadata", JSONArray((0 until page.columns).map { c ->
                    val ids = markers.filter { it.first == page.id && it.second == c }
                    if (ids.isEmpty()) JSONObject() else JSONObject().put("developerMetadata", JSONArray(ids.map {
                        JSONObject().put("metadataKey", Layout.METADATA_KEY).put("metadataValue", it.third)
                    }))
                }))))
    }))

    fun apply(body: JSONObject) {
        val requests = body.getJSONArray("requests")
        for (i in 0 until requests.length()) {
            val name = requests.getJSONObject(i).keys().next()
            val request = requests.getJSONObject(i).getJSONObject(name)
            when (name) {
                "duplicateSheet" -> {
                    val source = page(request.getInt("sourceSheetId"))
                    check(pages.none { it.title == request.getString("newSheetName") })
                    pages += Page(request.getInt("newSheetId"), request.getString("newSheetName"), source.rows, source.columns, source.cells.toMutableMap())
                }
                "updateSheetProperties" -> visible += request.getJSONObject("properties").getInt("sheetId")
                "appendDimension" -> page(request.getInt("sheetId")).let {
                    if (request.getString("dimension") == "ROWS") it.rows += request.getInt("length") else it.columns += request.getInt("length")
                }
                "updateCells" -> updateCells(request)
                "createDeveloperMetadata" -> request.getJSONObject("developerMetadata").let {
                    val range = it.getJSONObject("location").getJSONObject("dimensionRange")
                    markers += Triple(range.getInt("sheetId"), range.getInt("startIndex"), it.getString("metadataValue"))
                }
                else -> error("unknown request $name")
            }
        }
    }

    private fun updateCells(request: JSONObject) {
        val start = request.getJSONObject("start")
        val page = page(start.getInt("sheetId"))
        val rows = request.getJSONArray("rows")
        for (r in 0 until rows.length()) {
            val values = rows.getJSONObject(r).getJSONArray("values")
            for (c in 0 until values.length()) {
                val at = start.getInt("rowIndex") + r to start.getInt("columnIndex") + c
                check(at.first < page.rows && at.second < page.columns) { "outside the sheet" }
                val value = values.getJSONObject(c).optJSONObject("userEnteredValue")
                when {
                    value == null -> page.cells.remove(at)
                    value.has("stringValue") -> page.cells[at] = cell(value.getString("stringValue"))
                    value.has("numberValue") -> page.cells[at] = cell(value.getDouble("numberValue"), values.getJSONObject(c).has("userEnteredFormat"))
                    else -> formulas += value.toString()
                }
            }
        }
    }

    private fun page(id: Int) = pages.first { it.id == id }

    private fun page(id: Int, title: String, vararg rows: List<Any>) = Page(
        id, title, 20, maxOf(2, rows.maxOf { it.size }),
        rows.flatMapIndexed { r, row -> row.mapIndexed { c, v -> (r to c) to if (v is Int) cell(v.toDouble(), date = true) else cell(v as String) } }
            .filter { it.second.getString("formattedValue").isNotEmpty() }.toMap().toMutableMap(),
    )

    private companion object {
        val LABELS = listOf("Berg", "Gebiet", "", "", "Strecke [km]", "Höhenmeter [hm]", "Zeit [h]", "Datum", "Wer")

        fun head(mountain: String, area: String, vararg dates: Any): Array<List<Any>> = LABELS.mapIndexed { i, label ->
            when (i) {
                0 -> listOf(label, mountain)
                1 -> listOf(label, area)
                7 -> listOf(label, *dates)
                else -> listOf<Any>(label)
            }
        }.toTypedArray()

        fun cell(text: String): JSONObject = JSONObject().put("formattedValue", text)

        fun cell(number: Double, date: Boolean): JSONObject {
            val text = if (date) LocalDate.of(1899, 12, 30).plusDays(number.toLong()).let { "%02d.%02d.%d".format(it.dayOfMonth, it.monthValue, it.year) } else number.toString()
            return cell(text).put("effectiveValue", JSONObject().put("numberValue", number))
        }
    }
}
