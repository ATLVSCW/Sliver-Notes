package com.atlvscw.slivernotes.storage

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The quick color bar's colors (item 8.5; the designer, a designer override, issue #38).
 *
 * Two sets, each with its own Recent row and Favorites row:
 * 1. [PEN]: every pen, the highlighter, tape, sticky notes, the lasso's Change style, folder
 *    colors and the typed text color.
 * 2. [PAGE]: page color and page line color.
 *
 * Recent holds 7 colors, newest first; a fresh start has only Sliver purple. Favorites hold up to
 * 9 and start empty. A color picked with the color picker's Done or the eyedropper goes to the
 * front of Recent ([use]); tapping a color already in the bar leaves the order as it is.
 *
 * Where they are kept (item 103.7): in the storage folder's "Favorite pens and colors" folder, as
 * colors.json, so they go with the notes. The app also keeps a copy in its own settings so the
 * bar shows at once; [loadFromFolder] brings that copy in line with the folder, and a folder
 * without the file gets the current colors written into it.
 */
object ColorStore {
    const val PEN = "pen"
    const val PAGE = "page"
    const val RECENT_SLOTS = 7
    const val FAVORITE_SLOTS = 9
    const val SLIVER_PURPLE = 0xFF4700B5.toInt()

    private const val PREFS = "quick_colors"
    private const val KEY_JSON = "colors_json"
    private const val KEY_TAB = "favorites_tab_"
    private const val FILE_NAME = "colors.json"

    class ColorSet {
        val recent: SnapshotStateList<Int> = mutableStateListOf(SLIVER_PURPLE)
        val favorites: SnapshotStateList<Int> = mutableStateListOf()

        /** True while the Favorites row is shown in place of Recent. */
        val showFavorites = mutableStateOf(false)
    }

    private val sets = mapOf(PEN to ColorSet(), PAGE to ColorSet())
    private var loaded = false
    private val writer = Executors.newSingleThreadExecutor()

    /** The set by its name, [PEN] or [PAGE]; loaded from the app's copy the first time. */
    fun set(context: Context, name: String): ColorSet {
        load(context)
        return sets.getValue(name)
    }

    /** A color was picked with the picker's Done or the eyedropper: it goes to the front of Recent. */
    fun use(context: Context, name: String, color: Int) {
        val s = set(context, name)
        val c = color or 0xFF000000.toInt()
        s.recent.remove(c)
        s.recent.add(0, c)
        while (s.recent.size > RECENT_SLOTS) s.recent.removeAt(s.recent.lastIndex)
        save(context)
    }

    /** Adds a favorite at the end. False if it is there already or Favorites are full. */
    fun addFavorite(context: Context, name: String, color: Int): Boolean {
        val s = set(context, name)
        if (color in s.favorites || s.favorites.size >= FAVORITE_SLOTS) return false
        s.favorites.add(color)
        save(context)
        return true
    }

    fun removeFavorite(context: Context, name: String, color: Int) {
        val s = set(context, name)
        if (s.favorites.remove(color)) save(context)
    }

    /** Which row shows stays as last picked, for each set. */
    fun showFavorites(context: Context, name: String, on: Boolean) {
        set(context, name).showFavorites.value = on
        prefs(context).edit().putBoolean(KEY_TAB + name, on).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(context)
        p.getString(KEY_JSON, null)?.let { apply(it) }
        for ((name, s) in sets) s.showFavorites.value = p.getBoolean(KEY_TAB + name, false)
    }

    /** Puts colors read from JSON into the sets. Anything unreadable is left as it is. */
    private fun apply(json: String) {
        try {
            val root = JSONObject(json)
            for ((name, s) in sets) {
                val o = root.optJSONObject(name) ?: continue
                val recent = colors(o.optJSONArray("recent")).take(RECENT_SLOTS)
                val favorites = colors(o.optJSONArray("favorites")).distinct().take(FAVORITE_SLOTS)
                s.recent.clear()
                s.recent.addAll(recent)
                s.favorites.clear()
                s.favorites.addAll(favorites)
            }
        } catch (_: Exception) {
        }
    }

    private fun colors(a: JSONArray?): List<Int> {
        if (a == null) return emptyList()
        val out = mutableListOf<Int>()
        for (i in 0 until a.length()) {
            val hex = a.optString(i).removePrefix("#")
            if (hex.length == 6) hex.toLongOrNull(16)?.let { out += (0xFF000000 or it).toInt() }
        }
        return out
    }

    private fun json(): String {
        val root = JSONObject()
        for ((name, s) in sets) {
            root.put(
                name,
                JSONObject()
                    .put("recent", JSONArray(s.recent.map(::hex)))
                    .put("favorites", JSONArray(s.favorites.map(::hex))),
            )
        }
        return root.toString(2)
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    /** Saves to the app's copy at once and to the storage folder in the background. */
    private fun save(context: Context) {
        val text = json()
        prefs(context).edit().putString(KEY_JSON, text).apply()
        val app = context.applicationContext
        writer.execute { writeToFolder(app, text) }
    }

    /**
     * Reads colors.json from the storage folder (call off the main thread). Returns its text if
     * there is one; if there is none, the current colors are written there and null is returned.
     * Pass the text to [applyFromFolder] on the main thread.
     */
    fun readFromFolder(context: Context): String? {
        val app = context.applicationContext
        load(app)
        val tree = AppSettings(app).notesFolder ?: return null
        return try {
            val root = Library.rootDocId(tree)
            val folder = Docs.child(app, tree, root, Library.FAVORITES_FOLDER)?.takeIf { it.isFolder }
            val file = folder?.let { Docs.child(app, tree, it.docId, FILE_NAME) }
            if (file == null) {
                writeToFolder(app, prefs(app).getString(KEY_JSON, null) ?: json())
                null
            } else {
                String(Docs.readBytes(app, Docs.uri(tree, file.docId)), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Uses the colors read by [readFromFolder]; on the main thread. */
    fun applyFromFolder(context: Context, text: String) {
        load(context)
        apply(text)
        prefs(context).edit().putString(KEY_JSON, json()).apply()
    }

    private fun writeToFolder(app: Context, text: String) {
        val tree = AppSettings(app).notesFolder ?: return
        try {
            val root = Library.rootDocId(tree)
            val existing = Docs.child(app, tree, root, Library.FAVORITES_FOLDER)
            val folderId = when {
                existing == null -> Docs.createFolder(app, tree, root, Library.FAVORITES_FOLDER)
                existing.isFolder -> existing.docId
                else -> return
            }
            val fileId = Docs.child(app, tree, folderId, FILE_NAME)?.docId
                ?: Docs.createFile(app, tree, folderId, FILE_NAME)
            Docs.writeBytes(app, Docs.uri(tree, fileId), text.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            // The app's own copy still has the colors; the next change tries again.
        }
    }
}
