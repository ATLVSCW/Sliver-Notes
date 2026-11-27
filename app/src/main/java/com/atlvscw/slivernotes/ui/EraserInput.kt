package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import com.atlvscw.slivernotes.note.Eraser
import com.atlvscw.slivernotes.note.InkErase
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.storage.AppSettings
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The area eraser's thin circle under the pen (item 23), in the page list's own coordinates. */
class EraserRing {
    var center by mutableStateOf<Offset?>(null)
        internal set
    internal var radiusPx = 0f
}

/** Draws [ring]: a 1 dp #979797 outline with no fill (item 23). */
@Composable
fun EraserRingLayer(ring: EraserRing, modifier: Modifier) {
    Canvas(modifier = modifier) {
        val c = ring.center ?: return@Canvas
        drawCircle(EraserRingColor, ring.radiusPx, c, style = Stroke(1.dp.toPx()))
    }
}

private val EraserRingColor = Color(0xFF979797)

/**
 * One touch of the area eraser as the screen shows it while it moves (the eraser mask, handoff
 * item 429; the reference app's way, items 98, 99, 183.3): the eraser's path, in page points,
 * which the page wipes out of its own ink each time it is drawn. No ink is drawn again until the
 * touch ends. Main thread only.
 */
class EraseMask internal constructor(val note: String, val pageId: String, val radius: Float) {
    /** The path's pieces: x0, y0, x1, y1 for each, in points. */
    internal var lines = FloatArray(512)
    internal var size = 0

    /** Goes up with every piece, so the page is drawn again. */
    internal val grown = mutableIntStateOf(0)

    /** Adds the path [path] (x, y pairs) of one pass. */
    internal fun add(path: FloatArray) {
        val pieces = path.size / 2 - 1
        if (pieces < 1) return
        if (size + pieces * 4 > lines.size) lines = lines.copyOf(maxOf(lines.size * 2, size + pieces * 4))
        for (i in 0 until pieces) {
            lines[size++] = path[i * 2]
            lines[size++] = path[i * 2 + 1]
            lines[size++] = path[i * 2 + 2]
            lines[size++] = path[i * 2 + 3]
        }
        grown.intValue++
    }
}

/** The eraser masks showing now: the touch that is moving, and any still waiting for its page's picture. */
object EraseMasks {
    private val list = mutableStateListOf<EraseMask>()

    private val wipe = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        // Square ends: a wide line with round ends is slow for the graphics chip, more so the
        // bigger it is on the screen (the designer's zoomed-in eraser lag, handoff items 456 and 479). The
        // round ends are drawn as circles instead ([dot]), so the shape wiped is the same.
        strokeCap = android.graphics.Paint.Cap.BUTT
        color = android.graphics.Color.BLACK
        blendMode = android.graphics.BlendMode.DST_OUT
    }
    private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
        color = android.graphics.Color.BLACK
        blendMode = android.graphics.BlendMode.DST_OUT
    }

    internal fun begin(note: String, pageId: String, radius: Float) = EraseMask(note, pageId, radius).also { list.add(it) }

    internal fun end(mask: EraseMask) {
        list.remove(mask)
    }

    /** The masks on a page, read while the page is drawn, so it is drawn again when they change. */
    fun on(note: String, pageId: String): List<EraseMask> {
        if (list.isEmpty()) return emptyList()
        val out = ArrayList<EraseMask>(1)
        for (m in list) {
            if (m.note == note && m.pageId == pageId) {
                m.grown.intValue
                out.add(m)
            }
        }
        return out
    }

    /**
     * Wipes [masks] out of what the canvas's top layer holds, at [scale] pixels per point from
     * the page's top left at the canvas origin: each piece a line as wide as the eraser with
     * round ends, so together they are exactly where the eraser's circle has been.
     */
    fun draw(canvas: android.graphics.Canvas, masks: List<EraseMask>, scale: Float) {
        val save = canvas.save()
        canvas.scale(scale, scale)
        for (m in masks) {
            if (m.size < 4) continue
            wipe.strokeWidth = m.radius * 2f
            val l = m.lines
            val n = m.size
            // Each piece as a plain rectangle (a square-ended line, one at a time: the graphics
            // chip's quick way), all of them first, then a circle at every point where pieces
            // meet, all of them together. A rectangle with a circle at each end is exactly the
            // round-ended line drawn before.
            var i = 0
            while (i + 3 < n) {
                canvas.drawLine(l[i], l[i + 1], l[i + 2], l[i + 3], wipe)
                i += 4
            }
            // The first touch point by itself is a dot.
            i = 0
            while (i + 3 < n) {
                // A piece that does not start where the last one ended gets its own start circle.
                if (i == 0 || l[i] != l[i - 2] || l[i + 1] != l[i - 1]) canvas.drawCircle(l[i], l[i + 1], m.radius, dot)
                canvas.drawCircle(l[i + 2], l[i + 3], m.radius, dot)
                i += 4
            }
        }
        canvas.restoreToCount(save)
    }
}

/**
 * One touch of the eraser (items 16, 22 to 25; handoff item 105, step 3). Like a stroke, it works
 * on the page it starts on. While the pen erases, every other touch is ignored. With a finger
 * (Finger drawing on), a second finger stops erasing and the two fingers move the page; returns
 * true then. The page is saved when the touch ends. The same rules as the eraser taken out in
 * Build 82 (commit cb94fde, eraseTouch).
 */
internal suspend fun AwaitPointerEventScope.eraseTouch(
    down: PointerInputChange,
    pen: Boolean,
    session: NoteSession,
    listState: LazyListState,
    ring: EraserRing,
    settings: AppSettings,
    ptPerDp: Float,
): Boolean {
    // The page under the eraser, either scroll direction (item 93, [PageAxis]).
    val info = listState.pageUnder(down.position)
    val page = info?.let { session.pages.getOrNull(it.index) }
    val strokes = page?.let { InkPages.page(session.inkKey, it.id) }
    down.consume()
    // Off the pages, or on a page whose strokes are not read in: the touch is used up, so the
    // eraser never scrolls.
    if (info == null || page == null || strokes == null) {
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
        return false
    }
    val look = page.look
    val widthPx = listState.pageWidthPx(look)
    val scale = widthPx.toFloat() / look.width
    val origin = pageOrigin(info, look, widthPx)
    val left = origin.x
    val top = origin.y
    fun toPage(p: Offset) = Offset((p.x - left) / scale, (p.y - top) / scale)

    val mode = settings.eraserMode
    val radius = if (mode == Eraser.AREA) Eraser.diameterDp(settings.eraserSize) / 2f * ptPerDp else Eraser.STROKE_TIP_DP * ptPerDp
    val highlighterOnly = settings.eraseHighlighterOnly
    val tapeOnly = settings.eraseTapeOnly
    if (tapeOnly) return eraseTape(down, pen, session, page.id, ::toPage, radius, scale, ring, mode == Eraser.AREA)
    val entries = InkErase.entries(strokes)
    val before = strokes.itemsList
    var changed = false
    var at = toPage(down.position)
    // The eraser mask (handoff item 429): the plain area eraser only shows its path wiped out of
    // the ink while it moves; the page's strokes and picture change once, when the touch ends.
    // The stroke eraser and "Erase highlighter only" work as before, pass by pass.
    val masked = mode == Eraser.AREA && !highlighterOnly
    val run = if (masked) InkPages.eraseRun(session, page.id) else null
    val mask = if (masked) EraseMasks.begin(session.inkKey, page.id, radius) else null
    val dirtyAll = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)

    /** One pass: every touch point since the last one. */
    fun eraseAlong(points: List<Offset>) {
        val path = FloatArray(points.size * 2 + 2)
        path[0] = at.x
        path[1] = at.y
        for ((i, p) in points.withIndex()) {
            val q = toPage(p)
            path[i * 2 + 2] = q.x
            path[i * 2 + 3] = q.y
            at = q
        }
        mask?.add(path)
        val pass = InkErase.erase(entries, path, radius, mode, highlighterOnly, tapeOnly, 0.5f * ptPerDp) ?: return
        changed = true
        if (run != null) {
            // A pass that only left its mark on Pencil or Paintbrush strokes has nothing for the
            // ink thread yet: those strokes are written out once, when the touch ends (item 445).
            if (pass.removed.isNotEmpty() || pass.added.isNotEmpty()) InkPages.erasedQuiet(run, pass.removed, pass.added)
            if (pass.dirty[2] >= pass.dirty[0] && pass.dirty[3] >= pass.dirty[1]) {
                dirtyAll[0] = minOf(dirtyAll[0], pass.dirty[0])
                dirtyAll[1] = minOf(dirtyAll[1], pass.dirty[1])
                dirtyAll[2] = maxOf(dirtyAll[2], pass.dirty[2])
                dirtyAll[3] = maxOf(dirtyAll[3], pass.dirty[3])
            }
            return
        }
        if (mode == Eraser.STROKE) {
            // The stroke eraser (handoff item 455): the ink thread takes waiting passes together.
            InkPages.erasedSoon(
                session, page.id, look, widthPx,
                items = entries.map { it.item },
                removed = pass.removed,
                added = pass.added,
                order = InkErase.order(entries),
                dirty = pass.dirty,
            )
            return
        }
        InkPages.erased(
            session, page.id, look, widthPx,
            items = entries.map { it.item },
            removed = pass.removed,
            added = pass.added,
            order = InkErase.order(entries),
            dirty = pass.dirty,
        )
    }
    fun showRing(p: Offset) {
        if (mode != Eraser.AREA) return
        ring.radiusPx = radius * scale
        ring.center = p
    }

    var twoFingers = false
    try {
        eraseAlong(listOf(down.position))
        showRing(down.position)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (!pen && event.changes.count { it.pressed } > 1) {
                event.changes.forEach { it.consume() }
                twoFingers = true
                break
            }
            if (pen) event.changes.forEach { it.consume() } else change?.consume()
            if (change == null) break
            eraseAlong(change.historical.map { it.position } + change.position)
            if (!change.pressed) break
            showRing(change.position)
        }
    } finally {
        ring.center = null
        if (run != null && mask != null) {
            if (changed) {
                // The Pencil and Paintbrush strokes the touch carved are written out now, each
                // once with all of its passes (handoff item 445), before the page takes the touch.
                for (pass in InkErase.finish(entries)) InkPages.erasedQuiet(run, pass.removed, pass.added)
                // The whole touch goes into the page now; the mask goes with the very drawing
                // that shows the page's repaired picture.
                InkPages.erasedDone(
                    session, page.id, look, widthPx, run,
                    items = entries.map { it.item },
                    order = InkErase.order(entries),
                    dirty = dirtyAll,
                ) { EraseMasks.end(mask) }
            } else {
                EraseMasks.end(mask)
            }
        }
        if (changed) {
            InkPages.save(session, page.id)
            // The whole touch is one Undo step (item 27).
            PageDelta.between(page.id, before, entries.map { it.item })?.let { InkHistory.of(session).record(listOf(it)) }
        }
    }
    return twoFingers
}

/**
 * The eraser with "Erase tape only" on (item 25; the designer): every tape strip it touches goes,
 * and nothing else is erased. The whole touch is one Undo step.
 */
private suspend fun AwaitPointerEventScope.eraseTape(
    down: PointerInputChange,
    pen: Boolean,
    session: NoteSession,
    pageId: String,
    toPage: (Offset) -> Offset,
    radius: Float,
    scale: Float,
    ring: EraserRing,
    showRing: Boolean,
): Boolean {
    val before = InkPages.page(session.inkKey, pageId)?.itemsList ?: emptyList()
    var changed = false
    fun rub(p: Offset) {
        val q = toPage(p)
        val list = InkPages.page(session.inkKey, pageId)?.itemsList ?: return
        val keep = list.filter { !(it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.TAPE && TapeLook.hits(it.tape, q.x, q.y, radius)) }
        if (keep.size != list.size) {
            InkPages.setPictures(session, pageId, keep)
            changed = true
        }
        if (showRing) {
            ring.radiusPx = radius * scale
            ring.center = p
        }
    }
    try {
        rub(down.position)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (pen) event.changes.forEach { it.consume() } else change?.consume()
            if (change == null) break
            for (h in change.historical) rub(h.position)
            if (!change.pressed) break
            rub(change.position)
        }
    } finally {
        ring.center = null
        if (changed) {
            val after = InkPages.page(session.inkKey, pageId)?.itemsList ?: emptyList()
            PageDelta.between(pageId, before, after)?.let { InkHistory.of(session).record(listOf(it)) }
        }
    }
    return false
}

/**
 * The rest of a touch after a second finger stopped the eraser: the page moves only with two
 * fingers, once they pass touch slop, with a fling on lift, and never with Page lock on (items
 * 78, 80.5). The eraser's own copy of the same steps the pen uses after a second finger.
 */
internal suspend fun AwaitPointerEventScope.eraserTwoFingerScroll(
    listState: LazyListState,
    locked: State<Boolean>,
    scope: CoroutineScope,
    fling: FlingBehavior,
    lastFling: Job?,
    /** False when the zoom's own code moves the pages with two fingers (ui/Zoom.kt). */
    moves: Boolean = true,
): Job? {
    var flingJob = lastFling
    val tracker = VelocityTracker()
    var y = 0f
    var moved = 0f
    var scrolling = false
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val held = event.changes.filter { it.pressed && it.previousPressed }
        val pressed = event.changes.count { it.pressed }
        event.changes.forEach { it.consume() }
        if (pressed < 2 || locked.value) {
            if (scrolling && moves) {
                val v = tracker.calculateVelocity().y
                flingJob = scope.launch { listState.scroll { with(fling) { performFling(-v) } } }
            }
            scrolling = false
            moved = 0f
            y = 0f
            tracker.resetTracking()
            if (pressed == 0) return flingJob
            continue
        }
        if (held.size < 2) continue
        val dy = held.map { it.position.y - it.previousPosition.y }.average().toFloat()
        y += dy
        tracker.addPosition(event.changes.maxOf { it.uptimeMillis }, Offset(0f, y))
        if (!scrolling) {
            moved += dy
            if (abs(moved) > viewConfiguration.touchSlop) {
                scrolling = true
                flingJob?.cancel()
            }
            continue
        }
        if (moves) listState.dispatchRawDelta(-dy)
    }
}
