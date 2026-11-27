package com.atlvscw.slivernotes.storage

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.util.Locale

/**
 * Files and folders in the chosen storage folder, through Android's folder access (item 103).
 * Folders are real folders and each note is one .sliver file (item 103.6), so every change here
 * is a plain file change the user could also make in a file manager.
 */
object Docs {
    data class Child(val docId: String, val name: String, val mime: String, val modified: Long) {
        val isFolder: Boolean get() = mime == Document.MIME_TYPE_DIR
    }

    fun uri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    fun children(context: Context, tree: Uri, parentDocId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
        )
        val result = mutableListOf<Child>()
        try {
            context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    result += Child(
                        docId = c.getString(0),
                        name = c.getString(1) ?: "",
                        mime = c.getString(2) ?: "",
                        modified = if (c.isNull(3)) 0L else c.getLong(3),
                    )
                }
            }
        } catch (_: Exception) {
            // An unreadable folder shows as empty.
        }
        return result
    }

    fun child(context: Context, tree: Uri, parentDocId: String, name: String): Child? =
        children(context, tree, parentDocId).firstOrNull { it.name == name }

    /**
     * [base] plus [ext] if that name is free in the folder, otherwise "base (1)", "base (2)" and so
     * on (the name clash rule of item 51). Returns the name without [ext].
     */
    fun uniqueBase(context: Context, tree: Uri, parentDocId: String, base: String, ext: String = ""): String {
        val taken = children(context, tree, parentDocId).map { it.name.lowercase(Locale.ROOT) }.toSet()
        if ("$base$ext".lowercase(Locale.ROOT) !in taken) return base
        var n = 1
        while ("$base ($n)$ext".lowercase(Locale.ROOT) in taken) n++
        return "$base ($n)"
    }

    fun createFolder(context: Context, tree: Uri, parentDocId: String, name: String): String {
        val made = DocumentsContract.createDocument(
            context.contentResolver,
            uri(tree, parentDocId),
            Document.MIME_TYPE_DIR,
            name,
        ) ?: throw IOException("Could not make the folder $name")
        return DocumentsContract.getDocumentId(made)
    }

    /** A new empty file. octet-stream keeps the name exactly as given, with no extension added. */
    fun createFile(context: Context, tree: Uri, parentDocId: String, name: String): String {
        val made = DocumentsContract.createDocument(
            context.contentResolver,
            uri(tree, parentDocId),
            "application/octet-stream",
            name,
        ) ?: throw IOException("Could not make the file $name")
        return DocumentsContract.getDocumentId(made)
    }

    fun readBytes(context: Context, uri: Uri): ByteArray =
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Cannot read $uri")

    /** Writes [bytes] over the file, flushed to disk. */
    fun writeBytes(context: Context, uri: Uri, bytes: ByteArray) {
        com.atlvscw.slivernotes.note.NoteDocs.overwrite(context, uri, bytes)
    }

    /** Renames a file or folder. Returns its new document ID, which can change with the name. */
    fun rename(context: Context, tree: Uri, docId: String, newName: String): String {
        val renamed = DocumentsContract.renameDocument(context.contentResolver, uri(tree, docId), newName)
            ?: return docId
        return DocumentsContract.getDocumentId(renamed)
    }

    /** Deletes a file, or a folder with everything in it. */
    fun delete(context: Context, tree: Uri, docId: String): Boolean = try {
        DocumentsContract.deleteDocument(context.contentResolver, uri(tree, docId))
    } catch (_: Exception) {
        false
    }

    /**
     * Moves a file or folder into [toParentDocId] and returns its new document ID. Uses Android's
     * own move when the storage offers it, otherwise copies everything, checks it, and only then
     * deletes the original, so nothing is ever lost halfway.
     */
    fun move(context: Context, tree: Uri, docId: String, fromParentDocId: String, toParentDocId: String): String {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                val moved = DocumentsContract.moveDocument(
                    context.contentResolver,
                    uri(tree, docId),
                    uri(tree, fromParentDocId),
                    uri(tree, toParentDocId),
                )
                if (moved != null) return DocumentsContract.getDocumentId(moved)
            } catch (_: Exception) {
                // Not offered by this storage; copy instead.
            }
        }
        val source = children(context, tree, fromParentDocId).firstOrNull { it.docId == docId }
            ?: throw IOException("Nothing to move")
        val copied = copy(context, tree, source, toParentDocId, source.name)
        if (!delete(context, tree, docId)) {
            delete(context, tree, copied)
            throw IOException("Could not move ${source.name}")
        }
        return copied
    }

    /** Copies a file, or a folder and everything in it, into [toParentDocId] as [name]. */
    fun copy(context: Context, tree: Uri, source: Child, toParentDocId: String, name: String): String {
        if (source.isFolder) {
            val folder = createFolder(context, tree, toParentDocId, name)
            try {
                for (c in children(context, tree, source.docId)) copy(context, tree, c, folder, c.name)
            } catch (e: Exception) {
                delete(context, tree, folder)
                throw e
            }
            return folder
        }
        val file = createFile(context, tree, toParentDocId, name)
        try {
            copyFileBytes(context, uri(tree, source.docId), uri(tree, file))
        } catch (e: Exception) {
            delete(context, tree, file)
            throw e
        }
        return file
    }

    /** Copies a file's bytes into another file, flushed to disk. */
    fun copyFileBytes(context: Context, from: Uri, to: Uri) {
        val input = context.contentResolver.openInputStream(from) ?: throw IOException("Cannot read $from")
        input.use { inp ->
            val pfd = context.contentResolver.openFileDescriptor(to, "rwt") ?: throw IOException("Cannot write $to")
            pfd.use {
                java.io.FileOutputStream(it.fileDescriptor).use { out ->
                    inp.copyTo(out, 64 * 1024)
                    out.flush()
                    out.fd.sync()
                }
            }
        }
    }
}
