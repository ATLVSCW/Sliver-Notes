package com.atlvscw.slivernotes.storage

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** One item in Trash: a note or a folder, and the folder it came from (item 52). */
data class TrashItem(
    val holderDocId: String,
    val itemDocId: String,
    val name: String,
    val isFolder: Boolean,
    /** Folder names from home down to where it was; empty for home. */
    val from: List<String>,
    val deletedAt: Long,
    val folder: FolderItem? = null,
    val note: NoteItem? = null,
)

/**
 * The one shared Trash (item 52). It lives in the storage folder, like the notes, in a hidden
 * folder that never shows on the home or folder screens. Each deleted item sits in its own small
 * holder folder with a note of where it came from, so two notes with the same name never clash
 * and Restore can put each one back in its exact folder. Nothing is ever deleted automatically.
 */
object Trash {
    /** A name picked here; the master does not name it. */
    const val FOLDER = ".sliver-trash"
    private const val ORIGIN_FILE = "origin.json"

    private fun trashFolder(context: Context, tree: Uri, create: Boolean): String? {
        val root = Library.rootDocId(tree)
        Docs.child(context, tree, root, FOLDER)?.takeIf { it.isFolder }?.let { return it.docId }
        return if (create) Docs.createFolder(context, tree, root, FOLDER) else null
    }

    /** Moves a note or folder into Trash. [from] is the path of folder names it is in. */
    fun moveIn(
        context: Context,
        tree: Uri,
        itemDocId: String,
        name: String,
        isFolder: Boolean,
        parentDocId: String,
        from: List<String>,
    ) {
        val trash = trashFolder(context, tree, create = true) ?: throw IOException("No Trash folder")
        val holder = Docs.createFolder(context, tree, trash, UUID.randomUUID().toString().replace("-", ""))
        try {
            val origin = JSONObject()
                .put("name", name)
                .put("kind", if (isFolder) "folder" else "note")
                .put("from", JSONArray(from))
                .put("deleted", System.currentTimeMillis())
            val originDoc = Docs.createFile(context, tree, holder, ORIGIN_FILE)
            Docs.writeBytes(context, Docs.uri(tree, originDoc), origin.toString(2).toByteArray(Charsets.UTF_8))
            Docs.move(context, tree, itemDocId, parentDocId, holder)
        } catch (e: Exception) {
            Docs.delete(context, tree, holder)
            throw e
        }
    }

    /**
     * The names of the folders from the notes folder down to [folderDocId] (empty for the notes
     * folder itself), for [moveIn] when a note is deleted from inside it (item 84) and the home
     * screen's path is not at hand. Asks Android for the path; empty if it cannot say.
     */
    fun pathNames(context: Context, tree: Uri, folderDocId: String): List<String> {
        val root = Library.rootDocId(tree)
        if (folderDocId == root) return emptyList()
        return try {
            val path = android.provider.DocumentsContract.findDocumentPath(context.contentResolver, Docs.uri(tree, folderDocId))
                ?.path ?: return emptyList()
            val from = path.indexOf(root)
            val ids = if (from >= 0) path.drop(from + 1) else path
            ids.map { id ->
                context.contentResolver.query(Docs.uri(tree, id), arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: id.substringAfterLast('/')
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Everything in Trash, newest first. */
    fun list(context: Context, tree: Uri): List<TrashItem> {
        val trash = trashFolder(context, tree, create = false) ?: return emptyList()
        val items = mutableListOf<TrashItem>()
        for (holder in Docs.children(context, tree, trash)) {
            if (!holder.isFolder) continue
            val inside = Docs.children(context, tree, holder.docId)
            val originDoc = inside.firstOrNull { it.name == ORIGIN_FILE } ?: continue
            val origin = try {
                JSONObject(Docs.readBytes(context, Docs.uri(tree, originDoc.docId)).decodeToString())
            } catch (_: Exception) {
                continue
            }
            val item = inside.firstOrNull { it.name != ORIGIN_FILE } ?: continue
            val fromArr = origin.optJSONArray("from") ?: JSONArray()
            val from = (0 until fromArr.length()).map { fromArr.optString(it) }
            val deleted = origin.optLong("deleted", holder.modified)
            items += if (item.isFolder) {
                TrashItem(holder.docId, item.docId, item.name, true, from, deleted,
                    folder = Library.folderItem(context, tree, item.docId, item.name))
            } else {
                TrashItem(holder.docId, item.docId, item.name, false, from, deleted,
                    note = Library.noteItem(context, tree, item.docId, item.name, item.modified))
            }
        }
        return items.sortedByDescending { it.deletedAt }
    }

    /**
     * Puts the item back in the exact folder it came from, making any missing folder on the way
     * (item 52). A name already taken there gets "(1)" and so on (item 51).
     */
    fun restore(context: Context, tree: Uri, item: TrashItem) {
        var parent = Library.rootDocId(tree)
        for (folderName in item.from) {
            val existing = Docs.child(context, tree, parent, folderName)?.takeIf { it.isFolder }
            parent = existing?.docId ?: Docs.createFolder(context, tree, parent, folderName)
        }
        var docId = item.itemDocId
        val ext = if (item.isFolder) "" else Library.NOTE_EXTENSION
        val base = if (item.isFolder) item.name else item.name.removeSuffix(ext)
        val free = Docs.uniqueBase(context, tree, parent, base, ext)
        if (free != base) docId = Docs.rename(context, tree, docId, "$free$ext")
        Docs.move(context, tree, docId, item.holderDocId, parent)
        Docs.delete(context, tree, item.holderDocId)
    }

    /** Deletes the item for good (Delete these items, item 52). */
    fun deleteForGood(context: Context, tree: Uri, item: TrashItem): Boolean =
        Docs.delete(context, tree, item.holderDocId)

    /** Empties the whole Trash (Empty trash bin, item 52). */
    fun empty(context: Context, tree: Uri) {
        val trash = trashFolder(context, tree, create = false) ?: return
        for (holder in Docs.children(context, tree, trash)) Docs.delete(context, tree, holder.docId)
    }
}
