package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.storage.Docs
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * The open file button with PDFs (items 55, 58; Appendix B section 11): each becomes a new .sliver
 * note in the folder the user is in, named after the PDF, "Name (1)" if the name is taken. The PDF
 * is stored whole, once, inside the note; every page points to it. The original is never changed.
 */
object PdfNotes {

    /**
     * Writes a new note holding the pages of [pdfs], in order, and returns its document ID. The
     * file is written straight into the folder, then checked; a note that does not check out is
     * deleted. [canceled] stops it.
     */
    fun create(
        context: Context,
        tree: Uri,
        parentDocId: String,
        title: String,
        pdfs: List<PreparedPdf>,
        nameFont: String?,
        canceled: () -> Boolean = { false },
    ): String {
        val app = context.applicationContext
        val free = NoteDocs.uniqueTitle(app, tree, parentDocId, title)
        val docId = NoteDocs.createFile(app, tree, parentDocId, free)
        val uri = NoteDocs.uri(tree, docId)
        try {
            write(app, uri, pdfs, nameFont, canceled)
            if (!NoteDocs.isValidNote(app, uri)) throw IOException("The new note did not check out")
            return docId
        } catch (e: Exception) {
            Docs.delete(app, tree, docId)
            throw e
        }
    }

    private fun write(context: Context, uri: Uri, pdfs: List<PreparedPdf>, nameFont: String?, canceled: () -> Boolean) {
        val writer = NoteDocs.writer(context)
        val entries = JSONArray()
        for (pdf in pdfs) {
            for ((i, size) in pdf.sizes.withIndex()) {
                entries.put(
                    Manifest.newPdfPageEntry(
                        NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH, size.first, size.second, pdf.sha, i,
                    ),
                )
            }
        }
        val first = entries.getJSONObject(0)
        val manifest = Manifest.newNote(writer, first.optString("id"), PdfAssets.EMPTY_PAGE_HASH)
        manifest.nameFont = nameFont
        manifest.nameColor = NameStart.color
        manifest.json.put("pages", entries)
        for (pdf in pdfs) manifest.addPdfAsset(pdf.sha, pdf.bytes, pdf.sizes.size)

        val pfd = context.contentResolver.openFileDescriptor(uri, "rwt") ?: throw IOException("Cannot write $uri")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { fos ->
                val bos = BufferedOutputStream(fos, 256 * 1024)
                val zw = ZipWriter(bos)
                zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                for (n in 0 until entries.length()) {
                    if (canceled()) throw ImportCanceledException()
                    zw.addDeflated(NoteFormat.pageEntry(entries.getJSONObject(n).optString("id")), PdfAssets.EMPTY_PAGE)
                }
                // The first page's thumbnail, with its PDF page, for the home tile (item 43).
                val look = manifest.look(first)
                val pdf = PdfPages.renderBlocking(pdfs[0].file, pdfs[0].sha, 0, NoteSession.PDF_THUMB_WIDTH)
                zw.addStored(
                    NoteFormat.thumbEntry(first.optString("id")),
                    PagePainter.thumbnail(look, NoteSession.PDF_THUMB_WIDTH, pdf),
                )
                first.put("thumbHash", PdfAssets.EMPTY_PAGE_HASH)
                // Each PDF once, stored as it is (Appendix B section 2: PDFs are not compressed).
                val done = HashSet<String>()
                for (p in pdfs) {
                    if (!done.add(p.sha)) continue
                    zw.addStoredFile("assets/${p.sha}.pdf", p.file) { if (canceled()) throw ImportCanceledException() }
                }
                zw.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
                zw.finish()
                bos.flush()
                fos.channel.truncate(fos.channel.position())
                fos.fd.sync()
            }
        }
    }
}
