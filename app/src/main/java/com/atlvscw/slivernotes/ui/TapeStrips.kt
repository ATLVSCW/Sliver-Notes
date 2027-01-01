package com.atlvscw.slivernotes.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Tape
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.ColorStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Tape (master item 100; sheets 17, 34, 35; prototype .tape; the designer).
 *
 * 1. With the Tape tool, the pen (or a finger with Finger drawing on) drags across the page to lay
 *    an opaque strip, 8 to 160 dp thick, #74778C to start, with torn zigzag ends. Straighten lines
 *    (on to start, the tool's own switch) lays it straight from where the pen landed.
 * 2. A tap on a strip reveals it: a thin solid outline in its color around a very faint tint, so
 *    what is under it reads clearly. Tap again to hide. Saved per strip; works in read mode too.
 * 3. The panel: Thickness, Straighten lines, Adjust thickness to text,
 *    the Color and Pattern tabs, Show all, Hide all, Remove all tape.
 * 4. Tape sits above ink and pictures. The lasso never picks it up; only the eraser with "Erase
 *    tape only" removes it; Erase all leaves it. Every strip laid, tapped, erased, and every Show
 *    all, Hide all and Remove all tape is one Undo step.
 */

private val PanelFill = Color(0xFF2C2D36)
private val PanelWords = Color(0xFFEDEDF3)
private val PanelPicked = Color(0xFF43444F)
private val PanelSub = Color(0xFFA9AABB)
private val PanelViolet = Color(0xFF7319FF)

object TapeLook {
    const val START = 0xFF74778C.toInt()

    /** The Pattern tab (item 100), in its order. */
    val PATTERNS = listOf(
        "plain" to "Plain", "fibers" to "Washi fibers", "linen" to "Linen weave", "bands" to "Edge bands",
        "stripes" to "Stripes", "dots" to "Dots", "checks" to "Checks", "leaves" to "Leaves",
        "moons" to "Moons and stars",
    )

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    // Leaves, and Moons and stars: drawn in dp around the strip's middle line; one repeat is 28 dp.
    private val vine = android.graphics.Path().apply {
        moveTo(0f, 0f)
        quadTo(7f, -6f, 14f, 0f)
        quadTo(21f, 6f, 28f, 0f)
    }
    private val leaves = android.graphics.Path().apply {
        moveTo(7f, -3f)
        cubicTo(8f, -8f, 12f, -11f, 17f, -11f)
        cubicTo(17f, -6f, 12f, -3f, 7f, -3f)
        close()
        moveTo(21f, 3f)
        cubicTo(22f, 8f, 26f, 11f, 31f, 11f)
        cubicTo(31f, 6f, 26f, 3f, 21f, 3f)
        close()
    }
    private val moons = android.graphics.Path().apply {
        // The crescent: the outer curve round the left, then the inner curve back up.
        moveTo(12f, -5f)
        arcTo(RectF(8.005f - 6.4f, -6.4f, 8.005f + 6.4f, 6.4f), -51.377f, -257.246f)
        arcTo(RectF(11.6124f - 5.015f, -5.015f, 11.6124f + 5.015f, 5.015f), 85.567f, 188.866f)
        close()
        // A star and a small star.
        val star = floatArrayOf(0f, -4.5f, 1.1f, -1.5f, 4.3f, -1.4f, 1.7f, 0.6f, 2.6f, 3.6f, 0f, 1.8f, -2.6f, 3.6f, -1.7f, 0.6f, -4.3f, -1.4f, -1.1f, -1.5f)
        for ((x, y, s) in listOf(Triple(21f, -5f, 1f), Triple(20f, 7f, 0.55f))) {
            moveTo(x + star[0] * s, y + star[1] * s)
            for (i in 1 until 10) lineTo(x + star[i * 2] * s, y + star[i * 2 + 1] * s)
            close()
        }
    }

    /**
     * The lighter shade a pattern is drawn in. On bright tape and tape near white a lighter shade cannot be seen,
     * so there the pattern is the tape's own hue, richer and darker: light yellow tape gets a deeper
     * yellow, light pink a deeper pink, white a gray (item 108). Every other color is as before.
     */
    private fun lighter(color: Int, a: Float): Int {
        val r = android.graphics.Color.red(color)
        val g = android.graphics.Color.green(color)
        val b = android.graphics.Color.blue(color)
        if (r * 0.299f + g * 0.587f + b * 0.114f < 160f) return mix(color, android.graphics.Color.WHITE, a)
        val hi = maxOf(r, g, b)
        val lo = minOf(r, g, b)
        val deep = hi * 0.70f
        val rich = ((hi - lo) / hi.toFloat() * 1.8f).coerceAtMost(1f)
        fun ch(x: Int) = (deep * (1f - (if (hi == lo) 0f else rich * (hi - x) / (hi - lo).toFloat()))).roundToInt().coerceIn(0, 255)
        return android.graphics.Color.argb(255, ch(r), ch(g), ch(b))
    }

    private fun mix(c: Int, to: Int, a: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * a).roundToInt().coerceIn(0, 255)
        return android.graphics.Color.argb(
            255,
            ch(android.graphics.Color.red(c), android.graphics.Color.red(to)),
            ch(android.graphics.Color.green(c), android.graphics.Color.green(to)),
            ch(android.graphics.Color.blue(c), android.graphics.Color.blue(to)),
        )
    }

    /** The torn zigzag ends (prototype clip-path): four notches [d] deep at each end of a strip [len] long, [h] tall. */
    private fun tornRect(len: Float, h: Float, d: Float): android.graphics.Path = android.graphics.Path().apply {
        val t = -h / 2f
        moveTo(0f, t)
        lineTo(len, t)
        for (k in 1..8) lineTo(if (k % 2 == 1) len - d else len, t + h * k / 8f)
        lineTo(0f, t + h)
        for (k in 7 downTo 0) lineTo(if (k % 2 == 1) d else 0f, t + h * k / 8f)
        close()
    }

    /**
     * Draws [t] at [scale] pixels to the point; [u] is pixels to the dp, for the patterns' and the
     * torn ends' own measures, which stay the same however thick the tape is.
     */
    fun draw(c: Canvas, t: Tape, scale: Float, u: Float) {
        val n = t.pointsCount / 2
        if (n < 2) return
        val color = (t.color.takeIf { it != 0 } ?: START) or 0xFF000000.toInt()
        val h = t.width * scale
        if (n == 2) {
            val x0 = t.getPoints(0) * scale
            val y0 = t.getPoints(1) * scale
            val x1 = t.getPoints(2) * scale
            val y1 = t.getPoints(3) * scale
            val len = hypot(x1 - x0, y1 - y0)
            if (len < 1f) return
            c.save()
            c.translate(x0, y0)
            c.rotate(Math.toDegrees(atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())).toFloat())
            val r = RectF(0f, -h / 2f, len, h / 2f)
            if (t.revealed) {
                revealed(c, color, u) { p -> c.drawRoundRect(r, 3f * u, 3f * u, p) }
            } else {
                c.clipPath(tornRect(len, h, min(4f * u, len / 4f)))
                covered(c, r, color, t.pattern, u)
            }
            c.restore()
            return
        }
        // Drawn freehand (Straighten lines off): the strip follows the pen, torn at both ends.
        val path = android.graphics.Path()
        path.moveTo(t.getPoints(0) * scale, t.getPoints(1) * scale)
        for (i in 1 until n) path.lineTo(t.getPoints(i * 2) * scale, t.getPoints(i * 2 + 1) * scale)
        val shaper = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = h
            strokeCap = Paint.Cap.BUTT
            strokeJoin = Paint.Join.ROUND
        }
        val outline = android.graphics.Path()
        shaper.getFillPath(path, outline)
        val d = 4f * u
        fun notches(px: Float, py: Float, qx: Float, qy: Float): android.graphics.Path {
            // [p] is the end; [q] the point before it. Notches point back into the strip.
            val len = hypot(px - qx, py - qy).coerceAtLeast(0.001f)
            val dx = (px - qx) / len
            val dy = (py - qy) / len
            val nx = -dy
            val ny = dx
            return android.graphics.Path().apply {
                for (k in 0 until 4) {
                    val a = -h / 2f + k * h / 4f
                    moveTo(px + nx * a + dx, py + ny * a + dy)
                    lineTo(px - dx * d + nx * (a + h / 8f), py - dy * d + ny * (a + h / 8f))
                    lineTo(px + nx * (a + h / 4f) + dx, py + ny * (a + h / 4f) + dy)
                    close()
                }
            }
        }
        if (!t.revealed) {
            outline.op(notches(t.getPoints(n * 2 - 2) * scale, t.getPoints(n * 2 - 1) * scale, t.getPoints(n * 2 - 4) * scale, t.getPoints(n * 2 - 3) * scale), android.graphics.Path.Op.DIFFERENCE)
            outline.op(notches(t.getPoints(0) * scale, t.getPoints(1) * scale, t.getPoints(2) * scale, t.getPoints(3) * scale), android.graphics.Path.Op.DIFFERENCE)
        }
        if (t.revealed) {
            revealed(c, color, u) { p -> c.drawPath(outline, p) }
        } else {
            val b = RectF()
            outline.computeBounds(b, true)
            c.save()
            c.clipPath(outline)
            covered(c, b, color, t.pattern, u)
            c.restore()
        }
    }

    /** Revealed (item 100): a very faint tint and a thin solid outline in the tape's color. */
    private inline fun revealed(c: Canvas, color: Int, u: Float, shape: (Paint) -> Unit) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = (color and 0x00FFFFFF) or (26 shl 24)
        shape(fill)
        line.color = color
        line.strokeWidth = 2f * u
        shape(line)
    }

    /** The covering tape: its color and its pattern, inside [r] (already clipped to its shape). */
    fun covered(c: Canvas, r: RectF, color: Int, pattern: String, u: Float) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = color
        c.drawRect(r, fill)
        val light = lighter(color, 0.16f)
        val dark = mix(color, android.graphics.Color.BLACK, 0.22f)
        when (pattern) {
            // Fine fibers across the strip (sheet 34): a light and a dark thread every 9 dp.
            "fibers" -> {
                var x = r.left
                while (x < r.right) {
                    fill.color = light
                    c.drawRect(x + 3f * u, r.top, x + 4f * u, r.bottom, fill)
                    fill.color = mix(color, android.graphics.Color.BLACK, 0.12f)
                    c.drawRect(x + 8f * u, r.top, x + 9f * u, r.bottom, fill)
                    x += 9f * u
                }
            }
            "linen" -> {
                fill.color = light
                var y = r.top
                while (y < r.bottom) {
                    c.drawRect(r.left, y + 3f * u, r.right, y + 4f * u, fill)
                    y += 4f * u
                }
                fill.color = mix(color, android.graphics.Color.BLACK, 0.18f)
                var x = r.left
                while (x < r.right) {
                    c.drawRect(x + 3f * u, r.top, x + 4f * u, r.bottom, fill)
                    x += 4f * u
                }
            }
            "bands" -> {
                fill.color = dark
                c.drawRect(r.left, r.top, r.right, r.top + 4f * u, fill)
                c.drawRect(r.left, r.bottom - 4f * u, r.right, r.bottom, fill)
            }
            "stripes" -> {
                fill.color = light
                c.save()
                c.clipRect(r)
                val span = r.width() + r.height()
                var x = r.left - r.height()
                val path = android.graphics.Path()
                while (x < r.left + span) {
                    path.reset()
                    path.moveTo(x, r.bottom)
                    path.lineTo(x + 6f * u, r.bottom)
                    path.lineTo(x + 6f * u + r.height(), r.top)
                    path.lineTo(x + r.height(), r.top)
                    path.close()
                    c.drawPath(path, fill)
                    x += 12f * u
                }
                c.restore()
            }
            "dots" -> {
                fill.color = lighter(color, 0.30f)
                var y = r.top + 4f * u
                while (y < r.bottom) {
                    var x = r.left + 4f * u
                    while (x < r.right) {
                        c.drawCircle(x, y, 1.5f * u, fill)
                        x += 8f * u
                    }
                    y += 8f * u
                }
            }
            "checks" -> {
                fill.color = light
                val s = 5f * u
                var j = 0
                var y = r.top
                while (y < r.bottom) {
                    var i = 0
                    var x = r.left
                    while (x < r.right) {
                        if ((i + j) % 2 == 1) c.drawRect(x, y, x + s, y + s, fill)
                        x += s
                        i++
                    }
                    y += s
                    j++
                }
            }
            // A vine with leaves along the middle. Tape saved with the pattern this one replaced shows as Leaves.
            "leaves", "scallops" -> {
                val shade = lighter(color, 0.30f)
                fill.color = shade
                line.color = shade
                line.strokeWidth = 1.3f
                var x = r.left - 12f * u
                while (x < r.right) {
                    c.save()
                    c.translate(x, r.centerY())
                    c.scale(u, u)
                    c.drawPath(vine, line)
                    c.drawPath(leaves, fill)
                    c.restore()
                    x += 28f * u
                }
            }
            // A crescent moon and two stars, along the middle.
            "moons" -> {
                fill.color = lighter(color, 0.30f)
                var x = r.left + 3f * u
                while (x < r.right) {
                    c.save()
                    c.translate(x, r.centerY())
                    c.scale(u, u)
                    c.drawPath(moons, fill)
                    c.restore()
                    x += 28f * u
                }
            }
        }
    }

    /** Whether the page point ([x], [y]) is on [t], with [slack] points to spare. */
    fun hits(t: Tape, x: Float, y: Float, slack: Float): Boolean {
        val n = t.pointsCount / 2
        val reach = t.width / 2f + slack
        for (i in 0 until n - 1) {
            val ax = t.getPoints(i * 2)
            val ay = t.getPoints(i * 2 + 1)
            val bx = t.getPoints(i * 2 + 2)
            val by = t.getPoints(i * 2 + 3)
            val dx = bx - ax
            val dy = by - ay
            val l2 = dx * dx + dy * dy
            val k = if (l2 <= 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f)
            if (hypot(x - (ax + dx * k), y - (ay + dy * k)) <= reach) return true
        }
        return false
    }
}

class TapeEdit(val session: NoteSession) {
    /** The tape being laid: its page and its points (x, y pairs in points), drawn on that page. */
    var live by mutableStateOf<Pair<String, Tape>?>(null)

    /** The time of the last touch that belonged to tape. */
    internal var touchedAt = -1L

    var message: (String) -> Unit = {}
    var scope: CoroutineScope? = null

    private fun items(pageId: String): List<Item>? = InkPages.page(session.inkKey, pageId)?.itemsList

    /** A strip laid: on top of the page. One Undo step. */
    fun add(pageId: String, tape: Tape) {
        val list = items(pageId) ?: return
        val item = Item.newBuilder().setId(newId()).setTape(tape).build()
        val out = ArrayList(list)
        out.add(item)
        InkPages.setPictures(session, pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(pageId, emptyList(), listOf(Placed(out.lastIndex, item)))))
    }

    /** A tap: reveals or hides the strip. One Undo step. */
    fun toggle(pageId: String, itemId: Long) {
        // A note opened read-only (from Trash) is never changed.
        if (session.readOnly) return
        val list = items(pageId) ?: return
        val at = list.indexOfFirst { it.id == itemId }
        if (at < 0) return
        val old = list[at]
        val new = old.toBuilder().setTape(old.tape.toBuilder().setRevealed(!old.tape.revealed)).build()
        val out = ArrayList(list)
        out[at] = new
        InkPages.setPictures(session, pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(pageId, listOf(Placed(at, old)), listOf(Placed(at, new)))))
    }

    /** The eraser with "Erase tape only" (item 25): the strips it touched go. Part of the eraser's Undo step. */
    fun eraseAt(pageId: String, x: Float, y: Float, radius: Float): Boolean {
        val list = items(pageId) ?: return false
        val keep = list.filter { !(it.kindCase == Item.KindCase.TAPE && TapeLook.hits(it.tape, x, y, radius)) }
        if (keep.size == list.size) return false
        InkPages.setPictures(session, pageId, keep)
        return true
    }

    /**
     * Show all, Hide all ([reveal] true or false) or Remove all tape ([reveal] null), on every
     * page of the note. One Undo step. Pages far away are read in and saved without being held.
     */
    fun all(reveal: Boolean?) {
        if (session.readOnly) return
        val sc = scope ?: return
        sc.launch {
            val deltas = ArrayList<PageDelta>()
            for (page in session.pages.toList()) {
                val held = InkPages.page(session.inkKey, page.id)
                val now = held ?: withContext(Dispatchers.IO) { session.readPage(page.id) } ?: continue
                if (now.itemsList.none { it.kindCase == Item.KindCase.TAPE }) continue
                val before = now.itemsList
                val after = ArrayList<Item>()
                for (it in before) {
                    if (it.kindCase != Item.KindCase.TAPE) {
                        after += it
                    } else if (reveal != null) {
                        after += if (it.tape.revealed == reveal) it else it.toBuilder().setTape(it.tape.toBuilder().setRevealed(reveal)).build()
                    }
                }
                // Removing goes by which strips are gone; showing and hiding keeps every item in its
                // place, so the strips that changed are taken off and put back as they are now.
                val d = if (reveal == null) {
                    PageDelta.between(page.id, before, after)
                } else {
                    val changed = before.indices.filter { before[it] != after[it] }
                    if (changed.isEmpty()) null else PageDelta(page.id, changed.map { Placed(it, before[it]) }, changed.map { Placed(it, after[it]) })
                } ?: continue
                if (held != null) {
                    InkPages.setPictures(session, page.id, after)
                } else {
                    session.savePage(page.id, now.toBuilder().clearItems().addAllItems(after).build())
                }
                deltas += d
            }
            if (deltas.isNotEmpty()) InkHistory.of(session).record(deltas)
        }
    }

    private fun newId(): Long {
        var id = 0L
        while (id == 0L) id = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        return id
    }
}

/**
 * The tape on one page, above the ink and pictures, and the strip being laid. Only drawn here;
 * the touches are [tapeTouch]'s, on the pages list.
 */
@Composable
fun BoxScope.TapesOnPage(edit: TapeEdit, page: NoteSession.PageInfo, widthPx: Int) {
    val session = edit.session
    val version = InkPages.version(session.inkKey, page.id)
    // Read at once when the page changes, so a strip just laid is drawn in the same frame the
    // strip being laid goes away, with no blink between (the designer).
    var loaded by remember(session.inkKey, page.id) { mutableStateOf<List<Item>?>(null) }
    val held = InkPages.page(session.inkKey, page.id)?.itemsList
    val items = (held ?: loaded ?: emptyList()).filter { it.kindCase == Item.KindCase.TAPE }
    LaunchedEffect(session.inkKey, page.id, version) {
        if (held == null) loaded = InkPages.load(session, page.id)?.itemsList
    }
    val live = edit.live?.takeIf { it.first == page.id }?.second
    if (items.isEmpty() && live == null) return
    val context = LocalContext.current
    val ptPerDp = remember { Pens.ptPerDp(context) }
    val scale = widthPx.toFloat() / page.look.width
    androidx.compose.foundation.Canvas(modifier = Modifier.matchParentSize()) {
        val c = drawContext.canvas.nativeCanvas
        val u = ptPerDp * scale
        for (item in items) TapeLook.draw(c, item.tape, scale, u)
        if (live != null) TapeLook.draw(c, live, scale, u)
    }
}

/**
 * The touches that belong to tape, on the pages list (it sees every touch, like the eraser):
 * 1. With the Tape tool, the pen (or a finger with Finger drawing on) lays a strip; a tap on a strip
 *    reveals or hides it.
 * 2. With any other tool, and in read mode, a tap on a strip reveals or hides it. A finger that
 *    moves still scrolls; the pen that moves from a strip does nothing.
 * 3. The eraser, the pen's side button, and touches already taken by a sticky, a recording strip
 *    or a picture are left alone.
 */
fun Modifier.tapeTouch(
    edit: TapeEdit,
    listState: LazyListState,
    settings: AppSettings,
    toolOn: () -> Boolean,
    canTap: () -> Boolean,
    fingerDraws: () -> Boolean,
    eraserOn: () -> Boolean,
    taken: (Long) -> Boolean,
    ptPerDp: Float,
): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed || taken(down.uptimeMillis)) return@awaitEachGesture
        val type = down.type
        if (type == PointerType.Eraser) return@awaitEachGesture
        val state = currentEvent.motionEvent?.buttonState ?: 0
        val side = type == PointerType.Stylus && state and (
            android.view.MotionEvent.BUTTON_STYLUS_PRIMARY or android.view.MotionEvent.BUTTON_STYLUS_SECONDARY or android.view.MotionEvent.BUTTON_SECONDARY
            ) != 0
        if (side) return@awaitEachGesture
        val session = edit.session
        // Either scroll direction (item 93, [PageAxis]).
        val info = listState.pageUnder(down.position) ?: return@awaitEachGesture
        val page = session.pages.getOrNull(info.index) ?: return@awaitEachGesture
        val look = page.look
        val widthPx = listState.pageWidthPx(look)
        val scale = widthPx.toFloat() / look.width
        val origin = pageOrigin(info, look, widthPx)
        fun toPage(p: Offset) = Offset((p.x - origin.x) / scale, (p.y - origin.y) / scale)
        val at = toPage(down.position)
        val pen = type == PointerType.Stylus
        val penLike = pen || (type == PointerType.Touch && fingerDraws())
        val list = InkPages.page(session.inkKey, page.id)?.itemsList ?: emptyList()
        val hit = list.lastOrNull { it.kindCase == Item.KindCase.TAPE && TapeLook.hits(it.tape, at.x, at.y, 0f) }
        val laying = toolOn() && penLike && !eraserOn()
        if (!laying && (hit == null || !canTap() || eraserOn())) return@awaitEachGesture
        // A finger with Finger drawing on draws: it does not tap tape open (prototype).
        if (!laying && type == PointerType.Touch && fingerDraws()) return@awaitEachGesture
        edit.touchedAt = down.uptimeMillis
        if (penLike) down.consume()
        val slop = viewConfiguration.touchSlop
        val pts = ArrayList<Offset>()
        pts += at
        var moved = false
        val straight = settings.tapeStraighten
        val sliderPt = settings.tapeThickness * ptPerDp
        // "Adjust thickness to text" (item 100; the designer): over typed text, the tape is as
        // thick as the line of letters under it and sits on that line; elsewhere the slider's.
        val adjust = settings.tapeAdjust
        val on = com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, session.pageSetup)
        fun band(points: List<Offset>): FloatArray? {
            if (!adjust || points.size < 2) return null
            val items = InkPages.page(session.inkKey, page.id)?.itemsList ?: return null
            if (items.none { it.kindCase == Item.KindCase.TEXT }) return null
            // The line under the start, then along the tape, then the end.
            val a = points.first()
            val z = points.last()
            for (f in floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val p = if (points.size == 2) Offset(a.x + (z.x - a.x) * f, a.y + (z.y - a.y) * f) else points[((points.size - 1) * f).roundToInt()]
                com.atlvscw.slivernotes.note.TypedText.lineBand(items, p.x, p.y, on)?.let { return it }
            }
            return null
        }
        fun build(raw: List<Offset>): Tape {
            // A straight strip that runs more up and down than level does not sit on a line of
            // letters: it keeps the slider's thickness and stays where it is drawn (the designer,
            // Build 335: tape would not lay down across typed text; laid level on the line, a
            // strip drawn upright had no length left and was dropped).
            val upright = raw.size == 2 && abs(raw[1].y - raw[0].y) > abs(raw[1].x - raw[0].x)
            val fit = if (upright) null else band(raw)
            // On typed text, a straight strip sits level on the line it covers.
            val points = if (fit != null && raw.size == 2) {
                val mid = (fit[0] + fit[1]) / 2f
                listOf(Offset(raw[0].x, mid), Offset(raw[1].x, mid))
            } else {
                raw
            }
            val b = Tape.newBuilder()
                .setWidth(if (fit != null) fit[1] - fit[0] + 2f * ptPerDp else sliderPt)
                .setColor(settings.tapeColor)
                .setPattern(settings.tapePattern.takeIf { it != "plain" } ?: "")
            for (p in points) {
                b.addPoints(p.x.coerceIn(0f, look.width))
                b.addPoints(p.y.coerceIn(0f, look.height))
            }
            return b.build()
        }
        fun straightEnd(p: Offset): Offset {
            // A gentle catch at level and upright (item 20): the zone narrows as the line grows.
            val dx = p.x - at.x
            val dy = p.y - at.y
            val len = hypot(dx, dy)
            if (len <= 0f) return p
            val deg = Math.toDegrees(atan2(abs(dy).toDouble(), abs(dx).toDouble())).toFloat()
            val levelZone = 10f - 9.5f * (len / look.width).coerceAtMost(1f)
            val uprightZone = 10f - 9.5f * (len / look.height).coerceAtMost(1f)
            return when {
                deg <= levelZone -> Offset(at.x + if (dx >= 0) len else -len, at.y)
                90f - deg <= uprightZone -> Offset(at.x, at.y + if (dy >= 0) len else -len)
                else -> p
            }
        }
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!moved && (c.position - down.position).getDistance() > slop) {
                    moved = true
                    // Not laying: a finger goes on to scroll the page.
                    if (!laying && !penLike) return@awaitEachGesture
                }
                if (penLike) event.changes.forEach { it.consume() }
                if (!c.pressed) break
                if (laying && moved) {
                    if (straight) {
                        edit.live = page.id to build(listOf(at, straightEnd(toPage(c.position))))
                    } else {
                        for (h in c.historical.map { it.position } + c.position) {
                            val q = toPage(h)
                            if ((q - pts.last()).getDistance() >= 1.5f) pts += q
                        }
                        if (pts.size >= 2) edit.live = page.id to build(pts)
                    }
                }
            }
        } finally {
            // The strip is saved first and the one being laid goes after, in the same frame.
            val laid = edit.live
            if (laying && moved && laid != null && laid.first == page.id) {
                val t = laid.second
                val n = t.pointsCount / 2
                val len = if (n >= 2) hypot(t.getPoints(n * 2 - 2) - t.getPoints(0), t.getPoints(n * 2 - 1) - t.getPoints(1)) else 0f
                if (len >= 2f * ptPerDp || n > 2) edit.add(page.id, t)
            }
            edit.live = null
        }
        if (!moved && hit != null && canTap()) edit.toggle(page.id, hit.id)
    }
}

/**
 * The Tape tool's panel (item 100; sheet 17), opened by tapping Tape again while it is on: Thickness
 * (8 to 160 dp), Straighten lines, Adjust thickness to text, the
 * Color and Pattern tabs, then Show all, Hide all and Remove all tape. No favorites star (item 9).
 */
@Composable
fun TapePanel(
    settings: AppSettings,
    edit: TapeEdit?,
    under: Rect,
    origin: Offset,
    onEyedropper: () -> Unit,
    onWheel: () -> Unit,
    onClose: () -> Unit,
) {
    var thickness by remember { mutableIntStateOf(settings.tapeThickness) }
    var straighten by remember { mutableStateOf(settings.tapeStraighten) }
    var adjust by remember { mutableStateOf(settings.tapeAdjust) }
    var color by remember { mutableIntStateOf(settings.tapeColor) }
    var pattern by remember { mutableStateOf(settings.tapePattern.let { if (it == "scallops") "leaves" else it }) }
    var patternTab by remember { mutableStateOf(settings.tapePatternTab) }
    val ask = remember { QuickColorAsk() }
    BackHandler { onClose() }
    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val edge = 8.dp.roundToPx()
                val y = (under.bottom - origin.y).roundToInt() + 4.dp.roundToPx()
                val room = (constraints.maxHeight - y - edge).coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = room))
                val wanted = (under.center.x - origin.x).roundToInt() - 116.dp.roundToPx()
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(344.dp)
            .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
            .background(PanelFill)
            .quickColorAskGuard(ask)
            .pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Tape", color = PanelWords, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.foundation.Canvas(modifier = Modifier.size(22.dp)) {
                    val a = size.width * 0.23f
                    val b = size.width * 0.77f
                    drawLine(PanelWords, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(PanelWords, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
        Box(modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(PanelPicked))

        // With "Adjust thickness to text" on, the slider is still used off typed text.
        PenSliderRow("Thickness (8 to 160dp)", thickness, 8, 160, "", { thickness = it }) { settings.tapeThickness = thickness }
        PenToggleRow("Straighten lines", straighten) {
            straighten = it
            settings.tapeStraighten = it
        }
        PenToggleRow("Adjust thickness to text", adjust) {
            adjust = it
            settings.tapeAdjust = it
        }
        // The Color and Pattern tabs.
        Row(
            modifier = Modifier.padding(top = 14.dp).fillMaxWidth().height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for ((name, on) in listOf("Color" to !patternTab, "Pattern" to patternTab)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(RoundedCornerShape(17.dp))
                        .background(if (on) PanelPicked else Color.Transparent)
                        .clickable {
                            patternTab = name == "Pattern"
                            settings.tapePatternTab = patternTab
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(name, color = if (on) PanelWords else PanelSub, fontSize = 14.sp)
                }
            }
        }
        if (patternTab) {
            // Sliver's own patterns, each on a strip with the torn ends, three to a row.
            val rows = TapeLook.PATTERNS.chunked(3)
            for (row in rows) {
                Row(modifier = Modifier.padding(top = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((id, name) in row) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    pattern = id
                                    settings.tapePattern = id
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val picked = pattern == id
                            Box(
                                modifier = Modifier
                                    .then(if (picked) Modifier.border(2.dp, PanelViolet) else Modifier)
                                    .padding(4.dp),
                            ) {
                                androidx.compose.foundation.Canvas(modifier = Modifier.size(88.dp, 30.dp)) {
                                    val c = drawContext.canvas.nativeCanvas
                                    val u = 1.dp.toPx()
                                    val sample = Tape.newBuilder()
                                        .addPoints(0f).addPoints(size.height / 2f / u)
                                        .addPoints(size.width / u).addPoints(size.height / 2f / u)
                                        .setWidth(size.height / u)
                                        .setColor(color)
                                        .setPattern(if (id == "plain") "" else id)
                                        .build()
                                    TapeLook.draw(c, sample, u, u)
                                }
                            }
                            Text(name, color = PanelWords, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        } else {
            QuickColorBar(
                setName = ColorStore.PEN,
                picked = color,
                ask = ask,
                onPick = { c ->
                    color = c
                    settings.tapeColor = c
                },
                onEyedropper = onEyedropper,
                onWheel = onWheel,
                modifier = Modifier.padding(top = 14.dp),
            )
        }
        Row(modifier = Modifier.padding(top = 16.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TapeAllButton("Show all", Modifier.weight(1f)) { edit?.all(true) }
            TapeAllButton("Hide all", Modifier.weight(1f)) { edit?.all(false) }
            TapeAllButton("Remove all tape", Modifier.weight(1f)) { edit?.all(null) }
        }
    }
}

@Composable
private fun TapeAllButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(PanelPicked)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = PanelWords, fontSize = 13.sp, maxLines = 2, lineHeight = 15.sp)
    }
}
