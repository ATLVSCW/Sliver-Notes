package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.PageLook
import com.atlvscw.slivernotes.note.Pic
import com.atlvscw.slivernotes.note.PictureClipboard
import com.atlvscw.slivernotes.note.PictureExport
import com.atlvscw.slivernotes.note.Pictures
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.proto.Item
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val PicViolet = Color(0xFF7319FF)

/** How long a locked picture is pressed before its menu shows (the designer: a little longer than usual). */
private const val LOCKED_PRESS_MS = 800L

/** How near level or upright a turn catches and holds (the designer, like Straighten lines). */
private const val CATCH_DEGREES = 4f
private val MenuFill = Color(0xFF2C2D36)
private val MenuWords = Color(0xFFEDEDF3)
private val MenuDim = Color(0xFF8D8E99)

/** A picture carried over the pages; see [PictureEdit.floating]. */
class FloatingPic(val itemId: Long, val pic: Pic, val scale: Float, val x: Float, val y: Float)

/** The selected picture: its page, its item and how it sits now. */
class PicSelection(val pageId: String, val itemId: Long, val pic: Pic)

/** The long-press menu of a picture (items 94.11, 98): its page, item and where it was pressed, in points. */
class PicHold(val pageId: String, val itemId: Long, val locked: Boolean)

/**
 * Pictures on the note's pages (items 2, 94 to 98; the designer: pictures sit under all ink).
 * One picture at a time is selected; it shows its frame, handles, rotate
 * knob and menu, and floats above everything while it is selected. Each finished move, resize,
 * turn, crop, lock, unlock and delete is saved at once and is one Undo step.
 */
class PictureEdit(val session: NoteSession) {
    var selected by mutableStateOf<PicSelection?>(null)

    /** The note's sticky notes (item 6; the designer), carried here so they reach every page. */
    val stickies = StickyEdit(session).also { it.host = this }

    /** The note's voice recordings and audio files (items 101, 102; the designer). */
    val audio = AudioEdit(session)

    /** The note's tape (item 100; the designer). */
    val tape = TapeEdit(session)

    /** Crop (item 96): the crop box in the picture's own measures, from its middle (left, top, right, bottom). */
    var crop by mutableStateOf<FloatArray?>(null)

    /**
     * Lasso crop (item 97): on while waiting for the shape to be drawn around the part to keep;
     * [lassoPts] is the shape as it is drawn, in page points.
     */
    var lassoCrop by mutableStateOf(false)
    var lassoPts by mutableStateOf<List<Offset>>(emptyList())

    /** The picture menu's 3-dot list (Lock, Fit to page width). */
    var more by mutableStateOf(false)

    var hold by mutableStateOf<PicHold?>(null)

    /** The time of the last touch that landed on the selected picture, its handles or a menu. */
    internal var touchedAt = -1L

    /** Where a picture menu is on the screen, so a touch on it is not a tap off the picture. */
    internal var menuBox = androidx.compose.ui.geometry.Rect.Zero
    internal var holdBox = androidx.compose.ui.geometry.Rect.Zero

    /** The pages list's place on the screen, set by the pages; a dragged picture is measured against it. */
    internal var listCoords: androidx.compose.ui.layout.LayoutCoordinates? = null

    /**
     * Set by the pages: the page under the point [at] in the pages list (its own pixels), the
     * nearest one when [at] is in a gap; null if none is on the screen. Either scroll direction
     * (item 93).
     */
    internal var pageAt: ((at: Offset) -> PageSpot?)? = null

    /**
     * A picture dragged to the top (-1) or bottom (1) edge of the screen scrolls the pages that
     * way (the designer), faster the longer it is held there; 0 when it is not.
     */
    var edgeDir by androidx.compose.runtime.mutableIntStateOf(0)

    /**
     * The picture being carried by its body: drawn above all the pages, its middle at ([x], [y])
     * in the pages list's own pixels, [scale] pixels to the point. Its own page may scroll far
     * away meanwhile.
     */
    var floating by mutableStateOf<FloatingPic?>(null)

    /** Set by the pages: the zoom now, so the picture menus can sit over the zoomed pages at full size. */
    var zoomNow: () -> Float = { 1f }

    /** Set by the pages: the page in the middle of the screen and the middle's height on it, in points. */
    var middle: (() -> Pair<String, Float>?)? = null

    private fun items(pageId: String): List<Item>? = InkPages.page(session.inkKey, pageId)?.itemsList

    fun select(pageId: String, item: Item) {
        // A crop under way on another picture is kept first (tap off).
        keepCrop()
        hold = null
        more = false
        crop = null
        endLassoCrop()
        selected = PicSelection(pageId, item.id, Pic.of(item.image))
    }

    /**
     * Tap off the picture: it is placed (it was saved with each change already, item 94.5). In
     * crop mode the crop is kept first (the designer: no Reset, Cancel or Done).
     */
    fun place() {
        keepCrop()
        selected = null
        crop = null
        more = false
        endLassoCrop()
    }

    /** Lasso crop from the picture menu: "Draw around the part to keep" (the lasso test page). */
    fun startLassoCrop() {
        crop = null
        more = false
        lassoPts = emptyList()
        lassoCrop = true
        message("Draw around the part to keep")
    }

    fun endLassoCrop() {
        lassoCrop = false
        lassoPts = emptyList()
    }

    /**
     * The shape [pts] (page points) was drawn around the part to keep: it becomes the picture's
     * lasso crop at once, with no Done (as Crop), one Undo step. The picture file is
     * never changed; Undo brings the picture back as it was.
     */
    fun keepLassoCrop(pts: List<Offset>) {
        val s = selected ?: return
        endLassoCrop()
        if (pts.size < 3) return
        val pic = s.pic
        val fullW = pic.w / pic.cropW
        val fullH = pic.h / pic.cropH
        val fl = -pic.w / 2f - pic.cropX * fullW
        val ft = -pic.h / 2f - pic.cropY * fullH
        val clip = ArrayList<Float>(pts.size * 2)
        for (p in pts) {
            val (lx, ly) = pic.toLocal(p.x, p.y)
            clip.add((lx - fl) / fullW)
            clip.add((ly - ft) / fullH)
        }
        // Lasso crop only cuts (the designer): with a shape already there, only what is inside
        // both stays. Nothing left inside both: nothing changes. Undo brings back what was cut.
        val old = pic.clip
        val cut = if (old == null) clip else com.atlvscw.slivernotes.note.ClipCut.intersect(old, clip) ?: return
        val kept = pic.copy(clip = cut)
        write(s.pageId, s.itemId, kept, toTop = false)
        selected = PicSelection(s.pageId, s.itemId, kept)
    }

    /** Keeps the crop box as the picture's crop; one Undo step. */
    private fun keepCrop() {
        val s = selected ?: return
        val c = crop ?: return
        crop = null
        val look = session.pages.firstOrNull { it.id == s.pageId }?.look ?: return
        val kept = croppedPic(s.pic, c).inside(look.width, look.height)
        if (kept == s.pic) return
        write(s.pageId, s.itemId, kept, toTop = false)
        selected = PicSelection(s.pageId, s.itemId, kept)
    }

    fun clear() {
        crop = null
        endLassoCrop()
        place()
        hold = null
        // Undo and Redo set the stickies down too (the designer).
        stickies.clear()
        audio.clear()
    }

    /**
     * Saves [pic] in place of the item [itemId] on [pageId] and records one Undo step. [toTop]
     * puts it above the page's other pictures (the designer: the one placed last is on top).
     */
    fun write(pageId: String, itemId: Long, pic: Pic, toTop: Boolean) {
        val list = items(pageId) ?: return
        val at = list.indexOfFirst { it.id == itemId }
        if (at < 0) return
        val old = list[at]
        val new = old.toBuilder().setImage(pic.toImage()).build()
        val out = ArrayList(list)
        out.removeAt(at)
        val to = if (toTop) out.size else at
        out.add(to, new)
        InkPages.setPictures(session, pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(pageId, listOf(Placed(at, old)), listOf(Placed(to, new)))))
    }

    /** Moves the picture to another page (item 94.4), on top of that page's pictures. One Undo step. */
    fun moveToPage(fromPageId: String, toPageId: String, itemId: Long, pic: Pic) {
        val from = items(fromPageId) ?: return
        val to = items(toPageId) ?: return
        val at = from.indexOfFirst { it.id == itemId }
        if (at < 0) return
        val old = from[at]
        val new = old.toBuilder().setImage(pic.toImage()).build()
        val left = ArrayList(from).apply { removeAt(at) }
        val now = ArrayList(to).apply { add(new) }
        InkPages.setPictures(session, fromPageId, left)
        InkPages.setPictures(session, toPageId, now)
        InkHistory.of(session).record(
            listOf(
                PageDelta(fromPageId, listOf(Placed(at, old)), emptyList()),
                PageDelta(toPageId, emptyList(), listOf(Placed(now.lastIndex, new))),
            ),
        )
    }

    /** Puts new pictures on a page, each its own item, on top of its pictures. One Undo step. */
    fun insert(pageId: String, pics: List<Pic>): Item? {
        val list = items(pageId) ?: return null
        val out = ArrayList(list)
        val added = ArrayList<Placed>()
        for (pic in pics) {
            val item = Item.newBuilder().setId(newId()).setImage(pic.toImage()).build()
            out.add(item)
            added += Placed(out.lastIndex, item)
        }
        if (added.isEmpty()) return null
        InkPages.setPictures(session, pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(pageId, emptyList(), added)))
        return added.last().item
    }

    fun delete() {
        val s = selected ?: return
        val list = items(s.pageId) ?: return
        val at = list.indexOfFirst { it.id == s.itemId }
        if (at < 0) return
        val old = list[at]
        InkPages.setPictures(session, s.pageId, ArrayList(list).apply { removeAt(at) })
        InkHistory.of(session).record(listOf(PageDelta(s.pageId, listOf(Placed(at, old)), emptyList())))
        place()
    }

    fun setLocked(pageId: String, itemId: Long, locked: Boolean) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        write(pageId, itemId, pic.copy(locked = locked), toTop = false)
        if (locked) place()
        hold = null
    }

    /**
     * Fit to page width, as on the lasso test page: level again, as wide as the page less
     * [marginPt] on each side, centered across, still fully inside the page, on top.
     */
    fun fitWidth(look: PageLook, marginPt: Float) {
        val s = selected ?: return
        val w = look.width - marginPt * 2f
        val pic = s.pic.copy(rot = 0f, w = w, h = s.pic.h * w / s.pic.w, cx = look.width / 2f).inside(look.width, look.height)
        write(s.pageId, s.itemId, pic, toTop = true)
        selected = PicSelection(s.pageId, s.itemId, pic)
        more = false
    }

    /** Set by the note screen: where Copy, Cut and Paste run, and how their short messages show. */
    var scope: kotlinx.coroutines.CoroutineScope? = null
    var message: (String) -> Unit = {}

    /**
     * Copy (items 95, 98; the lasso test page): the picture as it sits now, crop and all, goes
     * on the picture clipboard, and "Copied" shows. The clipboard lasts while the app is open
     * and pastes into this note or any other.
     */
    fun copy(pageId: String, itemId: Long) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        hold = null
        scope?.launch {
            if (takeToClipboard(pic)) message("Copied")
        }
    }

    /** Cut (item 95): Copy, then the picture is taken off its page. One Undo step. */
    fun cut(pageId: String, itemId: Long) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        scope?.launch {
            if (!takeToClipboard(pic)) return@launch
            val list = items(pageId) ?: return@launch
            val at = list.indexOfFirst { it.id == itemId }
            if (at < 0) return@launch
            val old = list[at]
            InkPages.setPictures(session, pageId, ArrayList(list).apply { removeAt(at) })
            InkHistory.of(session).record(listOf(PageDelta(pageId, listOf(Placed(at, old)), emptyList())))
            if (selected?.itemId == itemId) place()
        }
    }

    /**
     * Save image (item 98): the full original picture, uncropped, into the tablet's
     * Pictures folder, in "Sliver Notes", so it shows in the gallery app.
     */
    fun saveImage(context: android.content.Context, pageId: String, itemId: Long) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        hold = null
        scope?.launch {
            if (PictureExport.saveImage(context, session, pic.asset)) message("Saved to Pictures/Sliver Notes")
            else message("This picture could not be saved.")
        }
    }

    /**
     * Save as sticker (the designer): the picture as it shows, its crop and lasso shape with the
     * cut-away parts see-through, goes into the stickers (and the Sliver Stickers folder) as a
     * PNG. Upright: the picture's turn on the page is not kept. Works the same for a placed sticker.
     */
    fun saveAsSticker(context: android.content.Context, pageId: String, itemId: Long) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        hold = null
        val app = context.applicationContext
        scope?.launch {
            val file = session.imageFile(pic.asset)
            val png = if (file == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val src = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
                        val sw = info.size.width
                        val sh = info.size.height
                        val k = kotlin.math.min(1f, 2048f / kotlin.math.max(sw, sh))
                        if (k < 1f) decoder.setTargetSize(kotlin.math.max(1, (sw * k).toInt()), kotlin.math.max(1, (sh * k).toInt()))
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    val bw = src.width.toFloat()
                    val bh = src.height.toFloat()
                    val ow = kotlin.math.max(1, kotlin.math.round(bw * pic.cropW).toInt())
                    val oh = kotlin.math.max(1, kotlin.math.round(bh * pic.cropH).toInt())
                    val out = android.graphics.Bitmap.createBitmap(ow, oh, android.graphics.Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(out)
                    c.translate(-pic.cropX * bw, -pic.cropY * bh)
                    pic.clip?.let { pts ->
                        val path = android.graphics.Path()
                        var k = 0
                        while (k + 1 < pts.size) {
                            val x = pts[k] * bw
                            val y = pts[k + 1] * bh
                            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            k += 2
                        }
                        path.close()
                        c.clipPath(path)
                    }
                    c.drawBitmap(src, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                    src.recycle()
                    val dir = java.io.File(app.cacheDir, "sticker_save")
                    dir.mkdirs()
                    dir.listFiles()?.forEach { it.delete() }
                    val f = java.io.File(dir, "Sticker.png")
                    f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    out.recycle()
                    f
                } catch (e: Exception) {
                    android.util.Log.w("SliverNotes", "A sticker could not be saved", e)
                    null
                }
            }
            val failed = if (png == null) 1 else com.atlvscw.slivernotes.storage.StickerStore.add(app, listOf(android.net.Uri.fromFile(png)))
            message(if (failed == 0) "Saved as sticker" else "This picture could not be saved as a sticker.")
        }
    }

    /** Share (item 98): the full original picture, uncropped, to Android's share sheet. */
    fun share(context: android.content.Context, pageId: String, itemId: Long) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        hold = null
        scope?.launch {
            if (!PictureExport.share(context, session, pic.asset)) message("This picture could not be shared.")
        }
    }

    private suspend fun takeToClipboard(pic: Pic): Boolean {
        val file = session.clipboardPicture(pic.asset)
        if (file == null) {
            message("This picture could not be copied.")
            return false
        }
        PictureClipboard.clip = PictureClipboard.Clip(pic, file)
        PictureClipboard.copiedAt = System.currentTimeMillis()
        PictureClipboard.bubbleReady = true
        return true
    }

    /**
     * Paste from the + menu (the designer): "Tap where it goes" shows, and
     * the next tap on any page, finger or pen, puts the picture there ([pasteAt]). While waiting
     * nothing draws or erases (the note screen turns the tools off), and Back stops waiting.
     */
    var pasteArmed by mutableStateOf(false)

    /** The small Paste bubble from a long-press on an empty spot, in page points. */
    var bubble by mutableStateOf<PasteSpot?>(null)

    /**
     * Handwriting copied with the lasso, pasted with its middle at a spot (the designer): set by
     * the note screen. The Paste bubble uses it when that is the newest copy.
     */
    var pasteStrokes: ((pageId: String, x: Float, y: Float) -> Unit)? = null

    /** Whether the newest Sliver copy is handwriting from the lasso, not a picture. */
    fun strokesNewest(): Boolean = com.atlvscw.slivernotes.note.StrokeClipboard.strokes != null &&
        com.atlvscw.slivernotes.note.StrokeClipboard.copiedAt > PictureClipboard.copiedAt

    /**
     * Whether the long-press Paste bubble is offered: a Sliver picture copy not pasted yet (the designer),
     * or handwriting copied with the lasso when that is newer and has not been pasted
     * by a long-press yet (the designer: once per copy, until something else is copied).
     */
    fun bubbleReady(): Boolean = (strokesNewest() && pasteStrokes != null &&
        !com.atlvscw.slivernotes.note.StrokeClipboard.bubbleUsed) ||
        (PictureClipboard.clip != null && PictureClipboard.bubbleReady && !strokesNewest())

    /** Whether there is anything to paste: a Sliver copy, or a picture on Android's clipboard. */
    fun hasPaste(context: android.content.Context): Boolean {
        if (PictureClipboard.clip != null) return true
        val board = context.getSystemService(android.content.ClipboardManager::class.java) ?: return false
        return board.primaryClipDescription?.hasMimeType("image/*") == true
    }

    /** The + menu's Paste: waits for the tap that says where. */
    fun armPaste(context: android.content.Context) {
        hold = null
        bubble = null
        if (session.readOnly) return
        if (!hasPaste(context)) {
            message("Nothing copied yet")
            return
        }
        place()
        // "Tap where it goes" stays under the toolbar near the + button while this waits (the designer).
        pasteArmed = true
    }

    /**
     * Paste at a spot: whatever was copied last goes on [pageId], centered at
     * ([x], [y]) in page points, still fully inside the page, unlocked, on top of the page's
     * pictures, and selected. A picture on Android's clipboard newer than the Sliver copy goes in
     * exactly as its file is, about a third of the page's size; a Sliver copy keeps its size,
     * turn and crop. The Paste bubble ([sliverOnly]) always pastes the Sliver copy. Any paste
     * ends the bubble until the next Copy or Cut (the designer). One Undo step.
     */
    fun pasteAt(context: android.content.Context, pageId: String, x: Float, y: Float, sliverOnly: Boolean = false) {
        pasteArmed = false
        bubble = null
        hold = null
        if (session.readOnly) return
        val app = context.applicationContext
        scope?.launch {
            val board = app.getSystemService(android.content.ClipboardManager::class.java)
            val desc = board?.primaryClipDescription
            val sliver = PictureClipboard.clip
            val fromAndroid = !sliverOnly && desc != null && desc.hasMimeType("image/*") && (sliver == null || desc.timestamp > PictureClipboard.copiedAt)
            PictureClipboard.bubbleReady = false
            val look = session.pages.firstOrNull { it.id == pageId }?.look
            if (look == null || InkPages.load(session, pageId) == null) {
                message("This page could not be read.")
                return@launch
            }
            val pic: Pic
            if (fromAndroid) {
                val uri = board?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                val prepared = uri?.let { Pictures.prepare(app, it) }
                if (prepared == null || !session.addImage(prepared)) {
                    message("This picture could not be pasted.")
                    return@launch
                }
                launch { Pictures.load(session, prepared.sha) }
                pic = Pictures.placed(prepared, look.width, look.height)
            } else {
                if (sliver == null) {
                    message("Nothing copied yet")
                    return@launch
                }
                if (!session.addImage(sliver.file)) {
                    message("This picture could not be pasted.")
                    return@launch
                }
                launch { Pictures.load(session, sliver.pic.asset) }
                pic = sliver.pic
            }
            val put = pic.copy(cx = x, cy = y, locked = false).inside(look.width, look.height)
            val item = insert(pageId, listOf(put)) ?: return@launch
            select(pageId, item)
        }
    }

    /**
     * Clipboard in a locked picture's long-press menu (the designer): the picture goes
     * on Android's own clipboard, to paste into other apps. It opens nothing.
     */
    fun toAndroidClipboard(context: android.content.Context, pageId: String, itemId: Long) {
        val pic = items(pageId)?.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        hold = null
        scope?.launch {
            if (!PictureExport.toClipboard(context, session, pic.asset)) message("This picture could not be copied.")
        }
    }

    /**
     * Paste in a picture's own long-press menu (the designer): always an exact copy of that
     * picture, whatever is on the clipboard, 16 points down and right while that spot has it. One Undo step.
     */
    fun duplicate(pageId: String, itemId: Long) {
        hold = null
        if (session.readOnly) return
        val list = items(pageId) ?: return
        val pic = list.firstOrNull { it.id == itemId }?.let { Pic.of(it.image) } ?: return
        val look = session.pages.firstOrNull { it.id == pageId }?.look ?: return
        placeCopy(pageId, list, pic, look)
    }

    /** Puts [source] on the page unlocked, 16 points down and right while that spot has the same picture; selects it. */
    private fun placeCopy(pageId: String, items: List<Item>, source: Pic, look: PageLook) {
        val there = Pictures.of(items).map { it.second }
        var pic = source.copy(locked = false).inside(look.width, look.height)
        var tries = 0
        while (tries < 40 && there.any { it.asset == pic.asset && abs(it.cx - pic.cx) < 0.5f && abs(it.cy - pic.cy) < 0.5f }) {
            pic = pic.copy(cx = pic.cx + 16f, cy = pic.cy + 16f).inside(look.width, look.height)
            tries++
        }
        val item = insert(pageId, listOf(pic)) ?: return
        select(pageId, item)
    }

    private fun newId(): Long {
        var id = 0L
        while (id == 0L) id = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        return id
    }
}

/**
 * Draws a page's placed pictures, bottom to top, leaving out the selected one (it is drawn above
 * everything while selected). Pictures not ready yet are skipped; [Pictures.ready] brings them in.
 */
fun drawPagePictures(canvas: android.graphics.Canvas, items: List<Item>, scale: Float, skip: Long?) {
    for ((item, pic) in Pictures.of(items)) {
        if (item.id == skip) continue
        val bitmap = Pictures.cached(pic.asset) ?: continue
        Pictures.draw(canvas, pic, bitmap, scale, PicPaint)
    }
}

private val PicPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

/** How long another app's pointer is held, at most, before the Paste bubble comes up. */
private const val POINTER_PRESS_MS = 400L

/** Where the Paste bubble sits: the page and the long-pressed spot in page points. */
class PasteSpot(val pageId: String, val x: Float, val y: Float)

/** What a touch on the selected picture took hold of. */
private enum class Grab { Body, Knob, Corner, Side, CropBody, CropCorner, CropSide }

/**
 * Taps and long-presses on a page's pictures (items 80, 94.11, 95, 98). A finger, or the pen
 * with no drawing tool on, selects an unlocked picture with a tap; a long-press opens its menu
 * (Lock, or for a locked picture the lock symbol and Unlock). A touch that moves is left to
 * scrolling. [canTouch] says whether this touch may (not with Finger drawing on, not with the
 * pen while a drawing tool is on, not in read mode).
 */
fun Modifier.pictureTaps(edit: PictureEdit, pageId: String, scale: () -> Float, canTouch: (PointerType) -> Boolean): Modifier =
    pointerInput(edit, pageId) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // While Paste waits for its tap, the tap is [pasteTaps]'s.
            if (edit.pasteArmed) return@awaitEachGesture
            if (down.isConsumed || !canTouch(down.type)) return@awaitEachGesture
            val items = InkPages.page(edit.session.inkKey, pageId)?.itemsList ?: return@awaitEachGesture
            val s = scale()
            val x = down.position.x / s
            val y = down.position.y / s
            val hit = Pictures.of(items).lastOrNull { it.second.contains(x, y) } ?: return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            var moved = false
            var lifted = false
            // A locked picture's menu waits a little longer (the designer).
            val wait = if (hit.second.locked) LOCKED_PRESS_MS else viewConfiguration.longPressTimeoutMillis
            withTimeoutOrNull(wait) {
                while (true) {
                    val event = awaitPointerEvent()
                    val c = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) {
                        moved = true
                        break
                    }
                    if (!c.pressed) {
                        lifted = true
                        if (!hit.second.locked) c.consume()
                        break
                    }
                }
            }
            if (moved) return@awaitEachGesture
            if (lifted) {
                if (!hit.second.locked) edit.select(pageId, hit.first)
                return@awaitEachGesture
            }
            // A long-press: an unlocked picture is selected and shows its menu (item 80.3); a
            // locked one shows the lock symbol and its menu. The rest of the touch is used up.
            edit.touchedAt = down.uptimeMillis
            if (hit.second.locked) {
                edit.place()
                edit.hold = PicHold(pageId, hit.first.id, true)
            } else {
                edit.select(pageId, hit.first)
            }
            do {
                val event = awaitPointerEvent()
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }

/**
 * Paste at a spot (the designer), its own touch code beside
 * [pictureTaps]. While Paste from the + menu waits ([PictureEdit.pasteArmed]), the next tap on
 * this page, finger or pen, puts the picture where it lands; a touch that moves still scrolls.
 * Otherwise a long-press on an empty spot (not on a picture) shows the Paste bubble there, when
 * [canHold] allows that kind of touch (a finger with Finger drawing off, whatever tool is
 * picked; the pen with the keyboard tool) and a picture copied or cut in Sliver Notes has not been pasted yet.
 */
fun Modifier.pasteTaps(
    edit: PictureEdit,
    pageId: String,
    scale: () -> Float,
    canHold: (PointerType) -> Boolean,
    context: android.content.Context,
): Modifier =
    pointerInput(edit, pageId) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val armed = edit.pasteArmed
            if (!armed && (down.isConsumed || !canHold(down.type))) return@awaitEachGesture
            val s = scale()
            val x = down.position.x / s
            val y = down.position.y / s
            if (!armed) {
                val items = InkPages.page(edit.session.inkKey, pageId)?.itemsList ?: return@awaitEachGesture
                if (Pictures.of(items).any { it.second.contains(x, y) }) return@awaitEachGesture
            }
            val slop = viewConfiguration.touchSlop
            var moved = false
            var lifted = false
            // Another app's pointer (a touch of no known kind) holds for a set time of its own,
            // which can be shorter than the tablet's touch and hold setting (item 62).
            val press = viewConfiguration.longPressTimeoutMillis
            val wait = if (down.type == PointerType.Unknown) minOf(press, POINTER_PRESS_MS) else press
            withTimeoutOrNull(if (armed) Long.MAX_VALUE else wait) {
                while (true) {
                    val event = awaitPointerEvent()
                    val c = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) {
                        moved = true
                        break
                    }
                    if (!c.pressed) {
                        lifted = true
                        if (armed) c.consume()
                        break
                    }
                }
            }
            if (moved) return@awaitEachGesture
            if (armed) {
                if (lifted && edit.pasteArmed) edit.pasteAt(context, pageId, x, y)
                return@awaitEachGesture
            }
            if (lifted || !edit.bubbleReady()) return@awaitEachGesture
            // A long-press: the bubble shows where the touch is; the rest of the touch is used up.
            edit.touchedAt = down.uptimeMillis
            edit.place()
            edit.hold = null
            edit.bubble = PasteSpot(pageId, x, y)
            do {
                val event = awaitPointerEvent()
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }

/**
 * The small Paste bubble just above the long-pressed spot, at full size whatever the
 * zoom, styled as the picture menus. A tap on it pastes there; a tap anywhere else closes it.
 */
@Composable
fun BoxScope.PasteBubble(edit: PictureEdit, page: NoteSession.PageInfo, widthPx: Int) {
    val spot = edit.bubble ?: return
    if (spot.pageId != page.id) return
    val scale = widthPx / page.look.width
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    MenuAbove(edit, spot.x * scale, spot.y * scale, with(density) { 24.dp.toPx() }) {
        Row(
            modifier = Modifier
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        edit.touchedAt = down.uptimeMillis
                    }
                }
                .height(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MenuFill)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MenuWord("Paste") {
                // The newest Sliver copy: lasso handwriting goes in with its middle at the spot.
                val strokes = edit.pasteStrokes
                if (edit.strokesNewest() && strokes != null) {
                    edit.bubble = null
                    com.atlvscw.slivernotes.note.StrokeClipboard.bubbleUsed = true
                    strokes(spot.pageId, spot.x, spot.y)
                } else {
                    edit.pasteAt(context, spot.pageId, spot.x, spot.y, sliverOnly = true)
                }
            }
        }
    }
}

/**
 * Watches every touch on the pages without using any up: a tap or a pen touch that is not on the
 * selected picture, its handles or a picture menu places the picture (item 94.5) and closes the
 * long-press menu. A finger that scrolls keeps the picture selected.
 */
fun Modifier.pictureTapOff(edit: PictureEdit): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (edit.touchedAt == down.uptimeMillis) return@awaitEachGesture
        // Any other touch closes the Paste bubble.
        edit.bubble = null
        if (edit.selected == null && edit.hold == null) return@awaitEachGesture
        if (down.type == PointerType.Stylus || down.type == PointerType.Eraser) {
            edit.place()
            edit.hold = null
            return@awaitEachGesture
        }
        val was = edit.selected
        val wasHold = edit.hold
        val slop = viewConfiguration.touchSlop
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) return@awaitEachGesture
            if (!c.pressed) break
        }
        // A tap on another picture has just selected it (the page saw the tap first): keep that.
        if (edit.selected === was) edit.place()
        if (edit.hold === wasHold) edit.hold = null
    }
}

/**
 * The selected picture on its page (items 94 to 96; sheets 14 to 16a): the picture itself above
 * everything, its bright violet frame with eight handles and the rotate knob, and the menu just
 * above it. In crop mode, the whole picture dimmed with the crop box and its corner brackets,
 * kept when the picture is tapped off. [canTouch] as for [pictureTaps].
 */
@Composable
fun BoxScope.SelectedPicture(
    edit: PictureEdit,
    page: NoteSession.PageInfo,
    widthPx: Int,
    canTouch: (PointerType) -> Boolean,
) {
    val sel = edit.selected ?: return
    if (sel.pageId != page.id) return
    val look = page.look
    val density = LocalDensity.current
    val scale = widthPx / look.width
    // The picture as the finger moves it; saved when the finger lifts.
    var draft by remember(sel) { mutableStateOf(sel.pic) }
    var dragging by remember(sel) { mutableStateOf(false) }
    val handlePx = with(density) { 22.dp.toPx() }
    val knobGapPx = with(density) { 28.dp.toPx() }
    // The dots as they are drawn (drawHandles): 6 dp, and the turning knob 11 dp.
    val dotPx = with(density) { 6.dp.toPx() }
    val knobDotPx = with(density) { 11.dp.toPx() }
    val minPt = with(density) { 24.dp.toPx() } / scale
    val crop = edit.crop
    Pictures.ready.intValue
    val bitmap = Pictures.cached(draft.asset)
    // Where this page is on the screen, and a way to keep it in the list while the picture is
    // carried far away from it (the pages scroll under a dragged picture).
    val coords = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val pinnable = androidx.compose.ui.layout.LocalPinnableContainer.current
    val edgeZonePx = with(density) { 56.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords[0] = it }
            .pointerInput(sel, crop != null, edit.lassoCrop) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!canTouch(down.type)) return@awaitEachGesture
                    if (edit.lassoCrop) {
                        // Lasso crop (item 97): the shape is drawn anywhere on this page; it is
                        // kept as soon as it is let go. A tap with no shape ends lasso crop.
                        edit.touchedAt = down.uptimeMillis
                        down.consume()
                        val pts = arrayListOf(Offset(down.position.x / scale, down.position.y / scale))
                        edit.lassoPts = pts.toList()
                        var travel = 0f
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = event.changes.firstOrNull { it.id == down.id }
                            event.changes.forEach { it.consume() }
                            if (ch == null) break
                            val q = Offset(ch.position.x / scale, ch.position.y / scale)
                            travel += (q - pts.last()).getDistance() * scale
                            pts.add(q)
                            edit.lassoPts = pts.toList()
                        } while (ch.pressed)
                        if (travel < handlePx) edit.endLassoCrop() else edit.keepLassoCrop(pts)
                        return@awaitEachGesture
                    }
                    val p0 = down.position
                    val pic = draft
                    val (lx, ly) = pic.toLocal(p0.x / scale, p0.y / scale)
                    val hw = pic.w / 2f
                    val hh = pic.h / 2f
                    val hp = handlePx / scale
                    val c = edit.crop
                    var grab: Grab? = null
                    var sx = 0
                    var sy = 0
                    if (c != null) {
                        val nearL = abs(lx - c[0]) < hp
                        val nearR = abs(lx - c[2]) < hp
                        val nearT = abs(ly - c[1]) < hp
                        val nearB = abs(ly - c[3]) < hp
                        val inX = lx > c[0] - hp && lx < c[2] + hp
                        val inY = ly > c[1] - hp && ly < c[3] + hp
                        sx = if (nearL) -1 else if (nearR) 1 else 0
                        sy = if (nearT) -1 else if (nearB) 1 else 0
                        grab = when {
                            sx != 0 && sy != 0 -> Grab.CropCorner
                            (sx != 0 && inY) || (sy != 0 && inX) -> Grab.CropSide
                            lx > c[0] && lx < c[2] && ly > c[1] && ly < c[3] -> Grab.CropBody
                            else -> null
                        }
                    } else {
                        val knob = pic.toPage(0f, -hh - knobGapPx / scale)
                        val dk = hypot(p0.x / scale - knob.first, p0.y / scale - knob.second)
                        sx = if (abs(lx - (-hw)) < hp) -1 else if (abs(lx - hw) < hp) 1 else 0
                        sy = if (abs(ly - (-hh)) < hp) -1 else if (abs(ly - hh) < hp) 1 else 0
                        val onX = abs(lx) < hw + hp
                        val onY = abs(ly) < hh + hp
                        val midX = abs(lx) < hp
                        val midY = abs(ly) < hp
                        grab = when {
                            dk < hp -> Grab.Knob
                            sx != 0 && sy != 0 -> Grab.Corner
                            sx != 0 && midY -> { sy = 0; Grab.Side }
                            sy != 0 && midX -> { sx = 0; Grab.Side }
                            abs(lx) <= hw && abs(ly) <= hh -> Grab.Body
                            onX && onY -> Grab.Body
                            else -> null
                        }
                        // A small picture (the designer): a press in its middle took a dot and
                        // reshaped it. The pen takes a dot only on the dot itself (6 dp, the
                        // turning knob 11 dp); a finger keeps its wider reach, but only outward,
                        // never inside the picture. Anywhere else on the picture moves it.
                        val penTouch = down.type == PointerType.Stylus || down.type == PointerType.Eraser
                        val inside = abs(lx) <= hw && abs(ly) <= hh
                        if (grab == Grab.Corner || grab == Grab.Side) {
                            val away = hypot(lx - sx * hw, ly - sy * hh)
                            val dot = dotPx / scale
                            if (away > dot && (penTouch || inside)) {
                                sx = 0
                                sy = 0
                                grab = Grab.Body
                            }
                        } else if (grab == Grab.Knob && penTouch && dk > knobDotPx / scale) {
                            grab = if (onX && onY) Grab.Body else null
                        }
                    }
                    if (grab == null) return@awaitEachGesture
                    edit.touchedAt = down.uptimeMillis
                    down.consume()
                    dragging = true
                    // Carried by its body, the picture is drawn above all the pages and measured
                    // in the pages list's own pixels, so the pages can scroll under it; its own
                    // page is kept in the list meanwhile, so this touch goes on.
                    val pin = if (grab == Grab.Body) pinnable?.pin() else null
                    val list0 = edit.listCoords
                    val here0 = coords[0]
                    val carry = grab == Grab.Body && list0 != null && here0 != null && list0.isAttached && here0.isAttached
                    val c0 = if (carry) list0!!.localPositionOf(here0!!, Offset(pic.cx * scale, pic.cy * scale)) else Offset.Zero
                    val f0 = if (carry) list0!!.localPositionOf(here0!!, p0) else Offset.Zero
                    var carried = c0
                    if (carry) edit.floating = FloatingPic(sel.itemId, pic, scale, c0.x, c0.y)
                    val start = pic
                    val startCrop = c?.copyOf()
                    val startLocal = lx to ly
                    var last = p0
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = event.changes.firstOrNull { it.id == down.id }
                        event.changes.forEach { it.consume() }
                        if (ch == null) break
                        last = ch.position
                        val px = last.x / scale
                        val py = last.y / scale
                        when (grab) {
                            Grab.Body -> {
                                val list = edit.listCoords
                                val here = coords[0]
                                if (carry && list != null && here != null && list.isAttached && here.isAttached) {
                                    val f = list.localPositionOf(here, last)
                                    // Never past the page's sides (item 94.6); up and down it may
                                    // go onto any page, where it goes when it is let go (item 94.4).
                                    val (ex, ey) = pic.halfExtents()
                                    val exPx = ex * scale
                                    carried = if (PageAxis.horizontal) {
                                        // Horizontal (item 93): free sideways, never past the top or bottom.
                                        val eyPx = ey * scale
                                        Offset(c0.x + f.x - f0.x, (c0.y + f.y - f0.y).coerceIn(eyPx, max(eyPx, list.size.height - eyPx)))
                                    } else {
                                        val nx = (c0.x + f.x - f0.x).coerceIn(exPx, max(exPx, list.size.width - exPx))
                                        Offset(nx, c0.y + f.y - f0.y)
                                    }
                                    edit.floating = FloatingPic(sel.itemId, pic, scale, carried.x, carried.y)
                                    // Near the top or bottom of the screen, the pages scroll (Horizontal: the sides).
                                    val h = if (PageAxis.horizontal) list.size.width else list.size.height
                                    val along = if (PageAxis.horizontal) f.x else f.y
                                    // 56 dp on the screen at any zoom (these points are the pages' own).
                                    val zone = edgeZonePx / edit.zoomNow().coerceAtLeast(0.01f)
                                    edit.edgeDir = when {
                                        along < zone -> -1
                                        along > h - zone -> 1
                                        else -> 0
                                    }
                                } else {
                                    val moved = start.copy(cx = start.cx + (last.x - p0.x) / scale, cy = start.cy + (last.y - p0.y) / scale)
                                    val (ex, _) = moved.halfExtents()
                                    draft = moved.copy(cx = moved.cx.coerceIn(ex, max(ex, look.width - ex)))
                                }
                            }
                            Grab.Knob -> {
                                val raw = Math.toDegrees(atan2((px - start.cx).toDouble(), -(py - start.cy).toDouble())).toFloat()
                                var a = ((raw % 360f) + 360f) % 360f
                                // It catches and holds at exactly level and upright.
                                for (t in floatArrayOf(0f, 90f, 180f, 270f, 360f)) if (abs(a - t) < CATCH_DEGREES) a = t % 360f
                                // A turned picture shrinks so all its corners stay on the page (item 94.6).
                                draft = start.copy(rot = a).inside(look.width, look.height)
                            }
                            Grab.Corner, Grab.Side -> {
                                val (nx, ny) = start.toLocal(px, py)
                                // The side or corner across from the one held stays put.
                                val ax = -sx * start.w / 2f
                                val ay = -sy * start.h / 2f
                                var w = if (sx != 0) max(minPt, abs(nx - ax)) else start.w
                                var h = if (sy != 0) max(minPt, abs(ny - ay)) else start.h
                                if (grab == Grab.Corner) {
                                    // Corners keep the picture's shape (item 95).
                                    val k = max(w / start.w, h / start.h)
                                    w = max(minPt, start.w * k)
                                    h = w * start.h / start.w
                                }
                                val mx = if (sx != 0) ax + sx * w / 2f else 0f
                                val my = if (sy != 0) ay + sy * h / 2f else 0f
                                val (ncx, ncy) = start.toPage(mx, my)
                                val next = start.copy(cx = ncx, cy = ncy, w = w, h = h)
                                // Never past the page edge (item 94.6): a size that would be is not taken.
                                val (ex, ey) = next.halfExtents()
                                val fits = next.cx - ex >= -0.5f && next.cx + ex <= look.width + 0.5f &&
                                    next.cy - ey >= -0.5f && next.cy + ey <= look.height + 0.5f
                                if (fits) draft = next
                            }
                            else -> {
                                val s0 = startCrop ?: break
                                val (nx, ny) = start.toLocal(px, py)
                                val dx = nx - startLocal.first
                                val dy = ny - startLocal.second
                                edit.crop = moveCrop(start, s0, grab, sx, sy, dx, dy, minPt)
                            }
                        }
                    } while (ch.pressed)
                    edit.edgeDir = 0
                    dragging = false
                    if (grab == Grab.CropBody || grab == Grab.CropCorner || grab == Grab.CropSide) return@awaitEachGesture
                    if (carry) {
                        edit.floating = null
                        pin?.release()
                        dropCarried(edit, sel, pic, scale, carried, widthPx) { draft = it }
                        return@awaitEachGesture
                    }
                    pin?.release()
                    finishMove(edit, sel, draft, look) { draft = it }
                }
            },
    ) {
        val carried = edit.floating?.itemId == sel.itemId
        if (!carried) Canvas(modifier = Modifier.fillMaxSize()) {
            val pic = draft
            val c = crop
            if (bitmap != null) {
                drawIntoCanvas { cv ->
                    if (c != null) {
                        // Crop (item 96): the whole picture shows while cropping (as on the lasso
                        // test page, pen_reference/Sliver_Lasso_Test.html).
                        Pictures.draw(cv.nativeCanvas, wholeOf(pic), bitmap, scale, PicPaint)
                    } else {
                        Pictures.draw(cv.nativeCanvas, pic, bitmap, scale, PicPaint)
                    }
                }
            }
            translate(pic.cx * scale, pic.cy * scale) {
                rotate(pic.rot, pivot = Offset.Zero) {
                    if (c != null) drawCropFrame(pic, c, scale) else if (!edit.lassoCrop) drawHandles(pic, scale, knobGapPx, dragging)
                }
            }
            // Lasso crop: the shape as it is drawn, a bright violet dashed line (the designer;
            // white on the lasso test page did not show on white pictures).
            val lp = edit.lassoPts
            if (lp.size > 1) {
                val path = Path()
                path.moveTo(lp[0].x * scale, lp[0].y * scale)
                for (k in 1 until lp.size) path.lineTo(lp[k].x * scale, lp[k].y * scale)
                drawPath(
                    path,
                    PicViolet,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
                    ),
                )
            }
        }
        // The menu follows the picture while it is moved; none while cropping.
        if (crop == null && !edit.lassoCrop && !carried) PictureMenu(edit, sel, draft, look, scale, knobGapPx)
    }
}

/** A resize or turn ended: the picture is pushed fully inside its page, saved, and stays selected. */
private fun finishMove(edit: PictureEdit, sel: PicSelection, draft: Pic, look: PageLook, onDraft: (Pic) -> Unit) {
    val fitted = draft.inside(look.width, look.height)
    onDraft(fitted)
    if (fitted == sel.pic) return
    edit.write(sel.pageId, sel.itemId, fitted, toTop = true)
    edit.selected = PicSelection(sel.pageId, sel.itemId, fitted)
}

/**
 * A carried picture was let go with its middle at [at] in the pages list's pixels: it goes to
 * the page under its middle (item 94.4; the nearest page on the screen if it is between two), on
 * top of that page's pictures, pushed fully inside it, saved, and stays selected.
 */
private fun dropCarried(edit: PictureEdit, sel: PicSelection, pic: Pic, scale: Float, at: Offset, widthPx: Int, onDraft: (Pic) -> Unit) {
    val there = edit.pageAt?.invoke(at) ?: return
    val to = there.page
    val s2 = there.widthPx.toFloat() / to.look.width
    val placed = pic.copy(
        cx = there.local.x / s2,
        cy = there.local.y / s2,
        w = pic.w * scale / s2,
        h = pic.h * scale / s2,
    ).inside(to.look.width, to.look.height)
    if (to.id != sel.pageId) {
        edit.moveToPage(sel.pageId, to.id, sel.itemId, placed)
        edit.selected = PicSelection(to.id, sel.itemId, placed)
        return
    }
    onDraft(placed)
    if (placed == sel.pic) return
    edit.write(sel.pageId, sel.itemId, placed, toTop = true)
    edit.selected = PicSelection(sel.pageId, sel.itemId, placed)
}

/**
 * The carried picture, above all the pages, with its bright violet frame. Goes in
 * the pages list's own box, over the list.
 */
@Composable
fun CarriedPicture(edit: PictureEdit) {
    val f = edit.floating ?: return
    Pictures.ready.intValue
    val bitmap = Pictures.cached(f.pic.asset)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val shown = f.pic.copy(cx = f.x / f.scale, cy = f.y / f.scale)
        if (bitmap != null) drawIntoCanvas { Pictures.draw(it.nativeCanvas, shown, bitmap, f.scale, PicPaint) }
        translate(f.x, f.y) {
            rotate(shown.rot, pivot = Offset.Zero) {
                val hw = shown.w / 2f * f.scale
                val hh = shown.h / 2f * f.scale
                drawRect(PicViolet, Offset(-hw, -hh), androidx.compose.ui.geometry.Size(hw * 2, hh * 2), style = Stroke(1.2.dp.toPx()))
            }
        }
    }
}

/** The crop box after a drag, kept inside the whole picture and no smaller than [minPt]. */
private fun moveCrop(pic: Pic, s: FloatArray, grab: Grab, sx: Int, sy: Int, dx: Float, dy: Float, minPt: Float): FloatArray {
    val fullW = pic.w / pic.cropW
    val fullH = pic.h / pic.cropH
    val fl = -pic.w / 2f - pic.cropX * fullW
    val ft = -pic.h / 2f - pic.cropY * fullH
    val fr = fl + fullW
    val fb = ft + fullH
    var l = s[0]
    var t = s[1]
    var r = s[2]
    var b = s[3]
    if (grab == Grab.CropBody) {
        val mx = dx.coerceIn(fl - l, fr - r)
        val my = dy.coerceIn(ft - t, fb - b)
        return floatArrayOf(l + mx, t + my, r + mx, b + my)
    }
    // A corner moves its two edges at once (item 96); a side moves one.
    if (sx < 0) l = (s[0] + dx).coerceIn(fl, r - minPt)
    if (sx > 0) r = (s[2] + dx).coerceIn(l + minPt, fr)
    if (sy < 0) t = (s[1] + dy).coerceIn(ft, b - minPt)
    if (sy > 0) b = (s[3] + dy).coerceIn(t + minPt, fb)
    return floatArrayOf(l, t, r, b)
}

/** The picture as it would be with the crop box [c] (in its own measures) kept. */
internal fun croppedPic(pic: Pic, c: FloatArray): Pic {
    val fullW = pic.w / pic.cropW
    val fullH = pic.h / pic.cropH
    val fl = -pic.w / 2f - pic.cropX * fullW
    val ft = -pic.h / 2f - pic.cropY * fullH
    val (ncx, ncy) = pic.toPage((c[0] + c[2]) / 2f, (c[1] + c[3]) / 2f)
    return pic.copy(
        cx = ncx,
        cy = ncy,
        w = c[2] - c[0],
        h = c[3] - c[1],
        cropX = (c[0] - fl) / fullW,
        cropY = (c[1] - ft) / fullH,
        cropW = (c[2] - c[0]) / fullW,
        cropH = (c[3] - c[1]) / fullH,
    )
}

/** The frame, eight handles and the rotate knob (sheet 14), drawn about the picture's middle. */
private fun DrawScope.drawHandles(pic: Pic, scale: Float, knobGapPx: Float, dragging: Boolean) {
    val hw = pic.w / 2f * scale
    val hh = pic.h / 2f * scale
    val line = 1.5.dp.toPx()
    drawRect(PicViolet, Offset(-hw, -hh), androidx.compose.ui.geometry.Size(hw * 2, hh * 2), style = Stroke(1.2.dp.toPx()))
    if (dragging) return
    val r = 6.dp.toPx()
    for (x in floatArrayOf(-hw, 0f, hw)) for (y in floatArrayOf(-hh, 0f, hh)) {
        if (x == 0f && y == 0f) continue
        drawCircle(Color.White, r, Offset(x, y))
        drawCircle(PicViolet, r, Offset(x, y), style = Stroke(line))
    }
    // The rotate knob, on a short stem above the top middle.
    val knob = Offset(0f, -hh - knobGapPx)
    drawLine(PicViolet, Offset(0f, -hh), Offset(0f, knob.y + 11.dp.toPx()), line)
    drawCircle(Color.White, 11.dp.toPx(), knob)
    drawCircle(PicViolet, 11.dp.toPx(), knob, style = Stroke(line))
    val a = 5.5.dp.toPx()
    drawArc(
        PicViolet, -60f, 300f, false,
        topLeft = Offset(knob.x - a, knob.y - a), size = androidx.compose.ui.geometry.Size(a * 2, a * 2),
        style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round),
    )
    val tip = Offset(knob.x + a * 0.5f, knob.y - a * 0.87f)
    drawPath(
        Path().apply {
            moveTo(tip.x + 3.dp.toPx(), tip.y - 2.5.dp.toPx())
            lineTo(tip.x + 3.dp.toPx(), tip.y + 2.dp.toPx())
            lineTo(tip.x - 1.5.dp.toPx(), tip.y + 1.dp.toPx())
            close()
        },
        PicViolet,
    )
}

/** The whole picture, uncropped, laid where it sits under its crop. */
private fun wholeOf(pic: Pic): Pic {
    val fullW = pic.w / pic.cropW
    val fullH = pic.h / pic.cropH
    val fl = -pic.w / 2f - pic.cropX * fullW
    val ft = -pic.h / 2f - pic.cropY * fullH
    val (cx, cy) = pic.toPage(fl + fullW / 2f, ft + fullH / 2f)
    return pic.copy(cx = cx, cy = cy, w = fullW, h = fullH, cropX = 0f, cropY = 0f, cropW = 1f, cropH = 1f)
}

/**
 * Crop (item 96), as on the lasso test page: the picture outside the crop box under a dark veil
 * (rgba 20, 22, 40 at 55%), the box a 2 dp bright violet line, and at each corner a fat bracket,
 * 5 dp thick and 14 dp long each way, with square ends. Drawn about the picture's middle.
 */
private fun DrawScope.drawCropFrame(pic: Pic, c: FloatArray, scale: Float) {
    val fullW = pic.w / pic.cropW
    val fullH = pic.h / pic.cropH
    val fl = (-pic.w / 2f - pic.cropX * fullW) * scale
    val ft = (-pic.h / 2f - pic.cropY * fullH) * scale
    val l = c[0] * scale
    val t = c[1] * scale
    val r = c[2] * scale
    val b = c[3] * scale
    val veil = Path().apply {
        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        addRect(androidx.compose.ui.geometry.Rect(fl, ft, fl + fullW * scale, ft + fullH * scale))
        addRect(androidx.compose.ui.geometry.Rect(l, t, r, b))
    }
    drawPath(veil, Color(0x8C141628))
    drawRect(PicViolet, Offset(l, t), androidx.compose.ui.geometry.Size(r - l, b - t), style = Stroke(2.dp.toPx()))
    val len = 14.dp.toPx()
    val fat = Stroke(5.dp.toPx(), cap = StrokeCap.Square, join = androidx.compose.ui.graphics.StrokeJoin.Miter)
    for (k in arrayOf(floatArrayOf(l, t, 1f, 1f), floatArrayOf(r, t, -1f, 1f), floatArrayOf(r, b, -1f, -1f), floatArrayOf(l, b, 1f, -1f))) {
        val bracket = Path().apply {
            moveTo(k[0] + k[2] * len, k[1])
            lineTo(k[0], k[1])
            lineTo(k[0], k[1] + k[3] * len)
        }
        drawPath(bracket, PicViolet, style = fat)
    }
}

/**
 * The picture menu (item 95; the designer), left to right: Crop, Lock, Copy, Cut,
 * Lasso crop, the Fit to page width symbol button, Delete. No 3-dot, no Paste. It never turns:
 * it stays level just above the picture's highest point and its rotate knob, or under the
 * picture when there is no room above.
 */
@Composable
private fun BoxScope.PictureMenu(
    edit: PictureEdit,
    sel: PicSelection,
    pic: Pic,
    look: PageLook,
    scale: Float,
    knobGapPx: Float,
) {
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val gap = with(density) { 8.dp.toPx() }
    val knobR = with(density) { 11.dp.toPx() }
    // The highest and lowest points of the turned picture and its knob, in pixels.
    val corners = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f).map { (sx, sy) -> pic.toPage(sx * pic.w / 2f, sy * pic.h / 2f) }
    val knob = pic.toPage(0f, -pic.h / 2f - knobGapPx / scale)
    val top = min(corners.minOf { it.second } * scale, knob.second * scale - knobR)
    // The designer: the menu never goes below the picture and never shrinks when zoomed out;
    // it sits above the picture at full size, over the toolbar if it has to (see [MenuAbove]).
    MenuAbove(edit, pic.cx * scale, top, gap) {
    Row(
        modifier = Modifier
            .onGloballyPositioned {
                edit.menuBox = it.boundsInRoot()
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    edit.touchedAt = down.uptimeMillis
                }
            }
            .height(40.dp)
            .shadow(4.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(MenuFill)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MenuWord("Crop") { edit.crop = floatArrayOf(-pic.w / 2f, -pic.h / 2f, pic.w / 2f, pic.h / 2f) }
        MenuWord("Lock") { edit.setLocked(sel.pageId, sel.itemId, true) }
        MenuWord("Copy") { edit.copy(sel.pageId, sel.itemId) }
        MenuWord("Cut") { edit.cut(sel.pageId, sel.itemId) }
        MenuWord("Lasso crop") { edit.startLassoCrop() }
        MenuWord("Save as sticker") { edit.saveAsSticker(context, sel.pageId, sel.itemId) }
        // Fit to page width: a small pill with a two-way arrow, like the zoom pill.
        Box(
            modifier = Modifier
                .size(48.dp, 40.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { edit.fitWidth(look, with(density) { 12.dp.toPx() } / scale) },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(36.dp, 22.dp)) {
                val line = 1.4.dp.toPx()
                drawRoundRect(
                    MenuWords, Offset(line / 2, line / 2),
                    androidx.compose.ui.geometry.Size(size.width - line, size.height - line),
                    androidx.compose.ui.geometry.CornerRadius(size.height / 2, size.height / 2), style = Stroke(line),
                )
                val y0 = size.height / 2
                val l = size.width * 0.24f
                val r = size.width * 0.76f
                val head = 3.5.dp.toPx()
                drawLine(MenuWords, Offset(l, y0), Offset(r, y0), line, cap = StrokeCap.Round)
                drawLine(MenuWords, Offset(l, y0), Offset(l + head, y0 - head), line, cap = StrokeCap.Round)
                drawLine(MenuWords, Offset(l, y0), Offset(l + head, y0 + head), line, cap = StrokeCap.Round)
                drawLine(MenuWords, Offset(r, y0), Offset(r - head, y0 - head), line, cap = StrokeCap.Round)
                drawLine(MenuWords, Offset(r, y0), Offset(r - head, y0 + head), line, cap = StrokeCap.Round)
            }
        }
        MenuWord("Delete") { edit.delete() }
    }
    }
}

/**
 * Puts a picture menu in its own small window over everything (the designer): always just
 * above the picture's highest point ([topPx], [gapPx] above it), centered on [cxPx] (both in the
 * page's own pixels before zoom), at full size whatever the zoom, and over the toolbar when the
 * picture is near the top. Kept below the status bar and inside the screen's sides.
 */
@Composable
private fun MenuAbove(edit: PictureEdit, cxPx: Float, topPx: Float, gapPx: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val edge = with(density) { 4.dp.roundToPx() }
    val statusTop = WindowInsets.statusBars.getTop(density)
    val zoom = edit.zoomNow
    val provider = object : androidx.compose.ui.window.PopupPositionProvider {
        override fun calculatePosition(
            anchorBounds: androidx.compose.ui.unit.IntRect,
            windowSize: androidx.compose.ui.unit.IntSize,
            layoutDirection: androidx.compose.ui.unit.LayoutDirection,
            popupContentSize: androidx.compose.ui.unit.IntSize,
        ): IntOffset {
            val z = zoom()
            val x = (anchorBounds.left + cxPx * z - popupContentSize.width / 2f).roundToInt()
                .coerceIn(edge, max(edge, windowSize.width - popupContentSize.width - edge))
            val y = (anchorBounds.top + topPx * z - gapPx - popupContentSize.height).roundToInt()
                .coerceAtLeast(statusTop + edge)
            return IntOffset(x, y)
        }
    }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = provider,
        properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false),
        content = content,
    )
}

@Composable
private fun MenuWord(label: String, dim: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(40.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = !dim, onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (dim) MenuDim else MenuWords, fontSize = 14.sp, maxLines = 1, softWrap = false)
    }
}

/**
 * A picture's long-press menu (items 94.11, 98; sheets 16a, 16b) over the picture on its page.
 * Unlocked: Lock. Locked: the 44 dp lock symbol on the picture, and Copy, Paste, Unlock,
 * Clipboard (Android's own clipboard), Share and Save image.
 */
@Composable
fun BoxScope.PictureHoldMenu(edit: PictureEdit, page: NoteSession.PageInfo, widthPx: Int) {
    val hold = edit.hold ?: return
    if (hold.pageId != page.id) return
    val items = InkPages.page(edit.session.inkKey, page.id)?.itemsList ?: return
    val item = items.firstOrNull { it.id == hold.itemId } ?: return
    val pic = Pic.of(item.image)
    val scale = widthPx / page.look.width
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val (_, ey) = pic.halfExtents()
    if (hold.locked) {
        // The lock symbol in the middle of the picture (item 98).
        val lockPx = with(density) { 44.dp.toPx() }
        Canvas(
            modifier = Modifier
                .offset { IntOffset((pic.cx * scale - lockPx / 2f).roundToInt(), (pic.cy * scale - lockPx / 2f).roundToInt()) }
                .size(44.dp),
        ) {
            drawCircle(MenuFill.copy(alpha = 0.85f))
            val u = size.width / 24f
            drawRoundRect(
                MenuWords, Offset(7f * u, 11f * u), androidx.compose.ui.geometry.Size(10f * u, 7.5f * u),
                androidx.compose.ui.geometry.CornerRadius(1.5f * u, 1.5f * u),
            )
            drawArc(
                MenuWords, 180f, 180f, false,
                topLeft = Offset(9f * u, 6.5f * u), size = androidx.compose.ui.geometry.Size(6f * u, 9f * u),
                style = Stroke(1.6f * u),
            )
        }
    }
    // Always above the picture at full size, as the picture menu (the designer; [MenuAbove]).
    MenuAbove(edit, pic.cx * scale, (pic.cy - ey) * scale, with(density) { 8.dp.toPx() }) {
    Row(
        modifier = Modifier
            .onGloballyPositioned {
                edit.holdBox = it.boundsInRoot()
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    edit.touchedAt = down.uptimeMillis
                }
            }
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MenuFill)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hold.locked) {
            MenuWord("Copy") { edit.copy(hold.pageId, hold.itemId) }
            MenuWord("Paste") { edit.duplicate(hold.pageId, hold.itemId) }
            MenuWord("Unlock") { edit.setLocked(hold.pageId, hold.itemId, false) }
            MenuWord("Clipboard") { edit.toAndroidClipboard(context, hold.pageId, hold.itemId) }
            MenuWord("Share") { edit.share(context, hold.pageId, hold.itemId) }
            MenuWord("Save image") { edit.saveImage(context, hold.pageId, hold.itemId) }
        } else {
            MenuWord("Lock") { edit.setLocked(hold.pageId, hold.itemId, true) }
        }
    }
    }
}
