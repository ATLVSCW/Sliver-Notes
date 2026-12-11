package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.StrokeOps
import com.atlvscw.slivernotes.storage.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One touch with the Lasso picked (items 29 to 31, 36, 39), with the pen, or a finger with Finger
 * drawing on. Called from the pen's input, which sees every touch on the pages first; coordinates
 * are the pages area's own.
 *
 * 1. On the selection's box (with a little room around it): the menu hides at once; a drag moves
 *    the selection, its old place showing a 20% ghost, onto another page too, and the pages
 *    scroll near the top or bottom edge. Let go, it lands there; a tap brings the menu back.
 * 2. Anywhere else: the selection ends (item 39), and the touch draws a new loop (or rectangle)
 *    on the page it starts on. Let go, the strokes it holds are selected; a tap selects the
 *    stroke under it (item 31).
 */
internal suspend fun AwaitPointerEventScope.lassoTouch(
    down: PointerInputChange,
    session: NoteSession,
    listState: LazyListState,
    edit: LassoEdit,
    settings: AppSettings,
    scope: CoroutineScope,
) {
    if (edit.selected != null) {
        if (lassoGrab(down, session, listState, edit)) return
        edit.clear()
    }
    drawLoop(down, session, listState, edit, settings, scope)
}

/**
 * A touch on the selection's box (with 12 dp of room): the selection is grabbed and moved
 * (item 36), whatever tool is picked, so a paste, which lands selected, can be dragged straight
 * away with the pen or a finger (the designer). False when the touch is not on the box.
 */
internal suspend fun AwaitPointerEventScope.lassoGrab(
    down: PointerInputChange,
    session: NoteSession,
    listState: LazyListState,
    edit: LassoEdit,
): Boolean {
    val sel = edit.selected ?: return false
    val index = session.pages.indexOfFirst { it.id == sel.pageId }
    val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
    val page = session.pages.getOrNull(index) ?: return false
    // Either scroll direction (item 93, [PageAxis]): where the page's corner is.
    val widthPx = listState.pageWidthPx(page.look)
    val scale = widthPx.toFloat() / page.look.width
    val room = 12.dp.toPx()
    val b = sel.box
    val p = down.position
    val origin = pageOrigin(info, page.look, widthPx)
    val left = origin.x
    val top = origin.y
    // Part two (items 37, 38): the rotate knob and the 4 corner handles come before the box.
    val grabPx = 22.dp.toPx()
    val knob = Offset(left + (b[0] + b[2]) / 2f * scale, top + b[1] * scale - KNOB_GAP_DP.dp.toPx())
    if ((p - knob).getDistance() < grabPx) {
        turnSelection(down, edit, sel, scale, left, top)
        return true
    }
    val corners = listOf(b[0] to b[1], b[2] to b[1], b[2] to b[3], b[0] to b[3])
    val hit = corners.indices.minByOrNull { (p - Offset(left + corners[it].first * scale, top + corners[it].second * scale)).getDistance() }
    if (hit != null && (p - Offset(left + corners[hit].first * scale, top + corners[hit].second * scale)).getDistance() < grabPx) {
        val across = corners[(hit + 2) % 4]
        resizeSelection(down, edit, sel, scale, left, top, corners[hit], across)
        return true
    }
    if (p.x < left + b[0] * scale - room || p.x > left + b[2] * scale + room) return false
    if (p.y < top + b[1] * scale - room || p.y > top + b[3] * scale + room) return false
    moveSelection(down, listState, edit, session, sel, scale, Offset(left + b[0] * scale, top + b[1] * scale))
    return true
}

/** The loop or rectangle, drawn on the page it starts on; let go, its strokes are selected. */
private suspend fun AwaitPointerEventScope.drawLoop(
    down: PointerInputChange,
    session: NoteSession,
    listState: LazyListState,
    edit: LassoEdit,
    settings: AppSettings,
    scope: CoroutineScope,
) {
    // Either scroll direction (item 93, [PageAxis]).
    val info = listState.pageUnder(down.position)
    val page = info?.let { session.pages.getOrNull(it.index) }
    if (info == null || page == null || InkPages.page(session.inkKey, page.id) == null) {
        // Its strokes are read in now, so the next touch can select.
        if (page != null) scope.launch { InkPages.load(session, page.id) }
        swallowAll(down)
        return
    }
    down.consume()
    val widthPx = listState.pageWidthPx(page.look)
    val scale = widthPx.toFloat() / page.look.width
    val origin = pageOrigin(info, page.look, widthPx)
    val left = origin.x
    val top = origin.y
    val rect = settings.lassoRect
    val pts = ArrayList<Float>()
    fun add(p: Offset) {
        pts += (p.x - left) / scale
        pts += (p.y - top) / scale
    }
    add(down.position)
    edit.loop = LassoLoop(page.id, pts.toFloatArray(), rect)
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val c = event.changes.firstOrNull { it.id == down.id }
        event.changes.forEach { it.consume() }
        if (c == null) break
        // Every pen sample is kept (item 29), Android's in-between ones too.
        for (h in c.historical) add(h.position)
        add(c.position)
        edit.loop = LassoLoop(page.id, pts.toFloatArray(), rect)
        if (!c.pressed) break
    }
    edit.loop = null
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
    val items = InkPages.page(session.inkKey, page.id)?.itemsList ?: return
    val ids = StrokeOps.select(
        items, poly, settings.lassoPartial,
        tapPt = 12.dp.toPx() / scale,
        smallPt = 60.dp.toPx() / scale,
        nearPt = 8.dp.toPx() / scale,
    )
    edit.select(page.id, ids)
}

/** A touch on the selection's box: a drag moves it (item 36); a tap only brings its menu back. */
private suspend fun AwaitPointerEventScope.moveSelection(
    down: PointerInputChange,
    listState: LazyListState,
    edit: LassoEdit,
    session: NoteSession,
    sel: StrokeSelection,
    scale: Float,
    boxAt: Offset,
) {
    down.consume()
    edit.pressing = true
    val slop = viewConfiguration.touchSlop
    // The edge band is 48 dp on the screen at any zoom: these points are the pages' own, which
    // the zoom makes bigger on the screen (the designer: zoomed in, the pages ran off fast).
    val edgePx = 48.dp.toPx() / edit.zoomNow().coerceAtLeast(0.01f)
    var moved = false
    var at = boxAt
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (c == null) break
            if (!moved && (c.position - down.position).getDistance() > slop) {
                if (!edit.startMove()) break
                moved = true
            }
            if (moved) {
                // 1:1 with the pen, no lag, no snapping (item 36).
                at = boxAt + (c.position - down.position)
                edit.carried = CarriedStrokes(edit.shapes, sel.box, scale, at.x, at.y)
                // Near the screen's edge along the scroll the pages move (Horizontal: the sides).
                val h = if (PageAxis.horizontal) listState.layoutInfo.viewportSize.width else listState.layoutInfo.viewportSize.height
                val along = if (PageAxis.horizontal) c.position.x else c.position.y
                edit.edgeDir = when {
                    along < edgePx -> -1
                    along > h - edgePx -> 1
                    else -> 0
                }
            }
            if (!c.pressed) break
        }
    } finally {
        edit.pressing = false
        edit.edgeDir = 0
    }
    if (!moved) return
    // It lands on the page under the box's middle, or the nearest page on the screen.
    // Along the scroll: down in Vertical, sideways in Horizontal (item 93).
    val boxH = if (PageAxis.horizontal) (sel.box[2] - sel.box[0]) * scale else (sel.box[3] - sel.box[1]) * scale
    val midY = (if (PageAxis.horizontal) at.x else at.y) + boxH / 2f
    val onScreen = listState.layoutInfo.visibleItemsInfo.filter { it.index < session.pages.size }
    val hit = onScreen.firstOrNull { midY >= it.offset && midY < it.offset + it.size }
        ?: onScreen.minByOrNull { minOf(kotlin.math.abs(midY - it.offset), kotlin.math.abs(midY - (it.offset + it.size))) }
    val to = hit?.let { session.pages.getOrNull(it.index) }
    if (hit == null || to == null || InkPages.page(session.inkKey, to.id) == null) {
        edit.cancelMove()
        return
    }
    val w2 = listState.pageWidthPx(to.look)
    val s2 = w2.toFloat() / to.look.width
    val o2 = pageOrigin(hit, to.look, w2)
    // Let go over an open sticky: the handwriting goes into it (the designer).
    if (edit.intoSticky(to.id, (at.x - o2.x) / s2, (at.y - o2.y) / s2)) return
    edit.finishMove(to.id, (at.x - o2.x) / s2, (at.y - o2.y) / s2)
}

/** How far above the box's top the rotate knob's middle sits, in dp (as the picture's knob). */
internal const val KNOB_GAP_DP = 28

/** The smallest the selection's longer side is let get by a resize, in dp on the screen (item 37). */
private const val MIN_SIDE_DP = 12

/**
 * A corner handle held (item 37): the corner across from it stays put and the selection grows or
 * shrinks evenly with the pen, keeping its shape; stroke widths go with it. Past the corner across,
 * it flips. It never gets smaller than [MIN_SIDE_DP]. Let go, it is one Undo step.
 */
private suspend fun AwaitPointerEventScope.resizeSelection(
    down: PointerInputChange,
    edit: LassoEdit,
    sel: StrokeSelection,
    scale: Float,
    left: Float,
    top: Float,
    corner: Pair<Float, Float>,
    across: Pair<Float, Float>,
) {
    down.consume()
    edit.pressing = true
    val slop = viewConfiguration.touchSlop
    val vx = corner.first - across.first
    val vy = corner.second - across.second
    val len2 = vx * vx + vy * vy
    val side = maxOf(sel.box[2] - sel.box[0], sel.box[3] - sel.box[1])
    val minK = if (side <= 0f) 1f else (MIN_SIDE_DP.dp.toPx() / scale) / side
    var started = false
    var k = 1f
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (c == null) break
            if (!started && (c.position - down.position).getDistance() > slop) {
                if (!edit.startMove(showGhost = false)) break
                started = true
            }
            if (started && len2 > 0f) {
                val qx = (c.position.x - left) / scale - across.first
                val qy = (c.position.y - top) / scale - across.second
                var next = (qx * vx + qy * vy) / len2
                if (kotlin.math.abs(next) < minK) next = if (next < 0f) -minK else minK
                k = next
                edit.carried = CarriedStrokes(
                    edit.shapes, sel.box, scale, left + across.first * scale, top + across.second * scale,
                    pivotX = across.first, pivotY = across.second, size = k,
                )
            }
            if (!c.pressed) break
        }
    } finally {
        edit.pressing = false
    }
    if (!started) return
    edit.finishTransform(k, 0f, 0f, k, across.first * (1f - k), across.second * (1f - k))
}

/**
 * The rotate knob held (item 38): the selection turns freely about its middle with the pen, with
 * no catch at any angle, and the angle pill shows. Let go, it stays exactly there; one Undo step.
 */
private suspend fun AwaitPointerEventScope.turnSelection(
    down: PointerInputChange,
    edit: LassoEdit,
    sel: StrokeSelection,
    scale: Float,
    left: Float,
    top: Float,
) {
    down.consume()
    edit.pressing = true
    val slop = viewConfiguration.touchSlop
    val mx = (sel.box[0] + sel.box[2]) / 2f
    val my = (sel.box[1] + sel.box[3]) / 2f
    var started = false
    var deg = 0f
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            if (c == null) break
            if (!started && (c.position - down.position).getDistance() > slop) {
                if (!edit.startMove(showGhost = false)) break
                started = true
            }
            if (started) {
                val qx = (c.position.x - left) / scale - mx
                val qy = (c.position.y - top) / scale - my
                deg = Math.toDegrees(kotlin.math.atan2(qx.toDouble(), (-qy).toDouble())).toFloat()
                val shown = ((kotlin.math.round(deg).toInt() % 360) + 360) % 360
                edit.carried = CarriedStrokes(
                    edit.shapes, sel.box, scale, left + mx * scale, top + my * scale,
                    pivotX = mx, pivotY = my, turn = deg, pill = "$shown\u00B0",
                )
            }
            if (!c.pressed) break
        }
    } finally {
        edit.pressing = false
    }
    if (!started) return
    val r = Math.toRadians(deg.toDouble())
    val cos = kotlin.math.cos(r).toFloat()
    val sin = kotlin.math.sin(r).toFloat()
    edit.finishTransform(cos, -sin, sin, cos, mx - (cos * mx - sin * my), my - (sin * mx + cos * my))
}

/** The rest of a touch that does nothing, used up. */
internal suspend fun AwaitPointerEventScope.swallowAll(down: PointerInputChange) {
    down.consume()
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) break
    }
}

/**
 * A finger tap on the pages with the lasso's selection showing (Finger drawing off, so fingers
 * scroll): a tap anywhere but the selection's box ends it (item 39). Uses up nothing, so the
 * finger still scrolls.
 */
fun Modifier.lassoTapOff(edit: LassoEdit?, listState: LazyListState, session: NoteSession): Modifier =
    if (edit == null) this else pointerInput(edit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // A touch of no known kind (another app's pointer) counts as a finger (item 582).
            if ((down.type != PointerType.Touch && down.type != PointerType.Unknown) || down.isConsumed) return@awaitEachGesture
            val sel = edit.selected ?: return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            while (true) {
                val event = awaitPointerEvent()
                val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) return@awaitEachGesture
                if (!c.pressed) break
            }
            val index = session.pages.indexOfFirst { it.id == sel.pageId }
            val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            val page = session.pages.getOrNull(index)
            if (info != null && page != null) {
                val widthPx = listState.pageWidthPx(page.look)
                val scale = widthPx.toFloat() / page.look.width
                val o = pageOrigin(info, page.look, widthPx)
                val b = sel.box
                val p = down.position
                if (p.x >= o.x + b[0] * scale && p.x <= o.x + b[2] * scale &&
                    p.y >= o.y + b[1] * scale && p.y <= o.y + b[3] * scale
                ) return@awaitEachGesture
            }
            if (edit.selected === sel) edit.clear()
        }
    }
