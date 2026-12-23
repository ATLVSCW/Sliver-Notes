package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import com.atlvscw.slivernotes.storage.Docs
import com.atlvscw.slivernotes.storage.Library
import com.atlvscw.slivernotes.storage.Trash
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * A .sliver file tapped in a file manager (Appendix B section 2 rule 1).
 *
 * 1. A note already in the Sliver Notes folder opens itself, with no copy. Android often does not
 *    say which folder a tapped file is in, so a note in the folder with the same contents (and so
 *    the same page IDs) counts as the same note.
 * 2. A note from anywhere else is copied into the folder as a loose note on home, "Name (1)" if the
 *    name is taken, and opens at the top. The original is only ever read, never changed.
 *
 * The app never asks for access to any folder but its own: the file manager's one-time read grant
 * is all it uses.
 */
object IncomingNote {

    sealed interface Result {
        data class Open(val docId: String, val parentDocId: String) : Result
        data class Problem(val message: String) : Result
    }

    const val NOT_A_NOTE = "This file is not a Sliver Notes note."
    private const val COULD_NOT_OPEN = "This note could not be opened."

    /** Runs on the note thread, so it never overlaps a note being saved. */
    fun bring(context: Context, tree: Uri, incoming: Uri): Result {
        val app = context.applicationContext
        val temp = File(app.cacheDir, "incoming-${System.nanoTime()}.sliver")
        try {
            try {
                app.contentResolver.openInputStream(incoming)?.use { input ->
                    FileOutputStream(temp).use { out -> input.copyTo(out, 64 * 1024) }
                } ?: return Result.Problem(COULD_NOT_OPEN)
            } catch (_: Exception) {
                return Result.Problem(COULD_NOT_OPEN)
            }
            if (!NoteDocs.isValidNote(temp)) return Result.Problem(NOT_A_NOTE)

            findSame(app, tree, temp)?.let { return it }
            return copyIn(app, tree, incoming, temp)
        } finally {
            temp.delete()
        }
    }

    /** A note in the folder (not in Trash) whose file is the same, byte for byte. */
    private fun findSame(context: Context, tree: Uri, file: File): Result.Open? {
        val size = file.length()
        val hash = FileInputStream(file).use { sha256(it) }
        val root = Library.rootDocId(tree)
        fun walk(parent: String, depth: Int): Result.Open? {
            for (child in children(context, tree, parent)) {
                if (child.isFolder) {
                    if (depth == 0 && (child.name == com.atlvscw.slivernotes.storage.DataFolder.NAME || child.name == Trash.FOLDER || child.name == Library.FAVORITES_FOLDER || child.name == Library.FONTS_FOLDER || child.name == Library.STICKERS_FOLDER || child.name == Library.TEMPLATES_FOLDER)) continue
                    if (depth < 20) walk(child.docId, depth + 1)?.let { return it }
                } else if (child.name.lowercase(Locale.ROOT).endsWith(NoteDocs.EXTENSION) && child.size == size) {
                    val same = try {
                        context.contentResolver.openInputStream(Docs.uri(tree, child.docId))?.use { sha256(it) } == hash
                    } catch (_: Exception) {
                        false
                    }
                    if (same) return Result.Open(child.docId, parent)
                }
            }
            return null
        }
        return walk(root, 0)
    }

    /** Copies the note in as a loose note on home, set to open at the top of its first page. */
    private fun copyIn(context: Context, tree: Uri, incoming: Uri, temp: File): Result {
        val ready = File(context.cacheDir, "incoming-top-${System.nanoTime()}.sliver")
        try {
            atTop(temp, ready)
            if (!NoteDocs.isValidNote(ready)) return Result.Problem(COULD_NOT_OPEN)
            val root = Library.rootDocId(tree)
            val title = NoteDocs.uniqueTitle(context, tree, root, baseName(context, incoming))
            val docId = try {
                NoteDocs.createFile(context, tree, root, title)
            } catch (_: Exception) {
                return Result.Problem("This note could not be copied into the Sliver Notes folder.")
            }
            val uri = NoteDocs.uri(tree, docId)
            try {
                NoteDocs.overwrite(context, uri, ready)
                if (!NoteDocs.isValidNote(context, uri)) throw IOException("The copy did not check out")
            } catch (_: Exception) {
                Docs.delete(context, tree, docId)
                return Result.Problem("This note could not be copied into the Sliver Notes folder.")
            }
            return Result.Open(docId, root)
        } finally {
            ready.delete()
        }
    }

    /** Writes [from] to [to] with the manifest's view set to the top of the first page. */
    private fun atTop(from: File, to: File) {
        FileSource.open(from).use { src ->
            val zip = ZipReader(src)
            val manifest = Manifest.parse(zip.read(zip.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
            manifest.pageIds().firstOrNull()?.let { manifest.setView(it, 0.0) }
            FileOutputStream(to).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                val zw = ZipWriter(bos)
                for (e in zip.entries) {
                    if (e.name == NoteFormat.MANIFEST_ENTRY) continue
                    zip.copyRaw(e, zw)
                }
                zw.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
                zw.finish()
                bos.flush()
                fos.fd.sync()
            }
        }
    }

    /** The tapped file's name without .sliver, cleaned like every other name; "Note" if it has none. */
    private fun baseName(context: Context, uri: Uri): String {
        val shown = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
        val bare = shown?.let {
            if (it.lowercase(Locale.ROOT).endsWith(NoteDocs.EXTENSION)) it.dropLast(NoteDocs.EXTENSION.length) else it
        }
        val clean = bare?.filterNot { it in "/\\:*?\"<>|\n\r\t" }?.trim()?.take(50)
        return if (clean.isNullOrEmpty()) "Note" else clean
    }

    private class Child(val docId: String, val name: String, val isFolder: Boolean, val size: Long)

    private fun children(context: Context, tree: Uri, parentDocId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )
        val out = mutableListOf<Child>()
        try {
            context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    out += Child(
                        docId = c.getString(0),
                        name = c.getString(1) ?: "",
                        isFolder = c.getString(2) == Document.MIME_TYPE_DIR,
                        size = if (c.isNull(3)) -1L else c.getLong(3),
                    )
                }
            }
        } catch (_: Exception) {
            // An unreadable folder is skipped.
        }
        return out
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
