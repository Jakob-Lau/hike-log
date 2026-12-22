package io.github.jakoblau.hikelog

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Keeps all hikes in one file on the phone and writes every change immediately. */
class HikeStore private constructor(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "hikes.json"))
    private val sheetFile = AtomicFile(File(context.filesDir, "sheet-hikes.json"))
    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var hikes: List<Hike> = read(file).map { HikeJson.read(it) }

    /** Called after every change, also from background threads. */
    @Volatile
    var onChange: (() -> Unit)? = null

    var spreadsheetId: String
        get() = text("spreadsheetId")
        set(value) = setText("spreadsheetId", value)
    var spreadsheetName: String
        get() = text("spreadsheetName")
        set(value) = setText("spreadsheetName", value)
    var participants: String
        get() = text("participants")
        set(value) = setText("participants", value)
    val isConnected: Boolean get() = spreadsheetId.isNotBlank()

    /** Copy of the hikes in the spreadsheet, so that they can be shown without a connection. */
    @Volatile
    var sheetHikes: List<SheetHike> = read(sheetFile).map(HikeJson::readSheetHike)
        private set

    val knownMountains: List<String> get() = sheetHikes.map { it.mountain }.distinct()
    val knownAreas: List<String> get() = sheetHikes.map { it.area }.filter { it.isNotEmpty() }.distinct()

    fun replaceSheetHikes(hikes: List<SheetHike>) {
        synchronized(this) {
            write(sheetFile, hikes.map { HikeJson.write(it) })
            sheetHikes = hikes
        }
        onChange?.invoke()
    }

    fun disconnect() {
        spreadsheetId = ""
        spreadsheetName = ""
        replaceSheetHikes(emptyList())
    }

    @Synchronized
    fun all(): List<Hike> = hikes

    fun find(id: String): Hike? = all().find { it.id == id }

    fun running(): Hike? = all().find { it.status == Status.RUNNING }

    fun hasPending(): Boolean = all().any { it.status == Status.PENDING }

    fun add(hike: Hike) = change { listOf(hike) + it }

    fun delete(id: String) = change { all -> all.filter { it.id != id } }

    fun update(id: String, edit: (Hike) -> Hike) = change { all -> all.map { if (it.id == id) edit(it) else it } }

    private fun change(edit: (List<Hike>) -> List<Hike>) {
        synchronized(this) {
            val changed = edit(hikes)
            write(file, changed.map { HikeJson.write(it) })
            hikes = changed
        }
        onChange?.invoke()
    }

    private fun write(file: AtomicFile, items: List<JSONObject>) {
        val stream = file.startWrite()
        try {
            stream.write(JSONArray(items).toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun read(file: AtomicFile): List<JSONObject> {
        if (!file.baseFile.exists()) return emptyList()
        val json = JSONArray(file.readFully().decodeToString())
        return (0 until json.length()).map(json::getJSONObject)
    }

    private fun text(name: String): String = settings.getString(name, "") ?: ""

    private fun setText(name: String, value: String) = settings.edit().putString(name, value.trim()).apply()

    companion object {
        private var instance: HikeStore? = null

        @Synchronized
        fun get(context: Context): HikeStore =
            instance ?: HikeStore(context.applicationContext).also { instance = it }
    }
}
