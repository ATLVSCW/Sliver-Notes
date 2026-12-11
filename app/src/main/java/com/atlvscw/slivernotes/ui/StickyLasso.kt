package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.Pens
import androidx.compose.foundation.layout.fillMaxSize
import com.atlvscw.slivernotes.note.StrokeClipboard
import com.atlvscw.slivernotes.note.StrokeOps
import com.atlvscw.slivernotes.note.WidthColor
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Stroke as InkLine
import com.atlvscw.slivernotes.storage.AppSettings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The Lasso inside an open sticky (the designer, Build 317: "The lasso draws in a sticky instead
 * of lassos", and it should have "all the other features of the lasso"). With the Lasso tool
 * picked, the pen (or a finger with Finger drawing on) inside the open sticky draws the dashed
 * loop or the rectangle, or taps a line, exactly as on the page (items 28 to 39): the picked
 * lines get the emerald glow, the bright violet box with its 4 corner handles and the rotate
 * knob; a drag inside the box moves them (their old place a 20% ghost), a corner resizes, the
 * knob turns with the angle pill; the menu has Cut, Copy, Delete, Change style and, under its
 * 3 dots, Paste (a copy beside the selection).
 *
 * What is the sticky's own:
 * 1. It picks up the sticky's ink only, never its typed words, and the ink stays inside the
 *    square: a move stops at the square's edges.
 * 2. No Bake ink: that puts strokes into a page's deepest layer, and a sticky has none.
 * 3. Copy and Cut put the lines on the same clipboard as the page's lasso, so the + menu's Paste
 *    puts them on the page.
 * 4. The rotate knob sits under the box when there is no room for it above inside the square.
 * 5. Like everything done in an open sticky, the changes are saved as they go and are one Undo
 *    step when it closes.
 *
 * The sticky's lines have no IDs of their own, so the selection is kept by their places in the
 * sticky's list and checked against the lines themselves before every change. This file is the
 * sticky's own copy of the lasso: nothing here is shared with the page's lasso but the pure
 * helpers in StrokeOps and WidthColor, which it does not change.
 */

/** The lines the lasso holds in the sticky [sel]: their places in its list, the lines, the box in points. */
class StickyInkSel(val sel: StickySel, val idx: List<Int>, val lines: List<InkLine>, val box: FloatArray)

/**
 * The selection while a drag carries it: the point ([pivotX], [pivotY]) in points sits at itself
 * moved by ([dx], [dy]), and the lines are turned by [turn] degrees and sized by [size] about it.
 */
class StickyCarry(
    val pivotX: Float,
    val pivotY: Float,
    val dx: Float = 0f,
    val dy: Float = 0f,
    val turn: Float = 0f,
    val size: Float = 1f,
    val pill: String? = null,
)

class StickyLasso(private val edit: StickyEdit) {
    var selected by mutableStateOf<StickyInkSel?>(null)

    /** The loop as it is drawn, in points from the square's top left (x and y in turn). */
    var loop by mutableStateOf<FloatArray?>(null)
    var loopRect = false

    var carry by mutableStateOf<StickyCarry?>(null)

    /** While a move carries the lines: their old place shows at 20% (item 36). */
    var ghost by mutableStateOf(false)

    /** A touch is on the selection: the handles and the menu hide. */
    var pressing by mutableStateOf(false)

    /** The menu's 3-dot list (Paste). */
    var more by mutableStateOf(false)

    /** True while the Change style panel is open (item 35): the menu hides. */
    var styling by mutableStateOf(false)

    /** The selection's box on the screen (window pixels), set where the menu is placed; for the Change style panel. */
    var screenBox by mutableStateOf<Rect?>(null)

    /** The open square's side in points, set by the open sticky. */
    var side = 0f

    /** Where the open square's top left is on its page, and the page's size, in points; set by the open sticky. */
    var originX = 0f
    var originY = 0f
    var pageW = 0f
    var pageH = 0f

    /** The open sticky can be written in (not locked, not Read mode): page handwriting may be dragged into it. */
    var accepts = false

    /**
     * Lines just dragged out onto the page: drawn where they were let go ([dx], [dy] from where
     * they were in the sticky, in points) until the page's picture, drawn again off the main
     * thread, has gone past [version] and shows them.
     */
    class Leaving(val sel: StickySel, val lines: List<InkLine>, val dx: Float, val dy: Float, val version: Int)

    var leaving by mutableStateOf<Leaving?>(null)

    /** Page handwriting has just come into the sticky [sel] at the places [idx]: shown at once, and selected. */
    fun arrived(sel: StickySel, base: List<InkLine>, now: List<InkLine>, idx: List<Int>) {
        shown = Shown((shown?.bases ?: emptyList()) + listOf(base), now)
        select(sel, idx)
    }

    /**
     * A move let go with the box's middle outside the square (the designer: "move the writing
     * inside a sticky onto the actual page"): the lines leave the sticky and go on its page where
     * they were let go, kept on the page, selected by the page's lasso. False when it cannot be done.
     */
    fun moveOut(dx: Float, dy: Float): Boolean {
        val s = selected ?: return false
        val cur = valid(s.sel) ?: return false
        val list = lines(cur.sel) ?: return false
        val page = edit.pageLasso ?: return false
        if (pageW <= 0f || pageH <= 0f) return false
        val w = cur.box[2] - cur.box[0]
        val h = cur.box[3] - cur.box[1]
        val l = (originX + cur.box[0] + dx).coerceIn(min(0f, pageW - w), max(0f, pageW - w))
        val t = (originY + cur.box[1] + dy).coerceIn(min(0f, pageH - h), max(0f, pageH - h))
        val mx = l - cur.box[0]
        val my = t - cur.box[1]
        val items = cur.lines.mapIndexed { k, line -> StrokeOps.moved(wrap(k, line), mx, my, StrokeOps.newId()) }
        val gone = cur.idx.toHashSet()
        val remaining = list.filterIndexed { i, _ -> i !in gone }
        val version = InkPages.version(edit.session.inkKey, cur.sel.pageId)
        if (!edit.inkToPage(cur.sel, remaining, items)) return false
        shown = Shown((shown?.bases ?: emptyList()) + listOf(list), remaining)
        leaving = Leaving(cur.sel, cur.lines, mx - originX, my - originY, version)
        clear()
        page.select(cur.sel.pageId, items.map { it.id })
        return true
    }

    /**
     * What the lasso just saved. The open sticky is drawn from a copy of the page's items that
     * catches up a moment later; until it has, [now] is drawn in its place, so nothing flashes
     * back to where it was. [bases] are the lists the copy may still be showing.
     */
    class Shown(val bases: List<List<InkLine>>, val now: List<InkLine>)

    var shown by mutableStateOf<Shown?>(null)

    /** The sticky's lines to draw: what was just saved while the copy [fromItem] is still behind. */
    fun linesToDraw(fromItem: List<InkLine>): List<InkLine> {
        val s = shown ?: return fromItem
        return if (s.bases.any { it == fromItem }) s.now else fromItem
    }

    /** The copy [fromItem] has changed: once it is no longer behind, [shown] is done. */
    fun caughtUp(fromItem: List<InkLine>) {
        val s = shown ?: return
        if (s.bases.none { it == fromItem }) shown = null
    }

    private fun lines(sel: StickySel): List<InkLine>? = edit.item(sel)?.sticky?.strokesList

    private fun wrap(i: Int, line: InkLine): Item = Item.newBuilder().setId(i + 1L).setStroke(line).build()

    /** Saves [out] as the sticky's lines. */
    private fun write(sel: StickySel, out: List<InkLine>) {
        val base = lines(sel) ?: return
        if (base == out) return
        edit.change(sel) { it.clearStrokes().addAllStrokes(out) }
        shown = Shown((shown?.bases ?: emptyList()) + listOf(base), out)
    }

    /** The selection, if its lines are still where it has them; otherwise it ends. */
    fun valid(sel: StickySel): StickyInkSel? {
        val s = selected ?: return null
        val list = lines(sel)
        if (list == null || !s.sel.same(sel.pageId, sel.itemId) || s.idx.indices.any { list.getOrNull(s.idx[it]) != s.lines[it] }) {
            clear()
            return null
        }
        return s
    }

    /** Selects the lines at [idx] of the sticky [sel]; nothing selected when there are none. */
    fun select(sel: StickySel, idx: List<Int>) {
        more = false
        val list = lines(sel)
        val picked = idx.filter { list != null && it in list.indices }.distinct().sorted()
        if (list == null || picked.isEmpty()) {
            clear()
            return
        }
        val box = StrokeOps.box(picked.map { wrap(it, list[it]) })
        if (box == null) {
            clear()
            return
        }
        selected = StickyInkSel(sel, picked, picked.map { list[it] }, box)
    }

    /** Ends the selection (item 39): a touch off it, another tool, Back, the sticky closing. */
    fun clear() {
        endStyle()
        styling = false
        screenBox = null
        selected = null
        loop = null
        carry = null
        ghost = false
        pressing = false
        more = false
    }

    /** The sticky closed or was deleted: nothing of the lasso is left. */
    fun reset() {
        clear()
        shown = null
        leaving = null
    }

    /** The places of the lines not drawn in their own place now: the ones being carried. */
    fun hidden(sel: StickySel): Set<Int>? {
        val s = selected ?: return null
        if (carry == null || !s.sel.same(sel.pageId, sel.itemId)) return null
        return s.idx.toHashSet()
    }

    /** Delete (item 34). */
    fun delete() {
        val s = selected ?: return
        val cur = valid(s.sel) ?: return
        val list = lines(cur.sel) ?: return
        val gone = cur.idx.toHashSet()
        write(cur.sel, list.filterIndexed { i, _ -> i !in gone })
        clear()
    }

    /** Copy (item 34): the lines go on the lasso's clipboard, so the + menu's Paste puts them on the page. */
    fun copy() {
        val s = selected ?: return
        val cur = valid(s.sel) ?: return
        StrokeClipboard.put(cur.lines.map { Item.newBuilder().setId(StrokeOps.newId()).setStroke(it).build() })
        more = false
        edit.message("Copied")
    }

    /** Cut (item 34): copied, then deleted. */
    fun cut() {
        val s = selected ?: return
        val cur = valid(s.sel) ?: return
        StrokeClipboard.put(cur.lines.map { Item.newBuilder().setId(StrokeOps.newId()).setStroke(it).build() })
        delete()
        edit.message("Cut")
    }

    /** How far the box [b] may go by ([dx], [dy]) and stay inside the square. */
    fun kept(b: FloatArray, dx: Float, dy: Float): Offset {
        if (side <= 0f) return Offset(dx, dy)
        val loX = -b[0]
        val hiX = side - b[2]
        val loY = -b[1]
        val hiY = side - b[3]
        return Offset(dx.coerceIn(min(loX, hiX), max(loX, hiX)), dy.coerceIn(min(loY, hiY), max(loY, hiY)))
    }

    /** Paste from the 3-dot menu: a copy of what is selected, a little below and right of it, selected. */
    fun pasteNear() {
        val s = selected ?: return
        val cur = valid(s.sel) ?: return
        more = false
        val list = lines(cur.sel) ?: return
        val by = kept(cur.box, 16f, 16f)
        val copies = cur.lines.mapIndexed { k, line -> StrokeOps.moved(wrap(k, line), by.x, by.y, 1L).stroke }
        write(cur.sel, list + copies)
        select(cur.sel, List(copies.size) { list.size + it })
    }

    /** The carried lines are let go, each changed by [f]; they stay selected. */
    private fun land(f: (Item) -> Item) {
        val s = selected
        carry = null
        ghost = false
        if (s == null) return
        val cur = valid(s.sel) ?: return
        val list = lines(cur.sel) ?: return
        val out = ArrayList(list)
        for (i in cur.idx) out[i] = f(wrap(i, list[i])).stroke
        write(cur.sel, out)
        select(cur.sel, cur.idx)
    }

    /** A move let go (item 36). */
    fun finishMove(dx: Float, dy: Float) = land { StrokeOps.moved(it, dx, dy, it.id) }

    /** A resize or a turn let go (items 37, 38): every point (x, y) goes to (a x + b y + tx, c x + d y + ty). */
    fun finishTransform(a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float) =
        land { StrokeOps.transformed(it, a, b, c, d, tx, ty, it.id) }

    // ---- Change style (item 35) ----

    private var styleOrig: List<InkLine>? = null
    private var styleLevel: Int? = null
    private var styleColor: Int? = null

    /** The Change style panel's starting width level and color: the first selected line. */
    fun styleStart(ptPerDp: Float): Pair<Int, Int>? {
        val s = selected ?: return null
        val cur = valid(s.sel) ?: return null
        val first = cur.lines.firstOrNull() ?: return null
        return WidthColor.levelOf(wrap(0, styleTool(first)), ptPerDp) to first.color
    }

    /** A line as the pen whose width range Change style uses: the Highlighter's and the Marker's own, otherwise the Ballpoint's. */
    private fun styleTool(line: InkLine): InkLine =
        if (Pens.behind(line.tool) || line.tool == Pens.BALLPOINT) line else line.toBuilder().setTool(Pens.BALLPOINT).build()

    /** Applies Change style live: the width level and the color picked so far, each line made from how it was when the panel opened. */
    fun applyStyle(level: Int?, color: Int?, ptPerDp: Float) {
        val s = selected ?: return
        if (styleOrig == null) {
            val cur = valid(s.sel) ?: return
            styleOrig = cur.lines
        }
        val orig = styleOrig ?: return
        val list = lines(s.sel) ?: return
        if (s.idx.any { it !in list.indices }) return
        if (level != null) styleLevel = level
        if (color != null) styleColor = color
        val out = ArrayList(list)
        for ((k, i) in s.idx.withIndex()) {
            val from = orig.getOrNull(k) ?: continue
            out[i] = WidthColor.styled(wrap(i, styleTool(from)), styleLevel, styleColor, ptPerDp, 1L).stroke
        }
        write(s.sel, out)
        val wasStyling = styling
        select(s.sel, s.idx)
        styling = wasStyling
    }

    /** Change style is done (the panel closed, the selection ended). */
    fun endStyle() {
        styleOrig = null
        styleLevel = null
        styleColor = null
    }
}

/** How far the rotate knob's middle sits from the box, in dp (as the page lasso's knob). */
private const val STICKY_KNOB_GAP_DP = 28

/** The smallest the selection's longer side is let get by a resize, in dp on the screen (item 37). */
private const val STICKY_MIN_SIDE_DP = 12

/** True when the rotate knob goes under the box [b]: there is no room for it above, inside the square. */
private fun knobUnder(b: FloatArray, scale: Float, gapPx: Float, knobPx: Float): Boolean = b[1] * scale - gapPx - knobPx < 0f

/**
 * One touch inside the open sticky with the Lasso picked: [down] and every later place are in the
 * square's own pixels, [scale] pixels to the point.
 *
 * 1. On the selection's rotate knob, a corner handle or its box (with a little room): it turns,
 *    resizes or moves. A tap on the box only brings the menu back.
 * 2. Anywhere else: the selection ends and the touch draws a new loop (or rectangle). Let go, the
 *    lines it holds are selected; a tap selects the line under it (item 31).
 */
internal suspend fun AwaitPointerEventScope.stickyLassoTouch(
    down: PointerInputChange,
    lasso: StickyLasso,
    sel: StickySel,
    scale: Float,
    settings: AppSettings,
    lines: () -> List<InkLine>,
) {
    val cur = lasso.valid(sel)
    if (cur != null) {
        if (stickyLassoGrab(down, lasso, cur, scale)) return
        lasso.clear()
    }
    // The loop or rectangle.
    val rect = settings.lassoRect
    val pts = ArrayList<Float>()
    fun add(p: Offset) {
        pts += p.x / scale
        pts += p.y / scale
    }
    add(down.position)
    lasso.loopRect = rect
    lasso.loop = pts.toFloatArray()
    while (true) {
        val event = awaitPointerEvent()
        val c = event.changes.firstOrNull { it.id == down.id }
        event.changes.forEach { it.consume() }
        if (c == null) break
        for (h in c.historical) add(h.position)
        add(c.position)
        lasso.loop = pts.toFloatArray()
        if (!c.pressed) break
    }
    lasso.loop = null
    val raw = pts.toFloatArray()
    val poly = if (rect && raw.size >= 4) {
        val x0 = raw[0]
        val y0 = raw[1]
        val x1 = raw[raw.size - 2]
        val y1 = raw[raw.size - 1]
        floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)
    } else {
        raw
    }
    val items = lines().mapIndexed { i, line -> Item.newBuilder().setId(i + 1L).setStroke(line).build() }
    val ids = StrokeOps.select(
        items, poly, settings.lassoPartial,
        tapPt = 12.dp.toPx() / scale,
        smallPt = 60.dp.toPx() / scale,
        nearPt = 8.dp.toPx() / scale,
    )
    lasso.select(sel, ids.map { (it - 1L).toInt() })
}

/** A touch on the selection's knob, a corner or its box. False when it is on none of them. */
private suspend fun AwaitPointerEventScope.stickyLassoGrab(
    down: PointerInputChange,
    lasso: StickyLasso,
    cur: StickyInkSel,
    scale: Float,
): Boolean {
    val b = cur.box
    val p = down.position
    val room = 12.dp.toPx()
    val grabPx = 22.dp.toPx()
    val gap = STICKY_KNOB_GAP_DP.dp.toPx()
    val under = knobUnder(b, scale, gap, 11.dp.toPx())
    val knob = Offset((b[0] + b[2]) / 2f * scale, if (under) b[3] * scale + gap else b[1] * scale - gap)
    if ((p - knob).getDistance() < grabPx) {
        stickyTurn(down, lasso, cur, scale, under)
        return true
    }
    val corners = listOf(b[0] to b[1], b[2] to b[1], b[2] to b[3], b[0] to b[3])
    val hit = corners.indices.minByOrNull { (p - Offset(corners[it].first * scale, corners[it].second * scale)).getDistance() }
    if (hit != null && (p - Offset(corners[hit].first * scale, corners[hit].second * scale)).getDistance() < grabPx) {
        stickyResize(down, lasso, cur, scale, corners[hit], corners[(hit + 2) % 4])
        return true
    }
    if (p.x < b[0] * scale - room || p.x > b[2] * scale + room) return false
    if (p.y < b[1] * scale - room || p.y > b[3] * scale + room) return false
    stickyMove(down, lasso, cur, scale)
    return true
}

/** A drag inside the box moves the lines 1 to 1 with the pen, inside the square (item 36). */
private suspend fun AwaitPointerEventScope.stickyMove(down: PointerInputChange, lasso: StickyLasso, cur: StickyInkSel, scale: Float) {
    lasso.pressing = true
    lasso.more = false
    val slop = viewConfiguration.touchSlop
    var moved = false
    var by = Offset.Zero
    try {
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (c == null) break
            if (!moved && (c.position - down.position).getDistance() > slop) {
                moved = true
                lasso.endStyle()
                lasso.ghost = true
            }
            if (moved) {
                // 1 to 1 with the pen, out of the square too: it can be let go on the page.
                val d = c.position - down.position
                by = Offset(d.x / scale, d.y / scale)
                lasso.carry = StickyCarry(cur.box[0], cur.box[1], dx = by.x, dy = by.y)
            }
            if (!c.pressed) break
        }
    } finally {
        lasso.pressing = false
    }
    if (!moved) {
        lasso.carry = null
        return
    }
    // Let go with the box's middle inside the square: it stays in the sticky, kept inside. With
    // the middle outside: it goes onto the page there.
    val midX = (cur.box[0] + cur.box[2]) / 2f + by.x
    val midY = (cur.box[1] + cur.box[3]) / 2f + by.y
    val inside = midX >= 0f && midX <= lasso.side && midY >= 0f && midY <= lasso.side
    if (!inside && lasso.moveOut(by.x, by.y)) return
    val k = lasso.kept(cur.box, by.x, by.y)
    lasso.finishMove(k.x, k.y)
}

/** A corner handle held (item 37): the corner across stays put and the lines grow or shrink evenly; past it, they flip. */
private suspend fun AwaitPointerEventScope.stickyResize(
    down: PointerInputChange,
    lasso: StickyLasso,
    cur: StickyInkSel,
    scale: Float,
    corner: Pair<Float, Float>,
    across: Pair<Float, Float>,
) {
    lasso.pressing = true
    lasso.more = false
    val slop = viewConfiguration.touchSlop
    val vx = corner.first - across.first
    val vy = corner.second - across.second
    val len2 = vx * vx + vy * vy
    val longer = max(cur.box[2] - cur.box[0], cur.box[3] - cur.box[1])
    val minK = if (longer <= 0f) 1f else (STICKY_MIN_SIDE_DP.dp.toPx() / scale) / longer
    var started = false
    var k = 1f
    try {
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (c == null) break
            if (!started && (c.position - down.position).getDistance() > slop) {
                started = true
                lasso.endStyle()
            }
            if (started && len2 > 0f) {
                val qx = c.position.x / scale - across.first
                val qy = c.position.y / scale - across.second
                var next = (qx * vx + qy * vy) / len2
                if (abs(next) < minK) next = if (next < 0f) -minK else minK
                k = next
                lasso.carry = StickyCarry(across.first, across.second, size = k)
            }
            if (!c.pressed) break
        }
    } finally {
        lasso.pressing = false
    }
    if (started && len2 > 0f) {
        lasso.finishTransform(k, 0f, 0f, k, across.first * (1f - k), across.second * (1f - k))
    } else {
        lasso.carry = null
    }
}

/** The rotate knob held (item 38): the lines turn freely about their middle, and the angle pill shows. */
private suspend fun AwaitPointerEventScope.stickyTurn(
    down: PointerInputChange,
    lasso: StickyLasso,
    cur: StickyInkSel,
    scale: Float,
    under: Boolean,
) {
    lasso.pressing = true
    lasso.more = false
    val slop = viewConfiguration.touchSlop
    val mx = (cur.box[0] + cur.box[2]) / 2f
    val my = (cur.box[1] + cur.box[3]) / 2f
    var started = false
    var deg = 0f
    try {
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (c == null) break
            if (!started && (c.position - down.position).getDistance() > slop) {
                started = true
                lasso.endStyle()
            }
            if (started) {
                val qx = c.position.x / scale - mx
                val qy = c.position.y / scale - my
                // A knob under the box starts pointing down: the turn is counted from there.
                deg = Math.toDegrees(kotlin.math.atan2(qx.toDouble(), (-qy).toDouble())).toFloat() - if (under) 180f else 0f
                val shown = ((kotlin.math.round(deg).toInt() % 360) + 360) % 360
                lasso.carry = StickyCarry(mx, my, turn = deg, pill = "$shown°")
            }
            if (!c.pressed) break
        }
    } finally {
        lasso.pressing = false
    }
    if (!started) {
        lasso.carry = null
        return
    }
    val r = Math.toRadians(deg.toDouble())
    val cos = kotlin.math.cos(r).toFloat()
    val sin = kotlin.math.sin(r).toFloat()
    lasso.finishTransform(cos, -sin, sin, cos, mx - (cos * mx - sin * my), my - (sin * mx + cos * my))
}

private val StickyLassoPurple = Color(0xFF4700B5)
private val StickyLassoViolet = Color(0xFF7319FF)
private val StickyMenuDark = Color(0xFF2C2D36)
private val StickyMenuLight = Color(0xFFEDEDF3)

/** The lasso's own paints, used only while drawing, on the main thread. */
private val StickyLinePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE
    strokeCap = android.graphics.Paint.Cap.ROUND
    strokeJoin = android.graphics.Paint.Join.ROUND
}
private val StickyCutOut = android.graphics.Paint().apply {
    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
}

/** One line of the sticky's ink on [c], [scale] pixels to the point, in [argb] and [extraPx] wider. */
private fun drawLineOn(c: android.graphics.Canvas, line: InkLine, scale: Float, argb: Int, extraPx: Float) {
    val p = StrokeOps.points(line)
    if (p.isEmpty()) return
    StickyLinePaint.color = argb
    StickyLinePaint.strokeWidth = line.width * scale + extraPx
    if (p.size == 2) {
        c.drawPoint(p[0] * scale, p[1] * scale, StickyLinePaint)
        return
    }
    val path = android.graphics.Path()
    path.moveTo(p[0] * scale, p[1] * scale)
    var k = 2
    while (k + 1 < p.size) {
        path.lineTo(p[k] * scale, p[k + 1] * scale)
        k += 2
    }
    c.drawPath(path, StickyLinePaint)
}

/**
 * The lasso's drawing inside the open sticky, over its ink (items 29, 33, 36 to 38): the dashed
 * loop, the selected lines' emerald glow and bright violet box with its handles and knob, and
 * while a drag carries them, their old place at 20% and the lines where the pen has them.
 */
internal fun DrawScope.drawStickyLasso(lasso: StickyLasso, sel: StickySel, scale: Float) {
    val loop = lasso.loop
    if (loop != null && loop.size >= 4) {
        val path = Path()
        if (lasso.loopRect) {
            val l = min(loop[0], loop[loop.size - 2]) * scale
            val t = min(loop[1], loop[loop.size - 1]) * scale
            val r = max(loop[0], loop[loop.size - 2]) * scale
            val b = max(loop[1], loop[loop.size - 1]) * scale
            path.addRect(Rect(l, t, r, b))
        } else {
            path.moveTo(loop[0] * scale, loop[1] * scale)
            var k = 2
            while (k + 1 < loop.size) {
                path.lineTo(loop[k] * scale, loop[k + 1] * scale)
                k += 2
            }
        }
        drawPath(
            path, StickyLassoPurple,
            style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
        )
    }
    val s = lasso.selected?.takeIf { it.sel.same(sel.pageId, sel.itemId) } ?: return
    val b = s.box
    val carry = lasso.carry
    if (carry != null) {
        drawIntoCanvas { cv ->
            val c = cv.nativeCanvas
            if (lasso.ghost) {
                // A move: the old place at 20%. The lines themselves are drawn over the page
                // ([StickyLassoOnPage]), since they can be carried out of the square.
                val layer = c.saveLayerAlpha(null, (0.2f * 255).roundToInt())
                for (line in s.lines) drawLineOn(c, line, scale, line.color, 0f)
                c.restoreToCount(layer)
                return@drawIntoCanvas
            }
            val save = c.save()
            c.translate((carry.pivotX + carry.dx) * scale, (carry.pivotY + carry.dy) * scale)
            c.rotate(carry.turn)
            c.scale(carry.size, carry.size)
            c.translate(-carry.pivotX * scale, -carry.pivotY * scale)
            for (line in s.lines) drawLineOn(c, line, scale, line.color, 0f)
            StickyLinePaint.color = android.graphics.Color.argb(255, 0x7F, 0x00, 0xFF)
            StickyLinePaint.strokeWidth = 1.2.dp.toPx() / abs(carry.size).coerceAtLeast(0.0001f)
            c.drawRect(b[0] * scale, b[1] * scale, b[2] * scale, b[3] * scale, StickyLinePaint)
            c.restoreToCount(save)
        }
        return
    }
    // The emerald glow: a ring just outside each selected line, the line itself showing as it is.
    drawIntoCanvas { cv ->
        val c = cv.nativeCanvas
        val layer = c.saveLayer(null, null)
        for (line in s.lines) drawLineOn(c, line, scale, android.graphics.Color.argb(217, 0x00, 0xA8, 0x6B), 5.dp.toPx())
        val hole = c.saveLayer(null, StickyCutOut)
        for (line in s.lines) drawLineOn(c, line, scale, android.graphics.Color.BLACK, 0f)
        c.restoreToCount(hole)
        c.restoreToCount(layer)
    }
    drawRect(
        StickyLassoViolet,
        Offset(b[0] * scale, b[1] * scale),
        Size((b[2] - b[0]) * scale, (b[3] - b[1]) * scale),
        style = Stroke(1.2.dp.toPx()),
    )
    if (lasso.pressing) return
    val line = 1.5.dp.toPx()
    val r = 6.dp.toPx()
    for ((x, y) in listOf(b[0] to b[1], b[2] to b[1], b[2] to b[3], b[0] to b[3])) {
        drawCircle(Color.White, r, Offset(x * scale, y * scale))
        drawCircle(StickyLassoViolet, r, Offset(x * scale, y * scale), style = Stroke(line))
    }
    val gap = STICKY_KNOB_GAP_DP.dp.toPx()
    val knobR = 11.dp.toPx()
    val under = knobUnder(b, scale, gap, knobR)
    val mx = (b[0] + b[2]) / 2f * scale
    val edge = if (under) b[3] * scale else b[1] * scale
    val knob = Offset(mx, if (under) edge + gap else edge - gap)
    drawLine(StickyLassoViolet, Offset(mx, edge), Offset(mx, if (under) knob.y - knobR else knob.y + knobR), line)
    drawCircle(Color.White, knobR, knob)
    drawCircle(StickyLassoViolet, knobR, knob, style = Stroke(line))
    val a = 5.5.dp.toPx()
    drawArc(
        StickyLassoViolet, -60f, 300f, false,
        topLeft = Offset(knob.x - a, knob.y - a), size = Size(a * 2, a * 2),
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
        StickyLassoViolet,
    )
}

/**
 * The lines a move is carrying, and lines just let go on the page, drawn over the page so they
 * show outside the sticky's square too (the square clips what is drawn inside it). Goes in the
 * page's own box, over the open sticky; [scale] is pixels to the point.
 */
@Composable
internal fun StickyLassoOnPage(lasso: StickyLasso, sel: StickySel, scale: Float) {
    val s = lasso.selected?.takeIf { it.sel.same(sel.pageId, sel.itemId) }
    val carry = lasso.carry?.takeIf { s != null && lasso.ghost }
    val leaving = lasso.leaving?.takeIf { it.sel.same(sel.pageId, sel.itemId) }
    if (carry == null && leaving == null) return
    androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
        drawIntoCanvas { cv ->
            val c = cv.nativeCanvas
            if (carry != null && s != null) {
                val save = c.save()
                c.translate((lasso.originX + carry.dx) * scale, (lasso.originY + carry.dy) * scale)
                for (line in s.lines) drawLineOn(c, line, scale, line.color, 0f)
                StickyLinePaint.color = android.graphics.Color.argb(255, 0x7F, 0x00, 0xFF)
                StickyLinePaint.strokeWidth = 1.2.dp.toPx()
                c.drawRect(s.box[0] * scale, s.box[1] * scale, s.box[2] * scale, s.box[3] * scale, StickyLinePaint)
                c.restoreToCount(save)
            }
            if (leaving != null) {
                val save = c.save()
                c.translate((lasso.originX + leaving.dx) * scale, (lasso.originY + leaving.dy) * scale)
                for (line in leaving.lines) drawLineOn(c, line, scale, line.color, 0f)
                c.restoreToCount(save)
            }
        }
    }
}

/**
 * The lasso's menu and angle pill for the open sticky. Goes inside the open square's own box, so
 * its place is counted from the square's top left; [zoom] is the pages' zoom now.
 *
 * The menu (item 34): Cut, Copy, Delete, Change style, and the 3-dot button with Paste. It sits
 * above the rotate knob at full size whatever the zoom, or under the box when there is no room.
 */
@Composable
internal fun StickyLassoOverlay(lasso: StickyLasso, sel: StickySel, scale: Float, zoom: () -> Float) {
    val s = lasso.selected?.takeIf { it.sel.same(sel.pageId, sel.itemId) } ?: return
    val density = LocalDensity.current
    val b = s.box
    val carry = lasso.carry
    val pill = carry?.pill
    if (carry != null && pill != null) {
        // The angle pill (item 38): above the turning lines' middle.
        val reach = max(b[2] - b[0], b[3] - b[1]) / 2f * scale
        val gapPx = with(density) { 44.dp.toPx() }
        val provider = object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize,
            ): IntOffset {
                val z = zoom()
                val cx = anchorBounds.left + carry.pivotX * scale * z
                val cy = anchorBounds.top + carry.pivotY * scale * z
                val x = (cx - popupContentSize.width / 2f).roundToInt().coerceIn(0, max(0, windowSize.width - popupContentSize.width))
                val y = (cy - reach * z - gapPx - popupContentSize.height).roundToInt().coerceAtLeast(0)
                return IntOffset(x, y)
            }
        }
        androidx.compose.ui.window.Popup(
            popupPositionProvider = provider,
            properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false),
        ) {
            Text(
                text = pill,
                color = StickyMenuLight,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(StickyMenuDark)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        return
    }
    if (carry != null || lasso.pressing || lasso.styling) return
    val above = with(density) { (28.dp + 11.dp + 8.dp).toPx() }
    val below = with(density) { 8.dp.toPx() }
    val knobRoom = with(density) { (28.dp + 11.dp + 8.dp).toPx() }
    val gapPx = with(density) { STICKY_KNOB_GAP_DP.dp.toPx() }
    val knobPx = with(density) { 11.dp.toPx() }
    val edge = with(density) { 4.dp.roundToPx() }
    val statusTop = WindowInsets.statusBars.getTop(density)
    val provider = object : androidx.compose.ui.window.PopupPositionProvider {
        override fun calculatePosition(
            anchorBounds: androidx.compose.ui.unit.IntRect,
            windowSize: androidx.compose.ui.unit.IntSize,
            layoutDirection: androidx.compose.ui.unit.LayoutDirection,
            popupContentSize: androidx.compose.ui.unit.IntSize,
        ): IntOffset {
            val z = zoom()
            lasso.screenBox = Rect(
                anchorBounds.left + b[0] * scale * z, anchorBounds.top + b[1] * scale * z,
                anchorBounds.left + b[2] * scale * z, anchorBounds.top + b[3] * scale * z,
            )
            val under = knobUnder(b, scale, gapPx, knobPx)
            val cx = anchorBounds.left + (b[0] + b[2]) / 2f * scale * z
            val x = (cx - popupContentSize.width / 2f).roundToInt()
                .coerceIn(edge, max(edge, windowSize.width - popupContentSize.width - edge))
            // Above the box (and above the knob when it is up there); otherwise under the box
            // (and under the knob when it is down there).
            val upRoom = if (under) below else above * z.coerceAtLeast(1f)
            var y = (anchorBounds.top + b[1] * scale * z - upRoom - popupContentSize.height).roundToInt()
            if (y < statusTop + edge) y = (anchorBounds.top + b[3] * scale * z + if (under) knobRoom * z.coerceAtLeast(1f) else below).roundToInt()
            return IntOffset(x, y)
        }
    }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = provider,
        properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .shadow(4.dp, RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .background(StickyMenuDark)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StickyLassoWord("Cut") { lasso.cut() }
                StickyLassoWord("Copy") { lasso.copy() }
                StickyLassoWord("Delete") { lasso.delete() }
                StickyLassoWord("Change style") {
                    lasso.more = false
                    lasso.styling = true
                }
                Box(
                    modifier = Modifier
                        .size(36.dp, 40.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { lasso.more = !lasso.more },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.MoreVertical, contentDescription = "More", tint = StickyMenuLight, modifier = Modifier.size(20.dp))
                }
            }
            if (lasso.more) {
                Box(
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(top = 4.dp)
                        .width(120.dp)
                        .shadow(4.dp, RoundedCornerShape(10.dp))
                        .clip(RoundedCornerShape(10.dp))
                        .background(StickyMenuDark),
                ) {
                    StickyLassoWord("Paste") { lasso.pasteNear() }
                }
            }
        }
    }
}

@Composable
private fun StickyLassoWord(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(40.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = StickyMenuLight, fontSize = 14.sp, maxLines = 1, softWrap = false)
    }
}
