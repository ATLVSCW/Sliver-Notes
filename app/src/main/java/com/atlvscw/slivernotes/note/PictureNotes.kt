package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.storage.Docs
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * The open file button with pictures (item 55; Appendix B section 11 rule 2; the designer): the
 * pictures picked together become one new .sliver note in the folder the user is in, named "Title" as a
 * new blank note is ("Title (1)" if the name is taken). Each picture gets its own page, in the
 * order picked: picture one on page 1, picture two on page 2, and so on, each where a new picture
 * goes (item 94, [Pictures.placed]). The files go into the note exactly as they are; the
 * originals are never changed.
 */
object PictureNotes {

    /** Writes the new note and returns its document ID; a note that does not check out is deleted. */
    fun create(context: Context, tree: Uri, parentDocId: String, title: String, pics: List<PreparedPicture>, nameFont: String?): String {
        require(pics.isNotEmpty())
        val app = context.applicationContext
        val free = NoteDocs.uniqueTitle(app, tree, parentDocId, title)
        val docId = NoteDocs.createFile(app, tree, parentDocId, free)
        val uri = NoteDocs.uri(tree, docId)
        try {
            write(app, uri, pics, nameFont)
            if (!NoteDocs.isValidNote(app, uri)) throw IOException("The new note did not check out")
            return docId
        } catch (e: Exception) {
            Docs.delete(app, tree, docId)
            throw e
        }
    }

    private fun write(context: Context, uri: Uri, pics: List<PreparedPicture>, nameFont: String?) {
        val ids = ArrayList<String>()
        val pages = ArrayList<ByteArray>()
        val entries = org.json.JSONArray()
        for (pic in pics) {
            val pageId = NoteFormat.newPageId()
            val placed = Pictures.placed(pic, NoteFormat.LETTER_WIDTH.toFloat(), NoteFormat.LETTER_HEIGHT.toFloat())
            val item = Item.newBuilder().setId(NoteFormat.newItemId()).setImage(placed.toImage()).build()
            val page = Page.newBuilder().setFormatVersion(NoteFormat.FORMAT_VERSION).addItems(item).build().toByteArray()
            ids += pageId
            pages += page
            entries.put(Manifest.newPageEntry(pageId, NoteFormat.sha256(page)))
        }
        val manifest = Manifest.newNote(NoteDocs.writer(context), ids[0], NoteFormat.sha256(pages[0]))
        manifest.nameFont = nameFont
        manifest.nameColor = NameStart.color
        manifest.json.put("pages", entries)
        for (pic in pics) manifest.addImageAsset(pic.sha, pic.mime, pic.bytes, pic.width, pic.height)
        val pfd = context.contentResolver.openFileDescriptor(uri, "rwt") ?: throw IOException("Cannot write $uri")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { fos ->
                val bos = BufferedOutputStream(fos, 256 * 1024)
                val zw = ZipWriter(bos)
                zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                for (n in ids.indices) zw.addDeflated(NoteFormat.pageEntry(ids[n]), pages[n])
                // Each picture once, as it is, stored the way a saved note stores it.
                val done = HashSet<String>()
                for (pic in pics) {
                    if (!done.add(pic.sha)) continue
                    zw.addStoredFile("assets/${pic.sha}.${NoteFormat.assetExtension(pic.mime)}", pic.file)
                }
                zw.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
                zw.finish()
                bos.flush()
                fos.channel.truncate(fos.channel.position())
                fos.fd.sync()
            }
        }
    }

    /** A note made from pictures is named as a new blank note is (the designer), not after a picture. */
    const val TITLE = "Title"
}
