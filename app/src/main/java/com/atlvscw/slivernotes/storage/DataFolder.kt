package com.atlvscw.slivernotes.storage

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import org.json.JSONObject

/**
 * The one folder in the notes folder that holds the app's own things (the designer): the added
 * fonts, the stickers, the templates, the favorite pens and colors, and the settings file.
 * The notes folder then shows only notes and the user's own folders. Never shown on the home or
 * folder screens.
 *
 * A notes folder from before this folder existed has those folders loose beside the notes. The
 * first time one of them is asked for, it is moved into this folder whole, with everything in it.
 * If the move cannot be done, the folder is used where it is, so nothing is ever lost or left
 * unread.
 */
object DataFolder {
    const val NAME = "Sliver Data"

    /** One at a time: two askers must never both make the folder or both move the same one. */
    private val lock = Any()

    /** Loose folders already gone through for files to bring over, so it is done once a run. */
    private val broughtOver = HashSet<String>()

    /**
     * The folder [name] of the app's own things, made if [create] and missing; null when there is
     * none, or when a file of that name is in the way.
     */
    fun place(context: Context, tree: Uri, name: String, create: Boolean): String? = synchronized(lock) {
        val root = Library.rootDocId(tree)
        val top = Docs.children(context, tree, root)
        val data = top.firstOrNull { it.name == NAME }
        val loose = top.firstOrNull { it.name == name }
        // A file named like this folder is in the way: everything stays beside the notes, as before.
        if (data != null && !data.isFolder) return@synchronized beside(context, tree, root, loose, name, create)

        if (loose != null && loose.isFolder) {
            // From before this folder existed: move it in, or go on using it where it is.
            val dataId = data?.docId ?: try {
                Docs.createFolder(context, tree, root, NAME)
            } catch (e: Exception) {
                Log.w("SliverNotes", "$NAME could not be made", e)
                return@synchronized loose.docId
            }
            val inside = Docs.child(context, tree, dataId, name)
            return@synchronized when {
                inside == null -> try {
                    Docs.move(context, tree, loose.docId, root, dataId)
                } catch (e: Exception) {
                    Log.w("SliverNotes", "$name could not be moved into $NAME", e)
                    loose.docId
                }
                inside.isFolder -> {
                    // Both are there: the loose one's files that the other lacks are brought
                    // over. Nothing is deleted and nothing is written over.
                    if (broughtOver.add("$tree|$name")) {
                        val have = Docs.children(context, tree, inside.docId).map { it.name }.toHashSet()
                        for (c in Docs.children(context, tree, loose.docId)) {
                            if (c.name in have) continue
                            try {
                                Docs.move(context, tree, c.docId, loose.docId, inside.docId)
                            } catch (e: Exception) {
                                Log.w("SliverNotes", "${c.name} could not be moved into $NAME", e)
                            }
                        }
                    }
                    inside.docId
                }
                else -> loose.docId
            }
        }

        if (data == null) {
            if (!create) return@synchronized null
            val dataId = Docs.createFolder(context, tree, root, NAME)
            return@synchronized Docs.createFolder(context, tree, dataId, name)
        }
        val inside = Docs.child(context, tree, data.docId, name)
        when {
            inside != null && inside.isFolder -> inside.docId
            inside == null && create -> Docs.createFolder(context, tree, data.docId, name)
            else -> null
        }
    }

    /** The folder [name] beside the notes, as it was kept before this folder existed. */
    private fun beside(context: Context, tree: Uri, root: String, existing: Docs.Child?, name: String, create: Boolean): String? = when {
        existing != null && existing.isFolder -> existing.docId
        existing == null && create -> Docs.createFolder(context, tree, root, name)
        else -> null
    }

    /** This folder itself, made if [create] and missing; null when there is none or it cannot be made. */
    private fun own(context: Context, tree: Uri, create: Boolean): String? = synchronized(lock) {
        val root = Library.rootDocId(tree)
        val data = Docs.child(context, tree, root, NAME)
        when {
            data != null && data.isFolder -> data.docId
            data == null && create -> Docs.createFolder(context, tree, root, NAME)
            else -> null
        }
    }

    /**
     * The settings of the home screen's drawer, kept as one small file in this folder so they
     * outlast an uninstall and go where the notes go (the designer): dark mode, the page size and
     * style for new notes, Sort, the navigation bar switch, Match style, the fonts, Backups, the
     * export quality and the Docx settings. Which folder was picked and the app lock are not in
     * it; they stay in the app. The app goes on reading its own copy; the file is matched with it.
     */
    object Settings {
        private const val FILE_NAME = "Sliver settings.json"

        /** The file of the Docx settings alone, from before all the settings shared one file. */
        private const val OLD_FILE_NAME = "Docx settings.json"

        private const val BOOL = 'b'
        private const val INT = 'i'
        private const val TEXT = 's'
        private const val COLOR = 'c'
        private const val JSON = 'j'

        /** Each setting in the file, by the name the app keeps it under, and what kind it is. */
        private val KINDS: Map<String, Char> = linkedMapOf(
            AppSettings.KEY_DARK_MODE to BOOL,
            "new_note_look" to JSON,
            AppSettings.KEY_NEW_MARGINS to JSON,
            AppSettings.KEY_SORT_A_TO_Z to BOOL,
            AppSettings.KEY_HIDE_NAV to BOOL,
            AppSettings.KEY_MATCH_STYLE to BOOL,
            AppSettings.KEY_TYPING_FONT to TEXT,
            AppSettings.KEY_TYPING_SIZE to INT,
            AppSettings.KEY_TYPING_COLOR to COLOR,
            AppSettings.KEY_NAME_FONT to TEXT,
            AppSettings.KEY_NAME_COLOR to COLOR,
            AppSettings.KEY_BACKUPS to BOOL,
            AppSettings.KEY_HIGH_QUALITY to BOOL,
            AppSettings.KEY_ORIGINAL_PICTURES to BOOL,
            AppSettings.KEY_DOCX_AUTHOR to TEXT,
            AppSettings.KEY_DOCX_KEEP_COLOR to BOOL,
            AppSettings.KEY_DOCX_FONT_DEFAULT to TEXT,
            AppSettings.KEY_DOCX_FONT_SERIF to TEXT,
            AppSettings.KEY_DOCX_FONT_MONO to TEXT,
            AppSettings.KEY_LEFT_LAYOUT to BOOL,
        )

        /** The names the old Docx file used, and the settings they are. */
        private val OLD_NAMES: Map<String, String> = mapOf(
            "author" to AppSettings.KEY_DOCX_AUTHOR,
            "keepPageColor" to AppSettings.KEY_DOCX_KEEP_COLOR,
            "fontDefault" to AppSettings.KEY_DOCX_FONT_DEFAULT,
            "fontSerif" to AppSettings.KEY_DOCX_FONT_SERIF,
            "fontMono" to AppSettings.KEY_DOCX_FONT_MONO,
        )

        private val fileLock = Any()

        /** A setting changed in the app and is not in the file yet. */
        @Volatile
        private var waiting = false

        /** What the file was last seen to hold, so the same words are not written twice. */
        private var lastText: String? = null

        private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()

        /** Kept here so it stays alive: Android holds a listener only weakly. */
        private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

        private fun prefs(app: Context): SharedPreferences = app.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE)

        /**
         * From here on, a change to any of these settings, made anywhere in the app, is written
         * into the file soon after, off the main thread. Asked for once, when the app starts.
         */
        fun watch(context: Context) {
            val app = context.applicationContext
            synchronized(fileLock) {
                if (listener != null) return
                val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key != null && key in KINDS) changed(app)
                }
                listener = l
                prefs(app).registerOnSharedPreferenceChangeListener(l)
            }
        }

        private fun changed(app: Context) {
            waiting = true
            writer.execute {
                synchronized(fileLock) {
                    if (waiting) write(app)
                }
            }
        }

        /**
         * Reads the file into the app's settings (call off the main thread). If there is no file,
         * the app's settings are written into one. Returns true when a setting in the app changed.
         */
        fun read(context: Context): Boolean = synchronized(fileLock) {
            val app = context.applicationContext
            // A change made in the app is newer than the file: it is written, not read over.
            if (waiting) {
                write(app)
                return@synchronized false
            }
            val tree = AppSettings(app).notesFolder ?: return@synchronized false
            try {
                val folder = own(app, tree, create = false)
                val file = folder?.let { Docs.child(app, tree, it, FILE_NAME) }
                if (file == null) {
                    // The Docx settings' own file, if it is there, is taken in first and then goes.
                    val old = folder?.let { Docs.child(app, tree, it, OLD_FILE_NAME) }
                    var changed = false
                    if (old != null) {
                        val o = JSONObject(String(Docs.readBytes(app, Docs.uri(tree, old.docId)), Charsets.UTF_8))
                        val renamed = JSONObject()
                        for ((name, key) in OLD_NAMES) if (o.has(name)) renamed.put(key, o.get(name))
                        if (!waiting) changed = takeIn(app, renamed)
                    }
                    if (write(app) && old != null) Docs.delete(app, tree, old.docId)
                    return@synchronized changed
                }
                val text = String(Docs.readBytes(app, Docs.uri(tree, file.docId)), Charsets.UTF_8)
                val o = JSONObject(text)
                // Changed in the app while the file was being read: the app's is the newer one.
                if (waiting) {
                    write(app)
                    return@synchronized false
                }
                lastText = text
                takeIn(app, o)
            } catch (_: Exception) {
                // A file that cannot be read changes nothing; the app's own copy is used.
                false
            }
        }

        /** Puts what [o] holds into the app's settings. Returns true when one of them changed. */
        private fun takeIn(app: Context, o: JSONObject): Boolean {
            val p = prefs(app)
            val edit = p.edit()
            var changed = false
            for ((key, kind) in KINDS) {
                if (!o.has(key) || o.isNull(key)) continue
                try {
                    when (kind) {
                        BOOL -> {
                            val v = o.getBoolean(key)
                            if (!p.contains(key) || p.getBoolean(key, v) != v) {
                                edit.putBoolean(key, v)
                                changed = true
                            }
                        }
                        INT -> {
                            val v = o.getInt(key)
                            if (!p.contains(key) || p.getInt(key, v) != v) {
                                edit.putInt(key, v)
                                changed = true
                            }
                        }
                        COLOR -> {
                            val v = java.lang.Long.parseLong(o.getString(key).removePrefix("#"), 16).toInt()
                            if (!p.contains(key) || p.getInt(key, v) != v) {
                                edit.putInt(key, v)
                                changed = true
                            }
                        }
                        TEXT -> {
                            val v = o.getString(key)
                            if (p.getString(key, null) != v) {
                                edit.putString(key, v)
                                changed = true
                            }
                        }
                        JSON -> {
                            val v = o.getJSONObject(key).toString()
                            val have = p.getString(key, null)?.let {
                                try {
                                    JSONObject(it).toString()
                                } catch (_: Exception) {
                                    null
                                }
                            }
                            if (have != v) {
                                edit.putString(key, v)
                                changed = true
                            }
                        }
                    }
                } catch (_: Exception) {
                    // One line that cannot be read is passed over; the rest are still taken.
                }
            }
            if (changed) {
                edit.commit()
                // The settings the app also holds ready for new notes are set again from the new values.
                AppSettings(app)
            }
            return changed
        }

        /** Writes the app's settings over the file; true when the file holds them. Held under [fileLock] by its callers. */
        private fun write(app: Context): Boolean {
            val tree = AppSettings(app).notesFolder ?: return false
            // Taken down before the settings are read, so a change made while writing is not missed.
            waiting = false
            return try {
                val p = prefs(app)
                val o = JSONObject()
                for ((key, kind) in KINDS) {
                    if (!p.contains(key)) continue
                    when (kind) {
                        BOOL -> o.put(key, p.getBoolean(key, false))
                        INT -> o.put(key, p.getInt(key, 0))
                        COLOR -> o.put(key, "#" + String.format(java.util.Locale.ROOT, "%08X", p.getInt(key, 0)))
                        TEXT -> o.put(key, p.getString(key, "") ?: "")
                        JSON -> try {
                            o.put(key, JSONObject(p.getString(key, "") ?: ""))
                        } catch (_: Exception) {
                            // Not readable in the app either: left out of the file.
                        }
                    }
                }
                val text = o.toString(2)
                val folder = own(app, tree, create = true) ?: return false
                val existing = Docs.child(app, tree, folder, FILE_NAME)
                if (existing != null && text == lastText) return true
                val fileId = existing?.docId ?: Docs.createFile(app, tree, folder, FILE_NAME)
                Docs.writeBytes(app, Docs.uri(tree, fileId), text.toByteArray(Charsets.UTF_8))
                lastText = text
                true
            } catch (_: Exception) {
                // The app's own copy still has the settings; the next change or read tries again.
                waiting = true
                false
            }
        }
    }
}
