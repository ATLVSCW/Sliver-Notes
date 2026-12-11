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

    /**
     * With "High quality" on (item 35): 600 dots to the inch, at most 8192 pixels wide, so a
     * letter page is 5100 pixels wide.
     */
    private const val PX_PER_PT_HIGH = 600f / 72f
    private const val MAX_WIDTH_HIGH = 8192

    /** Whether "High quality" is on: read once at the start of each export or bake. */
    private fun highQuality(context: android.content.Context): Boolean =
        com.atlvscw.slivernotes.storage.AppSettings(context.applicationContext).highQuality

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
        val high = highQuality(app)
        // "Original pictures" (item 36), read once for the whole file.
        val originals = com.atlvscw.slivernotes.storage.AppSettings(app).originalPictures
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
                        if (sha != null && page != null && page.itemsCount == 0 && look.tint == 0) {
                            // Nothing on it: the PDF's own page goes out as it is. A tinted page
                            // is drawn instead, so its tint goes out with it (item 587).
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
                            // Item 36: each picture is made ready on its own first, before the
                            // page's picture is in memory. If that fails the page goes out
                            // as it always has, as one picture.
                            val over = ArrayList<Laid>()
                            var laid = false
                            if (originals && page != null) {
                                try {
                                    for ((_, pic) in Pictures.of(page.itemsList)) {
                                        coroutineContext.ensureActive()
                                        sharpPicture(doc, session, pic, look.height)?.let { over += it }
                                    }
                                    laid = over.isNotEmpty()
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    Log.w("SliverNotes", "A page's pictures could not go in at full sharpness; the page goes out as one picture", e)
                                    over.clear()
                                }
                            }
                            val drawn = drawPage(session, info, page, high = high)
                            try {
                                if (laid && page != null) {
                                    try {
                                        covers(doc, session, info, page, drawn.first, over)
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        Log.w("SliverNotes", "The ink over a page's pictures could not be laid; the page goes out as one picture", e)
                                        over.clear()
                                    }
                                }
                                addPicturePage(doc, look.width, look.height, drawn.first, drawn.second, over)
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
     * Bake (the designer): the page [info] with only [page]'s items on it,
     * as a one-page PDF holding one picture of it, exactly as Save as PDF draws a page that has
     * something on it (300 dots to the inch, or 600 with "High quality" on; JPEG when it holds photos or PDF content, every
     * pixel kept otherwise). With "Original pictures" on, each baked picture is also laid over it
     * at its file's full sharpness, as in a saved PDF. Written whole into [target] or not at all. False when it could not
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
        val high = highQuality(app)
        // "Original pictures" (item 36) holds for bakes too.
        val originals = com.atlvscw.slivernotes.storage.AppSettings(app).originalPictures
        try {
            withContext(Dispatchers.IO) {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
                val doc = PDDocument()
                try {
                    // Under a name no page has, so the ink is drawn from [page]'s own items and
                    // not from the whole page's kept shapes.
                    val baking = info.copy(id = "bake-${System.nanoTime()}")
                    // Item 36, as in [pdf]: each baked picture at its file's full sharpness,
                    // made ready first. If that fails the page is baked as one picture.
                    val over = ArrayList<Laid>()
                    var laid = false
                    if (originals) {
                        try {
                            for ((_, pic) in Pictures.of(page.itemsList)) {
                                coroutineContext.ensureActive()
                                sharpPicture(doc, session, pic, info.look.height)?.let { over += it }
                            }
                            laid = over.isNotEmpty()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            Log.w("SliverNotes", "A baked page's pictures could not go in at full sharpness; it is baked as one picture", e)
                            over.clear()
                        }
                    }
                    val drawn = drawPage(session, baking, page, high = high)
                    try {
                        if (laid) {
                            try {
                                covers(doc, session, baking, page, drawn.first, over)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                Log.w("SliverNotes", "The ink over a baked page's pictures could not be laid; it is baked as one picture", e)
                                over.clear()
                            }
                        }
                        addPicturePage(doc, info.look.width, info.look.height, drawn.first, drawn.second, over)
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
    private fun addPicturePage(
        doc: PDDocument,
        widthPt: Float,
        heightPt: Float,
        bitmap: Bitmap,
        photo: Boolean,
        // Item 36: laid over the page's picture, in order. Empty everywhere else.
        over: List<Laid> = emptyList(),
    ) {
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
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use {
            it.drawImage(image, 0f, 0f, widthPt, heightPt)
            for (o in over) {
                it.saveGraphicsState()
                it.transform(com.tom_roush.pdfbox.util.Matrix(o.a, o.b, o.c, o.d, o.e, o.f))
                it.drawImage(o.image, 0f, 0f, 1f, 1f)
                it.restoreGraphicsState()
            }
        }
    }

    // ---- Original pictures (item 36) ----

    /**
     * A picture laid over a page's own picture in a PDF: [image] fills the unit square, and
     * [a] to [f] put that square on the page, in points from the page's bottom left.
     */
    private class Laid(
        val image: com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject,
        val a: Float,
        val b: Float,
        val c: Float,
        val d: Float,
        val e: Float,
        val f: Float,
    )

    /** Deflates rows of bytes as they come, for a picture kept exactly. */
    private class Packed {
        val bytes = java.io.ByteArrayOutputStream(1 shl 16)
        private val deflater = java.util.zip.Deflater(6)
        private val z = java.util.zip.DeflaterOutputStream(bytes, deflater, 64 * 1024)
        fun write(b: ByteArray, n: Int) = z.write(b, 0, n)
        /** For one that is not used after all. */
        fun drop() = deflater.end()
        fun done(): java.io.ByteArrayInputStream {
            z.finish()
            deflater.end()
            return java.io.ByteArrayInputStream(bytes.toByteArray())
        }
    }

    /** [image] with [mask] as how see-through it is, [w] by [h], one byte a pixel. */
    private fun seeThrough(
        doc: PDDocument,
        image: com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject,
        mask: Packed,
        w: Int,
        h: Int,
    ) {
        val soft = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(
            doc,
            mask.done(),
            COSName.FLATE_DECODE,
            w,
            h,
            8,
            com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray.INSTANCE,
        )
        image.cosObject.setItem(COSName.SMASK, soft)
    }

    /**
     * The picture [pic] as its own picture in the PDF, at its file's full sharpness (at most
     * 8192 pixels on its long side), placed and turned as on its page of height [pageH] points.
     * It is cut to its crop first, so nothing cropped away is in the file; outside a lasso crop's
     * shape it is see-through. The file is read and written anew, so nothing hidden in it goes
     * along (item 63). A photo is written as JPEG; a picture with see-through parts of its own
     * keeps every pixel. Null when the file cannot be read (the page's own picture leaves it out
     * too).
     */
    private suspend fun sharpPicture(doc: PDDocument, session: NoteSession, pic: Pic, pageH: Float): Laid? {
        if (pic.w <= 0f || pic.h <= 0f) return null
        val whole = decode(session, pic.asset, 8192) ?: return null
        var cut: Bitmap? = null
        try {
            val x0 = (pic.cropX * whole.width).roundToInt().coerceIn(0, whole.width - 1)
            val y0 = (pic.cropY * whole.height).roundToInt().coerceIn(0, whole.height - 1)
            val x1 = ((pic.cropX + pic.cropW) * whole.width).roundToInt().coerceIn(x0 + 1, whole.width)
            val y1 = ((pic.cropY + pic.cropH) * whole.height).roundToInt().coerceIn(y0 + 1, whole.height)
            val w = x1 - x0
            val h = y1 - y0
            val clip = pic.clip
            val ownAlpha = whole.hasAlpha()
            val bitmap = if (clip == null && w == whole.width && h == whole.height) {
                whole
            } else {
                val made = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                cut = made
                val canvas = Canvas(made)
                if (clip != null) {
                    val path = android.graphics.Path()
                    var k = 0
                    while (k + 1 < clip.size) {
                        val x = clip[k] * whole.width - x0
                        val y = clip[k + 1] * whole.height - y0
                        if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        k += 2
                    }
                    path.close()
                    canvas.clipPath(path)
                }
                canvas.drawBitmap(whole, -x0.toFloat(), -y0.toFloat(), null)
                made
            }
            val alpha = clip != null || ownAlpha
            val rows = max(1, min(h, (1 shl 20) / w))
            val pixels = IntArray(w * rows)
            val image = if (ownAlpha) {
                // Every pixel kept, and its own see-through parts with it.
                val color = Packed()
                val mask = Packed()
                val rgb = ByteArray(w * rows * 3)
                val gray = ByteArray(w * rows)
                var y = 0
                while (y < h) {
                    val n = min(rows, h - y)
                    bitmap.getPixels(pixels, 0, w, 0, y, w, n)
                    var b = 0
                    for (k in 0 until w * n) {
                        val p = pixels[k]
                        val seen = p ushr 24 != 0
                        val q = if (seen) p else 0
                        rgb[b++] = (q shr 16).toByte()
                        rgb[b++] = (q shr 8).toByte()
                        rgb[b++] = q.toByte()
                        gray[k] = (p ushr 24).toByte()
                    }
                    color.write(rgb, b)
                    mask.write(gray, w * n)
                    y += n
                }
                val made = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(
                    doc,
                    color.done(),
                    COSName.FLATE_DECODE,
                    w,
                    h,
                    8,
                    com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE,
                )
                seeThrough(doc, made, mask, w, h)
                made
            } else {
                val bytes = java.io.ByteArrayOutputStream(1 shl 20)
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, bytes)
                val made = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(
                    doc,
                    java.io.ByteArrayInputStream(bytes.toByteArray()),
                    COSName.DCT_DECODE,
                    w,
                    h,
                    8,
                    com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE,
                )
                if (alpha) {
                    // A lasso crop: see-through outside its shape.
                    val mask = Packed()
                    val gray = ByteArray(w * rows)
                    var y = 0
                    while (y < h) {
                        val n = min(rows, h - y)
                        bitmap.getPixels(pixels, 0, w, 0, y, w, n)
                        for (k in 0 until w * n) gray[k] = (pixels[k] ushr 24).toByte()
                        mask.write(gray, w * n)
                        y += n
                    }
                    seeThrough(doc, made, mask, w, h)
                }
                made
            }
            // The unit square onto the picture's box: turned clockwise about its middle, on a
            // page measured from its bottom left.
            val r = Math.toRadians(pic.rot.toDouble())
            val cos = kotlin.math.cos(r).toFloat()
            val sin = kotlin.math.sin(r).toFloat()
            return Laid(
                image,
                pic.w * cos,
                -pic.w * sin,
                pic.h * sin,
                pic.h * cos,
                pic.cx - (pic.w * cos + pic.h * sin) / 2f,
                pageH - pic.cy + (pic.w * sin - pic.h * cos) / 2f,
            )
        } finally {
            cut?.recycle()
            whole.recycle()
        }
    }

    /**
     * The typing and ink that lie over a page's pictures, added to [over] so they stay on top of
     * the pictures laid over the page. For each picture, the part of [flat] (the page as one
     * picture, everything on it) inside the picture's upright box is laid again, see-through
     * everywhere except where typing or ink is: there the page shows exactly as it was drawn,
     * the Highlighter's mix with the picture included. Nothing is added for a picture with no
     * typing or ink over it.
     */
    private suspend fun covers(
        doc: PDDocument,
        session: NoteSession,
        info: NoteSession.PageInfo,
        page: com.atlvscw.slivernotes.proto.Page,
        flat: Bitmap,
        over: MutableList<Laid>,
    ) {
        val marks = page.itemsList.any {
            it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.STROKE ||
                it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.TEXT
        }
        if (!marks) return
        val look = info.look
        val scale = flat.width / look.width
        val on = TypedText.On(look.width, look.height, session.pageSetup)
        val added = ArrayList<Laid>()
        for ((_, pic) in Pictures.of(page.itemsList)) {
            coroutineContext.ensureActive()
            val (ex, ey) = pic.halfExtents()
            val bx0 = kotlin.math.floor((pic.cx - ex) * scale).toInt().coerceIn(0, flat.width)
            val by0 = kotlin.math.floor((pic.cy - ey) * scale).toInt().coerceIn(0, flat.height)
            val bx1 = kotlin.math.ceil((pic.cx + ex) * scale).toInt().coerceIn(0, flat.width)
            val by1 = kotlin.math.ceil((pic.cy + ey) * scale).toInt().coerceIn(0, flat.height)
            val w = bx1 - bx0
            val h = by1 - by0
            if (w <= 0 || h <= 0) continue
            // The typing and ink are drawn in strips of at most about 16 million pixels, so a
            // whole page's box fits in memory; each strip is read a few rows at a time.
            val rows = max(1, min(h, (1 shl 24) / w))
            val few = max(1, min(rows, (1 shl 20) / w))
            val strip = Bitmap.createBitmap(w, rows, Bitmap.Config.ARGB_8888)
            val color = Packed()
            val mask = Packed()
            var used = false
            try {
                val canvas = Canvas(strip)
                val marked = IntArray(w * few)
                val pixels = IntArray(w * few)
                val rgb = ByteArray(w * few * 3)
                val gray = ByteArray(w * few)
                val solid: Byte = -1
                val clear: Byte = 0
                var any = false
                var y = 0
                while (y < h) {
                    coroutineContext.ensureActive()
                    val n = min(rows, h - y)
                    strip.eraseColor(0)
                    val save = canvas.save()
                    canvas.translate(-bx0.toFloat(), -(by0 + y).toFloat())
                    TypedText.draw(canvas, page.itemsList, scale, on)
                    InkPages.drawThumbInk(session.inkKey, info.id, page, canvas, scale)
                    canvas.restoreToCount(save)
                    var t = 0
                    while (t < n) {
                        val m = min(few, n - t)
                        strip.getPixels(marked, 0, w, 0, t, w, m)
                        flat.getPixels(pixels, 0, w, bx0, by0 + y + t, w, m)
                        var b = 0
                        for (k in 0 until w * m) {
                            val inked = marked[k] ushr 24 != 0
                            val p = if (inked) pixels[k] else 0
                            rgb[b++] = (p shr 16).toByte()
                            rgb[b++] = (p shr 8).toByte()
                            rgb[b++] = p.toByte()
                            gray[k] = if (inked) solid else clear
                            if (inked) any = true
                        }
                        color.write(rgb, b)
                        mask.write(gray, w * m)
                        t += m
                    }
                    y += n
                }
                if (!any) continue
                used = true
                val image = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(
                    doc,
                    color.done(),
                    COSName.FLATE_DECODE,
                    w,
                    h,
                    8,
                    com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE,
                )
                seeThrough(doc, image, mask, w, h)
                added += Laid(image, w / scale, 0f, 0f, h / scale, bx0 / scale, look.height - by1 / scale)
            } finally {
                strip.recycle()
                if (!used) {
                    color.drop()
                    mask.drop()
                }
            }
        }
        over += added
    }

    /** The page as one picture, and whether it holds photos or PDF content (written as JPEG then). */
    internal suspend fun drawPage(
        session: NoteSession,
        info: NoteSession.PageInfo,
        page: com.atlvscw.slivernotes.proto.Page?,
        // The note widget (item 66) asks for its own width; exports leave it at 300 dots to the inch.
        width: Int? = null,
        // Exports and bakes with "High quality" on (item 35): 600 dots to the inch.
        high: Boolean = false,
    ): Pair<Bitmap, Boolean> {
        val look = info.look
        val widthPx = width?.coerceIn(1, MAX_WIDTH)
            ?: if (high) {
                min(MAX_WIDTH_HIGH, max(1, (look.width * PX_PER_PT_HIGH).roundToInt()))
            } else {
                min(MAX_WIDTH, max(1, (look.width * PX_PER_PT).roundToInt()))
            }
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
        // The page's tint: over the page and its PDF, under its pictures.
        PagePainter.tint(canvas, look, scale)
        // The page header, as on the page, on pages with nothing else too.
        val number = session.pages.indexOfFirst { it.id == info.id } + 1
        if (number > 0 && session.pageSetup.header) {
            TypedText.drawHeader(canvas, scale, TypedText.On(look.width, look.height, session.pageSetup), number, session.typingLook())
        }
        if (page != null) {
            // Pictures sit under the ink, each read just for this page, as sharp as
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
     * all of them), in the note's order, is drawn exactly as for a PDF page (item 61), at 600 dots
     * to the inch with "High quality" on, and written
     * into [dir]: PNG when it holds only handwriting (every pixel kept), JPEG (quality 92) when it
     * holds photos or PDF content. One page is named after the note ("Title.png"); several are
     * numbered in order ("Title 1.png", "Title 2.png"). Nothing hidden goes in (item 63): the
     * files are checked through [MetaStrip], so no EXIF, text chunks or dates. Each file is
     * written whole or not at all; a cancel or a failure deletes every file made so far.
     * Returns the files, or null when they could not be made.
     */
    suspend fun pictures(
        context: android.content.Context,
        session: NoteSession,
        pageIds: Set<String>?,
        dir: File,
        progress: (Int, Int) -> Unit,
    ): List<Pair<File, String>>? {
        val pages = session.pages.filter { pageIds == null || it.id in pageIds }
        if (pages.isEmpty()) return null
        val made = ArrayList<Pair<File, String>>()
        val high = highQuality(context)
        try {
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                for ((i, info) in pages.withIndex()) {
                    coroutineContext.ensureActive()
                    progress(i + 1, pages.size)
                    val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id)
                    val drawn = drawPage(session, info, page, high = high)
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
