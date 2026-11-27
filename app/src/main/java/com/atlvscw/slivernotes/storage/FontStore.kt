package com.atlvscw.slivernotes.storage

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.atlvscw.slivernotes.note.NoteFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * A font added in the Fonts box (item 86): one face, kept as fonts/<sha256>.<ext>. [source] is
 * the file in the Sliver Fonts folder it came from ("" until it has one).
 */
class AddedFont(
    val id: String,
    val name: String,
    val file: File,
    val source: String = "",
    val sourceModified: Long = 0L,
)

/**
 * The fonts added in the Fonts box (item 86).
 *
 * Where they live (the designer, a designer override; handoff item 144): the font files are kept
 * in a folder named "Sliver Fonts" inside the notes folder, so they outlast an uninstall and go
 * along with the notes. Add font copies the picked file there under its own name, and font files
 * put there with a file manager are picked up too. The app hides the folder on its own screens.
 *
 * The app also keeps a copy of each face in its private storage (fonts/), so the list and the
 * fonts load fast; [sync] brings that copy in line with the folder. A list file, fonts/fonts.json,
 * keeps the names in the order they were added.
 *
 * Font IDs follow Run.font in Appendix B: a built-in font's name ("Default", "Serif", "Mono"),
 * or "asset:<sha256>" for an added face, the same ID a note will use for its own copy.
 */
class FontStore(context: Context) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "fonts")
    private val listFile = File(dir, "fonts.json")

    /** The added fonts, oldest first. Entries whose file has gone are left out. */
    fun list(): List<AddedFont> = read().filter { it.file.isFile }

    /**
     * The favorite fonts' IDs, in the order they were made favorites (the designer). They are
     * kept in the Sliver Fonts folder as [FAVORITES_FILE], one font name on each line, so they go
     * along with the notes and can be read; the name starts with "!" so the file is first in an
     * A to Z list (the designer). The folder's file is what counts; the app's own copy is only read when the
     * notes folder cannot be reached. Not on the main thread.
     */
    fun favorites(): List<String> {
        val names = favoriteNames()
        if (names.isEmpty()) return emptyList()
        val added = list()
        return names.mapNotNull { name -> if (name in BUILT_IN) name else added.firstOrNull { it.name == name }?.id }.distinct()
    }

    /** Saves the favorite fonts ([ids], in order) into the Sliver Fonts folder. Not on the main thread. */
    fun setFavorites(ids: List<String>) {
        val added = list()
        val names = ids.mapNotNull { id -> if (id in BUILT_IN) id else added.firstOrNull { it.id == id }?.name }
        val bytes = names.joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8)
        try {
            dir.mkdirs()
            File(dir, FAVORITES_COPY).writeBytes(bytes)
        } catch (_: Exception) {
        }
        try {
            val (tree, folderId) = fontsFolder(create = true) ?: return
            val docId = Docs.child(app, tree, folderId, FAVORITES_FILE)?.docId ?: Docs.createFile(app, tree, folderId, FAVORITES_FILE)
            Docs.writeBytes(app, Docs.uri(tree, docId), bytes)
        } catch (_: Exception) {
        }
    }

    private fun favoriteNames(): List<String> {
        val text = try {
            val folder = fontsFolder(create = false)
            if (folder != null) {
                val file = Docs.child(app, folder.first, folder.second, FAVORITES_FILE)
                if (file == null) "" else Docs.readBytes(app, Docs.uri(folder.first, file.docId)).decodeToString()
            } else {
                File(dir, FAVORITES_COPY).takeIf { it.isFile }?.readText() ?: ""
            }
        } catch (_: Exception) {
            try {
                File(dir, FAVORITES_COPY).takeIf { it.isFile }?.readText() ?: ""
            } catch (_: Exception) {
                ""
            }
        }
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The added font with this ID, if there is one. */
    fun find(id: String): AddedFont? = list().firstOrNull { it.id == id }

    /**
     * Copies every face in the picked file into the app, and the file itself into the Sliver
     * Fonts folder. Returns the number of new faces, 0 if they were all added before, or -1 if the
     * file is not a font the app can use.
     */
    fun add(context: Context, uri: Uri): Int {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return -1
        val fileName = displayName(context, uri)?.ifBlank { null }
        val fallback = fileName?.substringBeforeLast('.')?.ifBlank { null } ?: "Font"
        val fonts = read().toMutableList()
        val (found, added) = takeFaces(bytes, fallback, fonts, source = "", sourceModified = 0L)
        if (added > 0) {
            // The file goes into the Sliver Fonts folder; the new faces remember it.
            val placed = place(bytes, fileName ?: "$fallback.${FontFile.faces(bytes).firstOrNull()?.ext ?: "ttf"}")
            if (placed != null) {
                val newIds = fonts.takeLast(added).map { it.id }.toSet()
                for (i in fonts.indices) {
                    if (fonts[i].id in newIds) fonts[i] = fonts[i].with(placed.first, placed.second)
                }
            }
            write(fonts)
        }
        return if (found == 0) -1 else added
    }

    /**
     * Removes an added font from the app, and its file from the Sliver Fonts folder once no other
     * face comes from that file. Notes that use it keep their own copy (item 86).
     */
    fun remove(id: String) {
        val fonts = read()
        val gone = fonts.filter { it.id == id }
        val left = fonts.filter { it.id != id }
        gone.forEach { it.file.delete() }
        write(left)
        for (font in gone) {
            if (font.source.isEmpty() || left.any { it.source == font.source }) continue
            val folder = fontsFolder(create = false) ?: continue
            val files = files(folder.first, folder.second) ?: continue
            files.firstOrNull { it.name == font.source }?.let { Docs.delete(app, folder.first, it.docId) }
        }
    }

    /**
     * Brings the app's list in line with the Sliver Fonts folder: fonts added before the folder
     * existed are copied into it once; font files put in the folder are added; fonts whose file was
     * taken out of the folder leave the list. Does nothing when the notes folder cannot be reached.
     */
    fun sync() {
        val folder = fontsFolder(create = true) ?: return
        val (tree, folderId) = folder
        val files = files(tree, folderId) ?: return
        val fonts = read().filter { it.file.isFile }.toMutableList()
        var changed = false

        // 1. Fonts added before the folder: their file goes into it, once.
        for (i in fonts.indices) {
            val font = fonts[i]
            if (font.source.isNotEmpty()) continue
            val placed = place(font.file.readBytes(), "${safeName(font.name)}.${font.file.extension}") ?: continue
            fonts[i] = font.with(placed.first, placed.second)
            changed = true
        }
        val now = files(tree, folderId) ?: return

        // 2. Font files in the folder the list does not know yet, or that were changed there.
        for (f in now) {
            if (!isFontName(f.name)) continue
            val known = fonts.filter { it.source == f.name }
            if (known.isNotEmpty() && known.all { it.sourceModified == f.modified }) continue
            val bytes = try {
                Docs.readBytes(app, Docs.uri(tree, f.docId))
            } catch (_: Exception) {
                continue
            }
            if (known.isNotEmpty()) {
                // Changed in the folder: its old faces make way for what is in it now.
                known.forEach { it.file.delete() }
                fonts.removeAll { it.source == f.name }
            }
            takeFaces(bytes, f.name.substringBeforeLast('.'), fonts, f.name, f.modified)
            changed = true
        }

        // 3. Fonts whose file was taken out of the folder leave the list.
        val names = now.map { it.name }.toSet()
        val gone = fonts.filter { it.source.isNotEmpty() && it.source !in names }
        if (gone.isNotEmpty()) {
            gone.forEach { it.file.delete() }
            fonts.removeAll(gone)
            changed = true
        }
        if (changed) write(fonts)
    }

    /**
     * Adds every face of [bytes] that is not listed yet to [fonts] and to private storage.
     * Returns the faces found and the faces added.
     */
    private fun takeFaces(
        bytes: ByteArray,
        fallback: String,
        fonts: MutableList<AddedFont>,
        source: String,
        sourceModified: Long,
    ): Pair<Int, Int> {
        dir.mkdirs()
        var found = 0
        var added = 0
        for (face in FontFile.faces(bytes)) {
            val sha = NoteFormat.sha256(face.bytes)
            val id = "$ASSET$sha"
            val file = File(dir, "$sha.${face.ext}")
            if (fonts.any { it.id == id && it.file.isFile }) {
                found++
                continue
            }
            val part = File(dir, "$sha.part")
            part.writeBytes(face.bytes)
            if (!loads(part)) {
                part.delete()
                continue
            }
            if (!part.renameTo(file)) {
                part.delete()
                continue
            }
            found++
            added++
            fonts.removeAll { it.id == id }
            fonts += AddedFont(id, face.name.ifBlank { fallback }, file, source, sourceModified)
        }
        return found to added
    }

    /**
     * Writes a font file into the Sliver Fonts folder under [name], or "name (1)" and so on if
     * the name is taken. Returns the name it got and its time, or null if it could not be written.
     */
    private fun place(bytes: ByteArray, name: String): Pair<String, Long>? {
        val (tree, folderId) = fontsFolder(create = true) ?: return null
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val base = Docs.uniqueBase(app, tree, folderId, name.dropLast(ext.length).ifBlank { "Font" }, ext)
        val fileName = "$base$ext"
        return try {
            val docId = Docs.createFile(app, tree, folderId, fileName)
            try {
                Docs.writeBytes(app, Docs.uri(tree, docId), bytes)
            } catch (e: Exception) {
                Docs.delete(app, tree, docId)
                throw e
            }
            val modified = files(tree, folderId)?.firstOrNull { it.docId == docId }?.modified ?: 0L
            fileName to modified
        } catch (_: Exception) {
            null
        }
    }

    /** The notes folder and the Sliver Fonts folder in it, made if [create] and missing. */
    private fun fontsFolder(create: Boolean): Pair<Uri, String>? {
        val tree = AppSettings(app).notesFolder ?: return null
        return try {
            val root = Library.rootDocId(tree)
            val existing = Docs.child(app, tree, root, Library.FONTS_FOLDER)
            val id = when {
                existing != null && existing.isFolder -> existing.docId
                existing == null && create -> Docs.createFolder(app, tree, root, Library.FONTS_FOLDER)
                else -> return null
            }
            tree to id
        } catch (_: Exception) {
            null
        }
    }

    private class FolderFile(val docId: String, val name: String, val modified: Long)

    /** The files in the Sliver Fonts folder, or null if the folder could not be read. */
    private fun files(tree: Uri, folderId: String): List<FolderFile>? = try {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
        )
        app.contentResolver.query(uri, columns, null, null, null)?.use { c ->
            val out = mutableListOf<FolderFile>()
            while (c.moveToNext()) {
                if (c.getString(2) == Document.MIME_TYPE_DIR) continue
                out += FolderFile(c.getString(0), c.getString(1) ?: "", if (c.isNull(3)) 0L else c.getLong(3))
            }
            out
        }
    } catch (_: Exception) {
        null
    }

    private fun isFontName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in FONT_EXTENSIONS

    /** A font's name as a file name: characters a file name cannot hold are left out. */
    private fun safeName(name: String): String =
        name.filterNot { it in "\\/:*?\"<>|" || it.isISOControl() }.trim().ifBlank { "Font" }

    private fun AddedFont.with(source: String, modified: Long) = AddedFont(id, name, file, source, modified)

    /** Android can draw with it; a damaged face is never added. */
    private fun loads(file: File): Boolean = try {
        Typeface.createFromFile(file) != Typeface.DEFAULT
    } catch (_: RuntimeException) {
        false
    }

    private fun read(): List<AddedFont> = try {
        val array = JSONArray(listFile.readText())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            AddedFont(
                o.getString("id"),
                o.getString("name"),
                File(dir, o.getString("file")),
                o.optString("source", ""),
                o.optLong("sourceModified", 0L),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun write(fonts: List<AddedFont>) {
        val array = JSONArray()
        fonts.forEach {
            array.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("file", it.file.name)
                    .put("source", it.source)
                    .put("sourceModified", it.sourceModified),
            )
        }
        dir.mkdirs()
        val part = File(dir, "fonts.json.part")
        part.writeText(array.toString())
        if (!part.renameTo(listFile)) {
            listFile.writeText(array.toString())
            part.delete()
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    companion object {
        const val ASSET = "asset:"
        const val DEFAULT = "Default"

        /** The built-in fonts, shown first in the list (sheet 27c: Default, Serif, Mono). */
        val BUILT_IN = listOf("Default", "Serif", "Mono")

        private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc")

        /** The favorite fonts' file in the Sliver Fonts folder; "!" keeps it first from A to Z (the designer). */
        const val FAVORITES_FILE = "!Favorite fonts.txt"

        /** The app's own copy of it, in fonts/. */
        private const val FAVORITES_COPY = "favorites.txt"
    }
}
