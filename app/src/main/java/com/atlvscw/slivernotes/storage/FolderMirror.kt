package com.atlvscw.slivernotes.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps a collection the app holds inside itself matched with a folder of plain files in the
 * notes folder (the designer): "Sliver Stickers" for the sticker collection
 * and "Sliver Templates" for the Custom tab's templates. The folder travels with the notes, so
 * the collection comes back after the app is installed again, and a picture dropped into the
 * folder with any file manager becomes a sticker or a template.
 *
 * The app goes on reading its own copies (fast, and they work when the folder cannot be reached).
 * [linkFile] remembers which folder file each of the app's items belongs to: the file's name, its
 * last-changed time, and the items it gave (a PDF gives one template a page).
 *
 * [sync] does three things, and nothing at all when the folder cannot be read (so a storage
 * hiccup never deletes anything):
 * 1. A file the app knew that is gone from the folder: its items are taken out of the app.
 * 2. A file that is new in the folder, or changed: it is brought into the app.
 * 3. An item in the app that no folder file belongs to: it is written into the folder.
 */
internal class FolderMirror(
    context: Context,
    private val folderName: String,
    private val linkFile: File,
    /** PDFs are taken as well as pictures (templates). */
    private val takesPdf: Boolean,
    /**
     * The folder holds an empty file named ".nomedia" (the designer: stickers showed up in
     * the tablet's gallery app): Android's own sign that gallery apps skip the folder. The
     * pictures stay plain files. It is made when missing, each time the folder is read.
     */
    private val hidden: Boolean = false,
    /**
     * A folder file that gave nothing when read is tried again the next few times the folder is
     * matched, and until then no item of the app is written into the folder. Without this, one
     * failed read of a file left its item looking as if it had no file, and a second file of the
     * same picture was written beside it.
     */
    private val retryMisses: Boolean = false,
) {
    private val app = context.applicationContext

    /** [misses] counts the reads in a row that gave nothing, for a file still being tried again. */
    class Link(val name: String, val modified: Long, val ids: List<String>, val misses: Int = 0)

    private class FolderFile(val docId: String, val name: String, val mime: String, val modified: Long)

    private val lock = Mutex()

    /** The notes folder and this folder in its folder of the app's own things, made if [create] and missing. */
    private fun folder(create: Boolean): Pair<Uri, String>? {
        val tree = AppSettings(app).notesFolder ?: return null
        return try {
            val id = DataFolder.place(app, tree, folderName, create) ?: return null
            tree to id
        } catch (_: Exception) {
            null
        }
    }

    /** The files in the folder, or null if it could not be read. */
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
                out += FolderFile(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3))
            }
            out
        }
    } catch (_: Exception) {
        null
    }

    private fun taken(f: FolderFile): Boolean {
        val ext = f.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (f.name.startsWith(".") || ext == "part") return false
        if (f.mime.startsWith("image/") || ext in PICTURE_EXTENSIONS) return true
        return takesPdf && (f.mime == "application/pdf" || ext == "pdf")
    }

    private fun readLinks(): MutableList<Link> = try {
        val array = JSONArray(linkFile.readText())
        MutableList(array.length()) { i ->
            val o = array.getJSONObject(i)
            val ids = o.getJSONArray("ids")
            Link(o.getString("name"), o.optLong("modified", 0L), List(ids.length()) { ids.getString(it) }, o.optInt("misses", 0))
        }
    } catch (_: Exception) {
        mutableListOf()
    }

    private fun writeLinks(links: List<Link>) {
        try {
            val array = JSONArray()
            for (l in links) {
                val o = JSONObject().put("name", l.name).put("modified", l.modified).put("ids", JSONArray(l.ids))
                if (l.misses > 0) o.put("misses", l.misses)
                array.put(o)
            }
            linkFile.parentFile?.mkdirs()
            val part = File(linkFile.path + ".part")
            part.writeText(array.toString())
            if (!part.renameTo(linkFile)) {
                linkFile.writeText(array.toString())
                part.delete()
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "The $folderName list could not be saved", e)
        }
    }

    /** A name a file can have: characters a file name cannot hold are left out. */
    private fun safeBase(name: String, fallback: String): String =
        name.filterNot { it in "\\/:*?\"<>|" || it.isISOControl() }.trim().trim('.').take(80).ifBlank { fallback }

    /** Writes [file] into the folder under a free name made from [wanted]. Returns the name and its last-changed time. */
    private fun put(tree: Uri, folderId: String, wanted: String, ext: String, fallback: String, file: File): Pair<String, Long>? = try {
        val dotExt = if (ext.isEmpty()) "" else ".$ext"
        val base = Docs.uniqueBase(app, tree, folderId, safeBase(wanted, fallback), dotExt)
        val name = base + dotExt
        val docId = Docs.createFile(app, tree, folderId, name)
        try {
            Docs.writeBytes(app, Docs.uri(tree, docId), file.readBytes())
        } catch (e: Exception) {
            Docs.delete(app, tree, docId)
            throw e
        }
        val listed = files(tree, folderId)?.firstOrNull { it.docId == docId }
        (listed?.name ?: name) to (listed?.modified ?: 0L)
    } catch (e: Exception) {
        Log.w("SliverNotes", "A file could not be written into $folderName", e)
        null
    }

    /**
     * Matches the app's items with the folder, as the class comment says. [localIds] are the items
     * the app holds now; [bringIn] reads a folder file (its address, its name without the ending)
     * into the app and returns the items it gave, also ones the app already had; [takeOut] removes
     * items from the app; [fileOf] gives the wanted name and the file of an item to write into the
     * folder. Returns true when the app's items changed.
     */
    suspend fun sync(
        localIds: () -> List<String>,
        bringIn: suspend (Uri, String) -> List<String>,
        takeOut: (List<String>) -> Unit,
        fileOf: (String) -> Pair<String, File>?,
        fallback: String,
    ): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val (tree, folderId) = folder(create = true) ?: return@withLock false
            val children = files(tree, folderId) ?: return@withLock false
            if (hidden && children.none { it.name == NO_MEDIA }) {
                try {
                    Docs.createFile(app, tree, folderId, NO_MEDIA)
                } catch (_: Exception) {
                    // The stickers work without it; it is tried again the next time.
                }
            }
            val links = readLinks()
            var changed = false
            val byName = children.associateBy { it.name }
            // 1. Gone from the folder.
            val gone = links.filter { it.name !in byName }
            if (gone.isNotEmpty()) {
                links.removeAll(gone)
                val still = links.flatMap { it.ids }.toHashSet()
                val out = gone.flatMap { it.ids }.filter { it !in still }.distinct()
                if (out.isNotEmpty()) {
                    takeOut(out)
                    changed = true
                }
            }
            // 2. New in the folder, or changed.
            for (c in children) {
                if (!taken(c)) continue
                val link = links.firstOrNull { it.name == c.name }
                val unchanged = link != null && link.modified == c.modified
                // A file that gave nothing the last time or two is read again.
                val again = retryMisses && link != null && link.ids.isEmpty() && link.misses in 1 until MISS_LIMIT
                if (unchanged && !again) continue
                val ids = try {
                    bringIn(Docs.uri(tree, c.docId), c.name.substringBeforeLast('.'))
                } catch (e: Exception) {
                    Log.w("SliverNotes", "A file in $folderName could not be read", e)
                    emptyList()
                }
                if (link != null) links.remove(link)
                // Kept even when it gave nothing, so a file that cannot be read is not tried again until it changes.
                val misses = if (retryMisses && ids.isEmpty()) ((if (unchanged) link?.misses ?: 0 else 0) + 1).coerceAtMost(MISS_LIMIT) else 0
                links += Link(c.name, c.modified, ids, misses)
                if (ids.isNotEmpty()) changed = true
                if (link != null) {
                    // The file was replaced: what it gave before and no longer gives goes.
                    val still = links.flatMap { it.ids }.toHashSet()
                    val out = link.ids.filter { it !in still }
                    if (out.isNotEmpty()) {
                        takeOut(out)
                        changed = true
                    }
                }
            }
            // 3. In the app only: written into the folder.
            val linked = links.flatMap { it.ids }.toHashSet()
            // While a file is still being tried again, an item with no file may be that file's:
            // nothing is written this time.
            val holdBack = retryMisses && links.any { it.ids.isEmpty() && it.misses in 1 until MISS_LIMIT }
            for (id in localIds()) {
                if (holdBack) break
                if (id in linked) continue
                val (wanted, file) = fileOf(id) ?: continue
                if (!file.exists()) continue
                val made = put(tree, folderId, wanted, file.extension, fallback, file) ?: continue
                links += Link(made.first, made.second, listOf(id))
                linked += id
            }
            writeLinks(links)
            changed
        }
    }

    /** A small text file kept in the folder beside the pictures (the stickers' favorites); null if there is none or it cannot be read. */
    suspend fun readSide(name: String): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val (tree, folderId) = folder(create = false) ?: return@withLock null
                val doc = files(tree, folderId)?.firstOrNull { it.name == name } ?: return@withLock null
                String(Docs.readBytes(app, Docs.uri(tree, doc.docId)), Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Writes the small text file [name] into the folder, over the one there. */
    suspend fun writeSide(name: String, text: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val (tree, folderId) = folder(create = true) ?: return@withLock
                val docId = files(tree, folderId)?.firstOrNull { it.name == name }?.docId ?: Docs.createFile(app, tree, folderId, name)
                Docs.writeBytes(app, Docs.uri(tree, docId), text.toByteArray(Charsets.UTF_8))
            } catch (e: Exception) {
                Log.w("SliverNotes", "$name could not be written into $folderName", e)
            }
        }
    }

    /** An item was deleted in the app: its folder file goes too, unless it still gives other items. */
    suspend fun removed(ids: List<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val gone = ids.toHashSet()
            val links = readLinks()
            if (links.none { l -> l.ids.any { it in gone } }) return@withLock
            val place = folder(create = false)
            val children = place?.let { files(it.first, it.second) }
            val out = ArrayList<Link>()
            for (l in links) {
                if (l.ids.none { it in gone }) {
                    out += l
                    continue
                }
                val rest = l.ids.filter { it !in gone }
                if (rest.isNotEmpty()) {
                    out += Link(l.name, l.modified, rest)
                    continue
                }
                val doc = children?.firstOrNull { it.name == l.name }
                // The file could not be reached: the link stays, with nothing to give, so the
                // next sync does not bring the deleted item back.
                if (place == null || (doc != null && !Docs.delete(app, place.first, doc.docId))) out += Link(l.name, l.modified, emptyList())
            }
            writeLinks(out)
        }
    }

    /** An item was renamed in the app: its own folder file takes the new name. */
    suspend fun renamed(id: String, name: String, fallback: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val links = readLinks()
            val at = links.indexOfFirst { it.ids.size == 1 && it.ids[0] == id }
            if (at < 0) return@withLock
            val l = links[at]
            val (tree, folderId) = folder(create = false) ?: return@withLock
            val doc = files(tree, folderId)?.firstOrNull { it.name == l.name } ?: return@withLock
            try {
                val ext = l.name.substringAfterLast('.', "")
                val dotExt = if (ext.isEmpty()) "" else ".$ext"
                val wanted = safeBase(name, fallback)
                if (wanted + dotExt == l.name) return@withLock
                val base = Docs.uniqueBase(app, tree, folderId, wanted, dotExt)
                val newId = Docs.rename(app, tree, doc.docId, base + dotExt)
                val listed = files(tree, folderId)?.firstOrNull { it.docId == newId }
                links[at] = Link(listed?.name ?: (base + dotExt), listed?.modified ?: l.modified, l.ids)
                writeLinks(links)
            } catch (e: Exception) {
                Log.w("SliverNotes", "A file in $folderName could not be renamed", e)
            }
        }
    }

    companion object {
        private val PICTURE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif")

        /** Android's sign, by its name alone, that gallery apps skip a folder. */
        private const val NO_MEDIA = ".nomedia"

        /** After this many reads in a row that gave nothing, a file is left alone until it changes. */
        private const val MISS_LIMIT = 3
    }
}
