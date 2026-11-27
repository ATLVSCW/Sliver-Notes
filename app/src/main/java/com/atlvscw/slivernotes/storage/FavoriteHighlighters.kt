package com.atlvscw.slivernotes.storage

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.atlvscw.slivernotes.note.Pens
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * One saved highlighter (item 9 for the Highlighter tool; the designer, handoff 423): the tip
 * (Highlighter or Marker) and everything set on it. The Highlighter's own favorites, apart from
 * the pens'. A copy of [FavoritePens]' ways, so the pens' code is unchanged.
 */
data class FavoriteHighlighter(
    val id: String,
    val tip: String,
    val color: Int,
    val level: Int,
    val opacity: Int,
    val straighten: Boolean,
    val adjust: Boolean,
) {
    fun sameAs(other: FavoriteHighlighter): Boolean =
        tip == other.tip && (color or OPAQUE) == (other.color or OPAQUE) && level == other.level &&
            opacity == other.opacity && straighten == other.straighten && adjust == other.adjust

    fun json(): JSONObject = JSONObject()
        .put("tool", "highlighter")
        .put("tip", tip)
        .put("color", String.format("#%06X", color and 0xFFFFFF))
        .put("size", level)
        .put("opacity", opacity)
        .put("straighten_lines", straighten)
        .put("adjust_thickness_to_text", adjust)

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()

        /** The Highlighter tool as it is set now. */
        fun current(settings: AppSettings, tip: String = settings.highlighterTip): FavoriteHighlighter = FavoriteHighlighter(
            id = "",
            tip = tip,
            color = settings.penColor(tip),
            level = settings.penLevel(tip),
            opacity = settings.tipOpacity(tip),
            straighten = settings.highlighterStraighten,
            adjust = settings.highlighterAdjust,
        )

        fun from(id: String, o: JSONObject): FavoriteHighlighter? {
            val tip = o.optString("tip")
            if (tip != Pens.HIGHLIGHTER && tip != Pens.MARKER) return null
            val hex = o.optString("color").removePrefix("#")
            val color = (0xFF000000 or (hex.toLongOrNull(16) ?: 0L)).toInt()
            return FavoriteHighlighter(
                id = id,
                tip = tip,
                color = color,
                level = o.optInt("size", 30).coerceIn(1, 100),
                opacity = o.optInt("opacity", 45).coerceIn(1, 100),
                straighten = o.optBoolean("straighten_lines", false),
                adjust = o.optBoolean("adjust_thickness_to_text", false),
            )
        }
    }
}

/**
 * The Highlighter tool's favorites (handoff 423): up to 10, oldest first, its own list. Saved with
 * the star in the Highlighter panel, picked from its favorites view, removed there with a
 * long-press or in Customize toolbar. Each is one small file, highlighter-<id>.json, in the
 * storage folder's "Favorite pens and colors" folder (item 103.7), beside the pens' files.
 */
object FavoriteHighlighters {
    const val MAX = 10
    private const val PREFS = "favorite_highlighters"
    private const val KEY_JSON = "highlighters_json"
    private const val PREFIX = "highlighter-"
    private const val SUFFIX = ".json"

    val list: SnapshotStateList<FavoriteHighlighter> = mutableStateListOf()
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
    fun match(context: Context, pen: FavoriteHighlighter): FavoriteHighlighter? {
        load(context)
        return list.firstOrNull { it.sameAs(pen) }
    }

    /** Saves [pen] as a new favorite. False if it is saved already or there are 10. */
    fun add(context: Context, pen: FavoriteHighlighter): Boolean {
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

    /** Puts a favorite's tip and settings back into the Highlighter tool's settings and picks that tip. */
    fun use(settings: AppSettings, f: FavoriteHighlighter) {
        settings.highlighterTip = f.tip
        settings.setPenColor(f.tip, f.color)
        settings.setPenLevel(f.tip, f.level)
        settings.setTipOpacity(f.tip, f.opacity)
        settings.highlighterStraighten = f.straighten
        settings.highlighterAdjust = f.adjust
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun saveCopy(context: Context) {
        val a = JSONArray()
        for (f in list) a.put(f.json().put("id", f.id))
        prefs(context).edit().putString(KEY_JSON, a.toString()).apply()
    }

    private fun parse(text: String?): List<FavoriteHighlighter>? {
        if (text == null) return null
        return try {
            val a = JSONArray(text)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                FavoriteHighlighter.from(o.optString("id"), o)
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
    fun readFromFolder(context: Context): List<FavoriteHighlighter>? {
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
                    FavoriteHighlighter.from(id, JSONObject(String(Docs.readBytes(app, Docs.uri(tree, file.docId)), Charsets.UTF_8)))
                } catch (_: Exception) {
                    null
                }
            }.sortedBy { it.id.toLongOrNull() ?: Long.MAX_VALUE }.take(MAX)
        } catch (_: Exception) {
            null
        }
    }

    /** Uses the favorites read by [readFromFolder]; on the main thread. */
    fun applyFromFolder(context: Context, pens: List<FavoriteHighlighter>) {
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
