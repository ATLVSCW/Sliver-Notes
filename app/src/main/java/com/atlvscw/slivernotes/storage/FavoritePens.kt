package com.atlvscw.slivernotes.storage

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.atlvscw.slivernotes.note.Pens
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * One saved pen (item 9): the pen and everything set on it. Only the settings that pen has are
 * compared and put back; the rest are kept as they were when it was saved.
 */
data class FavoritePen(
    val id: String,
    val pen: String,
    val color: Int,
    val level: Int,
    val lineStyle: Int,
    val brushStyle: Int,
    val pencilOpacity: Int,
    val brushOpacity: Int,
    val tilt: Int,
    val taper: Int,
    val mixing: Boolean,
    val pressure: Boolean,
    /** Calligraphy: the "L/R" switch is on L (item 18.1). */
    val left: Boolean = false,
) {
    /** True when [other] is the same pen with the same settings, for the settings this pen has. */
    fun sameAs(other: FavoritePen): Boolean {
        if (pen != other.pen || (color or OPAQUE) != (other.color or OPAQUE) || level != other.level) return false
        return when (pen) {
            Pens.BALLPOINT -> lineStyle == other.lineStyle
            Pens.PENCIL -> lineStyle == other.lineStyle && pencilOpacity == other.pencilOpacity &&
                (lineStyle >= 2 || tilt == other.tilt)
            Pens.BRUSH -> brushStyle == other.brushStyle && brushOpacity == other.brushOpacity &&
                mixing == other.mixing && (brushStyle != 0 || taper == other.taper)
            Pens.CALLIGRAPHY -> pressure == other.pressure && left == other.left
            else -> pressure == other.pressure
        }
    }

    fun json(): JSONObject = JSONObject()
        .put("tool", "pen")
        .put("pen", pen)
        .put("color", String.format("#%06X", color and 0xFFFFFF))
        .put("size", level)
        .put("line_style", lineStyle)
        .put("brush_style", brushStyle)
        .put("pencil_opacity", pencilOpacity)
        .put("brush_opacity", brushOpacity)
        .put("tilt", tilt)
        .put("taper", taper)
        .put("paint_mixing", mixing)
        .put("pressure_changes_width", pressure)
        .put("left_hand", left)

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()

        /** The pen as it is set now in the app's tool settings. */
        fun current(settings: AppSettings, pen: String = settings.lastPen): FavoritePen = FavoritePen(
            id = "",
            pen = pen,
            color = settings.penColor(pen),
            level = settings.penLevel(pen),
            lineStyle = settings.penLineStyle(pen),
            brushStyle = settings.brushStyle,
            pencilOpacity = settings.pencilOpacity,
            brushOpacity = settings.brushOpacity,
            tilt = settings.pencilTiltStep,
            taper = settings.brushTaper,
            mixing = settings.paintMixing,
            pressure = settings.pressureWidth,
            left = settings.calligraphyLeft,
        )

        fun from(id: String, o: JSONObject): FavoritePen? {
            val pen = o.optString("pen")
            if (Pens.panel.none { it.first == pen }) return null
            val hex = o.optString("color").removePrefix("#")
            val color = (0xFF000000 or (hex.toLongOrNull(16) ?: 0L)).toInt()
            return FavoritePen(
                id = id,
                pen = pen,
                color = color,
                level = o.optInt("size", 30).coerceIn(1, 100),
                lineStyle = o.optInt("line_style", 0).coerceIn(0, 3),
                brushStyle = o.optInt("brush_style", 0).coerceIn(0, 1),
                pencilOpacity = o.optInt("pencil_opacity", 63),
                brushOpacity = o.optInt("brush_opacity", 100),
                tilt = o.optInt("tilt", 1),
                taper = o.optInt("taper", 1),
                mixing = o.optBoolean("paint_mixing", false),
                pressure = o.optBoolean("pressure_changes_width", false),
                left = o.optBoolean("left_hand", false),
            )
        }
    }
}

/**
 * The favorite pens (item 9; the designer, a designer override): up to 10, oldest
 * first. Saved with the star in the Pen panel, picked from its favorites view, removed with the
 * star or in Customize toolbar.
 *
 * Where they are kept (item 103.7): each favorite is one small file, pen-<id>.json, in the
 * storage folder's "Favorite pens and colors" folder, added when it is starred and removed when it
 * is unstarred. The app keeps a copy in its own settings so the panel shows them at once;
 * [readFromFolder] brings that copy in line with the folder, and a folder without any gets the
 * current favorites copied in, so the list is never emptied by choosing another folder.
 */
object FavoritePens {
    const val MAX = 10
    private const val PREFS = "favorite_pens"
    private const val KEY_JSON = "pens_json"
    private const val PREFIX = "pen-"
    private const val SUFFIX = ".json"

    val list: SnapshotStateList<FavoritePen> = mutableStateListOf()
    private var loaded = false
    private val writer = Executors.newSingleThreadExecutor()

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        parse(prefs(context).getString(KEY_JSON, null))?.let {
            list.clear()
            list.addAll(it)
        }
    }

    /** The saved favorite that matches [pen], if any. */
    fun match(context: Context, pen: FavoritePen): FavoritePen? {
        load(context)
        return list.firstOrNull { it.sameAs(pen) }
    }

    /** Saves [pen] as a new favorite. False if it is saved already or there are 10. */
    fun add(context: Context, pen: FavoritePen): Boolean {
        load(context)
        if (list.size >= MAX || list.any { it.sameAs(pen) }) return false
        val saved = pen.copy(id = System.currentTimeMillis().toString())
        list.add(saved)
        saveCopy(context)
        val app = context.applicationContext
        val text = saved.json().toString(2)
        writer.execute { writeFile(app, saved.id, text) }
        return true
    }

    fun remove(context: Context, id: String) {
        load(context)
        if (!list.removeAll { it.id == id }) return
        saveCopy(context)
        val app = context.applicationContext
        writer.execute { deleteFile(app, id) }
    }

    /** Puts a favorite's pen and settings back into the app's tool settings and picks that pen. */
    fun use(settings: AppSettings, f: FavoritePen) {
        settings.lastPen = f.pen
        settings.setPenColor(f.pen, f.color)
        settings.setPenLevel(f.pen, f.level)
        when (f.pen) {
            Pens.BALLPOINT -> settings.setPenLineStyle(f.pen, f.lineStyle)
            Pens.PENCIL -> {
                settings.setPenLineStyle(f.pen, f.lineStyle)
                settings.pencilOpacity = f.pencilOpacity
                settings.pencilTiltStep = f.tilt
            }
            Pens.BRUSH -> {
                settings.brushStyle = f.brushStyle
                settings.brushOpacity = f.brushOpacity
                settings.brushTaper = f.taper
                settings.paintMixing = f.mixing
            }
            else -> settings.pressureWidth = f.pressure
        }
        if (f.pen == Pens.CALLIGRAPHY) settings.calligraphyLeft = f.left
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun saveCopy(context: Context) {
        val a = JSONArray()
        for (f in list) a.put(f.json().put("id", f.id))
        prefs(context).edit().putString(KEY_JSON, a.toString()).apply()
    }

    private fun parse(text: String?): List<FavoritePen>? {
        if (text == null) return null
        return try {
            val a = JSONArray(text)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                FavoritePen.from(o.optString("id"), o)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads the favorite pen files in the storage folder (call off the main thread). Returns them,
     * oldest first, or null if the folder has none (then the current favorites are copied in) or
     * cannot be read. Pass the result to [applyFromFolder] on the main thread.
     */
    fun readFromFolder(context: Context): List<FavoritePen>? {
        val app = context.applicationContext
        val tree = AppSettings(app).notesFolder ?: return null
        return try {
            val root = Library.rootDocId(tree)
            val folder = Docs.child(app, tree, root, Library.FAVORITES_FOLDER)?.takeIf { it.isFolder }
            val files = folder?.let { f ->
                Docs.children(app, tree, f.docId).filter { it.name.startsWith(PREFIX) && it.name.endsWith(SUFFIX) }
            } ?: emptyList()
            if (files.isEmpty()) {
                val copy = parse(prefs(app).getString(KEY_JSON, null)) ?: emptyList()
                for (f in copy) writeFile(app, f.id, f.json().toString(2))
                return null
            }
            files.mapNotNull { file ->
                val id = file.name.removePrefix(PREFIX).removeSuffix(SUFFIX)
                try {
                    FavoritePen.from(id, JSONObject(String(Docs.readBytes(app, Docs.uri(tree, file.docId)), Charsets.UTF_8)))
                } catch (_: Exception) {
                    null
                }
            }.sortedBy { it.id.toLongOrNull() ?: Long.MAX_VALUE }.take(MAX)
        } catch (_: Exception) {
            null
        }
    }

    /** Uses the favorites read by [readFromFolder]; on the main thread. */
    fun applyFromFolder(context: Context, pens: List<FavoritePen>) {
        load(context)
        list.clear()
        list.addAll(pens)
        saveCopy(context)
    }

    private fun folderId(app: Context, create: Boolean): Pair<android.net.Uri, String>? {
        val tree = AppSettings(app).notesFolder ?: return null
        val root = Library.rootDocId(tree)
        val existing = Docs.child(app, tree, root, Library.FAVORITES_FOLDER)
        val id = when {
            existing != null && existing.isFolder -> existing.docId
            existing == null && create -> Docs.createFolder(app, tree, root, Library.FAVORITES_FOLDER)
            else -> return null
        }
        return tree to id
    }

    private fun writeFile(app: Context, id: String, text: String) {
        try {
            val (tree, folder) = folderId(app, create = true) ?: return
            val name = "$PREFIX$id$SUFFIX"
            val fileId = Docs.child(app, tree, folder, name)?.docId ?: Docs.createFile(app, tree, folder, name)
            Docs.writeBytes(app, Docs.uri(tree, fileId), text.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            // The app's own copy still has it.
        }
    }

    private fun deleteFile(app: Context, id: String) {
        try {
            val (tree, folder) = folderId(app, create = false) ?: return
            val file = Docs.child(app, tree, folder, "$PREFIX$id$SUFFIX") ?: return
            Docs.delete(app, tree, file.docId)
        } catch (_: Exception) {
        }
    }
}
