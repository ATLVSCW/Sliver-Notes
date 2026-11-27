package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Save as and Share, PDF file (items 60 to 65). Works like the reference app's Save as PDF (item 61): every
 * page with anything on it becomes one picture of the whole page at the same size, everything
 * where it sits (the page, its PDF content, its pictures, its ink); an imported PDF page with
 * nothing on it is copied unchanged. Export never changes the note.
 */
object NoteExport {
    /** Pictures of pages are made this sharp: 300 dots to the inch, at most 4096 pixels wide. */
    private const val PX_PER_PT = 300f / 72f
    private const val MAX_WIDTH = 4096

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * Writes the pages [pageIds] of [session] (null: all of them), in the note's order, as one
     * PDF into [target]. An imported PDF page with nothing on it is copied from its PDF unchanged
     * (its text stays text); every other page becomes one picture of the whole page (item 61).
     * The file is written whole or not at all: it is made beside [target] first and moved into
     * place at the end, and a cancel or a failure leaves nothing (item 62). [progress] is told
     * the page being saved and how many there are (0 of 0 while the file is written out).
     * Returns false when it could not be written.
     */
    suspend fun pdf(
        context: android.content.Context,
        session: NoteSession,
        pageIds: Set<String>?,
        target: File,
        progress: (Int, Int) -> Unit,
    ): Boolean {
        val pages = session.pages.filter { pageIds == null || it.id in pageIds }
        if (pages.isEmpty()) return false
        val part = File(target.path + ".part")
        target.parentFile?.mkdirs()
        val app = context.applicationContext
        try {
            withContext(Dispatchers.IO) {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
                // Big notes are kept in a scratch file in the app's cache, not in memory (item 62).
                val scratch = File(app.cacheDir, "pdfscratch").apply { mkdirs() }
                fun memory() = com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly().setTempDir(scratch)
                val sources = HashMap<String, PDDocument?>()
                val doc = PDDocument(memory())
                try {
                    for ((i, info) in pages.withIndex()) {
                        coroutineContext.ensureActive()
                        progress(i + 1, pages.size)
                        val look = info.look
                        val sha = look.pdf
                        val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id)
                        var copied = false
                        if (sha != null && page != null && page.itemsCount == 0) {
                            // Nothing on it: the PDF's own page goes out as it is.
                            val source = sources.getOrPut(sha) {
                                try {
                                    session.pdfFile(sha)?.let { PDDocument.load(it, memory()) }
                                } catch (e: Throwable) {
                                    Log.w("SliverNotes", "An imported PDF could not be read for copying; its pages go out as pictures", e)
                                    null
                                }
                            }
                            if (source != null && look.pdfPage in 0 until source.numberOfPages) {
                                try {
                                    copyPage(doc, source, look.pdfPage)
                                    copied = true
                                } catch (e: Throwable) {
                                    Log.w("SliverNotes", "A PDF page could not be copied; it goes out as a picture", e)
                                }
                            }
                        }
                        if (!copied) {
                            val drawn = drawPage(session, info, page)
                            try {
                                addPicturePage(doc, look.width, look.height, drawn.first, drawn.second)
                            } finally {
                                drawn.first.recycle()
                            }
                        }
                    }
                    coroutineContext.ensureActive()
                    progress(0, 0)
                    // Item 63: every text field is a single period; no dates, no app name.
                    doc.documentInformation = com.tom_roush.pdfbox.pdmodel.PDDocumentInformation().apply {
                        title = "."
                        author = "."
                        subject = "."
                        keywords = "."
                        creator = "."
                        producer = "."
                    }
                    doc.documentCatalog.metadata = null
                    BufferedOutputStream(FileOutputStream(part), 256 * 1024).use { doc.save(it) }
                } finally {
                    runCatching { doc.close() }
                    for (s in sources.values) runCatching { s?.close() }
                    scratch.listFiles()?.forEach { it.delete() }
                }
                target.delete()
                if (!part.renameTo(target)) throw java.io.IOException("The file could not be put in place")
            }
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            part.delete()
            throw e
        } catch (e: Throwable) {
            Log.w("SliverNotes", "A PDF could not be saved", e)
            part.delete()
            return false
        }
    }

    /**
     * Bake (the designer, handoff item 249): the page [info] with only [page]'s items on it,
     * as a one-page PDF holding one picture of it, exactly as Save as PDF draws a page that has
     * something on it (300 dots to the inch; JPEG when it holds photos or PDF content, every
     * pixel kept otherwise). Written whole into [target] or not at all. False when it could not
     * be made.
     */
    suspend fun bakedPage(
        context: android.content.Context,
        session: NoteSession,
        info: NoteSession.PageInfo,
        page: com.atlvscw.slivernotes.proto.Page,
        target: File,
    ): Boolean {
        val part = File(target.path + ".part")
        target.parentFile?.mkdirs()
        val app = context.applicationContext
        try {
            withContext(Dispatchers.IO) {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
                val doc = PDDocument()
                try {
                    // Under a name no page has, so the ink is drawn from [page]'s own items and
                    // not from the whole page's kept shapes.
                    val drawn = drawPage(session, info.copy(id = "bake-${System.nanoTime()}"), page)
                    try {
                        addPicturePage(doc, info.look.width, info.look.height, drawn.first, drawn.second)
                    } finally {
                        drawn.first.recycle()
                    }
                    doc.documentInformation = com.tom_roush.pdfbox.pdmodel.PDDocumentInformation().apply {
                        title = "."
                        author = "."
                        subject = "."
                        keywords = "."
                        creator = "."
                        producer = "."
                    }
                    doc.documentCatalog.metadata = null
                    BufferedOutputStream(FileOutputStream(part), 256 * 1024).use { doc.save(it) }
                } finally {
                    runCatching { doc.close() }
                }
                target.delete()
                if (!part.renameTo(target)) throw java.io.IOException("The file could not be put in place")
            }
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            part.delete()
            throw e
        } catch (e: Throwable) {
            Log.w("SliverNotes", "A page could not be baked", e)
            part.delete()
            return false
        }
    }

    /** What a copied page keeps of its notes on the page: only marks that are just drawn. */
    private val drawnMarks = setOf(
        "Highlight", "Underline", "StrikeOut", "Squiggly", "Ink", "FreeText", "Square", "Circle", "Line",
        "Polygon", "PolyLine", "Stamp", "Caret",
    )

    /**
     * Copies page [index] of [source] into [doc] as it is. Whatever would pull the rest of the
     * source PDF along is taken off the copy: links, form fields and other things that point at
     * other pages (nothing is clickable in a note anyway, item 59), the page's own hidden
     * information, and its place in the PDF's reading order.
     */
    private fun copyPage(doc: PDDocument, source: PDDocument, index: Int) {
        val copy = doc.importPage(source.getPage(index))
        val dict = copy.cosObject
        for (key in listOf("Metadata", "PieceInfo", "Thumb", "B", "StructParents", "Tabs", "AA", "LastModified")) {
            dict.removeItem(COSName.getPDFName(key))
        }
        val keep = ArrayList<com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation>()
        for (a in copy.annotations) {
            if (a.subtype !in drawnMarks) continue
            val d = a.cosObject
            for (key in listOf("Popup", "A", "AA", "Dest", "Parent", "IRT", "M", "CreationDate", "T", "NM")) d.removeItem(COSName.getPDFName(key))
            a.page = copy
            keep += a
        }
        copy.annotations = keep
    }

    /** Adds one page [widthPt] x [heightPt] points showing [bitmap] over all of it. */
    private fun addPicturePage(doc: PDDocument, widthPt: Float, heightPt: Float, bitmap: Bitmap, photo: Boolean) {
        val bytes = java.io.ByteArrayOutputStream(1 shl 20)
        if (photo) {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, bytes)
        } else {
            // Every pixel kept exactly: handwriting on a plain page stays crisp and small.
            val deflater = java.util.zip.Deflater(6)
            val z = java.util.zip.DeflaterOutputStream(bytes, deflater, 64 * 1024)
            val rows = 32
            val pixels = IntArray(bitmap.width * rows)
            val rgb = ByteArray(bitmap.width * rows * 3)
            var y = 0
            while (y < bitmap.height) {
                val n = min(rows, bitmap.height - y)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, n)
                var b = 0
                for (k in 0 until bitmap.width * n) {
                    val p = pixels[k]
                    rgb[b++] = (p shr 16).toByte()
                    rgb[b++] = (p shr 8).toByte()
                    rgb[b++] = p.toByte()
                }
                z.write(rgb, 0, b)
                y += n
            }
            z.finish()
            deflater.end()
        }
        val image = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(
            doc,
            java.io.ByteArrayInputStream(bytes.toByteArray()),
            if (photo) COSName.DCT_DECODE else COSName.FLATE_DECODE,
            bitmap.width,
            bitmap.height,
            8,
            com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE,
        )
        val page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(widthPt, heightPt))
        doc.addPage(page)
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { it.drawImage(image, 0f, 0f, widthPt, heightPt) }
    }

    /** The page as one picture, and whether it holds photos or PDF content (written as JPEG then). */
    internal suspend fun drawPage(
        session: NoteSession,
        info: NoteSession.PageInfo,
        page: com.atlvscw.slivernotes.proto.Page?,
        // The note widget (item 66) asks for its own width; exports leave it at 300 dots to the inch.
        width: Int? = null,
    ): Pair<Bitmap, Boolean> {
        val look = info.look
        val widthPx = width?.coerceIn(1, MAX_WIDTH) ?: min(MAX_WIDTH, max(1, (look.width * PX_PER_PT).roundToInt()))
        val scale = widthPx / look.width
        val heightPx = max(1, (look.height * scale).roundToInt())
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        var photo = false
        PagePainter.draw(canvas, look, scale)
        if (look.pdf != null) {
            session.pdfBitmapFresh(look, widthPx)?.let { pdf ->
                canvas.drawBitmap(pdf, null, RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), paint)
                pdf.recycle()
                photo = true
            }
        }
        // The page header, as on the page (issue #51 point 11), on pages with nothing else too.
        val number = session.pages.indexOfFirst { it.id == info.id } + 1
        if (number > 0 && session.pageSetup.header) {
            TypedText.drawHeader(canvas, scale, TypedText.On(look.width, look.height, session.pageSetup), number, session.typingLook())
        }
        if (page != null) {
            // Pictures sit under the ink (issue #40), each read just for this page, as sharp as
            // it is shown and no sharper than its file (item 61).
            for ((_, pic) in Pictures.of(page.itemsList)) {
                val fullW = pic.w / pic.cropW
                val fullH = pic.h / pic.cropH
                val longSide = (max(fullW, fullH) * scale).roundToInt().coerceIn(1, 8192)
                val b = decode(session, pic.asset, longSide) ?: continue
                Pictures.draw(canvas, pic, b, scale, paint)
                b.recycle()
                photo = true
            }
            // Typed text, over the pictures and under the ink, as on the page (item 69).
            TypedFonts.ready(page.itemsList) { session.fontFile(it) }
            TypedText.draw(canvas, page.itemsList, scale, TypedText.On(look.width, look.height, session.pageSetup))
            InkPages.drawThumbInk(session.inkKey, info.id, page, canvas, scale)
        }
        return bitmap to photo
    }

    private suspend fun decode(session: NoteSession, sha: String, longSide: Int): Bitmap? {
        val file = session.imageFile(sha) ?: return null
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val sw = info.size.width
                val sh = info.size.height
                val f = min(1f, longSide.toFloat() / max(sw, sh))
                if (f < 1f) decoder.setTargetSize(max(1, (sw * f).roundToInt()), max(1, (sh * f).roundToInt()))
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be drawn for the PDF", e)
            null
        }
    }

    /**
     * Save as and Share, Picture (item 60: one picture per page). Each page in [pageIds] (null:
     * all of them), in the note's order, is drawn exactly as for a PDF page (item 61) and written
     * into [dir]: PNG when it holds only handwriting (every pixel kept), JPEG (quality 92) when it
     * holds photos or PDF content. One page is named after the note ("Title.png"); several are
     * numbered in order ("Title 1.png", "Title 2.png"). Nothing hidden goes in (item 63): the
     * files are checked through [MetaStrip], so no EXIF, text chunks or dates. Each file is
     * written whole or not at all; a cancel or a failure deletes every file made so far.
     * Returns the files, or null when they could not be made.
     */
    suspend fun pictures(
        session: NoteSession,
        pageIds: Set<String>?,
        dir: File,
        progress: (Int, Int) -> Unit,
    ): List<Pair<File, String>>? {
        val pages = session.pages.filter { pageIds == null || it.id in pageIds }
        if (pages.isEmpty()) return null
        val made = ArrayList<Pair<File, String>>()
        try {
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                for ((i, info) in pages.withIndex()) {
                    coroutineContext.ensureActive()
                    progress(i + 1, pages.size)
                    val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id)
                    val drawn = drawPage(session, info, page)
                    val bytes = try {
                        val out = java.io.ByteArrayOutputStream(1 shl 20)
                        val stripped: ByteArray? = if (drawn.second) {
                            drawn.first.compress(Bitmap.CompressFormat.JPEG, 92, out)
                            MetaStrip.jpeg(out.toByteArray(), android.media.ExifInterface.ORIENTATION_NORMAL)
                        } else {
                            drawn.first.compress(Bitmap.CompressFormat.PNG, 100, out)
                            MetaStrip.png(out.toByteArray())
                        }
                        stripped ?: throw java.io.IOException("The picture did not check out")
                    } finally {
                        drawn.first.recycle()
                    }
                    val ext = if (drawn.second) "jpg" else "png"
                    val base = fileName(session.title, ext).removeSuffix(".$ext")
                    val name = if (pages.size == 1) "$base.$ext" else "$base ${i + 1}.$ext"
                    val file = File(dir, freeName(dir, name))
                    val part = File(file.path + ".part")
                    part.writeBytes(bytes)
                    if (!part.renameTo(file)) {
                        part.delete()
                        throw java.io.IOException("A picture could not be put in place")
                    }
                    made += file to if (drawn.second) "image/jpeg" else "image/png"
                }
            }
            return made
        } catch (e: kotlinx.coroutines.CancellationException) {
            for (f in made) f.first.delete()
            throw e
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Pictures could not be saved", e)
            for (f in made) f.first.delete()
            return null
        }
    }

    /**
     * [name], or "Name (1).ext", "Name (2).ext" when [dir] already has it (item 51: export name
     * clashes, such as two picked notes with the same title).
     */
    fun freeName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (File(dir, "$base ($n)$ext").exists()) n++
        return "$base ($n)$ext"
    }

    /** A file name from a note's title: the title, with characters a file name cannot hold taken out. */
    fun fileName(title: String, extension: String): String {
        val clean = title.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").trim().ifEmpty { "Note" }
        return "$clean.$extension"
    }
}
