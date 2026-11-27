package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.atlvscw.slivernotes.proto.Page
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

/** Size and last changed time of a note file, used to spot outside changes (section 7, note 3). */
data class DocStamp(val size: Long, val modified: Long)

/** Note files in the chosen folder, reached through Android's folder access (item 103). */
object NoteDocs {
    const val EXTENSION = ".sliver"

    fun uri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    /** Null when the file cannot be found. */
    fun stamp(context: Context, uri: Uri): DocStamp? = try {
        context.contentResolver.query(
            uri,
            arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED),
            null,
            null,
            null,
        )?.use { c ->
            if (!c.moveToFirst()) null
            else DocStamp(
                size = if (c.isNull(0)) -1 else c.getLong(0),
                modified = if (c.isNull(1)) 0 else c.getLong(1),
            )
        }
    } catch (_: Exception) {
        null
    }

    fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    private fun childNames(context: Context, tree: Uri, parentDocId: String): Set<String> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val names = HashSet<String>()
        try {
            context.contentResolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> while (c.moveToNext()) c.getString(0)?.let { names += it.lowercase(Locale.ROOT) } }
        } catch (_: Exception) {
            // Treated as an empty folder; the provider still refuses a real clash.
        }
        return names
    }

    /** "Name", then "Name (1)", "Name (2)" and so on, like item 51. */
    fun uniqueTitle(context: Context, tree: Uri, parentDocId: String, base: String): String {
        val taken = childNames(context, tree, parentDocId)
        if ("$base$EXTENSION".lowercase(Locale.ROOT) !in taken) return base
        var n = 1
        while ("$base ($n)$EXTENSION".lowercase(Locale.ROOT) in taken) n++
        return "$base ($n)"
    }

    /** Makes a new empty file in the folder and returns its document ID. */
    fun createFile(context: Context, tree: Uri, parentDocId: String, title: String): String {
        val parent = uri(tree, parentDocId)
        // octet-stream keeps the name exactly as given, with no extension added by Android.
        val created = DocumentsContract.createDocument(
            context.contentResolver,
            parent,
            "application/octet-stream",
            "$title$EXTENSION",
        ) ?: throw IOException("Could not create $title")
        return DocumentsContract.getDocumentId(created)
    }

    /**
     * Writes [file] over the note file, flushed to disk. Android's folder access has no atomic
     * rename, so the caller checks the result and keeps the working folder until it is confirmed
     * (section 7, note 4).
     */
    fun overwrite(context: Context, uri: Uri, file: File) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "rwt")
            ?: throw IOException("Cannot write $uri")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                FileInputStream(file).use { input -> input.copyTo(out, 64 * 1024) }
                out.flush()
                out.channel.truncate(file.length())
                out.fd.sync()
            }
        }
    }

    /**
     * Cuts the note file back to [size] bytes if it is longer, flushed to disk, and returns its
     * size afterwards. Takes back a save in place that was cut off (NoteSession.takeBackAppend).
     */
    fun truncate(context: Context, uri: Uri, size: Long): Long {
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IOException("Cannot write $uri")
        var after = -1L
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                val channel = out.channel
                if (channel.size() > size) channel.truncate(size)
                out.fd.sync()
                after = channel.size()
            }
        }
        return after
    }

    /** Writes [bytes] over the note file, flushed to disk. */
    fun overwrite(context: Context, uri: Uri, bytes: ByteArray) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "rwt")
            ?: throw IOException("Cannot write $uri")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                out.write(bytes)
                out.flush()
                out.channel.truncate(bytes.size.toLong())
                out.fd.sync()
            }
        }
    }

    /** Opens the file and checks the zip, the mimetype entry and the manifest (section 7, step 7). */
    fun isValidNote(source: FileSource): Boolean = try {
        val zip = ZipReader(source)
        val first = zip.entries.firstOrNull()
        first != null &&
            first.name == NoteFormat.MIMETYPE_ENTRY &&
            first.method == STORED &&
            first.localOffset == 0L &&
            String(zip.read(first), Charsets.US_ASCII) == NoteFormat.MIMETYPE &&
            zip.entry(NoteFormat.MANIFEST_ENTRY)?.let { Manifest.parse(zip.read(it)) } != null
    } catch (_: Exception) {
        false
    }

    fun isValidNote(file: File): Boolean = try {
        FileSource.open(file).use { isValidNote(it) }
    } catch (_: Exception) {
        false
    }

    fun isValidNote(context: Context, uri: Uri): Boolean = try {
        FileSource.open(context, uri).use { isValidNote(it) }
    } catch (_: Exception) {
        false
    }

    /** The bytes of a new blank note: mimetype, manifest.json and one page (section 3). */
    fun blankNoteBytes(writer: String, nameFont: String? = null): ByteArray {
        val pageId = NoteFormat.newPageId()
        val page = Page.newBuilder().setFormatVersion(NoteFormat.FORMAT_VERSION).build().toByteArray()
        val manifest = Manifest.newNote(writer, pageId, NoteFormat.sha256(page))
        manifest.nameFont = nameFont
        manifest.nameColor = NameStart.color
        val out = java.io.ByteArrayOutputStream()
        val zip = ZipWriter(out)
        zip.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
        zip.addDeflated(NoteFormat.pageEntry(pageId), page)
        zip.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        zip.finish()
        return out.toByteArray()
    }

    /** App name and version for the manifest's writer field. No device or user details. */
    fun writer(context: Context): String {
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Exception) {
            null
        }
        return "Sliver Notes ${version ?: ""}".trim()
    }
}
