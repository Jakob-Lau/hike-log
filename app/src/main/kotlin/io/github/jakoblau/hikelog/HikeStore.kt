package io.github.jakoblau.hikelog

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import java.io.File

/** Keeps all hikes in one file on the phone and writes every change immediately. */
class HikeStore private constructor(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "hikes.json"))
    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var hikes: List<Hike> = load()

    /** Called after every change, also from background threads. */
    @Volatile
    var onChange: (() -> Unit)? = null

    var url: String
        get() = text("url")
        set(value) = setText("url", value)
    var key: String
        get() = text("key")
        set(value) = setText("key", value)
    var participants: String
        get() = text("participants")
        set(value) = setText("participants", value)
    var knownMountains: List<String>
        get() = list("mountains")
        set(value) = setText("mountains", JSONArray(value).toString())
    var knownAreas: List<String>
        get() = list("areas")
        set(value) = setText("areas", JSONArray(value).toString())

    val isConnected: Boolean get() = url.isNotBlank() && key.isNotBlank()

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
            val stream = file.startWrite()
            try {
                stream.write(JSONArray(changed.map(HikeJson::write)).toString().toByteArray())
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
            hikes = changed
        }
        onChange?.invoke()
    }

    private fun load(): List<Hike> {
        if (!file.baseFile.exists()) return emptyList()
        val json = JSONArray(file.readFully().decodeToString())
        return (0 until json.length()).map { HikeJson.read(json.getJSONObject(it)) }
    }

    private fun text(name: String): String = settings.getString(name, "") ?: ""

    private fun setText(name: String, value: String) = settings.edit().putString(name, value.trim()).apply()

    private fun list(name: String): List<String> {
        val json = JSONArray(text(name).ifEmpty { "[]" })
        return (0 until json.length()).map(json::getString)
    }

    companion object {
        private var instance: HikeStore? = null

        @Synchronized
        fun get(context: Context): HikeStore =
            instance ?: HikeStore(context.applicationContext).also { instance = it }
    }
}
