package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.atlvscw.slivernotes.note.BrushInk
import com.atlvscw.slivernotes.note.Eraser
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.note.InkErase
import com.atlvscw.slivernotes.note.InkHistory
import kotlinx.coroutines.flow.first
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.PageLook
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.note.StrokeOps
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Paragraph
import com.atlvscw.slivernotes.proto.Rect
import com.atlvscw.slivernotes.proto.Run
import com.atlvscw.slivernotes.proto.StickyNote
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Sticky notes (master item 6, sheets 18 and 33; the designer, mocks Sticky_closeup.png and
 * Sticky_reshape.png). A sticky sits on its page above the ink, as a closed bar or, while it is
 * open, as a 320 x 320 dp square.
 *
 * The designer's flow (it changes the master's item 6.2 and 6.6):
 * 1. Insert, Sticky note drops a bar 220 x 28 dp in the middle of the screen, selected.
 * 2. Tap a closed sticky: it is selected, with four corner handles like a photo. Drag its middle to
 *    move it, a corner to reshape it (28 x 28 dp at the smallest). Tap off it to finish.
 * 3. Tap it again while selected: it opens. A sticky locked in place opens with one tap.
 * 4. Long-press and drag (the pen, or a finger): it moves with a soft shadow and drops where the
 *    touch lifts. Long-press and let go: its menu, the same as the 3-dot menu (the designer).
 *    One Lock locks the whole sticky: no moving, reshaping or writing; a tap opens it to read.
 * 5. Open: the pen writes inside with the pen picked now (its color and width); a tap with
 *    the Keyboard tool types. The 3-dot menu: Lock, Change color, Delete. Tap outside: it closes.
 *
 * Every finished move, reshape, lock, color and delete is saved at once and is one Undo step; the
 * ink and words written while it is open are saved as they go and are one Undo step when it closes.
 */

private val StickyViolet = Color(0xFF7319FF)
private val StickyMenuFill = Color(0xFF2C2D36)
private val StickyMenuWords = Color(0xFFEDEDF3)

object StickyLook {
    /** A new sticky: light emerald with a thin green edge; writing inside starts dark green (item 6.3). */
    const val START = 0xFFCDEFE0.toInt()
    const val START_EDGE = 0xFF8CCBAE.toInt()
    const val INK = 0xFF1F4D3A.toInt()

    /** Closed size to start, and the open square, in dp (item 6). */
    const val BAR_W_DP = 220f
    const val BAR_H_DP = 28f
    const val OPEN_DP = 320f
    const val MIN_DP = 28f

    /** A fold: each of R, G and B halfway to white, never darker (item 6.3). */
    fun fold(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (0xFF shl 24) or ((r + (255 - r) / 2) shl 16) or ((g + (255 - g) / 2) shl 8) or (b + (255 - b) / 2)
    }

    /** The thin edge: the start color's own edge, otherwise the color a little darker. */
    fun edge(c: Int): Int {
        if ((c or 0xFF000000.toInt()) == START) return START_EDGE
        val r = ((c shr 16) and 0xFF) * 3 / 4
        val g = ((c shr 8) and 0xFF) * 3 / 4
        val b = (c and 0xFF) * 3 / 4
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Locked by either menu, now or in a file from before the one Lock (the designer). */
fun StickyNote.locked(): Boolean = positionLocked || contentLocked

class StickySel(val pageId: String, val itemId: Long) {
    fun same(pageId: String, itemId: Long) = this.pageId == pageId && this.itemId == itemId
}

class StickyEdit(val session: NoteSession) {
    /** The closed sticky showing its corner handles. */
    var selected by mutableStateOf<StickySel?>(null)

    /** The sticky open as its square. */
    var open by mutableStateOf<StickySel?>(null)

    /** The closed sticky showing its long-press menu (Lock or Unlock). */
    var hold by mutableStateOf<StickySel?>(null)

    /** The open sticky's 3-dot menu. */
    var more by mutableStateOf(false)

    /** Change color: the sticky the color picker is for. */
    var colorFor by mutableStateOf<StickySel?>(null)

    /** The picture editor this belongs to: the pages list's place, the page under a height, edge scrolling. */
    internal var host: PictureEdit? = null

    /** A sticky being dragged, drawn above all the pages so it can go from one page to another. */
    var floating by mutableStateOf<FloatingSticky?>(null)

    /** The time of the last touch that landed on a sticky, its handles or its menus. */
    internal var touchedAt = -1L

    /** How many stickies are on the screen now; the pen waits a moment for them only then. */
    internal val shown = java.util.concurrent.atomic.AtomicInteger(0)

    /** The open sticky as it was when it opened: what one Undo brings back when it closes. */
    private var openedItem: Item? = null

    /** The Lasso inside the open sticky (the designer; ui/StickyLasso.kt). */
    val lasso = StickyLasso(this)

    /** Set by the note screen: the Lasso tool is picked (its panel open or not). */
    var lassoTool by mutableStateOf(false)

    /** Set by the note screen: the page's lasso. Ink dragged out of an open sticky lands on the page selected by it. */
    var pageLasso: LassoEdit? = null

    /**
     * What was done in the open sticky so far becomes its own Undo step now, so a change that
     * also touches the page (ink dragged out of the sticky or into it) can be one step of its own.
     */
    private fun checkpoint(sel: StickySel) {
        if (open?.same(sel.pageId, sel.itemId) != true) return
        val before = openedItem
        val list = items(sel.pageId) ?: return
        val at = list.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return
        if (before != null && list[at] != before) {
            InkHistory.of(session).record(listOf(PageDelta(sel.pageId, listOf(Placed(at, before)), listOf(Placed(at, list[at])))))
        }
        openedItem = list[at]
    }

    /**
     * Ink dragged out of the sticky [sel] onto its page (the designer): the sticky keeps
     * [remaining], and [pageItems] (strokes already in page points, with new IDs) go on top of
     * the page's ink. Saved at once; one Undo step. False when nothing was done.
     */
    fun inkToPage(sel: StickySel, remaining: List<com.atlvscw.slivernotes.proto.Stroke>, pageItems: List<Item>): Boolean {
        if (pageItems.isEmpty()) return false
        val look = session.pages.firstOrNull { it.id == sel.pageId }?.look ?: return false
        val box = StrokeOps.box(pageItems) ?: return false
        checkpoint(sel)
        val list = items(sel.pageId) ?: return false
        val at = list.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return false
        val old = list[at]
        val new = old.toBuilder().setSticky(old.sticky.toBuilder().clearStrokes().addAllStrokes(remaining)).build()
        val out = ArrayList(list)
        out[at] = new
        val added = arrayListOf(Placed(at, new))
        for (item in pageItems) {
            out += item
            added += Placed(out.lastIndex, item)
        }
        InkPages.erased(
            session, sel.pageId, look, null,
            items = out,
            removed = LongArray(0),
            added = pageItems,
            order = InkErase.order(out),
            dirty = floatArrayOf(box[0] - 1f, box[1] - 1f, box[2] + 1f, box[3] + 1f),
        )
        InkPages.save(session, sel.pageId)
        InkHistory.of(session).record(listOf(PageDelta(sel.pageId, listOf(Placed(at, old)), added)))
        if (open?.same(sel.pageId, sel.itemId) == true) openedItem = new
        return true
    }

    /**
     * Page handwriting dragged into the open sticky (the designer). [took] are the strokes the
     * page's lasso lifted off [fromPageId] (its picture already shows them gone), with the places
     * they had; [lines] are the same strokes in the sticky's own points. They go on the end of
     * the sticky's ink. Saved at once; one Undo step. Returns their places in the sticky's list,
     * or null when nothing was done.
     */
    fun inkFromPage(fromPageId: String, took: List<Placed>, lines: List<com.atlvscw.slivernotes.proto.Stroke>): List<Int>? {
        val o = open ?: return null
        if (took.isEmpty() || lines.isEmpty()) return null
        checkpoint(o)
        val list = items(o.pageId) ?: return null
        val at = list.indexOfFirst { it.id == o.itemId }
        if (at < 0) return null
        val old = list[at]
        val first = old.sticky.strokesCount
        val new = old.toBuilder().setSticky(old.sticky.toBuilder().addAllStrokes(lines)).build()
        val out = ArrayList(list)
        out[at] = new
        if (fromPageId == o.pageId) {
            // The sticky's place before the strokes were lifted off the same page.
            var was = at
            for (p in took) if (p.index <= was) was++ else break
            val removed = (took + Placed(was, old)).sortedBy { it.index }
            InkPages.setPictures(session, o.pageId, out)
            InkHistory.of(session).record(listOf(PageDelta(o.pageId, removed, listOf(Placed(at, new)))))
        } else {
            // Their own page already shows them gone; it is saved so.
            InkPages.save(session, fromPageId)
            InkPages.setPictures(session, o.pageId, out)
            InkHistory.of(session).record(
                listOf(
                    PageDelta(fromPageId, took, emptyList()),
                    PageDelta(o.pageId, listOf(Placed(at, old)), listOf(Placed(at, new))),
                ),
            )
        }
        openedItem = new
        return List(lines.size) { first + it }
    }

    var message: (String) -> Unit = {}

    fun busy(): Boolean = selected != null || open != null || hold != null

    private fun items(pageId: String): List<Item>? = InkPages.page(session.inkKey, pageId)?.itemsList

    fun item(sel: StickySel): Item? = items(sel.pageId)?.firstOrNull { it.id == sel.itemId && it.kindCase == Item.KindCase.STICKY }

    /** Saves [sticky] in place of the sticky [sel]; [record] makes it one Undo step. */
    private fun put(sel: StickySel, sticky: StickyNote, record: Boolean): Item? {
        val list = items(sel.pageId) ?: return null
        val at = list.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return null
        val old = list[at]
        val new = old.toBuilder().setSticky(sticky).build()
        val out = ArrayList(list)
        out[at] = new
        InkPages.setPictures(session, sel.pageId, out)
        if (record) InkHistory.of(session).record(listOf(PageDelta(sel.pageId, listOf(Placed(at, old)), listOf(Placed(at, new)))))
        return new
    }

    /** Changes the sticky [sel]. While it is open the change is part of the one Undo step for the opening. */
    fun change(sel: StickySel, f: (StickyNote.Builder) -> Unit) {
        val now = item(sel) ?: return
        val b = now.sticky.toBuilder()
        f(b)
        put(sel, b.build(), record = open?.same(sel.pageId, sel.itemId) != true)
    }

    /** Insert, Sticky note (item 6.1): a new bar in the middle of the screen, selected. One Undo step. */
    fun addNew(pageId: String, centerY: Float, look: PageLook, ptPerDp: Float) {
        if (session.readOnly) return
        val list = items(pageId)
        if (list == null) {
            message("This page could not be read.")
            return
        }
        clear()
        val w = min(StickyLook.BAR_W_DP * ptPerDp, look.width)
        val h = StickyLook.BAR_H_DP * ptPerDp
        val x = (look.width - w) / 2f
        val y = (centerY - h / 2f).coerceIn(0f, max(0f, look.height - h))
        val sticky = StickyNote.newBuilder()
            .setFrame(Rect.newBuilder().setX(x).setY(y).setW(w).setH(h))
            .setColor(StickyLook.START)
            .build()
        val item = Item.newBuilder().setId(newId()).setSticky(sticky).build()
        val out = ArrayList(list)
        out.add(item)
        InkPages.setPictures(session, pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(pageId, emptyList(), listOf(Placed(out.lastIndex, item)))))
        selected = StickySel(pageId, item.id)
    }

    fun select(pageId: String, itemId: Long) {
        finishOpen()
        hold = null
        more = false
        selected = StickySel(pageId, itemId)
    }

    fun openIt(pageId: String, itemId: Long) {
        finishOpen()
        selected = null
        hold = null
        more = false
        val sel = StickySel(pageId, itemId)
        openedItem = item(sel)
        open = sel
    }

    /** Closes the open sticky: what was written in it is one Undo step. */
    fun finishOpen() {
        val o = open ?: return
        lasso.reset()
        val before = openedItem
        val list = items(o.pageId)
        val at = list?.indexOfFirst { it.id == o.itemId } ?: -1
        if (before != null && list != null && at >= 0 && list[at] != before) {
            InkHistory.of(session).record(listOf(PageDelta(o.pageId, listOf(Placed(at, before)), listOf(Placed(at, list[at])))))
        }
        open = null
        openedItem = null
        more = false
    }

    /** Tap off, Back: everything is set down and closed. */
    fun clear() {
        finishOpen()
        selected = null
        hold = null
        more = false
    }

    /** A finished move or reshape: one Undo step. */
    fun setFrame(sel: StickySel, f: FloatArray) {
        val now = item(sel)?.sticky?.frame ?: return
        // Let go where it was: nothing to save, and no empty Undo step.
        if (now.x == f[0] && now.y == f[1] && now.w == f[2] && now.h == f[3]) return
        change(sel) { it.setFrame(Rect.newBuilder().setX(f[0]).setY(f[1]).setW(f[2]).setH(f[3])) }
    }

    /**
     * Lock (the designer): one Lock for the whole sticky, from either menu. Locked, it cannot be
     * moved, reshaped or written in; a tap opens it to read. Unlock frees all of it.
     */
    /**
     * Moves the sticky to another page (the designer), on top of that page, at [f]. One Undo step.
     * It stays selected if it was.
     */
    fun moveToPage(sel: StickySel, toPageId: String, f: FloatArray) {
        val from = items(sel.pageId) ?: return
        val to = items(toPageId) ?: return
        val at = from.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return
        val old = from[at]
        val new = old.toBuilder()
            .setSticky(old.sticky.toBuilder().setFrame(Rect.newBuilder().setX(f[0]).setY(f[1]).setW(f[2]).setH(f[3])))
            .build()
        val left = ArrayList(from).apply { removeAt(at) }
        val now = ArrayList(to).apply { add(new) }
        InkPages.setPictures(session, sel.pageId, left)
        InkPages.setPictures(session, toPageId, now)
        InkHistory.of(session).record(
            listOf(
                PageDelta(sel.pageId, listOf(Placed(at, old)), emptyList()),
                PageDelta(toPageId, emptyList(), listOf(Placed(now.lastIndex, new))),
            ),
        )
        hold = null
        if (selected?.same(sel.pageId, sel.itemId) == true) selected = StickySel(toPageId, sel.itemId)
    }

    fun setLocked(sel: StickySel, on: Boolean) {
        change(sel) { it.setPositionLocked(on).setContentLocked(on) }
        hold = null
        more = false
        if (on && selected?.same(sel.pageId, sel.itemId) == true) selected = null
    }

    fun setColor(sel: StickySel, color: Int) {
        change(sel) { it.setColor(color or 0xFF000000.toInt()) }
    }

    /** Ink written inside the open sticky, in points from its square's top left. Saved at once. */
    fun addInk(sel: StickySel, pts: List<Offset>, color: Int = StickyLook.INK, width: Float = INK_WIDTH, tool: String = Pens.BALLPOINT) {
        if (pts.isEmpty()) return
        val p = FloatArray(pts.size * 2)
        pts.forEachIndexed { i, o ->
            p[i * 2] = o.x
            p[i * 2 + 1] = o.y
        }
        val stroke = strokeOf(p, 0, pts.size, color, width, tool)
        change(sel) { it.addStrokes(stroke) }
    }

    /** A plain round line from the points [from] until [to] of [p] (x, y pairs, in points). */
    private fun strokeOf(p: FloatArray, from: Int, to: Int, color: Int, width: Float, tool: String = Pens.BALLPOINT): com.atlvscw.slivernotes.proto.Stroke {
        val b = com.atlvscw.slivernotes.proto.Stroke.newBuilder()
            .setTool(tool)
            .setColor(color)
            .setWidth(width)
        var px = 0
        var py = 0
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var bt = -Float.MAX_VALUE
        for (i in from until to) {
            val fx = p[i * 2]
            val fy = p[i * 2 + 1]
            val x = (fx * 100f).roundToInt()
            val y = (fy * 100f).roundToInt()
            b.addDx(x - px)
            b.addDy(y - py)
            px = x
            py = y
            l = min(l, fx)
            t = min(t, fy)
            r = max(r, fx)
            bt = max(bt, fy)
        }
        val half = width / 2f
        b.setBounds(Rect.newBuilder().setX(l - half).setY(t - half).setW(r - l + width).setH(bt - t + width))
        return b.build()
    }

    /**
     * Erasing inside the open sticky (the designer), as the Eraser is set: [whole] (the stroke
     * eraser) takes away every line it touches; otherwise (the area eraser) only the part under
     * it, and what is left of a line stays as its own pieces.
     */
    fun eraseInk(sel: StickySel, x: Float, y: Float, radius: Float, whole: Boolean = true) {
        val s = item(sel)?.sticky ?: return
        var changed = false
        val out = ArrayList<com.atlvscw.slivernotes.proto.Stroke>()
        for (st in s.strokesList) {
            val p = StrokeOps.points(st)
            val n = p.size / 2
            val reach = radius + st.width / 2f
            var any = false
            for (i in 0 until n) {
                if (hypot(p[i * 2] - x, p[i * 2 + 1] - y) <= reach) {
                    any = true
                    break
                }
            }
            if (!any) {
                out += st
                continue
            }
            changed = true
            if (whole) continue
            // The pieces the eraser did not reach.
            var start = -1
            for (i in 0..n) {
                val hit = i == n || hypot(p[i * 2] - x, p[i * 2 + 1] - y) <= reach
                if (!hit && start < 0) start = i
                if (hit && start >= 0) {
                    out += strokeOf(p, start, i, st.color, st.width, st.tool)
                    start = -1
                }
            }
        }
        if (!changed) return
        change(sel) { it.clearStrokes().addAllStrokes(out) }
    }

    /** The words typed inside the open sticky, one paragraph a line. Saved as they are typed. */
    fun setWords(sel: StickySel, text: String) {
        val paragraphs = text.split('\n').map { Paragraph.newBuilder().addRuns(Run.newBuilder().setText(it)).build() }
        change(sel) { it.clearParagraphs().addAllParagraphs(paragraphs) }
    }

    /** Delete (item 6.7): one Undo brings it back. */
    fun delete(sel: StickySel) {
        val list = items(sel.pageId) ?: return
        val at = list.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return
        val old = list[at]
        if (open?.same(sel.pageId, sel.itemId) == true) {
            lasso.reset()
            open = null
            openedItem = null
        }
        more = false
        selected = null
        hold = null
        InkPages.setPictures(session, sel.pageId, ArrayList(list).apply { removeAt(at) })
        InkHistory.of(session).record(listOf(PageDelta(sel.pageId, listOf(Placed(at, old)), emptyList())))
    }

    private fun newId(): Long {
        var id = 0L
        while (id == 0L) id = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        return id
    }

    companion object {
        /** The ink inside a sticky, in points. */
        const val INK_WIDTH = 1.4f
    }
}

/** A dragged sticky's bar in the pages list's pixels: its top left, its size, its color. */
class FloatingSticky(val itemId: Long, val x: Float, val y: Float, val w: Float, val h: Float, val color: Int)

/** The dragged sticky, above all the pages. Goes in the pages list's own box, over the list. */
@Composable
fun CarriedSticky(edit: StickyEdit) {
    val f = edit.floating ?: return
    Canvas(modifier = Modifier.fillMaxSize()) {
        translate(f.x, f.y) { drawBar(f.color, f.w, f.h) }
    }
}

/** The closed bar on a small page in the page panel (the designer). [scale] is pixels to the point. */
object StickyThumb {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: android.graphics.Canvas, items: List<Item>, scale: Float, ptPerDp: Float) {
        for (item in items) {
            if (item.kindCase != Item.KindCase.STICKY) continue
            val s = item.sticky
            val color = s.color.takeIf { it != 0 } ?: StickyLook.START
            val l = s.frame.x * scale
            val t = s.frame.y * scale
            val w = s.frame.w * scale
            val h = s.frame.h * scale
            val fold = minOf(9f * ptPerDp * scale, w / 4f, h / 3f)
            val body = android.graphics.Path().apply {
                moveTo(l + fold, t)
                lineTo(l + w, t)
                lineTo(l + w, t + h - fold)
                lineTo(l + w - fold, t + h)
                lineTo(l, t + h)
                lineTo(l, t + fold)
                close()
            }
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = color
            canvas.drawPath(body, paint)
            paint.color = StickyLook.fold(color)
            canvas.drawPath(android.graphics.Path().apply {
                moveTo(l, t + fold); lineTo(l + fold, t); lineTo(l + fold, t + fold); close()
            }, paint)
            canvas.drawPath(android.graphics.Path().apply {
                moveTo(l + w, t + h - fold); lineTo(l + w - fold, t + h); lineTo(l + w - fold, t + h - fold); close()
            }, paint)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = maxOf(1f, ptPerDp * scale)
            paint.color = StickyLook.edge(color)
            canvas.drawPath(body, paint)
        }
    }
}

/** A line just written: shown until the sticky on screen has [after] lines, when the saved one is there. */
private class PendingInk(val after: Int, val points: FloatArray, val color: Int, val width: Float, val glaze: Boolean = false)

/**
 * A Highlighter tool line inside a sticky (the designer, Build 316: it was not see-through). As on the page
 * (item 15), the Highlighter's and the Marker's lines lie behind the words and the other ink, so
 * whatever is under them still shows. Lines saved before this were all kept as Ballpoint lines
 * and stay where they were.
 */
private fun isGlaze(tool: String): Boolean = tool == Pens.HIGHLIGHTER || tool == Pens.MARKER

/** The words of a sticky, one line a paragraph. */
private fun wordsOf(s: StickyNote): String = s.paragraphsList.joinToString("\n") { p -> p.runsList.joinToString("") { it.text } }

/**
 * A tap off the stickies sets them down: the selected one loses its handles, the open one closes,
 * a menu goes. A pen touch does it at once (the pen then goes on as usual); a finger only on a
 * plain tap, so a finger can still scroll past. It uses up nothing.
 */
fun Modifier.stickyTapOff(edit: StickyEdit): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (edit.touchedAt == down.uptimeMillis) return@awaitEachGesture
        if (!edit.busy()) return@awaitEachGesture
        // The Lasso tool with a sticky open (the designer): the pen on the page may be picking
        // up handwriting to drag into the sticky, so the sticky stays open while the touch does
        // lasso work. It closes when the touch selected nothing and nothing was selected before.
        if (down.type == PointerType.Stylus && edit.lassoTool && edit.open != null) {
            val page = edit.pageLasso
            val had = page?.selected != null
            edit.lasso.clear()
            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.none { it.pressed }) break
            }
            if (!had && page?.selected == null && edit.open != null && edit.lasso.selected == null) edit.clear()
            return@awaitEachGesture
        }
        if (down.type == PointerType.Stylus || down.type == PointerType.Eraser) {
            edit.clear()
            return@awaitEachGesture
        }
        val slop = viewConfiguration.touchSlop
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) return@awaitEachGesture
            if (!c.pressed) break
        }
        if (edit.touchedAt != down.uptimeMillis) edit.clear()
    }
}

/** Marks every touch that lands here as a sticky's, so the pen and the tap off leave it alone. */
private fun Modifier.stickyOwned(edit: StickyEdit): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        edit.touchedAt = down.uptimeMillis
    }
}

/**
 * The stickies on one page, above everything on it. [editable] is false in Read mode and in a
 * note that cannot be changed: a sticky then only opens and closes. [fingerDraws] tells whether a
 * finger writes like the pen (Finger drawing on); [typeOn] whether the Keyboard tool is picked.
 */
@Composable
fun BoxScope.StickiesOnPage(
    edit: StickyEdit,
    page: NoteSession.PageInfo,
    widthPx: Int,
    editable: Boolean,
    fingerDraws: () -> Boolean,
    typeOn: () -> Boolean,
    /** The Eraser tool is picked, or the pen's side button may erase (the designer). */
    eraserOn: () -> Boolean = { false },
    sideErase: () -> Boolean = { false },
    /** The Highlighter tool is picked: ink inside a sticky is then its tip's color and width. */
    highlighterOn: () -> Boolean = { false },
) {
    val session = edit.session
    val version = InkPages.version(session.inkKey, page.id)
    var items by remember(session.inkKey, page.id) {
        mutableStateOf(InkPages.page(session.inkKey, page.id)?.itemsList?.filter { it.kindCase == Item.KindCase.STICKY } ?: emptyList())
    }
    LaunchedEffect(session.inkKey, page.id, version) {
        items = InkPages.load(session, page.id)?.itemsList?.filter { it.kindCase == Item.KindCase.STICKY } ?: emptyList()
    }
    if (items.isEmpty()) return
    val look = page.look
    val scale = widthPx.toFloat() / look.width
    var pageCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(modifier = Modifier.matchParentSize().onGloballyPositioned { pageCoords = it }) {
        val openSel = edit.open?.takeIf { it.pageId == page.id }
        for (item in items) {
            key(item.id) {
                if (openSel?.itemId != item.id) {
                    StickyBar(edit, page.id, item, look, scale, { pageCoords }, editable, fingerDraws)
                }
            }
        }
        if (openSel != null) {
            items.firstOrNull { it.id == openSel.itemId }?.let { item ->
                key(item.id, "open") { StickyOpen(edit, openSel, item, look, scale, editable, fingerDraws, typeOn, eraserOn, sideErase, highlighterOn) }
            }
            // Ink the lasso is dragging out of the open sticky, over the page (the designer).
            StickyLassoOnPage(edit.lasso, openSel, scale)
        }
        edit.hold?.takeIf { it.pageId == page.id }?.let { h ->
            items.firstOrNull { it.id == h.itemId }?.let { item -> StickyHoldMenu(edit, h, item, scale, look.width * scale) }
        }
    }
}

/** A closed sticky: its bar, and its corner handles while it is selected. */
@Composable
private fun StickyBar(
    edit: StickyEdit,
    pageId: String,
    item: Item,
    look: PageLook,
    scale: Float,
    pageCoords: () -> LayoutCoordinates?,
    editable: Boolean,
    fingerDraws: () -> Boolean,
) {
    DisposableEffect(Unit) {
        edit.shown.incrementAndGet()
        onDispose { edit.shown.decrementAndGet() }
    }
    val context = LocalContext.current
    val density = LocalDensity.current
    val ptPerDp = remember { Pens.ptPerDp(context) }
    val sticky = item.sticky
    val saved = floatArrayOf(sticky.frame.x, sticky.frame.y, sticky.frame.w, sticky.frame.h)
    // While it is moved or reshaped: where it is now, in points.
    // One state for the life of this sticky on screen. It was keyed on the item (remember(item)):
    // after the first move saved a new item, composition read a NEW state while the touch code,
    // started once per sticky, went on writing the OLD one, so every later drag stayed put and
    // jumped at the lift (tests).
    var draft by remember { mutableStateOf<FloatArray?>(null) }
    // The saved frame has caught up (a move or reshape was saved, or Undo): the draft is done.
    LaunchedEffect(item) { draft = null }
    var carried by remember { mutableStateOf(false) }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val f = draft ?: saved
    // Read inside the offset blocks, so the sticky and its handles follow the pen while it is dragged
    // (a test: it stayed put and jumped at the lift) and go back on Undo.
    val live by androidx.compose.runtime.rememberUpdatedState(f)
    val selected = edit.selected?.same(pageId, item.id) == true
    val color = sticky.color.takeIf { it != 0 } ?: StickyLook.START
    val minPt = StickyLook.MIN_DP * ptPerDp
    val maxPt = StickyLook.OPEN_DP * ptPerDp

    val pinnable = androidx.compose.ui.layout.LocalPinnableContainer.current
    val floats = edit.floating?.itemId == item.id

    /**
     * Let go: dragged across the pages, it goes to the page under its middle, pushed fully inside
     * it; otherwise it is saved where it was dragged on its own page.
     */
    fun drop(sel: StickySel, at: Offset?, from: FloatArray) {
        // [from] is the sticky's frame when the drag began (this is called from the touch code,
        // which outlives a composition, so nothing read here may be a composition's own value).
        val host = edit.host
        // Its middle picks the page, either scroll direction (item 93).
        val there = if (at != null) host?.pageAt?.invoke(Offset(at.x + from[2] * scale / 2f, at.y + from[3] * scale / 2f)) else null
        if (at == null || there == null) {
            edit.floating = null
            draft?.let { edit.setFrame(sel, it) }
            return
        }
        val to = there.page
        val s2 = there.widthPx.toFloat() / to.look.width
        val w = min(from[2] * scale / s2, to.look.width)
        val h = min(from[3] * scale / s2, to.look.height)
        val placed = floatArrayOf(
            (there.local.x / s2 - w / 2f).coerceIn(0f, max(0f, to.look.width - w)),
            (there.local.y / s2 - h / 2f).coerceIn(0f, max(0f, to.look.height - h)),
            w,
            h,
        )
        if (to.id != sel.pageId) {
            edit.moveToPage(sel, to.id, placed)
        } else {
            draft = placed
            edit.setFrame(sel, placed)
        }
        edit.floating = null
    }

    fun onPage(c: LayoutCoordinates?, local: Offset): Offset? {
        val pc = pageCoords() ?: return null
        val me = c ?: return null
        return pc.localPositionOf(me, local)
    }

    Box(
        modifier = Modifier
            .offset { IntOffset((live[0] * scale).roundToInt(), (live[1] * scale).roundToInt()) }
            .size(with(density) { (f[2] * scale).toDp() }, with(density) { (f[3] * scale).toDp() })
            .then(if (carried) Modifier.shadow(8.dp) else Modifier)
            .onGloballyPositioned { coords = it }
            .pointerInput(item.id, editable, scale) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    val type = down.type
                    // With Finger drawing on, a finger never selects, opens or moves a sticky
                    // (the designer, Build 336: "Let's just turn off finger" for pictures and
                    // stickies). The touch is used up, as the pen's drag across a sticky is.
                    if (type == PointerType.Touch && fingerDraws()) {
                        edit.touchedAt = down.uptimeMillis
                        down.consume()
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    val penLike = type == PointerType.Stylus || type == PointerType.Eraser
                    // A touch of no known kind (another app's pointer) counts as a finger (item 582).
                    if (!penLike && type != PointerType.Touch && type != PointerType.Unknown) return@awaitEachGesture
                    val sel = StickySel(pageId, item.id)
                    val grab = editable && edit.selected?.same(pageId, item.id) == true &&
                        edit.item(sel)?.sticky?.locked() == false
                    // A selected sticky owns the touch from the start, pen or finger, the way a
                    // selected picture does.
                    if (penLike || grab) edit.touchedAt = down.uptimeMillis
                    down.consume()
                    draft = null
                    val startOnPage = onPage(coords, down.position) ?: return@awaitEachGesture
                    val slop = viewConfiguration.touchSlop
                    var moved = false
                    var lifted = false
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) {
                                moved = true
                                // A drag on a selected sticky is the sticky's from its first move
                                // (a second test): left unused, that move started the
                                // page's own scroll, and the sticky stayed put until the lift.
                                if (grab) event.changes.forEach { it.consume() }
                                break
                            }
                            if (!c.pressed) {
                                lifted = true
                                c.consume()
                                break
                            }
                        }
                    }
                    val now = edit.item(sel)?.sticky ?: return@awaitEachGesture
                    val wasSelected = edit.selected?.same(pageId, item.id) == true
                    if (lifted) {
                        edit.touchedAt = down.uptimeMillis
                        // A tap: selects it; a second tap, or one on a sticky locked in place, opens it.
                        if (!editable || now.locked() || wasSelected) edit.openIt(pageId, item.id) else edit.select(pageId, item.id)
                        return@awaitEachGesture
                    }
                    val from = floatArrayOf(now.frame.x, now.frame.y, now.frame.w, now.frame.h)
                    // Drags its middle to move it (selected, or after a long-press).
                    // Dragged, the sticky is drawn above all the pages and measured in the pages
                    // list's own pixels, so it can be let go on another page (the designer), the
                    // way a picture is. Its own page is kept in the list meanwhile, and the pages
                    // scroll when it is held near the top or bottom of the screen.
                    var dropAt: Offset? = null
                    suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.carry(): Boolean {
                        var went = false
                        val host = edit.host
                        val list0 = host?.listCoords
                        val page0 = pageCoords()
                        val me0 = coords
                        val across = list0 != null && page0 != null && me0 != null && list0.isAttached && page0.isAttached && me0.isAttached
                        val tl0 = if (across) list0!!.localPositionOf(page0!!, Offset(from[0] * scale, from[1] * scale)) else Offset.Zero
                        val f0 = if (across) list0!!.localPositionOf(me0!!, down.position) else Offset.Zero
                        val pin = if (across) pinnable?.pin() else null
                        val wPx = from[2] * scale
                        val hPx = from[3] * scale
                        val barColor = now.color.takeIf { it != 0 } ?: StickyLook.START
                        try {
                            while (across) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) {
                                    c.consume()
                                    break
                                }
                                val list = host?.listCoords
                                val me = coords
                                if (list == null || me == null || !list.isAttached || !me.isAttached) continue
                                val f = list.localPositionOf(me, c.position)
                                if (!went && (f - f0).getDistance() <= slop) continue
                                went = true
                                event.changes.forEach { it.consume() }
                                // Never past the page's sides; up and down it may go onto any page.
                                // Horizontal (item 93): free sideways, never past the top or bottom.
                                val at = if (PageAxis.horizontal) {
                                    Offset(tl0.x + f.x - f0.x, (tl0.y + f.y - f0.y).coerceIn(0f, max(0f, list.size.height - hPx)))
                                } else {
                                    Offset((tl0.x + f.x - f0.x).coerceIn(0f, max(0f, list.size.width - wPx)), tl0.y + f.y - f0.y)
                                }
                                dropAt = at
                                edit.floating = FloatingSticky(item.id, at.x, at.y, wPx, hPx, barColor)
                                val edge = 56.dp.toPx()
                                val along = if (PageAxis.horizontal) f.x else f.y
                                val end = if (PageAxis.horizontal) list.size.width else list.size.height
                                // 56 dp on the screen at any zoom (these points are the pages' own).
                                val zone = edge / (host?.zoomNow?.invoke() ?: 1f).coerceAtLeast(0.01f)
                                host?.edgeDir = when {
                                    along < zone -> -1
                                    along > end - zone -> 1
                                    else -> 0
                                }
                            }
                        } finally {
                            host?.edgeDir = 0
                            pin?.release()
                        }
                        if (across) return went
                        while (true) {
                            // Read first and used up whole, like a selected picture's drag, so
                            // nothing above (the page's scroll, the pen) acts on it.
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) {
                                c.consume()
                                break
                            }
                            val at = onPage(coords, c.position) ?: continue
                            val dx = (at.x - startOnPage.x) / scale
                            val dy = (at.y - startOnPage.y) / scale
                            if (!went && hypot(dx * scale, dy * scale) <= slop) continue
                            went = true
                            event.changes.forEach { it.consume() }
                            draft = floatArrayOf(
                                (from[0] + dx).coerceIn(0f, max(0f, look.width - from[2])),
                                (from[1] + dy).coerceIn(0f, max(0f, look.height - from[3])),
                                from[2],
                                from[3],
                            )
                        }
                        return went
                    }
                    if (moved) {
                        if (editable && wasSelected && !now.locked()) {
                            edit.touchedAt = down.uptimeMillis
                            carry()
                            drop(sel, dropAt, from)
                        } else if (penLike) {
                            // The pen dragged across a sticky that is not selected: nothing happens.
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                        return@awaitEachGesture
                    }
                    // A long-press: drag to move it, or let go for its menu (items 6.4, 6.5).
                    edit.touchedAt = down.uptimeMillis
                    if (!editable) {
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    if (now.locked()) {
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        edit.finishOpen()
                        edit.selected = null
                        edit.hold = sel
                        return@awaitEachGesture
                    }
                    carried = true
                    val went = carry()
                    carried = false
                    if (went) {
                        drop(sel, dropAt, from)
                    } else {
                        edit.finishOpen()
                        edit.selected = null
                        edit.hold = sel
                    }
                }
            },
    ) {
        // While it is dragged it is drawn above the pages (CarriedSticky), not here.
        if (!floats) Canvas(modifier = Modifier.fillMaxSize()) { drawBar(color) }
    }
    if (selected && editable && !sticky.locked() && !floats) {
        // The four corner handles (item 6.6): drag one to reshape; the opposite corner stays.
        for (corner in 0 until 4) {
            var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
            Box(
                modifier = Modifier
                    .offset {
                        val half = 18.dp.roundToPx()
                        val cx = live[0] + if (corner == 1 || corner == 3) live[2] else 0f
                        val cy = live[1] + if (corner >= 2) live[3] else 0f
                        IntOffset((cx * scale).roundToInt() - half, (cy * scale).roundToInt() - half)
                    }
                    .size(36.dp)
                    .onGloballyPositioned { handleCoords = it }
                    .pointerInput(item.id, corner, scale) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            edit.touchedAt = down.uptimeMillis
                            down.consume()
                            // With Finger drawing on, a finger does not reshape it either.
                            if (down.type == PointerType.Touch && fingerDraws()) {
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                                return@awaitEachGesture
                            }
                            val sel = StickySel(pageId, item.id)
                            val now = edit.item(sel)?.sticky ?: return@awaitEachGesture
                            val l0 = now.frame.x
                            val t0 = now.frame.y
                            val r0 = l0 + now.frame.w
                            val b0 = t0 + now.frame.h
                            draft = null
                            val start = onPage(handleCoords, down.position) ?: return@awaitEachGesture
                            while (true) {
                                val event = awaitPointerEvent()
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                c.consume()
                                val at = onPage(handleCoords, c.position) ?: continue
                                val dx = (at.x - start.x) / scale
                                val dy = (at.y - start.y) / scale
                                var l = l0
                                var t = t0
                                var r = r0
                                var b = b0
                                // Never wider or taller than the open square (the designer).
                                if (corner == 0 || corner == 2) {
                                    l = (l0 + dx).coerceIn(max(0f, r0 - maxPt), r0 - minPt)
                                } else {
                                    r = (r0 + dx).coerceIn(l0 + minPt, min(look.width, l0 + maxPt))
                                }
                                if (corner < 2) {
                                    t = (t0 + dy).coerceIn(max(0f, b0 - maxPt), b0 - minPt)
                                } else {
                                    b = (b0 + dy).coerceIn(t0 + minPt, min(look.height, t0 + maxPt))
                                }
                                draft = floatArrayOf(l, t, r - l, b - t)
                            }
                            draft?.let { edit.setFrame(sel, it) }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(StickyViolet)
                        .border(2.dp, Color.White),
                )
            }
        }
    }
}

/** The closed bar: the sticky's color, a thin edge, folded corners at the top left and bottom right (look B). */
private fun DrawScope.drawBar(color: Int, w: Float = size.width, h: Float = size.height) {
    val fold = minOf(9.dp.toPx(), w / 4f, h / 3f)
    val body = Path().apply {
        moveTo(fold, 0f)
        lineTo(w, 0f)
        lineTo(w, h - fold)
        lineTo(w - fold, h)
        lineTo(0f, h)
        lineTo(0f, fold)
        close()
    }
    val edge = Color(StickyLook.edge(color))
    drawPath(body, Color(color))
    drawPath(body, edge, style = Stroke(1.dp.toPx()))
    val foldColor = Color(StickyLook.fold(color))
    val tl = Path().apply {
        moveTo(0f, fold)
        lineTo(fold, 0f)
        lineTo(fold, fold)
        close()
    }
    val br = Path().apply {
        moveTo(w, h - fold)
        lineTo(w - fold, h)
        lineTo(w - fold, h - fold)
        close()
    }
    for (p in listOf(tl, br)) {
        drawPath(p, foldColor)
        drawPath(p, edge, style = Stroke(0.8.dp.toPx()))
    }
}

/** The open sticky: the 320 x 320 dp square with its ink, its words and its 3-dot menu (items 6.2, 6.7). */
@Composable
private fun StickyOpen(
    edit: StickyEdit,
    sel: StickySel,
    item: Item,
    look: PageLook,
    scale: Float,
    editable: Boolean,
    fingerDraws: () -> Boolean,
    typeOn: () -> Boolean,
    eraserOn: () -> Boolean,
    sideErase: () -> Boolean,
    highlighterOn: () -> Boolean,
) {
    DisposableEffect(Unit) {
        edit.shown.incrementAndGet()
        onDispose { edit.shown.decrementAndGet() }
    }
    val context = LocalContext.current
    val density = LocalDensity.current
    val ptPerDp = remember { Pens.ptPerDp(context) }
    val sticky = item.sticky
    val color = sticky.color.takeIf { it != 0 } ?: StickyLook.START
    val inside = sticky.locked() || !editable
    // The Lasso inside the sticky (the designer; ui/StickyLasso.kt). What it just saved is drawn
    // until the sticky shown here has caught up; the lines it carries are drawn by the lasso.
    val lasso = edit.lasso
    val inkLines = lasso.linesToDraw(sticky.strokesList)
    val carriedLines = lasso.hidden(sel)
    LaunchedEffect(sticky) { lasso.caughtUp(sticky.strokesList) }
    val lassoing = edit.lassoTool
    LaunchedEffect(lassoing, inside) { if (!lassoing || inside) lasso.clear() }
    // The square in points; it stays inside the page.
    val side = StickyLook.OPEN_DP * ptPerDp
    val x = sticky.frame.x.coerceIn(0f, max(0f, look.width - side))
    val y = sticky.frame.y.coerceIn(0f, max(0f, look.height - side))
    // Where the square is on its page, for ink dragged out of it or into it.
    lasso.side = side
    lasso.originX = x
    lasso.originY = y
    lasso.pageW = look.width
    lasso.pageH = look.height
    lasso.accepts = !inside
    // Ink dragged out stays drawn where it was let go until the page's picture shows it.
    val leaving = lasso.leaving
    LaunchedEffect(leaving) {
        if (leaving != null) {
            kotlinx.coroutines.withTimeoutOrNull(600) {
                androidx.compose.runtime.snapshotFlow { InkPages.version(edit.session.inkKey, leaving.sel.pageId) }.first { it > leaving.version }
                repeat(3) { androidx.compose.runtime.withFrameNanos { } }
            }
            if (lasso.leaving === leaving) lasso.leaving = null
        }
    }
    val openAt by androidx.compose.runtime.rememberUpdatedState(floatArrayOf(x, y))
    val sidePx = side * scale
    // The words and the cursor; a tap puts the cursor where it lands (the designer).
    var field by remember(sel.itemId) { mutableStateOf(TextFieldValue(wordsOf(sticky))) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val textPadPx = with(density) { 12.dp.toPx() }
    val settings = remember { AppSettings(context) }
    // The ink inside is the pen as it is picked now: its color and its width (the designer).
    fun inkOf(tip: String?): Pair<Int, Float> {
        val pen = tip ?: when (settings.lastPen) {
            Pens.FOUNTAIN -> Pens.FOUNTAIN
            Pens.CALLIGRAPHY -> Pens.CALLIGRAPHY
            Pens.PENCIL -> Pens.PENCIL
            Pens.BRUSH -> Pens.BRUSH
            else -> Pens.BALLPOINT
        }
        val level = settings.penLevel(pen).let {
            when (pen) {
                Pens.PENCIL -> Pens.pencilLevel(Pens.pencilSize(it))
                Pens.BRUSH -> Pens.brushLevel(Pens.brushSize(it))
                else -> it
            }
        }
        val width = if (pen == Pens.BRUSH) BrushInk.widthPt(level, ptPerDp) else Pens.widthDp(pen, level) * ptPerDp
        val rgb = settings.penColor(pen) and 0x00FFFFFF
        val alpha = when {
            tip != null -> (settings.tipOpacity(tip) * 255f / 100f).roundToInt()
            pen == Pens.PENCIL -> (settings.pencilOpacity.coerceIn(10, 100) * 255f / 100f).roundToInt()
            pen == Pens.BRUSH -> (settings.brushOpacity.coerceIn(1, 100) * 255f / 100f).roundToInt()
            else -> 255
        }
        return (rgb or (alpha shl 24)) to ((width * 100f).roundToInt() / 100f).coerceAtLeast(0.2f)
    }
    fun inkNow(): Pair<Int, Float> {
        val tip = if (highlighterOn()) settings.highlighterTip else null
        return inkOf(tip)
    }
    // The tool the line is saved as: the Highlighter tool's tip, or a plain line.
    fun toolNow(): String = if (highlighterOn()) settings.highlighterTip else Pens.BALLPOINT
    // The eraser as it is set: the stroke eraser takes whole lines, the area eraser its own size.
    fun eraseAt(x: Float, y: Float) {
        val whole = settings.eraserMode == Eraser.STROKE
        val radius = if (whole) Eraser.STROKE_TIP_DP * ptPerDp else Eraser.diameterDp(settings.eraserSize) * ptPerDp / 2f
        edit.eraseInk(sel, x, y, radius, whole)
    }
    var liveInk by remember { mutableStateOf(StickyLook.INK to StickyEdit.INK_WIDTH) }
    var liveGlaze by remember { mutableStateOf(false) }
    // Lines just finished, drawn until the saved sticky shown here has caught up with them
    // (a test: a line blinked off for a moment when the pen lifted).
    var pending by remember { mutableStateOf<List<PendingInk>>(emptyList()) }
    var live by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    DisposableEffect(Unit) { onDispose { focusManager.clearFocus() } }
    // The keyboard is for the Keyboard tool only (the designer: a finger touch brought it up and
    // it stayed up while the pen wrote). Any other tool puts it away.
    val typing = typeOn()
    LaunchedEffect(typing) {
        if (!typing) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    // The words, about 13 points tall on the page.
    val textSp = with(density) { (13f * scale / fontScale).toDp().value }.sp
    Box(
        modifier = Modifier
            .offset { IntOffset((openAt[0] * scale).roundToInt(), (openAt[1] * scale).roundToInt()) }
            .size(with(density) { sidePx.toDp() })
            .stickyOwned(edit)
            .shadow(6.dp)
            .background(Color(color))
            .border(1.dp, Color(StickyLook.edge(color))),
    ) {
        // The Highlighter's lines, under the words and the other ink (item 15).
        Canvas(modifier = Modifier.fillMaxSize()) {
            for ((i, st) in inkLines.withIndex()) {
                if (!isGlaze(st.tool)) continue
                if (carriedLines != null && i in carriedLines) continue
                drawInk(StrokeOps.points(st), scale, st.width, Color(st.color))
            }
            for (pi in pending) {
                if (pi.glaze && pi.after > sticky.strokesCount) drawInk(pi.points, scale, pi.width, Color(pi.color))
            }
            if (live.isNotEmpty() && liveGlaze) {
                val p = FloatArray(live.size * 2)
                live.forEachIndexed { i, o ->
                    p[i * 2] = o.x
                    p[i * 2 + 1] = o.y
                }
                drawInk(p, scale, liveInk.second, Color(liveInk.first))
            }
        }
        BasicTextField(
            value = field,
            onValueChange = {
                val typed = it.text != field.text
                field = it
                if (typed) edit.setWords(sel, it.text)
            },
            onTextLayout = { textLayout = it },
            readOnly = inside,
            textStyle = TextStyle(color = Color(StickyLook.INK), fontSize = textSp),
            // The same bright violet as the cursor on the page (the designer, Build 316: it was black).
            cursorBrush = SolidColor(Color(0xFF7319FF)),
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, top = 12.dp, end = 48.dp, bottom = 12.dp)
                .focusRequester(focus),
        )
        // The ink, drawn over the words; the pen writes here.
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(sel.itemId, inside, scale) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        edit.touchedAt = down.uptimeMillis
                        down.consume()
                        edit.more = false
                        val type = down.type
                        val writes = !inside && !typeOn() && !eraserOn() &&
                            (type == PointerType.Stylus || (type == PointerType.Touch && fingerDraws()))
                        // The Eraser tool, the pen's side button and its eraser end all erase the
                        // ink inside (the designer: the eraser did nothing on a sticky's drawing).
                        val penOrDrawingFinger = type == PointerType.Stylus || (type == PointerType.Touch && fingerDraws())
                        val buttons = currentEvent.motionEvent?.buttonState ?: 0
                        val side = type == PointerType.Stylus && sideErase() && buttons and (
                            android.view.MotionEvent.BUTTON_STYLUS_PRIMARY or android.view.MotionEvent.BUTTON_STYLUS_SECONDARY or
                                android.view.MotionEvent.BUTTON_SECONDARY
                            ) != 0
                        val erases = type == PointerType.Eraser || side || (eraserOn() && penOrDrawingFinger)
                        if (erases && !inside) {
                            lasso.clear()
                            pending = emptyList()
                            eraseAt(down.position.x / scale, down.position.y / scale)
                            while (true) {
                                val event = awaitPointerEvent()
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                c.consume()
                                if (!c.pressed) break
                                for (h in c.historical) eraseAt(h.position.x / scale, h.position.y / scale)
                                eraseAt(c.position.x / scale, c.position.y / scale)
                            }
                            return@awaitEachGesture
                        }
                        // The Lasso tool selects the ink inside instead of writing (the designer).
                        if (writes && edit.lassoTool) {
                            pending = emptyList()
                            stickyLassoTouch(down, lasso, sel, scale, settings) { edit.item(sel)?.sticky?.strokesList ?: emptyList() }
                            return@awaitEachGesture
                        }
                        if (writes) {
                            lasso.clear()
                            val ink = inkNow()
                            val tool = toolNow()
                            liveInk = ink
                            liveGlaze = isGlaze(tool)
                            val pts = ArrayList<Offset>()
                            pts += Offset(down.position.x / scale, down.position.y / scale)
                            live = pts.toList()
                            while (true) {
                                val event = awaitPointerEvent()
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                c.consume()
                                for (h in c.historical) pts += Offset(h.position.x / scale, h.position.y / scale)
                                pts += Offset(c.position.x / scale, c.position.y / scale)
                                live = pts.toList()
                                if (!c.pressed) break
                            }
                            edit.addInk(sel, pts, ink.first, ink.second, tool)
                            val count = edit.item(sel)?.sticky?.strokesCount ?: 0
                            val flat = FloatArray(pts.size * 2)
                            pts.forEachIndexed { i, o ->
                                flat[i * 2] = o.x
                                flat[i * 2 + 1] = o.y
                            }
                            pending = (pending + PendingInk(count, flat, ink.first, ink.second, isGlaze(tool))).takeLast(12)
                            live = emptyList()
                            return@awaitEachGesture
                        }
                        // A tap that does not write: the words get the keyboard (unless locked).
                        val slop = viewConfiguration.touchSlop
                        var tap = true
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            if ((c.position - down.position).getDistance() > slop) tap = false
                            if (!c.pressed) break
                        }
                        // A finger tap off the lasso's selection ends it (item 39).
                        if (tap && lasso.selected != null) {
                            val b = lasso.selected?.box
                            val px = down.position.x / scale
                            val py = down.position.y / scale
                            if (b == null || px < b[0] || px > b[2] || py < b[1] || py > b[3]) lasso.clear()
                        }
                        if (tap && !inside && typeOn()) {
                            // The Keyboard tool: the cursor goes where the tap landed.
                            textLayout?.let { lay ->
                                val at = lay.getOffsetForPosition(Offset(down.position.x - textPadPx, down.position.y - textPadPx))
                                field = field.copy(selection = TextRange(at.coerceIn(0, field.text.length)))
                            }
                            focus.requestFocus()
                            keyboard?.show()
                        }
                    }
                },
        ) {
            for ((i, st) in inkLines.withIndex()) {
                if (isGlaze(st.tool)) continue
                if (carriedLines != null && i in carriedLines) continue
                val p = StrokeOps.points(st)
                drawInk(p, scale, st.width, Color(st.color))
            }
            for (pi in pending) {
                if (!pi.glaze && pi.after > sticky.strokesCount) drawInk(pi.points, scale, pi.width, Color(pi.color))
            }
            if (live.isNotEmpty() && !liveGlaze) {
                val p = FloatArray(live.size * 2)
                live.forEachIndexed { i, o ->
                    p[i * 2] = o.x
                    p[i * 2 + 1] = o.y
                }
                drawInk(p, scale, liveInk.second, Color(liveInk.first))
            }
            drawStickyLasso(lasso, sel, scale)
        }
        StickyLassoOverlay(lasso, sel, scale) { edit.host?.zoomNow?.invoke() ?: 1f }
        if (editable) {
            // The 3-dot button at the top right (item 6.7).
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(SliverColors.SliverPurple)
                    .clickable { edit.more = !edit.more },
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.MoreVertical, contentDescription = "Sticky note menu", tint = Color.White, modifier = Modifier.size(20.dp))
            }
            if (edit.more) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 44.dp, end = 8.dp)
                        .width(190.dp)
                        .shadow(6.dp, RoundedCornerShape(10.dp))
                        .clip(RoundedCornerShape(10.dp))
                        .background(StickyMenuFill),
                ) {
                    if (sticky.locked()) {
                        StickyMenuRow(StickyIcons.Unlocked, "Unlock") { edit.setLocked(sel, false) }
                    } else {
                        StickyMenuRow(StickyIcons.Locked, "Lock") { edit.setLocked(sel, true) }
                    }
                    StickyMenuRow(SliverIcons.Palette, "Change color") {
                        edit.more = false
                        edit.colorFor = sel
                    }
                    StickyMenuRow(SliverIcons.Trash, "Delete") { edit.delete(sel) }
                }
            }
        }
    }
}

/** Ink inside the open square: [p] in points from its top left, [k] pixels to the point, [widthPt] its width. */
private fun DrawScope.drawInk(p: FloatArray, k: Float, widthPt: Float, color: Color) {
    if (p.isEmpty()) return
    val widthPx = widthPt * k
    if (p.size == 2) {
        drawCircle(color, radius = widthPx / 2f, center = Offset(p[0] * k, p[1] * k))
        return
    }
    val path = Path().apply {
        moveTo(p[0] * k, p[1] * k)
        var i = 2
        while (i + 1 < p.size) {
            lineTo(p[i] * k, p[i + 1] * k)
            i += 2
        }
    }
    drawPath(path, color, style = Stroke(widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/**
 * The long-press menu of a closed sticky: the same menu as its 3-dot button (the designer):
 * Lock or Unlock, Change color, Delete.
 */
@Composable
private fun StickyHoldMenu(edit: StickyEdit, sel: StickySel, item: Item, scale: Float, pageWidthPx: Float) {
    val f = item.sticky.frame
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.toPx() }
    val menuH = with(density) { (44.dp * 3).toPx() }
    val above = f.y * scale - menuH - gap
    val top = if (above >= 0f) above else (f.y + f.h) * scale + gap
    // Kept on the page when the sticky sits near the right edge.
    val left = (f.x * scale).coerceAtMost(pageWidthPx - with(density) { 190.dp.toPx() }).coerceAtLeast(0f)
    val menuAt by androidx.compose.runtime.rememberUpdatedState(floatArrayOf(left, top))
    Column(
        modifier = Modifier
            .offset { IntOffset(menuAt[0].roundToInt(), menuAt[1].roundToInt()) }
            .stickyOwned(edit)
            .width(190.dp)
            .shadow(6.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(StickyMenuFill),
    ) {
        if (item.sticky.locked()) {
            StickyMenuRow(StickyIcons.Unlocked, "Unlock") { edit.setLocked(sel, false) }
        } else {
            StickyMenuRow(StickyIcons.Locked, "Lock") { edit.setLocked(sel, true) }
        }
        StickyMenuRow(SliverIcons.Palette, "Change color") {
            edit.hold = null
            edit.colorFor = sel
        }
        StickyMenuRow(SliverIcons.Trash, "Delete") { edit.delete(sel) }
    }
}

@Composable
private fun StickyMenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = StickyMenuWords, modifier = Modifier.size(20.dp))
        Text(label, color = StickyMenuWords, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Lock and Unlock symbols for the sticky menus. */
private object StickyIcons {
    private fun line(name: String, draw: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
        }.build()

    val Locked = line("sticky_lock") {
        moveTo(6f, 11f); lineTo(18f, 11f); lineTo(18f, 20f); lineTo(6f, 20f); close()
        moveTo(8.5f, 11f); lineTo(8.5f, 8f); arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f); lineTo(15.5f, 11f)
    }

    val Unlocked = line("sticky_unlock") {
        moveTo(6f, 11f); lineTo(18f, 11f); lineTo(18f, 20f); lineTo(6f, 20f); close()
        moveTo(8.5f, 11f); lineTo(8.5f, 8f); arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f); lineTo(15.5f, 6.5f)
    }
}
