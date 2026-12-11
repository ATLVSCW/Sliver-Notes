package com.atlvscw.slivernotes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import android.util.LruCache
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PagePainter
import com.atlvscw.slivernotes.note.Pictures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The page panel's thumbnails (item 88; the designer: every page's thumbnail shows its page,
 * however fast the panel is scrolled, and stays). Each thumbnail is one small finished picture
 * of its page (the page, its PDF, its pictures, its ink), drawn once off the main thread and
 * kept here, so it does not depend on what the pages on the screen have in memory (Build 156:
 * pictures went missing in the panel when the big pictures were let go). About 48 MB at most,
 * some hundreds of thumbnails; the ones used longest ago go first and are drawn again when seen.
 */
object PageThumbs {
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** One thumbnail is drawn at a time, so a fast scroll never fills memory. */
    private val one = Mutex()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun key(note: String, pageId: String, widthPx: Int) = "$note/$pageId/$widthPx"

    /** The page's change count ([InkPages.version]) each kept thumbnail was drawn at. */
    private val drawnAt = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** True when the kept thumbnail shows the page as it is at change count [version]. */
    fun upToDate(session: NoteSession, pageId: String, widthPx: Int, version: Int): Boolean {
        val k = key(session.inkKey, pageId, widthPx)
        return cache.get(k) != null && drawnAt[k] == version
    }

    fun cached(session: NoteSession, pageId: String, widthPx: Int): Bitmap? = cache.get(key(session.inkKey, pageId, widthPx))

    /** Leaving a note: its thumbnails go. */
    fun closed(note: String) {
        for (k in cache.snapshot().keys) if (k.startsWith("$note/")) cache.remove(k)
        drawnAt.keys.removeIf { it.startsWith("$note/") }
    }

    /**
     * Draws the page's thumbnail [widthPx] wide and keeps it. With [fresh] false a kept one is
     * returned as it is. Null when the page cannot be read.
     */
    suspend fun render(session: NoteSession, page: NoteSession.PageInfo, widthPx: Int, fresh: Boolean, version: Int = 0): Bitmap? {
        val k = key(session.inkKey, page.id, widthPx)
        if (!fresh) cache.get(k)?.let { return it }
        return one.withLock {
            if (!fresh) cache.get(k)?.let { return@withLock it }
            try {
                draw(session, page, widthPx)?.also {
                    cache.put(k, it)
                    drawnAt[k] = version
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("SliverNotes", "A page thumbnail could not be drawn", e)
                null
            }
        }
    }

    private suspend fun draw(session: NoteSession, info: NoteSession.PageInfo, widthPx: Int): Bitmap? {
        val look = info.look
        val scale = widthPx / look.width
        val heightPx = max(1, (look.height * scale).roundToInt())
        // The page as it is now: from the pages near the screen, else read from the note.
        val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id)
        val pdf = if (look.pdf != null) session.pdfBitmap(look, widthPx) else null
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        withContext(Dispatchers.Default) {
            PagePainter.draw(canvas, look, scale)
            if (pdf != null) canvas.drawBitmap(pdf, null, RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), paint)
            // The page's tint: over the page and its PDF, under its pictures.
            PagePainter.tint(canvas, look, scale)
        }
        if (page == null) return bitmap
        // Pictures sit under the ink. Each is read small, just for this drawing,
        // unless its big copy is already in memory.
        for ((_, pic) in Pictures.of(page.itemsList)) {
            // The big copy is used only when it can be drawn into a plain picture.
            val big = Pictures.cached(pic.asset)?.takeIf { it.config != Bitmap.Config.HARDWARE && !it.isRecycled }
            val small = big ?: decodeSmall(session, pic.asset, widthPx * 2) ?: continue
            withContext(Dispatchers.Default) { Pictures.draw(canvas, pic, small, scale, paint) }
            if (big == null) small.recycle()
        }
        // Typed text, over the pictures and under the ink, as on the page (item 69).
        com.atlvscw.slivernotes.note.TypedFonts.ready(page.itemsList) { session.fontFile(it) }
        withContext(Dispatchers.Default) {
            com.atlvscw.slivernotes.note.TypedText.draw(
                canvas, page.itemsList, scale,
                com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, session.pageSetup),
            )
            // The page header, as on the page.
            val number = session.pages.indexOfFirst { it.id == info.id } + 1
            if (number > 0) {
                com.atlvscw.slivernotes.note.TypedText.drawHeader(
                    canvas, scale,
                    com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, session.pageSetup),
                    number, session.typingLook(),
                )
            }
        }
        InkPages.drawThumbInk(session.inkKey, info.id, page, canvas, scale)
        // Tape, over the ink, hidden or revealed as on the page (item 100; the designer). Only
        // here in the page panel: exports, shared pictures and PDFs never draw tape.
        withContext(Dispatchers.Default) {
            val u = com.atlvscw.slivernotes.note.InkShapes.ptPerDp * scale
            for (item in page.itemsList) {
                if (item.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.TAPE) TapeLook.draw(canvas, item.tape, scale, u)
            }
        }
        // Sticky notes, as their closed bars, over the ink as on the page (the designer).
        StickyThumb.draw(canvas, page.itemsList, scale, com.atlvscw.slivernotes.note.InkShapes.ptPerDp)
        return bitmap
    }

    private suspend fun decodeSmall(session: NoteSession, sha: String, longSide: Int): Bitmap? {
        val file = session.imageFile(sha) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val sw = info.size.width
                    val sh = info.size.height
                    val f = min(1f, longSide.toFloat() / max(sw, sh))
                    if (f < 1f) decoder.setTargetSize(max(1, (sw * f).roundToInt()), max(1, (sh * f).roundToInt()))
                }
            } catch (e: Exception) {
                Log.w("SliverNotes", "A picture could not be drawn in a thumbnail", e)
                null
            }
        }
    }
}
